"""Production zero-allocation circular-buffer NLMS adaptive filter, secondary-path estimator,
narrowband periodic adaptive notch, and honest ANC acceptance report generator for HORUS Lab.

Honesty Notice:
- Separate engines: Experimental Virtual ANC / Adaptive Noise Reduction / Call Noise Suppression / Ambient Passthrough.
- Never labels host noise reduction or call ENC as hardware ANC.
- Any reduction measured without a calibrated in-ear/coupler mic MUST be labelled
  'digital-only, acoustic NOT measured'.
"""
from __future__ import annotations

import math
from dataclasses import asdict, dataclass
from enum import Enum
from typing import Sequence

ANC_OUTPUT_LIMIT_LINEAR = 10.0 ** (-1.0 / 20.0)  # Mandatory -1.0 dBTP ceiling
BROADBAND_CAUSAL_BUDGET_MS = 1.5


class NoiseEngineKind(str, Enum):
    EXPERIMENTAL_VIRTUAL_ANC = "EXPERIMENTAL_VIRTUAL_ANC"
    ADAPTIVE_NOISE_REDUCTION = "ADAPTIVE_NOISE_REDUCTION"
    CALL_NOISE_SUPPRESSION = "CALL_NOISE_SUPPRESSION"
    AMBIENT_PASSTHROUGH = "AMBIENT_PASSTHROUGH"


class AncFeasibilityVerdict(str, Enum):
    UNMEASURED = "UNMEASURED"
    INFEASIBLE_BLUETOOTH_A2DP_CAUSALITY = "INFEASIBLE_BLUETOOTH_A2DP_CAUSALITY"
    INFEASIBLE_HFP_DROPS_A2DP = "INFEASIBLE_HFP_DROPS_A2DP"
    INFEASIBLE_LOOP_LATENCY_EXCEEDS_BROADBAND_BUDGET = "INFEASIBLE_LOOP_LATENCY_EXCEEDS_BROADBAND_BUDGET"
    NARROWBAND_PERIODIC_ONLY_CANDIDATE = "NARROWBAND_PERIODIC_ONLY_CANDIDATE"
    CAUSAL_BROADBAND_CANDIDATE = "CAUSAL_BROADBAND_CANDIDATE"


@dataclass(frozen=True)
class AdaptiveEncConfig:
    filter_taps: int = 64
    mu: float = 0.05
    sample_rate: int = 48_000
    leakage: float = 0.9999
    epsilon: float = 1e-6
    true_peak_limit_dbtp: float = -1.0
    max_weight_norm: float = 8.0
    mode_label: str = "SOFTWARE_MIC_ENC_NOT_HARDWARE_ANC"


class CircularBufferAdaptiveEncFilter:
    """Zero-allocation per-sample circular-buffer NLMS adaptive filter (no np.roll shifting).

    Includes divergence detection and mandatory -1.0 dBTP output limiting.
    """

    def __init__(self, config: AdaptiveEncConfig | None = None) -> None:
        self.cfg = config or AdaptiveEncConfig()
        if self.cfg.filter_taps <= 0:
            raise ValueError("filter_taps must be > 0")
        taps = self.cfg.filter_taps
        self._weights: list[float] = [0.0] * taps
        self._ring: list[float] = [0.0] * taps
        self._write_idx: int = 0
        safe_ceiling_db = min(self.cfg.true_peak_limit_dbtp, -1.0)
        self._ceiling_linear: float = 10.0 ** (safe_ceiling_db / 20.0)
        self.limited_samples: int = 0
        self.bypassed: bool = False
        self.bypass_reason: str = "NONE"

    def trigger_bypass(self, reason: str) -> None:
        self.bypassed = True
        self.bypass_reason = reason
        for k in range(len(self._weights)):
            self._weights[k] = 0.0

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

            if self.bypassed:
                out[i] = max(-ceiling, min(ceiling, mic_val))
                continue

            idx = self._write_idx
            ring[idx] = ref_val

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

            norm_sq = 0.0
            r_idx = idx
            for k in range(taps):
                w_next = (weights[k] * leakage) + (step * ring[r_idx])
                weights[k] = w_next
                norm_sq += w_next * w_next
                r_idx -= 1
                if r_idx < 0:
                    r_idx = taps - 1

            if not math.isfinite(norm_sq) or math.sqrt(norm_sq) > self.cfg.max_weight_norm:
                self.trigger_bypass("FILTER_DIVERGED")
                out[i] = max(-ceiling, min(ceiling, mic_val))
                continue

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


class SecondaryPathEstimator:
    """Normalized LMS secondary-path S_hat(z) impulse response estimator."""

    def __init__(self, taps: int = 16, mu: float = 0.2) -> None:
        self.taps = max(2, taps)
        self.mu = min(max(mu, 1e-4), 0.5)
        self.weights: list[float] = [0.0] * self.taps
        self._hist: list[float] = [0.0] * self.taps
        self.updates: int = 0

    def update(self, excitation: float, mic_response: float) -> float:
        if not (math.isfinite(excitation) and math.isfinite(mic_response)):
            return 0.0
        for k in range(self.taps - 1, 0, -1):
            self._hist[k] = self._hist[k - 1]
        self._hist[0] = excitation
        pred = sum(self.weights[k] * self._hist[k] for k in range(self.taps))
        energy = 1e-4 + sum(x * x for x in self._hist)
        err = mic_response - pred
        step = (self.mu * err) / energy
        for k in range(self.taps):
            self.weights[k] += step * self._hist[k]
        self.updates += 1
        return err

    @property
    def is_calibrated(self) -> bool:
        return self.updates >= self.taps * 4 and sum(w * w for w in self.weights) > 1e-4


class NarrowbandPeriodicNotchAnc:
    """Synchronized-reference narrowband periodic hum canceller with secondary-path compensation."""

    def __init__(self, freq_hz: float, sample_rate_hz: float = 48_000.0, mu: float = 0.05) -> None:
        self.freq_hz = min(max(freq_hz, 20.0), 2_000.0)
        self.sample_rate_hz = max(sample_rate_hz, 8_000.0)
        self.mu = min(max(mu, 1e-4), 0.25)
        self.w_cos = 0.0
        self.w_sin = 0.0
        self.phase = 0.0
        self.sec_re = 1.0
        self.sec_im = 0.0
        self.bypassed = True
        self.bypass_reason = "SECONDARY_PATH_UNCALIBRATED"
        self.max_weight_norm = 4.0

    def calibrate_secondary_path(self, ir: Sequence[float]) -> None:
        w0 = 2.0 * math.pi * self.freq_hz / self.sample_rate_hz
        re = sum(h * math.cos(w0 * k) for k, h in enumerate(ir) if math.isfinite(h))
        im = sum(-h * math.sin(w0 * k) for k, h in enumerate(ir) if math.isfinite(h))
        if (re * re + im * im) > 1e-6:
            self.sec_re = re
            self.sec_im = im
            self.bypassed = False
            self.bypass_reason = "NONE"
        else:
            self.trigger_bypass("SECONDARY_PATH_UNCALIBRATED")

    def trigger_bypass(self, reason: str) -> None:
        self.bypassed = True
        self.bypass_reason = reason
        self.w_cos = 0.0
        self.w_sin = 0.0

    def predict(self) -> float:
        if self.bypassed:
            return 0.0
        y = -(self.w_cos * math.cos(self.phase) + self.w_sin * math.sin(self.phase))
        if not math.isfinite(y) or abs(y) > 1.25:
            self.trigger_bypass("OUTPUT_CLIPPED")
            return 0.0
        return max(-ANC_OUTPUT_LIMIT_LINEAR, min(ANC_OUTPUT_LIMIT_LINEAR, y))

    def adapt(self, err_sample: float) -> None:
        if self.bypassed:
            return
        if not math.isfinite(err_sample):
            self.trigger_bypass("NON_FINITE_SIGNAL")
            return
        c = math.cos(self.phase)
        s = math.sin(self.phase)
        xf_c = self.sec_re * c - self.sec_im * s
        xf_s = self.sec_re * s + self.sec_im * c
        power = max(xf_c * xf_c + xf_s * xf_s, 1e-4)
        self.w_cos = self.w_cos * 0.99995 + (self.mu / power) * err_sample * xf_c
        self.w_sin = self.w_sin * 0.99995 + (self.mu / power) * err_sample * xf_s
        if math.hypot(self.w_cos, self.w_sin) > self.max_weight_norm:
            self.trigger_bypass("FILTER_DIVERGED")
            return
        self.phase = (self.phase + 2.0 * math.pi * self.freq_hz / self.sample_rate_hz) % (2.0 * math.pi)


@dataclass(frozen=True)
class AncAcceptanceReport:
    device_model: str
    route_name: str
    dual_mic_status: str
    measured_loop_latency_ms: float | None
    feasibility_verdict: AncFeasibilityVerdict
    digital_residual_reduction_db: float | None
    acoustic_residual_reduction_db: float | None
    calibrated_coupler_used: bool
    measurement_classification: str
    acoustic_anc_verified: bool
    honesty_notes: str

    def to_dict(self) -> dict[str, object]:
        d = asdict(self)
        d["feasibility_verdict"] = self.feasibility_verdict.value
        return d


def build_anc_acceptance_report(
    *,
    device_model: str,
    route_name: str,
    dual_mic_status: str,
    measured_loop_latency_ms: float | None,
    route_is_bluetooth_a2dp: bool,
    hfp_drops_a2dp: bool,
    digital_residual_reduction_db: float | None = None,
    calibrated_coupler_used: bool = False,
    calibrated_coupler_id: str | None = None,
    measured_acoustic_reduction_db: float | None = None,
) -> AncAcceptanceReport:
    """Deliverable 7 honest acceptance report generator:
    - Never claims acoustic ANC without items 1-3 AND calibrated in-ear/coupler verification.
    - Always labels uncalibrated runs 'digital-only, acoustic NOT measured'.
    """
    if measured_loop_latency_ms is None or not math.isfinite(measured_loop_latency_ms) or measured_loop_latency_ms <= 0.0:
        verdict = AncFeasibilityVerdict.UNMEASURED
    elif hfp_drops_a2dp:
        verdict = AncFeasibilityVerdict.INFEASIBLE_HFP_DROPS_A2DP
    elif route_is_bluetooth_a2dp and measured_loop_latency_ms > BROADBAND_CAUSAL_BUDGET_MS:
        verdict = AncFeasibilityVerdict.INFEASIBLE_BLUETOOTH_A2DP_CAUSALITY
    elif measured_loop_latency_ms <= BROADBAND_CAUSAL_BUDGET_MS:
        verdict = AncFeasibilityVerdict.CAUSAL_BROADBAND_CANDIDATE
    elif measured_loop_latency_ms <= 25.0 and not route_is_bluetooth_a2dp:
        verdict = AncFeasibilityVerdict.NARROWBAND_PERIODIC_ONLY_CANDIDATE
    else:
        verdict = AncFeasibilityVerdict.INFEASIBLE_LOOP_LATENCY_EXCEEDS_BROADBAND_BUDGET

    has_calibrated_acoustic = (
        calibrated_coupler_used
        and bool(calibrated_coupler_id and calibrated_coupler_id.strip())
        and measured_acoustic_reduction_db is not None
        and math.isfinite(measured_acoustic_reduction_db)
    )
    items_1_to_3_ok = (
        dual_mic_status == "DUAL_INDEPENDENT_READY"
        and verdict in (
            AncFeasibilityVerdict.CAUSAL_BROADBAND_CANDIDATE,
            AncFeasibilityVerdict.NARROWBAND_PERIODIC_ONLY_CANDIDATE,
        )
    )

    if has_calibrated_acoustic and items_1_to_3_ok:
        classification = f"ACOUSTIC_CALIBRATED ({calibrated_coupler_id})"
        acoustic_verified = measured_acoustic_reduction_db > 0.0
        acoustic_val = measured_acoustic_reduction_db
        notes = "Verified with calibrated acoustic coupler and measured loop latency."
    else:
        classification = "digital-only, acoustic NOT measured"
        acoustic_verified = False
        acoustic_val = None
        notes = (
            "No calibrated in-ear/coupler acoustic verification present or route failed causality/dual-mic gate; "
            "any reduction value is digital-only, acoustic NOT measured."
        )

    return AncAcceptanceReport(
        device_model=device_model,
        route_name=route_name,
        dual_mic_status=dual_mic_status,
        measured_loop_latency_ms=measured_loop_latency_ms,
        feasibility_verdict=verdict,
        digital_residual_reduction_db=digital_residual_reduction_db,
        acoustic_residual_reduction_db=acoustic_val,
        calibrated_coupler_used=has_calibrated_acoustic,
        measurement_classification=classification,
        acoustic_anc_verified=acoustic_verified,
        honesty_notes=notes,
    )
