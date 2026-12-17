"""Tests for the audio upload/ingest endpoint."""

from pathlib import Path

import httpx
import pytest
from fastapi.testclient import TestClient
from pydantic import SecretStr

from app.config import Settings
from app.main import create_app


def _make_mock_client(handler: object) -> httpx.AsyncClient:
    return httpx.AsyncClient(transport=httpx.MockTransport(handler))  # type: ignore[arg-type]


def test_ingest_requires_auth(tmp_path: Path) -> None:
    """Unauthenticated POST /ingest returns 401 and writes nothing."""

    def handler(request: httpx.Request) -> httpx.Response:
        raise AssertionError(f"Unexpected upstream request: {request.url}")

    cfg = Settings(api_music_dir=tmp_path)
    with TestClient(create_app(cfg, http_client=_make_mock_client(handler))) as client:
        response = client.post(
            "/ingest",
            files={"file": ("track.mp3", b"fake-mp3-data", "audio/mpeg")},
        )

    assert response.status_code == 401
    assert list(tmp_path.iterdir()) == []


def test_ingest_bad_creds_returns_401(tmp_path: Path) -> None:
    """Invalid Navidrome credentials return 401 and write nothing."""

    def handler(request: httpx.Request) -> httpx.Response:
        assert request.url.path == "/rest/ping.view"
        return httpx.Response(200, json={"subsonic-response": {"status": "failed"}})

    cfg = Settings(api_music_dir=tmp_path)
    with TestClient(create_app(cfg, http_client=_make_mock_client(handler))) as client:
        response = client.post(
            "/ingest",
            auth=("alice", "wrong"),
            files={"file": ("track.mp3", b"fake-mp3-data", "audio/mpeg")},
        )

    assert response.status_code == 401
    assert list(tmp_path.iterdir()) == []


@pytest.mark.parametrize(
    "bad_filename",
    [
        "../evil.mp3",
        "sub/track.mp3",
        "sub\\track.mp3",
        ".hidden.mp3",
        "   ",
    ],
)
def test_ingest_rejects_unsafe_filenames(tmp_path: Path, bad_filename: str) -> None:
    """Path traversal or hidden filenames are rejected with 400."""

    def handler(request: httpx.Request) -> httpx.Response:
        assert request.url.path == "/rest/ping.view"
        return httpx.Response(200, json={"subsonic-response": {"status": "ok"}})

    cfg = Settings(api_music_dir=tmp_path)
    with TestClient(create_app(cfg, http_client=_make_mock_client(handler))) as client:
        response = client.post(
            "/ingest",
            auth=("alice", "secret"),
            files={"file": (bad_filename, b"fake-mp3-data", "audio/mpeg")},
        )

    assert response.status_code == 400
    assert list(tmp_path.iterdir()) == []


def test_ingest_rejects_unsupported_extension(tmp_path: Path) -> None:
    """Non-audio extensions are rejected with 415."""

    def handler(request: httpx.Request) -> httpx.Response:
        return httpx.Response(200, json={"subsonic-response": {"status": "ok"}})

    cfg = Settings(api_music_dir=tmp_path)
    with TestClient(create_app(cfg, http_client=_make_mock_client(handler))) as client:
        response = client.post(
            "/ingest",
            auth=("alice", "secret"),
            files={"file": ("notes.txt", b"hello", "text/plain")},
        )

    assert response.status_code == 415
    assert list(tmp_path.iterdir()) == []


def test_ingest_rejects_empty_file(tmp_path: Path) -> None:
    """Zero-byte audio uploads are rejected with 400 and leave no temp files."""

    def handler(request: httpx.Request) -> httpx.Response:
        return httpx.Response(200, json={"subsonic-response": {"status": "ok"}})

    cfg = Settings(api_music_dir=tmp_path)
    with TestClient(create_app(cfg, http_client=_make_mock_client(handler))) as client:
        response = client.post(
            "/ingest",
            auth=("alice", "secret"),
            files={"file": ("empty.mp3", b"", "audio/mpeg")},
        )

    assert response.status_code == 400
    assert list(tmp_path.iterdir()) == []


def test_ingest_rejects_oversized_file(tmp_path: Path) -> None:
    """Uploads exceeding api_max_upload_mb return 413 and clean up temp files."""

    def handler(request: httpx.Request) -> httpx.Response:
        return httpx.Response(200, json={"subsonic-response": {"status": "ok"}})

    cfg = Settings(api_music_dir=tmp_path, api_max_upload_mb=1)
    oversized = b"x" * (1024 * 1024 + 1)
    with TestClient(create_app(cfg, http_client=_make_mock_client(handler))) as client:
        response = client.post(
            "/ingest",
            auth=("alice", "secret"),
            files={"file": ("big.mp3", oversized, "audio/mpeg")},
        )

    assert response.status_code == 413
    assert list(tmp_path.iterdir()) == []


def test_ingest_rejects_duplicate_filename(tmp_path: Path) -> None:
    """Uploading an already-existing track returns 409 without overwriting."""
    existing = tmp_path / "existing.mp3"
    existing.write_bytes(b"original-bytes")

    def handler(request: httpx.Request) -> httpx.Response:
        return httpx.Response(200, json={"subsonic-response": {"status": "ok"}})

    cfg = Settings(api_music_dir=tmp_path)
    with TestClient(create_app(cfg, http_client=_make_mock_client(handler))) as client:
        response = client.post(
            "/ingest",
            auth=("alice", "secret"),
            files={"file": ("existing.mp3", b"new-bytes", "audio/mpeg")},
        )

    assert response.status_code == 409
    assert existing.read_bytes() == b"original-bytes"


def test_ingest_success_with_admin_scan(tmp_path: Path) -> None:
    """Valid upload saves file (0644) and triggers Navidrome startScan with admin creds."""
    calls: list[tuple[str, dict[str, str]]] = []

    def handler(request: httpx.Request) -> httpx.Response:
        calls.append((request.url.path, dict(request.url.params)))
        if request.url.path == "/rest/ping.view":
            return httpx.Response(200, json={"subsonic-response": {"status": "ok"}})
        if request.url.path == "/rest/startScan.view":
            return httpx.Response(
                200,
                json={
                    "subsonic-response": {
                        "status": "ok",
                        "scanStatus": {"scanning": True, "count": 21},
                    }
                },
            )
        raise AssertionError(f"Unexpected path: {request.url.path}")

    cfg = Settings(
        api_music_dir=tmp_path,
        navidrome_admin_user="admin",
        navidrome_admin_password=SecretStr("admin-pass"),
    )
    payload = b"ID3dummy-audio-payload"
    with TestClient(create_app(cfg, http_client=_make_mock_client(handler))) as client:
        response = client.post(
            "/ingest",
            auth=("family-user", "user-pass"),
            files={"file": ("Cheb Test - Track.mp3", payload, "audio/mpeg")},
        )

    assert response.status_code == 201
    assert response.json() == {
        "filename": "Cheb Test - Track.mp3",
        "size_bytes": len(payload),
        "uploaded_by": "family-user",
        "scan_triggered": True,
        "scanning": True,
        "scan_count": 21,
    }
    saved = tmp_path / "Cheb Test - Track.mp3"
    assert saved.read_bytes() == payload
    assert (saved.stat().st_mode & 0o777) == 0o644

    assert len(calls) == 2
    assert calls[0][0] == "/rest/ping.view"
    assert calls[0][1]["u"] == "family-user"
    assert calls[1][0] == "/rest/startScan.view"
    assert calls[1][1]["u"] == "admin"
    assert calls[1][1]["p"] == "admin-pass"


def test_ingest_ignores_changeme_admin_placeholders(tmp_path: Path) -> None:
    """Placeholder 'changeme' admin vars fall back to the caller's credentials."""
    calls: list[tuple[str, dict[str, str]]] = []

    def handler(request: httpx.Request) -> httpx.Response:
        calls.append((request.url.path, dict(request.url.params)))
        if request.url.path == "/rest/ping.view":
            return httpx.Response(200, json={"subsonic-response": {"status": "ok"}})
        return httpx.Response(
            200,
            json={"subsonic-response": {"status": "ok", "scanStatus": {"scanning": True}}},
        )

    cfg = Settings(
        api_music_dir=tmp_path,
        navidrome_admin_user="changeme",
        navidrome_admin_password=SecretStr("changeme"),
    )
    with TestClient(create_app(cfg, http_client=_make_mock_client(handler))) as client:
        response = client.post(
            "/ingest",
            auth=("real-admin", "real-pass"),
            files={"file": ("track.mp3", b"ID3-audio", "audio/mpeg")},
        )

    assert response.status_code == 201
    assert calls[1][0] == "/rest/startScan.view"
    assert calls[1][1]["u"] == "real-admin"
    assert calls[1][1]["p"] == "real-pass"


def test_ingest_scan_failure_returns_502(tmp_path: Path) -> None:
    """Navidrome rejecting startScan returns 502 Bad Gateway."""

    def handler(request: httpx.Request) -> httpx.Response:
        if request.url.path == "/rest/ping.view":
            return httpx.Response(200, json={"subsonic-response": {"status": "ok"}})
        return httpx.Response(
            200,
            json={
                "subsonic-response": {
                    "status": "failed",
                    "error": {"code": 50, "message": "User is not authorized"},
                }
            },
        )

    cfg = Settings(api_music_dir=tmp_path)
    with TestClient(create_app(cfg, http_client=_make_mock_client(handler))) as client:
        response = client.post(
            "/ingest",
            auth=("alice", "secret"),
            files={"file": ("track.opus", b"OggS-dummy", "audio/ogg")},
        )

    assert response.status_code == 502
