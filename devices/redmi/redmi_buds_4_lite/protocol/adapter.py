"""
Redmi Buds 4 Lite (M2231E1) Isolated Device Adapter.

Strictly read-only:
- Parses passive Google Fast Pair (0xFE2C) battery telemetry.
- Never sends undocumented Xiaomi GATT writes or DFU commands.
"""

from __future__ import annotations

from buds_lab.core.device_sdk import BatterySnapshot, EarbudDeviceAdapter
from buds_lab.monitoring.battery_monitor import FastPairParseStatus, decode_fast_pair


class RedmiBuds4LiteAdapter(EarbudDeviceAdapter):
    def connect(self) -> bool:
        self.connected = True
        return True

    def disconnect(self) -> None:
        self.connected = False

    def parse_telemetry(self, payload: bytes, service_uuid: str | None = None) -> BatterySnapshot:
        pkt = decode_fast_pair(payload)
        if pkt.status != FastPairParseStatus.SUCCESS:
            return BatterySnapshot(
                freshness="UNAVAILABLE",
                confidence="None",
                source="FastPair-0xFE2C",
            )
        return BatterySnapshot(
            left_percent=pkt.left.level if pkt.left else None,
            right_percent=pkt.right.level if pkt.right else None,
            case_percent=pkt.case.level if pkt.case else None,
            left_charging=pkt.left.charging if pkt.left else False,
            right_charging=pkt.right.charging if pkt.right else False,
            case_charging=pkt.case.charging if pkt.case else False,
            freshness="FRESH",
            confidence="Observed",
            source="FastPair-0xFE2C",
        )


def create_adapter_class() -> type[EarbudDeviceAdapter]:
    return RedmiBuds4LiteAdapter
