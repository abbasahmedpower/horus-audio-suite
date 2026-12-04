"""
HORUS V4.0.0 Transaction-Safe Windows Backup, Apply, and Restore Module.

Implements:
- Cross-platform RegistryAdapter / PowerPlanAdapter abstraction (runs pure validation
  & failure-injection tests on Linux as well as Windows).
- Fail-closed Registry type preservation (never coerces unknown types to REG_SZ).
- Strict schema, allowlist, duplicate, bounds, power-plan GUID, and full-payload SHA-256 validation.
- Transactional restore: captures pre-restore snapshot, applies desired snapshot, verifies every
  Registry & power setting postcondition, rolls back on any error, and verifies rollback.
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
from datetime import datetime, timezone
from pathlib import Path
from typing import Any, Protocol

try:
    import winreg  # type: ignore
except ImportError:  # Linux / non-Windows test hosts
    winreg = None  # type: ignore

from rich.console import Console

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

HKEY_LOCAL_MACHINE = winreg.HKEY_LOCAL_MACHINE if winreg else 0x80000002
HKEY_CURRENT_USER = winreg.HKEY_CURRENT_USER if winreg else 0x80000001

AVRCP_CT_KEY = r"SYSTEM\CurrentControlSet\Control\Bluetooth\Audio\AVRCP\CT"
MULTIMEDIA_AUDIO_KEY = r"Software\Microsoft\Multimedia\Audio"
MMCSS_BASE = r"SOFTWARE\Microsoft\Windows NT\CurrentVersion\Multimedia\SystemProfile"
USB_SUBGROUP = "2a737441-1930-4402-8d77-b2bebba308a3"
USB_SUSPEND_SETTING = "48e6b7a6-50f5-4782-a5d4-53bb8f07e226"

GUID_RE = re.compile(r"^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

HIVE_NAMES = {
    HKEY_LOCAL_MACHINE: "HKLM",
    HKEY_CURRENT_USER: "HKCU",
}
NAME_TO_HIVE = {v: k for k, v in HIVE_NAMES.items()}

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

ALLOWED_VALUE_BOUNDS: dict[tuple[str, str, str], Any] = {
    ("HKLM", AVRCP_CT_KEY, "DisableAbsoluteVolume"): {0, 1},
    ("HKCU", MULTIMEDIA_AUDIO_KEY, "AccessibilityMonoMixState"): {0, 1},
    ("HKLM", MMCSS_BASE, "SystemResponsiveness"): set(range(0, 101)),
    ("HKLM", f"{MMCSS_BASE}\\Tasks\\Audio", "Priority"): set(range(1, 9)),
    ("HKLM", f"{MMCSS_BASE}\\Tasks\\Audio", "Scheduling Category"): {"Low", "Medium", "High"},
    ("HKLM", f"{MMCSS_BASE}\\Tasks\\Audio", "SFIO Priority"): {"Low", "Normal", "High"},
    ("HKLM", f"{MMCSS_BASE}\\Tasks\\Games", "Priority"): set(range(1, 9)),
    ("HKLM", f"{MMCSS_BASE}\\Tasks\\Games", "Scheduling Category"): {"Low", "Medium", "High"},
    ("HKLM", f"{MMCSS_BASE}\\Tasks\\Games", "SFIO Priority"): {"Low", "Normal", "High"},
}


class RegistryAdapter(Protocol):
    def read_entry(self, hive: int, subkey: str, value_name: str, expected_type: str) -> dict[str, Any]: ...
    def write_entry(self, hive: int, subkey: str, value_name: str, value_type: str, value: Any) -> None: ...
    def delete_value(self, hive: int, subkey: str, value_name: str) -> None: ...


class PowerPlanAdapter(Protocol):
    def query_state(self) -> dict[str, Any]: ...
    def apply_usb_suspend(self, scheme_guid: str, ac_val: int, dc_val: int) -> None: ...


class WinRegAdapter:
    """Real Windows Registry adapter with fail-closed type checks."""

    def read_entry(self, hive: int, subkey: str, value_name: str, expected_type: str) -> dict[str, Any]:
        if winreg is None:
            raise RuntimeError("winreg is unavailable on non-Windows hosts.")
        hive_name = HIVE_NAMES[hive]
        try:
            with winreg.OpenKey(hive, subkey, 0, winreg.KEY_READ) as k:
                val, reg_type = winreg.QueryValueEx(k, value_name)
                if reg_type == winreg.REG_DWORD:
                    type_str = "REG_DWORD"
                elif reg_type == winreg.REG_SZ:
                    type_str = "REG_SZ"
                else:
                    raise ValueError(f"Unsupported Registry type {reg_type} for {hive_name}\\{subkey}\\{value_name}")
                if type_str != expected_type:
                    raise ValueError(f"Type mismatch for {hive_name}\\{subkey}\\{value_name}: got {type_str}, expected {expected_type}")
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

    def write_entry(self, hive: int, subkey: str, value_name: str, value_type: str, value: Any) -> None:
        if winreg is None:
            raise RuntimeError("winreg is unavailable on non-Windows hosts.")
        with winreg.CreateKey(hive, subkey) as k:
            if value_type == "REG_DWORD":
                if isinstance(value, bool) or not isinstance(value, int):
                    raise TypeError(f"REG_DWORD requires int, got {type(value).__name__}")
                winreg.SetValueEx(k, value_name, 0, winreg.REG_DWORD, value)
            elif value_type == "REG_SZ":
                if not isinstance(value, str):
                    raise TypeError(f"REG_SZ requires str, got {type(value).__name__}")
                winreg.SetValueEx(k, value_name, 0, winreg.REG_SZ, value)
            else:
                raise ValueError(f"Unsupported Registry value_type: {value_type}")

    def delete_value(self, hive: int, subkey: str, value_name: str) -> None:
        if winreg is None:
            raise RuntimeError("winreg is unavailable on non-Windows hosts.")
        try:
            with winreg.OpenKey(hive, subkey, 0, winreg.KEY_SET_VALUE) as k:
                winreg.DeleteValue(k, value_name)
        except FileNotFoundError:
            pass


class WindowsPowerPlanAdapter:
    """Real Windows powercfg adapter that fails closed on non-zero exit codes or unparseable output."""

    def query_state(self) -> dict[str, Any]:
        active_proc = subprocess.run(["powercfg", "/getactivescheme"], capture_output=True, text=True, errors="replace")
        if active_proc.returncode != 0:
            raise RuntimeError(f"powercfg /getactivescheme failed ({active_proc.returncode}): {active_proc.stderr.strip()}")
        guid_match = re.search(r"([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})", active_proc.stdout)
        if not guid_match:
            raise RuntimeError("Failed to parse active power scheme GUID (possible localized or empty powercfg output).")
        scheme_guid = guid_match.group(1)

        q_proc = subprocess.run(
            ["powercfg", "/q", scheme_guid, USB_SUBGROUP, USB_SUSPEND_SETTING],
            capture_output=True,
            text=True,
            errors="replace",
        )
        if q_proc.returncode != 0:
            raise RuntimeError(f"powercfg /q failed ({q_proc.returncode}): {q_proc.stderr.strip()}")

        hex_indices = re.findall(r":\s*0x([0-9a-fA-F]+)", q_proc.stdout)
        if len(hex_indices) < 2:
            raise RuntimeError("Failed to parse AC/DC USB Selective Suspend indices from powercfg output.")
        ac_val = int(hex_indices[-2], 16)
        dc_val = int(hex_indices[-1], 16)
        if ac_val not in (0, 1) or dc_val not in (0, 1):
            raise RuntimeError(f"Unexpected USB Selective Suspend values: AC={ac_val}, DC={dc_val}")

        return {
            "active_scheme_guid": scheme_guid,
            "usb_suspend_ac": ac_val,
            "usb_suspend_dc": dc_val,
        }

    def apply_usb_suspend(self, scheme_guid: str, ac_val: int, dc_val: int) -> None:
        if not GUID_RE.match(scheme_guid):
            raise ValueError(f"Invalid power scheme GUID: {scheme_guid}")
        if ac_val not in (0, 1) or dc_val not in (0, 1):
            raise ValueError(f"Invalid USB suspend AC/DC values: {ac_val}, {dc_val}")
        for args in (
            ["powercfg", "/setacvalueindex", scheme_guid, USB_SUBGROUP, USB_SUSPEND_SETTING, str(ac_val)],
            ["powercfg", "/setdcvalueindex", scheme_guid, USB_SUBGROUP, USB_SUSPEND_SETTING, str(dc_val)],
            ["powercfg", "/setactive", scheme_guid],
        ):
            proc = subprocess.run(args, capture_output=True, text=True, errors="replace")
            if proc.returncode != 0:
                raise RuntimeError(f"{' '.join(args)} failed ({proc.returncode}): {proc.stderr.strip()}")


def is_admin() -> bool:
    if sys.platform != "win32":
        return False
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
    body = {k: v for k, v in payload.items() if k != "integrity_sha256"}
    canonical = json.dumps(body, sort_keys=True, ensure_ascii=False).encode("utf-8")
    return hashlib.sha256(canonical).hexdigest()


def generate_unique_backup_path(backups_dir: Path = BACKUPS_DIR) -> Path:
    ts = datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%SZ")
    rand_id = secrets.token_hex(4)
    return backups_dir / f"windows_v4_backup_{ts}_{rand_id}.json"


def _validate_value_bounds(hive_name: str, key: str, value_name: str, value_type: str, value: Any) -> tuple[bool, str]:
    if value_type == "REG_DWORD":
        if isinstance(value, bool) or not isinstance(value, int):
            return False, f"REG_DWORD requires int (not bool), got {type(value).__name__} for {value_name}"
    elif value_type == "REG_SZ":
        if not isinstance(value, str):
            return False, f"REG_SZ requires str, got {type(value).__name__} for {value_name}"
    else:
        return False, f"Unsupported value_type {value_type}"

    allowed = ALLOWED_VALUE_BOUNDS.get((hive_name, key, value_name))
    if allowed is not None and value not in allowed:
        return False, f"Out-of-bounds value {value!r} for {hive_name}\\{key}\\{value_name}"
    return True, "OK"


def validate_apply_targets(targets: list[tuple[int, str, str, str, Any]]) -> tuple[bool, str]:
    if not targets:
        return False, "No targets provided for transactional_apply."
    seen: set[tuple[str, str, str]] = set()
    for hive, subkey, value_name, value_type, value in targets:
        hive_name = HIVE_NAMES.get(hive)
        if not hive_name:
            return False, f"Unsupported Registry hive: {hive}"
        if (hive_name, subkey, value_name, value_type) not in ALLOWED_REGISTRY_TARGETS:
            return False, f"Target not in ALLOWED_REGISTRY_TARGETS: {(hive_name, subkey, value_name, value_type)}"
        ident = (hive_name, subkey, value_name)
        if ident in seen:
            return False, f"Duplicate target in transaction: {ident}"
        seen.add(ident)
        ok, err = _validate_value_bounds(hive_name, subkey, value_name, value_type, value)
        if not ok:
            return False, err
    return True, "Targets validated."


def capture_snapshot(
    registry: RegistryAdapter | None = None,
    power_plan: PowerPlanAdapter | None = None,
) -> dict[str, Any]:
    reg = registry or WinRegAdapter()
    pp = power_plan or WindowsPowerPlanAdapter()
    entries = [
        reg.read_entry(NAME_TO_HIVE[hive_name], key, val_name, val_type)
        for hive_name, key, val_name, val_type in sorted(ALLOWED_REGISTRY_TARGETS)
    ]
    payload: dict[str, Any] = {
        "schema_version": BACKUP_SCHEMA_VERSION,
        "app_version": APP_VERSION,
        "windows_version": platform.platform(),
        "backup_timestamp": datetime.now(timezone.utc).isoformat(),
        "power_plan": pp.query_state(),
        "entries": entries,
    }
    payload["integrity_sha256"] = _compute_integrity(payload)
    return payload


def create_backup(
    backup_path: Path | None = None,
    registry: RegistryAdapter | None = None,
    power_plan: PowerPlanAdapter | None = None,
) -> tuple[Path, dict[str, Any]]:
    target_path = backup_path or generate_unique_backup_path()
    payload = capture_snapshot(registry=registry, power_plan=power_plan)
    target_path.parent.mkdir(parents=True, exist_ok=True)
    with open(target_path, "x", encoding="utf-8") as f:
        f.write(json.dumps(payload, indent=2, ensure_ascii=False))
    ok, msg, _ = validate_backup(target_path, require_full_coverage=True)
    if not ok:
        raise RuntimeError(f"Post-write backup verification failed: {msg}")
    log_audit_event("BACKUP_CREATE", "SUCCESS", {"path": str(target_path)})
    return target_path, payload


def validate_power_plan(pp: Any) -> tuple[bool, str]:
    if not isinstance(pp, dict):
        return False, "power_plan must be a dict."
    guid = pp.get("active_scheme_guid")
    if not isinstance(guid, str) or not GUID_RE.match(guid):
        return False, f"Invalid power_plan active_scheme_guid: {guid!r}"
    ac = pp.get("usb_suspend_ac")
    dc = pp.get("usb_suspend_dc")
    if isinstance(ac, bool) or ac not in (0, 1) or isinstance(dc, bool) or dc not in (0, 1):
        return False, f"Invalid power_plan usb_suspend_ac/dc values: AC={ac!r}, DC={dc!r}"
    return True, "OK"


def validate_backup(backup_path: Path = BACKUP_FILE, require_full_coverage: bool = True) -> tuple[bool, str, dict[str, Any] | None]:
    if not backup_path.exists():
        return False, f"Backup file not found: {backup_path}", None
    try:
        data = json.loads(backup_path.read_text(encoding="utf-8"))
    except Exception as exc:
        return False, f"Corrupt backup JSON: {exc}", None

    if not isinstance(data, dict) or data.get("schema_version") != BACKUP_SCHEMA_VERSION:
        return False, "Invalid or unsupported backup schema_version.", None
    for req in ("app_version", "entries", "power_plan", "integrity_sha256", "backup_timestamp"):
        if req not in data:
            return False, f"Missing required backup field: {req}", None

    if data["integrity_sha256"] != _compute_integrity(data):
        return False, "Backup integrity checksum mismatch (file modified or corrupted).", None

    pp_ok, pp_msg = validate_power_plan(data["power_plan"])
    if not pp_ok:
        return False, pp_msg, None

    entries = data["entries"]
    if not isinstance(entries, list) or not entries:
        return False, "Backup contains no registry entries.", None

    seen_targets: set[tuple[str, str, str, str]] = set()
    for entry in entries:
        if not isinstance(entry, dict):
            return False, "Backup entry must be an object.", None
        if not all(k in entry for k in ("hive", "key", "value_name", "value_type", "existed", "original_value")):
            return False, f"Malformed registry entry in backup: {entry}", None
        if not isinstance(entry["existed"], bool):
            return False, f"Entry 'existed' must be bool: {entry}", None

        target = (entry["hive"], entry["key"], entry["value_name"], entry["value_type"])
        if target not in ALLOWED_REGISTRY_TARGETS:
            return False, f"Registry target not in allowlist: {target}", None
        if target in seen_targets:
            return False, f"Duplicate Registry target in backup: {target}", None
        seen_targets.add(target)

        if not entry["existed"]:
            if entry["original_value"] is not None:
                return False, f"Missing value must have original_value=null: {target}", None
        else:
            if entry["original_value"] is None:
                return False, f"Existing value must have non-null original_value: {target}", None
            b_ok, b_msg = _validate_value_bounds(
                entry["hive"], entry["key"], entry["value_name"], entry["value_type"], entry["original_value"]
            )
            if not b_ok:
                return False, b_msg, None

    if require_full_coverage and seen_targets != ALLOWED_REGISTRY_TARGETS:
        missing = sorted(ALLOWED_REGISTRY_TARGETS - seen_targets)
        return False, f"Incomplete backup coverage; missing targets: {missing}", None

    return True, "Backup validated successfully.", data


def _apply_snapshot_and_verify(
    data: dict[str, Any],
    reg: RegistryAdapter,
    pp: PowerPlanAdapter,
) -> tuple[bool, str]:
    for e in data["entries"]:
        hive = NAME_TO_HIVE[e["hive"]]
        if e["existed"]:
            reg.write_entry(hive, e["key"], e["value_name"], e["value_type"], e["original_value"])
        else:
            reg.delete_value(hive, e["key"], e["value_name"])

    pp_data = data["power_plan"]
    pp.apply_usb_suspend(pp_data["active_scheme_guid"], pp_data["usb_suspend_ac"], pp_data["usb_suspend_dc"])

    for e in data["entries"]:
        hive = NAME_TO_HIVE[e["hive"]]
        current = reg.read_entry(hive, e["key"], e["value_name"], e["value_type"])
        if current["existed"] != e["existed"] or (e["existed"] and current["original_value"] != e["original_value"]):
            return False, f"Postcondition verification failed for {e['hive']}\\{e['key']}\\{e['value_name']}"

    cur_pp = pp.query_state()
    if (
        cur_pp.get("active_scheme_guid") != pp_data["active_scheme_guid"]
        or cur_pp.get("usb_suspend_ac") != pp_data["usb_suspend_ac"]
        or cur_pp.get("usb_suspend_dc") != pp_data["usb_suspend_dc"]
    ):
        return False, f"Power plan verification failed: got {cur_pp}, expected {pp_data}"
    return True, "Verified."


def restore_from_backup(
    backup_path: Path = BACKUP_FILE,
    dry_run: bool = True,
    confirm: bool = False,
    registry: RegistryAdapter | None = None,
    power_plan: PowerPlanAdapter | None = None,
    require_admin_check: bool = True,
) -> tuple[bool, str]:
    ok, msg, data = validate_backup(backup_path)
    if not ok or data is None:
        log_audit_event("RESTORE", "BLOCKED", {"reason": msg})
        return False, msg

    if dry_run:
        log_audit_event("RESTORE_DRY_RUN", "SUCCESS", {"entries": len(data["entries"])})
        return True, f"Dry-run completed ({len(data['entries'])} entries)."

    if not confirm:
        return False, "Restore execution requires explicit --confirm."
    if require_admin_check and not is_admin():
        return False, "Administrator privileges are required to restore HKLM settings."

    reg = registry or WinRegAdapter()
    pp = power_plan or WindowsPowerPlanAdapter()

    try:
        pre_restore = capture_snapshot(registry=reg, power_plan=pp)
    except Exception as exc:
        log_audit_event("RESTORE", "BLOCKED", {"reason": f"Pre-restore capture failed: {exc}"})
        return False, f"Pre-restore snapshot capture failed: {exc}"

    try:
        v_ok, v_msg = _apply_snapshot_and_verify(data, reg, pp)
        if not v_ok:
            raise RuntimeError(v_msg)
        log_audit_event("RESTORE", "SUCCESS", {"backup": str(backup_path)})
        return True, "Restore completed and all postconditions verified."
    except Exception as apply_exc:
        try:
            rb_ok, rb_msg = _apply_snapshot_and_verify(pre_restore, reg, pp)
            if rb_ok:
                log_audit_event("RESTORE_ROLLBACK", "ROLLBACK_VERIFIED", {"error": str(apply_exc)})
                return False, f"Restore failed ({apply_exc}); ROLLBACK_VERIFIED to pre-restore state."
            log_audit_event("RESTORE_ROLLBACK", "ROLLBACK_FAILED", {"error": str(apply_exc), "rollback_error": rb_msg})
            return False, f"Restore failed ({apply_exc}); ROLLBACK_FAILED ({rb_msg})."
        except Exception as rb_exc:
            log_audit_event("RESTORE_ROLLBACK", "ROLLBACK_FAILED", {"error": str(apply_exc), "rollback_error": str(rb_exc)})
            return False, f"Restore failed ({apply_exc}); ROLLBACK_FAILED ({rb_exc})."


def transactional_apply(
    targets: list[tuple[int, str, str, str, Any]],
    confirm: bool = False,
    backup_path: Path | None = None,
    registry: RegistryAdapter | None = None,
    power_plan: PowerPlanAdapter | None = None,
    require_admin_check: bool = True,
) -> tuple[bool, str]:
    valid, v_msg = validate_apply_targets(targets)
    if not valid:
        log_audit_event("APPLY", "REJECTED", {"reason": v_msg})
        return False, v_msg
    if not confirm:
        return False, "Apply requires explicit --confirm."
    if require_admin_check and not is_admin():
        return False, "Administrator privileges are required to modify HKLM settings."

    reg = registry or WinRegAdapter()
    pp = power_plan or WindowsPowerPlanAdapter()
    actual_backup_path, pre_apply = create_backup(backup_path=backup_path, registry=reg, power_plan=pp)

    try:
        for hive, subkey, value_name, value_type, value in targets:
            reg.write_entry(hive, subkey, value_name, value_type, value)
            current = reg.read_entry(hive, subkey, value_name, value_type)
            if not current["existed"] or current["original_value"] != value:
                raise RuntimeError(f"Postcondition mismatch for {subkey}\\{value_name}")
        log_audit_event("APPLY", "SUCCESS", {"count": len(targets), "backup": str(actual_backup_path)})
        return True, f"Transactional apply succeeded ({len(targets)} changes verified)."
    except Exception as exc:
        rb_ok, rb_msg = restore_from_backup(
            actual_backup_path, dry_run=False, confirm=True, registry=reg, power_plan=pp, require_admin_check=require_admin_check
        )
        status = "ROLLBACK_VERIFIED" if rb_ok else "ROLLBACK_FAILED"
        log_audit_event("APPLY_ROLLBACK", status, {"error": str(exc), "rollback_msg": rb_msg})
        return False, f"Apply failed ({exc}); {status}: {rb_msg}"


def main() -> int:
    parser = argparse.ArgumentParser(description="Transaction-safe Windows Audio & Bluetooth Backup/Restore.")
    sub = parser.add_subparsers(dest="cmd", required=True)
    p_bkp = sub.add_parser("backup", help="Create a validated unique snapshot backup.")
    p_bkp.add_argument("--out", type=Path, default=None)
    p_val = sub.add_parser("validate-backup", help="Validate backup integrity and schema.")
    p_val.add_argument("--backup", type=Path, default=BACKUP_FILE)
    p_rst = sub.add_parser("restore", help="Restore from a validated backup (dry-run by default).")
    p_rst.add_argument("--backup", type=Path, default=BACKUP_FILE)
    p_rst.add_argument("--execute", action="store_true")
    p_rst.add_argument("--confirm", action="store_true")

    args = parser.parse_args()
    if args.cmd == "backup":
        path, _ = create_backup(args.out)
        console.print(f"[green]✓ Backup created and validated: {path}[/green]")
        return 0
    if args.cmd == "validate-backup":
        ok, msg, _ = validate_backup(args.backup)
        console.print(f"[{'green' if ok else 'red'}]{msg}[/]")
        return 0 if ok else 1

    ok, msg = restore_from_backup(args.backup, dry_run=not args.execute, confirm=args.confirm)
    console.print(f"[{'green' if ok else 'red'}]{msg}[/]")
    return 0 if ok else 1


if __name__ == "__main__":
    raise SystemExit(main())
