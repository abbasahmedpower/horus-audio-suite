"""
HORUS V3 Transaction-Safe Windows Backup, Apply, and Restore Module.

Implements:
- Complete pre-change inspection (records `existed`, `value_type`, `original_value`,
  `active_scheme_guid`, `ac_value`, `dc_value`, `windows_version`, `app_version`, `timestamp`).
- Never assumes a missing Registry value equals zero.
- SHA-256 integrity checksum + schema validation.
- Missing or invalid backup blocks restoration.
- Transactional apply with post-change verification and automatic rollback on failure.
- Audit logging to `logs/audit_trail.jsonl`.
"""

from __future__ import annotations

import argparse
import ctypes
import hashlib
import json
import platform
import re
import subprocess
import sys
import winreg
from dataclasses import dataclass
from datetime import datetime, timezone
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

APP_VERSION = "3.0.0"
BACKUP_SCHEMA_VERSION = 3
PROJECT_ROOT = Path(__file__).resolve().parents[4]
BACKUP_FILE = PROJECT_ROOT / "backups" / "windows_v3_backup.json"
AUDIT_LOG_FILE = PROJECT_ROOT / "logs" / "audit_trail.jsonl"

AVRCP_CT_KEY = r"SYSTEM\CurrentControlSet\Control\Bluetooth\Audio\AVRCP\CT"
MULTIMEDIA_AUDIO_KEY = r"Software\Microsoft\Multimedia\Audio"
MMCSS_BASE = r"SOFTWARE\Microsoft\Windows NT\CurrentVersion\Multimedia\SystemProfile"
USB_SUBGROUP = "2a737441-1930-4402-8d77-b2bebba308a3"
USB_SUSPEND_SETTING = "48e6b7a6-50f5-4782-a5d4-53bb8f07e226"

HIVE_NAMES = {
    winreg.HKEY_LOCAL_MACHINE: "HKLM",
    winreg.HKEY_CURRENT_USER: "HKCU",
}
NAME_TO_HIVE = {v: k for k, v in HIVE_NAMES.items()}

# Explicit allowlist: a valid SHA-256 hash alone is NOT authorization for arbitrary Registry keys.
ALLOWED_REGISTRY_TARGETS = frozenset({
    ("HKLM", AVRCP_CT_KEY, "DisableAbsoluteVolume", "REG_DWORD"),
    ("HKCU", MULTIMEDIA_AUDIO_KEY, "AccessibilityMonoMixState", "REG_DWORD"),
    ("HKLM", MMCSS_BASE, "SystemResponsiveness", "REG_DWORD"),
    ("HKLM", f"{MMCSS_BASE}\\Tasks\\Audio", "Priority", "REG_DWORD"),
    ("HKLM", f"{MMCSS_BASE}\\Tasks\\Audio", "Scheduling Category", "REG_SZ"),
    ("HKLM", f"{MMCSS_BASE}\\Tasks\\Audio", "SFIO Priority", "REG_SZ"),
    ("HKLM", f"{MMCSS_BASE}\\Tasks\\Games", "Priority", "REG_DWORD"),
    ("HKLM", f"{MMCSS_BASE}\\Tasks\\Games", "Scheduling Category", "REG_SZ"),
    ("HKLM", f"{MMCSS_BASE}\\Tasks\\Games", "SFIO Priority", "REG_SZ"),
})


def is_admin() -> bool:
    try:
        return bool(ctypes.windll.shell32.IsUserAnAdmin())
    except Exception:
        return False


def log_audit_event(action: str, status: str, details: dict[str, Any] | None = None) -> None:
    AUDIT_LOG_FILE.parent.mkdir(parents=True, exist_ok=True)
    entry = {
        "timestamp": datetime.now(timezone.utc).isoformat(),
        "app_version": APP_VERSION,
        "action": action,
        "status": status,
        "details": details or {},
    }
    with open(AUDIT_LOG_FILE, "a", encoding="utf-8") as f:
        f.write(json.dumps(entry, ensure_ascii=False) + "\n")


def _compute_integrity(payload: dict[str, Any]) -> str:
    canonical = json.dumps(
        {"entries": payload["entries"], "power_plan": payload["power_plan"]},
        sort_keys=True,
        ensure_ascii=False,
    ).encode("utf-8")
    return hashlib.sha256(canonical).hexdigest()


def read_reg_entry(hive: int, subkey: str, value_name: str, expected_type: str = "REG_DWORD") -> dict[str, Any]:
    """Read a Registry value preserving exact existence, type, and original value."""
    hive_name = HIVE_NAMES[hive]
    try:
        with winreg.OpenKey(hive, subkey, 0, winreg.KEY_READ) as k:
            val, reg_type = winreg.QueryValueEx(k, value_name)
            type_str = "REG_DWORD" if reg_type == winreg.REG_DWORD else "REG_SZ"
            return {
                "hive": hive_name,
                "key": subkey,
                "value_name": value_name,
                "value_type": type_str,
                "existed": True,
                "original_value": val,
            }
    except FileNotFoundError:
        return {
            "hive": hive_name,
            "key": subkey,
            "value_name": value_name,
            "value_type": expected_type,
            "existed": False,
            "original_value": None,
        }


def write_reg_entry(hive: int, subkey: str, value_name: str, value_type: str, value: Any) -> None:
    with winreg.CreateKey(hive, subkey) as k:
        if value_type == "REG_DWORD":
            winreg.SetValueEx(k, value_name, 0, winreg.REG_DWORD, int(value))
        else:
            winreg.SetValueEx(k, value_name, 0, winreg.REG_SZ, str(value))


def delete_reg_value(hive: int, subkey: str, value_name: str) -> None:
    try:
        with winreg.OpenKey(hive, subkey, 0, winreg.KEY_SET_VALUE) as k:
            winreg.DeleteValue(k, value_name)
    except FileNotFoundError:
        pass


def query_power_plan_state() -> dict[str, Any]:
    active_proc = subprocess.run(["powercfg", "/getactivescheme"], capture_output=True, text=True, errors="replace")
    guid_match = re.search(r"([0-9a-fA-F]{8}-[0-9a-fA-F-]{27})", active_proc.stdout)
    scheme_guid = guid_match.group(1) if guid_match else None

    q_proc = subprocess.run(
        ["powercfg", "/q", "SCHEME_CURRENT", USB_SUBGROUP, USB_SUSPEND_SETTING],
        capture_output=True,
        text=True,
        errors="replace",
    )
    ac_match = re.search(r"Current AC Power Setting Index:\s*0x([0-9a-fA-F]+)", q_proc.stdout)
    dc_match = re.search(r"Current DC Power Setting Index:\s*0x([0-9a-fA-F]+)", q_proc.stdout)
    return {
        "active_scheme_guid": scheme_guid,
        "usb_suspend_ac": int(ac_match.group(1), 16) if ac_match else None,
        "usb_suspend_dc": int(dc_match.group(1), 16) if dc_match else None,
    }


def create_backup(backup_path: Path = BACKUP_FILE) -> dict[str, Any]:
    """Capture a complete, integrity-hashed backup of all target Windows settings."""
    entries = [
        read_reg_entry(winreg.HKEY_LOCAL_MACHINE, AVRCP_CT_KEY, "DisableAbsoluteVolume", "REG_DWORD"),
        read_reg_entry(winreg.HKEY_CURRENT_USER, MULTIMEDIA_AUDIO_KEY, "AccessibilityMonoMixState", "REG_DWORD"),
        read_reg_entry(winreg.HKEY_LOCAL_MACHINE, MMCSS_BASE, "SystemResponsiveness", "REG_DWORD"),
        read_reg_entry(winreg.HKEY_LOCAL_MACHINE, f"{MMCSS_BASE}\\Tasks\\Audio", "Scheduling Category", "REG_SZ"),
        read_reg_entry(winreg.HKEY_LOCAL_MACHINE, f"{MMCSS_BASE}\\Tasks\\Audio", "SFIO Priority", "REG_SZ"),
        read_reg_entry(winreg.HKEY_LOCAL_MACHINE, f"{MMCSS_BASE}\\Tasks\\Games", "Priority", "REG_DWORD"),
        read_reg_entry(winreg.HKEY_LOCAL_MACHINE, f"{MMCSS_BASE}\\Tasks\\Games", "Scheduling Category", "REG_SZ"),
        read_reg_entry(winreg.HKEY_LOCAL_MACHINE, f"{MMCSS_BASE}\\Tasks\\Games", "SFIO Priority", "REG_SZ"),
    ]
    payload: dict[str, Any] = {
        "schema_version": BACKUP_SCHEMA_VERSION,
        "app_version": APP_VERSION,
        "windows_version": platform.platform(),
        "backup_timestamp": datetime.now(timezone.utc).isoformat(),
        "power_plan": query_power_plan_state(),
        "entries": entries,
    }
    payload["integrity_sha256"] = _compute_integrity(payload)
    backup_path.parent.mkdir(parents=True, exist_ok=True)
    backup_path.write_text(json.dumps(payload, indent=2, ensure_ascii=False), encoding="utf-8")
    log_audit_event("BACKUP_CREATE", "SUCCESS", {"path": str(backup_path)})
    return payload


def validate_backup(backup_path: Path = BACKUP_FILE) -> tuple[bool, str, dict[str, Any] | None]:
    """Validate existence, schema, required fields, and SHA-256 integrity of a backup file."""
    if not backup_path.exists():
        return False, f"Backup file not found: {backup_path}", None
    try:
        data = json.loads(backup_path.read_text(encoding="utf-8"))
    except Exception as exc:
        return False, f"Corrupt backup JSON: {exc}", None

    if not isinstance(data, dict) or data.get("schema_version") != BACKUP_SCHEMA_VERSION:
        return False, "Invalid or unsupported backup schema_version.", None
    for req in ("entries", "power_plan", "integrity_sha256", "backup_timestamp"):
        if req not in data:
            return False, f"Missing required backup field: {req}", None
    if not isinstance(data["entries"], list) or len(data["entries"]) == 0:
        return False, "Backup contains no registry entries.", None

    expected_hash = _compute_integrity(data)
    if data["integrity_sha256"] != expected_hash:
        return False, "Backup integrity checksum mismatch (file modified or corrupted).", None

    for entry in data["entries"]:
        if not all(k in entry for k in ("hive", "key", "value_name", "value_type", "existed", "original_value")):
            return False, f"Malformed registry entry in backup: {entry}", None
        target = (entry["hive"], entry["key"], entry["value_name"], entry["value_type"])
        if target not in ALLOWED_REGISTRY_TARGETS:
            return False, f"Registry target not in allowlist: {target}", None

    return True, "Backup validated successfully.", data


def restore_from_backup(
    backup_path: Path = BACKUP_FILE,
    dry_run: bool = True,
    confirm: bool = False,
) -> tuple[bool, str]:
    """Restore Windows settings from a validated backup, deleting values that did not originally exist."""
    ok, msg, data = validate_backup(backup_path)
    if not ok or data is None:
        log_audit_event("RESTORE", "BLOCKED", {"reason": msg})
        return False, msg

    if dry_run:
        console.print(f"[cyan]Restore Dry-Run[/cyan] (Validated backup from {data['backup_timestamp']}):")
        for e in data["entries"]:
            action = f"Set {e['original_value']}" if e["existed"] else "Delete value (did not originally exist)"
            console.print(f"  • {e['hive']}\\{e['key']}\\{e['value_name']} -> {action}")
        log_audit_event("RESTORE_DRY_RUN", "SUCCESS", {"entries": len(data["entries"])})
        return True, "Dry-run completed."

    if not confirm:
        return False, "Restore execution requires explicit --confirm."
    if not is_admin():
        return False, "Administrator privileges are required to restore HKLM settings."

    for e in data["entries"]:
        hive = NAME_TO_HIVE[e["hive"]]
        if e["existed"]:
            write_reg_entry(hive, e["key"], e["value_name"], e["value_type"], e["original_value"])
        else:
            delete_reg_value(hive, e["key"], e["value_name"])

    pp = data["power_plan"]
    if pp.get("active_scheme_guid") and pp.get("usb_suspend_ac") is not None and pp.get("usb_suspend_dc") is not None:
        scheme = pp["active_scheme_guid"]
        subprocess.run(["powercfg", "/setacvalueindex", scheme, USB_SUBGROUP, USB_SUSPEND_SETTING, str(pp["usb_suspend_ac"])], check=False)
        subprocess.run(["powercfg", "/setdcvalueindex", scheme, USB_SUBGROUP, USB_SUSPEND_SETTING, str(pp["usb_suspend_dc"])], check=False)
        subprocess.run(["powercfg", "/setactive", scheme], check=False)

    # Post-restore verification
    for e in data["entries"]:
        hive = NAME_TO_HIVE[e["hive"]]
        current = read_reg_entry(hive, e["key"], e["value_name"], e["value_type"])
        if current["existed"] != e["existed"] or (e["existed"] and current["original_value"] != e["original_value"]):
            err = f"Post-restore verification failed for {e['key']}\\{e['value_name']}"
            log_audit_event("RESTORE", "FAILED", {"reason": err})
            return False, err

    log_audit_event("RESTORE", "SUCCESS", {"restored_entries": len(data["entries"])})
    return True, "Restore completed and verified."


def transactional_apply(
    targets: list[tuple[int, str, str, str, Any]],
    confirm: bool = False,
    backup_path: Path = BACKUP_FILE,
) -> tuple[bool, str]:
    """
    Execute a transactional Registry update:
    1. Require explicit confirmation & Admin privileges.
    2. Create & validate backup.
    3. Apply target changes.
    4. Verify postconditions; automatically rollback on any mismatch or exception.
    """
    if not confirm:
        return False, "APPLY mode requires explicit --confirm."
    if not is_admin():
        return False, "Administrator privileges required for APPLY."

    create_backup(backup_path)
    ok, msg, _ = validate_backup(backup_path)
    if not ok:
        return False, f"Backup validation failed before apply: {msg}"

    try:
        for hive, key, name, vtype, val in targets:
            write_reg_entry(hive, key, name, vtype, val)

        # Post-change verification
        for hive, key, name, vtype, val in targets:
            cur = read_reg_entry(hive, key, name, vtype)
            if not cur["existed"] or cur["original_value"] != val:
                raise RuntimeError(f"Post-change verification mismatch on {key}\\{name}")

        log_audit_event("APPLY", "SUCCESS", {"modified_count": len(targets)})
        return True, "Changes applied and verified."
    except Exception as exc:
        log_audit_event("APPLY", "FAILED_ROLLING_BACK", {"error": str(exc)})
        restore_from_backup(backup_path, dry_run=False, confirm=True)
        return False, f"Apply failed ({exc}); automatic rollback executed."


def main() -> int:
    parser = argparse.ArgumentParser(description="HORUS V3 Transaction-Safe Windows Audio/Bluetooth Module.")
    sub = parser.add_subparsers(dest="cmd", required=True)

    p_bkp = sub.add_parser("backup", help="Create and validate a Windows backup.")
    p_bkp.add_argument("--path", type=Path, default=BACKUP_FILE)

    p_val = sub.add_parser("validate-backup", help="Validate an existing backup file.")
    p_val.add_argument("--path", type=Path, default=BACKUP_FILE)

    p_res = sub.add_parser("restore", help="Dry-run or execute restore from validated backup.")
    p_res.add_argument("--path", type=Path, default=BACKUP_FILE)
    p_res.add_argument("--execute", action="store_true", help="Actually execute restore (default is dry-run).")
    p_res.add_argument("--confirm", action="store_true", help="Explicit confirmation for restore execution.")

    args = parser.parse_args()
    if args.cmd == "backup":
        create_backup(args.path)
        ok, msg, _ = validate_backup(args.path)
        console.print(f"[green]✓ {msg}[/green] ({args.path})" if ok else f"[red]{msg}[/red]")
        return 0 if ok else 1
    if args.cmd == "validate-backup":
        ok, msg, _ = validate_backup(args.path)
        console.print(f"[green]✓ {msg}[/green]" if ok else f"[red]✗ {msg}[/red]")
        return 0 if ok else 1
    if args.cmd == "restore":
        ok, msg = restore_from_backup(args.path, dry_run=not args.execute, confirm=args.confirm)
        console.print(f"[green]✓ {msg}[/green]" if ok else f"[red]✗ {msg}[/red]")
        return 0 if ok else 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
