"""Remote trackpad and keyboard input driver (Windows SendInput via ctypes) and packet parser."""

from __future__ import annotations

import ctypes
import json
import sys
from typing import Protocol

MAX_FRAME_BYTES = 2048
MAX_TEXT_CHARS = 512
MAX_MOVE_DELTA = 500
MAX_SCROLL_DELTA = 1200
VALID_BUTTONS = frozenset({"left", "right", "middle"})

# Windows SendInput mouse constants.
INPUT_MOUSE = 0
INPUT_KEYBOARD = 1
MOUSEEVENTF_MOVE = 0x0001
MOUSEEVENTF_LEFTDOWN = 0x0002
MOUSEEVENTF_LEFTUP = 0x0004
MOUSEEVENTF_RIGHTDOWN = 0x0008
MOUSEEVENTF_RIGHTUP = 0x0010
MOUSEEVENTF_MIDDLEDOWN = 0x0020
MOUSEEVENTF_MIDDLEUP = 0x0040
MOUSEEVENTF_WHEEL = 0x0800
MOUSEEVENTF_HWHEEL = 0x1000

KEYEVENTF_EXTENDEDKEY = 0x0001
KEYEVENTF_KEYUP = 0x0002
KEYEVENTF_UNICODE = 0x0004

_MOD_VKS = {
    "ctrl": 0x11,
    "shift": 0x10,
    "alt": 0x12,
    "win": 0x5B,
}

_EXTENDED_VKS = frozenset({0x5B, 0x2E, 0x24, 0x23, 0x21, 0x22, 0x25, 0x26, 0x27, 0x28})

_KEY_VKS: dict[str, int] = {
    "enter": 0x0D,
    "backspace": 0x08,
    "tab": 0x09,
    "escape": 0x1B,
    "space": 0x20,
    "delete": 0x2E,
    "home": 0x24,
    "end": 0x23,
    "pageup": 0x21,
    "pagedown": 0x22,
    "left": 0x25,
    "up": 0x26,
    "right": 0x27,
    "down": 0x28,
    "win": 0x5B,
    "vol_up": 0xAF,
    "vol_down": 0xAE,
    "vol_mute": 0xAD,
    "play_pause": 0xB3,
    **{chr(c): c - 32 for c in range(ord("a"), ord("z") + 1)},
    **{str(d): 0x30 + d for d in range(10)},
    **{f"f{n}": 0x6F + n for n in range(1, 13)},
}

VALID_MODS = frozenset(_MOD_VKS)
VALID_KEYS = frozenset(_KEY_VKS)

_DOWN_FLAGS = {
    "left": MOUSEEVENTF_LEFTDOWN,
    "right": MOUSEEVENTF_RIGHTDOWN,
    "middle": MOUSEEVENTF_MIDDLEDOWN,
}
_UP_FLAGS = {
    "left": MOUSEEVENTF_LEFTUP,
    "right": MOUSEEVENTF_RIGHTUP,
    "middle": MOUSEEVENTF_MIDDLEUP,
}


class MouseDriver(Protocol):
    def move(self, dx: int, dy: int) -> None: ...
    def click(self, button: str) -> None: ...
    def button_down(self, button: str) -> None: ...
    def button_up(self, button: str) -> None: ...
    def scroll(self, dx: int, dy: int) -> None: ...
    def type_text(self, text: str) -> None: ...
    def key_tap(self, key: str, mods: tuple[str, ...] = ()) -> None: ...


# C struct layouts matching Win32 INPUT (sizeof == 40 on 64-bit Windows, 28 on 32-bit).
_ULONG_PTR = ctypes.c_uint64 if ctypes.sizeof(ctypes.c_void_p) == 8 else ctypes.c_uint32


class _MOUSEINPUT(ctypes.Structure):
    _fields_ = [
        ("dx", ctypes.c_long),
        ("dy", ctypes.c_long),
        ("mouseData", ctypes.c_uint32),
        ("dwFlags", ctypes.c_uint32),
        ("time", ctypes.c_uint32),
        ("dwExtraInfo", _ULONG_PTR),
    ]


class _KEYBDINPUT(ctypes.Structure):
    _fields_ = [
        ("wVk", ctypes.c_uint16),
        ("wScan", ctypes.c_uint16),
        ("dwFlags", ctypes.c_uint32),
        ("time", ctypes.c_uint32),
        ("dwExtraInfo", _ULONG_PTR),
    ]


class _HARDWAREINPUT(ctypes.Structure):
    _fields_ = [
        ("uMsg", ctypes.c_uint32),
        ("wParamL", ctypes.c_uint16),
        ("wParamH", ctypes.c_uint16),
    ]


class _INPUT_UNION(ctypes.Union):
    _fields_ = [
        ("mi", _MOUSEINPUT),
        ("ki", _KEYBDINPUT),
        ("hi", _HARDWAREINPUT),
    ]


class _INPUT(ctypes.Structure):
    _fields_ = [
        ("type", ctypes.c_uint32),
        ("union", _INPUT_UNION),
    ]


class Win32MouseDriver:
    """Sends mouse events to the active interactive Windows desktop via user32.SendInput."""

    def __init__(self) -> None:
        if sys.platform != "win32":
            raise RuntimeError("Win32MouseDriver only runs on Windows")
        self._send_input = ctypes.windll.user32.SendInput
        self._send_input.argtypes = (ctypes.c_uint, ctypes.POINTER(_INPUT), ctypes.c_int)
        self._send_input.restype = ctypes.c_uint

    def _send(self, *events: _MOUSEINPUT) -> None:
        arr = (_INPUT * len(events))()
        for i, mi in enumerate(events):
            arr[i].type = INPUT_MOUSE
            arr[i].union.mi = mi
        self._send_input(len(events), arr, ctypes.sizeof(_INPUT))

    def move(self, dx: int, dy: int) -> None:
        if dx == 0 and dy == 0:
            return
        self._send(_MOUSEINPUT(dx=dx, dy=dy, dwFlags=MOUSEEVENTF_MOVE))

    def click(self, button: str) -> None:
        self._send(
            _MOUSEINPUT(dwFlags=_DOWN_FLAGS[button]),
            _MOUSEINPUT(dwFlags=_UP_FLAGS[button]),
        )

    def button_down(self, button: str) -> None:
        self._send(_MOUSEINPUT(dwFlags=_DOWN_FLAGS[button]))

    def button_up(self, button: str) -> None:
        self._send(_MOUSEINPUT(dwFlags=_UP_FLAGS[button]))

    def scroll(self, dx: int, dy: int) -> None:
        events: list[_MOUSEINPUT] = []
        if dy != 0:
            events.append(_MOUSEINPUT(mouseData=ctypes.c_uint32(dy).value, dwFlags=MOUSEEVENTF_WHEEL))
        if dx != 0:
            events.append(_MOUSEINPUT(mouseData=ctypes.c_uint32(dx).value, dwFlags=MOUSEEVENTF_HWHEEL))
        if events:
            self._send(*events)

    def _send_keys(self, *events: _KEYBDINPUT) -> None:
        if not events:
            return
        arr = (_INPUT * len(events))()
        for i, ki in enumerate(events):
            arr[i].type = INPUT_KEYBOARD
            arr[i].union.ki = ki
        self._send_input(len(events), arr, ctypes.sizeof(_INPUT))

    def type_text(self, text: str) -> None:
        normalized = text.replace("\r\n", "\n").replace("\r", "\n")
        events: list[_KEYBDINPUT] = []
        for ch in normalized:
            if ch == "\n":
                events.append(_KEYBDINPUT(wVk=0x0D))
                events.append(_KEYBDINPUT(wVk=0x0D, dwFlags=KEYEVENTF_KEYUP))
            elif ch == "\t":
                events.append(_KEYBDINPUT(wVk=0x09))
                events.append(_KEYBDINPUT(wVk=0x09, dwFlags=KEYEVENTF_KEYUP))
            elif ord(ch) < 0x20:
                continue
            else:
                encoded = ch.encode("utf-16-le")
                for i in range(0, len(encoded), 2):
                    scan = int.from_bytes(encoded[i : i + 2], "little")
                    events.append(_KEYBDINPUT(wScan=scan, dwFlags=KEYEVENTF_UNICODE))
                    events.append(_KEYBDINPUT(wScan=scan, dwFlags=KEYEVENTF_UNICODE | KEYEVENTF_KEYUP))
        if events:
            self._send_keys(*events)

    def key_tap(self, key: str, mods: tuple[str, ...] = ()) -> None:
        vk = _KEY_VKS[key]
        ext = KEYEVENTF_EXTENDEDKEY if vk in _EXTENDED_VKS else 0
        events: list[_KEYBDINPUT] = []
        for m in mods:
            m_vk = _MOD_VKS[m]
            m_ext = KEYEVENTF_EXTENDEDKEY if m_vk in _EXTENDED_VKS else 0
            events.append(_KEYBDINPUT(wVk=m_vk, dwFlags=m_ext))
        events.append(_KEYBDINPUT(wVk=vk, dwFlags=ext))
        events.append(_KEYBDINPUT(wVk=vk, dwFlags=ext | KEYEVENTF_KEYUP))
        for m in reversed(mods):
            m_vk = _MOD_VKS[m]
            m_ext = KEYEVENTF_EXTENDEDKEY if m_vk in _EXTENDED_VKS else 0
            events.append(_KEYBDINPUT(wVk=m_vk, dwFlags=m_ext | KEYEVENTF_KEYUP))
        self._send_keys(*events)


class NullMouseDriver:
    """Fallback no-op driver for non-Windows hosts or headless tests."""

    def move(self, dx: int, dy: int) -> None:
        pass

    def click(self, button: str) -> None:
        pass

    def button_down(self, button: str) -> None:
        pass

    def button_up(self, button: str) -> None:
        pass

    def scroll(self, dx: int, dy: int) -> None:
        pass

    def type_text(self, text: str) -> None:
        pass

    def key_tap(self, key: str, mods: tuple[str, ...] = ()) -> None:
        pass


def default_mouse_driver() -> MouseDriver:
    if sys.platform == "win32":
        return Win32MouseDriver()
    return NullMouseDriver()


def _clamp_int(value: object, limit: int) -> int | None:
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        return None
    n = int(round(value))
    if n > limit:
        return limit
    if n < -limit:
        return -limit
    return n


def dispatch_frame(raw: str, driver: MouseDriver, held: set[str]) -> bool:
    """Parse and apply one trackpad JSON frame.

    Returns True when a pong reply (`{"t":"p"}`) should be sent back.
    Malformed or oversized frames are safely ignored.
    """
    if len(raw.encode("utf-8", errors="ignore")) > MAX_FRAME_BYTES:
        return False
    try:
        msg = json.loads(raw)
    except (ValueError, TypeError):
        return False
    if not isinstance(msg, dict):
        return False

    kind = msg.get("t")
    if kind == "m":
        dx = _clamp_int(msg.get("dx", 0), MAX_MOVE_DELTA)
        dy = _clamp_int(msg.get("dy", 0), MAX_MOVE_DELTA)
        if dx is not None and dy is not None and (dx or dy):
            driver.move(dx, dy)
    elif kind == "c":
        btn = msg.get("b", "left")
        if isinstance(btn, str) and btn in VALID_BUTTONS:
            driver.click(btn)
    elif kind == "d":
        btn = msg.get("b", "left")
        if isinstance(btn, str) and btn in VALID_BUTTONS and btn not in held:
            held.add(btn)
            driver.button_down(btn)
    elif kind == "u":
        btn = msg.get("b", "left")
        if isinstance(btn, str) and btn in VALID_BUTTONS:
            held.discard(btn)
            driver.button_up(btn)
    elif kind == "s":
        dx = _clamp_int(msg.get("dx", 0), MAX_SCROLL_DELTA)
        dy = _clamp_int(msg.get("dy", 0), MAX_SCROLL_DELTA)
        if dx is not None and dy is not None and (dx or dy):
            driver.scroll(dx, dy)
    elif kind == "txt":
        s = msg.get("s")
        if isinstance(s, str) and 0 < len(s) <= MAX_TEXT_CHARS:
            driver.type_text(s)
    elif kind == "k":
        key = msg.get("k")
        raw_mods = msg.get("m", [])
        if isinstance(key, str) and isinstance(raw_mods, list):
            norm_key = key.lower()
            if norm_key in VALID_KEYS:
                mods: list[str] = []
                valid_mods = True
                for item in raw_mods:
                    if not isinstance(item, str):
                        valid_mods = False
                        break
                    m = item.lower()
                    if m not in VALID_MODS:
                        valid_mods = False
                        break
                    if m not in mods:
                        mods.append(m)
                if valid_mods and len(mods) <= 4:
                    driver.key_tap(norm_key, tuple(mods))
    elif kind == "p":
        return True
    return False


def release_held(driver: MouseDriver, held: set[str]) -> None:
    """Always release any held mouse buttons when a client disconnects."""
    for btn in list(held):
        held.discard(btn)
        try:
            driver.button_up(btn)
        except Exception:
            pass


# --- Kill switch + idle shutoff -------------------------------------------------------------

REMOTE_OFF_FILENAME = "remote_off"
REMOTE_IDLE_SECONDS = 2 * 60 * 60  # a trackpad session with no input for 2 hours is closed
CLOSE_REMOTE_OFF = 4403  # WebSocket close code: remote control is switched off on the PC
CLOSE_IDLE = 4408  # WebSocket close code: closed after REMOTE_IDLE_SECONDS with no input


class RemoteSwitch:
    """PC-side on/off switch for remote control: off while <state_dir>/remote_off exists.

    Flip it with `python -m binocucom.token_cli remote-off` / `remote-on`. Takes effect at once,
    including on a trackpad session that is already open (checked at most once a second).
    """

    def __init__(self, state_dir) -> None:
        from pathlib import Path

        self.path = Path(state_dir) / REMOTE_OFF_FILENAME

    def enabled(self) -> bool:
        return not self.path.exists()

    def turn_off(self) -> None:
        self.path.parent.mkdir(parents=True, exist_ok=True)
        self.path.write_text("remote control switched off\n", encoding="utf-8")

    def turn_on(self) -> None:
        self.path.unlink(missing_ok=True)


def is_ping(raw: str) -> bool:
    """True for the phone's keep-alive frame, which doesn't count as input for the idle timer."""
    try:
        msg = json.loads(raw)
    except (ValueError, TypeError):
        return False
    return isinstance(msg, dict) and msg.get("t") == "p"
