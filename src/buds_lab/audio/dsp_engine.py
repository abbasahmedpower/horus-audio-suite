"""
Phase 2: Acoustic DSP Engine for Redmi Buds 4 Lite.

Implements true RBJ Audio EQ Cookbook biquad peaking filter transfer-function summation
across 20 Hz - 20 kHz to compute the exact combined peak gain and safe negative Preamp.

Note on Equalizer APO:
Equalizer APO supports `Preamp:` and `Filter:` natively, but does NOT have a native
`Limiter:` command (unsupported lines are silently ignored). Therefore, anti-clipping
protection MUST be calculated via negative Preamp headroom, or paired with a VST Limiter.
"""

from __future__ import annotations

import cmath
import math
from dataclasses import dataclass


@dataclass(frozen=True)
class PeakingFilter:
    """Parametric peaking EQ filter."""

    freq_hz: float
    gain_db: float
    q: float = 1.41

    def biquad_coeffs(self, sample_rate: float = 48000.0) -> tuple[tuple[float, float, float], tuple[float, float, float]]:
        """Compute RBJ peaking EQ biquad (b0, b1, b2), (a0, a1, a2) normalized by a0."""
        a = 10.0 ** (self.gain_db / 40.0)
        w0 = 2.0 * math.pi * self.freq_hz / sample_rate
        cos_w0 = math.cos(w0)
        sin_w0 = math.sin(w0)
        alpha = sin_w0 / (2.0 * self.q)

        b0 = 1.0 + alpha * a
        b1 = -2.0 * cos_w0
        b2 = 1.0 - alpha * a
        a0 = 1.0 + alpha / a
        a1 = -2.0 * cos_w0
        a2 = 1.0 - alpha / a

        return (b0 / a0, b1 / a0, b2 / a0), (1.0, a1 / a0, a2 / a0)

    def response_db(self, freq_hz: float, sample_rate: float = 48000.0) -> float:
        """Evaluate filter magnitude response in dB at a single frequency."""
        if abs(self.gain_db) < 1e-9:
            return 0.0
        (b0, b1, b2), (_, a1, a2) = self.biquad_coeffs(sample_rate)
        w = 2.0 * math.pi * freq_hz / sample_rate
        z_inv = cmath.exp(-1j * w)
        z_inv2 = z_inv * z_inv
        num = b0 + b1 * z_inv + b2 * z_inv2
        den = 1.0 + a1 * z_inv + a2 * z_inv2
        mag = abs(num / den)
        return 20.0 * math.log10(max(mag, 1e-12))


def log_frequency_grid(f_min: float = 20.0, f_max: float = 20000.0, points: int = 400) -> list[float]:
    """Generate a logarithmically spaced frequency grid."""
    log_min = math.log10(f_min)
    log_max = math.log10(f_max)
    return [10.0 ** (log_min + (log_max - log_min) * i / (points - 1)) for i in range(points)]


def compute_summed_response(
    filters: list[PeakingFilter],
    freqs_hz: list[float] | None = None,
    sample_rate: float = 48000.0,
) -> list[tuple[float, float]]:
    """Sum the dB magnitude responses of all cascaded filters across the frequency grid."""
    grid = freqs_hz if freqs_hz is not None else log_frequency_grid()
    result: list[tuple[float, float]] = []
    for f in grid:
        total_db = sum(flt.response_db(f, sample_rate) for flt in filters)
        result.append((f, total_db))
    return result


def compute_safe_preamp(
    filters: list[PeakingFilter],
    headroom_db: float = 1.0,
    sample_rate: float = 48000.0,
) -> tuple[float, float, float]:
    """
    Compute (peak_freq_hz, max_peak_db, recommended_preamp_db) from the summed filter curve.
    If max_peak_db > 0, Preamp is -(max_peak_db + headroom_db); otherwise -headroom_db or 0.0.
    """
    curve = compute_summed_response(filters, sample_rate=sample_rate)
    peak_freq, max_peak_db = max(curve, key=lambda item: item[1])
    if max_peak_db > 0.0:
        preamp_db = -round(max_peak_db + headroom_db, 2)
    else:
        preamp_db = 0.0
    return (peak_freq, round(max_peak_db, 2), preamp_db)
