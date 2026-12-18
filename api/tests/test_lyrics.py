"""Tests for local lyrics reading, manual saving, and LRCLIB fetching endpoints."""

import json
import os
from collections.abc import Callable
from pathlib import Path
from typing import Any

import httpx
import pytest
from fastapi.testclient import TestClient
from pydantic import SecretStr

from app.config import Settings
from app.main import create_app


def _make_mock_client(handler: Callable[[httpx.Request], httpx.Response]) -> httpx.AsyncClient:
    return httpx.AsyncClient(transport=httpx.MockTransport(handler))


def _ok_ping() -> httpx.Response:
    return httpx.Response(200, json={"subsonic-response": {"status": "ok"}})


def _ok_native_login(token: str = "jwt-initial") -> httpx.Response:
    return httpx.Response(200, json={"id": "u-1", "username": "alice", "token": token})


def _ok_native_song(
    *,
    song_id: str = "song-1",
    path: str = "Artist - Track.mp3",
    library_path: str = "/music",
    title: str = "Track",
    artist: str = "Artist",
    album: str = "Album",
    duration: float = 200.0,
    headers: dict[str, str] | None = None,
) -> httpx.Response:
    return httpx.Response(
        200,
        headers=headers,
        json={
            "id": song_id,
            "libraryId": 1,
            "libraryPath": library_path,
            "path": path,
            "title": title,
            "artist": artist,
            "album": album,
            "duration": duration,
        },
    )


def _ok_song(
    *,
    song_id: str = "song-1",
    path: str = "Artist - Track.mp3",
    title: str = "Track",
    artist: str = "Artist",
    album: str = "Album",
    duration: int = 200,
) -> httpx.Response:
    return httpx.Response(
        200,
        json={
            "subsonic-response": {
                "status": "ok",
                "song": {
                    "id": song_id,
                    "path": path,
                    "title": title,
                    "artist": artist,
                    "album": album,
                    "duration": duration,
                },
            }
        },
    )


def _ok_scan(*, count: int = 20) -> httpx.Response:
    return httpx.Response(
        200,
        json={
            "subsonic-response": {
                "status": "ok",
                "scanStatus": {"scanning": True, "count": count},
            }
        },
    )


def _lrclib_record(
    *,
    lrclib_id: int = 42,
    track_name: str = "Track",
    artist_name: str = "Artist",
    album_name: str = "Album",
    duration: float = 200.0,
    instrumental: bool = False,
    synced_lyrics: str | None = None,
    plain_lyrics: str | None = None,
) -> dict[str, Any]:
    return {
        "id": lrclib_id,
        "trackName": track_name,
        "artistName": artist_name,
        "albumName": album_name,
        "duration": duration,
        "instrumental": instrumental,
        "syncedLyrics": synced_lyrics,
        "plainLyrics": plain_lyrics,
    }


def test_lyrics_endpoints_require_auth(tmp_path: Path) -> None:
    """GET, PUT, and POST /fetch lyrics endpoints return 401 without credentials."""

    def handler(request: httpx.Request) -> httpx.Response:
        raise AssertionError(f"Unexpected upstream request: {request.url}")

    cfg = Settings(api_music_dir=tmp_path)
    with TestClient(create_app(cfg, http_client=_make_mock_client(handler))) as client:
        assert client.get("/lyrics/song-1").status_code == 401
        assert client.post("/lyrics/song-1/fetch").status_code == 401
        assert client.put("/lyrics/song-1").status_code == 401
        assert client.put("/lyrics/song-1", json={}).status_code == 401
        assert client.put("/lyrics/song-1", json={"content": "[00:01.00] hi"}).status_code == 401


def test_get_lyrics_bad_creds_returns_401(tmp_path: Path) -> None:
    """Invalid Navidrome credentials return 401 before calling getSong."""

    def handler(request: httpx.Request) -> httpx.Response:
        assert request.url.path == "/rest/ping.view"
        return httpx.Response(200, json={"subsonic-response": {"status": "failed"}})

    cfg = Settings(api_music_dir=tmp_path)
    with TestClient(create_app(cfg, http_client=_make_mock_client(handler))) as client:
        resp = client.get("/lyrics/song-1", auth=("alice", "wrong"))

    assert resp.status_code == 401


@pytest.mark.parametrize(
    ("lrc_content", "expected_status"),
    [
        (None, "missing"),
        ("[00:01.20] سلام يا دنيا\n[00:04.50] Hello world\n", "synced"),
        ("سلام يا دنيا\nHello world\n", "plain"),
    ],
)
def test_get_lyrics_classifies_local_file(
    tmp_path: Path,
    lrc_content: str | None,
    expected_status: str,
) -> None:
    """GET /lyrics/{id} classifies missing, synced, and plain .lrc files accurately."""
    audio = tmp_path / "Youppi - عقلية (feat. X).mp3"
    audio.write_bytes(b"ID3")
    lrc = tmp_path / "Youppi - عقلية (feat. X).lrc"
    if lrc_content is not None:
        lrc.write_text(lrc_content, encoding="utf-8")

    def handler(request: httpx.Request) -> httpx.Response:
        if request.url.path == "/rest/ping.view":
            return _ok_ping()
        if request.url.path == "/auth/login":
            return _ok_native_login()
        if request.url.path == "/api/song/song-1":
            return _ok_native_song(path=audio.name)
        raise AssertionError(f"Unexpected request: {request.url}")

    cfg = Settings(api_music_dir=tmp_path)
    with TestClient(create_app(cfg, http_client=_make_mock_client(handler))) as client:
        resp = client.get("/lyrics/song-1", auth=("alice", "pw"))

    assert resp.status_code == 200
    data = resp.json()
    assert data["song_id"] == "song-1"
    assert data["status"] == expected_status
    if lrc_content is None:
        assert data["lrc_path"] is None
        assert data["content"] is None
        assert data["size_bytes"] == 0
        assert data["updated_at"] is None
    else:
        assert data["lrc_path"] == lrc.name
        assert data["content"] == lrc_content
        assert data["size_bytes"] == len(lrc_content.encode("utf-8"))
        assert data["updated_at"] is not None


def test_get_lyrics_song_not_found_returns_404(tmp_path: Path) -> None:
    """Subsonic error code 70 from getSong maps to 404 when native API is unavailable."""

    def handler(request: httpx.Request) -> httpx.Response:
        if request.url.path == "/rest/ping.view":
            return _ok_ping()
        if request.url.path == "/rest/getSong.view":
            return httpx.Response(
                200,
                json={
                    "subsonic-response": {
                        "status": "failed",
                        "error": {"code": 70, "message": "Song not found"},
                    }
                },
            )
        raise AssertionError(f"Unexpected request: {request.url}")

    headers = {"X-Subsonic-User": "alice", "X-Subsonic-Token": "tok", "X-Subsonic-Salt": "salt"}
    cfg = Settings(api_music_dir=tmp_path)
    with TestClient(create_app(cfg, http_client=_make_mock_client(handler))) as client:
        resp = client.get("/lyrics/missing-id", headers=headers)

    assert resp.status_code == 404


@pytest.mark.parametrize(
    "bad_path",
    [
        "../outside.mp3",
        "sub/../../outside.mp3",
        "/etc/passwd",
        "sub\\track.mp3",
        "track.mp3\x00.lrc",
        "./track.mp3",
        "escape_file.mp3",
        "escape_dir/outside.mp3",
        "bad_lrc_link.mp3",
        "dangling_lrc_link.mp3",
    ],
)
def test_path_traversal_and_escaping_symlinks_rejected(tmp_path: Path, bad_path: str) -> None:
    """Traversal paths and symlinks escaping the library root are rejected with 400."""
    library = tmp_path / "library"
    outside = tmp_path / "outside"
    library.mkdir()
    outside.mkdir()
    outside_audio = outside / "outside.mp3"
    outside_audio.write_bytes(b"ID3")
    outside_secret = outside / "secret.lrc"
    outside_secret.write_text("[00:01.00] secret\n", encoding="utf-8")
    outside_dangling = outside / "dangling.lrc"

    (library / "track.mp3").write_bytes(b"ID3")
    (library / "escape_file.mp3").symlink_to(outside_audio)
    (library / "escape_dir").symlink_to(outside)
    (library / "bad_lrc_link.mp3").write_bytes(b"ID3")
    (library / "bad_lrc_link.lrc").symlink_to(outside_secret)
    (library / "dangling_lrc_link.mp3").write_bytes(b"ID3")
    (library / "dangling_lrc_link.lrc").symlink_to(outside_dangling)

    def handler(request: httpx.Request) -> httpx.Response:
        if request.url.path == "/rest/ping.view":
            return _ok_ping()
        if request.url.path == "/auth/login":
            return _ok_native_login()
        if request.url.path == "/api/song/song-1":
            return _ok_native_song(path=bad_path)
        raise AssertionError(f"Unexpected upstream request: {request.url}")

    cfg = Settings(api_music_dir=library)
    with TestClient(create_app(cfg, http_client=_make_mock_client(handler))) as client:
        assert client.get("/lyrics/song-1", auth=("alice", "pw")).status_code == 400
        assert client.post("/lyrics/song-1/fetch", auth=("alice", "pw")).status_code == 400
        put_resp = client.put(
            "/lyrics/song-1",
            auth=("alice", "pw"),
            json={"content": "[00:01.00] pwned\n"},
        )
        assert put_resp.status_code == 400
        assert str(tmp_path) not in put_resp.text

    assert not (outside / "outside.lrc").exists()
    assert not outside_dangling.exists()
    assert outside_secret.read_text(encoding="utf-8") == "[00:01.00] secret\n"


def test_fetch_synced_utf8_arabic_latin_and_scan(tmp_path: Path) -> None:
    """Exact LRCLIB synced hit writes UTF-8 .lrc atomically (0644) and calls startScan."""
    sub = tmp_path / "Cheb Khaled"
    sub.mkdir()
    audio = sub / "DIDI - عقلية (1).mp3"
    audio.write_bytes(b"ID3")

    synced_raw = "\ufeff[00:10.50] ديدي ديدي واه\r\n[00:15.00] C'est la vie\r\n"
    expected_saved = "[00:10.50] ديدي ديدي واه\n[00:15.00] C'est la vie\n"
    seen_lrclib_headers: dict[str, str] = {}
    seen_lrclib_params: dict[str, str] = {}
    seen_scan_params: dict[str, str] = {}

    def handler(request: httpx.Request) -> httpx.Response:
        if request.url.path == "/rest/ping.view":
            return _ok_ping()
        if request.url.path == "/auth/login":
            return _ok_native_login()
        if request.url.path == "/api/song/song-1":
            return _ok_native_song(
                path="Cheb Khaled/DIDI - عقلية (1).mp3",
                title="\ufeffDidi",
                artist="\ufeffCheb Khaled",
                album="[Unknown Album]",
                duration=299,
            )
        if request.url.host == "lrclib.test" and request.url.path == "/api/get":
            seen_lrclib_headers.update(dict(request.headers))
            seen_lrclib_params.update(dict(request.url.params))
            return httpx.Response(
                200,
                json=_lrclib_record(
                    lrclib_id=101,
                    track_name="Didi",
                    artist_name="Cheb Khaled",
                    album_name="Khaled",
                    duration=299.0,
                    synced_lyrics=synced_raw,
                ),
            )
        if request.url.path == "/rest/startScan.view":
            seen_scan_params.update(dict(request.url.params))
            return _ok_scan(count=20)
        raise AssertionError(f"Unexpected request: {request.url}")

    cfg = Settings(
        api_music_dir=tmp_path,
        api_lrclib_url="https://lrclib.test",
        api_lrclib_user_agent="TestAgent/1.0 (https://example.invalid)",
        navidrome_admin_user="admin",
        navidrome_admin_password=SecretStr("admin-pw"),
    )
    with TestClient(create_app(cfg, http_client=_make_mock_client(handler))) as client:
        resp = client.post("/lyrics/song-1/fetch", auth=("alice", "pw"))

    assert resp.status_code == 200
    body = resp.json()
    assert body["status"] == "synced"
    assert body["saved"] is True
    assert body["overwritten"] is False
    assert body["lrc_path"] == "Cheb Khaled/DIDI - عقلية (1).lrc"
    assert body["synced_lyrics"] == expected_saved
    assert body["size_bytes"] == len(expected_saved.encode("utf-8"))
    assert body["lrclib_id"] == 101
    assert body["scan_triggered"] is True
    assert body["scanning"] is True
    assert body["scan_count"] == 20
    assert body["fetched_by"] == "alice"

    lrc_file = sub / "DIDI - عقلية (1).lrc"
    assert lrc_file.read_bytes() == expected_saved.encode("utf-8")
    assert (lrc_file.stat().st_mode & 0o777) == 0o644
    assert [p.name for p in sub.iterdir() if p.name.endswith(".tmp")] == []

    assert seen_lrclib_headers["user-agent"] == "TestAgent/1.0 (https://example.invalid)"
    assert seen_lrclib_params == {
        "artist_name": "Cheb Khaled",
        "track_name": "Didi",
        "duration": "299",
    }
    assert seen_scan_params["u"] == "admin"
    assert "fullScan" not in seen_scan_params


def test_fetch_falls_back_to_search_and_respects_duration(tmp_path: Path) -> None:
    """When /api/get returns 404, /api/search picks the closest synced match within tolerance."""
    (tmp_path / "song.mp3").write_bytes(b"ID3")

    def handler(request: httpx.Request) -> httpx.Response:
        if request.url.path == "/rest/ping.view":
            return _ok_ping()
        if request.url.path == "/auth/login":
            return _ok_native_login()
        if request.url.path == "/api/song/song-1":
            return _ok_native_song(
                path="song.mp3", title="Raspoutine", artist="Youppi", duration=233
            )
        if request.url.host == "lrclib.test" and request.url.path == "/api/get":
            return httpx.Response(404, json={"message": "Not found"})
        if request.url.host == "lrclib.test" and request.url.path == "/api/search":
            return httpx.Response(
                200,
                json=[
                    _lrclib_record(
                        lrclib_id=1,
                        track_name="Raspoutine",
                        artist_name="Youppi",
                        duration=320.0,  # > 15s off -> rejected
                        synced_lyrics="[00:01.00] wrong remix\n",
                    ),
                    _lrclib_record(
                        lrclib_id=2,
                        track_name="RASPOUTINE",
                        artist_name="YOUPPI X YOUPPI",
                        duration=235.0,  # 2s off -> synced winner
                        synced_lyrics="[00:02.00] right lyrics\n",
                    ),
                    _lrclib_record(
                        lrclib_id=3,
                        track_name="Raspoutine",
                        artist_name="Youppi",
                        duration=233.0,
                        plain_lyrics="plain only",
                    ),
                ],
            )
        if request.url.path == "/rest/startScan.view":
            return _ok_scan()
        raise AssertionError(f"Unexpected request: {request.url}")

    cfg = Settings(api_music_dir=tmp_path, api_lrclib_url="https://lrclib.test")
    with TestClient(create_app(cfg, http_client=_make_mock_client(handler))) as client:
        resp = client.post("/lyrics/song-1/fetch", auth=("alice", "pw"))

    assert resp.status_code == 200
    assert resp.json()["lrclib_id"] == 2
    assert (tmp_path / "song.lrc").read_text(encoding="utf-8") == "[00:02.00] right lyrics\n"


def test_fetch_plain_only_does_not_write_or_overwrite_synced(tmp_path: Path) -> None:
    """Plain-only LRCLIB results return cleanly without writing or clobbering synced .lrc."""
    (tmp_path / "track.mp3").write_bytes(b"ID3")

    def handler(request: httpx.Request) -> httpx.Response:
        if request.url.path == "/rest/ping.view":
            return _ok_ping()
        if request.url.path == "/auth/login":
            return _ok_native_login()
        if request.url.path == "/api/song/song-1":
            return _ok_native_song(path="track.mp3")
        if request.url.host == "lrclib.test" and request.url.path == "/api/get":
            return httpx.Response(200, json=_lrclib_record(plain_lyrics="Just plain lines"))
        if request.url.host == "lrclib.test" and request.url.path == "/api/search":
            return httpx.Response(200, json=[])
        if request.url.path == "/rest/startScan.view":
            raise AssertionError("startScan must not be called for plain-only lyrics")
        raise AssertionError(f"Unexpected request: {request.url}")

    cfg = Settings(api_music_dir=tmp_path, api_lrclib_url="https://lrclib.test")
    with TestClient(create_app(cfg, http_client=_make_mock_client(handler))) as client:
        first = client.post("/lyrics/song-1/fetch", auth=("alice", "pw"))
        assert first.status_code == 200
        assert first.json()["status"] == "plain"
        assert first.json()["saved"] is False
        assert first.json()["plain_lyrics"] == "Just plain lines"
        assert first.json()["scan_triggered"] is False
        assert not (tmp_path / "track.lrc").exists()

        # Even with force=true, an existing synced .lrc must be preserved.
        existing_synced = "[00:01.00] Manual synced line\n"
        (tmp_path / "track.lrc").write_text(existing_synced, encoding="utf-8")
        second = client.post("/lyrics/song-1/fetch?force=true", auth=("alice", "pw"))
        assert second.status_code == 200
        assert second.json()["status"] == "plain"
        assert second.json()["saved"] is False
        assert second.json()["preserved_existing"] is True
        assert second.json()["existing_status"] == "synced"
        assert (tmp_path / "track.lrc").read_text(encoding="utf-8") == existing_synced


def test_fetch_instrumental_returns_cleanly_without_writing(tmp_path: Path) -> None:
    """Exact instrumental match from /api/get returns instrumental without search or write."""
    (tmp_path / "inst.mp3").write_bytes(b"ID3")

    def handler(request: httpx.Request) -> httpx.Response:
        if request.url.path == "/rest/ping.view":
            return _ok_ping()
        if request.url.path == "/auth/login":
            return _ok_native_login()
        if request.url.path == "/api/song/song-1":
            return _ok_native_song(path="inst.mp3")
        if request.url.host == "lrclib.test" and request.url.path == "/api/get":
            return httpx.Response(200, json=_lrclib_record(instrumental=True))
        raise AssertionError(f"Unexpected request: {request.url}")

    cfg = Settings(api_music_dir=tmp_path, api_lrclib_url="https://lrclib.test")
    with TestClient(create_app(cfg, http_client=_make_mock_client(handler))) as client:
        resp = client.post("/lyrics/song-1/fetch", auth=("alice", "pw"))

    assert resp.status_code == 200
    data = resp.json()
    assert data["status"] == "instrumental"
    assert data["instrumental"] is True
    assert data["saved"] is False
    assert data["scan_triggered"] is False
    assert not (tmp_path / "inst.lrc").exists()


def test_fetch_not_found_returns_404_and_preserves_existing(tmp_path: Path) -> None:
    """When LRCLIB has no matching track, return 404 with structured status and no scan."""
    (tmp_path / "rare.mp3").write_bytes(b"ID3")
    (tmp_path / "rare.lrc").write_text("[00:05.00] keep me\n", encoding="utf-8")

    def handler(request: httpx.Request) -> httpx.Response:
        if request.url.path == "/rest/ping.view":
            return _ok_ping()
        if request.url.path == "/auth/login":
            return _ok_native_login()
        if request.url.path == "/api/song/song-1":
            return _ok_native_song(path="rare.mp3")
        if request.url.host == "lrclib.test" and request.url.path == "/api/get":
            return httpx.Response(404)
        if request.url.host == "lrclib.test" and request.url.path == "/api/search":
            return httpx.Response(200, json=[])
        raise AssertionError(f"Unexpected request: {request.url}")

    cfg = Settings(api_music_dir=tmp_path, api_lrclib_url="https://lrclib.test")
    with TestClient(create_app(cfg, http_client=_make_mock_client(handler))) as client:
        resp = client.post("/lyrics/song-1/fetch", auth=("alice", "pw"), json={"force": True})

    assert resp.status_code == 404
    data = resp.json()
    assert data["status"] == "not_found"
    assert data["saved"] is False
    assert data["preserved_existing"] is True
    assert data["scan_triggered"] is False
    assert (tmp_path / "rare.lrc").read_text(encoding="utf-8") == "[00:05.00] keep me\n"


def test_fetch_force_guard_and_overwrite(tmp_path: Path) -> None:
    """Default force=false returns 409 without calling LRCLIB; force=true overwrites cleanly."""
    (tmp_path / "track.mp3").write_bytes(b"ID3")
    lrc = tmp_path / "track.lrc"
    lrc.write_text("[00:01.00] old\n", encoding="utf-8")
    lrclib_calls = 0
    scan_calls: list[dict[str, str]] = []

    def handler(request: httpx.Request) -> httpx.Response:
        nonlocal lrclib_calls
        if request.url.path == "/rest/ping.view":
            return _ok_ping()
        if request.url.path == "/auth/login":
            return _ok_native_login()
        if request.url.path == "/api/song/song-1":
            return _ok_native_song(path="track.mp3")
        if request.url.host == "lrclib.test" and request.url.path == "/api/get":
            lrclib_calls += 1
            return httpx.Response(200, json=_lrclib_record(synced_lyrics="[00:01.00] updated\n"))
        if request.url.path == "/rest/startScan.view":
            scan_calls.append(dict(request.url.params))
            return _ok_scan()
        raise AssertionError(f"Unexpected request: {request.url}")

    cfg = Settings(api_music_dir=tmp_path, api_lrclib_url="https://lrclib.test")
    with TestClient(create_app(cfg, http_client=_make_mock_client(handler))) as client:
        blocked = client.post("/lyrics/song-1/fetch", auth=("alice", "pw"))
        assert blocked.status_code == 409
        assert blocked.json()["status"] == "exists"
        assert blocked.json()["saved"] is False
        assert lrclib_calls == 0
        assert scan_calls == []
        assert lrc.read_text(encoding="utf-8") == "[00:01.00] old\n"

        replaced = client.post(
            "/lyrics/song-1/fetch",
            auth=("alice", "pw"),
            json={"force": True, "full_scan": True},
        )
        assert replaced.status_code == 200
        assert replaced.json()["saved"] is True
        assert replaced.json()["overwritten"] is True
        assert lrc.read_text(encoding="utf-8") == "[00:01.00] updated\n"
        assert len(scan_calls) == 1
        assert scan_calls[0]["fullScan"] == "true"


def test_fetch_scan_falls_back_to_caller_on_stale_admin_creds(tmp_path: Path) -> None:
    """If configured admin creds return Subsonic error 40, startScan retries caller creds."""
    (tmp_path / "track.mp3").write_bytes(b"ID3")
    scan_users: list[str] = []

    def handler(request: httpx.Request) -> httpx.Response:
        if request.url.path == "/rest/ping.view":
            return _ok_ping()
        if request.url.path == "/auth/login":
            return _ok_native_login()
        if request.url.path == "/api/song/song-1":
            return _ok_native_song(path="track.mp3")
        if request.url.host == "lrclib.test" and request.url.path == "/api/get":
            return httpx.Response(200, json=_lrclib_record(synced_lyrics="[00:01.00] ok\n"))
        if request.url.path == "/rest/startScan.view":
            user = request.url.params["u"]
            scan_users.append(user)
            if user == "AKRAM" and request.url.params.get("p") == "stale-pw":
                return httpx.Response(
                    200,
                    json={
                        "subsonic-response": {
                            "status": "failed",
                            "error": {"code": 40, "message": "Wrong username or password"},
                        }
                    },
                )
            return _ok_scan()
        raise AssertionError(f"Unexpected request: {request.url}")

    cfg = Settings(
        api_music_dir=tmp_path,
        api_lrclib_url="https://lrclib.test",
        navidrome_admin_user="AKRAM",
        navidrome_admin_password=SecretStr("stale-pw"),
    )
    headers = {
        "X-Subsonic-User": "AKRAM",
        "X-Subsonic-Token": "tok",
        "X-Subsonic-Salt": "salt",
    }
    with TestClient(create_app(cfg, http_client=_make_mock_client(handler))) as client:
        resp = client.post("/lyrics/song-1/fetch", headers=headers)

    assert resp.status_code == 200
    assert resp.json()["scan_triggered"] is True
    assert scan_users == ["AKRAM", "AKRAM"]


def test_fetch_unknown_artist_uses_search_q(tmp_path: Path) -> None:
    """When artist is [Unknown Artist], skip /api/get and search LRCLIB with q=title."""
    (tmp_path / "track.mp3").write_bytes(b"ID3")

    def handler(request: httpx.Request) -> httpx.Response:
        if request.url.path == "/rest/ping.view":
            return _ok_ping()
        if request.url.path == "/auth/login":
            return _ok_native_login()
        if request.url.path == "/api/song/song-1":
            return _ok_native_song(path="track.mp3", artist="[Unknown Artist]", title="track")
        if request.url.host == "lrclib.test" and request.url.path == "/api/search":
            assert request.url.params["q"] == "track"
            return httpx.Response(
                200,
                json=[_lrclib_record(lrclib_id=7, synced_lyrics="[00:03.00] synced\n")],
            )
        if request.url.path == "/rest/startScan.view":
            return _ok_scan()
        raise AssertionError(f"Unexpected request: {request.url}")

    cfg = Settings(api_music_dir=tmp_path, api_lrclib_url="https://lrclib.test")
    with TestClient(create_app(cfg, http_client=_make_mock_client(handler))) as client:
        resp = client.post("/lyrics/song-1/fetch", auth=("alice", "pw"))

    assert resp.status_code == 200
    assert resp.json()["status"] == "synced"
    assert (tmp_path / "track.lrc").read_text(encoding="utf-8") == "[00:03.00] synced\n"


def test_fetch_upgrades_plain_get_to_synced_search_with_overrides(tmp_path: Path) -> None:
    """Plain-only /api/get upgrades to synced /api/search, honoring metadata overrides."""
    (tmp_path / "track.mp3").write_bytes(b"ID3")
    seen_get: dict[str, str] = {}

    def handler(request: httpx.Request) -> httpx.Response:
        if request.url.path == "/rest/ping.view":
            return _ok_ping()
        if request.url.path == "/auth/login":
            return _ok_native_login()
        if request.url.path == "/api/song/song-1":
            return _ok_native_song(path="track.mp3", artist="Messy", title="Messy (MP3_160K)")
        if request.url.host == "lrclib.test" and request.url.path == "/api/get":
            seen_get.update(dict(request.url.params))
            return httpx.Response(
                200,
                json=_lrclib_record(lrclib_id=10, plain_lyrics="plain only"),
            )
        if request.url.host == "lrclib.test" and request.url.path == "/api/search":
            return httpx.Response(
                200,
                json=[
                    _lrclib_record(
                        lrclib_id=11,
                        artist_name="Soolking",
                        track_name="Dalida",
                        duration=205.0,
                        synced_lyrics="[00:05.00] Dalida\n",
                    )
                ],
            )
        if request.url.path == "/rest/startScan.view":
            return _ok_scan()
        raise AssertionError(f"Unexpected request: {request.url}")

    cfg = Settings(api_music_dir=tmp_path, api_lrclib_url="https://lrclib.test")
    with TestClient(create_app(cfg, http_client=_make_mock_client(handler))) as client:
        resp = client.post(
            "/lyrics/song-1/fetch",
            auth=("alice", "pw"),
            json={"artist": "Soolking", "title": "Dalida", "duration": 204},
        )

    assert resp.status_code == 200
    assert resp.json()["lrclib_id"] == 11
    assert seen_get == {
        "artist_name": "Soolking",
        "track_name": "Dalida",
        "album_name": "Album",
        "duration": "204",
    }
    assert (tmp_path / "track.lrc").read_text(encoding="utf-8") == "[00:05.00] Dalida\n"


def test_fetch_concurrent_creation_returns_409(tmp_path: Path) -> None:
    """If .lrc is created while LRCLIB is in flight, force=false returns 409 without clobber."""
    (tmp_path / "race.mp3").write_bytes(b"ID3")
    lrc = tmp_path / "race.lrc"

    def handler(request: httpx.Request) -> httpx.Response:
        if request.url.path == "/rest/ping.view":
            return _ok_ping()
        if request.url.path == "/auth/login":
            return _ok_native_login()
        if request.url.path == "/api/song/song-1":
            return _ok_native_song(path="race.mp3")
        if request.url.host == "lrclib.test" and request.url.path == "/api/get":
            lrc.write_text("[00:01.00] winner\n", encoding="utf-8")
            return httpx.Response(200, json=_lrclib_record(synced_lyrics="[00:01.00] loser\n"))
        raise AssertionError(f"Unexpected request: {request.url}")

    cfg = Settings(api_music_dir=tmp_path, api_lrclib_url="https://lrclib.test")
    with TestClient(create_app(cfg, http_client=_make_mock_client(handler))) as client:
        resp = client.post("/lyrics/song-1/fetch", auth=("alice", "pw"))

    assert resp.status_code == 409
    assert lrc.read_text(encoding="utf-8") == "[00:01.00] winner\n"
    assert [p.name for p in tmp_path.iterdir() if p.name.endswith(".tmp")] == []


def test_fetch_lrclib_timeout_returns_503(tmp_path: Path) -> None:
    """LRCLIB network/timeout errors return 503 without creating files or calling scan."""
    (tmp_path / "track.mp3").write_bytes(b"ID3")

    def handler(request: httpx.Request) -> httpx.Response:
        if request.url.path == "/rest/ping.view":
            return _ok_ping()
        if request.url.path == "/auth/login":
            return _ok_native_login()
        if request.url.path == "/api/song/song-1":
            return _ok_native_song(path="track.mp3")
        if request.url.host == "lrclib.test":
            raise httpx.ReadTimeout("timed out", request=request)
        raise AssertionError(f"Unexpected request: {request.url}")

    cfg = Settings(api_music_dir=tmp_path, api_lrclib_url="https://lrclib.test")
    with TestClient(create_app(cfg, http_client=_make_mock_client(handler))) as client:
        resp = client.post("/lyrics/song-1/fetch", auth=("alice", "pw"))

    assert resp.status_code == 503
    assert not (tmp_path / "track.lrc").exists()


def test_native_api_resolves_real_path_ignoring_synthetic_subsonic_path(tmp_path: Path) -> None:
    """Native GET /api/song/{id} resolves real on-disk filename without calling getSong.view."""
    real_name = "YOUPPI OFFICIEL - YOUPPI X YOUPPI  F RASSI (1).mp3"
    (tmp_path / real_name).write_bytes(b"ID3")
    calls: list[str] = []

    def handler(request: httpx.Request) -> httpx.Response:
        calls.append(f"{request.method} {request.url.path}")
        if request.url.path == "/rest/ping.view":
            return _ok_ping()
        if request.url.path == "/auth/login":
            body = json.loads(request.content.decode("utf-8"))
            assert body == {"username": "AKRAM", "password": "valid-admin-password"}
            return _ok_native_login(token="jwt-admin")
        if request.url.path == "/api/song/RpSy4iYlWSpAgpaNkgu7aO":
            assert request.headers["x-nd-authorization"] == "Bearer jwt-admin"
            return _ok_native_song(
                song_id="RpSy4iYlWSpAgpaNkgu7aO",
                path=real_name,
                title="YOUPPI X YOUPPI / F RASSI",
                artist="YOUPPI OFFICIEL",
                album="Mix - Mc Artisan - arbazZ",
                duration=165.58,
            )
        if request.url.path == "/rest/getSong.view":
            return _ok_song(
                song_id="RpSy4iYlWSpAgpaNkgu7aO",
                path="YOUPPI OFFICIEL/Mix - Mc Artisan - arbazZ/YOUPPI X YOUPPI _ F RASSI.mp3",
            )
        raise AssertionError(f"Unexpected request: {request.url}")

    cfg = Settings(
        api_music_dir=tmp_path,
        navidrome_admin_user="AKRAM",
        navidrome_admin_password=SecretStr("valid-admin-password"),
    )
    subsonic_headers = {
        "X-Subsonic-User": "AKRAMm",
        "X-Subsonic-Token": "tok",
        "X-Subsonic-Salt": "salt",
    }
    with TestClient(create_app(cfg, http_client=_make_mock_client(handler))) as client:
        resp = client.get("/lyrics/RpSy4iYlWSpAgpaNkgu7aO", headers=subsonic_headers)

    assert resp.status_code == 200
    assert resp.json()["status"] == "missing"
    assert "GET /rest/getSong.view" not in calls


def test_native_jwt_cached_rotated_and_refreshed_on_401(tmp_path: Path) -> None:
    """Native JWT is cached, rotated from X-Nd-Authorization header, and refreshed on 401."""
    (tmp_path / "track.mp3").write_bytes(b"ID3")
    login_count = 0
    seen_auth_headers: list[str] = []
    song_calls = 0

    def handler(request: httpx.Request) -> httpx.Response:
        nonlocal login_count, song_calls
        if request.url.path == "/rest/ping.view":
            return _ok_ping()
        if request.url.path == "/auth/login":
            login_count += 1
            return _ok_native_login(token=f"jwt-{login_count}")
        if request.url.path == "/api/song/song-1":
            song_calls += 1
            auth_hdr = request.headers["x-nd-authorization"]
            seen_auth_headers.append(auth_hdr)
            if song_calls == 1:
                assert auth_hdr == "Bearer jwt-1"
                return _ok_native_song(
                    path="track.mp3",
                    headers={"X-Nd-Authorization": "jwt-rotated"},
                )
            if song_calls == 2:
                assert auth_hdr == "Bearer jwt-rotated"
                return _ok_native_song(path="track.mp3")
            if song_calls == 3:
                assert auth_hdr == "Bearer jwt-rotated"
                return httpx.Response(401, json={"error": "Not authenticated"})
            assert auth_hdr == "Bearer jwt-2"
            return _ok_native_song(path="track.mp3")
        raise AssertionError(f"Unexpected request: {request.url}")

    cfg = Settings(
        api_music_dir=tmp_path,
        navidrome_admin_user="AKRAM",
        navidrome_admin_password=SecretStr("admin-pw"),
    )
    with TestClient(create_app(cfg, http_client=_make_mock_client(handler))) as client:
        assert client.get("/lyrics/song-1", auth=("alice", "pw")).status_code == 200
        assert client.get("/lyrics/song-1", auth=("alice", "pw")).status_code == 200
        assert client.get("/lyrics/song-1", auth=("alice", "pw")).status_code == 200

    assert login_count == 2
    assert seen_auth_headers == [
        "Bearer jwt-1",
        "Bearer jwt-rotated",
        "Bearer jwt-rotated",
        "Bearer jwt-2",
    ]


def test_native_login_falls_back_to_caller_basic_when_admin_fails(tmp_path: Path) -> None:
    """When admin /auth/login returns 401, native API falls back to caller Basic credentials."""
    (tmp_path / "track.mp3").write_bytes(b"ID3")
    tried_logins: list[tuple[str, str]] = []

    def handler(request: httpx.Request) -> httpx.Response:
        if request.url.path == "/rest/ping.view":
            return _ok_ping()
        if request.url.path == "/auth/login":
            body = json.loads(request.content.decode("utf-8"))
            tried_logins.append((body["username"], body["password"]))
            if body["password"] == "stale-admin":
                return httpx.Response(401, json={"error": "Invalid username or password"})
            return _ok_native_login(token="jwt-caller")
        if request.url.path == "/api/song/song-1":
            assert request.headers["x-nd-authorization"] == "Bearer jwt-caller"
            return _ok_native_song(path="track.mp3")
        raise AssertionError(f"Unexpected request: {request.url}")

    cfg = Settings(
        api_music_dir=tmp_path,
        navidrome_admin_user="AKRAM",
        navidrome_admin_password=SecretStr("stale-admin"),
    )
    with TestClient(create_app(cfg, http_client=_make_mock_client(handler))) as client:
        resp = client.get("/lyrics/song-1", auth=("AKRAM", "real-caller-pw"))

    assert resp.status_code == 200
    assert tried_logins == [("AKRAM", "stale-admin"), ("AKRAM", "real-caller-pw")]


def test_native_leading_music_dir_prefix_and_escape_rejection(tmp_path: Path) -> None:
    """Matching music_dir prefix is stripped safely; traversal and sibling prefixes are 400."""
    library = tmp_path / "music"
    sibling = tmp_path / "music2"
    library.mkdir()
    sibling.mkdir()
    (library / "track.mp3").write_bytes(b"ID3")
    (sibling / "secret.mp3").write_bytes(b"ID3")

    returned_path = f"{library.as_posix()}/track.mp3"

    def handler(request: httpx.Request) -> httpx.Response:
        if request.url.path == "/rest/ping.view":
            return _ok_ping()
        if request.url.path == "/auth/login":
            return _ok_native_login()
        if request.url.path == "/api/song/song-1":
            return _ok_native_song(path=returned_path)
        raise AssertionError(f"Unexpected request: {request.url}")

    cfg = Settings(api_music_dir=library)
    with TestClient(create_app(cfg, http_client=_make_mock_client(handler))) as client:
        assert client.get("/lyrics/song-1", auth=("alice", "pw")).status_code == 200

        for bad in (
            f"{library.as_posix()}/../music2/secret.mp3",
            f"{sibling.as_posix()}/secret.mp3",
            library.as_posix(),
            f"{library.as_posix()}/./track.mp3",
            "/etc/passwd",
        ):
            returned_path = bad
            assert client.get("/lyrics/song-1", auth=("alice", "pw")).status_code == 400


@pytest.mark.parametrize(
    ("status_code", "payload", "expected_status"),
    [
        (404, {"error": "not found"}, 404),
        (500, {"error": "data not found"}, 404),
        (500, {"error": "database locked"}, 503),
    ],
)
def test_native_song_missing_and_server_errors(
    tmp_path: Path,
    status_code: int,
    payload: dict[str, str],
    expected_status: int,
) -> None:
    """Native 404 and Navidrome 0.61.2 500 'data not found' map to 404; other 500 maps to 503."""

    def handler(request: httpx.Request) -> httpx.Response:
        if request.url.path == "/rest/ping.view":
            return _ok_ping()
        if request.url.path == "/auth/login":
            return _ok_native_login()
        if request.url.path == "/api/song/missing-id":
            return httpx.Response(status_code, json=payload)
        raise AssertionError(f"Unexpected request: {request.url}")

    cfg = Settings(api_music_dir=tmp_path)
    with TestClient(create_app(cfg, http_client=_make_mock_client(handler))) as client:
        resp = client.get("/lyrics/missing-id", auth=("alice", "pw"))

    assert resp.status_code == expected_status


def test_subsonic_fallback_returns_502_when_native_unavailable_and_path_synthetic(
    tmp_path: Path,
) -> None:
    """Without native login, a synthetic Subsonic path missing on disk returns 502 (not 404)."""
    (tmp_path / "real-filename.mp3").write_bytes(b"ID3")

    def handler(request: httpx.Request) -> httpx.Response:
        if request.url.path == "/rest/ping.view":
            return _ok_ping()
        if request.url.path == "/auth/login":
            return httpx.Response(401, json={"error": "Invalid username or password"})
        if request.url.path == "/rest/getSong.view":
            return _ok_song(path="Artist/Album/Synthetic Title.mp3")
        raise AssertionError(f"Unexpected request: {request.url}")

    cfg = Settings(
        api_music_dir=tmp_path,
        navidrome_admin_user="AKRAM",
        navidrome_admin_password=SecretStr("stale"),
    )
    headers = {"X-Subsonic-User": "AKRAM", "X-Subsonic-Token": "tok", "X-Subsonic-Salt": "salt"}
    with TestClient(create_app(cfg, http_client=_make_mock_client(handler))) as client:
        resp = client.get("/lyrics/song-1", headers=headers)

    assert resp.status_code == 502


def test_put_lyrics_bad_creds_returns_401(tmp_path: Path) -> None:
    """Invalid Navidrome credentials return 401 before resolving paths or writing."""
    (tmp_path / "track.mp3").write_bytes(b"ID3")

    def handler(request: httpx.Request) -> httpx.Response:
        assert request.url.path == "/rest/ping.view"
        return httpx.Response(200, json={"subsonic-response": {"status": "failed"}})

    cfg = Settings(api_music_dir=tmp_path)
    with TestClient(create_app(cfg, http_client=_make_mock_client(handler))) as client:
        resp = client.put(
            "/lyrics/song-1",
            auth=("alice", "wrong"),
            json={"content": "[00:01.00] hi\n"},
        )

    assert resp.status_code == 401
    assert not (tmp_path / "track.lrc").exists()


def test_put_lyrics_saves_synced_utf8_and_triggers_incremental_scan(tmp_path: Path) -> None:
    """PUT /lyrics/{id} strips BOM, normalizes newlines, writes UTF-8 0644 .lrc, and scans."""
    sub = tmp_path / "Cheb Hasni"
    sub.mkdir()
    (sub / "Mazal - مزال.mp3").write_bytes(b"ID3")
    raw_content = (
        "\ufeff[00:01.25] مزال سوفونير عندي\r\n[00:05.50] Still in my heart\r[00:09.00] واه"
    )
    expected = "[00:01.25] مزال سوفونير عندي\n[00:05.50] Still in my heart\n[00:09.00] واه\n"
    scan_params: list[dict[str, str]] = []
    login_count = 0

    def handler(request: httpx.Request) -> httpx.Response:
        nonlocal login_count
        if request.url.path == "/rest/ping.view":
            return _ok_ping()
        if request.url.path == "/auth/login":
            login_count += 1
            return _ok_native_login(token="jwt-admin")
        if request.url.path == "/api/song/song-1":
            return _ok_native_song(path=f"{tmp_path.as_posix()}/Cheb Hasni/Mazal - مزال.mp3")
        if request.url.path == "/rest/startScan.view":
            scan_params.append(dict(request.url.params))
            return _ok_scan(count=20)
        raise AssertionError(f"Unexpected request: {request.url}")

    cfg = Settings(
        api_music_dir=tmp_path,
        navidrome_admin_user="admin",
        navidrome_admin_password=SecretStr("admin-pw"),
    )
    headers = {"X-Subsonic-User": "alice", "X-Subsonic-Token": "tok", "X-Subsonic-Salt": "salt"}
    with TestClient(create_app(cfg, http_client=_make_mock_client(handler))) as client:
        resp = client.put("/lyrics/song-1", headers=headers, json={"content": raw_content})
        read_resp = client.get("/lyrics/song-1", headers=headers)

    assert resp.status_code == 200
    body = resp.json()
    assert body["song_id"] == "song-1"
    assert body["status"] == "synced"
    assert body["saved"] is True
    assert body["overwritten"] is False
    assert body["existing_status"] == "missing"
    assert body["lrc_path"] == "Cheb Hasni/Mazal - مزال.lrc"
    assert str(tmp_path) not in resp.text
    assert body["size_bytes"] == len(expected.encode("utf-8"))
    assert body["updated_at"] == read_resp.json()["updated_at"]
    assert body["saved_by"] == "alice"
    assert body["scan_triggered"] is True
    assert body["scanning"] is True
    assert body["scan_count"] == 20

    lrc_file = sub / "Mazal - مزال.lrc"
    assert lrc_file.read_bytes() == expected.encode("utf-8")
    assert (lrc_file.stat().st_mode & 0o777) == 0o644
    assert [p.name for p in sub.iterdir() if p.name.endswith(".tmp")] == []
    assert len(scan_params) == 1
    assert scan_params[0]["u"] == "admin"
    assert "fullScan" not in scan_params[0]
    assert login_count == 1  # cached JWT reused by GET


def test_put_lyrics_saves_plain_and_upgrades_to_synced(tmp_path: Path) -> None:
    """PUT classifies timestamp-free lyrics as plain and allows upgrading plain to synced."""
    (tmp_path / "track.mp3").write_bytes(b"ID3")
    scan_calls = 0

    def handler(request: httpx.Request) -> httpx.Response:
        nonlocal scan_calls
        if request.url.path == "/rest/ping.view":
            return _ok_ping()
        if request.url.path == "/auth/login":
            return _ok_native_login()
        if request.url.path == "/api/song/song-1":
            return _ok_native_song(path="track.mp3")
        if request.url.path == "/rest/startScan.view":
            scan_calls += 1
            return _ok_scan()
        raise AssertionError(f"Unexpected request: {request.url}")

    cfg = Settings(api_music_dir=tmp_path)
    with TestClient(create_app(cfg, http_client=_make_mock_client(handler))) as client:
        plain_resp = client.put(
            "/lyrics/song-1",
            auth=("alice", "pw"),
            json={"content": "Line one\r\nسطر ثاني\r\n"},
        )
        assert plain_resp.status_code == 200
        assert plain_resp.json()["status"] == "plain"
        assert plain_resp.json()["overwritten"] is False
        assert (tmp_path / "track.lrc").read_text(encoding="utf-8") == "Line one\nسطر ثاني\n"

        synced_resp = client.put(
            "/lyrics/song-1",
            auth=("alice", "pw"),
            json={"content": "[00:01.00] Line one\n[00:04.00] سطر ثاني\n"},
        )
        assert synced_resp.status_code == 200
        assert synced_resp.json()["status"] == "synced"
        assert synced_resp.json()["overwritten"] is True
        assert synced_resp.json()["existing_status"] == "plain"
        assert (tmp_path / "track.lrc").read_text(
            encoding="utf-8"
        ) == "[00:01.00] Line one\n[00:04.00] سطر ثاني\n"

    assert scan_calls == 2


def test_put_lyrics_blocks_synced_to_plain_downgrade_unless_allowed(tmp_path: Path) -> None:
    """Overwriting synced .lrc with plain text returns 409 unless allow_downgrade=true."""
    (tmp_path / "track.mp3").write_bytes(b"ID3")
    lrc = tmp_path / "track.lrc"
    original = "[00:02.00] Keep timing\n"
    lrc.write_text(original, encoding="utf-8")
    scan_calls = 0

    def handler(request: httpx.Request) -> httpx.Response:
        nonlocal scan_calls
        if request.url.path == "/rest/ping.view":
            return _ok_ping()
        if request.url.path == "/auth/login":
            return _ok_native_login()
        if request.url.path == "/api/song/song-1":
            return _ok_native_song(path="track.mp3")
        if request.url.path == "/rest/startScan.view":
            scan_calls += 1
            return _ok_scan()
        raise AssertionError(f"Unexpected request: {request.url}")

    cfg = Settings(api_music_dir=tmp_path)
    with TestClient(create_app(cfg, http_client=_make_mock_client(handler))) as client:
        blocked = client.put(
            "/lyrics/song-1",
            auth=("alice", "pw"),
            json={"content": "Plain without timestamps"},
        )
        assert blocked.status_code == 409
        assert "allow_downgrade" in blocked.json()["detail"]
        assert lrc.read_text(encoding="utf-8") == original
        assert scan_calls == 0

        allowed = client.put(
            "/lyrics/song-1",
            auth=("alice", "pw"),
            json={"content": "Plain without timestamps", "allow_downgrade": True},
        )
        assert allowed.status_code == 200
        data = allowed.json()
        assert data["status"] == "plain"
        assert data["overwritten"] is True
        assert data["existing_status"] == "synced"
        assert lrc.read_text(encoding="utf-8") == "Plain without timestamps\n"
        assert scan_calls == 1


def test_put_lyrics_overwrite_false_uses_link_and_returns_409_on_conflict(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    """overwrite=false uses os.link, returns 409 if present, and handles concurrent races."""
    (tmp_path / "track.mp3").write_bytes(b"ID3")
    lrc = tmp_path / "track.lrc"
    scan_calls = 0

    def handler(request: httpx.Request) -> httpx.Response:
        nonlocal scan_calls
        if request.url.path == "/rest/ping.view":
            return _ok_ping()
        if request.url.path == "/auth/login":
            return _ok_native_login()
        if request.url.path == "/api/song/song-1":
            return _ok_native_song(path="track.mp3")
        if request.url.path == "/rest/startScan.view":
            scan_calls += 1
            return _ok_scan()
        raise AssertionError(f"Unexpected request: {request.url}")

    real_link = os.link
    link_calls = 0

    def tracking_link(src: os.PathLike[str] | str, dst: os.PathLike[str] | str) -> None:
        nonlocal link_calls
        link_calls += 1
        real_link(src, dst)

    monkeypatch.setattr(os, "link", tracking_link)

    cfg = Settings(api_music_dir=tmp_path)
    with TestClient(create_app(cfg, http_client=_make_mock_client(handler))) as client:
        created = client.put(
            "/lyrics/song-1",
            auth=("alice", "pw"),
            json={"content": "[00:01.00] first\n", "overwrite": False},
        )
        assert created.status_code == 200
        assert created.json()["overwritten"] is False
        assert link_calls == 1
        assert scan_calls == 1
        assert (lrc.stat().st_mode & 0o777) == 0o644

        conflict = client.put(
            "/lyrics/song-1",
            auth=("alice", "pw"),
            json={"content": "[00:01.00] second\n", "overwrite": False},
        )
        assert conflict.status_code == 409
        assert "overwrite" in conflict.json()["detail"]
        assert lrc.read_text(encoding="utf-8") == "[00:01.00] first\n"
        assert scan_calls == 1

        # Simulate a concurrent writer creating the file between pre-check and os.link.
        lrc.unlink()

        def racing_link(src: os.PathLike[str] | str, dst: os.PathLike[str] | str) -> None:
            lrc.write_text("[00:01.00] winner\n", encoding="utf-8")
            real_link(src, dst)

        monkeypatch.setattr(os, "link", racing_link)
        raced = client.put(
            "/lyrics/song-1",
            auth=("alice", "pw"),
            json={"content": "[00:01.00] loser\n", "overwrite": False},
        )
        assert raced.status_code == 409
        assert lrc.read_text(encoding="utf-8") == "[00:01.00] winner\n"
        assert [p.name for p in tmp_path.iterdir() if p.name.endswith(".tmp")] == []
        assert scan_calls == 1


@pytest.mark.parametrize(
    "bad_content",
    [
        "",
        "   ",
        "\r\n\t\r  ",
        "\ufeff",
        "\ufeff   \r\n",
        "[00:01.00] hello\x00world\n",
        "\x00",
    ],
)
def test_put_lyrics_rejects_empty_and_null_bytes_with_400(
    tmp_path: Path,
    bad_content: str,
) -> None:
    """Empty, whitespace-only, BOM-only, and null-byte payloads return 400 before Navidrome."""
    (tmp_path / "track.mp3").write_bytes(b"ID3")

    def handler(request: httpx.Request) -> httpx.Response:
        if request.url.path == "/rest/ping.view":
            return _ok_ping()
        raise AssertionError(f"Unexpected upstream request: {request.url}")

    cfg = Settings(api_music_dir=tmp_path)
    with TestClient(create_app(cfg, http_client=_make_mock_client(handler))) as client:
        resp = client.put(
            "/lyrics/song-1",
            auth=("alice", "pw"),
            json={"content": bad_content},
        )

    assert resp.status_code == 400
    assert not (tmp_path / "track.lrc").exists()


@pytest.mark.parametrize(
    "oversize_content",
    [
        "a" * (256 * 1024 + 1),
        "a" * (256 * 1024),  # appending trailing LF pushes normalized payload over 256 KiB
        "م" * (128 * 1024 + 1),  # 2 bytes per Arabic char in UTF-8 -> 256 KiB + 2 bytes
    ],
)
def test_put_lyrics_rejects_oversize_payload_with_413(
    tmp_path: Path,
    oversize_content: str,
) -> None:
    """Payloads exceeding 256 KiB UTF-8 return 413 without hitting Navidrome or writing."""
    (tmp_path / "track.mp3").write_bytes(b"ID3")

    def handler(request: httpx.Request) -> httpx.Response:
        if request.url.path == "/rest/ping.view":
            return _ok_ping()
        raise AssertionError(f"Unexpected upstream request: {request.url}")

    cfg = Settings(api_music_dir=tmp_path)
    with TestClient(create_app(cfg, http_client=_make_mock_client(handler))) as client:
        resp = client.put(
            "/lyrics/song-1",
            auth=("alice", "pw"),
            json={"content": oversize_content},
        )

    assert resp.status_code == 413
    assert not (tmp_path / "track.lrc").exists()


def test_put_lyrics_accepts_exact_max_size(tmp_path: Path) -> None:
    """A normalized payload of exactly 256 KiB UTF-8 is accepted."""
    (tmp_path / "track.mp3").write_bytes(b"ID3")
    exact_content = "a" * (256 * 1024 - 1) + "\n"

    def handler(request: httpx.Request) -> httpx.Response:
        if request.url.path == "/rest/ping.view":
            return _ok_ping()
        if request.url.path == "/auth/login":
            return _ok_native_login()
        if request.url.path == "/api/song/song-1":
            return _ok_native_song(path="track.mp3")
        if request.url.path == "/rest/startScan.view":
            return _ok_scan()
        raise AssertionError(f"Unexpected request: {request.url}")

    cfg = Settings(api_music_dir=tmp_path)
    with TestClient(create_app(cfg, http_client=_make_mock_client(handler))) as client:
        resp = client.put("/lyrics/song-1", auth=("alice", "pw"), json={"content": exact_content})

    assert resp.status_code == 200
    assert resp.json()["size_bytes"] == 256 * 1024


@pytest.mark.parametrize(
    ("status_code", "payload"),
    [
        (404, {"error": "not found"}),
        (500, {"error": "data not found"}),
    ],
)
def test_put_lyrics_missing_song_returns_404(
    tmp_path: Path,
    status_code: int,
    payload: dict[str, str],
) -> None:
    """Missing song in Navidrome returns 404 without writing files or calling startScan."""

    def handler(request: httpx.Request) -> httpx.Response:
        if request.url.path == "/rest/ping.view":
            return _ok_ping()
        if request.url.path == "/auth/login":
            return _ok_native_login()
        if request.url.path == "/api/song/missing-id":
            return httpx.Response(status_code, json=payload)
        raise AssertionError(f"Unexpected request: {request.url}")

    cfg = Settings(api_music_dir=tmp_path)
    with TestClient(create_app(cfg, http_client=_make_mock_client(handler))) as client:
        resp = client.put(
            "/lyrics/missing-id",
            auth=("alice", "pw"),
            json={"content": "[00:01.00] hi\n"},
        )

    assert resp.status_code == 404
    assert list(tmp_path.iterdir()) == []


def test_put_lyrics_full_scan_and_stale_admin_fallback(tmp_path: Path) -> None:
    """PUT forwards full_scan=true and falls back to caller creds when admin scan gets error 40."""
    (tmp_path / "track.mp3").write_bytes(b"ID3")
    scan_calls: list[dict[str, str]] = []

    def handler(request: httpx.Request) -> httpx.Response:
        if request.url.path == "/rest/ping.view":
            return _ok_ping()
        if request.url.path == "/auth/login":
            return httpx.Response(401, json={"error": "Invalid username or password"})
        if request.url.path == "/rest/getSong.view":
            return _ok_song(path="track.mp3")
        if request.url.path == "/rest/startScan.view":
            params = dict(request.url.params)
            scan_calls.append(params)
            if params.get("p") == "stale-pw":
                return httpx.Response(
                    200,
                    json={
                        "subsonic-response": {
                            "status": "failed",
                            "error": {"code": 40, "message": "Wrong username or password"},
                        }
                    },
                )
            return _ok_scan(count=21)
        raise AssertionError(f"Unexpected request: {request.url}")

    cfg = Settings(
        api_music_dir=tmp_path,
        navidrome_admin_user="AKRAM",
        navidrome_admin_password=SecretStr("stale-pw"),
    )
    headers = {"X-Subsonic-User": "AKRAM", "X-Subsonic-Token": "tok", "X-Subsonic-Salt": "salt"}
    with TestClient(create_app(cfg, http_client=_make_mock_client(handler))) as client:
        resp = client.put(
            "/lyrics/song-1",
            headers=headers,
            json={"content": "[00:01.00] synced\n", "full_scan": True},
        )

    assert resp.status_code == 200
    assert resp.json()["scan_triggered"] is True
    assert resp.json()["scan_count"] == 21
    assert len(scan_calls) == 2
    assert all(call["fullScan"] == "true" for call in scan_calls)
    assert scan_calls[1]["t"] == "tok"
