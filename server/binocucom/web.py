"""The browser version: sign-in routes, security headers, and the static page at /.

The page lives in server/web/ (plain HTML/CSS/JS, no build step, no CDN). It talks to the same
API as the phone, signed in with the session cookie from auth.py. See API.md, "Web".

Two ways to sign a browser in:
- paste the token at /web/login;
- phone approval: the browser asks for a short code (/web/pair/start), shows it with a QR, and polls
  (/web/pair/poll). The paired phone sends the code to /web/pair/approve with its bearer token. The
  browser's pending request is tied to a random secret in its own HttpOnly cookie, so only the browser
  that showed the code gets signed in. Codes live 5 minutes, in memory only.
"""

from __future__ import annotations

import hashlib
import json
import secrets
import threading
import time
from dataclasses import dataclass

from fastapi import Depends, FastAPI, Request, Response
from fastapi.responses import JSONResponse
from starlette.datastructures import MutableHeaders
from starlette.staticfiles import StaticFiles
from starlette.types import ASGIApp, Message, Receive, Scope, Send

from .auth import WEB_COOKIE, WEB_SESSION_SECONDS, TokenStore, has_web_header, require_bearer
from .config import SERVER_DIR

WEB_DIR = SERVER_DIR / "web"
MAX_LOGIN_BYTES = 4096

PAIR_COOKIE = "__Host-binocucom-pair"
PAIR_SECONDS = 300
MAX_PENDING = 10
# No 0/O, 1/I/L, so a code read off a screen is typed right. 8 of 31 symbols is about 40 bits.
CODE_ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"
CODE_LENGTH = 8
QR_PREFIX = "binocucom-signin:"


def normalize_code(raw: str) -> str | None:
    """'abcd-efgh', 'ABCD EFGH' or 'binocucom-signin:ABCD-EFGH' -> 'ABCDEFGH'; None if it isn't a code."""
    text = raw.strip()
    if text.lower().startswith(QR_PREFIX):
        text = text[len(QR_PREFIX):]
    code = "".join(ch for ch in text.upper() if ch not in " -")
    if len(code) != CODE_LENGTH or any(ch not in CODE_ALPHABET for ch in code):
        return None
    return code


def show_code(code: str) -> str:
    return f"{code[:4]}-{code[4:]}"


@dataclass
class PendingSignin:
    code: str
    browser: str
    expires: float
    approved: bool = False


class PendingSignins:
    """Browsers waiting for the phone to approve them. Keyed by a hash of the browser's secret."""

    def __init__(self, clock=time.monotonic):
        self._clock = clock
        self._lock = threading.Lock()
        self._items: dict[str, PendingSignin] = {}

    @staticmethod
    def _key(secret: str) -> str:
        return hashlib.sha256(secret.encode("utf-8")).hexdigest()

    def _prune(self) -> None:
        now = self._clock()
        for k in [k for k, p in self._items.items() if p.expires <= now]:
            del self._items[k]

    def start(self, browser: str) -> tuple[str, str] | None:
        """(secret, code) for a new request, or None if too many are already waiting."""
        with self._lock:
            self._prune()
            if len(self._items) >= MAX_PENDING:
                return None
            taken = {p.code for p in self._items.values()}
            while True:
                code = "".join(secrets.choice(CODE_ALPHABET) for _ in range(CODE_LENGTH))
                if code not in taken:
                    break
            secret = secrets.token_urlsafe(32)
            self._items[self._key(secret)] = PendingSignin(code, browser, self._clock() + PAIR_SECONDS)
            return secret, code

    def code_for(self, secret: str) -> str | None:
        with self._lock:
            self._prune()
            p = self._items.get(self._key(secret))
            return p.code if p else None

    def approve(self, code: str) -> str | None:
        """Marks the request with this code approved; returns its browser label, or None."""
        with self._lock:
            self._prune()
            for p in self._items.values():
                if p.code == code and not p.approved:
                    p.approved = True
                    return p.browser
            return None

    def poll(self, secret: str) -> str:
        """'approved' (and the request is used up), 'waiting', or 'expired'."""
        with self._lock:
            self._prune()
            key = self._key(secret)
            p = self._items.get(key)
            if p is None:
                return "expired"
            if p.approved:
                del self._items[key]
                return "approved"
            return "waiting"


def browser_label(user_agent: str) -> str:
    """A rough 'Chrome on Linux' for the phone to show; never trusted for anything."""
    ua = user_agent or ""
    browser = next((name for key, name in (("Edg/", "Edge"), ("Firefox/", "Firefox"), ("Chrome/", "Chrome"),
                                            ("Safari/", "Safari")) if key in ua), "A browser")
    system = next((name for key, name in (("Android", "Android"), ("iPhone", "iPhone"), ("Windows", "Windows"),
                                           ("Mac OS", "Mac"), ("CrOS", "ChromeOS"), ("Linux", "Linux")) if key in ua),
                  None)
    return f"{browser} on {system}" if system else browser

# No inline scripts or styles, nothing from other hosts, never framed.
CSP = "; ".join([
    "default-src 'self'",
    "script-src 'self'",
    "style-src 'self'",
    "img-src 'self' data: blob:",
    "media-src 'self' blob:",
    "connect-src 'self'",
    "object-src 'none'",
    "base-uri 'none'",
    "form-action 'self'",
    "frame-ancestors 'none'",
])

SECURITY_HEADERS = {
    "Content-Security-Policy": CSP,
    "X-Content-Type-Options": "nosniff",
    "X-Frame-Options": "DENY",
    "Referrer-Policy": "no-referrer",
    "Cross-Origin-Opener-Policy": "same-origin",
}


class SecurityHeaders:
    """Pure ASGI middleware (doesn't buffer uploads or downloads) that adds SECURITY_HEADERS."""

    def __init__(self, app: ASGIApp):
        self.app = app

    async def __call__(self, scope: Scope, receive: Receive, send: Send) -> None:
        if scope["type"] != "http":
            await self.app(scope, receive, send)
            return

        async def send_with_headers(message: Message) -> None:
            if message["type"] == "http.response.start":
                headers = MutableHeaders(scope=message)
                for name, value in SECURITY_HEADERS.items():
                    if name not in headers:
                        headers[name] = value
            await send(message)

        await self.app(scope, receive, send_with_headers)


class PageFiles(StaticFiles):
    """The page's files, always revalidated (ETag) so an edit on Drive shows on the next load."""

    async def get_response(self, path: str, scope: Scope) -> Response:
        response = await super().get_response(path, scope)
        response.headers.setdefault("Cache-Control", "no-cache")
        return response


def _error(status: int, code: str, message: str) -> JSONResponse:
    return JSONResponse(status_code=status, content={"detail": {"code": code, "message": message}})


def _token_from_body(raw: bytes) -> str | None:
    """The token from {"token": "..."}; the value may also be the phone's pairing QR text."""
    try:
        body = json.loads(raw)
    except (ValueError, UnicodeDecodeError):
        return None
    token = body.get("token") if isinstance(body, dict) else None
    if not isinstance(token, str):
        return None
    token = token.strip()
    if token.startswith("{"):  # pasted the whole pairing payload {"v":1,"url":...,"token":...}
        try:
            inner = json.loads(token)
        except ValueError:
            return None
        token = inner.get("token") if isinstance(inner, dict) else None
        if not isinstance(token, str):
            return None
        token = token.strip()
    return token or None


def _set_session_cookie(response: Response, value: str) -> None:
    response.set_cookie(WEB_COOKIE, value, max_age=WEB_SESSION_SECONDS, path="/",
                        secure=True, httponly=True, samesite="strict")


def install(app: FastAPI, tokens: TokenStore) -> None:
    """Add the web routes and middleware. Call after every API route: the page is mounted at /."""

    app.add_middleware(SecurityHeaders)

    @app.post("/web/login")
    async def web_login(request: Request) -> Response:
        if not has_web_header(request):
            return _error(403, "missing_web_header", "browser requests must send X-Binocucom: web")
        length = request.headers.get("content-length")
        if length is None or not length.isdigit() or int(length) > MAX_LOGIN_BYTES:
            return _error(413, "too_large", "send just the token")
        token = _token_from_body(await request.body())
        if token is None:
            return _error(422, "bad_login", 'send {"token": "<token>"}')
        if not tokens.matches(token):
            return _error(401, "bad_token",
                          "that token doesn't match; run 'token_cli paste' on the PC and copy it again")
        response = Response(status_code=204)
        _set_session_cookie(response, tokens.web_session())
        return response

    @app.post("/web/logout")
    def web_logout(request: Request) -> Response:
        if not has_web_header(request):
            return _error(403, "missing_web_header", "browser requests must send X-Binocucom: web")
        response = Response(status_code=204)
        response.delete_cookie(WEB_COOKIE, path="/", secure=True, httponly=True, samesite="strict")
        return response

    pending = PendingSignins()
    app.state.pending_signins = pending

    @app.post("/web/pair/start")
    def pair_start(request: Request) -> Response:
        if not has_web_header(request):
            return _error(403, "missing_web_header", "browser requests must send X-Binocucom: web")
        started = pending.start(browser_label(request.headers.get("user-agent", "")))
        if started is None:
            return _error(429, "too_many_waiting", "too many browsers are waiting; try again in a few minutes")
        secret, code = started
        response = JSONResponse({"code": show_code(code), "expires_in": PAIR_SECONDS})
        response.set_cookie(PAIR_COOKIE, secret, max_age=PAIR_SECONDS, path="/",
                            secure=True, httponly=True, samesite="strict")
        return response

    @app.get("/web/pair/qr.svg")
    def pair_qr(request: Request) -> Response:
        from .token_cli import pairing_svg  # qrcode is only imported when a QR is drawn

        code = pending.code_for(request.cookies.get(PAIR_COOKIE, ""))
        if code is None:
            return _error(404, "no_signin", "no sign-in is waiting in this browser; start again")
        return Response(pairing_svg(QR_PREFIX + show_code(code)), media_type="image/svg+xml",
                        headers={"Cache-Control": "no-store"})

    @app.post("/web/pair/poll")
    def pair_poll(request: Request) -> Response:
        if not has_web_header(request):
            return _error(403, "missing_web_header", "browser requests must send X-Binocucom: web")
        status = pending.poll(request.cookies.get(PAIR_COOKIE, ""))
        response = JSONResponse({"status": status})
        if status != "waiting":
            response.delete_cookie(PAIR_COOKIE, path="/", secure=True, httponly=True, samesite="strict")
        if status == "approved":
            _set_session_cookie(response, tokens.web_session())
        return response

    @app.post("/web/pair/approve", dependencies=[Depends(require_bearer)])
    async def pair_approve(request: Request) -> Response:
        length = request.headers.get("content-length")
        if length is None or not length.isdigit() or int(length) > MAX_LOGIN_BYTES:
            return _error(413, "too_large", "send just the code")
        try:
            body = json.loads(await request.body())
        except (ValueError, UnicodeDecodeError):
            body = None
        raw = body.get("code") if isinstance(body, dict) else None
        code = normalize_code(raw) if isinstance(raw, str) else None
        if code is None:
            return _error(422, "bad_code", "that isn't a sign-in code; it looks like ABCD-EFGH")
        browser = pending.approve(code)
        if browser is None:
            return _error(404, "unknown_code",
                          "no browser is waiting with that code; it may have run out (5 minutes)")
        return JSONResponse({"approved": True, "browser": browser})

    # Last, so every API route above wins. Missing files are a plain 404.
    app.mount("/", PageFiles(directory=WEB_DIR, html=True, check_dir=False), name="web")
