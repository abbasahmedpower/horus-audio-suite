"""
Phase 5: Acoustic Audio Latency Analyzer for Redmi Buds 4 Lite.

Why external microphone capture?
Software loopback alone misses Bluetooth encoding, wireless transport, and earbud
internal buffer/DAC latency. This module generates an impulse/click reference WAV,
correlates external microphone recordings against the reference signal, and reports
Median, P95, Minimum, Maximum, and Variance across repeated trials for:
  1. low_latency_off
  2. low_latency_on
  3. windows_optimized
  4. fedora_pipewire_optimized
"""

from __future__ import annotations

import argparse
import json
import math
import statistics
import struct
import wave
from dataclasses import asdict, dataclass
from pathlib import Path

TEST_CONDITIONS = (
    "low_latency_off",
    "low_latency_on",
    "windows_optimized",
    "fedora_pipewire_optimized",
)


@dataclass
class LatencyStats:
    condition: str
    count: int
    min_ms: float
    median_ms: float
    p95_ms: float
    max_ms: float
    variance_ms2: float


def generate_impulse_signal(
    sample_rate: int = 48000,
    duration_sec: float = 1.0,
    click_offset_sec: float = 0.1,
    click_ms: float = 3.0,
    freq_hz: float = 2000.0,
) -> list[float]:
    """Generate a windowed sine-burst click impulse for acoustic cross-correlation."""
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
        pcm = bytearray()
        for s in samples:
            clamped = max(-1.0, min(1.0, s))
            pcm.extend(struct.pack("<h", int(clamped * 32767)))
        wf.writeframes(bytes(pcm))
    return path


def load_wav_mono(path: Path) -> tuple[int, list[float]]:
    with wave.open(str(path), "rb") as wf:
        sr = wf.getframerate()
        channels = wf.getnchannels()
        width = wf.getsampwidth()
        raw = wf.readframes(wf.getnframes())
    if width != 2:
        raise ValueError(f"Only 16-bit PCM WAV supported (got {width * 8}-bit).")
    total_ints = len(raw) // 2
    ints = struct.unpack(f"<{total_ints}h", raw)
    if channels == 1:
        return sr, [v / 32768.0 for v in ints]
    # Downmix multi-channel to mono
    mono = []
    for i in range(0, len(ints), channels):
        mono.append(sum(ints[i : i + channels]) / (channels * 32768.0))
    return sr, mono


def measure_offset_ms(
    ref_samples: list[float],
    cap_samples: list[float],
    sample_rate: int = 48000,
    max_lag_ms: float = 600.0,
) -> float:
    """
    Find acoustic lag (in milliseconds) where `cap_samples` best correlates with `ref_samples`.
    Uses active-template cross-correlation over the non-zero impulse window for speed.
    """
    # Extract active impulse window from ref_samples
    nz = [i for i, v in enumerate(ref_samples) if abs(v) > 1e-4]
    if not nz:
        raise ValueError("Reference signal contains no impulse.")
    t_start, t_end = nz[0], nz[-1] + 1
    template = ref_samples[t_start:t_end]
    t_len = len(template)

    max_lag_samples = min(len(cap_samples) - t_end, int(sample_rate * max_lag_ms / 1000.0))
    best_lag = 0
    best_corr = -1e18

    for lag in range(0, max(1, max_lag_samples)):
        c_start = t_start + lag
        if c_start + t_len > len(cap_samples):
            break
        corr = sum(template[j] * cap_samples[c_start + j] for j in range(t_len))
        if corr > best_corr:
            best_corr = corr
            best_lag = lag

    return round((best_lag / sample_rate) * 1000.0, 2)


def compute_latency_stats(condition: str, samples_ms: list[float]) -> LatencyStats:
    if not samples_ms:
        raise ValueError("At least one latency measurement is required.")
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
        variance_ms2=round(var, 3),
    )


def main() -> int:
    parser = argparse.ArgumentParser(description="Acoustic Audio Latency Analyzer (External Mic Correlation).")
    sub = parser.add_subparsers(dest="cmd", required=True)

    p_gen = sub.add_parser("generate-ref", help="Generate reference click WAV for playback.")
    p_gen.add_argument("--out", type=Path, default=Path("logs/reference_click.wav"))

    p_ana = sub.add_parser("analyze", help="Measure latency between reference WAV and captured mic WAV.")
    p_ana.add_argument("--ref", type=Path, required=True)
    p_ana.add_argument("--cap", type=Path, required=True)
    p_ana.add_argument("--condition", choices=TEST_CONDITIONS, default="low_latency_off")

    args = parser.parse_args()
    if args.cmd == "generate-ref":
        sig = generate_impulse_signal()
        out = save_wav_mono(args.out, sig)
        print(f"Generated reference impulse WAV: {out}")
        return 0

    sr_ref, ref = load_wav_mono(args.ref)
    sr_cap, cap = load_wav_mono(args.cap)
    if sr_ref != sr_cap:
        raise ValueError(f"Sample rate mismatch: ref={sr_ref}, cap={sr_cap}")
    lag_ms = measure_offset_ms(ref, cap, sample_rate=sr_ref)
    stats = compute_latency_stats(args.condition, [lag_ms])
    print(json.dumps(asdict(stats), indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
