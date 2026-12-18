"""Application configuration loaded from environment variables."""

from functools import lru_cache
from pathlib import Path
from typing import Literal

from pydantic import Field, SecretStr
from pydantic_settings import BaseSettings, SettingsConfigDict


class Settings(BaseSettings):
    """Runtime settings for the companion API."""

    model_config = SettingsConfigDict(
        env_file=".env",
        env_file_encoding="utf-8",
        case_sensitive=False,
        extra="ignore",
    )

    app_name: str = "music-companion-api"
    app_version: str = "0.1.0"
    api_host: str = "0.0.0.0"
    api_port: int = Field(default=8010, ge=1, le=65535)
    api_workers: int = Field(default=1, ge=1, le=2)
    api_log_level: Literal["critical", "error", "warning", "info", "debug", "trace"] = "info"
    api_secret_key: SecretStr = Field(default=SecretStr(""))
    api_navidrome_url: str = "http://music-navidrome:4533"
    api_navidrome_timeout_seconds: float = Field(default=5.0, gt=0.0, le=30.0)
    api_subsonic_client_name: str = "music-companion"
    api_subsonic_api_version: str = "1.16.1"
    api_music_dir: Path = Path("/music")
    api_data_dir: Path = Path("/data")
    api_stems_dir: Path = Path("/stems")
    api_max_upload_mb: int = Field(default=100, ge=1, le=500)
    api_lrclib_url: str = "https://lrclib.net"
    api_lrclib_timeout_seconds: float = Field(default=10.0, gt=0.0, le=30.0)
    api_lrclib_user_agent: str = (
        "AKRAM-HUB-Companion/0.1.0 (https://github.com/local/music-project; self-hosted)"
    )
    api_lrclib_max_duration_diff_seconds: float = Field(default=15.0, ge=1.0, le=120.0)
    separation_window_start: str = "01:00"
    separation_window_end: str = "06:00"
    navidrome_admin_user: str = ""
    navidrome_admin_password: SecretStr = Field(default=SecretStr(""))


@lru_cache
def get_settings() -> Settings:
    """Return a cached Settings instance."""
    return Settings()
