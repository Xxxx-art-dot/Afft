"""FastAPI companion application entrypoint."""

from collections.abc import AsyncIterator
from contextlib import asynccontextmanager
from typing import Annotated

import httpx
from fastapi import Depends, FastAPI
from pydantic import BaseModel

from app.auth import AuthenticatedUser, get_app_settings, get_current_user
from app.config import Settings, get_settings


class HealthResponse(BaseModel):
    """Health check response payload."""

    status: str
    service: str
    version: str


class AuthMeResponse(BaseModel):
    """Authenticated caller identity response payload."""

    username: str
    authenticated: bool


def create_app(
    settings: Settings | None = None,
    http_client: httpx.AsyncClient | None = None,
) -> FastAPI:
    """Build and configure the FastAPI application."""
    resolved_settings = settings or get_settings()

    @asynccontextmanager
    async def lifespan(application: FastAPI) -> AsyncIterator[None]:
        owns_client = http_client is None
        client = http_client or httpx.AsyncClient()
        application.state.http_client = client
        try:
            yield
        finally:
            if owns_client:
                await client.aclose()

    application = FastAPI(
        title=resolved_settings.app_name,
        version=resolved_settings.app_version,
        lifespan=lifespan,
    )
    application.state.settings = resolved_settings
    if http_client is not None:
        application.state.http_client = http_client

    @application.get("/health", response_model=HealthResponse, tags=["system"])
    def health(
        cfg: Annotated[Settings, Depends(get_app_settings)],
    ) -> HealthResponse:
        """Return service health status for container and proxy checks."""
        return HealthResponse(
            status="ok",
            service=cfg.app_name,
            version=cfg.app_version,
        )

    @application.get("/auth/me", response_model=AuthMeResponse, tags=["auth"])
    def auth_me(
        user: Annotated[AuthenticatedUser, Depends(get_current_user)],
    ) -> AuthMeResponse:
        """Verify credentials against Navidrome and return the caller username."""
        return AuthMeResponse(username=user.username, authenticated=True)

    return application


app = create_app()
