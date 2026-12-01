"""
Phase 3: High-Precision Acoustic DSP Engine for HORUS V3.

Supports:
- Peaking (PK), Low Shelf (LS), High Shelf (HS), High-Pass (HP), Low-Pass (LP) biquads.
- Frequency, Q, gain, and sample-rate validation + Jury/pole stability verification.
- Adaptive frequency sampling + local golden-section peak refinement (not coarse grid only).
- Safe negative Preamp calculation for Equalizer APO (no unsupported `Limiter:` command).
"""

from __future__ import annotations

import cmath
import math
from dataclasses import dataclass
from typing import Literal

FilterType = Literal["PK", "LS", "HS", "HP", "LP"]


@dataclass(frozen=True)
class BiquadFilter:
    """Validated parametric biquad filter."""

    freq_hz: float
    gain_db: float = 0.0
    q: float = 1.41
    filter_type: FilterType = "PK"

    def validate(self, sample_rate: float = 48000.0) -> None:
        if sample_rate < 8000.0 or sample_rate > 384000.0:
            raise ValueError(f"Invalid sample rate: {sample_rate}")
        if self.freq_hz <= 0.0 or self.freq_hz >= (sample_rate / 2.0):
            raise ValueError(f"Filter frequency {self.freq_hz} Hz must be in (0, Nyquist={sample_rate/2}).")
        if self.q <= 0.05 or self.q > 30.0:
            raise ValueError(f"Filter Q={self.q} out of safe range (0.05, 30.0].")
        if abs(self.gain_db) > 24.0:
            raise ValueError(f"Filter gain {self.gain_db} dB exceeds +/-24 dB safety bound.")

    def biquad_coeffs(self, sample_rate: float = 48000.0) -> tuple[tuple[float, float, float], tuple[float, float, float]]:
        self.validate(sample_rate)
        w0 = 2.0 * math.pi * self.freq_hz / sample_rate
        cos_w0 = math.cos(w0)
        sin_w0 = math.sin(w0)
        alpha = sin_w0 / (2.0 * self.q)
        a = 10.0 ** (self.gain_db / 40.0)

        if self.filter_type == "PK":
            b0, b1, b2 = 1.0 + alpha * a, -2.0 * cos_w0, 1.0 - alpha * a
            a0, a1, a2 = 1.0 + alpha / a, -2.0 * cos_w0, 1.0 - alpha / a
        elif self.filter_type == "LS":
            sq = 2.0 * math.sqrt(a) * alpha
            b0 = a * ((a + 1.0) - (a - 1.0) * cos_w0 + sq)
            b1 = 2.0 * a * ((a - 1.0) - (a + 1.0) * cos_w0)
            b2 = a * ((a + 1.0) - (a - 1.0) * cos_w0 - sq)
            a0 = (a + 1.0) + (a - 1.0) * cos_w0 + sq
            a1 = -2.0 * ((a - 1.0) + (a + 1.0) * cos_w0)
            a2 = (a + 1.0) + (a - 1.0) * cos_w0 - sq
        elif self.filter_type == "HS":
            sq = 2.0 * math.sqrt(a) * alpha
            b0 = a * ((a + 1.0) + (a - 1.0) * cos_w0 + sq)
            b1 = -2.0 * a * ((a - 1.0) + (a + 1.0) * cos_w0)
            b2 = a * ((a + 1.0) + (a - 1.0) * cos_w0 - sq)
            a0 = (a + 1.0) - (a - 1.0) * cos_w0 + sq
            a1 = 2.0 * ((a - 1.0) - (a + 1.0) * cos_w0)
            a2 = (a + 1.0) - (a - 1.0) * cos_w0 - sq
        elif self.filter_type == "HP":
            b0, b1, b2 = (1.0 + cos_w0) / 2.0, -(1.0 + cos_w0), (1.0 + cos_w0) / 2.0
            a0, a1, a2 = 1.0 + alpha, -2.0 * cos_w0, 1.0 - alpha
        elif self.filter_type == "LP":
            b0, b1, b2 = (1.0 - cos_w0) / 2.0, 1.0 - cos_w0, (1.0 - cos_w0) / 2.0
            a0, a1, a2 = 1.0 + alpha, -2.0 * cos_w0, 1.0 - alpha
        else:
            raise ValueError(f"Unsupported filter type: {self.filter_type}")

        nb = (b0 / a0, b1 / a0, b2 / a0)
        na = (1.0, a1 / a0, a2 / a0)
        # Biquad stability check (poles strictly inside unit circle)
        if not (abs(na[2]) < 1.0 and (1.0 + na[2]) > abs(na[1])):
            raise ValueError(f"Unstable biquad poles for filter at {self.freq_hz} Hz.")
        return nb, na

    def response_db(self, freq_hz: float, sample_rate: float = 48000.0) -> float:
        if self.filter_type in ("PK", "LS", "HS") and abs(self.gain_db) < 1e-9:
            return 0.0
        (b0, b1, b2), (_, a1, a2) = self.biquad_coeffs(sample_rate)
        w = 2.0 * math.pi * freq_hz / sample_rate
        z_inv = cmath.exp(-1j * w)
        z_inv2 = z_inv * z_inv
        mag = abs((b0 + b1 * z_inv + b2 * z_inv2) / (1.0 + a1 * z_inv + a2 * z_inv2))
        return 20.0 * math.log10(max(mag, 1e-12))


# Backwards-compatible alias
PeakingFilter = BiquadFilter


def log_frequency_grid(f_min: float = 20.0, f_max: float = 20000.0, points: int = 500) -> list[float]:
    log_min = math.log10(f_min)
    log_max = math.log10(f_max)
    return [10.0 ** (log_min + (log_max - log_min) * i / (points - 1)) for i in range(points)]


def compute_summed_response(
    filters: list[BiquadFilter],
    freqs_hz: list[float] | None = None,
    sample_rate: float = 48000.0,
) -> list[tuple[float, float]]:
    grid = freqs_hz if freqs_hz is not None else log_frequency_grid()
    return [(f, sum(flt.response_db(f, sample_rate) for flt in filters)) for f in grid]


def _refine_peak_local(
    filters: list[BiquadFilter],
    f_low: float,
    f_high: float,
    sample_rate: float = 48000.0,
    steps: int = 24,
) -> tuple[float, float]:
    """Golden-section local peak refinement in log-frequency space."""
    phi = (math.sqrt(5.0) - 1.0) / 2.0
    a = math.log10(max(10.0, f_low))
    b = math.log10(min(sample_rate / 2.0 - 10.0, f_high))

    def eval_log(x: float) -> float:
        f = 10.0 ** x
        return sum(flt.response_db(f, sample_rate) for flt in filters)

    c = b - phi * (b - a)
    d = a + phi * (b - a)
    fc, fd = eval_log(c), eval_log(d)
    for _ in range(steps):
        if fc < fd:
            a, c, fc = c, d, fd
            d = a + phi * (b - a)
            fd = eval_log(d)
        else:
            b, d, fd = d, c, fc
            c = b - phi * (b - a)
            fc = eval_log(c)
    best_x = (a + b) / 2.0
    return 10.0 ** best_x, eval_log(best_x)


def compute_safe_preamp(
    filters: list[BiquadFilter],
    headroom_db: float = 1.0,
    sample_rate: float = 48000.0,
) -> tuple[float, float, float]:
    """
    Adaptive frequency sampling + local golden-section peak refinement.
    Returns (peak_freq_hz, max_peak_db, recommended_preamp_db).
    """
    if not filters:
        return (1000.0, 0.0, 0.0)
    grid = log_frequency_grid(20.0, min(20000.0, sample_rate / 2.0 - 10.0), points=500)
    curve = compute_summed_response(filters, grid, sample_rate)
    best_idx = max(range(len(curve)), key=lambda i: curve[i][1])
    f_low = curve[max(0, best_idx - 1)][0]
    f_high = curve[min(len(curve) - 1, best_idx + 1)][0]
    peak_freq, max_peak_db = _refine_peak_local(filters, f_low, f_high, sample_rate)

    preamp_db = -round(max_peak_db + headroom_db, 2) if max_peak_db > 0.0 else 0.0
    return (round(peak_freq, 2), round(max_peak_db, 2), preamp_db)
