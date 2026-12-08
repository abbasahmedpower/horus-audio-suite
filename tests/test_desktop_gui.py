import sys
import tkinter as tk
import unittest
from pathlib import Path
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

from buds_lab.desktop_gui import HorusDesktopApp
from buds_lab.core.multipoint_orchestrator import HostLinkState


class TestDesktopGui(unittest.TestCase):
    def test_desktop_gui_launches_switches_presets_and_languages(self) -> None:
        fake_state = HostLinkState(
            host_id="windows_host",
            os_name="Windows",
            paired=True,
            remembered=True,
            active_acl=True,
            active_a2dp=True,
            active_hfp=True,
        )
        root = tk.Tk()
        try:
            with patch(
                "buds_lab.platforms.windows.multipoint_manager.inspect_windows_host_link",
                return_value=fake_state,
            ):
                app = HorusDesktopApp(root)
                app.preset_var.set("Controlled Bass")
                app._apply_preset()
                self.assertIn("Preamp:", app.apo_preview.get("1.0", "end"))

                app.maxboost_enabled_var.set(True)
                app.maxboost_percent_var.set(50)
                app._update_maxboost_state()
                self.assertIn("REQUESTED (+32.0 dB, 50%)", app.maxboost_status_var.get())
                self.assertIn("System-wide Windows APO: NOT ACTIVE", app.maxboost_status_var.get())

                app.lang_ar.set(True)
                app._apply_language()
                self.assertEqual(app.nb.tab(0, "text"), "الرئيسية")
                self.assertEqual(app.nb.tab(5, "text"), "المعمل الهندسي")
                self.assertIn("SIMULATED", app.lab_output.get("1.0", "end"))

                app.dark_mode.set(False)
                app._apply_theme()
                root.update()
                app.shutdown()
        finally:
            try:
                root.destroy()
            except tk.TclError:
                pass


if __name__ == "__main__":
    unittest.main()
