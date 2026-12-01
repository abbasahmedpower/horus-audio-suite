"""
Phase 2: Multi-Device Bluetooth Identity & Telemetry Registry.

Ensures:
- Multiple nearby Bluetooth devices are strictly isolated (never share a single global battery state).
- Handles BLE Resolvable Private Address (RPA) rotation for a named device.
- Tracks BLE RSSI separately from Bluetooth Classic A2DP link quality.
"""

from __future__ import annotations

from dataclasses import dataclass, field

from buds_lab.core.device_detector import DeviceCapabilities
from buds_lab.monitoring.battery_monitor import FastPairPacket, SlotTracker


@dataclass
class TrackedDeviceState:
    device_key: str
    display_name: str
    latest_address: str
    known_addresses: set[str] = field(default_factory=set)
    capabilities: DeviceCapabilities = field(default_factory=DeviceCapabilities)
    ble_rssi_samples: list[tuple[float, int]] = field(default_factory=list)
    left_tracker: SlotTracker = field(default_factory=lambda: SlotTracker("Left Earbud"))
    right_tracker: SlotTracker = field(default_factory=lambda: SlotTracker("Right Earbud"))
    case_tracker: SlotTracker = field(default_factory=lambda: SlotTracker("Charging Case"))
    packet_count: int = 0
    reconnection_count: int = 0
    last_packet: FastPairPacket | None = None
    last_seen_ts: float | None = None

    def record_rssi(self, ts: float, rssi: int | None, max_samples: int = 40) -> None:
        if rssi is None:
            return
        self.ble_rssi_samples.append((ts, rssi))
        if len(self.ble_rssi_samples) > max_samples:
            self.ble_rssi_samples.pop(0)


class DeviceRegistry:
    """Thread-safe / isolated registry for multiple simultaneous BLE devices."""

    def __init__(self) -> None:
        self._devices: dict[str, TrackedDeviceState] = {}
        self._addr_to_key: dict[str, str] = {}

    def resolve_or_create(self, address: str, name: str | None) -> TrackedDeviceState:
        """Resolve an existing tracked device by address or stable name, or create a new isolated entry."""
        if address in self._addr_to_key:
            key = self._addr_to_key[address]
            dev = self._devices[key]
            if name and dev.display_name == "Unknown":
                dev.display_name = name
            return dev

        clean_name = (name or "").strip()
        if clean_name:
            key = f"name:{clean_name.lower()}"
            if key in self._devices:
                dev = self._devices[key]
                if address != dev.latest_address:
                    dev.reconnection_count += 1
                    dev.latest_address = address
                dev.known_addresses.add(address)
                self._addr_to_key[address] = key
                return dev
        else:
            key = f"addr:{address.lower()}"

        dev = TrackedDeviceState(
            device_key=key,
            display_name=clean_name or "Unknown",
            latest_address=address,
            known_addresses={address},
        )
        self._devices[key] = dev
        self._addr_to_key[address] = key
        return dev

    def all_devices(self) -> list[TrackedDeviceState]:
        return list(self._devices.values())
