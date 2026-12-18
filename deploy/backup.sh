#!/usr/bin/env bash
# Pre-change backup: MySQL (all DBs), n8n data, CloudPanel config, Navidrome data.
# Read-only towards all services: nothing is stopped, restarted or modified.
#
# Usage:
#   deploy/backup.sh                         # MySQL creds from .env (MYSQL_BACKUP_USER/PASSWORD)
#   MYSQL_CNF=/path/to/file deploy/backup.sh # use an existing chmod-600 option file instead
set -euo pipefail
umask 077

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
ENV_FILE="$ROOT_DIR/.env"

# Read only the variables we need from .env (no sourcing of arbitrary code).
env_get() { [[ -f "$ENV_FILE" ]] && grep -E "^$1=" "$ENV_FILE" | tail -1 | cut -d= -f2- || true; }

BACKUP_DIR="${BACKUP_DIR:-$(env_get BACKUP_DIR)}"; BACKUP_DIR="${BACKUP_DIR:-/root/backups/pre-change}"
BACKUP_KEEP="${BACKUP_KEEP:-$(env_get BACKUP_KEEP)}"; BACKUP_KEEP="${BACKUP_KEEP:-7}"
API_DATA_HOST_PATH="${API_DATA_HOST_PATH:-$(env_get API_DATA_HOST_PATH)}"; API_DATA_HOST_PATH="${API_DATA_HOST_PATH:-/mnt/volume-us-4qg0s/music-project/data}"
N8N_DATA=/root/n8n_data
CLP_DB=/home/clp/htdocs/app/data/db.sq3
MIN_FREE_GB=5

log() { echo "[backup] $*"; }
die() { echo "[backup] ERROR: $*" >&2; exit 1; }

# --- disk check ---
free_gb=$(df -BG --output=avail / | tail -1 | tr -dc '0-9')
(( free_gb >= MIN_FREE_GB )) || die "only ${free_gb} GB free (< ${MIN_FREE_GB} GB)"

TS=$(date -u +%Y-%m-%d_%H%M)
DEST="$BACKUP_DIR/$TS"
mkdir -p "$DEST"; chmod 700 "$BACKUP_DIR" "$DEST"
log "target: $DEST"

# --- MySQL credentials (temporary option file, never on the command line) ---
TMP_CNF=""
cleanup() { if [[ -n "$TMP_CNF" ]]; then rm -f "$TMP_CNF"; fi; }
trap cleanup EXIT
if [[ -n "${MYSQL_CNF:-}" ]]; then
  CNF="$MYSQL_CNF"
else
  u=$(env_get MYSQL_BACKUP_USER); p=$(env_get MYSQL_BACKUP_PASSWORD)
  [[ -n "$u" && -n "$p" && "$p" != "changeme" ]] || die "MYSQL_BACKUP_USER/PASSWORD missing in .env"
  TMP_CNF=$(mktemp); chmod 600 "$TMP_CNF"
  printf '[client]\nuser=%s\npassword="%s"\nsocket=/var/run/mysqld/mysqld.sock\n' "$u" "$p" > "$TMP_CNF"
  CNF="$TMP_CNF"
fi

# --- 1. MySQL ---
log "MySQL dump..."
mysqldump --defaults-extra-file="$CNF" --single-transaction --no-tablespaces \
  --routines --triggers --events --all-databases --set-gtid-purged=OFF \
  | gzip > "$DEST/mysql.sql.gz"
[[ ${PIPESTATUS[0]} -eq 0 ]] || die "mysqldump failed"

# --- 2. n8n data (container keeps running) ---
log "n8n data..."
tar -czf "$DEST/n8n_data.tar.gz" -C "$(dirname "$N8N_DATA")" "$(basename "$N8N_DATA")"

# --- 3. CloudPanel config ---
log "CloudPanel config..."
sqlite3 "$CLP_DB" ".backup '$DEST/cloudpanel.sq3'"
gzip "$DEST/cloudpanel.sq3"
tar -czf "$DEST/etc_nginx_mysql.tar.gz" /etc/nginx /etc/mysql 2>/dev/null

# --- 4. Navidrome data (online SQLite backup, excludes cache/) ---
log "Navidrome data..."
ND_VOL="$(docker volume inspect -f '{{.Mountpoint}}' music_navidrome-data 2>/dev/null || true)"
[[ -n "$ND_VOL" && -f "$ND_VOL/navidrome.db" ]] || die "Navidrome DB not found in music_navidrome-data"
sqlite3 "$ND_VOL/navidrome.db" ".timeout 5000" ".backup '$DEST/navidrome.db'"
sqlite3 "file:${DEST}/navidrome.db?immutable=1" "PRAGMA integrity_check;" | grep -qx "ok" || die "navidrome.db integrity check failed"
gzip "$DEST/navidrome.db"
tar --exclude='./cache' --exclude='cache' --exclude='./navidrome.db*' --exclude='navidrome.db*' \
  -czf "$DEST/navidrome_data.tar.gz" -C "$ND_VOL" .

# --- 5. Companion API SQLite DB (online backup if present) ---
API_DB_INCLUDED=0
if [[ -f "$API_DATA_HOST_PATH/api.db" ]]; then
  log "Companion API SQLite..."
  sqlite3 "$API_DATA_HOST_PATH/api.db" ".timeout 5000" ".backup '$DEST/api.db'"
  sqlite3 "file:${DEST}/api.db?immutable=1" "PRAGMA integrity_check;" | grep -qx "ok" || die "api.db integrity check failed"
  gzip "$DEST/api.db"
  API_DB_INCLUDED=1
fi

# --- verify ---
VERIFY_FILES=(mysql.sql.gz n8n_data.tar.gz cloudpanel.sq3.gz etc_nginx_mysql.tar.gz navidrome.db.gz navidrome_data.tar.gz)
if [[ "$API_DB_INCLUDED" -eq 1 ]]; then
  VERIFY_FILES+=(api.db.gz)
fi
for f in "${VERIFY_FILES[@]}"; do
  [[ -s "$DEST/$f" ]] || die "$f missing or empty"
  gzip -t "$DEST/$f" || die "$f corrupt"
done
zcat "$DEST/mysql.sql.gz" | tail -1 | grep -q "Dump completed" || die "MySQL dump incomplete"
(cd "$DEST" && sha256sum ./* > SHA256SUMS)
log "OK:"; ls -lh "$DEST" | tail -n +2

# --- retention ---
ls -1d "$BACKUP_DIR"/*/ 2>/dev/null | sort | head -n -"$BACKUP_KEEP" | xargs -r rm -rf --
echo "$DEST"
