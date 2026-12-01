"""
Phase 3: Loudness, True-Peak, Crest Factor & Hearing Safety Analyzer.

Distinguishes:
- Digital sample peak & interpolated inter-sample true peak
- RMS & Crest Factor
- Clipping risk & Headroom
- Hearing safety reminders (explicitly noting OS volume % != dB SPL)
"""

from __future__ import annotations

import math
from dataclasses import dataclass


@dataclass
class LoudnessMetrics:
    sample_peak_dbfs: float
    true_peak_dbfs: float
    rms_dbfs: float
    crest_factor_db: float
    headroom_db: float
    clipping_risk: bool


def analyze_waveform_loudness(samples: list[float]) -> LoudnessMetrics:
    """Compute sample peak, 4x cubic-interpolated true peak, RMS, and crest factor."""
    if not samples:
        raise ValueError("Cannot analyze empty waveform.")

    sample_peak = max(abs(s) for s in samples)
    true_peak = sample_peak

    # 4x oversampled Catmull-Rom cubic interpolation for inter-sample true peak estimation
    n = len(samples)
    for i in range(1, n - 2):
        p0, p1, p2, p3 = samples[i - 1], samples[i], samples[i + 1], samples[i + 2]
        for t in (0.25, 0.5, 0.75):
            t2 = t * t
            t3 = t2 * t
            interp = 0.5 * (
                (2.0 * p1)
                + (-p0 + p2) * t
                + (2.0 * p0 - 5.0 * p1 + 4.0 * p2 - p3) * t2
                + (-p0 + 3.0 * p1 - 3.0 * p2 + p3) * t3
            )
            true_peak = max(true_peak, abs(interp))

    rms = math.sqrt(sum(s * s for s in samples) / n)
    sample_peak_db = 20.0 * math.log10(max(sample_peak, 1e-12))
    true_peak_db = 20.0 * math.log10(max(true_peak, 1e-12))
    rms_db = 20.0 * math.log10(max(rms, 1e-12))
    crest_db = true_peak_db - rms_db
    headroom_db = -true_peak_db

    return LoudnessMetrics(
        sample_peak_dbfs=round(sample_peak_db, 2),
        true_peak_dbfs=round(true_peak_db, 2),
        rms_dbfs=round(rms_db, 2),
        crest_factor_db=round(crest_db, 2),
        headroom_db=round(headroom_db, 2),
        clipping_risk=true_peak_db >= -0.3,
    )


def hearing_safety_notice(listening_minutes: float, os_volume_pct: int | None = None) -> str:
    """
    Return conservative hearing-safety guidance.
    Never claims OS volume % represents actual dB SPL.
    """
    notes = [
        "OS volume percentage does NOT directly equal dB SPL without calibrated acoustic measurement."
    ]
    if listening_minutes >= 60:
        notes.append(f"Listening duration ({listening_minutes:.0f} min) reached >=60 min: take a 5-10 min ear rest.")
    if os_volume_pct is not None and os_volume_pct >= 80:
        notes.append(f"OS volume is high ({os_volume_pct}%): reduce volume if any harshness or ear fatigue occurs.")
    return " ".join(notes)
