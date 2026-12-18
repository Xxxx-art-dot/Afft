"""Tests for SQLite vocal-separation queue endpoints, store, and worker CLI."""

import json
from collections.abc import Callable
from pathlib import Path

import httpx
import pytest
from fastapi.testclient import TestClient

from app.config import Settings
from app.karaoke import SeparationQueueStore, _run_cli, inspect_stems
from app.main import create_app


def _make_mock_client(handler: Callable[[httpx.Request], httpx.Response]) -> httpx.AsyncClient:
    return httpx.AsyncClient(transport=httpx.MockTransport(handler))


def _ok_ping() -> httpx.Response:
    return httpx.Response(200, json={"subsonic-response": {"status": "ok"}})


def _ok_native_login(token: str = "jwt-karaoke") -> httpx.Response:
    return httpx.Response(200, json={"id": "u-1", "username": "alice", "token": token})


def _ok_native_song(
    *,
    song_id: str = "song_1",
    path: str = "Artist - Track.mp3",
    title: str = "Track",
    artist: str = "Artist",
    duration: float = 180.0,
) -> httpx.Response:
    return httpx.Response(
        200,
        json={
            "id": song_id,
            "path": path,
            "title": title,
            "artist": artist,
            "album": "Album",
            "duration": duration,
        },
    )


def _write_stems(stems_dir: Path, song_id: str, *, with_meta: bool = True) -> Path:
    song_dir = stems_dir / song_id
    song_dir.mkdir(parents=True, exist_ok=True)
    (song_dir / "instrumental.opus").write_bytes(b"OggS-inst-data")
    (song_dir / "vocals.opus").write_bytes(b"OggS-voc-data")
    if with_meta:
        (song_dir / "meta.json").write_text(
            json.dumps(
                {
                    "song_id": song_id,
                    "model": "UVR_MDXNET_1_9703.onnx",
                    "created_utc": "2026-12-17T11:03:27Z",
                }
            ),
            encoding="utf-8",
        )
    return song_dir


def _make_settings(tmp_path: Path) -> Settings:
    music = tmp_path / "music"
    data = tmp_path / "data"
    stems = tmp_path / "stems"
    music.mkdir(exist_ok=True)
    data.mkdir(exist_ok=True)
    stems.mkdir(exist_ok=True)
    return Settings(api_music_dir=music, api_data_dir=data, api_stems_dir=stems)


def test_karaoke_endpoints_require_auth(tmp_path: Path) -> None:
    """All /karaoke endpoints return 401 when unauthenticated."""

    def handler(request: httpx.Request) -> httpx.Response:
        raise AssertionError(f"Unexpected upstream request: {request.url}")

    cfg = _make_settings(tmp_path)
    with TestClient(create_app(cfg, http_client=_make_mock_client(handler))) as client:
        assert client.post("/karaoke/queue/song_1").status_code == 401
        assert client.post("/karaoke/queue/song_1", json={"force": False}).status_code == 401
        assert client.get("/karaoke/queue").status_code == 401
        assert client.get("/karaoke/status/song_1").status_code == 401
        assert client.delete("/karaoke/queue/song_1").status_code == 401


def test_karaoke_bad_creds_returns_401(tmp_path: Path) -> None:
    """Invalid credentials return 401 before touching SQLite or Navidrome song API."""

    def handler(request: httpx.Request) -> httpx.Response:
        assert request.url.path == "/rest/ping.view"
        return httpx.Response(200, json={"subsonic-response": {"status": "failed"}})

    cfg = _make_settings(tmp_path)
    with TestClient(create_app(cfg, http_client=_make_mock_client(handler))) as client:
        assert client.post("/karaoke/queue/song_1", auth=("alice", "bad")).status_code == 401
        assert client.get("/karaoke/queue", auth=("alice", "bad")).status_code == 401


@pytest.mark.parametrize("bad_id", ["bad.id", "bad id", "a$b", "x" * 257])
def test_karaoke_rejects_invalid_song_ids(tmp_path: Path, bad_id: str) -> None:
    """Song IDs outside ^[A-Za-z0-9_-]{1,256}$ return 400."""

    def handler(request: httpx.Request) -> httpx.Response:
        if request.url.path == "/rest/ping.view":
            return _ok_ping()
        raise AssertionError(f"Unexpected upstream request: {request.url}")

    cfg = _make_settings(tmp_path)
    with TestClient(create_app(cfg, http_client=_make_mock_client(handler))) as client:
        assert client.post(f"/karaoke/queue/{bad_id}", auth=("alice", "pw")).status_code == 400
        assert client.get(f"/karaoke/status/{bad_id}", auth=("alice", "pw")).status_code == 400
        assert client.delete(f"/karaoke/queue/{bad_id}", auth=("alice", "pw")).status_code == 400


def test_enqueue_dedup_list_status_and_cancel_lifecycle(tmp_path: Path) -> None:
    """Enqueueing persists in SQLite, deduplicates, orders FIFO, and supports cancel."""
    cfg = _make_settings(tmp_path)
    (cfg.api_music_dir / "track1.mp3").write_bytes(b"ID3")
    (cfg.api_music_dir / "track2.mp3").write_bytes(b"ID3")

    songs = {
        "song_1": ("track1.mp3", "Didi", "Cheb Khaled", 240.0),
        "song_2": ("track2.mp3", "Ya Rayah", "Rachid Taha", 310.0),
    }

    def handler(request: httpx.Request) -> httpx.Response:
        if request.url.path == "/rest/ping.view":
            return _ok_ping()
        if request.url.path == "/auth/login":
            return _ok_native_login()
        if request.url.path.startswith("/api/song/"):
            sid = request.url.path.rsplit("/", 1)[-1]
            if sid not in songs:
                return httpx.Response(404, json={"error": "not found"})
            path, title, artist, dur = songs[sid]
            return _ok_native_song(song_id=sid, path=path, title=title, artist=artist, duration=dur)
        raise AssertionError(f"Unexpected request: {request.url}")

    with TestClient(create_app(cfg, http_client=_make_mock_client(handler))) as client:
        missing_song = client.post("/karaoke/queue/unknown_1", auth=("alice", "pw"))
        assert missing_song.status_code == 404

        first = client.post("/karaoke/queue/song_1", auth=("alice", "pw"))
        assert first.status_code == 202
        body1 = first.json()
        assert body1["status"] == "queued"
        assert body1["queued"] is True
        assert body1["already_queued"] is False
        assert body1["queue_position"] == 1
        assert body1["window_start_utc"] == "01:00"
        assert body1["window_end_utc"] == "06:00"
        assert str(tmp_path) not in first.text

        dup = client.post("/karaoke/queue/song_1", auth=("alice", "pw"))
        assert dup.status_code == 200
        assert dup.json()["queued"] is False
        assert dup.json()["already_queued"] is True
        assert dup.json()["queue_position"] == 1

        second = client.post("/karaoke/queue/song_2", auth=("alice", "pw"))
        assert second.status_code == 202
        assert second.json()["queue_position"] == 2

        listed = client.get("/karaoke/queue", auth=("alice", "pw"))
        assert listed.status_code == 200
        q = listed.json()
        assert q["queued_count"] == 2
        assert q["running_count"] == 0
        assert [j["song_id"] for j in q["jobs"]] == ["song_1", "song_2"]
        assert [j["queue_position"] for j in q["jobs"]] == [1, 2]
        assert str(tmp_path) not in listed.text
        assert "rel_path" not in q["jobs"][0]

        st = client.get("/karaoke/status/song_2", auth=("alice", "pw"))
        assert st.status_code == 200
        assert st.json()["status"] == "queued"
        assert st.json()["queue_position"] == 2
        assert st.json()["stems_ready"] is False

        assert client.get("/karaoke/status/never_seen", auth=("alice", "pw")).json()["status"] == (
            "not_queued"
        )

        # Cancel song_1 -> song_2 moves to position 1
        removed = client.delete("/karaoke/queue/song_1", auth=("alice", "pw"))
        assert removed.status_code == 200
        assert removed.json() == {
            "song_id": "song_1",
            "removed": True,
            "previous_status": "queued",
        }
        assert client.delete("/karaoke/queue/song_1", auth=("alice", "pw")).status_code == 404
        assert (
            client.get("/karaoke/status/song_2", auth=("alice", "pw")).json()["queue_position"] == 1
        )


def test_ready_stems_detected_without_db_row_and_force_requeue(tmp_path: Path) -> None:
    """Pre-existing stems report ready; enqueue skips unless force=true."""
    cfg = _make_settings(tmp_path)
    (cfg.api_music_dir / "track.mp3").write_bytes(b"ID3")
    _write_stems(cfg.api_stems_dir, "P1Q1JvMiGaDz0WYpsRChJa")

    def handler(request: httpx.Request) -> httpx.Response:
        if request.url.path == "/rest/ping.view":
            return _ok_ping()
        if request.url.path == "/auth/login":
            return _ok_native_login()
        if request.url.path == "/api/song/P1Q1JvMiGaDz0WYpsRChJa":
            return _ok_native_song(song_id="P1Q1JvMiGaDz0WYpsRChJa", path="track.mp3")
        raise AssertionError(f"Unexpected request: {request.url}")

    with TestClient(create_app(cfg, http_client=_make_mock_client(handler))) as client:
        st = client.get("/karaoke/status/P1Q1JvMiGaDz0WYpsRChJa", auth=("alice", "pw"))
        assert st.status_code == 200
        data = st.json()
        assert data["status"] == "ready"
        assert data["stems_ready"] is True
        assert data["instrumental_bytes"] == len(b"OggS-inst-data")
        assert data["vocals_bytes"] == len(b"OggS-voc-data")
        assert data["model"] == "UVR_MDXNET_1_9703.onnx"
        assert data["stems_created_at"] == "2026-12-17T11:03:27Z"

        skip = client.post("/karaoke/queue/P1Q1JvMiGaDz0WYpsRChJa", auth=("alice", "pw"))
        assert skip.status_code == 200
        assert skip.json()["status"] == "ready"
        assert skip.json()["queued"] is False

        forced = client.post(
            "/karaoke/queue/P1Q1JvMiGaDz0WYpsRChJa",
            auth=("alice", "pw"),
            json={"force": True},
        )
        assert forced.status_code == 202
        assert forced.json()["status"] == "queued"
        assert forced.json()["queued"] is True


def test_enqueue_rejects_traversal_and_inspect_stems_rejects_symlink(tmp_path: Path) -> None:
    """Path traversal in audio path returns 400; escaping stem symlinks are ignored."""
    cfg = _make_settings(tmp_path)
    outside = tmp_path / "outside"
    outside.mkdir()
    (outside / "secret.mp3").write_bytes(b"ID3")
    (outside / "instrumental.opus").write_bytes(b"OggS")
    (outside / "vocals.opus").write_bytes(b"OggS")
    (cfg.api_stems_dir / "sym_song").symlink_to(outside)

    assert inspect_stems(cfg.api_stems_dir, "sym_song").ready is False

    def handler(request: httpx.Request) -> httpx.Response:
        if request.url.path == "/rest/ping.view":
            return _ok_ping()
        if request.url.path == "/auth/login":
            return _ok_native_login()
        if request.url.path == "/api/song/bad_path_song":
            return _ok_native_song(song_id="bad_path_song", path="../outside/secret.mp3")
        raise AssertionError(f"Unexpected request: {request.url}")

    with TestClient(create_app(cfg, http_client=_make_mock_client(handler))) as client:
        resp = client.post("/karaoke/queue/bad_path_song", auth=("alice", "pw"))
        assert resp.status_code == 400
        assert client.get("/karaoke/queue", auth=("alice", "pw")).json()["jobs"] == []


def test_running_job_cannot_be_cancelled_and_failed_job_requeues_cleanly(tmp_path: Path) -> None:
    """Running jobs block DELETE (409) and idempotent POST; failed OOM jobs can be re-queued."""
    cfg = _make_settings(tmp_path)
    (cfg.api_music_dir / "track.mp3").write_bytes(b"ID3")
    store = SeparationQueueStore(cfg.api_data_dir / "api.db")
    store.enqueue(
        song_id="song_1",
        rel_path="track.mp3",
        title="Track",
        artist="Artist",
        duration_sec=180.0,
        requested_by="alice",
        force=False,
    )
    claimed = store.claim_next()
    assert claimed is not None and claimed.status == "running" and claimed.attempts == 1
    # Single-worker invariant: claiming while one job is running returns None.
    assert store.claim_next() is None

    def handler(request: httpx.Request) -> httpx.Response:
        if request.url.path == "/rest/ping.view":
            return _ok_ping()
        if request.url.path == "/auth/login":
            return _ok_native_login()
        if request.url.path == "/api/song/song_1":
            return _ok_native_song(song_id="song_1", path="track.mp3")
        raise AssertionError(f"Unexpected request: {request.url}")

    with TestClient(create_app(cfg, http_client=_make_mock_client(handler))) as client:
        assert client.delete("/karaoke/queue/song_1", auth=("alice", "pw")).status_code == 409
        running_post = client.post("/karaoke/queue/song_1", auth=("alice", "pw"))
        assert running_post.status_code == 200
        assert running_post.json()["status"] == "running"
        assert running_post.json()["queued"] is False

        # Mark OOM-failed: not auto-retried by claim_next, visible in status, manual retry works.
        store.mark_failed(
            "song_1",
            exit_code=137,
            oom_killed=True,
            error="Worker OOM-killed (1024m limit)",
        )
        assert store.claim_next() is None
        st = client.get("/karaoke/status/song_1", auth=("alice", "pw")).json()
        assert st["status"] == "failed"
        assert st["oom_killed"] is True
        assert "OOM" in st["last_error"]

        requeued = client.post("/karaoke/queue/song_1", auth=("alice", "pw"))
        assert requeued.status_code == 202
        assert requeued.json()["status"] == "queued"
        st2 = client.get("/karaoke/status/song_1", auth=("alice", "pw")).json()
        assert st2["status"] == "queued"
        assert st2["oom_killed"] is False
        assert st2["last_error"] is None


def test_worker_cli_lifecycle_and_recovery(
    tmp_path: Path,
    monkeypatch: pytest.MonkeyPatch,
    capsys: pytest.CaptureFixture[str],
) -> None:
    """CLI subcommands drive init, claim, requeue, recover-stale, mark-done, and mark-failed."""
    cfg = _make_settings(tmp_path)
    monkeypatch.setattr("app.karaoke.get_settings", lambda: cfg)

    assert _run_cli(["init"]) == 0
    store = SeparationQueueStore(cfg.api_data_dir / "api.db")
    store.enqueue(
        song_id="s1",
        rel_path="a.mp3",
        title="A",
        artist="X",
        duration_sec=120.0,
        requested_by="alice",
        force=False,
    )
    store.enqueue(
        song_id="s2",
        rel_path="b.mp3",
        title="B",
        artist="Y",
        duration_sec=150.0,
        requested_by="alice",
        force=True,
    )

    assert _run_cli(["queue-count"]) == 0
    assert capsys.readouterr().out.strip() == "2"

    assert _run_cli(["claim-next"]) == 0
    claimed = json.loads(capsys.readouterr().out)
    assert claimed["song_id"] == "s1"
    assert claimed["rel_path"] == "a.mp3"
    assert claimed["force"] is False

    # Window closed -> requeue restores status=queued and attempt count
    assert _run_cli(["requeue", "--song-id", "s1", "--reason", "Night window closed"]) == 0
    job1 = store.get_job("s1")
    assert job1 is not None and job1.status == "queued" and job1.attempts == 0

    # Claim again, simulate crash -> recover-stale returns it to queued
    assert _run_cli(["claim-next"]) == 0
    capsys.readouterr()
    assert _run_cli(["recover-stale"]) == 0
    assert capsys.readouterr().out.strip() == "1"

    # Claim s1, mark-done fails without stems, then succeeds after stems exist
    assert _run_cli(["claim-next"]) == 0
    capsys.readouterr()
    assert _run_cli(["mark-done", "--song-id", "s1"]) == 2
    capsys.readouterr()
    _write_stems(cfg.api_stems_dir, "s1")
    assert _run_cli(["mark-done", "--song-id", "s1"]) == 0
    done_job = store.get_job("s1")
    assert done_job is not None and done_job.status == "done"

    # Claim s2, mark-failed with --oom
    assert _run_cli(["claim-next"]) == 0
    claimed2 = json.loads(capsys.readouterr().out)
    assert claimed2["song_id"] == "s2" and claimed2["force"] is True
    assert (
        _run_cli(
            [
                "mark-failed",
                "--song-id",
                "s2",
                "--exit-code",
                "137",
                "--oom",
                "--error",
                "OOMKilled",
            ]
        )
        == 0
    )
    failed_job = store.get_job("s2")
    assert failed_job is not None and failed_job.status == "failed" and failed_job.oom_killed

    # Queue is now empty -> claim-next outputs nothing
    assert _run_cli(["claim-next"]) == 0
    assert capsys.readouterr().out.strip() == ""
