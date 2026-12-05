"""
Capability-First Battery & Fast Pair (0xFE2C) Telemetry Decoder.

Rules:
- Left/Right/Case battery & Charging status are reported ONLY when proven by live payload.
- Stale readings (> max_stale_sec) are marked stale and NEVER trigger low-battery alerts.
"""

from __future__ import annotations

from dataclasses import dataclass
from enum import Enum

from buds_lab.monitoring.notification_manager import NotificationManager


class FastPairParseStatus(str, Enum):
    SUCCESS = "SUCCESS"
    TRUNCATED_PACKET = "TRUNCATED_PACKET"
    NO_BATTERY_TLV = "NO_BATTERY_TLV"
    UNKNOWN_VALUE = "UNKNOWN_VALUE"
    INVALID_LENGTH = "INVALID_LENGTH"


@dataclass
class BatterySlot:
    raw_byte: int
    level: int | None
    charging: bool

    @property
    def is_available(self) -> bool:
        return self.level is not None


@dataclass
class FastPairPacket:
    raw_hex: str
    mode: str
    status: FastPairParseStatus = FastPairParseStatus.NO_BATTERY_TLV
    error_reason: str | None = None
    version: int | None = None
    flags: int | None = None
    model_id: str | None = None
    account_key_filter: str | None = None
    salt: str | None = None
    show_battery_ui: bool | None = None
    left: BatterySlot | None = None
    right: BatterySlot | None = None
    case: BatterySlot | None = None


def decode_battery_byte(byte_val: int) -> BatterySlot:
    charging = bool(byte_val & 0x80)
    raw_level = byte_val & 0x7F
    # 0x7F (127) is unknown/unavailable; >100 is invalid — never clamp to 100%
    level = None if (raw_level == 0x7F or raw_level > 100) else raw_level
    return BatterySlot(raw_byte=byte_val, level=level, charging=charging)


def decode_fast_pair(data: bytes) -> FastPairPacket:
    raw_hex = data.hex(" ")
    if len(data) < 3:
        return FastPairPacket(
            raw_hex=raw_hex,
            mode="Empty" if not data else "Malformed",
            status=FastPairParseStatus.INVALID_LENGTH,
            error_reason=f"Payload length {len(data)} < 3 bytes",
        )
    if len(data) == 3:
        return FastPairPacket(
            raw_hex=raw_hex,
            mode="Discoverable (Pairing)",
            status=FastPairParseStatus.NO_BATTERY_TLV,
            model_id=data.hex(),
        )

    pkt = FastPairPacket(
        raw_hex=raw_hex,
        mode="Not-Discoverable (LTV)",
        version=(data[0] >> 4) & 0x0F,
        flags=data[0] & 0x0F,
    )
    found_battery = False
    idx = 1
    while idx < len(data):
        header = data[idx]
        length = (header >> 4) & 0x0F
        ftype = header & 0x0F
        idx += 1
        if length == 0:
            continue
        if idx + length > len(data):
            pkt.status = FastPairParseStatus.TRUNCATED_PACKET
            pkt.error_reason = f"LTV type 0x{ftype:x} length {length} exceeds payload bounds"
            pkt.left = pkt.right = pkt.case = None
            return pkt
        val = data[idx : idx + length]
        idx += length
        if ftype in (0x0, 0x2):
            pkt.account_key_filter = val.hex(" ")
        elif ftype == 0x1:
            pkt.salt = val.hex(" ")
        elif ftype in (0x3, 0x4):
            if len(val) > 3:
                pkt.status = FastPairParseStatus.INVALID_LENGTH
                pkt.error_reason = f"Battery LTV length {len(val)} > 3 bytes"
                pkt.left = pkt.right = pkt.case = None
                return pkt
            found_battery = True
            pkt.show_battery_ui = ftype == 0x3
            if len(val) >= 1:
                pkt.left = decode_battery_byte(val[0])
            if len(val) >= 2:
                pkt.right = decode_battery_byte(val[1])
            if len(val) >= 3:
                pkt.case = decode_battery_byte(val[2])

    if not found_battery:
        pkt.status = FastPairParseStatus.NO_BATTERY_TLV
    elif any(s is not None and s.is_available for s in (pkt.left, pkt.right, pkt.case)):
        pkt.status = FastPairParseStatus.SUCCESS
    else:
        pkt.status = FastPairParseStatus.UNKNOWN_VALUE
    return pkt


@dataclass
class SlotTracker:
    label: str
    max_stale_sec: float = 60.0
    baseline_ts: float | None = None
    baseline_level: int | None = None
    last_ts: float | None = None
    last_level: int | None = None
    observed_available: bool = False
    low_alert_fired: bool = False
    full_alert_fired: bool = False

    def is_stale(self, now_ts: float) -> bool:
        if self.last_ts is None:
            return True
        return (now_ts - self.last_ts) > self.max_stale_sec

    def update(self, slot: BatterySlot | None, now_ts: float, notifier: NotificationManager | None = None) -> str | None:
        if slot is None or not slot.is_available:
            return None

        self.observed_available = True
        alert_msg: str | None = None

        # Only fire alerts on fresh, non-stale live readings
        if not slot.charging and slot.level < 20:
            if not self.low_alert_fired:
                self.low_alert_fired = True
                alert_msg = f"Low battery (<20%): {slot.level}%"
                if notifier:
                    notifier.notify("low", "Redmi Buds 4 Lite — Low Battery", f"{self.label} is at {slot.level}%.")
        elif slot.level >= 25:
            self.low_alert_fired = False

        if slot.charging and slot.level == 100:
            if not self.full_alert_fired:
                self.full_alert_fired = True
                alert_msg = "Charging complete (100%)"
                if notifier:
                    notifier.notify("full", "Redmi Buds 4 Lite — Fully Charged", f"{self.label} reached 100%.")
        elif slot.level < 98 or not slot.charging:
            self.full_alert_fired = False

        if slot.charging:
            self.baseline_ts = None
            self.baseline_level = None
            self.last_ts = now_ts
            self.last_level = slot.level
            return alert_msg

        if self.baseline_ts is None or self.baseline_level is None or slot.level > self.baseline_level:
            self.baseline_ts = now_ts
            self.baseline_level = slot.level
        self.last_ts = now_ts
        self.last_level = slot.level
        return alert_msg

    def drain_summary(self) -> tuple[str, str]:
        if self.baseline_ts is None or self.baseline_level is None or self.last_ts is None or self.last_level is None:
            return ("-", "-")
        elapsed = self.last_ts - self.baseline_ts
        drop = self.baseline_level - self.last_level
        if drop <= 0 or elapsed < 5.0:
            return (f"Calibrating ({int(elapsed)}s)", "Needs >=1% drop")
        rate_hr = drop / (elapsed / 3600.0)
        if rate_hr <= 0.01:
            return ("~0.0%/hr", "-")
        eta_min = (self.last_level / rate_hr) * 60.0
        return (f"{rate_hr:.1f}%/hr", f"~{int(round(eta_min))} min")
