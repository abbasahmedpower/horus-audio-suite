"""
Canonical Charging-Case & Earbud Battery Intelligence Model.

Rules:
- Left, Right, and Case components are tracked independently with per-component
  timestamp, source, monotonic time, freshness, and availability.
- Valid 0% is strictly distinct from None / UNKNOWN / UNAVAILABLE.
- Missing case data (e.g. Fast Pair 0x7F) is NEVER fabricated or inferred.
"""

from __future__ import annotations

from dataclasses import dataclass
from datetime import datetime, timezone
from enum import Enum

from buds_lab.monitoring.battery_monitor import FastPairParseStatus, decode_fast_pair


class BatteryComponent(str, Enum):
    LEFT_BUD = "LEFT_BUD"
    RIGHT_BUD = "RIGHT_BUD"
    CASE = "CASE"
    COMBINED = "COMBINED"
    UNKNOWN_COMPONENT = "UNKNOWN_COMPONENT"


class ChargingState(str, Enum):
    CHARGING = "CHARGING"
    NOT_CHARGING = "NOT_CHARGING"
    FULL = "FULL"
    UNKNOWN = "UNKNOWN"


class BatterySource(str, Enum):
    FAST_PAIR_ADV = "FAST_PAIR_ADV"
    FAST_PAIR_MESSAGE_STREAM = "FAST_PAIR_MESSAGE_STREAM"
    GATT_BAS = "GATT_BAS"
    VENDOR_PROTOCOL = "VENDOR_PROTOCOL"
    OS_METADATA = "OS_METADATA"
    USER_REPORTED = "USER_REPORTED"


class ComponentAvailability(str, Enum):
    AVAILABLE = "AVAILABLE"
    UNKNOWN = "UNKNOWN"
    UNAVAILABLE = "UNAVAILABLE"
    NOT_SUPPORTED = "NOT_SUPPORTED"
    NOT_TESTED = "NOT_TESTED"
    STALE = "STALE"
    PERMISSION_DENIED = "PERMISSION_DENIED"
    DISCONNECTED = "DISCONNECTED"
    ERROR = "ERROR"


@dataclass(frozen=True)
class CanonicalBatteryReading:
    device_session_id: str
    component: BatteryComponent
    level_percent: int | None
    charging_state: ChargingState
    source: BatterySource
    observed_at_utc: str
    monotonic_time: float
    freshness_ms: float
    confidence: str
    availability: ComponentAvailability
    limitations: str = ""


def parse_fast_pair_to_canonical(
    device_session_id: str,
    payload: bytes,
    monotonic_now: float,
    observed_utc: str | None = None,
) -> dict[BatteryComponent, CanonicalBatteryReading]:
    ts_utc = observed_utc or datetime.now(timezone.utc).isoformat()
    pkt = decode_fast_pair(payload)
    mapping = [
        (BatteryComponent.LEFT_BUD, pkt.left),
        (BatteryComponent.RIGHT_BUD, pkt.right),
        (BatteryComponent.CASE, pkt.case),
    ]
    out: dict[BatteryComponent, CanonicalBatteryReading] = {}
    for comp, slot in mapping:
        if pkt.status in (FastPairParseStatus.INVALID_LENGTH, FastPairParseStatus.TRUNCATED_PACKET):
            out[comp] = CanonicalBatteryReading(
                device_session_id=device_session_id,
                component=comp,
                level_percent=None,
                charging_state=ChargingState.UNKNOWN,
                source=BatterySource.FAST_PAIR_ADV,
                observed_at_utc=ts_utc,
                monotonic_time=monotonic_now,
                freshness_ms=0.0,
                confidence="None",
                availability=ComponentAvailability.ERROR,
                limitations=pkt.error_reason or pkt.status.value,
            )
        elif slot is None or slot.level is None:
            out[comp] = CanonicalBatteryReading(
                device_session_id=device_session_id,
                component=comp,
                level_percent=None,
                charging_state=ChargingState.UNKNOWN,
                source=BatterySource.FAST_PAIR_ADV,
                observed_at_utc=ts_utc,
                monotonic_time=monotonic_now,
                freshness_ms=0.0,
                confidence="None",
                availability=ComponentAvailability.UNAVAILABLE,
                limitations="Not exposed or 0x7F unavailable in 0xFE2C",
            )
        else:
            chg = ChargingState.FULL if slot.level == 100 and slot.charging else (
                ChargingState.CHARGING if slot.charging else ChargingState.NOT_CHARGING
            )
            out[comp] = CanonicalBatteryReading(
                device_session_id=device_session_id,
                component=comp,
                level_percent=slot.level,
                charging_state=chg,
                source=BatterySource.FAST_PAIR_ADV,
                observed_at_utc=ts_utc,
                monotonic_time=monotonic_now,
                freshness_ms=0.0,
                confidence="Observed",
                availability=ComponentAvailability.AVAILABLE,
            )
    return out


def parse_gatt_bas_level(
    device_session_id: str,
    component: BatteryComponent,
    raw_bytes: bytes,
    monotonic_now: float,
) -> CanonicalBatteryReading:
    ts_utc = datetime.now(timezone.utc).isoformat()
    if len(raw_bytes) != 1 or raw_bytes[0] > 100:
        return CanonicalBatteryReading(
            device_session_id=device_session_id,
            component=component,
            level_percent=None,
            charging_state=ChargingState.UNKNOWN,
            source=BatterySource.GATT_BAS,
            observed_at_utc=ts_utc,
            monotonic_time=monotonic_now,
            freshness_ms=0.0,
            confidence="None",
            availability=ComponentAvailability.ERROR,
            limitations="Invalid BAS 0x2A19 payload",
        )
    return CanonicalBatteryReading(
        device_session_id=device_session_id,
        component=component,
        level_percent=int(raw_bytes[0]),
        charging_state=ChargingState.UNKNOWN,
        source=BatterySource.GATT_BAS,
        observed_at_utc=ts_utc,
        monotonic_time=monotonic_now,
        freshness_ms=0.0,
        confidence="Observed",
        availability=ComponentAvailability.AVAILABLE,
    )


class LidEventState(str, Enum):
    OPEN_VERIFIED = "OPEN_VERIFIED"
    CLOSED_OR_SILENT = "CLOSED_OR_SILENT"
    UNKNOWN = "UNKNOWN"


def decode_fast_pair_lid_event(payload: bytes) -> tuple[LidEventState, BatterySource]:
    """Derive lid-open popup eligibility ONLY from documented Fast Pair LTV type 0x3 vs 0x4.

    - LTV type 0x3 (show_battery_ui=True) with at least one valid battery slot -> OPEN_VERIFIED.
    - LTV type 0x4 (show_battery_ui=False) with valid battery -> CLOSED_OR_SILENT.
    - All-0x7F / truncated / missing battery LTV -> UNKNOWN (never trigger popup).
    """
    pkt = decode_fast_pair(payload)
    if pkt.status != FastPairParseStatus.SUCCESS or pkt.show_battery_ui is None:
        return LidEventState.UNKNOWN, BatterySource.FAST_PAIR_ADV
    if pkt.show_battery_ui:
        return LidEventState.OPEN_VERIFIED, BatterySource.FAST_PAIR_ADV
    return LidEventState.CLOSED_OR_SILENT, BatterySource.FAST_PAIR_ADV


def evaluate_freshness(
    reading: CanonicalBatteryReading,
    monotonic_now: float,
    stale_threshold_ms: float = 180_000.0,
) -> CanonicalBatteryReading:
    age_ms = max(0.0, (monotonic_now - reading.monotonic_time) * 1000.0)
    avail = reading.availability
    if avail == ComponentAvailability.AVAILABLE and age_ms > stale_threshold_ms:
        avail = ComponentAvailability.STALE
    return CanonicalBatteryReading(
        device_session_id=reading.device_session_id,
        component=reading.component,
        level_percent=reading.level_percent,
        charging_state=reading.charging_state,
        source=reading.source,
        observed_at_utc=reading.observed_at_utc,
        monotonic_time=reading.monotonic_time,
        freshness_ms=age_ms,
        confidence=reading.confidence,
        availability=avail,
        limitations=reading.limitations,
    )
