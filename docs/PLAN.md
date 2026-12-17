# Phased Plan — Private Music Project

Status: **DRAFT — awaiting approval.** Each step = one plan → approval → implement → verify → commit.

## Phase 0 — Foundations
- [x] 0.1 Create repo, `AGENTS.md`, `docs/PLAN.md`, `.gitignore`, `.env.example` (this commit)
- [ ] 0.2 Confirm open decisions (see bottom), record them in this file
- [ ] 0.3 Install `docker compose` plugin (package only, no daemon restart) — *needs approval*
- [ ] 0.4 Decide music library location (e.g. `/srv/music`), create dir, check disk (44 GB free)

## Phase 1 — Navidrome engine (server)
- [ ] 1.1 `deploy/docker-compose.yml` with Navidrome only: pinned image, `127.0.0.1:4533`, library mounted `:ro`, data volume, `mem_limit 512m`, `cpus 1.0`, healthcheck
- [ ] 1.2 Start it (`docker compose -p music up -d`), create admin user, first scan with a small test library; verify n8n & nginx still respond
- [ ] 1.3 Nginx vhost (new file / CloudPanel site) for `music.<domain>` → 127.0.0.1:4533, TLS (Let's Encrypt); `nginx -t` + reload
- [ ] 1.4 Tune: scan schedule, transcoding cache, user accounts; backup script for Navidrome data volume
- [ ] 1.5 Measure RAM/CPU under 2 concurrent streams; adjust limits

## Phase 2 — FastAPI companion service
- [ ] 2.1 Skeleton: `api/` with pyproject, settings from env, `/health`, ruff + pytest, Dockerfile (slim, non-root)
- [ ] 2.2 Add to compose: `127.0.0.1:8010`, `mem_limit 256m`, shared internal network with Navidrome
- [ ] 2.3 Auth: validate users against Navidrome (Subsonic `ping` with user creds) — no separate user DB
- [ ] 2.4 Feature 1 (to be confirmed, e.g. upload/ingest music into library + trigger scan)
- [ ] 2.5 Feature 2 (to be confirmed, e.g. app config/version endpoint, lyrics/metadata helper)
- [ ] 2.6 Expose under `music.<domain>/api/` via nginx; rate limiting

## Phase 3 — Android app MVP (built on dev machine)
- [ ] 3.1 Project skeleton: Compose, M3, Hilt, version catalog, ktlint, CI build
- [ ] 3.2 Login screen: server URL + user/password, Subsonic token auth, secure storage
- [ ] 3.3 Subsonic client (Retrofit): artists, albums, album detail, search
- [ ] 3.4 Library UI: Home / Albums / Artists / Search
- [ ] 3.5 Playback: Media3 ExoPlayer + MediaSessionService, notification, lock-screen controls, queue
- [ ] 3.6 Mini-player + Now Playing screen
- [ ] 3.7 Signed release APK (keystore off-repo), install on device

## Phase 4 — Android features
- [ ] 4.1 Playlists & favorites (star/unstar)
- [ ] 4.2 Offline downloads (Room + WorkManager), storage limits
- [ ] 4.3 Bitrate/format settings (Wi-Fi vs mobile), gapless
- [ ] 4.4 Integrate FastAPI features (from 2.4/2.5)
- [ ] 4.5 Android Auto (optional)

## Phase 5 — Hardening & ops
- [ ] 5.1 Automated backups (Navidrome DB + API SQLite) with retention; test restore
- [ ] 5.2 fail2ban jail for Navidrome login, security headers
- [ ] 5.3 Monitoring: healthchecks + optional n8n alert workflow (read-only use of existing n8n)
- [ ] 5.4 Update procedure: pin bump → backup → pull → up → verify → rollback notes
- [ ] 5.5 README: setup, operations, recovery

## Open decisions (need your answers before Phase 1)
1. **Domain** for the service (e.g. `music.example.com`)? Or use existing `*.sslip.io`?
2. **Music library**: where is it now, roughly how big, and how does it get to the server (rsync / upload via FastAPI / both)?
3. **FastAPI purpose**: which features exactly? (suggested: upload/ingest + rescan, app config)
4. **Users**: how many accounts?
5. **Android**: personal sideload only, or Play Store (internal track)? Min Android version?
6. **Git remote**: local only, or push to a private GitHub/Gitea repo?
