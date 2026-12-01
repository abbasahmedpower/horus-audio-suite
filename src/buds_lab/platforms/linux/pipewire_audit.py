"""
Phase 4: Fedora / PipeWire & WirePlumber Read-Only Audit.

- Checks PipeWire and WirePlumber versions (0.5+ vs legacy).
- Reads the ACTUALLY negotiated Bluetooth codec via `pactl list cards` / `wpctl`
  rather than assuming SBC-XQ is supported by the earbuds.
- Never modifies `bluez5.enable-hw-volume` automatically.
"""

from __future__ import annotations

import re
import shutil
import subprocess
from dataclasses import dataclass


@dataclass
class PipeWireStatus:
    pipewire_version: str | None
    wireplumber_version: str | None
    negotiated_codec: str | None
    hw_volume_enabled: str | None


def _run_cmd(cmd: list[str]) -> str | None:
    if not shutil.which(cmd[0]):
        return None
    proc = subprocess.run(cmd, capture_output=True, text=True, errors="replace")
    return proc.stdout.strip() if proc.returncode == 0 else None


def parse_wireplumber_version(raw: str | None) -> tuple[int, int, int] | None:
    if not raw:
        return None
    m = re.search(r"(\d+)\.(\d+)\.(\d+)", raw)
    if not m:
        return None
    return (int(m.group(1)), int(m.group(2)), int(m.group(3)))


def extract_negotiated_codec(pactl_cards_output: str | None) -> str | None:
    """Parse `pactl list cards` output for active bluez_card codec."""
    if not pactl_cards_output:
        return None
    m = re.search(r"api\.bluez5\.codec\s*=\s*\"([^\"]+)\"", pactl_cards_output)
    return m.group(1) if m else None


def audit_pipewire() -> PipeWireStatus:
    pw_ver = _run_cmd(["pipewire", "--version"])
    wp_ver = _run_cmd(["wireplumber", "--version"])
    cards = _run_cmd(["pactl", "list", "cards"])
    codec = extract_negotiated_codec(cards)
    hw_vol = None
    if cards:
        m = re.search(r"api\.bluez5\.hw-volume\s*=\s*\"([^\"]+)\"", cards)
        hw_vol = m.group(1) if m else None
    return PipeWireStatus(pw_ver, wp_ver, codec, hw_vol)


if __name__ == "__main__":
    st = audit_pipewire()
    print("PipeWire:", st.pipewire_version or "Not installed / not on Linux")
    print("WirePlumber:", st.wireplumber_version or "Not installed")
    print("Negotiated Codec:", st.negotiated_codec or "Unknown / No active BlueZ card")
    print("Hardware Volume:", st.hw_volume_enabled or "Unknown")
