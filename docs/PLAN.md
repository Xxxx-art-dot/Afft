# Phased Plan — Private Music Project

Status: **in progress.** Each step = plan → approval → backup (AGENTS.md §2.2) → implement → verify → commit.

## Decisions so far
- Vocal separation window: **01:00–06:00 UTC**, one song at a time.
- Access: **Tailscale + `tailscale serve`**, no public domain, **nginx untouched**.
- Tailscale runs as a userspace container (no host `tailscaled`) — see conflict check below.
- Music source: owner's phone; total size **not known yet**. Start with **20 test songs**; plan storage once the size is known.
- Song transfer: **Taildrop** (phone share menu → `music-tailscale` container inbox → `/srv/music`).
- Tailscale: **userspace container** `music-tailscale`. Owner adds the auth key to `.env` as `TS_AUTHKEY` personally (agent never generates, reads out or prints it). **Done (step 0.4).**
- Accounts: admin + owner Navidrome accounts created (step 1.2); small group (owner + family/friends) per `AGENTS.md`.
- Android app: `com.akramhub.music` ("AKRAM HUB"), `minSdk 26` (Android 8.0+), distributed via sideloaded APK (no Play Store).
- Git remote: GitHub (`origin`), with Android CI in `.github/workflows/android-ci.yml`.
- DJ chat LLM: the **existing `ai-proxy` on 127.0.0.1:4000, used as-is, never modified** (no config, restart, network or image changes). How our container reaches a host-loopback-only port is decided in Phase 8 after read-only inspection.
- DJ language: **understands Algerian Darija in Arabic script and Arabizi (Latin + digits like 3, 7, 9); always replies in Arabic script.**
- MySQL backup user: `music_backup@localhost`, read-only, random password in `.env`, no restart. **Done (step 0.2).**

## Phase 0 — Foundations
- [x] 0.1 Repo, `AGENTS.md`, `docs/PLAN.md`, `.gitignore`, `.env.example`
- [x] 0.2 **Backup script** `deploy/backup.sh` (MySQL, n8n data, CloudPanel config → `/root/backups/pre-change/<ts>/`, verify, keep 7) **+ create read-only MySQL user `music_backup@localhost`** (SQL shown to owner first; first backup made with CloudPanel master credentials, then switch to `music_backup`)
- [x] 0.3 Install `docker compose` — Ubuntu package `docker-compose-v2` 2.40.3 (matches Ubuntu `docker.io`), no daemon restart
- [x] 0.4 Tailscale container `music-tailscale` (userspace, `128m`), join tailnet, verify Mysterium/nginx/n8n unaffected
- [x] 0.5 Storage on 98 GB volume `/mnt/volume-us-4qg0s/music-project/{library,inbox,stems,memories}` (`/etc/fstab` UUID with `nofail`) + Taildrop `/inbox` bind mount in `music-tailscale` (phone join & 20 test songs transfer pending owner)

## Phase 1 — Navidrome engine
- [x] 1.1 Compose: Navidrome pinned, `512m` / `1.0` CPU, library `:ro`, data volume, healthcheck, no public port
- [x] 1.2 Start, create admin + owner accounts, scan the 20 songs
- [x] 1.3 `tailscale serve` → `https://<host>.<tailnet>.ts.net/` → Navidrome; test from phone browser
- [x] 1.4 Tuning (scan schedule, transcoding cache) + Navidrome data in backup script
- [x] 1.5 Measure RAM/CPU with 2 concurrent streams (2026-12-17: 2x raw MP3 12s: Navidrome peak working-set `15.77 MiB` / `512 MiB`, avg `0.4%` CPU; 2x Opus 128k `ffmpeg` transcode of 595s+411s tracks: completed in `22.82s` with `~19.14s` 2-`ffmpeg` overlap, peak working-set `43.43 MiB` / `512 MiB`, cgroup peak `77.28 MiB`, avg `100.1%` of `1.0` CPU cap / `228` throttles, `oom_kill=0`, swap `0`, min host `MemAvailable` `2083 MiB`, transcoding cache `18M` / `200MB`)

## Phase 2 — Vocal separation feasibility test (early, go/no-go for karaoke)
- [x] 2.1 Worker image (CPU-only), models: Demucs `htdemucs` (small `--segment`) vs. an ONNX MDX/UVR vocal model (lighter) — chose pure `onnxruntime==1.32.0` + `numpy==2.5.5` + `UVR-MDX-NET-Inst_HQ_3.onnx` (no PyTorch/CUDA, SHA-256 verified, `music-worker:0.1.0`, `332 MB` content / `1.16 GB` unpacked, `profiles: ["worker"]`, `network_mode: "none"`, `10001:10001`, `cap_drop: ["ALL"]`, `read_only: true`, `ionice -c3` + `nice -n 19`, `--self-test` & daytime guard verified)
- [x] 2.2 **One song**, inside the 01:00–06:00 UTC window, limit `1536m` with `memswap = mem` (OOM kills only the container, never swaps the host). Record peak RAM (`docker stats` / cgroup `memory.peak`), duration, quality — tested `P1Q1JvMiGaDz0WYpsRChJa` (daytime approved) with `UVR-MDX-NET-Inst_HQ_3.onnx` (`dim_f=3072`): hit `1536.0 MiB` cap at chunk 1 (`12.7s`, `ExitCode=137`, `OOMKilled=true`, single-frame ORT peak `1469.6 MiB`), `0.0 MiB` swap, `/tmp` `shmem` `0.09 MiB`, min host `MemAvailable` `852.3 MiB` -> `2362.4 MiB` post, zero host impact; proceeding to lighter model in 2.3
- [x] 2.3 If OOM or too slow: retry next night with the lighter model / smaller segments; only raise the limit (max ~2 GB) if the host still keeps ≥ 600 MB free — owner decides — switched to `UVR_MDXNET_1_9703.onnx` (`28.3 MiB`, `dim_f=2048`, `primary_stem=Vocals`, lean buffers; `music-worker:0.1.0` `297 MB` content / `1.09 GB` disk); passed `P1Q1JvMiGaDz0WYpsRChJa` (`180.001s`, daytime approved) in `90.51s` (`91.66s` total), cgroup `memory.peak` `815.80 MiB` (`max_working_set` `780.17 MiB`, `0.0 MiB` swap, `oom_killed=false`, min host `MemAvailable` `1512.8 MiB`), `instrumental.opus` `3.4M` (`-15.81 dBFS`) + `vocals.opus` `2.3M` (`-19.40 dBFS`), `stem_corr=0.0118`
- [x] 2.4 Write results + final limit/model into AGENTS.md §2.4/§2.7 (finalized `UVR_MDXNET_1_9703.onnx`, `1024m` / `2.0` CPU, `SEPARATION_MIN_FREE_RAM_MB=1280`)

## Phase 3 — FastAPI companion
- [x] 3.1 Skeleton: settings, `/health`, ruff + pytest, slim non-root Dockerfile, `256m` / `0.5` CPU (`music-api:0.1.0` `55.6MB` content / `231MB` disk, `10002:10002`, `read_only: true`, `ruff` + `mypy` + `pytest` pass, `/health` healthy on `music_net`)
- [x] 3.2 Auth via Navidrome (Subsonic `ping` with the user's creds), no separate user DB (Basic & `X-Subsonic-*` headers → `/rest/ping.view`, `GET /auth/me`, 16 tests pass, live 401 verified)
- [x] 3.3 `tailscale serve` companion subpaths (`/api/health`, `/api/auth`, `/api/ingest`) → FastAPI (`https://music.tail77353b.ts.net/api/{health,auth,ingest}` → `http://music-api:8010/{health,auth,ingest}`, `/` kept on Navidrome so `/app/`, `/rest/*`, and Navidrome's `/api/*` including `/api/events` reach Navidrome without colliding; `/api/health` `200`, `/api/auth/me` `401`, `/api/events` `401`, `/app/` `200` verified)
- [x] 3.4 Ingest endpoint (upload song → `/srv/music` → trigger Navidrome scan) (`POST /ingest`, `library:rw` chowned `10002:10002`, `29` tests pass, live `.wav` upload + `startScan` verified & cleaned up, `20` tracks intact)

## Phase 4 — Android app MVP (built on dev machine)
- [x] 4.1 Skeleton: Compose, M3, Hilt, version catalog, ktlint, CI build (`android/` `com.akramhub.music` "AKRAM HUB", `minSdk 26` / `compileSdk 36`, `libs.versions.toml`, `.editorconfig` + `ktlint` `14.0.1`, `.github/workflows/android-ci.yml`; TOML/XML/YAML/catalog validated locally, Gradle build runs on dev/CI)
- [x] 4.2 Login: server URL (`*.ts.net`) + user/password, Subsonic token auth, secure storage (`ServerUrlValidator`, `SubsonicAuth` salt+MD5 `/rest/ping.view`, optional `/api/auth/me`, DataStore + Android Keystore AES-256-GCM, `LoginScreen`/`LoginViewModel` + unit tests; TOML/XML/catalog/style validated locally, Gradle build runs on dev/CI)
- [x] 4.3 Subsonic client: artists, albums, search (`SubsonicClient`/`RetrofitSubsonicClient`, `SubsonicRepository`/`DefaultSubsonicRepository`, `SubsonicUrlBuilder` for `getArtists`/`getArtist`/`getAlbumList2`/`getAlbum`/`search3`/`getCoverArt` with per-request `SubsonicAuth` token+salt, error mapping, Hilt bindings, unit tests; ktlint/style validated locally, Gradle build runs on dev/CI)
- [x] 4.4 Library UI + Media3 playback service, notification, lock screen, queue (Part A `f46cfe2`: Compose navigation, Artists/Albums/Search/detail screens, Coil cover art, CI #11 green; Part B `db2c422`: `SubsonicUrlBuilder.streamUrl` / `SubsonicRepository.getStreamUrl` with fresh salt+MD5 per request, `PlaybackService` `MediaSessionService` foreground service + manifest permissions/declaration, `PlaybackQueueManager`, `Media3PlaybackController`, `PlaybackViewModel`, `MiniPlayerBar`, `NowPlayingScreen`, JVM unit tests; CI #12 green, device-verified: playback, queue, mini-player, Now Playing, notification, and lock screen all work)
- [x] 4.5 Mini-player + Now Playing; signed APK (keystore off-repo), sideload (`MiniPlayerBar` + `NowPlayingScreen` done in `db2c422`; optional env-driven release signing wired in `android/app/build.gradle.kts` and `.github/workflows/android-ci.yml`, `docs/android-signing.md` added, `.gitignore` checked/tightened for keystore/key files; YAML/ktlint-style validated locally, Gradle build runs on dev/CI; **pending owner:** generate off-repo keystore, add GitHub Actions Secrets, build/trigger signed release APK, and sideload)

## Phase 5 — Synced lyrics
- [x] 5.1 FastAPI: fetch from LRCLIB, store `.lrc` next to the audio, Navidrome rescan (`api/app/lyrics.py` mounted at `/lyrics`: `GET /lyrics/{song_id}` classifies local `.lrc` as `synced`/`plain`/`missing`, `POST /lyrics/{song_id}/fetch` calls Navidrome `getSong.view` with caller creds, strips `\ufeff` BOM / `[Unknown Artist|Album]` tags, queries LRCLIB `/api/get` → `/api/search` with descriptive `User-Agent`, strict timeouts, and `±15s` duration match, handles `synced`/`plain` (never overwrites existing synced `.lrc`)/`instrumental`/`not_found` (`404`), defaults `force=false` (`409` on existing `.lrc`), enforces library-root containment and symlink checks, writes UTF-8 `.lrc` (`0644`) atomically beside the audio file, and triggers `startScan` with optional `full_scan` + caller-cred fallback on stale admin error `40`; routed `/api/lyrics` → `http://music-api:8010/lyrics` in `music-tailscale` keeping `/` on Navidrome; `ruff` + `mypy` + `pytest` (`56` passed); `music-api` rebuilt healthy at `256m` / `0.5` CPU / `read_only` / `10002:10002`; live HTTPS via `tailscale serve` verified: `/api/health` `200`, `/api/auth/me` `401`, `/api/lyrics/*` `GET`/`POST` `401`, `/api/events` `401`, `/app/` `200`; live read-only LRCLIB check: `Youppi - RASPOUTINE` not found, `Soolking - Dalida` `lrclib_id=35446870` synced found; **fix (real path resolution):** because Navidrome `0.61.2` Subsonic `getSong.view` returns a synthetic `Artist/Album/Title.mp3` path unless `ND_SUBSONIC_DEFAULTREPORTREALPATH` / player `report_real_path` is enabled, `api/app/lyrics.py` now prefers Navidrome's native `POST /auth/login` → `GET /api/song/{id}` (cached/rotated/401-refreshed JWT in `NavidromeJwtCache` on `app.state`, using `NAVIDROME_ADMIN_USER`/`NAVIDROME_ADMIN_PASSWORD` with fallback to caller Basic creds, mapping Navidrome `0.61.2` `500 {"error":"data not found"}` and `404` to `404`, and safely stripping a matching leading `API_MUSIC_DIR` prefix before `resolve_song_paths`; falls back to Subsonic `getSong.view` and returns `502` if native auth is unavailable and Subsonic returns a missing/virtual path) without modifying `music-navidrome` or mounting `navidrome.db`; `ruff` + `mypy` + `pytest` (`64` passed), `music-api` rebuilt healthy (rollback tag `music-api:0.1.0-prev2`); **note:** `NAVIDROME_ADMIN_PASSWORD` in `.env` still returned `401` on `/auth/login` for `AKRAM` — owner to update in `.env` (and recreate `music-api`) for `X-Subsonic-*` callers and non-admin `startScan`, or use Basic auth)
- [x] 5.2 App: synced lyrics view (auto-scroll, tap line to seek), Arabic RTL + Latin (`com.akramhub.music.lyrics`: `LyricsClient`/`RetrofitLyricsClient` calling `GET /api/lyrics/{songId}` and `POST /api/lyrics/{songId}/fetch` with `X-Subsonic-*` headers and `30s` read timeout, `LyricsRepository`/`DefaultLyricsRepository` with per-request salted MD5 tokens mapping `synced`/`plain`/`instrumental`/`missing`/`not_found` `404`/`exists` `409`/`401`/timeout/network errors, `LrcParser` handling `[mm:ss]`, `[mm:ss.xx]`, `[mm:ss.xxx]`, multi-tag lines, `[offset:]`, metadata tags, inline word tags, BOM, CRLF/LF, sorting, active-line binary search, and Unicode RTL/LTR direction detection; Hilt `LyricsBindingsModule` in `AppModule`; `LyricsViewModel`, `LyricsPanel` with `LazyColumn` auto-scroll, manual-drag pause + `Follow playback` resume, tap-to-seek via `PlaybackController`, per-line `TextDirection.Content` + `LocalLayoutDirection` for mixed Arabic RTL/Latin, and Artwork/Lyrics toggle in `NowPlayingScreen` (`ic_lyrics.xml`); JVM unit tests in `LrcParserTest`, `RetrofitLyricsClientTest`, `LyricsRepositoryTest`, `LyricsViewModelTest`; XML/ktlint-style validated locally, Gradle build runs on dev/CI)
- [x] 5.3 App: manual tap-to-sync editor for songs LRCLIB doesn't have → saved via FastAPI
  - [x] 5.3a FastAPI: save manually edited/synced `.lrc` via `PUT /lyrics/{song_id}` (authenticated via `get_current_user`; reuses `resolve_navidrome_song_and_paths` with `NavidromeJwtCache`, native-API-first + Subsonic fallback, leading `API_MUSIC_DIR` stripping, and traversal/symlink containment; accepts JSON `content`, `overwrite=true`, `allow_downgrade=false`, `full_scan=false`; rejects invalid UTF-8 / empty / whitespace / BOM-only / null bytes with `400` and payloads > `256 KiB` UTF-8 with `413`; strips UTF-8 BOM and normalizes CRLF/CR to LF; classifies as `synced`/`plain` via `_classify_lyrics` / `_has_synced_timestamps` and returns relative `lrc_path`, `size_bytes`, `updated_at`, `scan_triggered`; blocks `synced` → `plain` downgrade with `409` unless `allow_downgrade=true`; writes atomically in-place via `write_lrc_atomic` with `flush` + `os.fsync` + `0644` + `os.link` (`overwrite=false`, atomic `409`) or `os.replace` (`overwrite=true`) and triggers `startScan` with caller-cred fallback; `DELETE` omitted to keep scope tight; `ruff` + `mypy` + `pytest` (`84` passed) in bounded `512m` / `1.0` CPU ephemeral container; `music-api` rebuilt healthy at `256m` / `0.5` CPU / `read_only` / `10002:10002`, rollback tag `music-api:0.1.0-prev3`; live Tailscale HTTPS `PUT /api/lyrics/RpSy4iYLWSpAgpaNkgu7aO` `401` verified with and without body, library untouched at `20` files)
  - [x] 5.3b App: manual tap-to-sync editor calling `PUT /api/lyrics/{songId}` (`LrcFormatter` + `EditableLyricLine` for BOM/CRLF/CR normalization, blank-line filtering, timestamp stripping/prefill, `[mm:ss.xx]line` centisecond formatting with `Locale.ROOT`, negative clamping, and `>= 100` min support, exact UTF-8 byte counting against `256 KiB`, and plain export; `LyricsSaveRequestDto`/`LyricsSaveResponseDto` matching backend verbatim without omitted defaults, `SavedLyrics`, `updatedAt` propagation on `LyricsDocument`/`LyricsUiState`, `PUT api/lyrics/{songId}` in `RetrofitLyricsClient`, and `DefaultLyricsRepository.saveLyrics` mapping `401`/`404`/`409` downgrade vs conflict/`413`/`400`/network errors; `PlaybackController.currentPositionMs()` for exact tap-time reading from `Media3PlaybackController`; `LyricsViewModel` configuration-safe `editorState` + `LyricsEditorScreen` 3-step Compose UI (`Edit / Paste`, `Tap-to-Sync` with Play/Pause, `-2s`/`+2s` seek, live progress, thumb-friendly `Stamp line` + tap-active-line, `Undo`, per-line `-0.2s`/`+0.2s` nudge, `Reset`, RTL/LTR `TextDirection.Content`, smooth auto-scroll, and `Preview & Save` with `409` downgrade confirmation dialog and unsaved-changes discard guard + `BackHandler`) launched via `Edit / Sync` from `missing`/`not_found`/`plain`/`synced` states in `LyricsPanel`; JVM unit tests in `LrcFormatterTest`, `LyricsRepositoryTest`, `RetrofitLyricsClientTest`, and `LyricsViewModelTest`; Python `ktlint 1.8.0` `android_studio` + XML/resource/DTO static checks passed across all `18` touched/added `.kt` files and `strings.xml`; **pending CI:** run `ktlintCheck testDebugUnitTest assembleDebug` on GitHub Actions after push — no Gradle/Android SDK on VPS)

## Phase 6 — Karaoke
- [ ] 6.1 Separation queue in FastAPI (SQLite) + worker runs nightly, one song at a time (§2.7)
- [ ] 6.2 Stems stored as Opus in `data/stems/`, streamed by FastAPI with range support
- [ ] 6.3 App: karaoke mode — instrumental + big synced lyrics, "queue for karaoke" button, optional guide-vocal volume

## Phase 7 — Song memories
- [ ] 7.1 FastAPI: memories CRUD (note, date, place, photos) per song + user; data in backups
- [ ] 7.2 App: add/view memories from Now Playing and song details
- [ ] 7.3 "On this day" / memory resurfacing on the home screen

## Phase 8 — DJ chat in Algerian Darija
- [ ] 8.1 Read-only inspection of `ai-proxy` (API format, models, how to reach 127.0.0.1:4000 from our API without modifying it); draft Darija persona prompt + example phrases (Arabic-script replies; Arabizi + Arabic-script input) → owner reviews
- [ ] 8.2 FastAPI `/dj/chat`: context = library, recent plays, memories; tools = search + queue songs only
- [ ] 8.3 App: chat screen, "play this" actions from DJ replies
- [ ] 8.4 Optional: short spoken DJ intros between songs (TTS) — only if a good Darija voice exists

## Phase 9 — Hardening & ops
- [ ] 9.1 Nightly backups of Navidrome DB, API SQLite, memories, lyrics; test restore
- [ ] 9.2 Tailnet ACLs (only owner's devices), Navidrome login rate limit
- [ ] 9.3 Monitoring: healthchecks + optional n8n alert (n8n change → ask first)
- [ ] 9.4 Update procedure (pin bump → backup → pull → up → verify → rollback)
- [ ] 9.5 README: setup, operations, recovery

## Tailscale ↔ Mysterium conflict check (read-only, 2026-12-17)
| Check | Result |
|---|---|
| IP ranges | Mysterium uses `10.182.1.0/24`, `10.182.2.0/24`; Tailscale uses `100.64.0.0/10` → **no overlap** |
| Policy routing | No custom `ip rule`s from Mysterium; no `100.x` routes → no clash with Tailscale table 52 |
| DNS | Mysterium redirects its clients' DNS to :11253; host uses systemd-resolved → avoid by `--accept-dns=false` |
| UDP ports | Mysterium uses random high ports; Tailscale 41641 free; ufw active, but Tailscale works via outbound NAT traversal/DERP without opening ports |
| **Forwarding risk** | `FORWARD -s 10.182.x.0/24 -j ACCEPT` → with a host `tailscale0` interface, VPN customers' traffic could be routed toward the tailnet. **Mitigation: userspace-mode container** (no interface, no routes, no iptables) |
| Port 443 | nginx owns host :443/:8443; `tailscale serve` in userspace netstack listens only on the tailnet IP inside the container → **no conflict** |

## Open questions
1. Total music size (needed before importing beyond the 20 test songs).
