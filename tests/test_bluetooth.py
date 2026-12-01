import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

from buds_lab.core.bluetooth_scanner import SAFETY_MODE as SCAN_SAFETY
from buds_lab.core.device_detector import is_target_device
from buds_lab.core.device_registry import DeviceRegistry
from buds_lab.core.gatt_reader import SAFETY_MODE as GATT_SAFETY
from buds_lab.monitoring.battery_monitor import SlotTracker, decode_battery_byte, decode_fast_pair
from buds_lab.platforms.linux.pipewire_audit import extract_negotiated_codec, parse_wireplumber_version
from buds_lab.platforms.linux.wireplumber import render_wp05_conf


class TestBluetoothAndMonitoring(unittest.TestCase):
    def test_readonly_safety_modes(self) -> None:
        self.assertEqual(SCAN_SAFETY, "READ_ONLY_PASSIVE_SCAN")
        self.assertEqual(GATT_SAFETY, "READ_ONLY_GATT")

    def test_device_detector_tracks_rpa(self) -> None:
        known: set[str] = set()
        self.assertTrue(is_target_device("Redmi Buds 4 Lite", "AA:BB:CC:DD:EE:FF", known))
        self.assertTrue(is_target_device(None, "AA:BB:CC:DD:EE:FF", known))
        self.assertFalse(is_target_device("Other Device", "11:22:33:44:55:66", known))

    def test_decode_fast_pair_and_unavailable_case(self) -> None:
        # Real packet from Redmi Buds 4 Lite: L=70% (0x46), R=80% (0x50), Case=N/A (0x7f)
        raw = bytes.fromhex("00 50 ca 1c 83 44 02 11 ad 34 46 50 7f")
        pkt = decode_fast_pair(raw)
        self.assertEqual(pkt.left.level, 70)
        self.assertFalse(pkt.left.charging)
        self.assertEqual(pkt.right.level, 80)
        self.assertIsNone(pkt.case.level)
        self.assertFalse(pkt.case.is_available)

    def test_stale_or_unavailable_never_alerts(self) -> None:
        tracker = SlotTracker("Left Earbud", max_stale_sec=10.0)
        unavailable = decode_battery_byte(0x7F)
        self.assertIsNone(tracker.update(unavailable, 100.0))
        self.assertFalse(tracker.observed_available)
        self.assertTrue(tracker.is_stale(100.0))

        # Valid 15% reading triggers alert once, not repeatedly
        low = decode_battery_byte(15)
        msg1 = tracker.update(low, 105.0)
        msg2 = tracker.update(low, 106.0)
        self.assertIsNotNone(msg1)
        self.assertIsNone(msg2)
        self.assertFalse(tracker.is_stale(110.0))
        self.assertTrue(tracker.is_stale(125.0))

    def test_pipewire_and_wireplumber_helpers(self) -> None:
        self.assertEqual(parse_wireplumber_version("wireplumber 0.5.19"), (0, 5, 19))
        cards_out = 'Properties:\n  api.bluez5.codec = "sbc"\n'
        self.assertEqual(extract_negotiated_codec(cards_out), "sbc")
        conf = render_wp05_conf(True)
        self.assertIn("monitor.bluez.properties", conf)
        self.assertIn("bluez5.enable-sbc-xq = true", conf)

    def test_device_registry_isolates_multiple_devices(self) -> None:
        reg = DeviceRegistry()
        d1 = reg.resolve_or_create("11:22:33:44:55:66", "Redmi Buds 4 Lite")
        d2 = reg.resolve_or_create("AA:BB:CC:DD:EE:FF", "Other Headset")
        d1.left_tracker.update(decode_battery_byte(70), 100.0)
        d2.left_tracker.update(decode_battery_byte(20), 100.0)
        self.assertEqual(d1.left_tracker.last_level, 70)
        self.assertEqual(d2.left_tracker.last_level, 20)
        # RPA rotation for d1
        d1_rotated = reg.resolve_or_create("77:88:99:AA:BB:CC", "Redmi Buds 4 Lite")
        self.assertIs(d1, d1_rotated)
        self.assertEqual(d1.reconnection_count, 1)


if __name__ == "__main__":
    unittest.main()
