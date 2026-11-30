from __future__ import annotations

import json

from binocucom.token_cli import pairing_payload


def test_pairing_payload_shape():
    data = json.loads(pairing_payload("https://h.test", "t" * 43))
    assert data == {"v": 1, "url": "https://h.test", "token": "t" * 43}


def test_remote_switch_commands(tmp_path, monkeypatch, capsys):
    from binocucom.remote import RemoteSwitch
    from binocucom.token_cli import main

    monkeypatch.setenv("BINOCUCOM_STATE_DIR", str(tmp_path))
    assert main(["remote-off"]) == 0
    assert not RemoteSwitch(tmp_path).enabled()
    assert "OFF" in capsys.readouterr().out
    assert main(["remote-status"]) == 0
    assert "OFF" in capsys.readouterr().out
    assert main(["remote-on"]) == 0
    assert RemoteSwitch(tmp_path).enabled()
    assert "ON" in capsys.readouterr().out


def test_pairing_page_holds_qr_and_is_deleted(tmp_path):
    from binocucom.token_cli import pairing_page, show_pairing_page

    page_html = pairing_page("https://h.test", "t" * 43)
    assert "<svg" in page_html and "Pair with PC" in page_html
    assert "t" * 43 not in page_html  # token only inside the QR, never as readable text

    opened = []
    path = show_pairing_page("https://h.test", "t" * 43, tmp_path,
                             opener=lambda p: opened.append(open(p, encoding="utf-8").read()),
                             sleep=lambda s: None)
    assert opened and "<svg" in opened[0]
    assert not path.exists()
