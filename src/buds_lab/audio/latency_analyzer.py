"""
HORUS V3 True Acoustic Audio Latency Analyzer.

- Never returns 0 ms for failed measurements (`latency_ms` is None unless status == SUCCESS).
- Explicit statuses: SUCCESS, NO_SIGNAL, LOW_CONFIDENCE, CLIPPED,
  UNSYNCHRONIZED, INVALID_SAMPLE_RATE, MEASUREMENT_FAILED.
- Computes normalized cross-correlation with silence, clipping, and confidence checks.
"""

from __future__ import annotations

import argparse
import json
import math
import statistics
import struct
import wave
from dataclasses import asdict, dataclass
from enum import Enum
from pathlib import Path

TEST_CONDITIONS = (
    "low_latency_off",
    "low_latency_on",
    "windows_optimized",
    "fedora_pipewire_optimized",
    "android_device",
)


class LatencyStatus(str, Enum):
    SUCCESS = "SUCCESS"
    NO_SIGNAL = "NO_SIGNAL"
    LOW_CONFIDENCE = "LOW_CONFIDENCE"
    CLIPPED = "CLIPPED"
    UNSYNCHRONIZED = "UNSYNCHRONIZED"
    INVALID_SAMPLE_RATE = "INVALID_SAMPLE_RATE"
    MEASUREMENT_FAILED = "MEASUREMENT_FAILED"


@dataclass
class LatencyMeasurement:
    status: LatencyStatus
    latency_ms: float | None
    confidence: float
    peak_level: float
    message: str


@dataclass
class LatencyStats:
    condition: str
    count: int
    min_ms: float
    median_ms: float
    p95_ms: float
    max_ms: float
    std_dev_ms: float
    variance_ms2: float


def generate_impulse_signal(
    sample_rate: int = 48000,
    duration_sec: float = 1.0,
    click_offset_sec: float = 0.1,
    click_ms: float = 3.0,
    freq_hz: float = 2000.0,
) -> list[float]:
    total = int(sample_rate * duration_sec)
    samples = [0.0] * total
    start_idx = int(sample_rate * click_offset_sec)
    burst_len = max(8, int(sample_rate * (click_ms / 1000.0)))
    for i in range(burst_len):
        idx = start_idx + i
        if idx >= total:
            break
        hann = 0.5 * (1.0 - math.cos(2.0 * math.pi * i / (burst_len - 1)))
        samples[idx] = 0.85 * hann * math.sin(2.0 * math.pi * freq_hz * i / sample_rate)
    return samples


def save_wav_mono(path: Path, samples: list[float], sample_rate: int = 48000) -> Path:
    path.parent.mkdir(parents=True, exist_ok=True)
    with wave.open(str(path), "wb") as wf:
        wf.setnchannels(1)
        wf.setsampwidth(2)
        wf.setframerate(sample_rate)
        wf.writeframes(b"".join(struct.pack("<h", int(max(-1.0, min(1.0, s)) * 32767)) for s in samples))
    return path


def load_wav_mono(path: Path) -> tuple[int, list[float]]:
    with wave.open(str(path), "rb") as wf:
        sr = wf.getframerate()
        channels = wf.getnchannels()
        width = wf.getsampwidth()
        raw = wf.readframes(wf.getnframes())
    if width != 2:
        raise ValueError(f"Only 16-bit PCM WAV supported (got {width * 8}-bit).")
    ints = struct.unpack(f"<{len(raw) // 2}h", raw)
    if channels == 1:
        return sr, [v / 32768.0 for v in ints]
    return sr, [sum(ints[i : i + channels]) / (channels * 32768.0) for i in range(0, len(ints), channels)]


def measure_acoustic_latency(
    ref_samples: list[float],
    cap_samples: list[float],
    ref_sample_rate: int = 48000,
    cap_sample_rate: int = 48000,
    max_lag_ms: float = 600.0,
    min_signal_peak: float = 0.01,
    min_confidence: float = 0.50,
) -> LatencyMeasurement:
    """Measure end-to-end acoustic lag with explicit failure statuses (never returns 0 ms on failure)."""
    if ref_sample_rate != cap_sample_rate or ref_sample_rate <= 0:
        return LatencyMeasurement(
            LatencyStatus.INVALID_SAMPLE_RATE, None, 0.0, 0.0,
            f"Sample rate mismatch: ref={ref_sample_rate}, cap={cap_sample_rate}",
        )
    if not ref_samples or not cap_samples:
        return LatencyMeasurement(LatencyStatus.NO_SIGNAL, None, 0.0, 0.0, "Empty audio buffer.")

    cap_peak = max(abs(s) for s in cap_samples)
    if cap_peak < min_signal_peak:
        return LatencyMeasurement(
            LatencyStatus.NO_SIGNAL, None, 0.0, round(cap_peak, 4),
            f"Captured peak {cap_peak:.4f} below silence threshold {min_signal_peak}.",
        )
    if cap_peak >= 0.995:
        return LatencyMeasurement(
            LatencyStatus.CLIPPED, None, 0.0, round(cap_peak, 4),
            f"Captured signal clipped (peak={cap_peak:.4f}). Reduce mic gain.",
        )

    nz = [i for i, v in enumerate(ref_samples) if abs(v) > 1e-4]
    if not nz:
        return LatencyMeasurement(LatencyStatus.MEASUREMENT_FAILED, None, 0.0, round(cap_peak, 4), "Empty reference impulse.")

    t_start, t_end = nz[0], nz[-1] + 1
    template = ref_samples[t_start:t_end]
    t_len = len(template)
    ref_norm = math.sqrt(sum(v * v for v in template))

    max_lag_samples = min(len(cap_samples) - t_end, int(ref_sample_rate * max_lag_ms / 1000.0))
    if max_lag_samples <= 0:
        return LatencyMeasurement(LatencyStatus.UNSYNCHRONIZED, None, 0.0, round(cap_peak, 4), "Capture buffer too short for lag search.")

    best_lag = 0
    best_corr = -1.0
    for lag in range(0, max_lag_samples):
        c_start = t_start + lag
        seg = cap_samples[c_start : c_start + t_len]
        seg_norm = math.sqrt(sum(v * v for v in seg))
        if seg_norm < 1e-9:
            continue
        corr = sum(template[j] * seg[j] for j in range(t_len)) / (ref_norm * seg_norm)
        if corr > best_corr:
            best_corr = corr
            best_lag = lag

    if best_corr < min_confidence:
        return LatencyMeasurement(
            LatencyStatus.LOW_CONFIDENCE, None, round(max(0.0, best_corr), 3), round(cap_peak, 4),
            f"Normalized correlation {best_corr:.3f} below threshold {min_confidence}.",
        )

    latency_ms = round((best_lag / ref_sample_rate) * 1000.0, 2)
    return LatencyMeasurement(
        LatencyStatus.SUCCESS, latency_ms, round(best_corr, 3), round(cap_peak, 4),
        "Acoustic impulse detected with high confidence.",
    )


def compute_latency_stats(condition: str, samples_ms: list[float]) -> LatencyStats:
    if not samples_ms:
        raise ValueError("At least one successful latency measurement is required.")
    ordered = sorted(samples_ms)
    n = len(ordered)
    p95_idx = min(n - 1, math.ceil(0.95 * n) - 1)
    var = statistics.pvariance(ordered) if n > 1 else 0.0
    return LatencyStats(
        condition=condition,
        count=n,
        min_ms=round(ordered[0], 2),
        median_ms=round(statistics.median(ordered), 2),
        p95_ms=round(ordered[p95_idx], 2),
        max_ms=round(ordered[-1], 2),
        std_dev_ms=round(math.sqrt(var), 3),
        variance_ms2=round(var, 3),
    )


def main() -> int:
    parser = argparse.ArgumentParser(description="HORUS V3 True Acoustic Audio Latency Analyzer.")
    sub = parser.add_subparsers(dest="cmd", required=True)
    p_gen = sub.add_parser("generate-ref", help="Generate reference impulse WAV.")
    p_gen.add_argument("--out", type=Path, default=Path("logs/reference_click.wav"))

    p_ana = sub.add_parser("analyze", help="Analyze external mic capture WAV against reference WAV.")
    p_ana.add_argument("--ref", type=Path, required=True)
    p_ana.add_argument("--cap", type=Path, required=True)
    p_ana.add_argument("--condition", choices=TEST_CONDITIONS, default="low_latency_off")

    args = parser.parse_args()
    if args.cmd == "generate-ref":
        out = save_wav_mono(args.out, generate_impulse_signal())
        print(f"Generated reference impulse WAV: {out}")
        return 0

    sr_ref, ref = load_wav_mono(args.ref)
    sr_cap, cap = load_wav_mono(args.cap)
    res = measure_acoustic_latency(ref, cap, sr_ref, sr_cap)
    print(json.dumps({**asdict(res), "status": res.status.value, "condition": args.condition}, indent=2))
    return 0 if res.status == LatencyStatus.SUCCESS else 1


if __name__ == "__main__":
    raise SystemExit(main())
