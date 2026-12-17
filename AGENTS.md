# AGENTS.md — Private Music Project

Instructions for any AI coding agent working in this repository. Read this file fully before doing anything.

## 1. Project overview

A private, self-hosted music streaming setup for a small number of users (owner + family/friends). **No public exposure**: access only over Tailscale (`tailscale serve`).

Features beyond streaming: karaoke (vocal separation + synced lyrics), synced lyrics, song memories (personal notes/photos attached to songs), and a DJ chat that talks in **Algerian Darija**.

| Component | Tech | Role |
|---|---|---|
| **Engine** | [Navidrome](https://www.navidrome.org/) (Docker) | Scans the library, serves streaming + Subsonic API |
| **Companion API** | Python 3.12, FastAPI, Uvicorn (Docker) | Small service for features Navidrome lacks (e.g. upload/ingest, health, app config). Never duplicates Navidrome |
| **Vocal-separation worker** | Python, Demucs / ONNX separator (Docker, CPU) | Night-only queue, one song at a time (see 2.7). Produces instrumental + vocal stems for karaoke |
| **Access** | Tailscale container (`music-tailscale`, userspace networking) + `tailscale serve` | The only way in. HTTPS on `<host>.<tailnet>.ts.net`, proxies to Navidrome and FastAPI on the internal Docker network |
| **Client** | Native Android, Kotlin, Jetpack Compose, Media3/ExoPlayer | Talks to Navidrome via Subsonic API, to FastAPI for extras. Phone must be on the tailnet |

Repository layout (target):

```
music-project/
├── AGENTS.md            # this file
├── docs/PLAN.md         # phased plan (source of truth for what to do next)
├── .env.example         # all variables, no real values (committed)
├── .env                 # real secrets (NEVER committed)
├── deploy/              # docker-compose.yml, tailscale serve config, scripts (backup.sh, ...)
├── worker/              # vocal-separation worker
├── api/                 # FastAPI service (app/, tests/, Dockerfile, pyproject.toml)
└── android/             # Android Studio project (Gradle, Kotlin DSL)
```

## 2. Hard rules (non-negotiable)

### 2.1 Plan first, wait for approval
- Before **any** change (code, config, infra, dependency), write a short plan: goal, files touched, commands to run, risks, rollback.
- **Stop and wait for explicit user approval** ("approved", "go", "yes"). Silence is not approval.
- If scope changes mid-step, stop and re-plan. Do not "also fix" unrelated things.
- Read-only inspection (`ls`, `cat`, `docker ps`, `ss -ltn`, `free -h`) is allowed without approval.

### 2.2 Back up before any change
Before **every** change step (not read-only inspection), create a timestamped backup and verify it is non-empty. No backup = no change.

Target dir: `/root/backups/pre-change/<YYYY-MM-DD_HHMM>/` (permissions `700`).

| What | Source | How |
|---|---|---|
| **MySQL** (all databases) | Percona server | `mysqldump --single-transaction --no-tablespaces --routines --triggers --events --all-databases \| gzip > mysql.sql.gz` — as the read-only user `music_backup@localhost`, credentials from `.env` (`MYSQL_BACKUP_USER` / `MYSQL_BACKUP_PASSWORD`) via a temporary `chmod 600` option file, deleted afterwards; never on the command line |
| **n8n data** | `/root/n8n_data` (mounted into container `n8n`) | `tar -czf n8n_data.tar.gz -C /root n8n_data` — read-only copy, do **not** stop the container |
| **CloudPanel config** | `/home/clp/htdocs/app/data/db.sq3`, `/etc/nginx/`, `/etc/mysql/` | `sqlite3 db.sq3 ".backup cloudpanel.sq3"` (consistent copy) + `tar -czf etc_nginx_mysql.tar.gz /etc/nginx /etc/mysql` |

- Verify: files exist, sizes > 0, `gzip -t` passes. Report the backup path in the step summary.
- Keep the last 7 backups; check free disk first (`df -h /`) and abort if < 5 GB free.
- Backups are never committed to git.
- **Exemption:** commits that touch **only Markdown docs (`*.md`) inside `/root/music-project`** do not need a pre-change backup. Anything else (scripts, configs, `.env.example`, packages, containers, files outside the repo) still requires one.

### 2.3 Don't break running services
This server is **shared** and already runs production workloads. Treat everything not created by this project as untouchable.

Currently running (as of 2026-12-17), do not stop, restart, reconfigure or reuse their ports:
- Docker containers: `n8n` (:5678), `ai-proxy` (127.0.0.1:4000), `ai-tunnel`, `proxybase`, `funny_nightingale`
- System services: nginx / CloudPanel (`clp-*`, :80, :443, :8443), MySQL/Percona, Redis (:6379), Memcached (:11211), Varnish (:6081), PHP-FPM pools (:11000–20000), Mysterium (:4050, :4449), Postfix (:25), ProFTPD (:21), fail2ban, sshd (:22022)

**Protected services — ask first:** never restart, stop, reload, upgrade or modify the configuration/data of **CloudPanel** (`clp-*`, its nginx sites, `db.sq3`), **n8n** (container, image, `/root/n8n_data`) or **MySQL/Percona** (service, `/etc/mysql`, databases, users) without asking the user and getting an explicit yes **for that specific action**. General plan approval does not cover these. Read-only access (status, logs, the backups in 2.2) is fine.

Rules:
- **Never** run: `docker system prune`, `docker volume prune`, `docker rm/stop` on non-project containers, `systemctl restart nginx`, `apt upgrade`, firewall changes, reboots.
- All project containers use the compose project name `music` and container names prefixed `music-`. Only operate on those (`docker compose -p music ...`).
- Before using a port, check it is free: `ss -ltn | grep :PORT`. Reserved for this project: **4533** (Navidrome), **8010** (FastAPI). Bind to `127.0.0.1` only (or no host port at all — Tailscale reaches them over the Docker network).
- **Do not touch nginx at all** — no new vhosts, no edits, no reloads. There is no public domain.

**Tailscale rules (coexistence with Mysterium):**
- Run Tailscale **only as the `music-tailscale` container in userspace-networking mode** (`TS_USERSPACE=true`). Do **not** install `tailscaled` on the host. Reason: the host forwards all traffic from Mysterium VPN clients (`10.182.0.0/16`, `FORWARD ... -j ACCEPT`); a kernel `tailscale0` interface + routes would let strangers' VPN traffic be routed toward the tailnet. Userspace mode creates no interface, no routes, no iptables rules and no DNS changes.
- `--accept-dns=false`, no `--advertise-routes`, no `--advertise-exit-node`, no `--ssh`.
- `tailscale serve` runs inside the container's own netstack, so it does not collide with nginx on host :443.
- Auth key (`TS_AUTHKEY`) only in `.env`, **added by the owner personally** — agents never create, print or copy it; only check that it is set (`grep -c '^TS_AUTHKEY=tskey-' .env`). Tailnet ACLs restrict access to the owner's devices.
- Song transfer uses **Taildrop**: `tailscale file get` inside `music-tailscale` into an inbox volume; files are then moved into the library. No SSH/FTP/SMB exposure for this.
- Before risky steps, back up (config files, Navidrome data volume) and write down the rollback command.
- After each deploy step, verify the **other** services still respond (e.g. `curl -sI localhost:5678`, `docker ps`).

### 2.4 Resource budget (4 CPU, 4 GB RAM, ~2 GB actually free, swap already in use)
- **Every new container must have a memory limit** (`mem_limit` + `memswap_limit` equal to it, so it can't push the host into swap) and a `cpus` limit — no exceptions, including one-off `docker run` jobs (`--memory`, `--memory-swap`, `--cpus`). A container without limits must not be started.
  - Navidrome `512m` / `1.0` CPU; FastAPI `256m` / `0.5` CPU; vocal-separation worker `1024m` / `2.0` CPU (see 2.7). Any other new container: propose a limit in the plan.
- FastAPI: 1–2 Uvicorn workers max. No Celery/Redis/Postgres unless approved — use SQLite.
- Navidrome: schedule full scans off-peak (`ND_SCANSCHEDULE`), keep transcoding cache small (`ND_TRANSCODINGCACHESIZE=200MB`), prefer Opus/MP3 transcodes at modest bitrates.
- **Do not build Android on the server.** Android builds run on the developer machine / CI.
- Heavy jobs (image builds, scans) — check `free -h` first; abort if available RAM < 600 MB.
- Tailscale container: `128m` / `0.5` CPU.
- **No local LLM** — there is no RAM for it. The DJ chat uses the existing `ai-proxy` (see Features).

### 2.5 Secrets only in `.env`
- All secrets (passwords, tokens, API keys, Navidrome admin creds, JWT secret, keystore passwords) live **only** in `.env` (server) or `android/local.properties` / `keystore.properties` (dev machine) — all git-ignored.
- `.env.example` lists every variable with a placeholder. Update it whenever a variable is added.
- Never hardcode secrets in code, compose files, Dockerfiles, Gradle files, tests, logs, commit messages or chat output. Do not `cat .env` into the conversation.
- Android: no secrets in the APK. Server URL is user-entered; credentials stored with EncryptedSharedPreferences / DataStore + Keystore.
- Before every commit: `git diff --cached | grep -iE 'password|secret|token|api_key|BEGIN .*PRIVATE'` must be clean.

### 2.6 Commit after each step
- One approved step = one commit (small and reversible). Do not batch multiple steps.
- Conventional Commits: `feat(api): ...`, `fix(android): ...`, `chore(deploy): ...`, `docs: ...`.
- Commit only after the step's verification passes. Then update the checkbox in `docs/PLAN.md` in the same commit.
- Never `git push --force`, never rewrite published history, never commit `.env`, keystores, music files, or build outputs.

### 2.7 Vocal separation: night only, one song at a time
Vocal/stem separation (e.g. Demucs) is the heaviest workload on this server.
- Runs **only between 01:00 and 06:00 server time (UTC)**. The job must check the time before each song and stop cleanly (no half-written output) when the window closes; unfinished songs stay queued for the next night.
- **Strictly one song at a time**: single worker, a persistent queue (SQLite), plus a lock file (`flock`) so a second instance can never start. No parallel processing, no batch mode.
- Runs in its own container with limits from 2.4 (`1024m` with `memswap_limit = 1024m`, `2.0` CPU — finalized from Phase 2 one-song benchmark using CPU-only `onnxruntime` + `UVR_MDXNET_1_9703.onnx`, `dim_f=2048`, `primary_stem=Vocals`, measured `815.8 MiB` cgroup peak / `780.2 MiB` working-set in `90.5s` on a `180s` track, leaving > 1.5 GiB free on the host), under `nice -n 19` / `ionice -c3`, model threads capped (`OMP_NUM_THREADS=2`). If the container is OOM-killed, mark the song failed and do not retry it automatically that night.
- This applies to tests too: the first test song also runs inside the night window unless the user explicitly approves a daytime run.
- Before each song: if available RAM < 1280 MB (`SEPARATION_MIN_FREE_RAM_MB=1280`) or n8n/MySQL is unhealthy, skip and retry later.
- Never triggered on request during the day; the API/app only *queues* songs. Manual daytime runs require user approval.
- Outputs written to a separate directory, never over the original files in the library.

## 3. Workflow per step

1. Read `docs/PLAN.md`, pick the next unchecked step.
2. Inspect (read-only) the current state.
3. Post the plan (incl. which protected services, if any, are affected) (goal / files / commands / risks / rollback / verification). **Wait for approval.**
4. Run the pre-change backup (2.2) and verify it. Then implement exactly the approved scope.
5. Verify: tests + health checks + other services still up.
6. Commit, tick the step in `docs/PLAN.md`, report a 3–5 line summary and the next proposed step.

## 4. Conventions

### FastAPI (`api/`)
- Python 3.12, `pyproject.toml`, deps pinned. Lint/format: `ruff`. Types: `mypy` (non-strict OK). Tests: `pytest` + `httpx`.
- Config via `pydantic-settings` reading env vars. `/health` endpoint required (used by Docker healthcheck).
- Talks to Navidrome only via its Subsonic API / HTTP on the internal Docker network.
- Commands: `ruff check . && ruff format --check . && pytest -q`.

### Android (`android/`)
- Kotlin, Jetpack Compose, Material 3, single-activity, MVVM + Kotlin Flows, Hilt for DI, Retrofit/OkHttp + kotlinx.serialization, Media3 (ExoPlayer + MediaSessionService) for playback, Room for offline cache.
- minSdk 26, target latest stable SDK. Gradle Kotlin DSL + version catalog (`libs.versions.toml`).
- Commands: `./gradlew ktlintCheck testDebugUnitTest assembleDebug` (run on dev machine).

### Deploy (`deploy/`)
- Docker Compose. If the `docker compose` plugin is missing, propose installing it (needs approval) — do not change the Docker daemon.
- Images pinned to explicit versions (no `:latest`).
- Music library mounted **read-only** into Navidrome.

### Features
- **Synced lyrics**: `.lrc` files stored next to the audio (Navidrome serves them via OpenSubsonic lyrics). Sources: LRCLIB first, then manual tap-to-sync editor in the app. Many Algerian songs (raï, chaâbi) won't be in LRCLIB — the manual path must be first-class.
- **Karaoke**: instrumental stem + synced lyrics; stems stored as Opus under `data/stems/`, served by FastAPI with HTTP range support.
- **Song memories**: notes, date, place, photos linked to a Navidrome song ID; stored in FastAPI SQLite + `data/memories/`. Private per user; included in backups.
- **DJ chat (Algerian Darija)**: LLM calls go from FastAPI to the **existing `ai-proxy` (127.0.0.1:4000), used as-is**. `ai-proxy` is not a project container: never modify, restart, reconfigure, rebuild or reconnect it; read-only inspection only. Any credentials it needs live only in our `.env`; the app never talks to it directly.
  - Language: the DJ **understands Algerian Darija in Arabic script and in Arabizi** (Latin letters + digits, e.g. `3`=ع, `7`=ح, `9`=ق, `5`=خ), and **always replies in Arabic script** (Algerian Darija, not MSA, not Moroccan). The app renders replies RTL.
  - The persona speaks Algerian Darija (not MSA, not Moroccan Darija); the system prompt and a small set of example phrases live in `api/app/dj/` and are reviewed by the owner. The DJ may only use library data (song titles, play history, memories) the user has access to; it can queue songs, not delete anything.

## 5. Definition of done (per step)
- Approved plan was followed, no scope creep.
- Pre-change backup taken and verified; no protected service touched without explicit permission.
- Every new container has memory + CPU limits.
- Tests/lint pass; health checks green; non-project services unaffected.
- No secrets in the diff; `.env.example` updated if needed.
- Committed; `docs/PLAN.md` updated.
