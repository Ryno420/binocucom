"""Phone pairing: show the bearer token as a QR code (or plain text) for the app to scan.

Run from server/ with the venv's python:
  python -m binocucom.token_cli qr        # QR code in the terminal (scan with Binocucom)
  python -m binocucom.token_cli pair      # big QR page in the browser, deleted after 2 minutes
                                          # (what the "Binocucom - Pair phone" Desktop shortcut runs)
  python -m binocucom.token_cli paste     # plain token, for manual paste
  python -m binocucom.token_cli rotate    # new token; the phone must be paired again
  python -m binocucom.token_cli remote-off     # kill switch: phone trackpad/keyboard stops at once
  python -m binocucom.token_cli remote-on      # allow the phone trackpad/keyboard again
  python -m binocucom.token_cli remote-status

Run this in your own terminal. Don't paste the output into chats or files.
"""

from __future__ import annotations

import argparse
import html
import json
import os
import sys
import time
from pathlib import Path

from .auth import TokenStore
from .config import load_config, state_dir
from .remote import RemoteSwitch


def pairing_payload(url: str, token: str) -> str:
    return json.dumps({"v": 1, "url": url, "token": token}, separators=(",", ":"))


PAIR_PAGE_SECONDS = 120


def pairing_svg(payload: str) -> str:
    """The pairing QR as inline SVG (no Pillow needed)."""
    import qrcode
    import qrcode.image.svg

    img = qrcode.make(payload, image_factory=qrcode.image.svg.SvgPathFillImage, border=2, box_size=12)
    return img.to_string(encoding="unicode")


def pairing_page(url: str, token: str) -> str:
    return f"""<!doctype html>
<html><head><meta charset="utf-8"><title>Pair a phone with Binocucom</title>
<style>
 body{{margin:0;min-height:100vh;display:flex;flex-direction:column;align-items:center;justify-content:center;
      background:#02070C;color:#E8FBF4;font:16px system-ui,sans-serif;gap:18px}}
 .qr{{background:#fff;padding:18px;border-radius:16px;box-shadow:0 0 40px #1EFF3C55}}
 .qr svg{{width:min(70vh,70vw);height:auto;display:block}}
 h1{{font-size:22px;margin:0;color:#1EFF3C}} p{{margin:0;color:#A6C8C2;text-align:center}}
</style></head><body>
<h1>Pair a phone with Binocucom</h1>
<div class="qr">{pairing_svg(pairing_payload(url, token))}</div>
<p>On the phone: Binocucom &gt; Settings &gt; Pair with PC, then scan.<br>
Server: {html.escape(url)}. This page's file is deleted in {PAIR_PAGE_SECONDS // 60} minutes; close the tab when done.</p>
</body></html>
"""


def show_pairing_page(url: str, token: str, folder: Path, seconds: int = PAIR_PAGE_SECONDS,
                      opener=None, sleep=time.sleep) -> Path:
    """Write the QR page off Drive, open it in the default browser, then delete it."""
    page = folder / "pair.html"
    page.parent.mkdir(parents=True, exist_ok=True)
    page.write_text(pairing_page(url, token), encoding="utf-8")
    try:
        (opener or os.startfile)(str(page))
        print(f"Pairing QR opened in your browser. Deleting it in {seconds} s (Ctrl+C to delete now).")
        try:
            sleep(seconds)
        except KeyboardInterrupt:
            pass
    finally:
        page.unlink(missing_ok=True)
    print("Pairing page deleted.")
    return page


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(prog="binocucom.token_cli", description=__doc__,
                                     formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("command", choices=["qr", "pair", "paste", "rotate", "remote-off", "remote-on", "remote-status"])
    args = parser.parse_args(argv)

    if args.command.startswith("remote-"):
        switch = RemoteSwitch(state_dir())
        if args.command == "remote-off":
            switch.turn_off()
        elif args.command == "remote-on":
            switch.turn_on()
        print("Remote control (phone trackpad/keyboard) is " + ("ON" if switch.enabled() else "OFF"))
        return 0

    store = TokenStore(state_dir())
    if args.command == "rotate":
        store.rotate()
        print(f"New token written to {store.path}. Pair the phone again with: qr")
        return 0

    token = store.ensure()
    url = load_config().public_url
    if args.command == "paste":
        print(f"Server URL: {url}")
        print(f"Token:      {token}")
        return 0

    if args.command == "pair":
        show_pairing_page(url, token, state_dir())
        return 0

    import qrcode  # only needed for this command

    if hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8")
    qr = qrcode.QRCode(border=2)
    qr.add_data(pairing_payload(url, token))
    qr.make(fit=True)
    qr.print_ascii(out=sys.stdout, invert=True)
    print(f"Scan in Binocucom > Settings > Pair with PC   ({url})")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
