import json
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

from buds_lab.core.modes import OperatingMode
from buds_lab.platforms.linux.wireplumber import install_experimental_conf, rollback_experimental_conf
from buds_lab.platforms.windows.windows_audio import restore_from_backup, transactional_apply, validate_backup


class TestSafetyAndRollback(unittest.TestCase):
    def test_missing_backup_blocks_restore(self) -> None:
        ok, msg = restore_from_backup(Path("nonexistent_backup_12345.json"), dry_run=True)
        self.assertFalse(ok)
        self.assertIn("not found", msg.lower())

    def test_corrupt_checksum_blocks_restore(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            bkp = Path(tmp) / "bad_backup.json"
            payload = {
                "schema_version": 3,
                "app_version": "3.0.0",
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
        ok, msg = transactional_apply([], confirm=False)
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


if __name__ == "__main__":
    unittest.main()
