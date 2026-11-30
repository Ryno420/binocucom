"""The browser version: cookie sign-in, the X-Binocucom guard, headers, and the page at /."""

from __future__ import annotations

import json
import os
import time
import uuid
from pathlib import Path

import pytest
from fastapi.testclient import TestClient
from starlette.websockets import WebSocketDisconnect

from binocucom.app import create_app
from binocucom.auth import WEB_COOKIE, WEB_SESSION_SECONDS, TokenStore
from binocucom.config import load_config

WEB = {"X-Binocucom": "web"}


@pytest.fixture
def browser(projects_path: Path, state: Path) -> TestClient:
    # https base URL: the session cookie is Secure, so the client only sends it back over https.
    return TestClient(create_app(load_config(projects_path), state), base_url="https://testserver")


@pytest.fixture
def web_token(browser: TestClient) -> str:
    return browser.app.state.tokens.current()


def login(client: TestClient, token: str, headers: dict | None = None):
    return client.post("/web/login", json={"token": token}, headers=WEB if headers is None else headers)


def drop_meta(project: str = "alpha") -> str:
    return json.dumps({
        "client_drop_id": str(uuid.uuid4()),
        "project": project,
        "created": "2026-11-29T20:15:00-05:00",
        "type": "note",
        "tags": [],
        "text": "from the laptop browser",
    })


def test_login_sets_locked_down_cookie(browser, web_token):
    r = login(browser, web_token)
    assert r.status_code == 204
    cookie = r.headers["set-cookie"]
    assert cookie.startswith(f"{WEB_COOKIE}=")
    lowered = cookie.lower()
    for flag in ("httponly", "secure", "samesite=strict", "path=/", f"max-age={WEB_SESSION_SECONDS}"):
        assert flag in lowered
    assert "domain=" not in lowered
    assert web_token not in cookie  # the cookie never carries the token itself


def test_cookie_signs_in_browser_requests(browser, web_token):
    assert browser.get("/projects").status_code == 401
    login(browser, web_token)
    assert browser.get("/projects").status_code == 200
    body = browser.get("/health").json()
    assert body["version"] and "projects" in body


def test_login_accepts_pasted_pairing_payload(browser, web_token):
    payload = json.dumps({"v": 1, "url": "https://example.test", "token": web_token})
    assert login(browser, payload).status_code == 204


@pytest.mark.parametrize("token", ["wrong-token-wrong-token-wrong-token-wrong", '{"v":1,"token":"nope"}'])
def test_login_wrong_token(browser, token):
    r = login(browser, token)
    assert r.status_code == 401
    assert r.json()["detail"]["code"] == "bad_token"
    assert "set-cookie" not in r.headers


@pytest.mark.parametrize("body", [b"not json", b"[]", b'{"token": 5}', b'{"token": "  "}', b'{"token": "{bad"}'])
def test_login_malformed(browser, body):
    r = browser.post("/web/login", content=body, headers={**WEB, "Content-Type": "application/json"})
    assert r.status_code == 422


def test_login_needs_web_header(browser, web_token):
    r = login(browser, web_token, headers={})
    assert r.status_code == 403
    assert "set-cookie" not in r.headers


def test_login_body_size_capped(browser):
    r = browser.post("/web/login", content=b"x" * 5000, headers={**WEB, "Content-Type": "application/json"})
    assert r.status_code == 413


def test_cookie_post_needs_web_header(browser, web_token, roots):
    login(browser, web_token)
    r = browser.post("/drops", data={"meta": drop_meta()})
    assert r.status_code == 403
    assert r.json()["detail"]["code"] == "missing_web_header"
    assert not (roots["mounted"] / "inbox").exists() or not list((roots["mounted"] / "inbox").glob("*.md"))


def test_cookie_drop_marked_as_web(browser, web_token, roots):
    login(browser, web_token)
    r = browser.post("/drops", data={"meta": drop_meta()}, headers=WEB)
    assert r.status_code == 201, r.text
    md = (roots["mounted"] / "inbox" / r.json()["file"]).read_text(encoding="utf-8")
    assert "source: binocucom-web" in md


def test_bearer_drop_still_marked_as_phone(browser, web_token, roots):
    r = browser.post("/drops", data={"meta": drop_meta()}, headers={"Authorization": f"Bearer {web_token}"})
    assert r.status_code == 201, r.text
    md = (roots["mounted"] / "inbox" / r.json()["file"]).read_text(encoding="utf-8")
    assert "source: binocucom-phone" in md


def test_wrong_bearer_beats_good_cookie(browser, web_token):
    login(browser, web_token)
    r = browser.get("/projects", headers={"Authorization": "Bearer wrong-token-wrong-token-wrong-token-wrong"})
    assert r.status_code == 401


def test_forged_or_garbage_cookie_rejected(browser, web_token):
    for value in ("garbage", "123.abc", f"{int(time.time())}.{'0' * 64}", "", ".", "9" * 20 + ".x"):
        browser.cookies.clear()
        browser.cookies.set(WEB_COOKIE, value, domain="testserver")
        assert browser.get("/projects").status_code == 401, value


def test_session_expiry(state):
    store = TokenStore(state)
    store.ensure()
    now = 2_000_000_000
    fresh = store.web_session(issued=now)
    assert store.web_session_ok(fresh, now=now + WEB_SESSION_SECONDS - 1)
    assert not store.web_session_ok(fresh, now=now + WEB_SESSION_SECONDS + 1)
    assert not store.web_session_ok(store.web_session(issued=now + 3600), now=now)  # from the future


def test_rotate_signs_out_every_browser(browser, web_token, state):
    login(browser, web_token)
    assert browser.get("/projects").status_code == 200
    time.sleep(0.01)
    TokenStore(state).rotate()
    os.utime(state / "token", ns=(time.time_ns(), time.time_ns() + 1_000_000))
    assert browser.get("/projects").status_code == 401


def test_logout_clears_cookie(browser, web_token):
    login(browser, web_token)
    assert browser.post("/web/logout").status_code == 403  # header still required
    r = browser.post("/web/logout", headers=WEB)
    assert r.status_code == 204
    assert WEB_COOKIE in r.headers["set-cookie"]
    assert browser.get("/projects").status_code == 401


def test_remote_websocket_ignores_cookie(browser, web_token):
    login(browser, web_token)
    with pytest.raises(WebSocketDisconnect) as closed:
        with browser.websocket_connect("/remote/ws"):
            pass
    assert closed.value.code == 1008


def test_page_served_at_root_with_security_headers(browser):
    r = browser.get("/")
    assert r.status_code == 200
    assert "<title>Binocucom</title>" in r.text
    assert "script-src 'self'" in r.headers["content-security-policy"]
    assert "frame-ancestors 'none'" in r.headers["content-security-policy"]
    assert r.headers["x-content-type-options"] == "nosniff"
    assert r.headers["x-frame-options"] == "DENY"
    assert browser.get("/app.js").status_code == 200
    assert r.headers["cache-control"] == "no-cache"  # edits on Drive show on the next load


def test_bookmark_icons_and_manifest_served(browser):
    page = browser.get("/").text
    for path in ("icons/favicon-32.png", "icons/favicon-64.png", "icons/apple-touch-icon.png", "manifest.json"):
        assert f'href="{path}"' in page
        assert browser.get(f"/{path}").status_code == 200, path
    manifest = browser.get("/manifest.json").json()
    for icon in manifest["icons"]:
        r = browser.get(f"/{icon['src']}")
        assert r.status_code == 200 and r.headers["content-type"] == "image/png", icon["src"]


def test_api_responses_carry_security_headers(browser):
    assert browser.get("/health").headers["x-content-type-options"] == "nosniff"


def test_api_routes_win_over_page(browser):
    assert browser.get("/health").json() == {"ok": True}
    assert browser.get("/nope.html").status_code == 404


# --- Phone approves a browser ---------------------------------------------------------------------

from binocucom.web import PAIR_COOKIE, PendingSignins, browser_label, normalize_code  # noqa: E402


def bearer(token: str) -> dict:
    return {"Authorization": f"Bearer {token}"}


def start_pair(client: TestClient) -> str:
    r = client.post("/web/pair/start", headers={**WEB, "User-Agent": "Mozilla/5.0 (X11; Linux x86_64) Chrome/140.0"})
    assert r.status_code == 200, r.text
    assert PAIR_COOKIE in r.headers["set-cookie"] and "HttpOnly" in r.headers["set-cookie"]
    return r.json()["code"]


def test_phone_approves_browser(browser, web_token):
    code = start_pair(browser)
    assert len(code) == 9 and code[4] == "-"
    assert browser.post("/web/pair/poll", headers=WEB).json() == {"status": "waiting"}
    assert browser.get("/projects").status_code == 401

    r = browser.post("/web/pair/approve", json={"code": code.lower()}, headers=bearer(web_token))
    assert r.status_code == 200
    assert r.json() == {"approved": True, "browser": "Chrome on Linux"}

    r = browser.post("/web/pair/poll", headers=WEB)
    assert r.json() == {"status": "approved"}
    assert WEB_COOKIE in r.headers["set-cookie"]
    assert browser.get("/projects").status_code == 200
    # Used up: polling again doesn't hand out another session.
    assert browser.post("/web/pair/poll", headers=WEB).json() == {"status": "expired"}


def test_approval_only_signs_in_the_browser_that_showed_the_code(projects_path, state):
    app = create_app(load_config(projects_path), state)
    shown = TestClient(app, base_url="https://testserver")
    other = TestClient(app, base_url="https://testserver")
    code = start_pair(shown)
    start_pair(other)
    token = app.state.tokens.current()
    shown_code = code
    assert shown.post("/web/pair/approve", json={"code": shown_code}, headers=bearer(token)).status_code == 200
    assert other.post("/web/pair/poll", headers=WEB).json() == {"status": "waiting"}
    assert other.get("/projects").status_code == 401
    assert shown.post("/web/pair/poll", headers=WEB).json() == {"status": "approved"}


def test_approve_needs_the_phone_bearer_not_a_cookie(browser, web_token):
    code = start_pair(browser)
    login(browser, web_token)  # a signed-in browser...
    r = browser.post("/web/pair/approve", json={"code": code}, headers=WEB)  # ...still can't approve
    assert r.status_code == 401
    r = browser.post("/web/pair/approve", json={"code": code},
                     headers={"Authorization": "Bearer wrong-token-wrong-token-wrong-token-wrong"})
    assert r.status_code == 401


def test_approve_unknown_or_bad_code(browser, web_token):
    start_pair(browser)
    assert browser.post("/web/pair/approve", json={"code": "ABCD-EFGH"},
                        headers=bearer(web_token)).json()["detail"]["code"] == "unknown_code"
    for bad in ("short", "ABCD-EFG0", "", 12345678):
        r = browser.post("/web/pair/approve", json={"code": bad}, headers=bearer(web_token))
        assert r.status_code == 422, bad


def test_pair_routes_need_web_header(browser):
    assert browser.post("/web/pair/start").status_code == 403
    assert browser.post("/web/pair/poll").status_code == 403


def test_poll_without_a_request_is_expired(browser):
    assert browser.post("/web/pair/poll", headers=WEB).json() == {"status": "expired"}


def test_pair_qr_svg(browser):
    assert browser.get("/web/pair/qr.svg").status_code == 404
    start_pair(browser)
    r = browser.get("/web/pair/qr.svg")
    assert r.status_code == 200
    assert r.headers["content-type"].startswith("image/svg+xml")
    assert r.headers["cache-control"] == "no-store"
    assert "<svg" in r.text


def test_pending_signins_expire_and_cap():
    now = [1000.0]
    p = PendingSignins(clock=lambda: now[0])
    secret, code = p.start("Chrome")
    now[0] += 299
    assert p.poll(secret) == "waiting"
    now[0] += 2
    assert p.poll(secret) == "expired"
    assert p.approve(code) is None
    started = [p.start("x") for _ in range(10)]
    assert all(started) and p.start("x") is None  # 10 waiting at most
    now[0] += 301
    assert p.start("x") is not None


def test_normalize_code():
    assert normalize_code("abcd-efgh") == "ABCDEFGH"
    assert normalize_code(" ABCD EFGH ") == "ABCDEFGH"
    assert normalize_code("binocucom-signin:ABCD-EFGH") == "ABCDEFGH"
    for bad in ("ABCD-EFG", "ABCD-EFGHJ", "ABCD-EFG1", "ABCD-EFGO", "{}"):
        assert normalize_code(bad) is None


def test_browser_label():
    assert browser_label("Mozilla/5.0 (X11; Linux x86_64) AppleWebKit Chrome/140 Safari/537") == "Chrome on Linux"
    assert browser_label("Mozilla/5.0 (Windows NT 10.0) Chrome/140 Safari/537 Edg/140") == "Edge on Windows"
    assert browser_label("") == "A browser"