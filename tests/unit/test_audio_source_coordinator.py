import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "src"))

from buds_lab.core.capability_registry import CapabilityRegistry
from buds_lab.core.multipoint_orchestrator import (
    ConnectionProfileName,
    HostLinkState,
    MultipointOrchestrator,
    SavedConnectionProfile,
)


class TestAudioSourceCoordinator(unittest.TestCase):
    def test_call_arrival_pauses_and_resumes_computer_media(self) -> None:
        paused = []
        resumed = []
        reg = CapabilityRegistry()
        prof = SavedConnectionProfile(ConnectionProfileName.ANDROID_WINDOWS, "android_1", "windows_host")
        orch = MultipointOrchestrator(
            reg,
            prof,
            pause_media_cb=lambda: paused.append(True) or True,
            resume_media_cb=lambda: resumed.append(True) or True,
        )
        orch.update_host_state(HostLinkState("windows_host", "Windows", paired=True, active_acl=True, active_a2dp=True, media_playing=True))
        orch.update_host_state(HostLinkState("android_1", "Android", paired=True))

        # Incoming call pauses computer media once; duplicate call events don't double-pause
        r1 = orch.on_incoming_call("android_1")
        r2 = orch.on_incoming_call("android_1")
        self.assertEqual(r1, "MEDIA_PAUSED_CALL_PRIORITY")
        self.assertEqual(r2, "CALL_PRIORITY_ACTIVE")
        self.assertEqual(len(paused), 1)
        self.assertEqual(orch.current_call_source, "android_1")

        # Call termination resumes computer media
        r_end = orch.on_call_ended("android_1")
        self.assertEqual(r_end, "MEDIA_RESUMED")
        self.assertEqual(len(resumed), 1)
        self.assertIsNone(orch.current_call_source)

    def test_all_four_profiles_supported(self) -> None:
        names = [p.value for p in ConnectionProfileName]
        self.assertEqual(names, ["ANDROID_WINDOWS", "ANDROID_FEDORA", "DUAL_ANDROID", "WINDOWS_FEDORA"])


if __name__ == "__main__":
    unittest.main()
