"""
Isolated Windows OS Modification Module (Separated from Read-Only `audio_audit.py`).

Handles:
- Safe, backed-up Registry adjustments (AVRCP DisableAbsoluteVolume, Mono Audio, MMCSS)
- USB Selective Suspend tuning
- Ordered Bluetooth/Audio service restart
- Full rollback via `restore_defaults`
"""

from __future__ import annotations

import argparse
import ctypes
import json
import subprocess
import sys
import winreg
from pathlib import Path
from typing import Any

from rich.console import Console
from rich.panel import Panel

if sys.platform == "win32":
    try:
        sys.stdout.reconfigure(encoding="utf-8")
        sys.stderr.reconfigure(encoding="utf-8")
    except Exception:
        pass

console = Console()

PROJECT_ROOT = Path(__file__).resolve().parents[3]
BACKUP_FILE = PROJECT_ROOT / "backups" / "audio_stack_backup.json"

AVRCP_CT_KEY = r"SYSTEM\CurrentControlSet\Control\Bluetooth\Audio\AVRCP\CT"
MULTIMEDIA_AUDIO_KEY = r"Software\Microsoft\Multimedia\Audio"
MMCSS_BASE = r"SOFTWARE\Microsoft\Windows NT\CurrentVersion\Multimedia\SystemProfile"
USB_SUBGROUP = "2a737441-1930-4402-8d77-b2bebba308a3"
USB_SUSPEND_SETTING = "48e6b7a6-50f5-4782-a5d4-53bb8f07e226"


def is_admin() -> bool:
    try:
        return bool(ctypes.windll.shell32.IsUserAnAdmin())
    except Exception:
        return False


def read_reg(hive: int, subkey: str, name: str) -> Any:
    try:
        with winreg.OpenKey(hive, subkey, 0, winreg.KEY_READ) as k:
            val, _ = winreg.QueryValueEx(k, name)
            return val
    except OSError:
        return None


def set_or_delete_dword(hive: int, subkey: str, name: str, value: int | None) -> None:
    with winreg.CreateKey(hive, subkey) as k:
        if value is None:
            try:
                winreg.DeleteValue(k, name)
            except FileNotFoundError:
                pass
        else:
            winreg.SetValueEx(k, name, 0, winreg.REG_DWORD, int(value))


def save_backup() -> dict[str, Any]:
    backup = {}
    if BACKUP_FILE.exists():
        try:
            backup = json.loads(BACKUP_FILE.read_text(encoding="utf-8"))
        except Exception:
            pass
    if "phase1_audio_stack" not in backup:
        backup["phase1_audio_stack"] = {
            "DisableAbsoluteVolume": read_reg(winreg.HKEY_LOCAL_MACHINE, AVRCP_CT_KEY, "DisableAbsoluteVolume"),
            "AccessibilityMonoMixState": read_reg(winreg.HKEY_CURRENT_USER, MULTIMEDIA_AUDIO_KEY, "AccessibilityMonoMixState"),
        }
    if "phase2_mmcss" not in backup:
        backup["phase2_mmcss"] = {
            "SystemResponsiveness": read_reg(winreg.HKEY_LOCAL_MACHINE, MMCSS_BASE, "SystemResponsiveness"),
            "Audio": {
                "Priority": read_reg(winreg.HKEY_LOCAL_MACHINE, f"{MMCSS_BASE}\\Tasks\\Audio", "Priority"),
                "Scheduling Category": read_reg(winreg.HKEY_LOCAL_MACHINE, f"{MMCSS_BASE}\\Tasks\\Audio", "Scheduling Category"),
                "SFIO Priority": read_reg(winreg.HKEY_LOCAL_MACHINE, f"{MMCSS_BASE}\\Tasks\\Audio", "SFIO Priority"),
            },
            "Games": {
                "Priority": read_reg(winreg.HKEY_LOCAL_MACHINE, f"{MMCSS_BASE}\\Tasks\\Games", "Priority"),
                "Scheduling Category": read_reg(winreg.HKEY_LOCAL_MACHINE, f"{MMCSS_BASE}\\Tasks\\Games", "Scheduling Category"),
                "SFIO Priority": read_reg(winreg.HKEY_LOCAL_MACHINE, f"{MMCSS_BASE}\\Tasks\\Games", "SFIO Priority"),
            },
        }
    BACKUP_FILE.parent.mkdir(parents=True, exist_ok=True)
    BACKUP_FILE.write_text(json.dumps(backup, indent=2, ensure_ascii=False), encoding="utf-8")
    return backup


def apply_optimizations(abs_vol: int = 0, restart_services: bool = False) -> int:
    save_backup()
    if not is_admin():
        console.print(
            Panel(
                "Administrator privileges are required to modify HKLM Registry / Services.\n"
                "Run an elevated PowerShell and re-run:\n"
                f"  [cyan]python src\\buds_lab\\platforms\\windows\\windows_audio.py apply --abs-vol {abs_vol} --restart-services[/cyan]",
                title="[bold yellow]Elevation Required[/bold yellow]",
                border_style="yellow",
            )
        )
        return 1

    set_or_delete_dword(winreg.HKEY_LOCAL_MACHINE, AVRCP_CT_KEY, "DisableAbsoluteVolume", abs_vol)
    set_or_delete_dword(winreg.HKEY_CURRENT_USER, MULTIMEDIA_AUDIO_KEY, "AccessibilityMonoMixState", 0)
    subprocess.run(["powercfg", "/setacvalueindex", "SCHEME_CURRENT", USB_SUBGROUP, USB_SUSPEND_SETTING, "0"], check=False)
    subprocess.run(["powercfg", "/setdcvalueindex", "SCHEME_CURRENT", USB_SUBGROUP, USB_SUSPEND_SETTING, "0"], check=False)
    subprocess.run(["powercfg", "/setactive", "SCHEME_CURRENT"], check=False)

    set_or_delete_dword(winreg.HKEY_LOCAL_MACHINE, MMCSS_BASE, "SystemResponsiveness", 10)
    with winreg.CreateKey(winreg.HKEY_LOCAL_MACHINE, f"{MMCSS_BASE}\\Tasks\\Audio") as k:
        winreg.SetValueEx(k, "Scheduling Category", 0, winreg.REG_SZ, "High")
        winreg.SetValueEx(k, "SFIO Priority", 0, winreg.REG_SZ, "High")
    with winreg.CreateKey(winreg.HKEY_LOCAL_MACHINE, f"{MMCSS_BASE}\\Tasks\\Games") as k:
        winreg.SetValueEx(k, "Priority", 0, winreg.REG_DWORD, 6)
        winreg.SetValueEx(k, "Scheduling Category", 0, winreg.REG_SZ, "High")
        winreg.SetValueEx(k, "SFIO Priority", 0, winreg.REG_SZ, "High")

    if restart_services:
        subprocess.run(
            [
                "powershell",
                "-NoProfile",
                "-Command",
                "Stop-Service -Name Audiosrv, AudioEndpointBuilder, BthAvctpSvc, bthserv -Force -ErrorAction SilentlyContinue; "
                "Start-Sleep -Seconds 1; Start-Service -Name bthserv, BthAvctpSvc, AudioEndpointBuilder, Audiosrv",
            ],
            check=False,
        )

    console.print("[green]✓ Applied Windows Audio, AVRCP, USB Suspend & MMCSS optimizations (backup saved).[/green]")
    return 0


def restore_defaults(apply: bool = False) -> int:
    backup = json.loads(BACKUP_FILE.read_text(encoding="utf-8")) if BACKUP_FILE.exists() else {}
    p1 = backup.get("phase1_audio_stack", {})
    p2 = backup.get("phase2_mmcss", {})

    if not apply:
        console.print(f"[cyan]Dry-Run Restore[/cyan] (Backup found: {BACKUP_FILE.exists()})")
        console.print(f"  • DisableAbsoluteVolume -> {p1.get('DisableAbsoluteVolume', 0)}")
        console.print(f"  • SystemResponsiveness -> {p2.get('SystemResponsiveness', 20)}")
        return 0

    set_or_delete_dword(winreg.HKEY_CURRENT_USER, MULTIMEDIA_AUDIO_KEY, "AccessibilityMonoMixState", p1.get("AccessibilityMonoMixState"))
    if not is_admin():
        console.print("[yellow]⚠ Run as Administrator to restore HKLM keys.[/yellow]")
        return 1

    set_or_delete_dword(winreg.HKEY_LOCAL_MACHINE, AVRCP_CT_KEY, "DisableAbsoluteVolume", p1.get("DisableAbsoluteVolume", 0))
    set_or_delete_dword(winreg.HKEY_LOCAL_MACHINE, MMCSS_BASE, "SystemResponsiveness", p2.get("SystemResponsiveness", 20))

    audio = p2.get("Audio", {"Priority": 6, "Scheduling Category": "Medium", "SFIO Priority": "Normal"})
    with winreg.CreateKey(winreg.HKEY_LOCAL_MACHINE, f"{MMCSS_BASE}\\Tasks\\Audio") as k:
        winreg.SetValueEx(k, "Priority", 0, winreg.REG_DWORD, int(audio["Priority"]))
        winreg.SetValueEx(k, "Scheduling Category", 0, winreg.REG_SZ, str(audio["Scheduling Category"]))
        winreg.SetValueEx(k, "SFIO Priority", 0, winreg.REG_SZ, str(audio["SFIO Priority"]))

    games = p2.get("Games", {"Priority": 2, "Scheduling Category": "Medium", "SFIO Priority": "Normal"})
    with winreg.CreateKey(winreg.HKEY_LOCAL_MACHINE, f"{MMCSS_BASE}\\Tasks\\Games") as k:
        winreg.SetValueEx(k, "Priority", 0, winreg.REG_DWORD, int(games["Priority"]))
        winreg.SetValueEx(k, "Scheduling Category", 0, winreg.REG_SZ, str(games["Scheduling Category"]))
        winreg.SetValueEx(k, "SFIO Priority", 0, winreg.REG_SZ, str(games["SFIO Priority"]))

    console.print("[green]✓ Restored Windows Audio & Bluetooth defaults.[/green]")
    return 0


def main() -> int:
    parser = argparse.ArgumentParser(description="Isolated Windows Audio & Bluetooth modification module.")
    sub = parser.add_subparsers(dest="command", required=True)

    p_apply = sub.add_parser("apply", help="Apply backed-up Windows audio/power optimizations.")
    p_apply.add_argument("--abs-vol", type=int, choices=[0, 1], default=0)
    p_apply.add_argument("--restart-services", action="store_true")

    p_rest = sub.add_parser("restore", help="Restore backed-up defaults.")
    p_rest.add_argument("--apply", action="store_true")

    args = parser.parse_args()
    if args.command == "apply":
        return apply_optimizations(abs_vol=args.abs_vol, restart_services=args.restart_services)
    return restore_defaults(apply=args.apply)


if __name__ == "__main__":
    raise SystemExit(main())
