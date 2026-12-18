"""SQLite vocal-separation queue, /karaoke endpoints, and worker queue CLI."""

from __future__ import annotations

import argparse
import json
import re
import sqlite3
import sys
from collections.abc import Iterator
from contextlib import contextmanager
from dataclasses import dataclass
from datetime import UTC, datetime
from pathlib import Path
from typing import Annotated, Literal

import httpx
from fastapi import APIRouter, Body, Depends, HTTPException, Query, Request, status
from fastapi.responses import JSONResponse
from pydantic import BaseModel

from app.auth import (
    AuthenticatedUser,
    extract_credentials,
    get_app_settings,
    get_current_user,
    get_http_client,
)
from app.config import Settings, get_settings
from app.lyrics import get_jwt_cache, resolve_navidrome_song_and_paths

_KARAOKE_SONG_ID_RE = re.compile(r"^[A-Za-z0-9_-]{1,256}$")
_SQLITE_TIMEOUT_SECONDS = 5.0

JobStatus = Literal["queued", "running", "done", "failed"]
EffectiveKaraokeStatus = Literal["not_queued", "queued", "running", "ready", "failed"]
EnqueueAction = Literal["queued", "already_queued", "running"]

router = APIRouter(prefix="/karaoke", tags=["karaoke"])


@dataclass(frozen=True, slots=True)
class StemFilesInfo:
    """Read-only status of separated Opus stems on disk for a song."""

    ready: bool
    instrumental_bytes: int | None = None
    vocals_bytes: int | None = None
    model: str | None = None
    created_utc: str | None = None


@dataclass(frozen=True, slots=True)
class SeparationJob:
    """Single vocal-separation queue record stored in SQLite."""

    song_id: str
    rel_path: str
    title: str
    artist: str
    duration_sec: float | None
    status: JobStatus
    requested_by: str
    force: bool
    attempts: int
    oom_killed: bool
    last_error: str | None
    last_exit_code: int | None
    created_at: str
    updated_at: str
    started_at: str | None
    finished_at: str | None
    last_failed_night: str | None


class KaraokeQueueRequest(BaseModel):
    """Optional request body for queueing a song for nightly vocal separation."""

    force: bool | None = None


class KaraokeJobResponse(BaseModel):
    """Public view of a vocal-separation queue item (never exposes host paths)."""

    song_id: str
    title: str
    artist: str
    duration_sec: float | None = None
    status: JobStatus
    requested_by: str
    force: bool = False
    attempts: int = 0
    oom_killed: bool = False
    last_error: str | None = None
    stems_ready: bool = False
    queue_position: int | None = None
    created_at: str
    updated_at: str
    started_at: str | None = None
    finished_at: str | None = None


class KaraokeEnqueueResponse(BaseModel):
    """Response payload for POST /karaoke/queue/{song_id}."""

    song_id: str
    status: EffectiveKaraokeStatus
    queued: bool
    already_queued: bool = False
    stems_ready: bool = False
    queue_position: int | None = None
    title: str = ""
    artist: str = ""
    requested_by: str | None = None
    window_start_utc: str
    window_end_utc: str
    message: str


class KaraokeStatusResponse(BaseModel):
    """Response payload for GET /karaoke/status/{song_id}."""

    song_id: str
    status: EffectiveKaraokeStatus
    stems_ready: bool = False
    queue_position: int | None = None
    title: str | None = None
    artist: str | None = None
    requested_by: str | None = None
    attempts: int = 0
    oom_killed: bool = False
    last_error: str | None = None
    instrumental_bytes: int | None = None
    vocals_bytes: int | None = None
    model: str | None = None
    stems_created_at: str | None = None
    updated_at: str | None = None
    window_start_utc: str
    window_end_utc: str


class KaraokeQueueListResponse(BaseModel):
    """Response payload for GET /karaoke/queue."""

    jobs: list[KaraokeJobResponse]
    queued_count: int
    running_count: int
    done_count: int
    failed_count: int
    window_start_utc: str
    window_end_utc: str


class KaraokeCancelResponse(BaseModel):
    """Response payload for DELETE /karaoke/queue/{song_id}."""

    song_id: str
    removed: bool
    previous_status: JobStatus


def _now_utc_iso() -> str:
    return datetime.now(tz=UTC).strftime("%Y-%m-%dT%H:%M:%SZ")


def _today_utc_date() -> str:
    return datetime.now(tz=UTC).strftime("%Y-%m-%d")


def validate_karaoke_song_id(raw_song_id: str) -> str:
    """Validate a song ID against the worker's strict ^[A-Za-z0-9_-]+$ rule."""
    song_id = raw_song_id.strip()
    if not _KARAOKE_SONG_ID_RE.match(song_id):
        raise HTTPException(
            status_code=status.HTTP_400_BAD_REQUEST,
            detail="Invalid song ID for karaoke separation",
        )
    return song_id


def inspect_stems(stems_dir: Path, song_id: str) -> StemFilesInfo:
    """Inspect /stems/<song_id> read-only with strict root containment."""
    if not _KARAOKE_SONG_ID_RE.match(song_id) or not stems_dir.is_dir():
        return StemFilesInfo(ready=False)

    try:
        root = stems_dir.resolve(strict=True)
    except OSError:
        return StemFilesInfo(ready=False)

    target_dir = root / song_id
    if target_dir.is_symlink():
        return StemFilesInfo(ready=False)
    try:
        resolved_dir = target_dir.resolve(strict=True)
    except OSError:
        return StemFilesInfo(ready=False)
    if not resolved_dir.is_relative_to(root) or resolved_dir == root or not resolved_dir.is_dir():
        return StemFilesInfo(ready=False)

    inst = resolved_dir / "instrumental.opus"
    voc = resolved_dir / "vocals.opus"
    for stem in (inst, voc):
        if stem.is_symlink():
            return StemFilesInfo(ready=False)
        try:
            resolved_stem = stem.resolve(strict=True)
            st = resolved_stem.stat()
        except OSError:
            return StemFilesInfo(ready=False)
        if not resolved_stem.is_relative_to(resolved_dir) or not resolved_stem.is_file():
            return StemFilesInfo(ready=False)
        if st.st_size <= 0:
            return StemFilesInfo(ready=False)

    try:
        inst_bytes = inst.stat().st_size
        voc_bytes = voc.stat().st_size
    except OSError:
        return StemFilesInfo(ready=False)

    model: str | None = None
    created_utc: str | None = None
    meta_path = resolved_dir / "meta.json"
    if not meta_path.is_symlink() and meta_path.is_file():
        try:
            resolved_meta = meta_path.resolve(strict=True)
            if resolved_meta.is_relative_to(resolved_dir) and resolved_meta.stat().st_size <= 65536:
                raw_meta = json.loads(resolved_meta.read_text(encoding="utf-8"))
                if isinstance(raw_meta, dict):
                    raw_model = raw_meta.get("model")
                    raw_created = raw_meta.get("created_utc")
                    if isinstance(raw_model, str) and raw_model.strip():
                        model = raw_model.strip()
                    if isinstance(raw_created, str) and raw_created.strip():
                        created_utc = raw_created.strip()
        except (OSError, ValueError):
            pass

    return StemFilesInfo(
        ready=True,
        instrumental_bytes=inst_bytes,
        vocals_bytes=voc_bytes,
        model=model,
        created_utc=created_utc,
    )


def _row_to_job(row: sqlite3.Row) -> SeparationJob:
    return SeparationJob(
        song_id=str(row["song_id"]),
        rel_path=str(row["rel_path"]),
        title=str(row["title"]),
        artist=str(row["artist"]),
        duration_sec=float(row["duration_sec"]) if row["duration_sec"] is not None else None,
        status=row["status"],
        requested_by=str(row["requested_by"]),
        force=bool(row["force"]),
        attempts=int(row["attempts"]),
        oom_killed=bool(row["oom_killed"]),
        last_error=str(row["last_error"]) if row["last_error"] is not None else None,
        last_exit_code=int(row["last_exit_code"]) if row["last_exit_code"] is not None else None,
        created_at=str(row["created_at"]),
        updated_at=str(row["updated_at"]),
        started_at=str(row["started_at"]) if row["started_at"] is not None else None,
        finished_at=str(row["finished_at"]) if row["finished_at"] is not None else None,
        last_failed_night=(
            str(row["last_failed_night"]) if row["last_failed_night"] is not None else None
        ),
    )


class SeparationQueueStore:
    """SQLite-backed persistent vocal-separation queue (WAL mode, single-worker safe)."""

    def __init__(self, db_path: Path) -> None:
        self.db_path = db_path
        self._initialized = False

    def _connect(self) -> sqlite3.Connection:
        conn = sqlite3.connect(
            self.db_path,
            timeout=_SQLITE_TIMEOUT_SECONDS,
            isolation_level=None,
        )
        conn.row_factory = sqlite3.Row
        conn.execute("PRAGMA journal_mode=WAL;")
        conn.execute("PRAGMA synchronous=NORMAL;")
        conn.execute("PRAGMA busy_timeout=5000;")
        return conn

    def init_db(self) -> None:
        """Create schema if absent."""
        if not self.db_path.parent.is_dir():
            self.db_path.parent.mkdir(parents=True, exist_ok=True)
        conn = self._connect()
        try:
            conn.executescript(
                """
                CREATE TABLE IF NOT EXISTS separation_jobs (
                    song_id TEXT PRIMARY KEY,
                    rel_path TEXT NOT NULL,
                    title TEXT NOT NULL DEFAULT '',
                    artist TEXT NOT NULL DEFAULT '',
                    duration_sec REAL,
                    status TEXT NOT NULL CHECK (status IN ('queued', 'running', 'done', 'failed')),
                    requested_by TEXT NOT NULL,
                    force INTEGER NOT NULL DEFAULT 0,
                    attempts INTEGER NOT NULL DEFAULT 0,
                    oom_killed INTEGER NOT NULL DEFAULT 0,
                    last_error TEXT,
                    last_exit_code INTEGER,
                    created_at TEXT NOT NULL,
                    updated_at TEXT NOT NULL,
                    started_at TEXT,
                    finished_at TEXT,
                    last_failed_night TEXT
                );
                CREATE INDEX IF NOT EXISTS idx_separation_jobs_status_created
                    ON separation_jobs (status, created_at);
                """
            )
            self._initialized = True
        finally:
            conn.close()

    @contextmanager
    def _transaction(self, *, write: bool = False) -> Iterator[sqlite3.Connection]:
        if not self._initialized or not self.db_path.exists():
            self.init_db()
        conn = self._connect()
        try:
            if write:
                conn.execute("BEGIN IMMEDIATE;")
            try:
                yield conn
                if write:
                    conn.execute("COMMIT;")
            except BaseException:
                if write and conn.in_transaction:
                    conn.execute("ROLLBACK;")
                raise
        finally:
            conn.close()

    def enqueue(
        self,
        *,
        song_id: str,
        rel_path: str,
        title: str,
        artist: str,
        duration_sec: float | None,
        requested_by: str,
        force: bool,
    ) -> tuple[SeparationJob, EnqueueAction]:
        """Insert or re-queue a song atomically without interrupting running/queued jobs."""
        now = _now_utc_iso()
        with self._transaction(write=True) as conn:
            assert isinstance(conn, sqlite3.Connection)
            row = conn.execute(
                "SELECT * FROM separation_jobs WHERE song_id = ?",
                (song_id,),
            ).fetchone()
            if row is not None:
                existing = _row_to_job(row)
                if existing.status == "running":
                    return existing, "running"
                if existing.status == "queued":
                    if force and not existing.force:
                        conn.execute(
                            "UPDATE separation_jobs SET force = 1, updated_at = ? "
                            "WHERE song_id = ?",
                            (now, song_id),
                        )
                        refreshed = conn.execute(
                            "SELECT * FROM separation_jobs WHERE song_id = ?",
                            (song_id,),
                        ).fetchone()
                        assert refreshed is not None
                        return _row_to_job(refreshed), "already_queued"
                    return existing, "already_queued"

                conn.execute(
                    """
                    UPDATE separation_jobs
                    SET rel_path = ?,
                        title = ?,
                        artist = ?,
                        duration_sec = ?,
                        status = 'queued',
                        requested_by = ?,
                        force = ?,
                        oom_killed = 0,
                        last_error = NULL,
                        last_exit_code = NULL,
                        created_at = ?,
                        updated_at = ?,
                        started_at = NULL,
                        finished_at = NULL,
                        last_failed_night = NULL
                    WHERE song_id = ?
                    """,
                    (
                        rel_path,
                        title,
                        artist,
                        duration_sec,
                        requested_by,
                        int(force),
                        now,
                        now,
                        song_id,
                    ),
                )
            else:
                conn.execute(
                    """
                    INSERT INTO separation_jobs (
                        song_id, rel_path, title, artist, duration_sec, status,
                        requested_by, force, attempts, oom_killed, last_error,
                        last_exit_code, created_at, updated_at, started_at,
                        finished_at, last_failed_night
                    ) VALUES (
                        ?, ?, ?, ?, ?, 'queued', ?, ?, 0, 0, NULL, NULL, ?, ?, NULL, NULL, NULL
                    )
                    """,
                    (
                        song_id,
                        rel_path,
                        title,
                        artist,
                        duration_sec,
                        requested_by,
                        int(force),
                        now,
                        now,
                    ),
                )
            saved = conn.execute(
                "SELECT * FROM separation_jobs WHERE song_id = ?",
                (song_id,),
            ).fetchone()
            assert saved is not None
            return _row_to_job(saved), "queued"

    def get_job(self, song_id: str) -> SeparationJob | None:
        with self._transaction(write=False) as conn:
            assert isinstance(conn, sqlite3.Connection)
            row = conn.execute(
                "SELECT * FROM separation_jobs WHERE song_id = ?",
                (song_id,),
            ).fetchone()
            return _row_to_job(row) if row is not None else None

    def list_jobs(self, status_filter: JobStatus | None = None) -> list[SeparationJob]:
        with self._transaction(write=False) as conn:
            assert isinstance(conn, sqlite3.Connection)
            if status_filter is not None:
                rows = conn.execute(
                    """
                    SELECT * FROM separation_jobs
                    WHERE status = ?
                    ORDER BY created_at ASC, song_id ASC
                    """,
                    (status_filter,),
                ).fetchall()
            else:
                rows = conn.execute(
                    """
                    SELECT * FROM separation_jobs
                    ORDER BY
                        CASE status
                            WHEN 'running' THEN 0
                            WHEN 'queued' THEN 1
                            WHEN 'failed' THEN 2
                            ELSE 3
                        END,
                        created_at ASC,
                        song_id ASC
                    """
                ).fetchall()
            return [_row_to_job(r) for r in rows]

    def queue_positions(self) -> dict[str, int]:
        with self._transaction(write=False) as conn:
            assert isinstance(conn, sqlite3.Connection)
            rows = conn.execute(
                """
                SELECT song_id FROM separation_jobs
                WHERE status = 'queued'
                ORDER BY created_at ASC, song_id ASC
                """
            ).fetchall()
            return {str(row["song_id"]): idx for idx, row in enumerate(rows, start=1)}

    def counts(self) -> dict[JobStatus, int]:
        result: dict[JobStatus, int] = {"queued": 0, "running": 0, "done": 0, "failed": 0}
        with self._transaction(write=False) as conn:
            assert isinstance(conn, sqlite3.Connection)
            rows = conn.execute(
                "SELECT status, COUNT(*) AS cnt FROM separation_jobs GROUP BY status"
            ).fetchall()
            for row in rows:
                st = row["status"]
                if st in result:
                    result[st] = int(row["cnt"])
        return result

    def cancel_job(self, song_id: str) -> JobStatus | None:
        """Remove a non-running queue entry; raises 409 if currently running."""
        with self._transaction(write=True) as conn:
            assert isinstance(conn, sqlite3.Connection)
            row = conn.execute(
                "SELECT status FROM separation_jobs WHERE song_id = ?",
                (song_id,),
            ).fetchone()
            if row is None:
                return None
            prev: JobStatus = row["status"]
            if prev == "running":
                raise HTTPException(
                    status_code=status.HTTP_409_CONFLICT,
                    detail="Cannot cancel a separation job that is currently running",
                )
            conn.execute("DELETE FROM separation_jobs WHERE song_id = ?", (song_id,))
            return prev

    def recover_stale(self) -> int:
        """Reset any interrupted 'running' jobs back to 'queued' when no worker holds the lock."""
        now = _now_utc_iso()
        with self._transaction(write=True) as conn:
            assert isinstance(conn, sqlite3.Connection)
            cur = conn.execute(
                """
                UPDATE separation_jobs
                SET status = 'queued',
                    started_at = NULL,
                    updated_at = ?,
                    last_error = 'Recovered interrupted running job'
                WHERE status = 'running'
                """,
                (now,),
            )
            return int(cur.rowcount)

    def claim_next(self) -> SeparationJob | None:
        """Atomically claim the oldest queued job for the single nightly worker."""
        now = _now_utc_iso()
        with self._transaction(write=True) as conn:
            assert isinstance(conn, sqlite3.Connection)
            running = conn.execute(
                "SELECT 1 FROM separation_jobs WHERE status = 'running' LIMIT 1"
            ).fetchone()
            if running is not None:
                return None
            row = conn.execute(
                """
                SELECT song_id FROM separation_jobs
                WHERE status = 'queued'
                ORDER BY created_at ASC, song_id ASC
                LIMIT 1
                """
            ).fetchone()
            if row is None:
                return None
            song_id = str(row["song_id"])
            conn.execute(
                """
                UPDATE separation_jobs
                SET status = 'running',
                    attempts = attempts + 1,
                    started_at = ?,
                    updated_at = ?,
                    finished_at = NULL
                WHERE song_id = ? AND status = 'queued'
                """,
                (now, now, song_id),
            )
            claimed = conn.execute(
                "SELECT * FROM separation_jobs WHERE song_id = ?",
                (song_id,),
            ).fetchone()
            return _row_to_job(claimed) if claimed is not None else None

    def mark_done(self, song_id: str) -> bool:
        now = _now_utc_iso()
        with self._transaction(write=True) as conn:
            assert isinstance(conn, sqlite3.Connection)
            cur = conn.execute(
                """
                UPDATE separation_jobs
                SET status = 'done',
                    oom_killed = 0,
                    last_error = NULL,
                    last_exit_code = 0,
                    updated_at = ?,
                    finished_at = ?,
                    last_failed_night = NULL
                WHERE song_id = ?
                """,
                (now, now, song_id),
            )
            return cur.rowcount > 0

    def mark_failed(
        self,
        song_id: str,
        *,
        exit_code: int,
        oom_killed: bool,
        error: str,
        night_date: str | None = None,
    ) -> bool:
        now = _now_utc_iso()
        night = night_date or _today_utc_date()
        clean_err = error.strip()[:500] or f"Worker exited with code {exit_code}"
        with self._transaction(write=True) as conn:
            assert isinstance(conn, sqlite3.Connection)
            cur = conn.execute(
                """
                UPDATE separation_jobs
                SET status = 'failed',
                    oom_killed = ?,
                    last_error = ?,
                    last_exit_code = ?,
                    updated_at = ?,
                    finished_at = ?,
                    last_failed_night = ?
                WHERE song_id = ?
                """,
                (int(oom_killed), clean_err, exit_code, now, now, night, song_id),
            )
            return cur.rowcount > 0

    def requeue(self, song_id: str, *, reason: str) -> bool:
        """Return a cleanly deferred job (e.g. night window closed) to 'queued'."""
        now = _now_utc_iso()
        clean_reason = reason.strip()[:500] or "Deferred to next night window"
        with self._transaction(write=True) as conn:
            assert isinstance(conn, sqlite3.Connection)
            cur = conn.execute(
                """
                UPDATE separation_jobs
                SET status = 'queued',
                    attempts = CASE WHEN attempts > 0 THEN attempts - 1 ELSE 0 END,
                    started_at = NULL,
                    updated_at = ?,
                    last_error = ?
                WHERE song_id = ? AND status = 'running'
                """,
                (now, clean_reason, song_id),
            )
            return cur.rowcount > 0


def get_queue_store(cfg: Settings) -> SeparationQueueStore:
    """Build a SeparationQueueStore rooted in cfg.api_data_dir."""
    return SeparationQueueStore(cfg.api_data_dir / "api.db")


def _get_store_for_request(
    request: Request,
    cfg: Annotated[Settings, Depends(get_app_settings)],
) -> SeparationQueueStore:
    store = getattr(request.app.state, "separation_queue_store", None)
    expected = cfg.api_data_dir / "api.db"
    if isinstance(store, SeparationQueueStore) and store.db_path == expected:
        return store
    created = SeparationQueueStore(expected)
    request.app.state.separation_queue_store = created
    return created


def _storage_unavailable(exc: Exception) -> HTTPException:
    return HTTPException(
        status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
        detail="Karaoke queue storage is unavailable",
    )


def _job_to_response(
    job: SeparationJob,
    *,
    stems_dir: Path,
    positions: dict[str, int],
) -> KaraokeJobResponse:
    stems = inspect_stems(stems_dir, job.song_id)
    return KaraokeJobResponse(
        song_id=job.song_id,
        title=job.title,
        artist=job.artist,
        duration_sec=job.duration_sec,
        status=job.status,
        requested_by=job.requested_by,
        force=job.force,
        attempts=job.attempts,
        oom_killed=job.oom_killed,
        last_error=job.last_error,
        stems_ready=stems.ready,
        queue_position=positions.get(job.song_id) if job.status == "queued" else None,
        created_at=job.created_at,
        updated_at=job.updated_at,
        started_at=job.started_at,
        finished_at=job.finished_at,
    )


@router.post(
    "/queue/{song_id}",
    response_model=KaraokeEnqueueResponse,
    status_code=status.HTTP_202_ACCEPTED,
    responses={
        200: {"model": KaraokeEnqueueResponse},
        202: {"model": KaraokeEnqueueResponse},
    },
)
async def enqueue_separation(
    song_id: str,
    request: Request,
    user: Annotated[AuthenticatedUser, Depends(get_current_user)],
    cfg: Annotated[Settings, Depends(get_app_settings)],
    client: Annotated[httpx.AsyncClient, Depends(get_http_client)],
    store: Annotated[SeparationQueueStore, Depends(_get_store_for_request)],
    force: Annotated[bool, Query()] = False,
    payload: Annotated[KaraokeQueueRequest | None, Body()] = None,
) -> KaraokeEnqueueResponse | JSONResponse:
    """Queue a song for nightly vocal separation (never executes separation inline)."""
    clean_id = validate_karaoke_song_id(song_id)
    effective_force = force
    if payload is not None and payload.force is not None:
        effective_force = payload.force

    creds = extract_credentials(request)
    jwt_cache = get_jwt_cache(request)
    song, root, audio_path, _lrc_path = await resolve_navidrome_song_and_paths(
        clean_id, creds, cfg, client, jwt_cache
    )
    rel_path = audio_path.relative_to(root).as_posix()

    stems = inspect_stems(cfg.api_stems_dir, clean_id)
    if stems.ready and not effective_force:
        ready_body = KaraokeEnqueueResponse(
            song_id=clean_id,
            status="ready",
            queued=False,
            already_queued=False,
            stems_ready=True,
            title=song.title,
            artist=song.artist,
            window_start_utc=cfg.separation_window_start,
            window_end_utc=cfg.separation_window_end,
            message="Stems already exist for this track; pass force=true to re-queue.",
        )
        return JSONResponse(status_code=status.HTTP_200_OK, content=ready_body.model_dump())

    try:
        job, action = store.enqueue(
            song_id=clean_id,
            rel_path=rel_path,
            title=song.title,
            artist=song.artist,
            duration_sec=song.duration,
            requested_by=user.username,
            force=effective_force,
        )
        positions = store.queue_positions()
    except (OSError, sqlite3.Error) as exc:
        raise _storage_unavailable(exc) from exc

    if action == "running":
        running_body = KaraokeEnqueueResponse(
            song_id=clean_id,
            status="running",
            queued=False,
            already_queued=True,
            stems_ready=stems.ready,
            title=job.title,
            artist=job.artist,
            requested_by=job.requested_by,
            window_start_utc=cfg.separation_window_start,
            window_end_utc=cfg.separation_window_end,
            message="Track is currently being separated.",
        )
        return JSONResponse(status_code=status.HTTP_200_OK, content=running_body.model_dump())

    if action == "already_queued":
        dup_body = KaraokeEnqueueResponse(
            song_id=clean_id,
            status="queued",
            queued=False,
            already_queued=True,
            stems_ready=stems.ready,
            queue_position=positions.get(clean_id),
            title=job.title,
            artist=job.artist,
            requested_by=job.requested_by,
            window_start_utc=cfg.separation_window_start,
            window_end_utc=cfg.separation_window_end,
            message=(
                f"Track is already queued for the nightly separation window "
                f"({cfg.separation_window_start}-{cfg.separation_window_end} UTC)."
            ),
        )
        return JSONResponse(status_code=status.HTTP_200_OK, content=dup_body.model_dump())

    return KaraokeEnqueueResponse(
        song_id=clean_id,
        status="queued",
        queued=True,
        already_queued=False,
        stems_ready=stems.ready,
        queue_position=positions.get(clean_id),
        title=job.title,
        artist=job.artist,
        requested_by=job.requested_by,
        window_start_utc=cfg.separation_window_start,
        window_end_utc=cfg.separation_window_end,
        message=(
            f"Queued for nightly vocal separation "
            f"({cfg.separation_window_start}-{cfg.separation_window_end} UTC)."
        ),
    )


@router.get("/queue", response_model=KaraokeQueueListResponse)
def list_separation_queue(
    _user: Annotated[AuthenticatedUser, Depends(get_current_user)],
    cfg: Annotated[Settings, Depends(get_app_settings)],
    store: Annotated[SeparationQueueStore, Depends(_get_store_for_request)],
    job_status: Annotated[JobStatus | None, Query(alias="status")] = None,
) -> KaraokeQueueListResponse:
    """List vocal-separation queue jobs and status counts."""
    try:
        jobs = store.list_jobs(status_filter=job_status)
        positions = store.queue_positions()
        counts = store.counts()
    except (OSError, sqlite3.Error) as exc:
        raise _storage_unavailable(exc) from exc

    return KaraokeQueueListResponse(
        jobs=[
            _job_to_response(job, stems_dir=cfg.api_stems_dir, positions=positions) for job in jobs
        ],
        queued_count=counts["queued"],
        running_count=counts["running"],
        done_count=counts["done"],
        failed_count=counts["failed"],
        window_start_utc=cfg.separation_window_start,
        window_end_utc=cfg.separation_window_end,
    )


@router.get("/status/{song_id}", response_model=KaraokeStatusResponse)
def get_karaoke_status(
    song_id: str,
    _user: Annotated[AuthenticatedUser, Depends(get_current_user)],
    cfg: Annotated[Settings, Depends(get_app_settings)],
    store: Annotated[SeparationQueueStore, Depends(_get_store_for_request)],
) -> KaraokeStatusResponse:
    """Return stem availability and queue status for a song ID."""
    clean_id = validate_karaoke_song_id(song_id)
    try:
        job = store.get_job(clean_id)
        positions = store.queue_positions() if job is not None and job.status == "queued" else {}
    except (OSError, sqlite3.Error) as exc:
        raise _storage_unavailable(exc) from exc

    stems = inspect_stems(cfg.api_stems_dir, clean_id)
    effective: EffectiveKaraokeStatus
    if job is not None and job.status == "running":
        effective = "running"
    elif job is not None and job.status == "queued":
        effective = "queued"
    elif stems.ready:
        effective = "ready"
    elif job is not None and job.status == "failed":
        effective = "failed"
    else:
        effective = "not_queued"

    return KaraokeStatusResponse(
        song_id=clean_id,
        status=effective,
        stems_ready=stems.ready,
        queue_position=positions.get(clean_id) if effective == "queued" else None,
        title=job.title if job is not None else None,
        artist=job.artist if job is not None else None,
        requested_by=job.requested_by if job is not None else None,
        attempts=job.attempts if job is not None else 0,
        oom_killed=job.oom_killed if job is not None else False,
        last_error=job.last_error if job is not None else None,
        instrumental_bytes=stems.instrumental_bytes,
        vocals_bytes=stems.vocals_bytes,
        model=stems.model,
        stems_created_at=stems.created_utc,
        updated_at=job.updated_at if job is not None else stems.created_utc,
        window_start_utc=cfg.separation_window_start,
        window_end_utc=cfg.separation_window_end,
    )


@router.delete("/queue/{song_id}", response_model=KaraokeCancelResponse)
def cancel_separation(
    song_id: str,
    _user: Annotated[AuthenticatedUser, Depends(get_current_user)],
    store: Annotated[SeparationQueueStore, Depends(_get_store_for_request)],
) -> KaraokeCancelResponse:
    """Remove a queued, failed, or done entry from the separation queue."""
    clean_id = validate_karaoke_song_id(song_id)
    try:
        previous = store.cancel_job(clean_id)
    except HTTPException:
        raise
    except (OSError, sqlite3.Error) as exc:
        raise _storage_unavailable(exc) from exc

    if previous is None:
        raise HTTPException(
            status_code=status.HTTP_404_NOT_FOUND,
            detail="Song is not in the separation queue",
        )
    return KaraokeCancelResponse(song_id=clean_id, removed=True, previous_status=previous)


def _run_cli(argv: list[str] | None = None) -> int:
    """Internal queue CLI invoked via `docker exec -u 10002:10002 music-api`."""
    parser = argparse.ArgumentParser(description="Separation queue SQLite CLI")
    sub = parser.add_subparsers(dest="cmd", required=True)
    sub.add_parser("init", help="Initialize the SQLite queue schema")
    sub.add_parser("recover-stale", help="Reset interrupted running jobs back to queued")
    sub.add_parser("claim-next", help="Claim the next queued job and print JSON")
    sub.add_parser("queue-count", help="Print count of queued jobs")

    p_done = sub.add_parser("mark-done", help="Mark a job done after verifying stems")
    p_done.add_argument("--song-id", required=True)

    p_fail = sub.add_parser("mark-failed", help="Mark a job failed (no same-night auto-retry)")
    p_fail.add_argument("--song-id", required=True)
    p_fail.add_argument("--exit-code", type=int, required=True)
    p_fail.add_argument("--oom", action="store_true")
    p_fail.add_argument("--error", required=True)

    p_requeue = sub.add_parser("requeue", help="Return a cleanly deferred job to queued")
    p_requeue.add_argument("--song-id", required=True)
    p_requeue.add_argument("--reason", default="Deferred to next night window")

    args = parser.parse_args(argv)
    cfg = get_settings()
    store = get_queue_store(cfg)

    if args.cmd == "init":
        store.init_db()
        return 0
    if args.cmd == "recover-stale":
        recovered = store.recover_stale()
        print(recovered)
        return 0
    if args.cmd == "queue-count":
        print(store.counts()["queued"])
        return 0
    if args.cmd == "claim-next":
        job = store.claim_next()
        if job is None:
            return 0
        print(
            json.dumps(
                {
                    "song_id": job.song_id,
                    "rel_path": job.rel_path,
                    "force": job.force,
                    "attempts": job.attempts,
                }
            )
        )
        return 0
    if args.cmd == "mark-done":
        stems = inspect_stems(cfg.api_stems_dir, args.song_id)
        if not stems.ready:
            print(f"stems missing or incomplete for {args.song_id}", file=sys.stderr)
            return 2
        store.mark_done(args.song_id)
        return 0
    if args.cmd == "mark-failed":
        store.mark_failed(
            args.song_id,
            exit_code=args.exit_code,
            oom_killed=bool(args.oom),
            error=args.error,
        )
        return 0
    if args.cmd == "requeue":
        store.requeue(args.song_id, reason=args.reason)
        return 0
    return 2


if __name__ == "__main__":
    raise SystemExit(_run_cli())
