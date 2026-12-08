"""Production zero-allocation circular-buffer NLMS/LMS adaptive filter for HORUS Engineering Lab.

Honesty Notice:
- Executes as host-side software microphone noise reduction (ENC / acoustic study).
- Phone/PC microphone + Bluetooth A2DP/HFP latency cannot deliver in-ear hardware ANC.
"""
from __future__ import annotations

import math
from dataclasses import dataclass
from typing import Sequence


@dataclass(frozen=True)
class AdaptiveEncConfig:
    filter_taps: int = 64
    mu: float = 0.05
    sample_rate: int = 48_000
    leakage: float = 0.9999
    epsilon: float = 1e-6
    true_peak_limit_dbtp: float = -1.0
    mode_label: str = "SOFTWARE_MIC_ENC_NOT_HARDWARE_ANC"


class CircularBufferAdaptiveEncFilter:
    """Zero-allocation per-sample circular-buffer NLMS adaptive filter (no np.roll shifting)."""

    def __init__(self, config: AdaptiveEncConfig | None = None) -> None:
        self.cfg = config or AdaptiveEncConfig()
        if self.cfg.filter_taps <= 0:
            raise ValueError("filter_taps must be > 0")
        taps = self.cfg.filter_taps
        self._weights: list[float] = [0.0] * taps
        self._ring: list[float] = [0.0] * taps
        self._write_idx: int = 0
        # Enforce mandatory <= -1.0 dBTP output ceiling
        safe_ceiling_db = min(self.cfg.true_peak_limit_dbtp, -1.0)
        self._ceiling_linear: float = 10.0 ** (safe_ceiling_db / 20.0)
        self.limited_samples: int = 0

    def process_block(self, ref_signal: Sequence[float], mic_signal: Sequence[float]) -> list[float]:
        """Processes a block in-place over the pre-allocated circular buffer and returns cleaned ENC samples."""
        n = len(ref_signal)
        if n != len(mic_signal):
            raise ValueError("ref_signal and mic_signal must have identical lengths")

        taps = self.cfg.filter_taps
        mu = self.cfg.mu
        leakage = self.cfg.leakage
        eps = self.cfg.epsilon
        ceiling = self._ceiling_linear
        ring = self._ring
        weights = self._weights
        out: list[float] = [0.0] * n

        for i in range(n):
            ref_val = float(ref_signal[i])
            mic_val = float(mic_signal[i])
            if not math.isfinite(ref_val):
                ref_val = 0.0
            if not math.isfinite(mic_val):
                mic_val = 0.0

            # Write into circular buffer in O(1) without array copying/rolling
            idx = self._write_idx
            ring[idx] = ref_val

            # Compute dot product & reference energy across circular ring
            estimate = 0.0
            energy = eps
            r_idx = idx
            for k in range(taps):
                rv = ring[r_idx]
                estimate += weights[k] * rv
                energy += rv * rv
                r_idx -= 1
                if r_idx < 0:
                    r_idx = taps - 1

            cleaned = mic_val - estimate
            step = (mu * cleaned) / energy

            r_idx = idx
            for k in range(taps):
                weights[k] = (weights[k] * leakage) + (step * ring[r_idx])
                r_idx -= 1
                if r_idx < 0:
                    r_idx = taps - 1

            # Mandatory -1.0 dBTP ceiling protection
            if cleaned > ceiling:
                cleaned = ceiling
                self.limited_samples += 1
            elif cleaned < -ceiling:
                cleaned = -ceiling
                self.limited_samples += 1
            out[i] = cleaned

            idx += 1
            if idx >= taps:
                idx = 0
            self._write_idx = idx

        return out
