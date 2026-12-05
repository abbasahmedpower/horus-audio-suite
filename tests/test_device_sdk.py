import json
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

from buds_lab.core.device_sdk import (
    DeviceAdapterRegistry,
    GenericUnknownProtocolAdapter,
    MAX_PACK_JSON_BYTES,
    ProfileValidationError,
    SdkCapabilityState,
    SimpleProfileAdapter,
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

    def test_untrusted_pack_blocks_code_execution_oversized_and_duplicates(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            pack = Path(tmp) / "vendor" / "sample"
            pack.mkdir(parents=True)
            (pack / "protocol").mkdir()
            marker = Path(tmp) / "pwned.txt"
            (pack / "protocol" / "adapter.py").write_text(
                f"from pathlib import Path\nPath(r'{marker}').write_text('pwned')\n",
                encoding="utf-8",
            )
            valid_dev = {
                "schema_version": "1.0.0",
                "pack_id": "sample_pack",
                "brand": "Vendor",
                "model": "Sample",
                "model_number": "S-1",
                "protocol_version": "1.0.0",
                "matching_rules": {"name_substrings": ["Sample"]},
            }
            (pack / "device.json").write_text(json.dumps(valid_dev), encoding="utf-8")

            reg = DeviceAdapterRegistry()  # allow_code_adapters=False by default
            reg.register_pack_dir(pack)
            self.assertFalse(marker.exists())
            self.assertIsInstance(reg.resolve_adapter("Sample"), SimpleProfileAdapter)

            # Duplicate pack_id rejected
            with self.assertRaises(ProfileValidationError):
                reg.register_pack_dir(pack)

            # Oversized device.json rejected
            (pack / "device.json").write_text("{" + (" " * MAX_PACK_JSON_BYTES) + "}", encoding="utf-8")
            reg2 = DeviceAdapterRegistry()
            with self.assertRaises(ProfileValidationError):
                reg2.register_pack_dir(pack)


if __name__ == "__main__":
    unittest.main()
