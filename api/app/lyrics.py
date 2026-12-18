"""Synced lyrics lookup (LRCLIB), local .lrc storage, and /lyrics endpoints."""

import asyncio
import hashlib
import os
import re
import tempfile
from collections import OrderedDict
from dataclasses import dataclass
from datetime import UTC, datetime
from pathlib import Path, PurePosixPath
from typing import Annotated, Any, Literal
from urllib.parse import quote

import httpx
from fastapi import APIRouter, Body, Depends, HTTPException, Query, Request, status
from fastapi.responses import JSONResponse
from pydantic import BaseModel, Field

from app.auth import (
    AuthenticatedUser,
    SubsonicCredentials,
    build_subsonic_params,
    extract_credentials,
    get_app_settings,
    get_current_user,
    get_http_client,
)
from app.config import Settings
from app.ingest import ALLOWED_AUDIO_EXTENSIONS, trigger_navidrome_scan

_MAX_SONG_ID_LEN = 256
_MAX_LRC_BYTES = 512 * 1024
_MAX_MANUAL_LRC_BYTES = 256 * 1024
_MAX_JWT_CACHE_ENTRIES = 16
_UNKNOWN_TAGS = frozenset(
    {"[unknown artist]", "[unknown album]", "unknown artist", "unknown album"}
)
_LRC_TIMESTAMP_RE = re.compile(r"^\s*\[\d{1,3}:\d{2}(?:[.:]\d{1,3})?\]", re.MULTILINE)
_TOKEN_RE = re.compile(r"[^\W_]+", re.UNICODE)

SavedLyricsStatus = Literal["synced", "plain"]
LocalLyricsStatus = Literal["synced", "plain", "missing"]
FetchLyricsStatus = Literal["synced", "plain", "instrumental", "not_found", "exists"]

router = APIRouter(prefix="/lyrics", tags=["lyrics"])


@dataclass(frozen=True, slots=True)
class SongMetadata:
    """Track metadata and filesystem path returned by Navidrome."""

    song_id: str
    path: str
    title: str
    artist: str
    album: str
    duration: float | None


class NavidromeJwtCache:
    """Bounded in-memory cache of Navidrome native API JWTs keyed by credential digest."""

    def __init__(self, max_entries: int = _MAX_JWT_CACHE_ENTRIES) -> None:
        self._max_entries = max_entries
        self._tokens: OrderedDict[tuple[str, str], str] = OrderedDict()
        self._lock = asyncio.Lock()

    async def get(self, key: tuple[str, str]) -> str | None:
        """Return a cached JWT for key, or None if absent."""
        async with self._lock:
            token = self._tokens.get(key)
            if token is not None:
                self._tokens.move_to_end(key)
            return token

    async def set(self, key: tuple[str, str], token: str) -> None:
        """Store or refresh a JWT for key (stripping any optional Bearer prefix)."""
        cleaned = _strip_bearer_prefix(token)
        if not cleaned:
            return
        async with self._lock:
            self._tokens[key] = cleaned
            self._tokens.move_to_end(key)
            while len(self._tokens) > self._max_entries:
                self._tokens.popitem(last=False)

    async def invalidate(self, key: tuple[str, str], expected_token: str | None = None) -> None:
        """Remove a cached JWT if it still matches expected_token (or unconditionally if None)."""
        async with self._lock:
            current = self._tokens.get(key)
            if current is None:
                return
            if expected_token is None or current == _strip_bearer_prefix(expected_token):
                del self._tokens[key]


def _strip_bearer_prefix(raw: str) -> str:
    cleaned = raw.strip()
    if cleaned.lower().startswith("bearer "):
        return cleaned[7:].strip()
    return cleaned


def _jwt_cache_key(username: str, password: str) -> tuple[str, str]:
    digest = hashlib.sha256(password.encode("utf-8")).hexdigest()
    return username, digest


def get_jwt_cache(request: Request) -> NavidromeJwtCache:
    """Retrieve the app-scoped NavidromeJwtCache, creating one lazily if absent."""
    cache = getattr(request.app.state, "navidrome_jwt_cache", None)
    if isinstance(cache, NavidromeJwtCache):
        return cache
    created = NavidromeJwtCache()
    request.app.state.navidrome_jwt_cache = created
    return created


@dataclass(frozen=True, slots=True)
class LrclibMatch:
    """Normalized lyrics candidate returned by LRCLIB."""

    lrclib_id: int | None
    track_name: str
    artist_name: str
    album_name: str
    duration: float | None
    instrumental: bool
    synced_lyrics: str | None
    plain_lyrics: str | None

    @property
    def quality_rank(self) -> int:
        if self.synced_lyrics:
            return 2
        if self.plain_lyrics:
            return 1
        return 0 if self.instrumental else -1


@dataclass(frozen=True, slots=True)
class LocalLyrics:
    """State of a local .lrc sidecar file beside an audio track."""

    status: LocalLyricsStatus
    lrc_path: str | None
    content: str | None
    size_bytes: int
    updated_at: str | None


class LyricsReadResponse(BaseModel):
    """Response payload for reading local lyrics for a song."""

    song_id: str
    status: LocalLyricsStatus
    lrc_path: str | None = None
    content: str | None = None
    size_bytes: int = 0
    updated_at: str | None = None


class LyricsSaveRequest(BaseModel):
    """Request payload for saving manually edited or synced lyrics."""

    content: str = Field(..., description="UTF-8 lyrics text (plain or LRC-timestamped).")
    overwrite: bool = Field(
        default=True,
        description="Replace an existing .lrc file when true; return 409 when false.",
    )
    allow_downgrade: bool = Field(
        default=False,
        description="Allow overwriting an existing synced .lrc file with plain text.",
    )
    full_scan: bool = Field(
        default=False,
        description="Trigger a full Navidrome scan instead of an incremental scan.",
    )


class LyricsSaveResponse(BaseModel):
    """Response payload for saving manually edited or synced lyrics."""

    song_id: str
    status: SavedLyricsStatus
    saved: bool = True
    overwritten: bool = False
    existing_status: LocalLyricsStatus = "missing"
    lrc_path: str
    size_bytes: int
    updated_at: str
    saved_by: str
    scan_triggered: bool = False
    scanning: bool = False
    scan_count: int | None = None


class LyricsFetchRequest(BaseModel):
    """Optional request body overrides for fetching lyrics from LRCLIB."""

    force: bool | None = None
    artist: str | None = None
    title: str | None = None
    album: str | None = None
    duration: float | None = Field(default=None, gt=0.0, le=86400.0)
    full_scan: bool = False


class LyricsFetchResponse(BaseModel):
    """Response payload for fetching lyrics from LRCLIB."""

    song_id: str
    status: FetchLyricsStatus
    saved: bool = False
    overwritten: bool = False
    preserved_existing: bool = False
    existing_status: LocalLyricsStatus = "missing"
    instrumental: bool = False
    source: str | None = None
    lrc_path: str | None = None
    size_bytes: int = 0
    synced_lyrics: str | None = None
    plain_lyrics: str | None = None
    lrclib_id: int | None = None
    matched_artist: str | None = None
    matched_track: str | None = None
    matched_album: str | None = None
    matched_duration: float | None = None
    fetched_by: str | None = None
    scan_triggered: bool = False
    scanning: bool = False
    scan_count: int | None = None
    message: str | None = None


def _clean_tag(raw: Any) -> str:
    if not isinstance(raw, str):
        return ""
    cleaned = raw.replace("\ufeff", "").strip()
    if not cleaned or cleaned.casefold() in _UNKNOWN_TAGS:
        return ""
    return cleaned


def _parse_duration(raw: Any) -> float | None:
    if isinstance(raw, bool):
        return None
    if isinstance(raw, (int, float)) and raw > 0:
        return float(raw)
    return None


def _normalize_text(value: str) -> str:
    return " ".join(value.replace("\ufeff", "").casefold().split())


def _text_matches(expected: str, candidate: str) -> tuple[bool, bool]:
    """Return (matches, exact) comparing normalized track/artist names."""
    norm_exp = _normalize_text(expected)
    norm_cand = _normalize_text(candidate)
    if not norm_exp or not norm_cand:
        return False, False
    if norm_exp == norm_cand:
        return True, True
    if norm_exp in norm_cand or norm_cand in norm_exp:
        return True, False
    exp_tokens = set(_TOKEN_RE.findall(norm_exp))
    cand_tokens = set(_TOKEN_RE.findall(norm_cand))
    if not exp_tokens or not cand_tokens:
        return False, False
    overlap = len(exp_tokens & cand_tokens)
    min_len = min(len(exp_tokens), len(cand_tokens))
    return overlap / min_len >= 0.5, False


def _has_synced_timestamps(content: str) -> bool:
    return bool(_LRC_TIMESTAMP_RE.search(content))


def _classify_lyrics(content: str) -> SavedLyricsStatus:
    """Classify non-empty lyrics content as synced or plain."""
    return "synced" if _has_synced_timestamps(content) else "plain"


def _format_mtime(mtime: float) -> str:
    return datetime.fromtimestamp(mtime, tz=UTC).isoformat()


def _normalize_lrc_content(content: str) -> str:
    cleaned = content.replace("\r\n", "\n").replace("\r", "\n").lstrip("\ufeff")
    return cleaned.rstrip("\n") + "\n"


def _prepare_manual_lrc_content(raw_content: str) -> str:
    """Validate and normalize manually submitted UTF-8 lyrics text."""
    try:
        raw_size = len(raw_content.encode("utf-8"))
    except UnicodeEncodeError as exc:
        raise HTTPException(
            status_code=status.HTTP_400_BAD_REQUEST,
            detail="Lyrics content must be valid UTF-8",
        ) from exc
    if raw_size > _MAX_MANUAL_LRC_BYTES:
        raise HTTPException(
            status_code=status.HTTP_413_CONTENT_TOO_LARGE,
            detail=f"Lyrics content exceeds maximum allowed size ({_MAX_MANUAL_LRC_BYTES} bytes)",
        )
    if "\x00" in raw_content:
        raise HTTPException(
            status_code=status.HTTP_400_BAD_REQUEST,
            detail="Lyrics content must not contain null bytes",
        )
    normalized = _normalize_lrc_content(raw_content)
    if not normalized.strip():
        raise HTTPException(
            status_code=status.HTTP_400_BAD_REQUEST,
            detail="Lyrics content must not be empty",
        )
    if len(normalized.encode("utf-8")) > _MAX_MANUAL_LRC_BYTES:
        raise HTTPException(
            status_code=status.HTTP_413_CONTENT_TOO_LARGE,
            detail=f"Lyrics content exceeds maximum allowed size ({_MAX_MANUAL_LRC_BYTES} bytes)",
        )
    return normalized


def _manual_exists_detail(local: LocalLyrics) -> str:
    if local.status == "missing":
        return "An existing .lrc entry blocks creation; set overwrite=true to replace it."
    return f"Existing {local.status} .lrc file already exists; set overwrite=true to replace it."


def validate_song_id(raw_song_id: str) -> str:
    """Validate a Subsonic song ID path parameter."""
    song_id = raw_song_id.strip()
    if (
        not song_id
        or len(song_id) > _MAX_SONG_ID_LEN
        or "/" in song_id
        or "\\" in song_id
        or any(ord(ch) < 32 or ord(ch) == 127 for ch in song_id)
    ):
        raise HTTPException(
            status_code=status.HTTP_400_BAD_REQUEST,
            detail="Invalid song ID",
        )
    return song_id


def _candidate_native_logins(
    settings: Settings,
    creds: SubsonicCredentials,
) -> list[tuple[str, str]]:
    """Return ordered (username, password) pairs for Navidrome native /auth/login."""
    candidates: list[tuple[str, str]] = []
    admin_user = settings.navidrome_admin_user.strip()
    admin_pass = settings.navidrome_admin_password.get_secret_value()
    if admin_user and admin_pass and admin_user != "changeme" and admin_pass != "changeme":
        candidates.append((admin_user, admin_pass))
    if creds.password is not None:
        caller = (creds.username, creds.password)
        if caller not in candidates:
            candidates.append(caller)
    return candidates


async def _native_login(
    username: str,
    password: str,
    settings: Settings,
    http_client: httpx.AsyncClient,
) -> str | None:
    """Authenticate against Navidrome POST /auth/login; returns None on 401/403."""
    url = f"{settings.api_navidrome_url.rstrip('/')}/auth/login"
    try:
        response = await http_client.post(
            url,
            json={"username": username, "password": password},
            headers={"Accept": "application/json"},
            timeout=settings.api_navidrome_timeout_seconds,
        )
    except httpx.HTTPError as exc:
        raise HTTPException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            detail="Navidrome service unavailable",
        ) from exc

    if response.status_code in (401, 403):
        return None
    if response.status_code >= 500:
        raise HTTPException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            detail="Navidrome service unavailable",
        )
    if response.status_code != 200:
        raise HTTPException(
            status_code=status.HTTP_502_BAD_GATEWAY,
            detail="Unexpected response from Navidrome login",
        )

    try:
        payload = response.json()
        raw_token = payload["token"]
    except (ValueError, KeyError, TypeError) as exc:
        raise HTTPException(
            status_code=status.HTTP_502_BAD_GATEWAY,
            detail="Invalid response from Navidrome login",
        ) from exc

    if not isinstance(raw_token, str) or not raw_token.strip():
        raise HTTPException(
            status_code=status.HTTP_502_BAD_GATEWAY,
            detail="Navidrome login response missing token",
        )
    return _strip_bearer_prefix(raw_token)


def _is_native_not_found(response: httpx.Response) -> bool:
    if response.status_code == 404:
        return True
    if response.status_code == 500:
        try:
            payload = response.json()
        except ValueError:
            return False
        error_text = payload.get("error") if isinstance(payload, dict) else None
        return isinstance(error_text, str) and "data not found" in error_text.lower()
    return False


async def _fetch_native_song_with_token(
    song_url: str,
    token: str,
    settings: Settings,
    http_client: httpx.AsyncClient,
) -> httpx.Response:
    try:
        return await http_client.get(
            song_url,
            headers={
                "X-Nd-Authorization": f"Bearer {token}",
                "Accept": "application/json",
            },
            timeout=settings.api_navidrome_timeout_seconds,
        )
    except httpx.HTTPError as exc:
        raise HTTPException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            detail="Navidrome service unavailable",
        ) from exc


async def get_navidrome_song_native(
    song_id: str,
    login_creds: list[tuple[str, str]],
    settings: Settings,
    http_client: httpx.AsyncClient,
    jwt_cache: NavidromeJwtCache,
) -> SongMetadata | None:
    """Fetch a song's real path via Navidrome native GET /api/song/{id} with JWT caching."""
    song_url = f"{settings.api_navidrome_url.rstrip('/')}/api/song/{quote(song_id, safe='')}"
    for username, password in login_creds:
        cache_key = _jwt_cache_key(username, password)
        token = await jwt_cache.get(cache_key)
        used_cached = token is not None
        if token is None:
            token = await _native_login(username, password, settings, http_client)
            if token is None:
                continue
            await jwt_cache.set(cache_key, token)

        response = await _fetch_native_song_with_token(song_url, token, settings, http_client)
        if response.status_code == 401 and used_cached:
            await jwt_cache.invalidate(cache_key, expected_token=token)
            token = await _native_login(username, password, settings, http_client)
            if token is None:
                continue
            await jwt_cache.set(cache_key, token)
            response = await _fetch_native_song_with_token(song_url, token, settings, http_client)

        rotated = response.headers.get("x-nd-authorization")
        if rotated and response.status_code not in (401, 403):
            await jwt_cache.set(cache_key, rotated)

        if response.status_code in (401, 403):
            await jwt_cache.invalidate(cache_key, expected_token=token)
            continue
        if _is_native_not_found(response):
            raise HTTPException(
                status_code=status.HTTP_404_NOT_FOUND,
                detail="Song not found in Navidrome",
            )
        if response.status_code >= 500:
            raise HTTPException(
                status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
                detail="Navidrome service unavailable",
            )
        if response.status_code != 200:
            raise HTTPException(
                status_code=status.HTTP_502_BAD_GATEWAY,
                detail="Unexpected response from Navidrome song API",
            )

        try:
            song = response.json()
        except ValueError as exc:
            raise HTTPException(
                status_code=status.HTTP_502_BAD_GATEWAY,
                detail="Invalid response from Navidrome song API",
            ) from exc

        if not isinstance(song, dict) or not isinstance(song.get("path"), str):
            raise HTTPException(
                status_code=status.HTTP_502_BAD_GATEWAY,
                detail="Navidrome song API response missing track path",
            )

        return SongMetadata(
            song_id=song_id,
            path=song["path"],
            title=_clean_tag(song.get("title")),
            artist=_clean_tag(song.get("artist")),
            album=_clean_tag(song.get("album")),
            duration=_parse_duration(song.get("duration")),
        )

    return None


async def get_navidrome_song_subsonic(
    song_id: str,
    creds: SubsonicCredentials,
    settings: Settings,
    http_client: httpx.AsyncClient,
) -> SongMetadata:
    """Fetch a song's metadata and path from Navidrome Subsonic getSong.view."""
    url = f"{settings.api_navidrome_url.rstrip('/')}/rest/getSong.view"
    params = build_subsonic_params(creds, settings, extra={"id": song_id})
    try:
        response = await http_client.get(
            url,
            params=params,
            timeout=settings.api_navidrome_timeout_seconds,
        )
    except httpx.HTTPError as exc:
        raise HTTPException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            detail="Navidrome service unavailable",
        ) from exc

    if response.status_code in (401, 403):
        raise HTTPException(
            status_code=status.HTTP_401_UNAUTHORIZED,
            detail="Invalid Navidrome credentials",
        )
    if response.status_code >= 500:
        raise HTTPException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            detail="Navidrome service unavailable",
        )
    if response.status_code != 200:
        raise HTTPException(
            status_code=status.HTTP_502_BAD_GATEWAY,
            detail="Unexpected response from Navidrome getSong",
        )

    try:
        payload = response.json()
        subsonic = payload["subsonic-response"]
        subsonic_status = subsonic["status"]
    except (ValueError, KeyError, TypeError) as exc:
        raise HTTPException(
            status_code=status.HTTP_502_BAD_GATEWAY,
            detail="Invalid response from Navidrome getSong",
        ) from exc

    if subsonic_status != "ok":
        raw_error = subsonic.get("error")
        err_code = raw_error.get("code") if isinstance(raw_error, dict) else None
        if err_code == 70:
            raise HTTPException(
                status_code=status.HTTP_404_NOT_FOUND,
                detail="Song not found in Navidrome",
            )
        if err_code == 40:
            raise HTTPException(
                status_code=status.HTTP_401_UNAUTHORIZED,
                detail="Invalid Navidrome credentials",
            )
        if err_code == 50:
            raise HTTPException(
                status_code=status.HTTP_403_FORBIDDEN,
                detail="Not authorized to access this song",
            )
        raise HTTPException(
            status_code=status.HTTP_502_BAD_GATEWAY,
            detail="Navidrome rejected getSong request",
        )

    song = subsonic.get("song")
    if not isinstance(song, dict) or not isinstance(song.get("path"), str):
        raise HTTPException(
            status_code=status.HTTP_502_BAD_GATEWAY,
            detail="Navidrome getSong response missing track path",
        )

    return SongMetadata(
        song_id=song_id,
        path=song["path"],
        title=_clean_tag(song.get("title")),
        artist=_clean_tag(song.get("artist")),
        album=_clean_tag(song.get("album")),
        duration=_parse_duration(song.get("duration")),
    )


def normalize_navidrome_song_path(raw_song_path: str, music_dir: Path) -> str:
    """Strip a matching leading music_dir prefix while rejecting traversal segments."""
    if not raw_song_path.startswith("/") or "\x00" in raw_song_path or "\\" in raw_song_path:
        return raw_song_path
    segments = raw_song_path.split("/")[1:]
    if not segments or any(part in ("", ".", "..") for part in segments):
        return raw_song_path

    candidate = PurePosixPath(raw_song_path)
    roots = [PurePosixPath(music_dir.as_posix())]
    if music_dir.exists():
        resolved_root = PurePosixPath(music_dir.resolve().as_posix())
        if resolved_root not in roots:
            roots.append(resolved_root)

    for root in roots:
        if candidate.is_relative_to(root) and candidate != root:
            return candidate.relative_to(root).as_posix()
    return raw_song_path


async def get_navidrome_song(
    song_id: str,
    creds: SubsonicCredentials,
    settings: Settings,
    http_client: httpx.AsyncClient,
    jwt_cache: NavidromeJwtCache | None = None,
) -> tuple[SongMetadata, bool]:
    """Fetch song metadata; prefers Navidrome native API, returning (song, used_native)."""
    login_creds = _candidate_native_logins(settings, creds)
    if login_creds:
        cache = jwt_cache or NavidromeJwtCache()
        native_song = await get_navidrome_song_native(
            song_id=song_id,
            login_creds=login_creds,
            settings=settings,
            http_client=http_client,
            jwt_cache=cache,
        )
        if native_song is not None:
            return native_song, True

    subsonic_song = await get_navidrome_song_subsonic(song_id, creds, settings, http_client)
    return subsonic_song, False


async def resolve_navidrome_song_and_paths(
    song_id: str,
    creds: SubsonicCredentials,
    settings: Settings,
    http_client: httpx.AsyncClient,
    jwt_cache: NavidromeJwtCache,
) -> tuple[SongMetadata, Path, Path, Path]:
    """Resolve song metadata and verified on-disk (root, audio_path, lrc_path)."""
    song, used_native = await get_navidrome_song(song_id, creds, settings, http_client, jwt_cache)
    normalized = normalize_navidrome_song_path(song.path, settings.api_music_dir)
    try:
        root, audio_path, lrc_path = resolve_song_paths(settings.api_music_dir, normalized)
    except HTTPException as exc:
        if not used_native and exc.status_code == status.HTTP_404_NOT_FOUND:
            raise HTTPException(
                status_code=status.HTTP_502_BAD_GATEWAY,
                detail=(
                    "Unable to resolve real audio file path from Navidrome: native API login is "
                    "unavailable and Subsonic returned a path missing under the music library"
                ),
            ) from exc
        raise
    return song, root, audio_path, lrc_path


def resolve_song_paths(music_dir: Path, raw_song_path: str) -> tuple[Path, Path, Path]:
    """Resolve (library_root, audio_path, lrc_path) strictly contained in music_dir."""
    if not music_dir.is_dir():
        raise HTTPException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            detail="Music library directory is unavailable",
        )
    if not raw_song_path or "\x00" in raw_song_path or "\\" in raw_song_path:
        raise HTTPException(
            status_code=status.HTTP_400_BAD_REQUEST,
            detail="Invalid track path",
        )

    raw_segments = raw_song_path.split("/")
    posix_rel = PurePosixPath(raw_song_path)
    if posix_rel.is_absolute() or not posix_rel.parts:
        raise HTTPException(
            status_code=status.HTTP_400_BAD_REQUEST,
            detail="Track path must be relative to library root",
        )
    if any(part in ("", ".", "..") for part in raw_segments) or any(
        part in ("", ".", "..") for part in posix_rel.parts
    ):
        raise HTTPException(
            status_code=status.HTTP_400_BAD_REQUEST,
            detail="Track path traversal is not allowed",
        )

    root = music_dir.resolve(strict=True)
    candidate = root.joinpath(*posix_rel.parts)
    resolved_audio = candidate.resolve(strict=False)
    resolved_parent = candidate.parent.resolve(strict=False)
    if (
        not resolved_audio.is_relative_to(root)
        or not resolved_parent.is_relative_to(root)
        or resolved_audio == root
    ):
        raise HTTPException(
            status_code=status.HTTP_400_BAD_REQUEST,
            detail="Track path escapes music library root",
        )

    if not candidate.exists() or not resolved_audio.is_file():
        raise HTTPException(
            status_code=status.HTTP_404_NOT_FOUND,
            detail="Audio file not found in music library",
        )

    if resolved_audio.suffix.lower() not in ALLOWED_AUDIO_EXTENSIONS:
        raise HTTPException(
            status_code=status.HTTP_400_BAD_REQUEST,
            detail="Resolved file is not a supported audio track",
        )

    lrc_path = candidate.with_suffix(".lrc")
    if lrc_path == candidate or not lrc_path.parent.resolve(strict=False).is_relative_to(root):
        raise HTTPException(
            status_code=status.HTTP_400_BAD_REQUEST,
            detail="Lyrics path escapes music library root",
        )
    if lrc_path.is_symlink() and not lrc_path.resolve(strict=False).is_relative_to(root):
        raise HTTPException(
            status_code=status.HTTP_400_BAD_REQUEST,
            detail="Lyrics symlink escapes music library root",
        )
    if lrc_path.is_dir():
        raise HTTPException(
            status_code=status.HTTP_409_CONFLICT,
            detail="Lyrics path is a directory",
        )

    return root, candidate, lrc_path


def read_local_lyrics(root: Path, lrc_path: Path) -> LocalLyrics:
    """Read an existing .lrc sidecar file and classify it as synced, plain, or missing."""
    if lrc_path.is_symlink() and not lrc_path.resolve(strict=False).is_relative_to(root):
        raise HTTPException(
            status_code=status.HTTP_400_BAD_REQUEST,
            detail="Lyrics symlink escapes music library root",
        )
    if not lrc_path.exists():
        return LocalLyrics(
            status="missing",
            lrc_path=None,
            content=None,
            size_bytes=0,
            updated_at=None,
        )
    if not lrc_path.is_file():
        raise HTTPException(
            status_code=status.HTTP_409_CONFLICT,
            detail="Lyrics path is not a regular file",
        )

    try:
        stat_result = lrc_path.stat()
        if stat_result.st_size > _MAX_LRC_BYTES:
            raise HTTPException(
                status_code=status.HTTP_422_UNPROCESSABLE_CONTENT,
                detail="Lyrics file exceeds maximum supported size",
            )
        raw_bytes = lrc_path.read_bytes()
    except OSError as exc:
        raise HTTPException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            detail="Unable to read lyrics file",
        ) from exc

    try:
        content = raw_bytes.decode("utf-8").lstrip("\ufeff")
    except UnicodeDecodeError as exc:
        raise HTTPException(
            status_code=status.HTTP_422_UNPROCESSABLE_CONTENT,
            detail="Lyrics file is not valid UTF-8",
        ) from exc

    rel_path = lrc_path.relative_to(root).as_posix()
    updated_at = _format_mtime(stat_result.st_mtime)
    lyrics_status: LocalLyricsStatus = _classify_lyrics(content)
    return LocalLyrics(
        status=lyrics_status,
        lrc_path=rel_path,
        content=content,
        size_bytes=len(raw_bytes),
        updated_at=updated_at,
    )


def write_lrc_atomic(
    lrc_path: Path,
    content: str,
    *,
    force: bool,
    max_bytes: int = _MAX_LRC_BYTES,
    too_large_status: int = status.HTTP_502_BAD_GATEWAY,
    too_large_detail: str = "LRCLIB lyrics payload exceeds maximum allowed size",
) -> tuple[str, int, bool]:
    """Atomically write UTF-8 .lrc content beside the audio file."""
    normalized = _normalize_lrc_content(content)
    data = normalized.encode("utf-8")
    if len(data) > max_bytes:
        raise HTTPException(
            status_code=too_large_status,
            detail=too_large_detail,
        )
    if lrc_path.is_dir():
        raise HTTPException(
            status_code=status.HTTP_409_CONFLICT,
            detail="Lyrics path is a directory",
        )

    existed = lrc_path.exists() or lrc_path.is_symlink()
    if existed and not force:
        raise FileExistsError(str(lrc_path))

    tmp_path: Path | None = None
    try:
        with tempfile.NamedTemporaryFile(
            mode="wb",
            dir=lrc_path.parent,
            prefix=".lyrics-",
            suffix=".tmp",
            delete=False,
        ) as tmp_file:
            tmp_path = Path(tmp_file.name)
            tmp_file.write(data)
            tmp_file.flush()
            os.fsync(tmp_file.fileno())

        os.chmod(tmp_path, 0o644)
        if force:
            os.replace(tmp_path, lrc_path)
            tmp_path = None
        else:
            os.link(tmp_path, lrc_path)
            os.unlink(tmp_path)
            tmp_path = None
        return normalized, len(data), existed
    except FileExistsError:
        raise
    except OSError as exc:
        raise HTTPException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            detail="Music library directory is not writable",
        ) from exc
    finally:
        if tmp_path is not None:
            tmp_path.unlink(missing_ok=True)


def _parse_lrclib_record(item: Any) -> LrclibMatch | None:
    if not isinstance(item, dict):
        return None
    raw_id = item.get("id")
    lrclib_id = int(raw_id) if isinstance(raw_id, int) and not isinstance(raw_id, bool) else None
    raw_synced = item.get("syncedLyrics")
    raw_plain = item.get("plainLyrics")
    synced = raw_synced.strip() if isinstance(raw_synced, str) and raw_synced.strip() else None
    plain = raw_plain.strip() if isinstance(raw_plain, str) and raw_plain.strip() else None
    if synced is not None and not _has_synced_timestamps(synced):
        plain = plain or synced
        synced = None
    instrumental = bool(item.get("instrumental", False))
    return LrclibMatch(
        lrclib_id=lrclib_id,
        track_name=_clean_tag(item.get("trackName") or item.get("name")),
        artist_name=_clean_tag(item.get("artistName")),
        album_name=_clean_tag(item.get("albumName")),
        duration=_parse_duration(item.get("duration")),
        instrumental=instrumental,
        synced_lyrics=synced,
        plain_lyrics=plain,
    )


async def _lrclib_get_json(
    url: str,
    params: dict[str, str],
    settings: Settings,
    http_client: httpx.AsyncClient,
) -> Any | None:
    """Issue a GET request to LRCLIB with strict timeout and User-Agent; returns None on 404."""
    timeout = httpx.Timeout(
        settings.api_lrclib_timeout_seconds,
        connect=min(5.0, settings.api_lrclib_timeout_seconds),
    )
    headers = {
        "User-Agent": settings.api_lrclib_user_agent,
        "Accept": "application/json",
    }
    try:
        response = await http_client.get(url, params=params, headers=headers, timeout=timeout)
    except httpx.HTTPError as exc:
        raise HTTPException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            detail="LRCLIB service unavailable",
        ) from exc

    if response.status_code == 404:
        return None
    if response.status_code == 429:
        raise HTTPException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            detail="LRCLIB rate limit exceeded",
        )
    if response.status_code >= 500:
        raise HTTPException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            detail="LRCLIB service unavailable",
        )
    if response.status_code != 200:
        raise HTTPException(
            status_code=status.HTTP_502_BAD_GATEWAY,
            detail="Unexpected response from LRCLIB",
        )

    try:
        return response.json()
    except ValueError as exc:
        raise HTTPException(
            status_code=status.HTTP_502_BAD_GATEWAY,
            detail="Invalid JSON response from LRCLIB",
        ) from exc


def _select_best_search_match(
    records: list[LrclibMatch],
    *,
    artist: str,
    title: str,
    album: str,
    duration: float | None,
    max_duration_diff: float,
) -> LrclibMatch | None:
    """Pick the best LRCLIB search match respecting title, artist, and duration."""
    best_match: LrclibMatch | None = None
    best_score: tuple[int, int, int, int, float] | None = None

    for record in records:
        if record.quality_rank < 0:
            continue
        title_ok, title_exact = _text_matches(title, record.track_name)
        if not title_ok:
            continue
        artist_exact = False
        if artist:
            artist_ok, artist_exact = _text_matches(artist, record.artist_name)
            if not artist_ok:
                continue
        duration_diff = 0.0
        if duration is not None and record.duration is not None:
            duration_diff = abs(record.duration - duration)
            if duration_diff > max_duration_diff:
                continue
        album_ok, _ = _text_matches(album, record.album_name) if album else (False, False)
        score = (
            record.quality_rank,
            int(title_exact),
            int(artist_exact),
            int(album_ok),
            -duration_diff,
        )
        if best_score is None or score > best_score:
            best_score = score
            best_match = record

    return best_match


async def fetch_lrclib_lyrics(
    *,
    artist: str,
    title: str,
    album: str,
    duration: float | None,
    settings: Settings,
    http_client: httpx.AsyncClient,
) -> LrclibMatch | None:
    """Fetch lyrics from LRCLIB /api/get, falling back to /api/search."""
    base = settings.api_lrclib_url.rstrip("/")
    exact_fallback: LrclibMatch | None = None

    if artist and title:
        get_params: dict[str, str] = {"artist_name": artist, "track_name": title}
        if album:
            get_params["album_name"] = album
        if duration is not None and duration > 0:
            get_params["duration"] = str(round(duration))
        exact_payload = await _lrclib_get_json(f"{base}/api/get", get_params, settings, http_client)
        exact_record = _parse_lrclib_record(exact_payload)
        if exact_record is not None:
            if exact_record.synced_lyrics or exact_record.instrumental:
                return exact_record
            if exact_record.quality_rank >= 0:
                exact_fallback = exact_record

    search_params = {"track_name": title, "artist_name": artist} if artist else {"q": title}
    search_payload = await _lrclib_get_json(
        f"{base}/api/search", search_params, settings, http_client
    )
    if isinstance(search_payload, list):
        records = [rec for item in search_payload if (rec := _parse_lrclib_record(item))]
        search_best = _select_best_search_match(
            records,
            artist=artist,
            title=title,
            album=album,
            duration=duration,
            max_duration_diff=settings.api_lrclib_max_duration_diff_seconds,
        )
        if search_best is not None and (
            exact_fallback is None or search_best.quality_rank > exact_fallback.quality_rank
        ):
            return search_best

    return exact_fallback


def _match_fields(match: LrclibMatch | None) -> dict[str, Any]:
    if match is None:
        return {}
    return {
        "source": "lrclib",
        "lrclib_id": match.lrclib_id,
        "matched_artist": match.artist_name or None,
        "matched_track": match.track_name or None,
        "matched_album": match.album_name or None,
        "matched_duration": match.duration,
    }


def _exists_conflict_response(song_id: str, local: LocalLyrics) -> JSONResponse:
    body = LyricsFetchResponse(
        song_id=song_id,
        status="exists",
        saved=False,
        overwritten=False,
        preserved_existing=True,
        existing_status=local.status,
        lrc_path=local.lrc_path,
        size_bytes=local.size_bytes,
        message=f"Existing {local.status} .lrc file kept; pass force=true to overwrite.",
    )
    return JSONResponse(status_code=status.HTTP_409_CONFLICT, content=body.model_dump())


@router.get("/{song_id}", response_model=LyricsReadResponse)
async def get_lyrics(
    song_id: str,
    request: Request,
    _user: Annotated[AuthenticatedUser, Depends(get_current_user)],
    cfg: Annotated[Settings, Depends(get_app_settings)],
    client: Annotated[httpx.AsyncClient, Depends(get_http_client)],
) -> LyricsReadResponse:
    """Read local .lrc sidecar lyrics for a Navidrome song ID."""
    clean_id = validate_song_id(song_id)
    creds = extract_credentials(request)
    jwt_cache = get_jwt_cache(request)
    _song, root, _audio_path, lrc_path = await resolve_navidrome_song_and_paths(
        clean_id, creds, cfg, client, jwt_cache
    )
    local = read_local_lyrics(root, lrc_path)
    return LyricsReadResponse(
        song_id=clean_id,
        status=local.status,
        lrc_path=local.lrc_path,
        content=local.content,
        size_bytes=local.size_bytes,
        updated_at=local.updated_at,
    )


@router.put("/{song_id}", response_model=LyricsSaveResponse)
async def save_lyrics(
    song_id: str,
    request: Request,
    payload: Annotated[LyricsSaveRequest, Body()],
    user: Annotated[AuthenticatedUser, Depends(get_current_user)],
    cfg: Annotated[Settings, Depends(get_app_settings)],
    client: Annotated[httpx.AsyncClient, Depends(get_http_client)],
) -> LyricsSaveResponse:
    """Save manually edited or synced UTF-8 lyrics beside the audio track and trigger scan."""
    clean_id = validate_song_id(song_id)
    normalized = _prepare_manual_lrc_content(payload.content)
    new_status = _classify_lyrics(normalized)

    creds = extract_credentials(request)
    jwt_cache = get_jwt_cache(request)
    _song, root, _audio_path, lrc_path = await resolve_navidrome_song_and_paths(
        clean_id, creds, cfg, client, jwt_cache
    )
    local = read_local_lyrics(root, lrc_path)

    if local.status != "missing" and not payload.overwrite:
        raise HTTPException(
            status_code=status.HTTP_409_CONFLICT,
            detail=_manual_exists_detail(local),
        )
    if local.status == "synced" and new_status == "plain" and not payload.allow_downgrade:
        raise HTTPException(
            status_code=status.HTTP_409_CONFLICT,
            detail=(
                "Refusing to overwrite existing synced .lrc with plain lyrics; "
                "set allow_downgrade=true to replace it."
            ),
        )

    try:
        _saved_text, size_bytes, overwritten = write_lrc_atomic(
            lrc_path,
            normalized,
            force=payload.overwrite,
            max_bytes=_MAX_MANUAL_LRC_BYTES,
            too_large_status=status.HTTP_413_CONTENT_TOO_LARGE,
            too_large_detail=(
                f"Lyrics content exceeds maximum allowed size ({_MAX_MANUAL_LRC_BYTES} bytes)"
            ),
        )
    except FileExistsError as exc:
        latest_local = read_local_lyrics(root, lrc_path)
        raise HTTPException(
            status_code=status.HTTP_409_CONFLICT,
            detail=_manual_exists_detail(latest_local),
        ) from exc

    try:
        updated_at = _format_mtime(lrc_path.stat().st_mtime)
    except OSError:
        updated_at = datetime.now(tz=UTC).isoformat()

    scanning, scan_count = await trigger_navidrome_scan(
        settings=cfg,
        http_client=client,
        fallback_creds=creds,
        full_scan=payload.full_scan,
    )
    return LyricsSaveResponse(
        song_id=clean_id,
        status=new_status,
        saved=True,
        overwritten=overwritten,
        existing_status=local.status,
        lrc_path=lrc_path.relative_to(root).as_posix(),
        size_bytes=size_bytes,
        updated_at=updated_at,
        saved_by=user.username,
        scan_triggered=True,
        scanning=scanning,
        scan_count=scan_count,
    )


@router.post(
    "/{song_id}/fetch",
    response_model=LyricsFetchResponse,
    responses={
        404: {"model": LyricsFetchResponse},
        409: {"model": LyricsFetchResponse},
    },
)
async def fetch_lyrics(
    song_id: str,
    request: Request,
    user: Annotated[AuthenticatedUser, Depends(get_current_user)],
    cfg: Annotated[Settings, Depends(get_app_settings)],
    client: Annotated[httpx.AsyncClient, Depends(get_http_client)],
    force: Annotated[bool, Query()] = False,
    payload: Annotated[LyricsFetchRequest | None, Body()] = None,
) -> LyricsFetchResponse | JSONResponse:
    """Fetch synced lyrics from LRCLIB, store .lrc beside the track, and trigger scan."""
    clean_id = validate_song_id(song_id)
    effective_force = force
    if payload is not None and payload.force is not None:
        effective_force = payload.force
    full_scan = bool(payload.full_scan) if payload is not None else False

    creds = extract_credentials(request)
    jwt_cache = get_jwt_cache(request)
    song, root, _audio_path, lrc_path = await resolve_navidrome_song_and_paths(
        clean_id, creds, cfg, client, jwt_cache
    )
    local = read_local_lyrics(root, lrc_path)

    if local.status != "missing" and not effective_force:
        return _exists_conflict_response(clean_id, local)

    artist = _clean_tag(payload.artist) if (payload and payload.artist is not None) else song.artist
    title = _clean_tag(payload.title) if (payload and payload.title is not None) else song.title
    album = _clean_tag(payload.album) if (payload and payload.album is not None) else song.album
    duration = song.duration
    if payload is not None and payload.duration is not None:
        duration = payload.duration
    if not title:
        raise HTTPException(
            status_code=status.HTTP_400_BAD_REQUEST,
            detail="Track has no title metadata; provide title to search LRCLIB",
        )

    match = await fetch_lrclib_lyrics(
        artist=artist,
        title=title,
        album=album,
        duration=duration,
        settings=cfg,
        http_client=client,
    )
    has_existing = local.status != "missing"

    if match is None or match.quality_rank < 0:
        body = LyricsFetchResponse(
            song_id=clean_id,
            status="not_found",
            saved=False,
            preserved_existing=has_existing,
            existing_status=local.status,
            lrc_path=local.lrc_path,
            size_bytes=local.size_bytes,
            message="No matching lyrics found on LRCLIB.",
        )
        return JSONResponse(status_code=status.HTTP_404_NOT_FOUND, content=body.model_dump())

    if match.synced_lyrics is not None:
        try:
            normalized, size_bytes, overwritten = write_lrc_atomic(
                lrc_path, match.synced_lyrics, force=effective_force
            )
        except FileExistsError:
            latest_local = read_local_lyrics(root, lrc_path)
            return _exists_conflict_response(clean_id, latest_local)

        scanning, scan_count = await trigger_navidrome_scan(
            settings=cfg,
            http_client=client,
            fallback_creds=creds,
            full_scan=full_scan,
        )
        return LyricsFetchResponse(
            song_id=clean_id,
            status="synced",
            saved=True,
            overwritten=overwritten,
            existing_status=local.status,
            lrc_path=lrc_path.relative_to(root).as_posix(),
            size_bytes=size_bytes,
            synced_lyrics=normalized,
            fetched_by=user.username,
            scan_triggered=True,
            scanning=scanning,
            scan_count=scan_count,
            **_match_fields(match),
        )

    if match.plain_lyrics is not None:
        message = (
            "LRCLIB returned plain lyrics only; existing synced .lrc was preserved."
            if local.status == "synced"
            else "LRCLIB returned plain lyrics only; no .lrc file was written."
        )
        return LyricsFetchResponse(
            song_id=clean_id,
            status="plain",
            saved=False,
            overwritten=False,
            preserved_existing=has_existing,
            existing_status=local.status,
            lrc_path=local.lrc_path,
            size_bytes=local.size_bytes,
            plain_lyrics=match.plain_lyrics,
            message=message,
            **_match_fields(match),
        )

    return LyricsFetchResponse(
        song_id=clean_id,
        status="instrumental",
        saved=False,
        overwritten=False,
        preserved_existing=has_existing,
        existing_status=local.status,
        instrumental=True,
        lrc_path=local.lrc_path,
        size_bytes=local.size_bytes,
        message="Track is marked instrumental on LRCLIB; no .lrc file was written.",
        **_match_fields(match),
    )
