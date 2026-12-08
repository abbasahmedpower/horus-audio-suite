"""Unit tests for the refactored HORUS Engineering Lab production modules."""
from __future__ import annotations

import math
import tempfile
import unittest
from pathlib import Path

from buds_lab.engineering_lab.adaptive_filter import AdaptiveEncConfig, CircularBufferAdaptiveEncFilter
from buds_lab.engineering_lab.ai_diagnostic import EvidenceLabel
from buds_lab.engineering_lab.audio_lab import anc_feasibility_verdict, estimate_loopback_latency_xcorr
from buds_lab.engineering_lab.cli import run_cli
from buds_lab.engineering_lab.fw_triage import stream_triage_firmware
from buds_lab.engineering_lab.hal_ble import decode_ble_battery_byte, inspect_gatt_inventory, redact_mac
from buds_lab.engineering_lab.rag_diagnostic import FaultSymptom, RepairKnowledgeBase, diagnose_with_rag


class EngineeringLabProductionIntegrationTests(unittest.TestCase):
    def test_circular_buffer_enc_filter_converges_and_enforces_minus_1_dbtp_ceiling(self) -> None:
        flt = CircularBufferAdaptiveEncFilter(AdaptiveEncConfig(filter_taps=32, mu=0.25))
        n = 512
        ref = [0.5 * math.sin(2.0 * math.pi * i / 16.0) for i in range(n)]
        mic = [0.8 * ref[i] for i in range(n)]
        out = flt.process_block(ref, mic)

        ceiling = 10.0 ** (-1.0 / 20.0)
        self.assertEqual(len(out), n)
        self.assertTrue(all(abs(x) <= ceiling + 1e-6 for x in out))
        # Residual error should drop substantially from start to end
        early_rms = math.sqrt(sum(x * x for x in out[:64]) / 64.0)
        late_rms = math.sqrt(sum(x * x for x in out[-64:]) / 64.0)
        self.assertLess(late_rms, early_rms * 0.5)

    def test_cross_correlation_loopback_latency_and_honest_anc_verdict(self) -> None:
        ref = [0.0] * 32 + [1.0, -0.8, 0.6, -0.4, 0.2] + [0.0] * 32
        delay_samples = 1200  # 25.0 ms at 48 kHz
        rec = [0.0] * delay_samples + ref

        res = estimate_loopback_latency_xcorr(ref, rec, sample_rate_hz=48_000)
        self.assertEqual(res.sample_offset, delay_samples)
        self.assertAlmostEqual(res.latency_ms, 25.0, places=2)
        self.assertGreater(res.peak_correlation, 0.99)
        self.assertFalse(res.hardware_anc_feasible)
        self.assertIn("ENC", res.verdict)

        _, ok_sub_ms = anc_feasibility_verdict(0.5)
        self.assertTrue(ok_sub_ms)

    def test_hal_ble_enforces_uuid_allowlist_mac_redaction_and_0x7f_sentinel(self) -> None:
        self.assertEqual(redact_mac("AA:BB:CC:11:22:FF"), "AA:BB:CC:**:**:FF")
        self.assertEqual(redact_mac("not-a-mac"), "REDACTED")
        self.assertIsNone(decode_ble_battery_byte(0x7F))
        self.assertIsNone(decode_ble_battery_byte(0xFF))
        self.assertEqual(decode_ble_battery_byte(85), 85)

        summary = inspect_gatt_inventory(
            "AA:BB:CC:11:22:FF",
            "Redmi Buds 4 Lite",
            [
                ("00002a19-0000-1000-8000-00805f9b34fb", ["read", "notify"]),
                ("0000ff99-0000-1000-8000-00805f9b34fb", ["write", "read"]),
            ],
        )
        self.assertEqual(summary.redacted_address, "AA:BB:CC:**:**:FF")
        self.assertTrue(summary.characteristics[0].allowed)
        self.assertTrue(summary.characteristics[0].read_permitted)
        self.assertFalse(summary.characteristics[1].allowed)
        self.assertFalse(summary.characteristics[1].read_permitted)

    def test_streaming_firmware_triage_computes_sha256_entropy_and_magics(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            fw = Path(tmp) / "sample_fw.bin"
            # Block 1: ELF magic + ASCII + zeros; Block 2: uniform high-entropy bytes
            hdr = b"\x7fELFHORUS_TEST_STRINGS_12345"
            block1 = hdr + (b"\x00" * (4096 - len(hdr)))
            block2 = bytes(range(256)) * 16
            fw.write_bytes(block1 + block2)

            report = stream_triage_firmware(fw, block_size=4096, read_chunk_size=1024)
            self.assertEqual(report.size_bytes, 8192)
            self.assertEqual(len(report.sha256), 64)
            self.assertIn("ELF", report.magic_hits)
            self.assertEqual(report.high_entropy_blocks, 1)
            self.assertEqual(report.low_entropy_blocks, 1)

    def test_rag_diagnostic_separates_observed_facts_from_ai_hypotheses(self) -> None:
        kb = RepairKnowledgeBase()
        out = diagnose_with_rag(
            FaultSymptom(source="touch", code="OBSERVED_TOUCH_CHATTER_BURST", severity="WARNING", raw_data={"bursts": 9}),
            kb=kb,
        )
        self.assertEqual(out.safety_gate_mode, "READ_ONLY")
        self.assertTrue(all(x.label == EvidenceLabel.OBSERVED_FACT for x in out.observed_facts))
        self.assertTrue(all(x.label == EvidenceLabel.AI_HYPOTHESIS for x in out.ai_hypotheses))
        self.assertGreaterEqual(out.confidence, 0.8)
        self.assertTrue(len(out.safe_user_actions) >= 1)

    def test_cli_subcommands_execute_cleanly(self) -> None:
        ble = run_cli(["ble-inspect", "--address", "11:22:33:44:55:66"])
        self.assertEqual(ble["redacted_address"], "11:22:33:**:**:66")

        lat = run_cli(["audio-latency", "--delay-samples", "960", "--sample-rate", "48000"])
        self.assertAlmostEqual(lat["latency_ms"], 20.0, places=2)

        enc = run_cli(["enc-filter", "--samples", "128"])
        self.assertEqual(enc["mode"], "SOFTWARE_MIC_ENC_NOT_HARDWARE_ANC")
        self.assertEqual(enc["processed_samples"], 128)

        rag = run_cli(["rag-diagnose", "--source", "audio", "--code", "DSP_LIMITER_ENGAGED"])
        self.assertEqual(rag["safety_gate_mode"], "READ_ONLY")
        self.assertEqual(rag["observed_facts"][0]["label"], "OBSERVED_FACT")
        self.assertEqual(rag["ai_hypotheses"][0]["label"], "AI_HYPOTHESIS")


if __name__ == "__main__":
    unittest.main()
