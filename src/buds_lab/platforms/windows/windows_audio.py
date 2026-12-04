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
import secrets
import subprocess
import sys
import winreg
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

PROJECT_ROOT = Path(__file__).resolve().parents[4]
VERSION_FILE = PROJECT_ROOT / "VERSION"
APP_VERSION = VERSION_FILE.read_text(encoding="utf-8").strip() if VERSION_FILE.exists() else "4.0.0"
BACKUP_SCHEMA_VERSION = 4
BACKUPS_DIR = PROJECT_ROOT / "backups"
BACKUP_FILE = BACKUPS_DIR / "windows_v4_backup.json"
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


def generate_unique_backup_path(backups_dir: Path = BACKUPS_DIR) -> Path:
    ts = datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%SZ")
    rand_id = secrets.token_hex(4)
    return backups_dir / f"windows_v4_backup_{ts}_{rand_id}.json"


def validate_apply_targets(targets: list[tuple[int, str, str, str, Any]]) -> tuple[bool, str]:
    """Enforce allowlist, no duplicates, exact types, and safe value bounds BEFORE backup/apply."""
    if not targets:
        return False, "No targets provided for transactional_apply."
    seen: set[tuple[str, str, str]] = set()
    for hive, key, name, vtype, val in targets:
        hive_name = HIVE_NAMES.get(hive)
        if not hive_name:
            return False, f"Unsupported Registry hive: {hive}"
        if (hive_name, key, name, vtype) not in ALLOWED_REGISTRY_TARGETS:
            return False, f"Target not in ALLOWED_REGISTRY_TARGETS: {(hive_name, key, name, vtype)}"
        dedup_key = (hive_name, key, name)
        if dedup_key in seen:
            return False, f"Duplicate target in transaction: {dedup_key}"
        seen.add(dedup_key)

        if vtype == "REG_DWORD":
            if isinstance(val, bool) or not isinstance(val, int):
                return False, f"Expected integer REG_DWORD for {name}, got {type(val).__name__}"
            if name in ("DisableAbsoluteVolume", "AccessibilityMonoMixState") and val not in (0, 1):
                return False, f"{name} out of bounds (allowed: 0 or 1), got {val}"
            if name == "SystemResponsiveness" and not (10 <= val <= 100):
                return False, f"SystemResponsiveness out of bounds (10..100), got {val}"
            if name == "Priority" and not (1 <= val <= 8):
                return False, f"Priority out of bounds (1..8), got {val}"
        elif vtype == "REG_SZ":
            if not isinstance(val, str):
                return False, f"Expected string REG_SZ for {name}, got {type(val).__name__}"
            if name == "Scheduling Category" and val not in ("High", "Medium", "Low"):
                return False, f"Invalid Scheduling Category: {val}"
            if name == "SFIO Priority" and val not in ("High", "Normal", "Low"):
                return False, f"Invalid SFIO Priority: {val}"
    return True, "Targets validated."


def create_backup(backup_path: Path | None = None) -> tuple[Path, dict[str, Any]]:
    """Capture a complete, exclusively-created, integrity-hashed backup of all target Windows settings."""
    target_path = backup_path if backup_path is not None else generate_unique_backup_path()
    entries = [
        read_reg_entry(winreg.HKEY_LOCAL_MACHINE, AVRCP_CT_KEY, "DisableAbsoluteVolume", "REG_DWORD"),
        read_reg_entry(winreg.HKEY_CURRENT_USER, MULTIMEDIA_AUDIO_KEY, "AccessibilityMonoMixState", "REG_DWORD"),
        read_reg_entry(winreg.HKEY_LOCAL_MACHINE, MMCSS_BASE, "SystemResponsiveness", "REG_DWORD"),
        read_reg_entry(winreg.HKEY_LOCAL_MACHINE, f"{MMCSS_BASE}\\Tasks\\Audio", "Priority", "REG_DWORD"),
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
    target_path.parent.mkdir(parents=True, exist_ok=True)
    # Exclusive creation ("x") prevents overwriting an existing backup file
    with open(target_path, "x", encoding="utf-8") as f:
        f.write(json.dumps(payload, indent=2, ensure_ascii=False))
    ok, msg, _ = validate_backup(target_path)
    if not ok:
        raise RuntimeError(f"Post-write backup verification failed: {msg}")
    log_audit_event("BACKUP_CREATE", "SUCCESS", {"path": str(target_path)})
    return target_path, payload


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
        for cmd in (
            ["powercfg", "/setacvalueindex", scheme, USB_SUBGROUP, USB_SUSPEND_SETTING, str(pp["usb_suspend_ac"])],
            ["powercfg", "/setdcvalueindex", scheme, USB_SUBGROUP, USB_SUSPEND_SETTING, str(pp["usb_suspend_dc"])],
            ["powercfg", "/setactive", scheme],
        ):
            proc = subprocess.run(cmd, capture_output=True, text=True, errors="replace")
            if proc.returncode != 0:
                err = f"powercfg failed ({proc.returncode}): {proc.stderr.strip()}"
                log_audit_event("RESTORE", "FAILED", {"reason": err})
                return False, err

        cur_pp = query_power_plan_state()
        if (
            cur_pp.get("active_scheme_guid") != scheme
            or cur_pp.get("usb_suspend_ac") != pp["usb_suspend_ac"]
            or cur_pp.get("usb_suspend_dc") != pp["usb_suspend_dc"]
        ):
            err = "Post-restore Power Plan verification failed."
            log_audit_event("RESTORE", "FAILED", {"reason": err})
            return False, err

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
    backup_path: Path | None = None,
) -> tuple[bool, str]:
    """
    Execute a transactional Registry update:
    1. Validate targets against ALLOWED_REGISTRY_TARGETS, types, duplicates, and bounds BEFORE backup.
    2. Require explicit confirmation & Admin privileges.
    3. Create exclusive & validated backup.
    4. Apply target changes.
    5. Verify postconditions; automatically rollback and verify rollback on failure.
    """
    valid, v_msg = validate_apply_targets(targets)
    if not valid:
        log_audit_event("APPLY", "REJECTED", {"reason": v_msg})
        return False, v_msg
    if not confirm:
        return False, "APPLY mode requires explicit --confirm."
    if not is_admin():
        return False, "Administrator privileges required for APPLY."

    created_backup_path, _ = create_backup(backup_path)
    ok, msg, _ = validate_backup(created_backup_path)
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

        log_audit_event("APPLY", "SUCCESS", {"modified_count": len(targets), "backup": str(created_backup_path)})
        return True, "Changes applied and verified."
    except Exception as exc:
        log_audit_event("APPLY", "FAILED_ROLLING_BACK", {"error": str(exc)})
        rb_ok, rb_msg = restore_from_backup(created_backup_path, dry_run=False, confirm=True)
        if rb_ok:
            log_audit_event("ROLLBACK_VERIFIED", "SUCCESS", {"backup": str(created_backup_path)})
            return False, f"Apply failed ({exc}); ROLLBACK_VERIFIED."
        log_audit_event("ROLLBACK_FAILED", "CRITICAL", {"error": rb_msg, "backup": str(created_backup_path)})
        return False, f"Apply failed ({exc}); ROLLBACK_FAILED ({rb_msg})."


def main() -> int:
    parser = argparse.ArgumentParser(description="HORUS V3 Transaction-Safe Windows Audio/Bluetooth Module.")
    sub = parser.add_subparsers(dest="cmd", required=True)

    p_bkp = sub.add_parser("backup", help="Create and validate a unique Windows backup.")
    p_bkp.add_argument("--path", type=Path, default=None)

    p_val = sub.add_parser("validate-backup", help="Validate an existing backup file.")
    p_val.add_argument("--path", type=Path, required=True)

    p_res = sub.add_parser("restore", help="Dry-run or execute restore from validated backup.")
    p_res.add_argument("--path", type=Path, default=None)
    p_res.add_argument("--execute", action="store_true", help="Actually execute restore (default is dry-run).")
    p_res.add_argument("--confirm", action="store_true", help="Explicit confirmation for restore execution.")

    args = parser.parse_args()
    if args.cmd == "backup":
        bkp_path, _ = create_backup(args.path)
        ok, msg, _ = validate_backup(bkp_path)
        console.print(f"[green]✓ {msg}[/green] ({bkp_path})" if ok else f"[red]{msg}[/red]")
        return 0 if ok else 1
    if args.cmd == "validate-backup":
        ok, msg, _ = validate_backup(args.path)
        console.print(f"[green]✓ {msg}[/green]" if ok else f"[red]✗ {msg}[/red]")
        return 0 if ok else 1
    if args.cmd == "restore":
        target = args.path
        if target is None:
            candidates = sorted(BACKUPS_DIR.glob("windows_v4_backup_*.json"), reverse=True)
            if not candidates:
                console.print("[red]✗ No backup files found in backups/.[/red]")
                return 1
            target = candidates[0]
        ok, msg = restore_from_backup(target, dry_run=not args.execute, confirm=args.confirm)
        console.print(f"[green]✓ {msg}[/green]" if ok else f"[red]✗ {msg}[/red]")
        return 0 if ok else 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
