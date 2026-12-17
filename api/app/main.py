"""FastAPI companion application entrypoint."""

from typing import Annotated

from fastapi import Depends, FastAPI
from pydantic import BaseModel

from app.config import Settings, get_settings


class HealthResponse(BaseModel):
    """Health check response payload."""

    status: str
    service: str
    version: str


def create_app(settings: Settings | None = None) -> FastAPI:
    """Build and configure the FastAPI application."""
    resolved_settings = settings or get_settings()

    application = FastAPI(
        title=resolved_settings.app_name,
        version=resolved_settings.app_version,
    )

    def _get_app_settings() -> Settings:
        return resolved_settings

    @application.get("/health", response_model=HealthResponse, tags=["system"])
    def health(
        cfg: Annotated[Settings, Depends(_get_app_settings)],
    ) -> HealthResponse:
        """Return service health status for container and proxy checks."""
        return HealthResponse(
            status="ok",
            service=cfg.app_name,
            version=cfg.app_version,
        )

    return application


app = create_app()
