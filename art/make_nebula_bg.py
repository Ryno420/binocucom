"""Generate a procedural smoky emerald-green & cobalt-blue cosmic nebula background.

100% original procedural math (double domain-warped fBm + ridged gas filaments,
zero star dots, zero circular orbs, OLED dithering to avoid dark banding).

Run with:
  python -B art/make_nebula_bg.py
"""

from __future__ import annotations

from pathlib import Path

import numpy as np
from PIL import Image

W, H = 720, 1600
OUT = Path(__file__).resolve().parent.parent / "app/app/src/main/res/drawable-nodpi/bg_nebula.png"


def smoothstep(edge0: float, edge1: float, x: np.ndarray) -> np.ndarray:
    t = np.clip((x - edge0) / (edge1 - edge0), 0.0, 1.0)
    return t * t * (3.0 - 2.0 * t)


def value_noise_2d(x: np.ndarray, y: np.ndarray, seed: int) -> np.ndarray:
    """Fast vectorized 2D quintic-interpolated value noise over arbitrary float coords."""
    ix = np.floor(x).astype(np.int64)
    iy = np.floor(y).astype(np.int64)
    fx = x - ix
    fy = y - iy

    # Quintic fade: 6t^5 - 15t^4 + 10t^3
    u = fx * fx * fx * (fx * (fx * 6.0 - 15.0) + 10.0)
    v = fy * fy * fy * (fy * (fy * 6.0 - 15.0) + 10.0)

    def hash2(px: np.ndarray, py: np.ndarray) -> np.ndarray:
        h = (px * 374761393 + py * 668265263 + seed * 1442695041) & 0xFFFFFFFF
        h = ((h ^ (h >> 13)) * 1274126177) & 0xFFFFFFFF
        h = h ^ (h >> 16)
        return (h & 0xFFFFFF).astype(np.float32) / float(0x1000000)

    n00 = hash2(ix, iy)
    n10 = hash2(ix + 1, iy)
    n01 = hash2(ix, iy + 1)
    n11 = hash2(ix + 1, iy + 1)

    nx0 = n00 + u * (n10 - n00)
    nx1 = n01 + u * (n11 - n01)
    return nx0 + v * (nx1 - nx0)


def fbm(
    x: np.ndarray,
    y: np.ndarray,
    octaves: int = 6,
    lacunarity: float = 2.05,
    gain: float = 0.52,
    seed: int = 1,
) -> np.ndarray:
    total = np.zeros_like(x, dtype=np.float32)
    amp = 0.5
    freq = 1.0
    norm = 0.0
    # Slight per-octave rotation eliminates grid alignment artifacts.
    c, s = 0.80, 0.60
    px, py = x.astype(np.float32), y.astype(np.float32)
    for i in range(octaves):
        total += amp * value_noise_2d(px * freq, py * freq, seed + i * 31)
        norm += amp
        amp *= gain
        freq *= lacunarity
        px, py = c * px - s * py + 1.7, s * px + c * py + 3.1
    return total / norm


def ridged_fbm(x: np.ndarray, y: np.ndarray, octaves: int = 5, seed: int = 100) -> np.ndarray:
    total = np.zeros_like(x, dtype=np.float32)
    amp = 0.5
    freq = 1.0
    norm = 0.0
    c, s = 0.80, 0.60
    px, py = x.astype(np.float32), y.astype(np.float32)
    for i in range(octaves):
        n = value_noise_2d(px * freq, py * freq, seed + i * 47)
        r = 1.0 - np.abs(2.0 * n - 1.0)
        r = r * r
        total += amp * r
        norm += amp
        amp *= 0.52
        freq *= 2.1
        px, py = c * px - s * py + 2.3, s * px + c * py + 0.9
    return total / norm


def build_nebula() -> Image.Image:
    # Aspect-corrected coordinate space so gas swirls are never vertically stretched.
    ys, xs = np.mgrid[0:H, 0:W].astype(np.float32)
    x = (xs / float(W)) * 2.6
    y = (ys / float(W)) * 2.6

    # Double domain warping for genuine smoky, curling cosmic nebula ribbons.
    qx = fbm(x, y, octaves=5, seed=11)
    qy = fbm(x + 4.3, y + 1.9, octaves=5, seed=29)

    rx = fbm(x + 1.9 * qx + 1.7, y + 1.9 * qy + 9.2, octaves=5, seed=53)
    ry = fbm(x + 1.9 * qx + 8.3, y + 1.9 * qy + 2.8, octaves=5, seed=71)

    wx = x + 2.1 * rx
    wy = y + 2.1 * ry

    # Main gas density + wispy tendrils + dark cosmic dust lanes.
    cloud = fbm(wx, wy, octaves=6, seed=97)
    filaments = ridged_fbm(wx * 1.15, wy * 1.15, octaves=5, seed=131)
    dust = fbm(x * 1.3 + 1.2 * rx, y * 1.3 + 1.2 * ry, octaves=5, seed=173)

    # Organic swirling green <-> blue region field (warped by the same cosmic currents).
    hue_raw = fbm(x * 0.82 + 1.45 * qx + 2.1, y * 0.82 + 1.45 * qy + 0.7, octaves=4, seed=211)
    green_mix = smoothstep(0.37, 0.65, hue_raw)
    blue_mix = 1.0 - green_mix

    # Cloud visibility shaped with dark space crevices.
    body = smoothstep(0.30, 0.78, cloud)
    dust_cut = 1.0 - 0.72 * smoothstep(0.50, 0.74, dust)
    wisp = np.power(np.clip(filaments, 0.0, 1.0), 2.1) * smoothstep(0.24, 0.72, cloud)

    density = np.clip(body * dust_cut, 0.0, 1.0)
    glow = np.clip(wisp * (0.45 + 0.55 * dust_cut), 0.0, 1.0)

    # Palette matching ryno-bg.png & RynoColors, kept moody so cards & text pop.
    # Base: SpaceBlack (#02070C)
    r = np.full((H, W), 2.0 / 255.0, dtype=np.float32)
    g = np.full((H, W), 7.0 / 255.0, dtype=np.float32)
    b = np.full((H, W), 12.0 / 255.0, dtype=np.float32)

    # Deep cobalt / sapphire blue gas
    blue_r = 0.04 * density + 0.10 * glow
    blue_g = 0.16 * density + 0.30 * glow
    blue_b = 0.48 * density + 0.42 * glow

    # Rich emerald / cosmic green gas (matching ryno-bg.png)
    green_r = 0.03 * density + 0.08 * glow
    green_g = 0.36 * density + 0.46 * glow
    green_b = 0.16 * density + 0.18 * glow

    # Teal blending zone where green and blue gases meet
    mix_zone = 4.0 * green_mix * blue_mix
    teal_r = 0.02 * density * mix_zone
    teal_g = 0.10 * density * mix_zone
    teal_b = 0.12 * density * mix_zone

    r += blue_mix * blue_r + green_mix * green_r + teal_r
    g += blue_mix * blue_g + green_mix * green_g + teal_g
    b += blue_mix * blue_b + green_mix * green_b + teal_b

    # Keep overall brightness atmospheric for dark UI contrast (no blown-out patches).
    rgb = np.stack([r, g, b], axis=-1)
    rgb = np.clip(rgb * 0.88, 0.0, 1.0)

    # Subtle +/- 0.5 LSB dither prevents OLED dark-gradient banding.
    rng = np.random.default_rng(7)
    dither = (rng.random(rgb.shape, dtype=np.float32) - 0.5) / 255.0
    img_u8 = np.clip(np.round((rgb + dither) * 255.0), 0, 255).astype(np.uint8)
    return Image.fromarray(img_u8, mode="RGB")


def main() -> None:
    OUT.parent.mkdir(parents=True, exist_ok=True)
    img = build_nebula()
    img.save(OUT, optimize=True)
    print(f"Saved {OUT} ({OUT.stat().st_size // 1024} KB)")


if __name__ == "__main__":
    main()
