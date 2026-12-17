"""Audio upload / ingest helpers and Navidrome scan trigger."""

import os
import tempfile
from pathlib import Path

import httpx
from fastapi import HTTPException, UploadFile, status

from app.auth import SubsonicCredentials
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


async def trigger_navidrome_scan(
    settings: Settings,
    http_client: httpx.AsyncClient,
    fallback_creds: SubsonicCredentials | None = None,
) -> tuple[bool, int | None]:
    """Trigger a Navidrome library scan via Subsonic /rest/startScan.view."""
    admin_user = settings.navidrome_admin_user.strip()
    admin_pass = settings.navidrome_admin_password.get_secret_value()

    scan_url = f"{settings.api_navidrome_url.rstrip('/')}/rest/startScan.view"
    params: dict[str, str] = {
        "v": settings.api_subsonic_api_version,
        "c": settings.api_subsonic_client_name,
        "f": "json",
    }
    if admin_user and admin_pass and admin_user != "changeme" and admin_pass != "changeme":
        params["u"] = admin_user
        params["p"] = admin_pass
    elif fallback_creds is not None:
        params["u"] = fallback_creds.username
        if fallback_creds.password is not None:
            params["p"] = fallback_creds.password
        elif fallback_creds.token is not None and fallback_creds.salt is not None:
            params["t"] = fallback_creds.token
            params["s"] = fallback_creds.salt
    else:
        raise HTTPException(
            status_code=status.HTTP_500_INTERNAL_SERVER_ERROR,
            detail="Navidrome scan credentials are not configured",
        )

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
        raise HTTPException(
            status_code=status.HTTP_502_BAD_GATEWAY,
            detail="Navidrome rejected library scan request",
        )

    scan_status = subsonic.get("scanStatus") or {}
    scanning = bool(scan_status.get("scanning", True))
    raw_count = scan_status.get("count")
    scan_count = int(raw_count) if isinstance(raw_count, int) else None
    return scanning, scan_count
