import sys
import unittest
from pathlib import Path
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "src"))

from buds_lab.platforms.windows.multipoint_manager import inspect_windows_host_link


class TestWindowsMultipoint(unittest.TestCase):
    def test_inspect_windows_host_link_parses_profiles(self) -> None:
        mock_devs = [
            {"Status": "OK", "Class": "Bluetooth", "FriendlyName": "Redmi Buds 4 Lite", "InstanceId": "BTHENUM\\DEV_1", "IsConnected": True},
            {"Status": "OK", "Class": "AudioEndpoint", "FriendlyName": "Headphones (Redmi Buds 4 Lite Stereo)", "InstanceId": "SWD\\1", "IsConnected": True},
            {"Status": "OK", "Class": "AudioEndpoint", "FriendlyName": "Headset (Redmi Buds 4 Lite Hands-Free AG Audio)", "InstanceId": "SWD\\2", "IsConnected": False},
        ]
        with patch("buds_lab.platforms.windows.multipoint_manager._run_ps_json", return_value=mock_devs):
            st = inspect_windows_host_link("Redmi Buds 4 Lite")
        self.assertTrue(st.paired)
        self.assertTrue(st.active_acl)
        self.assertTrue(st.active_a2dp)
        self.assertFalse(st.active_hfp)

    def test_inspect_windows_host_link_handles_disconnected(self) -> None:
        with patch("buds_lab.platforms.windows.multipoint_manager._run_ps_json", return_value=[]):
            st = inspect_windows_host_link("Redmi Buds 4 Lite")
        self.assertFalse(st.paired)
        self.assertFalse(st.active_acl)


if __name__ == "__main__":
    unittest.main()
