from __future__ import annotations

import ctypes
import sys

import pytest
from fastapi.testclient import TestClient
from starlette.websockets import WebSocketDisconnect

from binocucom.app import create_app
from binocucom.config import load_config
from binocucom.remote import _INPUT, MAX_FRAME_BYTES, MAX_MOVE_DELTA, MAX_SCROLL_DELTA, MAX_TEXT_CHARS


class RecordingMouse:
    def __init__(self) -> None:
        self.events: list[tuple] = []

    def move(self, dx: int, dy: int) -> None:
        self.events.append(("move", dx, dy))

    def click(self, button: str) -> None:
        self.events.append(("click", button))

    def button_down(self, button: str) -> None:
        self.events.append(("down", button))

    def button_up(self, button: str) -> None:
        self.events.append(("up", button))

    def scroll(self, dx: int, dy: int) -> None:
        self.events.append(("scroll", dx, dy))

    def type_text(self, text: str) -> None:
        self.events.append(("text", text))

    def key_tap(self, key: str, mods: tuple[str, ...] = ()) -> None:
        self.events.append(("key", key, mods))


@pytest.fixture
def mouse() -> RecordingMouse:
    return RecordingMouse()


@pytest.fixture
def remote_client(projects_path, state, mouse) -> TestClient:
    app = create_app(load_config(projects_path), state, mouse=mouse)
    return TestClient(app)


def test_ws_rejects_missing_or_wrong_token(remote_client: TestClient) -> None:
    with pytest.raises(WebSocketDisconnect):
        with remote_client.websocket_connect("/remote/ws"):
            pass
    with pytest.raises(WebSocketDisconnect):
        with remote_client.websocket_connect("/remote/ws", headers={"Authorization": "Bearer wrong-token"}):
            pass


def test_ws_dispatches_move_click_drag_scroll_and_ping(remote_client: TestClient, mouse: RecordingMouse) -> None:
    token = remote_client.app.state.tokens.current()
    with remote_client.websocket_connect("/remote/ws", headers={"Authorization": f"Bearer {token}"}) as ws:
        ws.send_text('{"t":"m","dx":12,"dy":-7}')
        ws.send_text('{"t":"c","b":"left"}')
        ws.send_text('{"t":"c","b":"right"}')
        ws.send_text('{"t":"d","b":"left"}')
        ws.send_text('{"t":"d","b":"left"}')  # duplicate down is ignored
        ws.send_text('{"t":"u","b":"left"}')
        ws.send_text('{"t":"s","dx":0,"dy":-120}')
        ws.send_text('{"t":"p"}')
        assert ws.receive_text() == '{"t":"p"}'

    assert mouse.events == [
        ("move", 12, -7),
        ("click", "left"),
        ("click", "right"),
        ("down", "left"),
        ("up", "left"),
        ("scroll", 0, -120),
    ]


def test_ws_clamps_deltas_and_ignores_bad_frames(remote_client: TestClient, mouse: RecordingMouse) -> None:
    token = remote_client.app.state.tokens.current()
    with remote_client.websocket_connect("/remote/ws", headers={"Authorization": f"Bearer {token}"}) as ws:
        ws.send_text("not json")
        ws.send_text("x" * (MAX_FRAME_BYTES + 1))
        ws.send_text('{"t":"c","b":"bogus"}')
        ws.send_text('{"t":"m","dx":9999,"dy":-9999}')
        ws.send_text('{"t":"s","dx":5000,"dy":-5000}')
        ws.send_text('{"t":"p"}')
        assert ws.receive_text() == '{"t":"p"}'

    assert mouse.events == [
        ("move", MAX_MOVE_DELTA, -MAX_MOVE_DELTA),
        ("scroll", MAX_SCROLL_DELTA, -MAX_SCROLL_DELTA),
    ]


def test_ws_releases_held_buttons_on_disconnect(remote_client: TestClient, mouse: RecordingMouse) -> None:
    token = remote_client.app.state.tokens.current()
    with remote_client.websocket_connect("/remote/ws", headers={"Authorization": f"Bearer {token}"}) as ws:
        ws.send_text('{"t":"d","b":"left"}')
        ws.send_text('{"t":"d","b":"right"}')
        ws.send_text('{"t":"p"}')
        ws.receive_text()

    assert ("down", "left") in mouse.events
    assert ("down", "right") in mouse.events
    assert ("up", "left") in mouse.events
    assert ("up", "right") in mouse.events


@pytest.mark.skipif(sys.platform != "win32" or ctypes.sizeof(ctypes.c_void_p) != 8, reason="Win64 SendInput struct size")
def test_win32_input_struct_size() -> None:
    assert ctypes.sizeof(_INPUT) == 40


def test_ws_dispatches_text_and_keys_with_mods(remote_client: TestClient, mouse: RecordingMouse) -> None:
    token = remote_client.app.state.tokens.current()
    with remote_client.websocket_connect("/remote/ws", headers={"Authorization": f"Bearer {token}"}) as ws:
        ws.send_text('{"t":"txt","s":"Hello, PC!"}')
        ws.send_text('{"t":"k","k":"enter"}')
        ws.send_text('{"t":"k","k":"C","m":["CTRL","Shift","ctrl"]}')
        ws.send_text('{"t":"k","k":"win"}')
        ws.send_text('{"t":"p"}')
        assert ws.receive_text() == '{"t":"p"}'

    assert mouse.events == [
        ("text", "Hello, PC!"),
        ("key", "enter", ()),
        ("key", "c", ("ctrl", "shift")),
        ("key", "win", ()),
    ]


def test_ws_ignores_invalid_or_oversized_keyboard_frames(remote_client: TestClient, mouse: RecordingMouse) -> None:
    token = remote_client.app.state.tokens.current()
    too_long = "a" * (MAX_TEXT_CHARS + 1)
    with remote_client.websocket_connect("/remote/ws", headers={"Authorization": f"Bearer {token}"}) as ws:
        ws.send_text('{"t":"txt","s":""}')
        ws.send_text(f'{{"t":"txt","s":"{too_long}"}}')
        ws.send_text('{"t":"k","k":"bogus_key"}')
        ws.send_text('{"t":"k","k":"c","m":["super_bad"]}')
        ws.send_text('{"t":"p"}')
        assert ws.receive_text() == '{"t":"p"}'

    assert mouse.events == []


def test_ws_kill_switch_refuses_and_closes_open_session(projects_path, state, mouse: RecordingMouse) -> None:
    import time as _time

    from binocucom.remote import CLOSE_REMOTE_OFF, RemoteSwitch

    client = TestClient(create_app(load_config(projects_path), state, mouse=mouse))
    token = client.app.state.tokens.current()
    headers = {"Authorization": f"Bearer {token}"}
    switch = RemoteSwitch(state)

    switch.turn_off()
    with client.websocket_connect("/remote/ws", headers=headers) as ws:
        with pytest.raises(WebSocketDisconnect) as exc:
            ws.receive_text()
        assert exc.value.code == CLOSE_REMOTE_OFF
    assert mouse.events == []

    switch.turn_on()
    with client.websocket_connect("/remote/ws", headers=headers) as ws:
        ws.send_text('{"t":"c","b":"left"}')
        ws.send_text('{"t":"p"}')
        assert ws.receive_text() == '{"t":"p"}'
        switch.turn_off()
        _time.sleep(1.1)
        ws.send_text('{"t":"c","b":"right"}')
        with pytest.raises(WebSocketDisconnect) as exc:
            ws.receive_text()
        assert exc.value.code == CLOSE_REMOTE_OFF
    assert mouse.events == [("click", "left")]


def test_ws_closes_idle_session_and_pings_do_not_count(projects_path, state, mouse: RecordingMouse) -> None:
    import time as _time

    from binocucom.remote import CLOSE_IDLE

    client = TestClient(create_app(load_config(projects_path), state, mouse=mouse, remote_idle_seconds=0.5))
    token = client.app.state.tokens.current()
    with client.websocket_connect("/remote/ws", headers={"Authorization": f"Bearer {token}"}) as ws:
        ws.send_text('{"t":"m","dx":1,"dy":1}')
        _time.sleep(0.3)
        ws.send_text('{"t":"p"}')
        assert ws.receive_text() == '{"t":"p"}'
        with pytest.raises(WebSocketDisconnect) as exc:
            ws.receive_text()
        assert exc.value.code == CLOSE_IDLE
    assert mouse.events == [("move", 1, 1)]
