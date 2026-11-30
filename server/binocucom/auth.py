"""Bearer token storage and checking.

The token lives in <state_dir>/token (off Drive). It is created on first use and
re-read whenever the file changes, so rotating it doesn't need a restart.
"""

from __future__ import annotations

import hmac
import secrets
import threading
from pathlib import Path

from fastapi import HTTPException, Request, WebSocket, status

TOKEN_FILENAME = "token"


class TokenStore:
    def __init__(self, state_dir: Path):
        self.path = state_dir / TOKEN_FILENAME
        self._lock = threading.Lock()
        self._cached: str | None = None
        self._cached_mtime: int | None = None

    def ensure(self) -> str:
        """Return the token, creating it if it doesn't exist yet."""
        with self._lock:
            if not self.path.exists():
                self._write(secrets.token_urlsafe(32))
            return self._read_locked()

    def rotate(self) -> str:
        with self._lock:
            self._write(secrets.token_urlsafe(32))
            return self._read_locked()

    def current(self) -> str:
        with self._lock:
            return self._read_locked()

    def _write(self, token: str) -> None:
        self.path.parent.mkdir(parents=True, exist_ok=True)
        tmp = self.path.with_suffix(".tmp")
        tmp.write_text(token + "\n", encoding="utf-8")
        tmp.replace(self.path)
        self._cached = None

    def _read_locked(self) -> str:
        mtime = self.path.stat().st_mtime_ns
        if self._cached is None or mtime != self._cached_mtime:
            token = self.path.read_text(encoding="utf-8").strip()
            if len(token) < 32:
                raise RuntimeError(f"token file {self.path} is empty or too short")
            self._cached, self._cached_mtime = token, mtime
        return self._cached

    def matches(self, presented: str) -> bool:
        expected = self.current()
        return hmac.compare_digest(presented.encode("utf-8"), expected.encode("utf-8"))


def presented_token(request: Request) -> str | None:
    """The bearer token in the request, or None if there's no Authorization header."""
    header = request.headers.get("authorization")
    if header is None:
        return None
    scheme, _, value = header.partition(" ")
    if scheme.lower() != "bearer" or not value.strip():
        return ""  # header present but malformed: treated as a wrong token
    return value.strip()


def _unauthorized() -> HTTPException:
    return HTTPException(
        status_code=status.HTTP_401_UNAUTHORIZED,
        detail="unauthorized",
        headers={"WWW-Authenticate": "Bearer"},
    )


def check_token(request: Request, required: bool = True) -> bool:
    """True if a valid token was presented.

    No header: raises 401 if required, else returns False.
    Wrong or malformed token: always raises 401.
    """
    token = presented_token(request)
    if token is None:
        if required:
            raise _unauthorized()
        return False
    store: TokenStore = request.app.state.tokens
    if not token or not store.matches(token):
        raise _unauthorized()
    return True


def require_token(request: Request) -> None:
    check_token(request, required=True)


def check_ws_token(websocket: WebSocket) -> bool:
    """True if the WebSocket handshake presented a valid Bearer token."""
    header = websocket.headers.get("authorization")
    if header is None:
        return False
    scheme, _, value = header.partition(" ")
    token = value.strip()
    if scheme.lower() != "bearer" or not token:
        return False
    store: TokenStore = websocket.app.state.tokens
    return store.matches(token)
