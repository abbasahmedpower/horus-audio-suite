import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "src"))
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from buds_lab.audio.dsp_engine import BiquadFilter
from buds_lab.audio.loudness_analyzer import analyze_waveform_loudness
from fixtures import audio_fixtures as fx


class TestDspBoundariesAndFixtures(unittest.TestCase):
    def test_audio_fixtures_loudness_properties(self) -> None:
        self.assertFalse(analyze_waveform_loudness(fx.silence()).clipping_risk)
        self.assertTrue(analyze_waveform_loudness(fx.clipped_pcm()).clipping_risk)
        self.assertFalse(analyze_waveform_loudness(fx.multi_tone()).clipping_risk)
        self.assertFalse(analyze_waveform_loudness(fx.pink_noise()).clipping_risk)
        self.assertFalse(analyze_waveform_loudness(fx.white_noise()).clipping_risk)
        self.assertGreater(analyze_waveform_loudness(fx.dc_offset()).rms_dbfs, -15.0)
        left, right = fx.stereo_imbalance()
        self.assertGreater(analyze_waveform_loudness(left).rms_dbfs, analyze_waveform_loudness(right).rms_dbfs)

    def test_biquad_rejects_nan_and_infinity(self) -> None:
        with self.assertRaises(ValueError):
            BiquadFilter(freq_hz=float("nan"), gain_db=0.0, q=1.41).biquad_coeffs()
        with self.assertRaises(ValueError):
            BiquadFilter(freq_hz=1000.0, gain_db=float("inf"), q=1.41).biquad_coeffs()


if __name__ == "__main__":
    unittest.main()
