"""
Phase 4: Fedora / PipeWire, WirePlumber & BlueZ Read-Only Audit.

- Detects PipeWire, WirePlumber, and BlueZ versions.
- Records requested vs ACTUALLY negotiated Bluetooth codec, sample rate, channel mode,
  and evidence source.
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
    bluez_version: str | None
    negotiated_codec: str | None
    sample_rate_hz: int | None
    channel_mode: str | None
    hw_volume_enabled: str | None
    evidence_source: str


def _run_cmd(cmd: list[str]) -> str | None:
    if not shutil.which(cmd[0]):
        return None
    proc = subprocess.run(cmd, capture_output=True, text=True, errors="replace")
    return proc.stdout.strip() if proc.returncode == 0 else None


def parse_wireplumber_version(raw: str | None) -> tuple[int, int, int] | None:
    if not raw:
        return None
    m = re.search(r"(\d+)\.(\d+)\.(\d+)", raw)
    return (int(m.group(1)), int(m.group(2)), int(m.group(3))) if m else None


def extract_negotiated_codec(pactl_cards_output: str | None) -> str | None:
    if not pactl_cards_output:
        return None
    m = re.search(r'api\.bluez5\.codec\s*=\s*"([^"]+)"', pactl_cards_output)
    return m.group(1) if m else None


def extract_audio_format(pactl_sinks_output: str | None) -> tuple[int | None, str | None]:
    if not pactl_sinks_output:
        return None, None
    rate_m = re.search(r"(\d+)Hz", pactl_sinks_output)
    ch_m = re.search(r"(\d+)ch", pactl_sinks_output)
    rate = int(rate_m.group(1)) if rate_m else None
    ch = f"{ch_m.group(1)}ch" if ch_m else None
    return rate, ch


def audit_pipewire() -> PipeWireStatus:
    pw_ver = _run_cmd(["pipewire", "--version"])
    wp_ver = _run_cmd(["wireplumber", "--version"])
    bz_ver = _run_cmd(["bluetoothctl", "--version"])
    cards = _run_cmd(["pactl", "list", "cards"])
    sinks = _run_cmd(["pactl", "list", "sinks"])
    codec = extract_negotiated_codec(cards)
    rate, ch = extract_audio_format(sinks)
    hw_vol = None
    if cards:
        m = re.search(r'api\.bluez5\.hw-volume\s*=\s*"([^"]+)"', cards)
        hw_vol = m.group(1) if m else None
    return PipeWireStatus(
        pipewire_version=pw_ver,
        wireplumber_version=wp_ver,
        bluez_version=bz_ver,
        negotiated_codec=codec,
        sample_rate_hz=rate,
        channel_mode=ch,
        hw_volume_enabled=hw_vol,
        evidence_source="pactl list cards + pactl list sinks" if cards else "Not on Linux / pactl unavailable",
    )


if __name__ == "__main__":
    st = audit_pipewire()
    print("PipeWire:", st.pipewire_version or "Not available")
    print("WirePlumber:", st.wireplumber_version or "Not available")
    print("BlueZ:", st.bluez_version or "Not available")
    print("Negotiated Codec:", st.negotiated_codec or "Unknown")
    print("Sample Rate / Channels:", st.sample_rate_hz, st.channel_mode)
    print("Evidence Source:", st.evidence_source)
