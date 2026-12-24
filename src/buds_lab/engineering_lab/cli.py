"""HORUS Engineering Lab unified CLI (strictly read-only by default behind SafetyGate)."""
from __future__ import annotations

import argparse
import json
from dataclasses import asdict
from typing import Sequence

from .adaptive_filter import AdaptiveEncConfig, CircularBufferAdaptiveEncFilter
from .audio_lab import estimate_loopback_latency_xcorr
from .fw_triage import stream_triage_firmware
from .hal_ble import inspect_gatt_inventory
from .rag_diagnostic import FaultSymptom, diagnose_with_rag
from ..sentry_init import init_sentry


def run_cli(argv: Sequence[str] | None = None) -> dict:
    parser = argparse.ArgumentParser(prog="horus-lab", description="HORUS Engineering Lab Read-Only Diagnostics CLI")
    sub = parser.add_subparsers(dest="command", required=True)

    fw_p = sub.add_parser("fw-triage", help="Streaming SHA-256 & Shannon entropy firmware triage")
    fw_p.add_argument("path", help="Path to local firmware binary")

    ble_p = sub.add_parser("ble-inspect", help="Inspect GATT UUID inventory through read-only SafetyGate")
    ble_p.add_argument("--address", default="AA:BB:CC:DD:EE:FF")
    ble_p.add_argument("--name", default="Redmi Buds 4 Lite")

    lat_p = sub.add_parser("audio-latency", help="Run synthetic cross-correlation loopback latency self-test")
    lat_p.add_argument("--delay-samples", type=int, default=480)
    lat_p.add_argument("--sample-rate", type=int, default=48_000)

    enc_p = sub.add_parser("enc-filter", help="Run zero-alloc circular-buffer ENC filter self-test")
    enc_p.add_argument("--samples", type=int, default=256)

    rag_p = sub.add_parser("rag-diagnose", help="Diagnose symptom with OBSERVED_FACT vs AI_HYPOTHESIS separation")
    rag_p.add_argument("--source", default="touch")
    rag_p.add_argument("--code", default="OBSERVED_TOUCH_CHATTER_BURST")
    rag_p.add_argument("--severity", default="WARNING")

    args = parser.parse_args(list(argv) if argv is not None else None)

    if args.command == "fw-triage":
        return asdict(stream_triage_firmware(args.path))

    if args.command == "ble-inspect":
        sample_chars = [
            ("00002a19-0000-1000-8000-00805f9b34fb", ["read", "notify"]),
            ("00002a26-0000-1000-8000-00805f9b34fb", ["read"]),
            ("0000ffff-0000-1000-8000-00805f9b34fb", ["write"]),
        ]
        return asdict(inspect_gatt_inventory(args.address, args.name, sample_chars))

    if args.command == "audio-latency":
        ref = [0.0] * 64 + [0.8, -0.6, 0.4, -0.2] + [0.0] * 64
        delay = max(0, args.delay_samples)
        rec = [0.0] * delay + ref
        return asdict(estimate_loopback_latency_xcorr(ref, rec, sample_rate_hz=args.sample_rate))

    if args.command == "enc-filter":
        flt = CircularBufferAdaptiveEncFilter(AdaptiveEncConfig())
        n = max(16, args.samples)
        ref = [0.25 if i % 2 == 0 else -0.25 for i in range(n)]
        mic = [0.30 if i % 2 == 0 else -0.30 for i in range(n)]
        cleaned = flt.process_block(ref, mic)
        return {
            "mode": flt.cfg.mode_label,
            "processed_samples": len(cleaned),
            "limited_samples": flt.limited_samples,
            "max_abs_output": round(max(abs(x) for x in cleaned), 5),
        }

    if args.command == "rag-diagnose":
        out = diagnose_with_rag(FaultSymptom(source=args.source, code=args.code, severity=args.severity))
        return {
            "safety_gate_mode": out.safety_gate_mode,
            "observed_facts": [{"label": x.label.value, "reference": x.reference, "statement": x.statement} for x in out.observed_facts],
            "ai_hypotheses": [{"label": x.label.value, "reference": x.reference, "statement": x.statement} for x in out.ai_hypotheses],
            "safe_user_actions": out.safe_user_actions,
            "confidence": out.confidence,
        }

    return {"status": "unknown_command"}


def main() -> None:
    init_sentry()
    print(json.dumps(run_cli(), indent=2, ensure_ascii=False))


if __name__ == "__main__":
    main()
