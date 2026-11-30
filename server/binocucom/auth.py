"""Bearer token storage and checking, plus the browser's session cookie.

The token lives in <state_dir>/token (off Drive). It is created on first use and
re-read whenever the file changes, so rotating it doesn't need a restart.

Browsers (the web page served at /) paste the token once at POST /web/login and get an
HttpOnly cookie instead, so the token itself never sits in browser storage. The cookie is
"<issued unix time>.<HMAC-SHA256(token, issued)>": no session file on the server, it expires
after WEB_SESSION_SECONDS, and rotating the token signs every browser out at once.
Cookie requests that change something (POST etc.) must also send `X-Binocucom: web`; other
sites can't add that header without a CORS preflight, which this server never answers.
The remote-control WebSocket never accepts the cookie: bearer token only.
"""

from __future__ import annotations

import hashlib
import hmac
import secrets
import threading
import time
from pathlib import Path

from fastapi import HTTPException, Request, WebSocket, status

TOKEN_FILENAME = "token"

# __Host- prefix: browsers only keep it with Secure, Path=/ and no Domain (tailscale serve is HTTPS).
WEB_COOKIE = "__Host-binocucom"
WEB_HEADER = "x-binocucom"
WEB_HEADER_VALUE = "web"
WEB_SESSION_SECONDS = 30 * 24 * 3600
_SAFE_METHODS = {"GET", "HEAD", "OPTIONS"}
_CLOCK_SKEW_SECONDS = 60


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

    def web_session(self, issued: int | None = None) -> str:
        """A browser session cookie value, signed with the current token."""
        issued = int(time.time()) if issued is None else issued
        return f"{issued}.{self._web_mac(issued)}"

    def web_session_ok(self, value: str, now: float | None = None) -> bool:
        issued_s, sep, mac = value.partition(".")
        if not sep or not issued_s.isdigit() or len(issued_s) > 12:
            return False
        issued = int(issued_s)
        now = time.time() if now is None else now
        if issued > now + _CLOCK_SKEW_SECONDS or now - issued > WEB_SESSION_SECONDS:
            return False
        return hmac.compare_digest(mac.encode("utf-8"), self._web_mac(issued).encode("utf-8"))

    def _web_mac(self, issued: int) -> str:
        key = self.current().encode("utf-8")
        return hmac.new(key, f"binocucom-web-v1.{issued}".encode("ascii"), hashlib.sha256).hexdigest()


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
    """True if a valid token (or browser session cookie) was presented.

    Neither: raises 401 if required, else returns False.
    Wrong or malformed token, or a bad/expired cookie: always raises 401.
    An Authorization header wins over the cookie. Cookie requests that aren't GET/HEAD/OPTIONS
    must send `X-Binocucom: web` (403 otherwise). Sets request.state.via_web for cookie requests.
    """
    store: TokenStore = request.app.state.tokens
    token = presented_token(request)
    if token is None:
        cookie = request.cookies.get(WEB_COOKIE)
        if cookie is None:
            if required:
                raise _unauthorized()
            return False
        if not store.web_session_ok(cookie):
            raise _unauthorized()
        if request.method not in _SAFE_METHODS and not has_web_header(request):
            raise csrf_refused()
        request.state.via_web = True
        return True
    if not token or not store.matches(token):
        raise _unauthorized()
    return True


def has_web_header(request: Request) -> bool:
    return request.headers.get(WEB_HEADER) == WEB_HEADER_VALUE


def csrf_refused() -> HTTPException:
    return HTTPException(
        status_code=status.HTTP_403_FORBIDDEN,
        detail={"code": "missing_web_header", "message": "browser requests must send X-Binocucom: web"},
    )


def via_web(request: Request) -> bool:
    return getattr(request.state, "via_web", False)


def require_token(request: Request) -> None:
    check_token(request, required=True)


def require_bearer(request: Request) -> None:
    """Bearer token only; the browser cookie doesn't count (used where only a paired phone may act)."""
    token = presented_token(request)
    store: TokenStore = request.app.state.tokens
    if not token or not store.matches(token):
        raise _unauthorized()


def check_ws_token(websocket: WebSocket) -> bool:
    """True if the WebSocket handshake presented a valid Bearer token.

    Deliberately ignores the browser session cookie: mouse and keyboard control stays phone-only.
    """
    header = websocket.headers.get("authorization")
    if header is None:
        return False
    scheme, _, value = header.partition(" ")
    token = value.strip()
    if scheme.lower() != "bearer" or not token:
        return False
    store: TokenStore = websocket.app.state.tokens
    return store.matches(token)
