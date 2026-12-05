import hashlib
import json
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path
from typing import Any

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

from buds_lab.core.modes import OperatingMode
from buds_lab.platforms.linux.wireplumber import install_experimental_conf, rollback_experimental_conf
from buds_lab.platforms.windows.windows_audio import (
    ALLOWED_REGISTRY_TARGETS,
    AVRCP_CT_KEY,
    BACKUP_SCHEMA_VERSION,
    HKEY_LOCAL_MACHINE,
    HIVE_NAMES,
    MMCSS_BASE,
    NAME_TO_HIVE,
    _compute_integrity,
    create_backup,
    restore_from_backup,
    transactional_apply,
    validate_backup,
)


class FakeRegistryAdapter:
    def __init__(self, fail_on_write: str | None = None, fail_on_delete: str | None = None) -> None:
        self.store: dict[tuple[str, str, str], tuple[str, Any]] = {}
        self.fail_on_write = fail_on_write
        self.fail_on_delete = fail_on_delete

    def seed(self, hive_name: str, key: str, value_name: str, value_type: str, value: Any) -> None:
        self.store[(hive_name, key, value_name)] = (value_type, value)

    def read_entry(self, hive: int, subkey: str, value_name: str, expected_type: str) -> dict:
        hive_name = HIVE_NAMES[hive]
        item = self.store.get((hive_name, subkey, value_name))
        if item is None:
            return {
                "hive": hive_name,
                "key": subkey,
                "value_name": value_name,
                "value_type": expected_type,
                "existed": False,
                "original_value": None,
            }
        vtype, val = item
        if vtype != expected_type:
            raise ValueError(f"Type mismatch: {vtype} != {expected_type}")
        return {
            "hive": hive_name,
            "key": subkey,
            "value_name": value_name,
            "value_type": vtype,
            "existed": True,
            "original_value": val,
        }

    def write_entry(self, hive: int, subkey: str, value_name: str, value_type: str, value: Any) -> None:
        if self.fail_on_write and value_name == self.fail_on_write:
            raise RuntimeError(f"Injected write failure on {value_name}")
        self.store[(HIVE_NAMES[hive], subkey, value_name)] = (value_type, value)

    def delete_value(self, hive: int, subkey: str, value_name: str) -> None:
        if self.fail_on_delete and value_name == self.fail_on_delete:
            raise RuntimeError(f"Injected delete failure on {value_name}")
        self.store.pop((HIVE_NAMES[hive], subkey, value_name), None)


class FakePowerPlanAdapter:
    def __init__(self, fail_on_query: bool = False, fail_on_apply: bool = False) -> None:
        self.scheme_guid = "381b4222-f694-41f0-9685-ff5bb260df2e"
        self.ac = 1
        self.dc = 1
        self.fail_on_query = fail_on_query
        self.fail_on_apply = fail_on_apply

    def query_state(self) -> dict:
        if self.fail_on_query:
            raise RuntimeError("Injected powercfg query failure")
        return {"active_scheme_guid": self.scheme_guid, "usb_suspend_ac": self.ac, "usb_suspend_dc": self.dc}

    def apply_usb_suspend(self, scheme_guid: str, ac_val: int, dc_val: int) -> None:
        if self.fail_on_apply:
            raise RuntimeError("Injected powercfg apply failure")
        self.scheme_guid = scheme_guid
        self.ac = ac_val
        self.dc = dc_val


def _make_full_valid_backup(tmp_dir: Path) -> Path:
    reg = FakeRegistryAdapter()
    reg.seed("HKLM", AVRCP_CT_KEY, "DisableAbsoluteVolume", "REG_DWORD", 0)
    pp = FakePowerPlanAdapter()
    bkp_path, _ = create_backup(tmp_dir / "valid_bkp.json", registry=reg, power_plan=pp)
    return bkp_path


class TestSafetyAndRollback(unittest.TestCase):
    def test_missing_and_corrupt_json_and_checksum_rejected(self) -> None:
        ok, _ = restore_from_backup(Path("nonexistent_backup_12345.json"), dry_run=True)
        self.assertFalse(ok)

        with tempfile.TemporaryDirectory() as tmp:
            bad_json = Path(tmp) / "bad.json"
            bad_json.write_text("{not valid json", encoding="utf-8")
            ok, msg, _ = validate_backup(bad_json)
            self.assertFalse(ok)
            self.assertIn("corrupt", msg.lower())

            valid = _make_full_valid_backup(Path(tmp))
            data = json.loads(valid.read_text(encoding="utf-8"))
            data["integrity_sha256"] = "0000deadbeef"
            valid.write_text(json.dumps(data), encoding="utf-8")
            ok, msg, _ = validate_backup(valid)
            self.assertFalse(ok)
            self.assertIn("checksum", msg.lower())

    def test_schema_rejects_bad_guid_duplicates_missing_nonnull_and_bool_as_dword(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            valid = _make_full_valid_backup(Path(tmp))
            base = json.loads(valid.read_text(encoding="utf-8"))

            # 1. Invalid power plan GUID
            d1 = json.loads(json.dumps(base))
            d1["power_plan"]["active_scheme_guid"] = "not-a-guid"
            d1["integrity_sha256"] = _compute_integrity(d1)
            p1 = Path(tmp) / "bad_guid.json"
            p1.write_text(json.dumps(d1), encoding="utf-8")
            self.assertFalse(validate_backup(p1)[0])

            # 2. Duplicate entries
            d2 = json.loads(json.dumps(base))
            d2["entries"].append(d2["entries"][0])
            d2["integrity_sha256"] = _compute_integrity(d2)
            p2 = Path(tmp) / "dup.json"
            p2.write_text(json.dumps(d2), encoding="utf-8")
            self.assertFalse(validate_backup(p2)[0])

            # 3. existed=False with non-null original_value
            d3 = json.loads(json.dumps(base))
            for e in d3["entries"]:
                if not e["existed"]:
                    e["original_value"] = 1
                    break
            d3["integrity_sha256"] = _compute_integrity(d3)
            p3 = Path(tmp) / "missing_nonnull.json"
            p3.write_text(json.dumps(d3), encoding="utf-8")
            self.assertFalse(validate_backup(p3)[0])

            # 4. bool masquerading as REG_DWORD int
            d4 = json.loads(json.dumps(base))
            for e in d4["entries"]:
                if e["value_name"] == "DisableAbsoluteVolume":
                    e["existed"] = True
                    e["original_value"] = True
                    break
            d4["integrity_sha256"] = _compute_integrity(d4)
            p4 = Path(tmp) / "bool_dword.json"
            p4.write_text(json.dumps(d4), encoding="utf-8")
            self.assertFalse(validate_backup(p4)[0])

    def test_transactional_restore_and_failure_rollback(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            desired_bkp = _make_full_valid_backup(Path(tmp))

            # Current state differs before restore (DisableAbsoluteVolume = 1, plus SystemResponsiveness = 20)
            reg = FakeRegistryAdapter()
            reg.seed("HKLM", AVRCP_CT_KEY, "DisableAbsoluteVolume", "REG_DWORD", 1)
            reg.seed("HKLM", MMCSS_BASE, "SystemResponsiveness", "REG_DWORD", 20)
            pp = FakePowerPlanAdapter()
            pp.ac = 0

            # Successful transactional restore
            ok, msg = restore_from_backup(
                desired_bkp, dry_run=False, confirm=True, registry=reg, power_plan=pp, require_admin_check=False
            )
            self.assertTrue(ok, msg)
            self.assertEqual(reg.store[("HKLM", AVRCP_CT_KEY, "DisableAbsoluteVolume")][1], 0)
            self.assertNotIn(("HKLM", MMCSS_BASE, "SystemResponsiveness"), reg.store)
            self.assertEqual(pp.ac, 1)

            # Inject powercfg failure -> must roll back to pre-restore state (DisableAbsoluteVolume = 1, SystemResponsiveness = 20)
            reg2 = FakeRegistryAdapter()
            reg2.seed("HKLM", AVRCP_CT_KEY, "DisableAbsoluteVolume", "REG_DWORD", 1)
            reg2.seed("HKLM", MMCSS_BASE, "SystemResponsiveness", "REG_DWORD", 20)
            pp2 = FakePowerPlanAdapter(fail_on_apply=True)
            # Allow rollback powercfg apply after initial failure
            orig_apply = pp2.apply_usb_suspend

            def fail_once_apply(g: str, ac: int, dc: int) -> None:
                if pp2.fail_on_apply:
                    pp2.fail_on_apply = False
                    raise RuntimeError("Injected powercfg failure")
                orig_apply(g, ac, dc)

            pp2.apply_usb_suspend = fail_once_apply  # type: ignore
            ok_rb, msg_rb = restore_from_backup(
                desired_bkp, dry_run=False, confirm=True, registry=reg2, power_plan=pp2, require_admin_check=False
            )
            self.assertFalse(ok_rb)
            self.assertIn("ROLLBACK_VERIFIED", msg_rb)
            self.assertEqual(reg2.store[("HKLM", AVRCP_CT_KEY, "DisableAbsoluteVolume")][1], 1)
            self.assertEqual(reg2.store[("HKLM", MMCSS_BASE, "SystemResponsiveness")][1], 20)

    def test_valid_hash_on_non_allowlisted_registry_key_is_rejected(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            bkp = Path(tmp) / "evil_backup.json"
            payload = {
                "schema_version": BACKUP_SCHEMA_VERSION,
                "app_version": "4.0.0",
                "backup_timestamp": "2026-12-04T00:00:00Z",
                "power_plan": {"active_scheme_guid": "381b4222-f694-41f0-9685-ff5bb260df2e", "usb_suspend_ac": 1, "usb_suspend_dc": 1},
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

    def test_release_zip_denylist_and_checksum(self) -> None:
        sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "scripts"))
        from package_release import build_clean_release

        with tempfile.TemporaryDirectory() as tmp:
            out_zip, sha = build_clean_release(Path(tmp) / "test_release.zip", version="4.0.0")
            self.assertEqual(sha, hashlib.sha256(out_zip.read_bytes()).hexdigest())
            with zipfile.ZipFile(out_zip, "r") as zf:
                names = zf.namelist()
                self.assertTrue(any(n.endswith("tests/fixtures/sanitized_traffic_log.txt") for n in names))
                for bad in ("/.git/", "/backups/", "/logs/", "/.idea/", "/.vs/", "local.properties", "research_archive/"):
                    self.assertFalse(any(bad in n for n in names), f"Denylisted item leaked into ZIP: {bad}")

    def test_wireplumber_preserves_and_rolls_back_user_config(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            conf_dir = Path(tmp) / "wp"
            bkp_dir = Path(tmp) / "bkp"
            conf_dir.mkdir()
            user_conf = conf_dir / "51-buds-lab.conf"
            user_conf.write_text("# user custom config\n", encoding="utf-8")
            self.assertFalse(install_experimental_conf(conf_dir, backup_dir=None, confirm=True)[0])
            self.assertTrue(install_experimental_conf(conf_dir, backup_dir=bkp_dir, confirm=True)[0])
            self.assertTrue(rollback_experimental_conf(conf_dir, backup_dir=bkp_dir)[0])
            self.assertEqual(user_conf.read_text(encoding="utf-8"), "# user custom config\n")

    def test_probe_buds_is_quarantined_and_never_imported(self) -> None:
        root = Path(__file__).resolve().parents[1]
        self.assertTrue((root / "research_archive" / "probe_buds.py.disabled").exists())
        self.assertFalse((root / "research_archive" / "probe_buds.py").exists())
        for py_file in (root / "src").rglob("*.py"):
            self.assertNotIn("probe_buds", py_file.read_text(encoding="utf-8", errors="ignore"))


if __name__ == "__main__":
    unittest.main()
