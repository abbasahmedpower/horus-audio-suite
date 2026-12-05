import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "scripts"))

from buds_lab.core.device_sdk import DeviceAdapterRegistry, SdkCapabilityState
from buds_lab.firmware.virtual_lab import (
    VirtualFaultType,
    VirtualFirmwareLab,
    VirtualFirmwareState,
)
from create_device_pack import create_device_pack


class TestDevicePacksAndVirtualFirmware(unittest.TestCase):
    def test_registry_discovers_redmi_and_mock_without_core_changes(self) -> None:
        devices_root = Path(__file__).resolve().parents[1] / "devices"
        reg = DeviceAdapterRegistry(allow_code_adapters=True)
        profiles = reg.discover_packs(devices_root)
        pack_ids = {p.pack_id for p in profiles}
        self.assertIn("redmi_buds_4_lite", pack_ids)
        self.assertIn("mock_buds_pro", pack_ids)

        redmi = reg.resolve_adapter("Redmi Buds 4 Lite")
        self.assertEqual(redmi.identity.model_number, "M2231E1")
        self.assertEqual(redmi.capability_state("passive_fast_pair_battery"), SdkCapabilityState.SUPPORTED)
        self.assertEqual(redmi.capability_state("native_touch_remapping"), SdkCapabilityState.UNKNOWN)
        self.assertEqual(redmi.capability_state("vendor_ota_update"), SdkCapabilityState.UNSUPPORTED)
        snap = redmi.parse_telemetry(bytes.fromhex("00 50 ca 1c 83 44 02 11 ad 34 46 50 7f"))
        self.assertEqual(snap.left_percent, 70)
        self.assertEqual(snap.right_percent, 80)
        self.assertIsNone(snap.case_percent)

        mock = reg.resolve_adapter("Mock Buds Pro")
        self.assertEqual(mock.identity.model_number, "MOCK-001")
        mock_snap = mock.parse_telemetry(bytes([90, 85]))
        self.assertEqual(mock_snap.left_percent, 90)
        self.assertEqual(mock_snap.right_percent, 85)
        self.assertEqual(mock_snap.confidence, "Simulated")

    def test_create_device_pack_generator_creates_valid_pack(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            pack_dir = create_device_pack(Path(tmp), "TestBrand", "Test Buds X", "TBX-100", custom_adapter=True)
            reg = DeviceAdapterRegistry()
            prof = reg.register_pack_dir(pack_dir)
            self.assertEqual(prof.pack_id, "test_buds_x")
            adapter = reg.resolve_adapter("Test Buds X")
            self.assertEqual(adapter.identity.model_number, "TBX-100")

    def test_virtual_firmware_lab_transitions_faults_and_read_only_guard(self) -> None:
        lab = VirtualFirmwareLab()
        self.assertFalse(lab.transition(VirtualFirmwareState.STREAMING_A2DP).accepted)
        self.assertTrue(lab.transition(VirtualFirmwareState.CONNECTED_IDLE).accepted)
        self.assertTrue(lab.transition(VirtualFirmwareState.STREAMING_A2DP).accepted)
        self.assertFalse(lab.validate_host_command("DFU_FLASH_NVRAM", is_read_only=False).accepted)
        self.assertTrue(lab.validate_host_command("READ_BATTERY_0xFE2C", is_read_only=True).accepted)

        lab.inject_fault(VirtualFaultType.RPA_ROTATION)
        self.assertEqual(lab.rpa_address, "AA:BB:CC:DD:EE:02")
        lab.inject_fault(VirtualFaultType.PACKET_LOSS)
        self.assertFalse(lab.transition(VirtualFirmwareState.LOW_LATENCY_GAMING).accepted)


if __name__ == "__main__":
    unittest.main()
