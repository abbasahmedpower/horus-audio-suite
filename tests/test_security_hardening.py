import re
import sys
import unittest
from pathlib import Path
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

from buds_lab.monitoring.notification_manager import NotificationManager, _STATIC_TOAST_PS
from buds_lab.platforms.windows.multipoint_manager import inspect_windows_host_link


class TestSecurityHardening(unittest.TestCase):
    def test_toast_never_interpolates_hostile_strings(self) -> None:
        hostile_name = "Buds $(calc.exe)'; Remove-Item C:\\ -Force; <script>"
        captured: dict[str, object] = {}

        def fake_run(argv, **kwargs):
            captured["argv"] = argv
            captured["env"] = kwargs.get("env", {})

            class _Res:
                returncode = 0
                stdout = ""

            return _Res()

        nm = NotificationManager(sound_enabled=False, toast_enabled=True)
        with patch("buds_lab.monitoring.notification_manager.sys.platform", "win32"), patch(
            "buds_lab.monitoring.notification_manager.subprocess.run", side_effect=fake_run
        ), patch("buds_lab.monitoring.notification_manager.threading.Thread") as mock_thread:
            mock_thread.side_effect = lambda target, daemon=True: type(
                "_SyncThread", (), {"start": staticmethod(target)}
            )()
            nm.send_toast(hostile_name, "Battery 10% $(whoami)")

        argv = captured["argv"]
        self.assertEqual(argv[-1], _STATIC_TOAST_PS)
        self.assertNotIn("calc.exe", " ".join(argv))
        self.assertEqual(captured["env"]["HORUS_TOAST_TITLE"], hostile_name)

    def test_windows_multipoint_never_interpolates_hostile_target_name(self) -> None:
        hostile = "Redmi'; Start-Process calc; '"
        seen_cmds: list[list[str]] = []

        def fake_run(argv, **kwargs):
            seen_cmds.append(argv)

            class _Res:
                returncode = 0
                stdout = "[]"

            return _Res()

        with patch("buds_lab.platforms.windows.multipoint_manager.subprocess.run", side_effect=fake_run):
            st = inspect_windows_host_link(target_name=hostile)

        self.assertFalse(st.paired)
        self.assertTrue(len(seen_cmds) == 1)
        self.assertNotIn("Start-Process", " ".join(seen_cmds[0]))

    def test_desktop_gui_disables_arbitrary_code_adapters(self) -> None:
        gui_src = (Path(__file__).resolve().parents[1] / "src" / "buds_lab" / "desktop_gui.py").read_text(
            encoding="utf-8"
        )
        self.assertIn("DeviceAdapterRegistry(allow_code_adapters=False)", gui_src)
        self.assertNotIn("DeviceAdapterRegistry(allow_code_adapters=True)", gui_src)

    def test_gatt_dump_contains_no_unredacted_mac(self) -> None:
        gatt_path = Path(__file__).resolve().parents[1] / "research_archive" / "gatt_dump.txt"
        if gatt_path.exists():
            txt = gatt_path.read_text(encoding="utf-8", errors="ignore")
            self.assertIsNone(re.search(r"([0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}", txt))



if __name__ == "__main__":
    unittest.main()
