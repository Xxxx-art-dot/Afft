"""Tests for Navidrome Subsonic ping authentication."""

import httpx
import pytest
from fastapi.testclient import TestClient

from app.config import Settings
from app.main import create_app


def _make_mock_client(handler: httpx.MockTransport | object) -> httpx.AsyncClient:
    return httpx.AsyncClient(transport=httpx.MockTransport(handler))  # type: ignore[arg-type]


def test_auth_me_requires_credentials() -> None:
    """Missing credentials return 401 with Basic challenge."""

    def handler(request: httpx.Request) -> httpx.Response:
        raise AssertionError(f"Unexpected upstream request: {request.url}")

    with TestClient(create_app(Settings(), http_client=_make_mock_client(handler))) as client:
        response = client.get("/auth/me")

    assert response.status_code == 401
    assert response.headers["www-authenticate"] == 'Basic realm="music-companion"'


@pytest.mark.parametrize(
    "headers",
    [
        {"Authorization": "Bearer some-token"},
        {"Authorization": "Basic not-valid-base64!"},
        {"Authorization": "Basic dXNlcg=="},  # "user" without colon
        {"Authorization": "Basic dXNlcjo="},  # "user:" empty password
        {"Authorization": "Basic OnBhc3M="},  # ":pass" empty username
        {"X-Subsonic-User": "alice"},
        {"X-Subsonic-User": "alice", "X-Subsonic-Token": "tok"},
    ],
)
def test_auth_me_rejects_malformed_credentials(headers: dict[str, str]) -> None:
    """Malformed Basic or incomplete Subsonic headers return 401 without calling Navidrome."""

    def handler(request: httpx.Request) -> httpx.Response:
        raise AssertionError(f"Unexpected upstream request: {request.url}")

    with TestClient(create_app(Settings(), http_client=_make_mock_client(handler))) as client:
        response = client.get("/auth/me", headers=headers)

    assert response.status_code == 401


def test_auth_me_basic_success() -> None:
    """Valid Basic credentials succeed when Navidrome ping returns status=ok."""
    seen_params: dict[str, str] = {}

    def handler(request: httpx.Request) -> httpx.Response:
        assert request.url.path == "/rest/ping.view"
        seen_params.update(dict(request.url.params))
        return httpx.Response(200, json={"subsonic-response": {"status": "ok"}})

    cfg = Settings(api_navidrome_url="http://music-navidrome:4533/")
    with TestClient(create_app(cfg, http_client=_make_mock_client(handler))) as client:
        response = client.get("/auth/me", auth=("alice", "s3cr3t"))

    assert response.status_code == 200
    assert response.json() == {"username": "alice", "authenticated": True}
    assert seen_params == {
        "u": "alice",
        "p": "s3cr3t",
        "v": "1.16.1",
        "c": "music-companion",
        "f": "json",
    }


def test_auth_me_subsonic_token_success() -> None:
    """Valid Subsonic token headers forward u, t, and s to Navidrome ping."""
    seen_params: dict[str, str] = {}

    def handler(request: httpx.Request) -> httpx.Response:
        seen_params.update(dict(request.url.params))
        return httpx.Response(200, json={"subsonic-response": {"status": "ok"}})

    headers = {
        "X-Subsonic-User": "bob",
        "X-Subsonic-Token": "deadbeef",
        "X-Subsonic-Salt": "salty",
    }
    with TestClient(create_app(Settings(), http_client=_make_mock_client(handler))) as client:
        response = client.get("/auth/me", headers=headers)

    assert response.status_code == 200
    assert response.json() == {"username": "bob", "authenticated": True}
    assert seen_params == {
        "u": "bob",
        "t": "deadbeef",
        "s": "salty",
        "v": "1.16.1",
        "c": "music-companion",
        "f": "json",
    }


def test_auth_me_navidrome_failed_returns_401() -> None:
    """Navidrome Subsonic status=failed maps to 401."""

    def handler(request: httpx.Request) -> httpx.Response:
        return httpx.Response(
            200,
            json={
                "subsonic-response": {
                    "status": "failed",
                    "error": {"code": 40, "message": "Wrong username or password"},
                }
            },
        )

    with TestClient(create_app(Settings(), http_client=_make_mock_client(handler))) as client:
        response = client.get("/auth/me", auth=("alice", "wrong"))

    assert response.status_code == 401


def test_auth_me_navidrome_unreachable_returns_503() -> None:
    """Upstream network error returns 503 Service Unavailable."""

    def handler(request: httpx.Request) -> httpx.Response:
        raise httpx.ConnectError("connection refused", request=request)

    with TestClient(create_app(Settings(), http_client=_make_mock_client(handler))) as client:
        response = client.get("/auth/me", auth=("alice", "secret"))

    assert response.status_code == 503


def test_auth_me_navidrome_invalid_json_returns_502() -> None:
    """Malformed upstream JSON returns 502 Bad Gateway."""

    def handler(request: httpx.Request) -> httpx.Response:
        return httpx.Response(200, text="not-json")

    with TestClient(create_app(Settings(), http_client=_make_mock_client(handler))) as client:
        response = client.get("/auth/me", auth=("alice", "secret"))

    assert response.status_code == 502
