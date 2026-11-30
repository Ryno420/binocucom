"""Voice transcription: a local faster-whisper engine and the background worker that feeds it.

Nothing here downloads anything. The packages (requirements-voice.txt) and the model are installed by
scripts/setup_voice.ps1; until then voice notes publish right away with "transcription_status: pending"
and are transcribed once the engine becomes available.
"""

from __future__ import annotations

import gc
import importlib.util
import logging
import os
import shutil
import threading
import time
from pathlib import Path
from typing import Callable, Protocol

from .drops import job_dir, publish_voice
from .ledger import Ledger, LedgerRow

log = logging.getLogger("binocucom")

MODEL_NAME = "large-v3-turbo"
IDLE_UNLOAD_SECONDS = 300
MAX_ATTEMPTS = 3
RETRY_SECONDS = 60
NO_SPEECH = "(no speech detected)"
SAMPLE_RATE = 16_000


def default_models_dir() -> Path:
    override = os.environ.get("BINOCUCOM_MODELS")
    if override:
        return Path(override)
    local = os.environ.get("LOCALAPPDATA")
    base = Path(local) if local else Path.home()
    return base / "BinocucomBuild" / "models"


def decode_audio(path: Path):
    """The file as 16 kHz mono float32 samples, which the model takes directly.

    Done here because faster-whisper 1.2.1's own reader passes `metadata_errors` to av.open(),
    which PyAV 19 no longer accepts.
    """
    import av
    import numpy as np

    chunks = []
    with av.open(str(path), mode="r") as container:
        resampler = av.AudioResampler(format="s16", layout="mono", rate=SAMPLE_RATE)
        frames = container.decode(audio=0)
        while True:
            try:
                frame = next(frames)
            except StopIteration:
                break
            except av.error.InvalidDataError:
                continue  # skip a damaged packet instead of losing the whole recording
            chunks.extend(out.to_ndarray().reshape(-1) for out in resampler.resample(frame))
        chunks.extend(out.to_ndarray().reshape(-1) for out in resampler.resample(None))
    if not chunks:
        return np.zeros(0, dtype=np.float32)
    return np.concatenate(chunks).astype(np.float32) / 32768.0


class Engine(Protocol):
    def status(self) -> str: ...
    def available(self) -> bool: ...
    def transcribe(self, audio: Path) -> str: ...
    def release_if_idle(self) -> None: ...


class WhisperEngine:
    """Loads the model on the first job, unloads it after a quiet spell so the GPU is free again."""

    def __init__(self, models_dir: Path | None = None, idle_seconds: float = IDLE_UNLOAD_SECONDS):
        self.model_dir = (models_dir or default_models_dir()) / MODEL_NAME
        self.idle_seconds = idle_seconds
        self._lock = threading.Lock()
        self._model = None
        self._device: str | None = None
        self._last_used = 0.0
        self._dll_dirs_added = False

    def _installed(self) -> bool:
        return importlib.util.find_spec("faster_whisper") is not None

    def available(self) -> bool:
        return self._installed() and (self.model_dir / "model.bin").is_file()

    def status(self) -> str:
        if not self._installed():
            return "not_installed"
        if not (self.model_dir / "model.bin").is_file():
            return "model_missing"
        return self._device or "ready"  # "cuda" or "cpu" while the model is loaded

    def _add_cuda_dlls(self) -> None:
        """The NVIDIA pip wheels put their DLLs where Windows won't look by itself."""
        if self._dll_dirs_added or os.name != "nt":
            return
        spec = importlib.util.find_spec("nvidia")
        for root in (spec.submodule_search_locations if spec else []) or []:
            for bin_dir in Path(root).glob("*/bin"):
                os.add_dll_directory(str(bin_dir))
                os.environ["PATH"] = f"{bin_dir}{os.pathsep}{os.environ.get('PATH', '')}"
        self._dll_dirs_added = True

    def _load(self, device: str):
        self._add_cuda_dlls()
        from faster_whisper import WhisperModel  # heavy: imported only when there's a job

        compute = "int8_float16" if device == "cuda" else "int8"
        # A local folder path, so faster-whisper never goes to the network.
        model = WhisperModel(str(self.model_dir), device=device, compute_type=compute)
        self._model, self._device = model, device
        log.info("whisper model loaded on %s (%s)", device, compute)

    def _unload(self) -> None:
        self._model = None
        self._device = None
        gc.collect()

    def _decode(self, audio: Path):
        return decode_audio(audio)

    def _run(self, samples) -> str:
        segments, _ = self._model.transcribe(samples, vad_filter=True)
        # segments is a generator: the real work (and any GPU error) happens while joining.
        return " ".join(s.text.strip() for s in segments if s.text.strip())

    def transcribe(self, audio: Path) -> str:
        # Decoded first, so a bad audio file is never mistaken for a GPU problem.
        samples = self._decode(audio)
        if len(samples) == 0:
            return ""
        with self._lock:
            try:
                if self._device != "cpu":
                    try:
                        if self._model is None:
                            self._load("cuda")
                        return self._run(samples)
                    except Exception:
                        # Missing DLLs, or the GPU is full. Use the CPU until the next idle unload,
                        # after which the GPU gets another chance.
                        log.exception("GPU transcription failed; trying the CPU")
                        self._unload()
                        self._load("cpu")
                return self._run(samples)
            finally:
                self._last_used = time.monotonic()

    def release_if_idle(self) -> None:
        if not self._lock.acquire(blocking=False):
            return  # transcribing right now
        try:
            if self._model is not None and time.monotonic() - self._last_used >= self.idle_seconds:
                log.info("whisper idle: unloading the model")
                self._unload()
        finally:
            self._lock.release()


class Transcriber:
    """One worker thread transcribes; one watchdog publishes notes whose hold ran out."""

    def __init__(self, ledger: Ledger, engine: Engine, jobs_dir: Path,
                 clock: Callable[[], float] = time.time):
        self.ledger = ledger
        self.engine = engine
        self.jobs_dir = jobs_dir
        self.clock = clock
        self._retry_after: dict[str, float] = {}
        self._wake = threading.Event()
        self._stop = threading.Event()
        self._threads: list[threading.Thread] = []

    # --- the two units of work (called directly by tests) ------------------------------------

    def publish_overdue(self) -> None:
        """Don't make a note wait: publish without a transcript at the deadline, or right away
        when there is no engine to produce one."""
        engine_ready = self.engine.available()
        for row in self.ledger.pending_transcriptions():
            if row.md_published:
                continue
            if engine_ready and (row.hold_until or 0) > self.clock():
                continue
            self._publish(row, None, "pending")

    def run_once(self) -> bool:
        """Work on one job. False if there was nothing that could be done now."""
        if not self.engine.available():
            return False
        for row in self.ledger.pending_transcriptions():
            if self._retry_after.get(row.client_drop_id, 0) > self.clock():
                continue
            self._process(row)
            return True
        return False

    # --- internals ---------------------------------------------------------------------------

    def _publish(self, row: LedgerRow, transcript: str | None, status: str) -> bool:
        try:
            publish_voice(self.ledger, row.client_drop_id, transcript, status)
            return True
        except OSError as e:
            log.warning("can't write voice note %s yet: %s", row.client_drop_id, e)
            return False

    def _process(self, row: LedgerRow) -> None:
        drop_id = row.client_drop_id
        private = job_dir(self.jobs_dir, drop_id)
        saved = private / "transcript.txt"  # kept until published, so a Drive hiccup costs no rework

        if saved.is_file():
            text, status = saved.read_text(encoding="utf-8"), "done"
        else:
            audio = [private / name for name in (row.job or {}).get("audio", [])]
            if not audio or not all(a.is_file() for a in audio):
                log.error("audio for voice note %s is missing", drop_id)
                text, status = None, "failed"
            # Counted before trying, so audio that crashes the process can't loop forever.
            elif self.ledger.bump_attempts(drop_id) > MAX_ATTEMPTS:
                text, status = None, "failed"
            else:
                try:
                    parts = [self.engine.transcribe(a) or NO_SPEECH for a in audio]
                except Exception:
                    log.exception("transcription of %s failed", drop_id)
                    self._retry_after[drop_id] = self.clock() + RETRY_SECONDS
                    return
                text, status = "\n\n".join(parts), "done"
                saved.write_text(text, encoding="utf-8")

        if self._publish(row, text, status):
            log.info("voice note %s: transcription %s", drop_id, status)
            shutil.rmtree(private, ignore_errors=True)
            self._retry_after.pop(drop_id, None)
        else:
            self._retry_after[drop_id] = self.clock() + RETRY_SECONDS

    # --- threads -----------------------------------------------------------------------------

    def start(self) -> None:
        self._stop.clear()
        log.info("transcription engine: %s", self.engine.status())
        for target, name in ((self._work_loop, "transcribe"), (self._watch_loop, "transcribe-watch")):
            t = threading.Thread(target=target, name=name, daemon=True)
            t.start()
            self._threads.append(t)

    def stop(self) -> None:
        self._stop.set()
        self._wake.set()
        for t in self._threads:
            t.join(timeout=5)
        self._threads.clear()

    def wake(self) -> None:
        self._wake.set()

    def _work_loop(self) -> None:
        while not self._stop.is_set():
            try:
                busy = self.run_once()
            except Exception:
                log.exception("transcription worker error")
                busy = False
            if not busy:
                self._wake.wait(timeout=15)
                self._wake.clear()

    def _watch_loop(self) -> None:
        while not self._stop.wait(timeout=2):
            try:
                self.publish_overdue()
                self.engine.release_if_idle()
            except Exception:
                log.exception("transcription watchdog error")
