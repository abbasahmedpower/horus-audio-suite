"""
HORUS Device Pack Generator (`create-device-pack`).

Generates a validated Device Pack under devices/<vendor>/<pack_id>/
without modifying any file inside src/buds_lab/core/.
"""

from __future__ import annotations

import argparse
import json
import re
from pathlib import Path

PROJECT_ROOT = Path(__file__).resolve().parents[1]


def _slug(text: str) -> str:
    return re.sub(r"[^a-z0-9]+", "_", text.strip().lower()).strip("_")


def create_device_pack(
    devices_root: Path,
    brand: str,
    model: str,
    model_number: str,
    custom_adapter: bool = False,
) -> Path:
    vendor_slug = _slug(brand)
    pack_id = _slug(model)
    pack_dir = devices_root / vendor_slug / pack_id
    pack_dir.mkdir(parents=True, exist_ok=True)
    (pack_dir / "fixtures").mkdir(exist_ok=True)
    (pack_dir / "tests").mkdir(exist_ok=True)

    device_json = {
        "schema_version": "1.0.0",
        "pack_id": pack_id,
        "brand": brand,
        "model": model,
        "model_number": model_number,
        "protocol_version": "1.0.0",
        "matching_rules": {
            "name_substrings": [model, model_number],
            "service_uuids": [],
            "manufacturer_ids": [],
        },
        "audio_defaults": {
            "recommended_dsp_preset": "OPEN_FIT_BALANCED",
        },
    }
    caps_json = {
        "schema_version": "1.0.0",
        "pack_id": pack_id,
        "capabilities": {
            "passive_fast_pair_battery": {"state": "NOT_TESTED", "evidence": {"evidence_source": "none"}},
            "native_touch_remapping": {"state": "UNKNOWN", "evidence": {"evidence_source": "none"}},
            "vendor_ota_update": {"state": "UNKNOWN", "evidence": {"evidence_source": "none"}},
        },
    }
    (pack_dir / "device.json").write_text(json.dumps(device_json, indent=2) + "\n", encoding="utf-8")
    (pack_dir / "capabilities.json").write_text(json.dumps(caps_json, indent=2) + "\n", encoding="utf-8")
    (pack_dir / "fixtures" / "sample_telemetry.json").write_text(
        json.dumps({"note": "Add sanitized captures here", "samples": []}, indent=2) + "\n",
        encoding="utf-8",
    )
    (pack_dir / "tests" / "test_pack.py").write_text(
        "import unittest\nfrom pathlib import Path\nfrom buds_lab.core.device_sdk import DeviceAdapterRegistry\n\n"
        "class TestGeneratedPack(unittest.TestCase):\n"
        "    def test_pack_registers(self) -> None:\n"
        "        reg = DeviceAdapterRegistry()\n"
        "        prof = reg.register_pack_dir(Path(__file__).resolve().parents[1])\n"
        f"        self.assertEqual(prof.pack_id, '{pack_id}')\n",
        encoding="utf-8",
    )

    if custom_adapter:
        (pack_dir / "protocol").mkdir(exist_ok=True)
        (pack_dir / "protocol" / "adapter.py").write_text(
            "from __future__ import annotations\n"
            "from buds_lab.core.device_sdk import BatterySnapshot, EarbudDeviceAdapter\n\n"
            "class CustomVendorAdapter(EarbudDeviceAdapter):\n"
            "    def connect(self) -> bool:\n"
            "        self.connected = True\n"
            "        return True\n"
            "    def disconnect(self) -> None:\n"
            "        self.connected = False\n"
            "    def parse_telemetry(self, payload: bytes, service_uuid: str | None = None) -> BatterySnapshot:\n"
            "        return BatterySnapshot(freshness='UNAVAILABLE', confidence='None', source='CustomAdapter')\n\n"
            "def create_adapter_class() -> type[EarbudDeviceAdapter]:\n"
            "    return CustomVendorAdapter\n",
            encoding="utf-8",
        )

    return pack_dir


def main() -> None:
    parser = argparse.ArgumentParser(description="HORUS create-device-pack generator")
    parser.add_argument("--vendor", required=True)
    parser.add_argument("--model", required=True)
    parser.add_argument("--model-number", required=True)
    parser.add_argument("--custom-adapter", action="store_true")
    parser.add_argument("--devices-root", default=str(PROJECT_ROOT / "devices"))
    args = parser.parse_args()
    out = create_device_pack(Path(args.devices_root), args.vendor, args.model, args.model_number, args.custom_adapter)
    print(f"Created device pack at: {out}")


if __name__ == "__main__":
    main()
