"""
MockVendor Mock Buds Pro Adapter (SIMULATED TEST DEVICE ONLY).
Proves new vendor/device packs register and parse custom payloads with ZERO Core edits.
"""

from __future__ import annotations

from buds_lab.core.device_sdk import BatterySnapshot, EarbudDeviceAdapter


class MockBudsProAdapter(EarbudDeviceAdapter):
    def connect(self) -> bool:
        self.connected = True
        return True

    def disconnect(self) -> None:
        self.connected = False

    def parse_telemetry(self, payload: bytes, service_uuid: str | None = None) -> BatterySnapshot:
        if len(payload) < 2:
            return BatterySnapshot(freshness="UNAVAILABLE", confidence="None", source="MockVendor-Simulated")
        left = payload[0] if payload[0] <= 100 else None
        right = payload[1] if payload[1] <= 100 else None
        return BatterySnapshot(
            left_percent=left,
            right_percent=right,
            freshness="FRESH" if (left is not None or right is not None) else "UNAVAILABLE",
            confidence="Simulated",
            source="MockVendor-Simulated",
        )


def create_adapter_class() -> type[EarbudDeviceAdapter]:
    return MockBudsProAdapter
