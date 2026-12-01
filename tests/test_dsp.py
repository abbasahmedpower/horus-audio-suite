import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

from buds_lab.audio.dsp_engine import PeakingFilter, compute_safe_preamp, compute_summed_response
from buds_lab.audio.dsp_preset_generator import export_equalizer_apo, generate_from_profile


class TestDSPEngine(unittest.TestCase):
    def test_summed_response_accounts_for_overlapping_filters(self) -> None:
        # Two nearby +4.0 dB filters should sum to > +4.0 dB in the overlap region
        filters = [
            PeakingFilter(freq_hz=100.0, gain_db=4.0, q=1.0),
            PeakingFilter(freq_hz=140.0, gain_db=4.0, q=1.0),
        ]
        _, max_peak_db, preamp_db = compute_safe_preamp(filters, headroom_db=1.0)
        self.assertGreater(max_peak_db, 6.0)
        self.assertAlmostEqual(preamp_db, -(max_peak_db + 1.0), places=2)

    def test_equalizer_apo_has_no_unsupported_limiter(self) -> None:
        filters = [PeakingFilter(75.0, 5.0, 1.2), PeakingFilter(150.0, 4.5, 1.41)]
        _, max_peak, preamp = compute_safe_preamp(filters, headroom_db=1.0)
        apo_txt = export_equalizer_apo({"name": "test"}, filters, preamp, max_peak)
        self.assertIn("Preamp:", apo_txt)
        self.assertIn("Filter 1: ON PK", apo_txt)
        self.assertNotIn("Limiter:", apo_txt)

    def test_generate_from_default_profile(self) -> None:
        win_path, lin_path, max_peak, preamp = generate_from_profile("default", headroom_db=1.0)
        self.assertTrue(win_path.exists())
        self.assertTrue(lin_path.exists())
        self.assertLessEqual(preamp, -max_peak)


if __name__ == "__main__":
    unittest.main()
