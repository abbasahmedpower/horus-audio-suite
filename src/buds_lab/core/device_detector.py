"""
Device detection and capability discovery for Redmi Buds 4 Lite.

Core Principle:
- Never assume a capability (e.g., Case battery, charging state, or SBC-XQ) is supported
  until observed in live telemetry or OS diagnostics.
- BLE RSSI reflects BLE advertising signal only, not Bluetooth Classic A2DP audio link quality.
"""

from __future__ import annotations

from dataclasses import dataclass, field

DEFAULT_TARGET_NAME = "Redmi Buds 4 Lite"
FAST_PAIR_SERVICE_UUID = "0000fe2c-0000-1000-8000-00805f9b34fb"

# Documented Xiaomi hardware behavior for Redmi Buds 4 Lite
HARDWARE_SPECS = {
    "model": "Redmi Buds 4 Lite",
    "driver_mm": 12,
    "documented_profiles": ("A2DP", "AVRCP", "HFP"),
    "low_latency_activation": "Press and hold touch areas on BOTH earbuds simultaneously for 1.5s.",
    "low_latency_deactivation": "Place both earbuds in the charging case and close the lid.",
}


@dataclass
class DeviceCapabilities:
    """Observed (not assumed) capabilities of the connected earbuds."""

    left_battery_observed: bool = False
    right_battery_observed: bool = False
    case_battery_observed: bool = False
    charging_state_observed: bool = False
    fast_pair_observed: bool = False
    gatt_services: list[str] = field(default_factory=list)


def is_target_device(
    name: str | None,
    address: str,
    known_addresses: set[str],
    target_name: str = DEFAULT_TARGET_NAME,
) -> bool:
    """Return True if the BLE advertisement matches the target device name or tracked RPA."""
    if address in known_addresses:
        return True
    if name and target_name.lower() in name.lower():
        known_addresses.add(address)
        return True
    return False
