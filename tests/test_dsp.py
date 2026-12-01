import math
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

from buds_lab.audio.dsp_engine import BiquadFilter, compute_safe_preamp
from buds_lab.audio.dsp_preset_generator import export_equalizer_apo, generate_from_profile
from buds_lab.audio.loudness_analyzer import analyze_waveform_loudness, hearing_safety_notice


class TestDSPEngine(unittest.TestCase):
    def test_summed_response_accounts_for_overlapping_filters(self) -> None:
        filters = [
            BiquadFilter(freq_hz=100.0, gain_db=4.0, q=1.0, filter_type="PK"),
            BiquadFilter(freq_hz=140.0, gain_db=4.0, q=1.0, filter_type="PK"),
        ]
        _, max_peak_db, preamp_db = compute_safe_preamp(filters, headroom_db=1.0)
        self.assertGreater(max_peak_db, 6.0)
        self.assertAlmostEqual(preamp_db, -(max_peak_db + 1.0), places=2)

    def test_filter_validation_rejects_nyquist(self) -> None:
        bad = BiquadFilter(freq_hz=25000.0, gain_db=2.0, q=1.0)
        with self.assertRaises(ValueError):
            bad.biquad_coeffs(sample_rate=48000.0)

    def test_equalizer_apo_supports_shelf_hp_and_no_limiter(self) -> None:
        filters = [
            BiquadFilter(35.0, 0.0, 0.71, "HP"),
            BiquadFilter(80.0, 2.0, 0.9, "LS"),
            BiquadFilter(2400.0, -1.5, 1.41, "PK"),
        ]
        _, max_peak, preamp = compute_safe_preamp(filters, headroom_db=1.0)
        apo_txt = export_equalizer_apo({"name": "v3"}, filters, preamp, max_peak)
        self.assertIn("Filter 1: ON HP", apo_txt)
        self.assertIn("Filter 2: ON LS", apo_txt)
        self.assertNotIn("Limiter:", apo_txt)

    def test_loudness_and_hearing_safety(self) -> None:
        sine = [0.5 * math.sin(2.0 * math.pi * 1000.0 * i / 48000.0) for i in range(480)]
        metrics = analyze_waveform_loudness(sine)
        self.assertFalse(metrics.clipping_risk)
        self.assertGreater(metrics.headroom_db, 5.0)
        notice = hearing_safety_notice(65.0, 85)
        self.assertIn("does NOT directly equal dB SPL", notice)

    def test_generate_from_default_profile(self) -> None:
        win_path, lin_path, max_peak, preamp = generate_from_profile("default", headroom_db=1.0)
        self.assertTrue(win_path.exists())
        self.assertTrue(lin_path.exists())
        self.assertLessEqual(preamp, -max_peak)


if __name__ == "__main__":
    unittest.main()
