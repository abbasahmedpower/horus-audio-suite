"""
Frequency Response Analyzer for Redmi Buds 4 Lite.

Compares measured acoustic frequency response (`measurement.json`) against a target
curve and flags unmeasured experimental profiles.
"""

from __future__ import annotations

import json
from pathlib import Path
from typing import Any


def load_measurement(path: Path) -> dict[str, Any]:
    """Load a measurement JSON file."""
    return json.loads(path.read_text(encoding="utf-8"))


def analyze_deviation(measurement: dict[str, Any], max_correction_db: float = 4.0) -> list[dict[str, float]]:
    """
    Compute suggested per-band correction deltas from measured vs target dB SPL.
    Clamps corrections to [-max_correction_db, +max_correction_db] for driver safety.
    """
    points = measurement.get("points", [])
    suggestions: list[dict[str, float]] = []
    for pt in points:
        freq = float(pt["freq_hz"])
        measured = float(pt["measured_db"])
        target = float(pt.get("target_db", 0.0))
        delta = max(-max_correction_db, min(max_correction_db, target - measured))
        suggestions.append({"freq_hz": freq, "measured_db": measured, "target_db": target, "suggested_gain_db": round(delta, 2)})
    return suggestions
