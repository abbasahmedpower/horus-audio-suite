"""
Strictly Read-Only GATT Service & Characteristic Inspector.

SAFETY GUARDRAILS:
- Only reads characteristics that explicitly advertise the 'read' property.
- Never calls write_gatt_char or write_gatt_descriptor.
"""

from __future__ import annotations

import asyncio
from pathlib import Path

from bleak import BleakClient, BleakScanner

from buds_lab.core.device_detector import DEFAULT_TARGET_NAME

SAFETY_MODE = "READ_ONLY_GATT"
PROJECT_ROOT = Path(__file__).resolve().parents[3]
LOGS_DIR = PROJECT_ROOT / "logs"


async def dump_gatt_readonly(target_name: str = DEFAULT_TARGET_NAME, timeout: float = 10.0) -> Path | None:
    """Connect and read all readable GATT characteristics without writing anything."""
    device = await BleakScanner.find_device_by_filter(
        lambda d, ad: target_name.lower() in (d.name or ad.local_name or "").lower(),
        timeout=timeout,
    )
    if not device:
        print(f"Device '{target_name}' not found.")
        return None

    lines = [f"Device: {device.name} ({device.address})", f"Mode: {SAFETY_MODE}\n"]
    async with BleakClient(device) as client:
        lines.append(f"Connected: {client.is_connected}\n")
        for service in client.services:
            lines.append(f"[Service] {service.uuid} ({service.description})")
            for char in service.characteristics:
                props = ",".join(char.properties)
                lines.append(f"  -- [Char] {char.uuid} | Props: [{props}]")
                if "read" in char.properties:
                    try:
                        val = await client.read_gatt_char(char.uuid)
                        ascii_txt = val.decode("utf-8", errors="ignore")
                        lines.append(f"       Read Hex: {val.hex(' ')} | ASCII: {ascii_txt}")
                    except Exception as exc:
                        lines.append(f"       Read Failed: {exc}")

    LOGS_DIR.mkdir(parents=True, exist_ok=True)
    out_path = LOGS_DIR / "gatt_dump.txt"
    out_path.write_text("\n".join(lines), encoding="utf-8")
    print(f"Saved read-only GATT dump to {out_path}")
    return out_path


if __name__ == "__main__":
    asyncio.run(dump_gatt_readonly())
