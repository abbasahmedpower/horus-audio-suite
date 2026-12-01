"""
Passive BLE Advertising Scanner (Read-Only).

SAFETY GUARDRAILS:
- Uses BleakScanner only; never opens GATT write channels or sends fuzzing payloads.
"""

from __future__ import annotations

import asyncio
from dataclasses import dataclass
from typing import Callable

from bleak import BleakScanner

from buds_lab.core.device_detector import DEFAULT_TARGET_NAME, FAST_PAIR_SERVICE_UUID

SAFETY_MODE = "READ_ONLY_PASSIVE_SCAN"


@dataclass
class ScanResultItem:
    name: str
    address: str
    rssi: int | None
    manufacturer_data: dict[int, bytes]
    service_data: dict[str, bytes]


async def scan_nearby(timeout: float = 5.0, filter_audio_only: bool = True) -> list[ScanResultItem]:
    """Perform a passive BLE scan and return discovered devices."""
    devices = await BleakScanner.discover(timeout=timeout, return_adv=True)
    results: list[ScanResultItem] = []
    for address, (device, adv_data) in devices.items():
        name = (device.name or adv_data.local_name or "Unknown").strip()
        has_fe2c = any(k.lower().startswith("0000fe2c") for k in (adv_data.service_data or {}))
        if filter_audio_only:
            if not (
                "redmi" in name.lower()
                or "xiaomi" in name.lower()
                or "buds" in name.lower()
                or has_fe2c
                or adv_data.manufacturer_data
            ):
                continue
        results.append(
            ScanResultItem(
                name=name,
                address=address,
                rssi=adv_data.rssi,
                manufacturer_data={k: bytes(v) for k, v in (adv_data.manufacturer_data or {}).items()},
                service_data={k: bytes(v) for k, v in (adv_data.service_data or {}).items()},
            )
        )
    return results


async def stream_advertisements(
    callback: Callable[[object, object], None],
    duration: float = 0.0,
) -> None:
    """Stream passive BLE advertisements until duration expires or cancelled."""
    scanner = BleakScanner(detection_callback=callback)
    await scanner.start()
    start = asyncio.get_running_loop().time()
    try:
        while True:
            await asyncio.sleep(0.25)
            if duration > 0 and (asyncio.get_running_loop().time() - start) >= duration:
                break
    except (asyncio.CancelledError, KeyboardInterrupt):
        pass
    finally:
        await scanner.stop()


def main() -> int:
    items = asyncio.run(scan_nearby(timeout=5.0))
    print(f"[{SAFETY_MODE}] Found {len(items)} matching BLE device(s):")
    for item in items:
        fe2c = item.service_data.get(FAST_PAIR_SERVICE_UUID)
        fe2c_str = f" | 0xFE2C: {fe2c.hex(' ')}" if fe2c else ""
        print(f"  - {item.name} ({item.address}) | RSSI: {item.rssi} dBm{fe2c_str}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
