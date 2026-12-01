import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "src"))

from buds_lab.core.capability_registry import CapabilityRegistry, CapabilityStatus
from buds_lab.core.multipoint_orchestrator import (
    ConnectionProfileName,
    HostLinkState,
    MultipointMode,
    MultipointOrchestrator,
    SavedConnectionProfile,
)


class TestMultipointManager(unittest.TestCase):
    def test_capabilities_default_to_not_tested(self) -> None:
        reg = CapabilityRegistry()
        for cap in (
            "native_multipoint",
            "two_simultaneous_a2dp_streams",
            "a2dp_plus_hfp_cross_host",
            "internal_audio_mixing",
        ):
            self.assertEqual(reg.get(cap).status, CapabilityStatus.NOT_TESTED)
            self.assertFalse(reg.is_verified_supported(cap))

    def test_mode_a_blocked_until_physically_verified(self) -> None:
        reg = CapabilityRegistry()
        prof = SavedConnectionProfile(
            ConnectionProfileName.ANDROID_WINDOWS,
            "android_1",
            "windows_host",
            preferred_mode=MultipointMode.MODE_A_NATIVE_MULTIPOINT,
        )
        orch = MultipointOrchestrator(reg, prof)
        # Must fall back to Mode B when native_multipoint is NOT_TESTED
        self.assertEqual(orch.effective_mode(), MultipointMode.MODE_B_CALL_PRIORITY_RESUMPTION)

        # After physical verification, Mode A is allowed
        reg.record_evidence(
            "native_multipoint",
            CapabilityStatus.VERIFIED_SUPPORTED,
            "Both hosts connected",
            "MP-01 log",
            "Android + Windows",
            "Windows/Android",
        )
        self.assertEqual(orch.effective_mode(), MultipointMode.MODE_A_NATIVE_MULTIPOINT)

    def test_capability_registry_persistence(self) -> None:
        with tempfile.TemporaryDirectory(dir=Path(__file__).resolve().parent) as tmp:
            p = Path(tmp) / "caps.json"
            reg = CapabilityRegistry()
            reg.record_evidence(
                "internal_audio_mixing",
                CapabilityStatus.VERIFIED_UNSUPPORTED,
                "Second stream muted",
                "MP-07 tone test",
                "Android + Windows",
                "Windows",
            )
            reg.save(p)
            loaded = CapabilityRegistry.load(p)
            self.assertEqual(loaded.get("internal_audio_mixing").status, CapabilityStatus.VERIFIED_UNSUPPORTED)

    def test_distinguishes_paired_vs_active_links(self) -> None:
        st = HostLinkState("windows_host", "Windows", paired=True, remembered=True, active_acl=False, active_a2dp=False)
        self.assertTrue(st.paired)
        self.assertFalse(st.active_acl)
        self.assertFalse(st.audible_verified)


if __name__ == "__main__":
    unittest.main()
