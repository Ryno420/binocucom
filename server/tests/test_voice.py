from __future__ import annotations

import json
import shutil
import sqlite3
import time
import uuid
import wave
from pathlib import Path

import pytest
from fastapi.testclient import TestClient

import binocucom.drops as drops
from binocucom.app import create_app
from binocucom.config import load_config
from binocucom.ledger import Ledger
from binocucom.transcribe import MAX_ATTEMPTS, SAMPLE_RATE, Transcriber, WhisperEngine, decode_audio

from .conftest import write_projects

AUDIO = b"\x00\x00\x00\x18ftypM4A " + b"\x01" * 500


class FakeEngine:
    def __init__(self, text="hello from the recording", up=True):
        self.text, self.up, self.fail = text, up, 0
        self.calls: list[Path] = []

    def status(self):
        return "ready" if self.up else "not_installed"

    def available(self):
        return self.up

    def transcribe(self, audio: Path) -> str:
        assert audio.read_bytes() == AUDIO
        self.calls.append(audio)
        if self.fail:
            self.fail -= 1
            raise RuntimeError("CUDA out of memory")
        return self.text

    def release_if_idle(self):
        pass


class Env:
    def __init__(self, tmp_path: Path, engine: FakeEngine):
        self.root = tmp_path / "proj"
        self.root.mkdir()
        self.cfg = load_config(write_projects(
            tmp_path / "p.json",
            [{"id": "p", "name": "P", "root": str(self.root), "default_usage": "reference-only"}]))
        self.state = tmp_path / "state"
        self.engine = engine
        self.app = create_app(self.cfg, self.state, engine)
        self.client = TestClient(self.app)
        self.auth = {"Authorization": f"Bearer {self.app.state.tokens.current()}"}
        self.now = time.time()
        self.worker: Transcriber = self.app.state.transcriber
        self.worker.clock = lambda: self.now

    @property
    def inbox(self) -> Path:
        return self.root / "inbox"

    def send(self, transcribe=True, text="", files=None, drop_id=None):
        meta = {"client_drop_id": drop_id or str(uuid.uuid4()), "project": "p",
                "created": "2026-11-28T20:15:00-05:00", "type": "idea", "tags": [], "text": text,
                "transcribe": transcribe}
        files = files if files is not None else [("files", ("voice-note.m4a", AUDIO, "audio/mp4"))]
        r = self.client.post("/drops", headers=self.auth, data={"meta": json.dumps(meta)}, files=files)
        assert r.status_code in (200, 201), r.text
        return meta["client_drop_id"], r.json()

    def row(self, drop_id):
        return self.app.state.ledger.get(drop_id)

    def mds(self) -> list[str]:
        return sorted(p.name for p in self.inbox.glob("*.md"))

    def jobs(self) -> list[str]:
        d = self.state / "audio_jobs"
        return sorted(p.name for p in d.iterdir()) if d.exists() else []


@pytest.fixture
def env(tmp_path):
    return Env(tmp_path, FakeEngine())


def test_md_is_held_while_audio_lands(env):
    drop_id, body = env.send(text="context")
    assert body["file"].endswith(".md") and body["attachments"][0].endswith(".m4a")
    assert (env.inbox / body["attachments"][0]).read_bytes() == AUDIO
    assert env.mds() == []
    assert env.jobs() == [drop_id]
    assert env.row(drop_id).transcription_status == "pending"
    env.worker.publish_overdue()  # deadline not reached
    assert env.mds() == []


def test_transcript_in_time_publishes_one_md(env):
    drop_id, body = env.send(text="context")
    assert env.worker.run_once()
    assert env.mds() == [body["file"]]
    md = (env.inbox / body["file"]).read_text(encoding="utf-8")
    assert "transcription_status: done" in md
    assert "usage: reference-only" in md
    assert md.endswith("context\n\n## Transcript\n\nhello from the recording\n")
    assert env.jobs() == []
    assert env.row(drop_id).transcription_status == "done"
    assert not env.worker.run_once()
    recent = env.client.get("/drops/recent", headers=env.auth).json()["drops"]
    assert recent[0]["transcription_status"] == "done"


def test_late_transcript_goes_in_a_new_file_and_md_is_untouched(env):
    drop_id, body = env.send()
    env.now += drops.HOLD_SECONDS + 1
    env.worker.publish_overdue()
    md = env.inbox / body["file"]
    before = md.read_bytes()
    later = body["file"].replace(".md", ".transcript.md")
    assert b"transcription_status: pending" in before and later.encode() in before

    assert env.worker.run_once()
    assert md.read_bytes() == before
    extra = (env.inbox / later).read_text(encoding="utf-8")
    assert "transcription_status: done" in extra
    assert f'transcript_of: "{body["file"]}"' in extra
    assert extra.endswith("## Transcript\n\nhello from the recording\n")


def test_late_transcript_after_agent_moved_everything_to_done(env):
    _, body = env.send()
    env.now += drops.HOLD_SECONDS + 1
    env.worker.publish_overdue()
    (env.inbox / "done").mkdir()
    for name in [body["file"], *body["attachments"]]:
        shutil.move(env.inbox / name, env.inbox / "done" / name)

    assert env.worker.run_once()  # works from its private audio copy
    assert env.mds() == [body["file"].replace(".md", ".transcript.md")]
    assert not (env.inbox / body["file"]).exists()  # never resurrected


def test_no_engine_publishes_at_once_and_transcribes_when_it_appears(env):
    env.engine.up = False
    drop_id, body = env.send()
    assert not env.worker.run_once()
    env.worker.publish_overdue()
    assert env.mds() == [body["file"]]
    assert env.row(drop_id).transcription_status == "pending"
    assert env.jobs() == [drop_id]  # audio kept for later

    env.engine.up = True
    assert env.worker.run_once()
    assert env.row(drop_id).transcription_status == "done"
    assert len(env.mds()) == 2


def test_failure_retries_later_then_gives_up(env):
    env.engine.fail = 99
    drop_id, body = env.send()
    for _ in range(MAX_ATTEMPTS):
        assert env.worker.run_once()
        assert not env.worker.run_once()  # backing off
        env.now += 61
    assert env.mds() == []
    assert env.worker.run_once()
    assert len(env.engine.calls) == MAX_ATTEMPTS
    assert env.row(drop_id).transcription_status == "failed"
    assert "Transcription failed" in (env.inbox / body["file"]).read_text(encoding="utf-8")
    assert env.jobs() == []


def test_one_failing_note_does_not_block_the_next(env):
    env.engine.fail = 1
    first, _ = env.send()
    second, _ = env.send()
    env.worker.run_once()
    env.worker.run_once()
    assert env.row(first).transcription_status == "pending"
    assert env.row(second).transcription_status == "done"


def test_unwritable_folder_keeps_the_transcript_without_redoing_it(env):
    drop_id, body = env.send()
    hidden = env.root.with_name("unmounted")
    env.root.rename(hidden)
    assert env.worker.run_once()
    assert env.row(drop_id).transcription_status == "pending"

    hidden.rename(env.root)
    env.now += 61
    assert env.worker.run_once()
    assert len(env.engine.calls) == 1
    assert env.row(drop_id).transcription_status == "done"
    assert env.mds() == [body["file"]]


def test_restart_resumes_pending_jobs(env, tmp_path):
    drop_id, body = env.send()
    engine = FakeEngine(text="after restart")
    app2 = create_app(env.cfg, env.state, engine)
    assert app2.state.transcriber.run_once()
    assert "after restart" in (env.inbox / body["file"]).read_text(encoding="utf-8")


def test_retry_from_phone_does_not_duplicate(env):
    drop_id, first = env.send()
    _, again = env.send(drop_id=drop_id)
    assert again == first
    assert len(list(env.inbox.glob("*.m4a"))) == 1


def test_crash_while_writing_a_voice_note_is_cleaned_up(tmp_path):
    led = Ledger(tmp_path / "l.db")
    jobs = tmp_path / "jobs"
    (jobs / "x").mkdir(parents=True)
    att = tmp_path / "a.m4a"
    att.write_bytes(AUDIO)
    led.begin("x", "p", tmp_path / "a.md", [att], {"file": "a.md"}, "t", job={"audio": ["a.m4a"]})
    assert drops.recover(led, jobs) == 1
    assert not att.exists() and not (jobs / "x").exists() and led.get("x") is None


def test_shared_audio_without_transcribe_is_a_normal_drop(env):
    drop_id, body = env.send(transcribe=False)
    assert env.mds() == [body["file"]]
    assert env.row(drop_id).transcription_status is None
    assert "transcription_status" not in (env.inbox / body["file"]).read_text(encoding="utf-8")


def test_transcribe_without_audio_is_a_normal_drop(env):
    _, body = env.send(files=[], text="typed only")
    assert env.mds() == [body["file"]]


def test_bad_transcribe_value(env):
    meta = {"client_drop_id": str(uuid.uuid4()), "project": "p", "created": "2026-11-28T20:15:00-05:00",
            "text": "x", "transcribe": "yes"}
    r = env.client.post("/drops", headers=env.auth, data={"meta": json.dumps(meta)})
    assert r.status_code == 422 and r.json()["detail"]["code"] == "bad_transcribe"


def test_silence_is_reported(env):
    env.engine.text = ""
    _, body = env.send()
    env.worker.run_once()
    assert "(no speech detected)" in (env.inbox / body["file"]).read_text(encoding="utf-8")


def test_worker_threads_run_under_a_real_server(tmp_path):
    env = Env(tmp_path, FakeEngine())
    env.worker.clock = time.time
    with env.client:
        _, body = env.send()
        deadline = time.time() + 10
        while not env.mds() and time.time() < deadline:
            time.sleep(0.05)
    assert env.mds() == [body["file"]]


def test_health_reports_engine(env):
    env.send()
    body = env.client.get("/health", headers=env.auth).json()
    assert body["whisper"] == "ready" and body["transcriptions_waiting"] == 1


def test_whisper_engine_never_claims_ready_without_a_model(tmp_path):
    engine = WhisperEngine(tmp_path)
    assert not engine.available()
    assert engine.status() in ("not_installed", "model_missing")


def test_gpu_failure_falls_back_to_cpu_then_tries_gpu_again(tmp_path, monkeypatch):
    engine = WhisperEngine(tmp_path, idle_seconds=0)
    loads: list[str] = []
    gpu_busy = [True]

    def load(device):
        loads.append(device)
        engine._model, engine._device = object(), device

    def run(_samples):
        if engine._device == "cuda" and gpu_busy[0]:
            raise RuntimeError("out of memory")
        return f"via {engine._device}"

    monkeypatch.setattr(engine, "_decode", lambda _path: [0.0])
    monkeypatch.setattr(engine, "_load", load)
    monkeypatch.setattr(engine, "_run", run)
    assert engine.transcribe(tmp_path / "a") == "via cpu"
    assert engine.transcribe(tmp_path / "a") == "via cpu"  # model still loaded: no new GPU attempt
    assert loads == ["cuda", "cpu"]

    gpu_busy[0] = False
    engine.release_if_idle()
    assert engine.transcribe(tmp_path / "a") == "via cuda"


def test_unreadable_audio_is_not_blamed_on_the_gpu(tmp_path, monkeypatch):
    engine = WhisperEngine(tmp_path)

    def broken(_path):
        raise ValueError("not audio")

    monkeypatch.setattr(engine, "_decode", broken)
    monkeypatch.setattr(engine, "_load", lambda device: pytest.fail("no model should load"))
    with pytest.raises(ValueError):
        engine.transcribe(tmp_path / "a.m4a")


def test_decode_audio_with_the_installed_libraries(tmp_path):
    """Runs wherever the voice packages are installed; catches library upgrades that break decoding."""
    pytest.importorskip("av")
    pytest.importorskip("numpy")
    wav = tmp_path / "tone.wav"
    with wave.open(str(wav), "wb") as w:
        w.setnchannels(2)
        w.setsampwidth(2)
        w.setframerate(44_100)
        w.writeframes(b"\x00\x20" * 2 * 44_100)  # one second
    samples = decode_audio(wav)
    assert samples.dtype.name == "float32" and samples.ndim == 1
    assert abs(len(samples) - SAMPLE_RATE) < 200
    assert 0.2 < float(samples[1000:-1000].mean()) < 0.3


def test_schema_1_ledger_is_upgraded_in_place(tmp_path):
    path = tmp_path / "ledger.db"
    db = sqlite3.connect(path)
    db.executescript(
        "CREATE TABLE drops (client_drop_id TEXT PRIMARY KEY, project TEXT NOT NULL, status TEXT NOT NULL,"
        " md_path TEXT NOT NULL, attachment_paths TEXT NOT NULL, response TEXT NOT NULL,"
        " received_at TEXT NOT NULL, transcription_status TEXT);"
        "INSERT INTO drops VALUES ('old','p','stored','x.md','[]','{\"file\":\"x.md\"}','t',NULL);"
        "ALTER TABLE drops ADD COLUMN job TEXT;"  # as if an upgrade stopped halfway
        "PRAGMA user_version=1;")
    db.close()
    led = Ledger(path)
    row = led.get("old")
    assert row.response == {"file": "x.md"} and row.md_published and row.job is None and row.attempts == 0
    assert led.pending_transcriptions() == []
    Ledger(path)  # opening again is a no-op
    assert sqlite3.connect(path).execute("PRAGMA user_version").fetchone()[0] == 2
