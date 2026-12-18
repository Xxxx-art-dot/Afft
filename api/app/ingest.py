"""Audio upload / ingest helpers and Navidrome scan trigger."""

import os
import tempfile
from pathlib import Path

import httpx
from fastapi import HTTPException, UploadFile, status

from app.auth import SubsonicCredentials, build_subsonic_params
from app.config import Settings

ALLOWED_AUDIO_EXTENSIONS = frozenset(
    {".mp3", ".flac", ".ogg", ".opus", ".m4a", ".wav", ".aac", ".alac", ".wma"}
)
_CHUNK_SIZE = 64 * 1024


def sanitize_audio_filename(raw_filename: str | None) -> str:
    """Validate an uploaded audio filename and reject path traversal or bad types."""
    if raw_filename is None:
        raise HTTPException(
            status_code=status.HTTP_400_BAD_REQUEST,
            detail="Missing filename",
        )

    filename = raw_filename.strip()
    if (
        not filename
        or "\x00" in filename
        or "/" in filename
        or "\\" in filename
        or ".." in filename
        or filename.startswith(".")
    ):
        raise HTTPException(
            status_code=status.HTTP_400_BAD_REQUEST,
            detail="Invalid filename",
        )

    ext = Path(filename).suffix.lower()
    if ext not in ALLOWED_AUDIO_EXTENSIONS:
        raise HTTPException(
            status_code=status.HTTP_415_UNSUPPORTED_MEDIA_TYPE,
            detail=f"Unsupported audio format: {ext or 'none'}",
        )

    return filename


async def save_upload_file(
    upload: UploadFile,
    target_dir: Path,
    max_bytes: int,
) -> tuple[Path, int]:
    """Stream an uploaded audio file atomically into target_dir."""
    if not target_dir.is_dir():
        raise HTTPException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            detail="Music library directory is unavailable",
        )

    filename = sanitize_audio_filename(upload.filename)
    dest_path = target_dir / filename
    if dest_path.exists():
        raise HTTPException(
            status_code=status.HTTP_409_CONFLICT,
            detail="A track with this filename already exists",
        )

    tmp_path: Path | None = None
    total_bytes = 0
    try:
        with tempfile.NamedTemporaryFile(
            dir=target_dir,
            prefix=".upload-",
            suffix=".tmp",
            delete=False,
        ) as tmp_file:
            tmp_path = Path(tmp_file.name)
            while chunk := await upload.read(_CHUNK_SIZE):
                total_bytes += len(chunk)
                if total_bytes > max_bytes:
                    raise HTTPException(
                        status_code=status.HTTP_413_CONTENT_TOO_LARGE,
                        detail="Uploaded file exceeds maximum allowed size",
                    )
                tmp_file.write(chunk)

        if total_bytes == 0:
            raise HTTPException(
                status_code=status.HTTP_400_BAD_REQUEST,
                detail="Uploaded audio file is empty",
            )

        os.chmod(tmp_path, 0o644)
        try:
            os.link(tmp_path, dest_path)
        except FileExistsError as exc:
            raise HTTPException(
                status_code=status.HTTP_409_CONFLICT,
                detail="A track with this filename already exists",
            ) from exc
        os.unlink(tmp_path)
        tmp_path = None
        return dest_path, total_bytes
    finally:
        if tmp_path is not None and tmp_path.exists():
            tmp_path.unlink(missing_ok=True)


async def _call_start_scan(
    scan_url: str,
    creds: SubsonicCredentials,
    settings: Settings,
    http_client: httpx.AsyncClient,
    *,
    full_scan: bool,
) -> tuple[bool, bool, int | None, int | None]:
    """Send a single startScan request; returns (ok, scanning, scan_count, error_code)."""
    extra = {"fullScan": "true"} if full_scan else None
    params = build_subsonic_params(creds, settings, extra=extra)
    try:
        response = await http_client.get(
            scan_url,
            params=params,
            timeout=settings.api_navidrome_timeout_seconds,
        )
    except httpx.HTTPError as exc:
        raise HTTPException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            detail="Navidrome scan service unavailable",
        ) from exc

    if response.status_code in (401, 403):
        return False, False, None, 40
    if response.status_code >= 500:
        raise HTTPException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            detail="Navidrome scan service unavailable",
        )
    if response.status_code != 200:
        raise HTTPException(
            status_code=status.HTTP_502_BAD_GATEWAY,
            detail="Unexpected response from Navidrome startScan",
        )

    try:
        payload = response.json()
        subsonic = payload["subsonic-response"]
        subsonic_status = subsonic["status"]
    except (ValueError, KeyError, TypeError) as exc:
        raise HTTPException(
            status_code=status.HTTP_502_BAD_GATEWAY,
            detail="Invalid response from Navidrome startScan",
        ) from exc

    if subsonic_status != "ok":
        raw_error = subsonic.get("error")
        err_code = raw_error.get("code") if isinstance(raw_error, dict) else None
        parsed_code = int(err_code) if isinstance(err_code, int) else None
        return False, False, None, parsed_code

    scan_status = subsonic.get("scanStatus") or {}
    scanning = bool(scan_status.get("scanning", True))
    raw_count = scan_status.get("count")
    scan_count = int(raw_count) if isinstance(raw_count, int) else None
    return True, scanning, scan_count, None


async def trigger_navidrome_scan(
    settings: Settings,
    http_client: httpx.AsyncClient,
    fallback_creds: SubsonicCredentials | None = None,
    *,
    full_scan: bool = False,
) -> tuple[bool, int | None]:
    """Trigger a Navidrome library scan via Subsonic /rest/startScan.view."""
    admin_user = settings.navidrome_admin_user.strip()
    admin_pass = settings.navidrome_admin_password.get_secret_value()
    scan_url = f"{settings.api_navidrome_url.rstrip('/')}/rest/startScan.view"

    has_admin = bool(
        admin_user and admin_pass and admin_user != "changeme" and admin_pass != "changeme"
    )
    if not has_admin and fallback_creds is None:
        raise HTTPException(
            status_code=status.HTTP_500_INTERNAL_SERVER_ERROR,
            detail="Navidrome scan credentials are not configured",
        )

    if has_admin:
        admin_creds = SubsonicCredentials(username=admin_user, password=admin_pass)
        ok, scanning, scan_count, err_code = await _call_start_scan(
            scan_url, admin_creds, settings, http_client, full_scan=full_scan
        )
        if ok:
            return scanning, scan_count
        if err_code != 40 or fallback_creds is None:
            raise HTTPException(
                status_code=status.HTTP_502_BAD_GATEWAY,
                detail="Navidrome rejected library scan request",
            )

    assert fallback_creds is not None
    ok, scanning, scan_count, _ = await _call_start_scan(
        scan_url, fallback_creds, settings, http_client, full_scan=full_scan
    )
    if not ok:
        raise HTTPException(
            status_code=status.HTTP_502_BAD_GATEWAY,
            detail="Navidrome rejected library scan request",
        )
    return scanning, scan_count
