"""FastAPI companion application entrypoint."""

from collections.abc import AsyncIterator
from contextlib import asynccontextmanager
from typing import Annotated

import httpx
from fastapi import Depends, FastAPI, File, Request, UploadFile, status
from pydantic import BaseModel

from app.auth import (
    AuthenticatedUser,
    extract_credentials,
    get_app_settings,
    get_current_user,
    get_http_client,
)
from app.config import Settings, get_settings
from app.ingest import save_upload_file, trigger_navidrome_scan
from app.karaoke import SeparationQueueStore
from app.karaoke import router as karaoke_router
from app.lyrics import NavidromeJwtCache
from app.lyrics import router as lyrics_router


class HealthResponse(BaseModel):
    """Health check response payload."""

    status: str
    service: str
    version: str


class AuthMeResponse(BaseModel):
    """Authenticated caller identity response payload."""

    username: str
    authenticated: bool


class IngestResponse(BaseModel):
    """Song ingest response payload."""

    filename: str
    size_bytes: int
    uploaded_by: str
    scan_triggered: bool
    scanning: bool
    scan_count: int | None = None


def create_app(
    settings: Settings | None = None,
    http_client: httpx.AsyncClient | None = None,
) -> FastAPI:
    """Build and configure the FastAPI application."""
    resolved_settings = settings or get_settings()

    @asynccontextmanager
    async def lifespan(application: FastAPI) -> AsyncIterator[None]:
        if resolved_settings.api_data_dir.is_dir():
            queue_store = SeparationQueueStore(resolved_settings.api_data_dir / "api.db")
            queue_store.init_db()
            application.state.separation_queue_store = queue_store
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
    application.state.navidrome_jwt_cache = NavidromeJwtCache()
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

    @application.post(
        "/ingest",
        response_model=IngestResponse,
        status_code=status.HTTP_201_CREATED,
        tags=["library"],
    )
    async def ingest_track(
        request: Request,
        user: Annotated[AuthenticatedUser, Depends(get_current_user)],
        cfg: Annotated[Settings, Depends(get_app_settings)],
        client: Annotated[httpx.AsyncClient, Depends(get_http_client)],
        file: Annotated[UploadFile, File(...)],
    ) -> IngestResponse:
        """Save an uploaded audio track to the library and trigger a Navidrome scan."""
        creds = extract_credentials(request)
        dest_path, size_bytes = await save_upload_file(
            upload=file,
            target_dir=cfg.api_music_dir,
            max_bytes=cfg.api_max_upload_mb * 1024 * 1024,
        )
        scanning, scan_count = await trigger_navidrome_scan(
            settings=cfg,
            http_client=client,
            fallback_creds=creds,
        )
        return IngestResponse(
            filename=dest_path.name,
            size_bytes=size_bytes,
            uploaded_by=user.username,
            scan_triggered=True,
            scanning=scanning,
            scan_count=scan_count,
        )

    application.include_router(lyrics_router)
    application.include_router(karaoke_router)

    return application


app = create_app()
