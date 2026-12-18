#!/usr/bin/env bash
# Nightly vocal-separation queue runner (AGENTS.md §2.4 & §2.7).
# Drains queued songs strictly one at a time during 01:00-06:00 UTC using the
# existing offline music-worker:0.1.0 container (1024m / 2.0 CPU / network=none).
# Updates SQLite queue state via `docker exec -u 10002:10002 music-api` so
# api.db/-wal/-shm remain strictly owned by 10002:10002.
#
# Usage:
#   deploy/run-separation-queue.sh             # normal nightly cron run
#   deploy/run-separation-queue.sh --dry-run   # pre-flight checks only, never launches worker
#   deploy/run-separation-queue.sh --once      # process at most one song (within night window)
set -euo pipefail
umask 077
export PATH="/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
ENV_FILE="$ROOT_DIR/.env"
COMPOSE_FILE="$ROOT_DIR/deploy/docker-compose.yml"
LOCK_FILE="/var/lock/music-separation-queue.lock"
WORKER_CONTAINER="music-worker-job"

DRY_RUN=0
RUN_ONCE=0
ALLOW_DAYTIME=0

for arg in "$@"; do
  case "$arg" in
    --dry-run) DRY_RUN=1 ;;
    --once) RUN_ONCE=1 ;;
    --allow-daytime) ALLOW_DAYTIME=1 ;;
    *)
      echo "[sep-runner] ERROR: unknown argument: $arg" >&2
      exit 2
      ;;
  esac
done

log() { echo "[sep-runner $(date -u +%Y-%m-%dT%H:%M:%SZ)] $*"; }

# Read only the variables we need from .env without sourcing arbitrary code.
env_get() { [[ -f "$ENV_FILE" ]] && /usr/bin/grep -E "^$1=" "$ENV_FILE" | /usr/bin/tail -1 | /usr/bin/cut -d= -f2- || true; }

WINDOW_START="${SEPARATION_WINDOW_START:-$(env_get SEPARATION_WINDOW_START)}"; WINDOW_START="${WINDOW_START:-01:00}"
WINDOW_END="${SEPARATION_WINDOW_END:-$(env_get SEPARATION_WINDOW_END)}"; WINDOW_END="${WINDOW_END:-06:00}"
MIN_FREE_RAM_MB="${SEPARATION_MIN_FREE_RAM_MB:-$(env_get SEPARATION_MIN_FREE_RAM_MB)}"; MIN_FREE_RAM_MB="${MIN_FREE_RAM_MB:-1280}"
STEMS_DIR="${MUSIC_STEMS_PATH:-$(env_get MUSIC_STEMS_PATH)}"; STEMS_DIR="${STEMS_DIR:-/mnt/volume-us-4qg0s/music-project/stems}"

TMP_CNF=""
cleanup() {
  if [[ -n "$TMP_CNF" && -f "$TMP_CNF" ]]; then
    /usr/bin/rm -f "$TMP_CNF"
  fi
  if [[ "$DRY_RUN" -eq 0 ]]; then
    /usr/bin/docker rm -f "$WORKER_CONTAINER" >/dev/null 2>&1 || true
  fi
}
trap cleanup EXIT

in_night_window() {
  /usr/bin/python3 - "$WINDOW_START" "$WINDOW_END" <<'PY'
import sys
from datetime import datetime, timezone

def parse_hhmm(val: str) -> int:
    hh, mm = val.strip().split(":")
    h, m = int(hh), int(mm)
    if not (0 <= h <= 23 and 0 <= m <= 59):
        raise ValueError(val)
    return h * 60 + m

start = parse_hhmm(sys.argv[1])
end = parse_hhmm(sys.argv[2])
now = datetime.now(timezone.utc)
cur = now.hour * 60 + now.minute
ok = True if start == end else (start <= cur < end if start < end else (cur >= start or cur < end))
sys.exit(0 if ok else 1)
PY
}

get_mem_available_mb() {
  /usr/bin/awk '/^MemAvailable:/ {print int($2/1024)}' /proc/meminfo
}

check_api_healthy() {
  local st
  st="$(/usr/bin/docker inspect -f '{{.State.Health.Status}}' music-api 2>/dev/null || echo missing)"
  [[ "$st" == "healthy" ]]
}

check_n8n_healthy() {
  /usr/bin/curl -fsS --max-time 5 http://127.0.0.1:5678/healthz >/dev/null 2>&1
}

check_mysql_healthy() {
  local u p
  u="$(env_get MYSQL_BACKUP_USER)"
  p="$(env_get MYSQL_BACKUP_PASSWORD)"
  [[ -n "$u" && -n "$p" && "$p" != "changeme" ]] || return 1
  if [[ -z "$TMP_CNF" || ! -f "$TMP_CNF" ]]; then
    TMP_CNF="$(/usr/bin/mktemp)"
    /usr/bin/chmod 600 "$TMP_CNF"
    printf '[client]\nuser=%s\npassword="%s"\nsocket=/var/run/mysqld/mysqld.sock\n' "$u" "$p" > "$TMP_CNF"
  fi
  /usr/bin/mysqladmin --defaults-extra-file="$TMP_CNF" ping --silent >/dev/null 2>&1
}

api_queue_cli() {
  /usr/bin/docker exec -u 10002:10002 music-api python3 -m app.karaoke "$@"
}

preflight_checks() {
  if [[ "$ALLOW_DAYTIME" -eq 0 ]] && ! in_night_window; then
    log "outside night window (${WINDOW_START}-${WINDOW_END} UTC); exiting cleanly without launching worker"
    return 1
  fi
  local avail_mb
  avail_mb="$(get_mem_available_mb)"
  if (( avail_mb < MIN_FREE_RAM_MB )); then
    log "host MemAvailable=${avail_mb} MiB < ${MIN_FREE_RAM_MB} MiB; deferring to later"
    return 1
  fi
  if ! check_api_healthy; then
    log "music-api is not healthy; deferring to later"
    return 1
  fi
  if ! check_n8n_healthy; then
    log "n8n health check failed; deferring to later"
    return 1
  fi
  if ! check_mysql_healthy; then
    log "MySQL read-only ping failed; deferring to later"
    return 1
  fi
  return 0
}

# Single-instance host lock (prevents overlapping cron triggers).
exec 9>"$LOCK_FILE"
if ! /usr/bin/flock -n 9; then
  log "another separation runner holds $LOCK_FILE; exiting"
  exit 0
fi

if [[ "$DRY_RUN" -eq 1 ]]; then
  window_ok="no"
  if in_night_window; then window_ok="yes"; fi
  avail_mb="$(get_mem_available_mb)"
  api_ok="no"; check_api_healthy && api_ok="yes"
  n8n_ok="no"; check_n8n_healthy && n8n_ok="yes"
  mysql_ok="no"; check_mysql_healthy && mysql_ok="yes"
  queued="unknown"
  if [[ "$api_ok" == "yes" ]]; then
    queued="$(api_queue_cli queue-count 2>/dev/null || echo error)"
  fi
  log "dry-run: window_utc=${WINDOW_START}-${WINDOW_END} in_window=${window_ok} mem_avail_mb=${avail_mb}/${MIN_FREE_RAM_MB} api=${api_ok} n8n=${n8n_ok} mysql=${mysql_ok} queued=${queued}"
  if [[ "$ALLOW_DAYTIME" -eq 0 && "$window_ok" == "no" ]]; then
    log "dry-run: daytime guard active — zero worker containers launched"
  fi
  exit 0
fi

if ! preflight_checks; then
  exit 0
fi

recovered="$(api_queue_cli recover-stale)"
if [[ "$recovered" != "0" ]]; then
  log "recovered ${recovered} interrupted running job(s)"
fi

while true; do
  if ! preflight_checks; then
    break
  fi

  claimed_json="$(api_queue_cli claim-next)"
  if [[ -z "$claimed_json" ]]; then
    log "separation queue is empty; done"
    break
  fi

  IFS=$'\t' read -r song_id rel_path force_flag < <(
    /usr/bin/python3 -c '
import json, sys
d = json.loads(sys.stdin.read())
print(f"{d[\"song_id\"]}\t{d[\"rel_path\"]}\t{1 if d.get(\"force\") else 0}")
' <<< "$claimed_json"
  )

  if [[ ! "$song_id" =~ ^[A-Za-z0-9_-]+$ ]] || [[ -z "$rel_path" ]] || [[ "$rel_path" == /* ]] || [[ "$rel_path" == *..* ]]; then
    log "invalid claimed job metadata for song_id=${song_id}; marking failed"
    api_queue_cli mark-failed --song-id "$song_id" --exit-code 2 --error "Invalid queued path or song ID"
    [[ "$RUN_ONCE" -eq 1 ]] && break
    continue
  fi

  meta_file="$STEMS_DIR/$song_id/meta.json"
  prev_meta_id=""
  if [[ -f "$meta_file" ]]; then
    prev_meta_id="$(/usr/bin/stat -c '%i:%y' "$meta_file" 2>/dev/null || true)"
  fi

  worker_args=(--song-id "$song_id" --input "/music/$rel_path")
  if [[ "$force_flag" -eq 1 ]]; then
    worker_args+=(--force)
  fi
  if [[ "$ALLOW_DAYTIME" -eq 1 ]]; then
    worker_args+=(--allow-daytime)
  fi

  /usr/bin/docker rm -f "$WORKER_CONTAINER" >/dev/null 2>&1 || true
  log "starting worker for song_id=${song_id} (force=${force_flag})"
  rc=0
  /usr/bin/docker compose -p music --env-file "$ENV_FILE" -f "$COMPOSE_FILE" \
    --profile worker run --name "$WORKER_CONTAINER" \
    worker "${worker_args[@]}" || rc=$?

  oom_killed="$(/usr/bin/docker inspect -f '{{.State.OOMKilled}}' "$WORKER_CONTAINER" 2>/dev/null || echo false)"
  /usr/bin/docker rm -f "$WORKER_CONTAINER" >/dev/null 2>&1 || true

  if [[ "$oom_killed" == "true" || "$rc" -eq 137 ]]; then
    log "song_id=${song_id} OOM-killed (rc=${rc}); marking failed without automatic retry tonight"
    api_queue_cli mark-failed --song-id "$song_id" --exit-code "$rc" --oom \
      --error "Worker OOM-killed (1024m memory limit); not retried automatically tonight"
  elif [[ "$rc" -ne 0 ]]; then
    log "song_id=${song_id} failed with rc=${rc}"
    api_queue_cli mark-failed --song-id "$song_id" --exit-code "$rc" \
      --error "Worker exited with status ${rc}"
  else
    new_meta_id=""
    if [[ -f "$meta_file" ]]; then
      new_meta_id="$(/usr/bin/stat -c '%i:%y' "$meta_file" 2>/dev/null || true)"
    fi
    stems_written=0
    if [[ -s "$STEMS_DIR/$song_id/instrumental.opus" && -s "$STEMS_DIR/$song_id/vocals.opus" ]]; then
      if [[ "$force_flag" -eq 0 || "$new_meta_id" != "$prev_meta_id" ]]; then
        stems_written=1
      fi
    fi

    if [[ "$stems_written" -eq 1 ]]; then
      api_queue_cli mark-done --song-id "$song_id"
      log "song_id=${song_id} completed successfully"
    else
      api_queue_cli requeue --song-id "$song_id" --reason "Night window closed or worker skipped cleanly"
      log "song_id=${song_id} deferred cleanly; stopping loop"
      break
    fi
  fi

  if [[ "$RUN_ONCE" -eq 1 ]]; then
    break
  fi
done
