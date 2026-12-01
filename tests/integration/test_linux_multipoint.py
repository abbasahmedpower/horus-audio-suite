import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "src"))

from buds_lab.platforms.linux.multipoint_manager import parse_bluetoothctl_info


class TestLinuxMultipoint(unittest.TestCase):
    def test_parse_bluetoothctl_info_connected_a2dp_and_hfp(self) -> None:
        sample = """Device 54:2F:04:EC:6B:DE (public)
        Name: Redmi Buds 4 Lite
        Paired: yes
        Trusted: yes
        Connected: yes
        UUID: Audio Sink                (0000110b-0000-1000-8000-00805f9b34fb)
        UUID: Handsfree                 (0000111e-0000-1000-8000-00805f9b34fb)
        """
        st = parse_bluetoothctl_info(sample)
        self.assertTrue(st.paired)
        self.assertTrue(st.active_acl)
        self.assertTrue(st.active_a2dp)
        self.assertTrue(st.active_hfp)

    def test_parse_bluetoothctl_info_paired_but_disconnected(self) -> None:
        sample = "Device 54:2F:04:EC:6B:DE\nPaired: yes\nConnected: no\nUUID: Audio Sink\n"
        st = parse_bluetoothctl_info(sample)
        self.assertTrue(st.paired)
        self.assertFalse(st.active_acl)
        self.assertFalse(st.active_a2dp)


if __name__ == "__main__":
    unittest.main()
