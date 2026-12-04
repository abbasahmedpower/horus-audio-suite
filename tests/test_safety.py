import json
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

from buds_lab.core.modes import OperatingMode
from buds_lab.platforms.linux.wireplumber import install_experimental_conf, rollback_experimental_conf
from buds_lab.platforms.windows.windows_audio import (
    AVRCP_CT_KEY,
    BACKUP_SCHEMA_VERSION,
    MMCSS_BASE,
    _compute_integrity,
    restore_from_backup,
    transactional_apply,
    validate_apply_targets,
    validate_backup,
)


class TestSafetyAndRollback(unittest.TestCase):
    def test_missing_backup_blocks_restore(self) -> None:
        ok, msg = restore_from_backup(Path("nonexistent_backup_12345.json"), dry_run=True)
        self.assertFalse(ok)
        self.assertIn("not found", msg.lower())

    def test_corrupt_checksum_blocks_restore(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            bkp = Path(tmp) / "bad_backup.json"
            payload = {
                "schema_version": BACKUP_SCHEMA_VERSION,
                "app_version": "4.0.0",
                "backup_timestamp": "2026-12-01T00:00:00Z",
                "power_plan": {"active_scheme_guid": None, "usb_suspend_ac": 1, "usb_suspend_dc": 1},
                "entries": [
                    {
                        "hive": "HKCU",
                        "key": "Software\\Test",
                        "value_name": "Val",
                        "value_type": "REG_DWORD",
                        "existed": False,
                        "original_value": None,
                    }
                ],
                "integrity_sha256": "0000deadbeef",
            }
            bkp.write_text(json.dumps(payload), encoding="utf-8")
            ok, msg, _ = validate_backup(bkp)
            self.assertFalse(ok)
            self.assertIn("checksum", msg.lower())

    def test_apply_requires_confirm(self) -> None:
        import winreg

        ok, msg = transactional_apply([(winreg.HKEY_LOCAL_MACHINE, AVRCP_CT_KEY, "DisableAbsoluteVolume", "REG_DWORD", 0)], confirm=False)
        self.assertFalse(ok)
        self.assertIn("confirm", msg.lower())

    def test_wireplumber_preserves_and_rolls_back_user_config(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            conf_dir = Path(tmp) / "wp"
            bkp_dir = Path(tmp) / "bkp"
            conf_dir.mkdir()
            user_conf = conf_dir / "51-buds-lab.conf"
            user_conf.write_text("# user custom config\n", encoding="utf-8")

            # Refuses overwrite without backup_dir
            ok_no_bkp, _ = install_experimental_conf(conf_dir, backup_dir=None, confirm=True)
            self.assertFalse(ok_no_bkp)

            # Backs up and installs, then rolls back to exact original user config
            ok_inst, _ = install_experimental_conf(conf_dir, backup_dir=bkp_dir, confirm=True)
            self.assertTrue(ok_inst)
            self.assertIn("bluez5.enable-sbc-xq", user_conf.read_text(encoding="utf-8"))

            ok_rb, _ = rollback_experimental_conf(conf_dir, backup_dir=bkp_dir)
            self.assertTrue(ok_rb)
            self.assertEqual(user_conf.read_text(encoding="utf-8"), "# user custom config\n")

    def test_default_mode_enum(self) -> None:
        self.assertEqual(OperatingMode.AUDIT.value, "AUDIT")

    def test_valid_hash_on_non_allowlisted_registry_key_is_rejected(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            bkp = Path(tmp) / "evil_backup.json"
            payload = {
                "schema_version": BACKUP_SCHEMA_VERSION,
                "app_version": "4.0.0",
                "backup_timestamp": "2026-12-04T00:00:00Z",
                "power_plan": {"active_scheme_guid": None, "usb_suspend_ac": 1, "usb_suspend_dc": 1},
                "entries": [
                    {
                        "hive": "HKLM",
                        "key": "SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\Run",
                        "value_name": "EvilPersistence",
                        "value_type": "REG_SZ",
                        "existed": False,
                        "original_value": "calc.exe",
                    }
                ],
            }
            payload["integrity_sha256"] = _compute_integrity(payload)
            bkp.write_text(json.dumps(payload), encoding="utf-8")
            ok, msg, _ = validate_backup(bkp)
            self.assertFalse(ok)
            self.assertIn("allowlist", msg.lower())

    def test_probe_buds_is_quarantined_and_never_imported(self) -> None:
        root = Path(__file__).resolve().parents[1]
        self.assertTrue((root / "research_archive" / "probe_buds.py.disabled").exists())
        self.assertFalse((root / "research_archive" / "probe_buds.py").exists())
        for py_file in (root / "src").rglob("*.py"):
            content = py_file.read_text(encoding="utf-8", errors="ignore")
            self.assertNotIn("probe_buds", content)

    def test_transactional_apply_enforces_allowlist_types_duplicates_and_bounds(self) -> None:
        import winreg

        # Non-allowlisted key rejected before backup
        ok, msg = transactional_apply([(winreg.HKEY_LOCAL_MACHINE, "SOFTWARE\\Evil", "X", "REG_DWORD", 1)], confirm=True)
        self.assertFalse(ok)
        self.assertIn("allowed_registry_targets", msg.lower())

        # Wrong type rejected
        ok, msg = validate_apply_targets([(winreg.HKEY_LOCAL_MACHINE, AVRCP_CT_KEY, "DisableAbsoluteVolume", "REG_DWORD", "0")])
        self.assertFalse(ok)

        # Out-of-bounds rejected
        ok, msg = validate_apply_targets([(winreg.HKEY_LOCAL_MACHINE, AVRCP_CT_KEY, "DisableAbsoluteVolume", "REG_DWORD", 99)])
        self.assertFalse(ok)

        # Duplicates rejected
        dup = (winreg.HKEY_LOCAL_MACHINE, MMCSS_BASE, "SystemResponsiveness", "REG_DWORD", 10)
        ok, msg = validate_apply_targets([dup, dup])
        self.assertFalse(ok)


if __name__ == "__main__":
    unittest.main()
