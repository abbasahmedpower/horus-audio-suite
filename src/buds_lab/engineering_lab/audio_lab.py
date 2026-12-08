"""Production cross-correlation loopback latency analyzer & honest ANC/ENC feasibility verdict."""
from __future__ import annotations

import math
from dataclasses import dataclass
from typing import Sequence


@dataclass(frozen=True)
class LoopbackLatencyResult:
    latency_ms: float
    sample_offset: int
    peak_correlation: float
    sample_rate_hz: int
    verdict: str
    hardware_anc_feasible: bool


def anc_feasibility_verdict(latency_ms: float) -> tuple[str, bool]:
    """Returns an honest acoustic feasibility verdict separating ENC from in-ear hardware ANC."""
    if latency_ms > 20.0:
        return (
            "Hardware ANC impossible (>20 ms loop) — host/Bluetooth path supports mic ENC noise reduction only.",
            False,
        )
    if latency_ms > 2.0:
        return (
            "Partial narrowband study only (>2 ms) — broadband in-ear hardware ANC is not feasible on host.",
            False,
        )
    if latency_ms > 1.0:
        return (
            "Marginal local DSP loop (>1 ms) — requires dedicated embedded earbud DSP, not host Bluetooth.",
            False,
        )
    return (
        "Within <1 ms feedback loop budget — must execute directly on earbud DSP.",
        True,
    )


def estimate_loopback_latency_xcorr(
    reference: Sequence[float],
    recorded: Sequence[float],
    sample_rate_hz: int = 48_000,
    max_lag_samples: int | None = None,
) -> LoopbackLatencyResult:
    """Computes normalized cross-correlation between reference and recorded signals to estimate loopback delay."""
    if sample_rate_hz <= 0:
        raise ValueError("sample_rate_hz must be > 0")
    if not reference or not recorded:
        raise ValueError("reference and recorded signals must be non-empty")

    ref = [float(x) if math.isfinite(x) else 0.0 for x in reference]
    rec = [float(x) if math.isfinite(x) else 0.0 for x in recorded]
    n_ref = len(ref)
    n_rec = len(rec)
    max_lag = min(
        max_lag_samples if max_lag_samples is not None else max(n_rec - 1, 0),
        max(n_rec - 1, 0),
    )

    ref_energy = sum(v * v for v in ref)
    if ref_energy <= 1e-12:
        verdict, feasible = anc_feasibility_verdict(999.0)
        return LoopbackLatencyResult(0.0, 0, 0.0, sample_rate_hz, verdict, feasible)

    best_lag = 0
    best_corr = -1.0

    for lag in range(0, max_lag + 1):
        overlap = min(n_ref, n_rec - lag)
        if overlap <= 0:
            break
        dot = 0.0
        rec_energy = 0.0
        for i in range(overlap):
            rv = rec[lag + i]
            dot += ref[i] * rv
            rec_energy += rv * rv
        denom = math.sqrt(ref_energy * rec_energy) if rec_energy > 1e-12 else 0.0
        corr = abs(dot) / denom if denom > 1e-12 else 0.0
        if corr > best_corr:
            best_corr = corr
            best_lag = lag

    latency_ms = round((best_lag / float(sample_rate_hz)) * 1000.0, 3)
    verdict, feasible = anc_feasibility_verdict(latency_ms)
    return LoopbackLatencyResult(
        latency_ms=latency_ms,
        sample_offset=best_lag,
        peak_correlation=round(max(best_corr, 0.0), 4),
        sample_rate_hz=sample_rate_hz,
        verdict=verdict,
        hardware_anc_feasible=feasible,
    )
