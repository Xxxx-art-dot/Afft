"""Tests for health endpoint and application settings."""

import pytest
from fastapi.testclient import TestClient
from pydantic import SecretStr, ValidationError

from app.config import Settings, get_settings
from app.main import create_app


def test_health_returns_ok() -> None:
    """GET /health returns 200 and expected metadata without leaking secrets."""
    cfg = Settings(api_secret_key=SecretStr("super-secret-test-value"))
    client = TestClient(create_app(cfg))

    response = client.get("/health")

    assert response.status_code == 200
    assert response.json() == {
        "status": "ok",
        "service": "music-companion-api",
        "version": "0.1.0",
    }
    assert "super-secret-test-value" not in response.text


def test_settings_reads_environment_overrides(monkeypatch: pytest.MonkeyPatch) -> None:
    """Settings loads API_* environment variables and masks secret key."""
    monkeypatch.setenv("API_SECRET_KEY", "env-secret-value")
    monkeypatch.setenv("API_NAVIDROME_URL", "http://navidrome.local:4533")
    monkeypatch.setenv("API_WORKERS", "2")
    get_settings.cache_clear()
    try:
        cfg = get_settings()
        assert cfg.api_secret_key.get_secret_value() == "env-secret-value"
        assert cfg.api_navidrome_url == "http://navidrome.local:4533"
        assert cfg.api_workers == 2
        assert "env-secret-value" not in repr(cfg)
    finally:
        get_settings.cache_clear()


def test_settings_rejects_more_than_two_workers() -> None:
    """Settings enforces the 1-2 Uvicorn worker budget."""
    with pytest.raises(ValidationError):
        Settings(api_workers=3)
