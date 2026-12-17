# AGENTS.md — Private Music Project

Instructions for any AI coding agent working in this repository. Read this file fully before doing anything.

## 1. Project overview

A private, self-hosted music streaming setup for a small number of users (owner + family/friends).

| Component | Tech | Role |
|---|---|---|
| **Engine** | [Navidrome](https://www.navidrome.org/) (Docker) | Scans the library, serves streaming + Subsonic API |
| **Companion API** | Python 3.12, FastAPI, Uvicorn (Docker) | Small service for features Navidrome lacks (e.g. upload/ingest, health, app config). Never duplicates Navidrome |
| **Client** | Native Android, Kotlin, Jetpack Compose, Media3/ExoPlayer | Talks to Navidrome via Subsonic API, to FastAPI for extras |

Repository layout (target):

```
music-project/
├── AGENTS.md            # this file
├── docs/PLAN.md         # phased plan (source of truth for what to do next)
├── .env.example         # all variables, no real values (committed)
├── .env                 # real secrets (NEVER committed)
├── deploy/              # docker-compose.yml, nginx vhost snippet, scripts
├── api/                 # FastAPI service (app/, tests/, Dockerfile, pyproject.toml)
└── android/             # Android Studio project (Gradle, Kotlin DSL)
```

## 2. Hard rules (non-negotiable)

### 2.1 Plan first, wait for approval
- Before **any** change (code, config, infra, dependency), write a short plan: goal, files touched, commands to run, risks, rollback.
- **Stop and wait for explicit user approval** ("approved", "go", "yes"). Silence is not approval.
- If scope changes mid-step, stop and re-plan. Do not "also fix" unrelated things.
- Read-only inspection (`ls`, `cat`, `docker ps`, `ss -ltn`, `free -h`) is allowed without approval.

### 2.2 Don't break running services
This server is **shared** and already runs production workloads. Treat everything not created by this project as untouchable.

Currently running (as of 2026-12-17), do not stop, restart, reconfigure or reuse their ports:
- Docker containers: `n8n` (:5678), `ai-proxy` (127.0.0.1:4000), `ai-tunnel`, `proxybase`, `funny_nightingale`
- System services: nginx / CloudPanel (`clp-*`, :80, :443, :8443), MySQL/Percona, Redis (:6379), Memcached (:11211), Varnish (:6081), PHP-FPM pools (:11000–20000), Mysterium (:4050, :4449), Postfix (:25), ProFTPD (:21), fail2ban, sshd (:22022)

Rules:
- **Never** run: `docker system prune`, `docker volume prune`, `docker rm/stop` on non-project containers, `systemctl restart nginx`, `apt upgrade`, firewall changes, reboots.
- All project containers use the compose project name `music` and container names prefixed `music-`. Only operate on those (`docker compose -p music ...`).
- Before using a port, check it is free: `ss -ltn | grep :PORT`. Reserved for this project: **4533** (Navidrome), **8010** (FastAPI). Bind to `127.0.0.1` only; public access goes through nginx.
- Nginx: add a **new** vhost file only. Always `nginx -t` before `systemctl reload nginx` (reload, never restart). If CloudPanel manages the site, prefer creating it via CloudPanel. Keep a backup of any file before editing.
- Before risky steps, back up (config files, Navidrome data volume) and write down the rollback command.
- After each deploy step, verify the **other** services still respond (e.g. `curl -sI localhost:5678`, `docker ps`).

### 2.3 Resource budget (4 CPU, 4 GB RAM, ~2 GB actually free, swap already in use)
- Every container **must** have limits in compose: Navidrome `mem_limit: 512m`, `cpus: 1.0`; FastAPI `mem_limit: 256m`, `cpus: 0.5`.
- FastAPI: 1–2 Uvicorn workers max. No Celery/Redis/Postgres unless approved — use SQLite.
- Navidrome: schedule full scans off-peak (`ND_SCANSCHEDULE`), keep transcoding cache small (`ND_TRANSCODINGCACHESIZE=200MB`), prefer Opus/MP3 transcodes at modest bitrates.
- **Do not build Android on the server.** Android builds run on the developer machine / CI.
- Heavy jobs (image builds, scans) — check `free -h` first; abort if available RAM < 600 MB.

### 2.4 Secrets only in `.env`
- All secrets (passwords, tokens, API keys, Navidrome admin creds, JWT secret, keystore passwords) live **only** in `.env` (server) or `android/local.properties` / `keystore.properties` (dev machine) — all git-ignored.
- `.env.example` lists every variable with a placeholder. Update it whenever a variable is added.
- Never hardcode secrets in code, compose files, Dockerfiles, Gradle files, tests, logs, commit messages or chat output. Do not `cat .env` into the conversation.
- Android: no secrets in the APK. Server URL is user-entered; credentials stored with EncryptedSharedPreferences / DataStore + Keystore.
- Before every commit: `git diff --cached | grep -iE 'password|secret|token|api_key|BEGIN .*PRIVATE'` must be clean.

### 2.5 Commit after each step
- One approved step = one commit (small and reversible). Do not batch multiple steps.
- Conventional Commits: `feat(api): ...`, `fix(android): ...`, `chore(deploy): ...`, `docs: ...`.
- Commit only after the step's verification passes. Then update the checkbox in `docs/PLAN.md` in the same commit.
- Never `git push --force`, never rewrite published history, never commit `.env`, keystores, music files, or build outputs.

## 3. Workflow per step

1. Read `docs/PLAN.md`, pick the next unchecked step.
2. Inspect (read-only) the current state.
3. Post the plan (goal / files / commands / risks / rollback / verification). **Wait for approval.**
4. Implement exactly the approved scope.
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

## 5. Definition of done (per step)
- Approved plan was followed, no scope creep.
- Tests/lint pass; health checks green; non-project services unaffected.
- No secrets in the diff; `.env.example` updated if needed.
- Committed; `docs/PLAN.md` updated.
