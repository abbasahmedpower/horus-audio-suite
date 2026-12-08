"""Production read-only BLE HAL with UUID allowlists, MAC redaction, and SafetyGate enforcement."""
from __future__ import annotations

import re
from dataclasses import dataclass, field
from typing import Iterable

from .safety_gate import OperationClass, OperationRequest, SafetyGate

ALLOWED_READONLY_UUIDS: frozenset[str] = frozenset(
    {
        "00001800-0000-1000-8000-00805f9b34fb",  # Generic Access
        "0000180a-0000-1000-8000-00805f9b34fb",  # Device Information Service
        "00002a29-0000-1000-8000-00805f9b34fb",  # Manufacturer Name
        "00002a26-0000-1000-8000-00805f9b34fb",  # Firmware Revision
        "0000180f-0000-1000-8000-00805f9b34fb",  # Battery Service
        "00002a19-0000-1000-8000-00805f9b34fb",  # Battery Level
        "0000fe2c-0000-1000-8000-00805f9b34fb",  # Google Fast Pair
    }
)

_MAC_RE = re.compile(r"^[0-9A-Fa-f]{2}([:-][0-9A-Fa-f]{2}){5}$")


def redact_mac(address: str) -> str:
    """Redacts middle octets of a Bluetooth MAC address to protect user privacy in logs/reports."""
    addr = address.strip()
    if not _MAC_RE.match(addr):
        return "REDACTED"
    sep = ":" if ":" in addr else "-"
    parts = addr.upper().split(sep)
    return sep.join([parts[0], parts[1], parts[2], "**", "**", parts[5]])


def is_uuid_allowlisted(uuid: str, allowlist: Iterable[str] = ALLOWED_READONLY_UUIDS) -> bool:
    norm = uuid.strip().lower()
    return norm in {u.lower() for u in allowlist}


def decode_ble_battery_byte(raw_byte: int | None) -> int | None:
    """Decodes BLE / Fast Pair battery byte; 0x7F or >100 returns None (Unavailable, never 0%)."""
    if raw_byte is None:
        return None
    level = int(raw_byte) & 0x7F
    if level == 0x7F or level > 100:
        return None
    return level


@dataclass(frozen=True)
class BleCharacteristicInspection:
    uuid: str
    allowed: bool
    properties: tuple[str, ...]
    read_permitted: bool


@dataclass(frozen=True)
class BleInspectionSummary:
    redacted_address: str
    device_name: str
    characteristics: list[BleCharacteristicInspection] = field(default_factory=list)
    policy_mode: str = "READ_ONLY_SAFETY_GATE"


def inspect_gatt_inventory(
    address: str,
    device_name: str,
    raw_characteristics: Iterable[tuple[str, Iterable[str]]],
    gate: SafetyGate | None = None,
) -> BleInspectionSummary:
    """Filters an observed GATT characteristic inventory through SafetyGate & the read-only UUID allowlist."""
    safety = gate or SafetyGate()
    decision = safety.evaluate(
        OperationRequest(
            operation_id="ble_gatt_inventory_readonly",
            operation_class=OperationClass.READ_ONLY,
            target_device=redact_mac(address),
            capability_evidence="Standard GATT UUID allowlist inspection",
        )
    )
    inspected: list[BleCharacteristicInspection] = []
    for uuid, props in raw_characteristics:
        norm_uuid = uuid.strip().lower()
        prop_tuple = tuple(sorted({p.strip().lower() for p in props}))
        allowed = is_uuid_allowlisted(norm_uuid)
        read_ok = bool(decision.allowed and allowed and ("read" in prop_tuple or "notify" in prop_tuple))
        inspected.append(
            BleCharacteristicInspection(
                uuid=norm_uuid,
                allowed=allowed,
                properties=prop_tuple,
                read_permitted=read_ok,
            )
        )
    return BleInspectionSummary(
        redacted_address=redact_mac(address),
        device_name=device_name.strip() or "Unknown Bluetooth Device",
        characteristics=inspected,
    )
