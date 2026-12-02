"""Deterministic synthetic audio fixtures for DSP, loudness, and latency testing."""

from __future__ import annotations

import math
import random


def silence(n: int = 1024) -> list[float]:
    return [0.0] * n


def full_scale_sine(freq_hz: float = 1000.0, sr: int = 48000, n: int = 1024) -> list[float]:
    return [math.sin(2.0 * math.pi * freq_hz * i / sr) for i in range(n)]


def impulse(n: int = 1024, offset: int = 100) -> list[float]:
    buf = [0.0] * n
    buf[offset] = 1.0
    return buf


def multi_tone(sr: int = 48000, n: int = 1024) -> list[float]:
    return [
        0.3 * math.sin(2.0 * math.pi * 100.0 * i / sr)
        + 0.3 * math.sin(2.0 * math.pi * 1000.0 * i / sr)
        + 0.3 * math.sin(2.0 * math.pi * 8000.0 * i / sr)
        for i in range(n)
    ]


def white_noise(n: int = 1024, seed: int = 7) -> list[float]:
    rng = random.Random(seed)
    return [rng.uniform(-0.4, 0.4) for _ in range(n)]


def pink_noise(n: int = 1024, seed: int = 7) -> list[float]:
    rng = random.Random(seed)
    b0 = b1 = b2 = 0.0
    out = []
    for _ in range(n):
        w = rng.uniform(-0.3, 0.3)
        b0 = 0.99765 * b0 + w * 0.0990460
        b1 = 0.96300 * b1 + w * 0.2965164
        b2 = 0.57000 * b2 + w * 1.0526913
        out.append(max(-1.0, min(1.0, (b0 + b1 + b2 + w * 0.1848) * 0.2)))
    return out


def clipped_pcm(n: int = 1024) -> list[float]:
    return [1.0 if i % 2 == 0 else -1.0 for i in range(n)]


def dc_offset(n: int = 1024, offset: float = 0.25) -> list[float]:
    return [offset] * n


def nan_sample(n: int = 64) -> list[float]:
    buf = [0.0] * n
    buf[10] = float("nan")
    return buf


def inf_sample(n: int = 64) -> list[float]:
    buf = [0.0] * n
    buf[10] = float("inf")
    return buf


def stereo_imbalance(n: int = 512) -> tuple[list[float], list[float]]:
    left = [0.8 * math.sin(2.0 * math.pi * 440.0 * i / 48000.0) for i in range(n)]
    right = [0.1 * math.sin(2.0 * math.pi * 440.0 * i / 48000.0) for i in range(n)]
    return left, right
