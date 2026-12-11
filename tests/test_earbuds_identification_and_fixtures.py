"""Fixture-based tests for earbuds identification, capability packs, case/lid telemetry, and SafetyGate."""

from __future__ import annotations

import json
import unittest
from pathlib import Path

from buds_lab.core.device_detector import identify_earbuds_pipeline, lookup_oui_vendor
from buds_lab.core.device_sdk import CapabilityAccessMode, DeviceAdapterRegistry
from buds_lab.engineering_lab.safety_gate import OperationClass, OperationRequest, SafetyGate
from buds_lab.monitoring.battery_monitor import FastPairParseStatus, decode_fast_pair
from buds_lab.monitoring.case_battery import (
    BatteryComponent,
    BatterySource,
    ComponentAvailability,
    LidEventState,
    decode_fast_pair_lid_event,
    parse_fast_pair_to_canonical,
    parse_gatt_bas_level,
)

REPO_ROOT = Path(__file__).resolve().parent.parent
FIXTURE_PATH = REPO_ROOT / "tests" / "fixtures" / "ble_earbuds_captures.json"
CATALOG_PATH = REPO_ROOT / "android" / "HorusAudioCompanion" / "app" / "src" / "main" / "assets" / "earbuds_catalog.json"
DEVICES_ROOT = REPO_ROOT / "devices"


class TestEarbudsIdentificationAndFixtures(unittest.TestCase):
    def setUp(self) -> None:
        self.captures = json.loads(FIXTURE_PATH.read_text(encoding="utf-8"))["captures"]
        self.catalog = json.loads(CATALOG_PATH.read_text(encoding="utf-8"))["entries"]

    def test_all_ble_fixture_captures_decode_truthfully(self) -> None:
        for cap in self.captures:
            raw = bytes.fromhex(cap["raw_hex"])
            exp = cap["expected"]
            if cap["telemetry_source"] == "FAST_PAIR_ADVERTISEMENT":
                pkt = decode_fast_pair(raw)
                self.assertEqual(pkt.status.value, exp["status"], msg=cap["id"])
                self.assertEqual(pkt.left.level if pkt.left else None, exp["left_percent"], msg=cap["id"])
                self.assertEqual(pkt.right.level if pkt.right else None, exp["right_percent"], msg=cap["id"])
                self.assertEqual(pkt.case.level if pkt.case else None, exp["case_percent"], msg=cap["id"])
                self.assertEqual(pkt.show_battery_ui, exp["show_battery_ui"], msg=cap["id"])

                lid_state, lid_source = decode_fast_pair_lid_event(raw)
                self.assertEqual(lid_state.value, exp["lid_event"], msg=cap["id"])
                self.assertEqual(lid_source, BatterySource.FAST_PAIR_ADV)

                canonical = parse_fast_pair_to_canonical(cap["id"], raw, monotonic_now=100.0)
                if exp["case_percent"] is None and exp["status"] == "SUCCESS":
                    self.assertIsNone(canonical[BatteryComponent.CASE].level_percent)
                    self.assertEqual(canonical[BatteryComponent.CASE].availability, ComponentAvailability.UNAVAILABLE)
            elif cap["telemetry_source"] == "GATT_STANDARD_BAS":
                bas = parse_gatt_bas_level(cap["id"], BatteryComponent.COMBINED, raw, monotonic_now=100.0)
                self.assertEqual(bas.level_percent, exp["combined_percent"])
                self.assertEqual(bas.source, BatterySource.GATT_BAS)
                self.assertEqual(bas.availability.value, exp["availability"])

    def test_four_stage_identification_pipeline_and_oui_heuristics(self) -> None:
        # Stage 1: Fast Pair 24-bit Model ID -> exact catalog match (0.98)
        r1 = identify_earbuds_pipeline(self.catalog, fast_pair_model_id_hex="08c750")
        self.assertTrue(r1.is_catalog_match)
        self.assertEqual(r1.model_id, "M2231E1")
        self.assertEqual(r1.stage, "FAST_PAIR_MODEL_ID")
        self.assertGreaterEqual(r1.confidence_score, 0.95)

        # Stage 2: Exact Bluetooth name + vendor ID -> catalog match (0.90)
        r2 = identify_earbuds_pipeline(self.catalog, bt_name="Redmi Buds 4 Lite", manufacturer_ids=(0x038F,))
        self.assertTrue(r2.is_catalog_match)
        self.assertEqual(r2.stage, "CATALOG_EXACT_NAME")
        self.assertAlmostEqual(r2.confidence_score, 0.90)

        # Stage 3: OUI heuristic fallback (never fabricates model_id or catalog match)
        self.assertEqual(lookup_oui_vendor("28:6C:07:11:22:33"), "Xiaomi")
        r3 = identify_earbuds_pipeline(self.catalog, bt_name="Buds Unlisted", mac_address="28:6C:07:11:22:33")
        self.assertFalse(r3.is_catalog_match)
        self.assertIsNone(r3.model_id)
        self.assertEqual(r3.brand, "Xiaomi")
        self.assertEqual(r3.stage, "NAME_OR_OUI_HEURISTIC")
        self.assertAlmostEqual(r3.confidence_score, 0.55)

        # Stage 4: Unknown fallback
        r4 = identify_earbuds_pipeline(self.catalog, bt_name="Mystery Audio", mac_address="02:AA:BB:CC:DD:EE")
        self.assertFalse(r4.is_catalog_match)
        self.assertIsNone(r4.model_id)
        self.assertEqual(r4.stage, "UNKNOWN_FALLBACK")
        self.assertEqual(r4.source, "UNKNOWN")

    def test_device_pack_capability_registry_access_modes_and_evidence_files(self) -> None:
        reg = DeviceAdapterRegistry(allow_code_adapters=False)
        profiles = reg.discover_packs(DEVICES_ROOT)
        redmi = next(p for p in profiles if p.pack_id == "redmi_buds_4_lite")

        self.assertEqual(redmi.capabilities["passive_fast_pair_battery"].access_mode, CapabilityAccessMode.READABLE)
        self.assertEqual(redmi.capabilities["gatt_battery_service_0x180f"].access_mode, CapabilityAccessMode.UNSUPPORTED)
        self.assertEqual(redmi.capabilities["charge_cycle_count"].access_mode, CapabilityAccessMode.UNSUPPORTED)
        self.assertEqual(redmi.capabilities["native_touch_remapping"].access_mode, CapabilityAccessMode.UNKNOWN)
        self.assertEqual(redmi.capabilities["vendor_ota_update"].access_mode, CapabilityAccessMode.UNSUPPORTED)

        # Verify every referenced evidence file exists in the repository
        for cap_name, entry in redmi.capabilities.items():
            if entry.evidence.evidence_file:
                self.assertTrue(
                    (REPO_ROOT / entry.evidence.evidence_file).exists(),
                    msg=f"Missing evidence file for {cap_name}: {entry.evidence.evidence_file}",
                )

    def test_safety_gate_enforces_dry_run_confirmation_and_blocks_firmware_flash(self) -> None:
        gate = SafetyGate()

        # Read-only always allowed
        ro = gate.evaluate(OperationRequest("read_bas", OperationClass.READ_ONLY, "M2231E1", "gatt_dump.txt"))
        self.assertTrue(ro.allowed)

        # Non-dry-run reversible write without human confirmation token MUST be blocked
        no_token = gate.evaluate(
            OperationRequest(
                "cfg_write",
                OperationClass.REVERSIBLE_CONFIGURATION,
                "M2231E1",
                "verified_doc",
                has_verified_backup=True,
                explicit_human_approval_token=None,
                dry_run=False,
            )
        )
        self.assertFalse(no_token.allowed)

        # Dry-run reversible write allowed for preview
        dry = gate.evaluate(
            OperationRequest(
                "cfg_preview",
                OperationClass.REVERSIBLE_CONFIGURATION,
                "M2231E1",
                "verified_doc",
                dry_run=True,
            )
        )
        self.assertTrue(dry.allowed)

        # Firmware flashing ALWAYS blocked
        flash = gate.evaluate(
            OperationRequest(
                "ota_flash",
                OperationClass.DESTRUCTIVE_OR_FIRMWARE_WRITE,
                "M2231E1",
                "none",
                has_verified_backup=True,
                explicit_human_approval_token="USER_OK",
                dry_run=False,
            )
        )
        self.assertFalse(flash.allowed)


if __name__ == "__main__":
    unittest.main()
