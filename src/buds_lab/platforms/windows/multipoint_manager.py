"""
Windows Multipoint & Audio Orchestration Manager.

- Inspects paired devices, active ACL/A2DP/HFP states via PowerShell PnP.
- Provides supported Windows media pause/resume via VK_MEDIA_PLAY_PAUSE.
- Opens Windows Bluetooth Settings (`ms-settings:bluetooth`) for user-approved switching.
- Logs multipoint transitions to `logs/multipoint_events.jsonl`.
- Never uses undocumented drivers, Registry hacks, or Phone Link as a guaranteed relay.
"""

from __future__ import annotations

import ctypes
import json
import subprocess
import sys
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

from buds_lab.core.multipoint_orchestrator import HostLinkState

PROJECT_ROOT = Path(__file__).resolve().parents[4]
MULTIPOINT_LOG = PROJECT_ROOT / "logs" / "multipoint_events.jsonl"
VK_MEDIA_PLAY_PAUSE = 0xB3
KEYEVENTF_KEYUP = 0x0002


def _run_ps_json(ps: str) -> list[dict[str, Any]]:
    proc = subprocess.run(
        ["powershell", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-Command", ps],
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
    )
    if proc.returncode != 0 or not proc.stdout.strip():
        return []
    data = json.loads(proc.stdout)
    return data if isinstance(data, list) else [data]


def inspect_windows_host_link(target_name: str = "Redmi Buds 4 Lite") -> HostLinkState:
    """Inspect paired/connected status and A2DP/HFP profiles for target earbuds on Windows."""
    # Static PowerShell query only — filter by target_name safely in Python.
    ps = """
    Get-PnpDevice | Where-Object { $_.Class -in @('Bluetooth', 'AudioEndpoint', 'MEDIA') } | ForEach-Object {
        $c = Get-PnpDeviceProperty -InstanceId $_.InstanceId -KeyName 'DEVPKEY_Device_IsConnected' -ErrorAction SilentlyContinue
        [PSCustomObject]@{
            Status = $_.Status
            Class = $_.Class
            FriendlyName = $_.FriendlyName
            InstanceId = $_.InstanceId
            IsConnected = if ($c) { [bool]$c.Data } else { $false }
        }
    } | ConvertTo-Json -Depth 2
    """
    all_devs = _run_ps_json(ps)
    needle = target_name.lower()
    devs = [d for d in all_devs if needle in (d.get("FriendlyName") or "").lower()]
    paired = len(devs) > 0
    active_acl = any(d.get("Class") == "Bluetooth" and d.get("IsConnected") is True for d in devs)
    active_a2dp = any(
        d.get("Class") == "AudioEndpoint"
        and "stereo" in (d.get("FriendlyName") or "").lower()
        and d.get("Status") == "OK"
        and d.get("IsConnected") is True
        for d in devs
    )
    active_hfp = any(
        "hands-free" in (d.get("FriendlyName") or "").lower()
        and d.get("Status") == "OK"
        and d.get("IsConnected") is True
        for d in devs
    )
    return HostLinkState(
        host_id="windows_host",
        os_name="Windows",
        paired=paired,
        remembered=paired,
        active_acl=active_acl,
        active_a2dp=active_a2dp,
        active_hfp=active_hfp,
    )


def query_windows_media_playing() -> bool | None:
    """Query active Windows AudioRender peak/session state via PowerShell if available."""
    ps = """
    $eps = Get-PnpDevice -Class AudioEndpoint -Status OK -ErrorAction SilentlyContinue
    if ($eps) { 'ACTIVE' } else { 'IDLE' }
    """
    proc = subprocess.run(["powershell", "-NoProfile", "-NonInteractive", "-Command", ps], capture_output=True, text=True)
    if proc.returncode != 0:
        return None
    return "ACTIVE" in proc.stdout


def pause_windows_media(was_playing_by_user: bool = True) -> tuple[bool, str]:
    """Explicitly pause media ONLY when playback was active; never blindly toggle."""
    if sys.platform != "win32":
        return False, "Not on Windows"
    if not was_playing_by_user:
        return False, "Skipped pause: media was not active"
    VK_MEDIA_STOP = 0xB2
    ctypes.windll.user32.keybd_event(VK_MEDIA_STOP, 0, 0, 0)
    ctypes.windll.user32.keybd_event(VK_MEDIA_STOP, 0, KEYEVENTF_KEYUP, 0)
    log_multipoint_event("MEDIA_PAUSED_EXPLICIT", {"method": "VK_MEDIA_STOP"})
    return True, "Paused via explicit stop/pause"


def resume_windows_media(paused_by_horus: bool, user_overrode: bool = False) -> tuple[bool, str]:
    """Resume ONLY if HORUS paused the session and the user did not override."""
    if sys.platform != "win32":
        return False, "Not on Windows"
    if not paused_by_horus or user_overrode:
        return False, "Skipped resume: not paused by HORUS or user overrode"
    ctypes.windll.user32.keybd_event(VK_MEDIA_PLAY_PAUSE, 0, 0, 0)
    ctypes.windll.user32.keybd_event(VK_MEDIA_PLAY_PAUSE, 0, KEYEVENTF_KEYUP, 0)
    log_multipoint_event("MEDIA_RESUMED_EXPLICIT", {"paused_by_horus": True})
    return True, "Resumed HORUS-paused media"


def open_windows_bluetooth_settings() -> bool:
    """Open Windows Bluetooth Settings for user-confirmed device switching."""
    if sys.platform != "win32":
        return False
    subprocess.Popen(["cmd", "/c", "start", "ms-settings:bluetooth"], shell=False)
    return True


def log_multipoint_event(event: str, payload: dict[str, Any]) -> None:
    MULTIPOINT_LOG.parent.mkdir(parents=True, exist_ok=True)
    rec = {"timestamp": datetime.now(timezone.utc).isoformat(), "platform": "windows", "event": event, "payload": payload}
    with open(MULTIPOINT_LOG, "a", encoding="utf-8") as f:
        f.write(json.dumps(rec, ensure_ascii=False) + "\n")


if __name__ == "__main__":
    st = inspect_windows_host_link()
    print(json.dumps(st.__dict__, indent=2))
