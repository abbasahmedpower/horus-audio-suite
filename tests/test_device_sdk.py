import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

from buds_lab.core.device_sdk import (
    DeviceAdapterRegistry,
    GenericUnknownProtocolAdapter,
    ProfileValidationError,
    SdkCapabilityState,
    validate_device_profile,
)


class TestDeviceSdk(unittest.TestCase):
    def test_profile_validation_rejects_missing_fields_and_bad_state(self) -> None:
        with self.assertRaises(ProfileValidationError):
            validate_device_profile({"schema_version": "1.0.0"})

        with self.assertRaises(ProfileValidationError):
            validate_device_profile(
                {
                    "schema_version": "1.0.0",
                    "pack_id": "bad",
                    "brand": "X",
                    "model": "Y",
                    "model_number": "Z",
                    "protocol_version": "1.0",
                    "matching_rules": {},
                },
                {"capabilities": {"battery": {"state": "TOTALLY_FAKE"}}},
            )

    def test_unknown_device_falls_back_to_generic_unknown_adapter(self) -> None:
        reg = DeviceAdapterRegistry()
        adapter = reg.resolve_adapter("Unrecognized Headset 99")
        self.assertIsInstance(adapter, GenericUnknownProtocolAdapter)
        self.assertEqual(adapter.capability_state("battery_telemetry"), SdkCapabilityState.UNKNOWN)
        self.assertEqual(adapter.parse_telemetry(b"\x01\x02").freshness, "UNAVAILABLE")


if __name__ == "__main__":
    unittest.main()
