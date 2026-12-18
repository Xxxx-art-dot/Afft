"""Stateless authentication via Navidrome Subsonic ping."""

import base64
import binascii
from dataclasses import dataclass
from typing import Annotated

import httpx
from fastapi import Depends, HTTPException, Request, status

from app.config import Settings

_AUTH_CHALLENGE_HEADERS = {"WWW-Authenticate": 'Basic realm="music-companion"'}


@dataclass(frozen=True, slots=True)
class SubsonicCredentials:
    """Extracted Subsonic credentials (password or salted MD5 token)."""

    username: str
    password: str | None = None
    token: str | None = None
    salt: str | None = None


@dataclass(frozen=True, slots=True)
class AuthenticatedUser:
    """Authenticated Navidrome user identity."""

    username: str


def _unauthorized(detail: str) -> HTTPException:
    return HTTPException(
        status_code=status.HTTP_401_UNAUTHORIZED,
        detail=detail,
        headers=_AUTH_CHALLENGE_HEADERS,
    )


def extract_credentials(request: Request) -> SubsonicCredentials:
    """Extract Basic or Subsonic token credentials from request headers."""
    auth_header = request.headers.get("authorization")
    if auth_header is not None:
        scheme, _, encoded = auth_header.partition(" ")
        if scheme.lower() != "basic" or not encoded.strip():
            raise _unauthorized("Invalid authentication scheme")

        try:
            decoded = base64.b64decode(encoded.strip(), validate=True).decode("utf-8")
        except (binascii.Error, UnicodeDecodeError) as exc:
            raise _unauthorized("Invalid Basic credentials") from exc

        if ":" not in decoded:
            raise _unauthorized("Invalid username or password")
        username, password = decoded.split(":", 1)
        if not username or not password:
            raise _unauthorized("Invalid username or password")
        return SubsonicCredentials(username=username, password=password)

    sub_user = request.headers.get("x-subsonic-user")
    sub_token = request.headers.get("x-subsonic-token")
    sub_salt = request.headers.get("x-subsonic-salt")
    if any(value is not None for value in (sub_user, sub_token, sub_salt)):
        if not sub_user or not sub_token or not sub_salt:
            raise _unauthorized("Incomplete Subsonic authentication headers")
        return SubsonicCredentials(username=sub_user, token=sub_token, salt=sub_salt)

    raise _unauthorized("Not authenticated")


def build_subsonic_params(
    creds: SubsonicCredentials,
    settings: Settings,
    extra: dict[str, str] | None = None,
) -> dict[str, str]:
    """Build Subsonic query parameters for a Navidrome /rest/*.view request."""
    params: dict[str, str] = {
        "u": creds.username,
        "v": settings.api_subsonic_api_version,
        "c": settings.api_subsonic_client_name,
        "f": "json",
    }
    if creds.password is not None:
        params["p"] = creds.password
    elif creds.token is not None and creds.salt is not None:
        params["t"] = creds.token
        params["s"] = creds.salt
    else:
        raise _unauthorized("Invalid credentials")
    if extra:
        params.update(extra)
    return params


async def verify_navidrome_credentials(
    creds: SubsonicCredentials,
    settings: Settings,
    http_client: httpx.AsyncClient,
) -> AuthenticatedUser:
    """Verify user credentials against Navidrome /rest/ping.view."""
    ping_url = f"{settings.api_navidrome_url.rstrip('/')}/rest/ping.view"
    params = build_subsonic_params(creds, settings)

    try:
        response = await http_client.get(
            ping_url,
            params=params,
            timeout=settings.api_navidrome_timeout_seconds,
        )
    except httpx.HTTPError as exc:
        raise HTTPException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            detail="Navidrome authentication service unavailable",
        ) from exc

    if response.status_code in (401, 403):
        raise _unauthorized("Invalid Navidrome credentials")
    if response.status_code >= 500:
        raise HTTPException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            detail="Navidrome authentication service unavailable",
        )
    if response.status_code != 200:
        raise HTTPException(
            status_code=status.HTTP_502_BAD_GATEWAY,
            detail="Unexpected response from Navidrome",
        )

    try:
        payload = response.json()
        subsonic = payload["subsonic-response"]
        subsonic_status = subsonic["status"]
    except (ValueError, KeyError, TypeError) as exc:
        raise HTTPException(
            status_code=status.HTTP_502_BAD_GATEWAY,
            detail="Invalid response from Navidrome",
        ) from exc

    if subsonic_status != "ok":
        raise _unauthorized("Invalid Navidrome credentials")

    return AuthenticatedUser(username=creds.username)


def get_app_settings(request: Request) -> Settings:
    """Retrieve application settings stored on app state."""
    return request.app.state.settings  # type: ignore[no-any-return]


def get_http_client(request: Request) -> httpx.AsyncClient:
    """Retrieve shared AsyncClient stored on app state."""
    return request.app.state.http_client  # type: ignore[no-any-return]


async def get_current_user(
    request: Request,
    settings: Annotated[Settings, Depends(get_app_settings)],
    http_client: Annotated[httpx.AsyncClient, Depends(get_http_client)],
) -> AuthenticatedUser:
    """Authenticate the caller via Navidrome Subsonic ping."""
    creds = extract_credentials(request)
    return await verify_navidrome_credentials(creds, settings, http_client)
