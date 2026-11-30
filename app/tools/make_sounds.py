"""Synthesize subtle gadget-click WAVs for Binocucom (M2.5).

Run with the off-Drive venv Python so no __pycache__ is written to Drive:
  %LOCALAPPDATA%\\BinocucomBuild\\venv\\Scripts\\python.exe app\\tools\\make_sounds.py
"""

from __future__ import annotations

import math
import wave
from pathlib import Path

import numpy as np

SAMPLE_RATE = 44_100
RAW_DIR = Path(__file__).resolve().parent.parent / "app" / "src" / "main" / "res" / "raw"


def dbfs(db: float) -> float:
    return 10.0 ** (db / 20.0)


def fade_envelope(n: int, fade_in_ms: float = 2.0, fade_out_ms: float = 4.0) -> np.ndarray:
    env = np.ones(n, dtype=np.float64)
    fi = min(n // 2, max(1, int(SAMPLE_RATE * fade_in_ms / 1000.0)))
    fo = min(n // 2, max(1, int(SAMPLE_RATE * fade_out_ms / 1000.0)))
    env[:fi] = 0.5 * (1.0 - np.cos(np.pi * np.arange(fi) / fi))
    env[-fo:] = 0.5 * (1.0 + np.cos(np.pi * np.arange(fo) / fo))
    return env


def tone(freq_hz: float, duration_ms: float, fade_in_ms: float = 3.0, fade_out_ms: float = 6.0) -> np.ndarray:
    n = int(SAMPLE_RATE * duration_ms / 1000.0)
    t = np.arange(n, dtype=np.float64) / SAMPLE_RATE
    wave_data = np.sin(2.0 * math.pi * freq_hz * t)
    return wave_data * fade_envelope(n, fade_in_ms, fade_out_ms)


def silence(duration_ms: float) -> np.ndarray:
    return np.zeros(int(SAMPLE_RATE * duration_ms / 1000.0), dtype=np.float64)


def normalize_peak(samples: np.ndarray, target_dbfs: float) -> np.ndarray:
    peak = float(np.max(np.abs(samples)))
    if peak <= 0.0:
        return samples
    return samples * (dbfs(target_dbfs) / peak)


def write_wav(name: str, samples: np.ndarray, target_dbfs: float) -> None:
    scaled = normalize_peak(samples, target_dbfs)
    pcm = np.clip(np.round(scaled * 32767.0), -32768, 32767).astype("<i2")
    out = RAW_DIR / f"{name}.wav"
    with wave.open(str(out), "wb") as wf:
        wf.setnchannels(1)
        wf.setsampwidth(2)
        wf.setframerate(SAMPLE_RATE)
        wf.writeframes(pcm.tobytes())
    dur_ms = len(pcm) * 1000.0 / SAMPLE_RATE
    peak_db = 20.0 * math.log10(max(1e-9, float(np.max(np.abs(pcm))) / 32767.0))
    print(f"wrote {out.name}: {dur_ms:.1f} ms, peak {peak_db:.1f} dBFS")


def make_tap() -> np.ndarray:
    # Soft 10 ms mechanical click around 3 kHz.
    n = int(SAMPLE_RATE * 0.010)
    t = np.arange(n, dtype=np.float64) / SAMPLE_RATE
    body = np.sin(2.0 * math.pi * 3000.0 * t) * np.exp(-t / 0.0025)
    return body * fade_envelope(n, fade_in_ms=1.0, fade_out_ms=3.0)


def make_scroll() -> np.ndarray:
    # Subtle 7 ms notched scroll-wheel detent tick (~1.35 kHz damped thud-tick).
    n = int(SAMPLE_RATE * 0.007)
    t = np.arange(n, dtype=np.float64) / SAMPLE_RATE
    body = np.cos(2.0 * math.pi * 1350.0 * t) * np.exp(-t / 0.0022)
    return body * fade_envelope(n, fade_in_ms=1.0, fade_out_ms=2.5)


def make_rec_start() -> np.ndarray:
    return np.concatenate([
        tone(880.0, 55.0, fade_in_ms=3.0, fade_out_ms=8.0),
        silence(20.0),
        tone(1320.0, 70.0, fade_in_ms=3.0, fade_out_ms=12.0),
    ])


def make_rec_stop() -> np.ndarray:
    return np.concatenate([
        tone(1320.0, 55.0, fade_in_ms=3.0, fade_out_ms=8.0),
        silence(20.0),
        tone(880.0, 70.0, fade_in_ms=3.0, fade_out_ms=12.0),
    ])


def make_saved() -> np.ndarray:
    # Tiny lens-click noise burst + 1.6 kHz ping fading over 180 ms.
    rng = np.random.default_rng(42)
    click_n = int(SAMPLE_RATE * 0.012)
    click_t = np.arange(click_n, dtype=np.float64) / SAMPLE_RATE
    raw_noise = rng.standard_normal(click_n)
    # Simple one-pole high-pass feel via first difference for crispness without harshness.
    hp_noise = np.diff(raw_noise, prepend=0.0)
    click = hp_noise * np.exp(-click_t / 0.003) * fade_envelope(click_n, 1.0, 4.0) * 0.45

    ping_n = int(SAMPLE_RATE * 0.180)
    ping_t = np.arange(ping_n, dtype=np.float64) / SAMPLE_RATE
    ping = np.sin(2.0 * math.pi * 1600.0 * ping_t) * np.exp(-ping_t / 0.055)
    ping *= fade_envelope(ping_n, fade_in_ms=2.0, fade_out_ms=20.0)

    gap = silence(8.0)
    return np.concatenate([click, gap, ping])


def make_installed() -> np.ndarray:
    # Three soft rising notes: C6, E6, G6, 60 ms each.
    return np.concatenate([
        tone(1046.50, 60.0, fade_in_ms=3.0, fade_out_ms=10.0),
        silence(12.0),
        tone(1318.51, 60.0, fade_in_ms=3.0, fade_out_ms=10.0),
        silence(12.0),
        tone(1567.98, 75.0, fade_in_ms=3.0, fade_out_ms=18.0),
    ])


def make_error() -> np.ndarray:
    # Two low soft 220 Hz buzzes, 90 ms each.
    def buzz(duration_ms: float) -> np.ndarray:
        n = int(SAMPLE_RATE * duration_ms / 1000.0)
        t = np.arange(n, dtype=np.float64) / SAMPLE_RATE
        sig = (
            0.72 * np.sin(2.0 * math.pi * 220.0 * t)
            + 0.20 * np.sin(2.0 * math.pi * 440.0 * t)
            + 0.08 * np.sin(2.0 * math.pi * 660.0 * t)
        )
        return sig * fade_envelope(n, fade_in_ms=5.0, fade_out_ms=14.0)

    return np.concatenate([buzz(90.0), silence(40.0), buzz(90.0)])


def main() -> None:
    RAW_DIR.mkdir(parents=True, exist_ok=True)
    write_wav("snd_tap", make_tap(), target_dbfs=-20.0)
    write_wav("snd_scroll", make_scroll(), target_dbfs=-22.0)
    write_wav("snd_rec_start", make_rec_start(), target_dbfs=-12.0)
    write_wav("snd_rec_stop", make_rec_stop(), target_dbfs=-12.0)
    write_wav("snd_saved", make_saved(), target_dbfs=-12.0)
    write_wav("snd_installed", make_installed(), target_dbfs=-12.0)
    write_wav("snd_error", make_error(), target_dbfs=-12.0)


if __name__ == "__main__":
    main()
