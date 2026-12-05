import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

from buds_lab.audio.aether_spatial import (
    AETHER_PRESETS,
    AetherBinauralProcessor,
    LocalSceneClassifier,
    SceneClass,
)
from buds_lab.monitoring.case_battery import (
    BatteryComponent,
    ComponentAvailability,
    evaluate_freshness,
    parse_fast_pair_to_canonical,
    parse_gatt_bas_level,
)


class TestAetherAndCaseBattery(unittest.TestCase):
    def test_aether_bypass_null_and_nan_safety(self) -> None:
        proc = AetherBinauralProcessor(sample_rate=48000)
        l = [0.25, -0.5, float("nan"), 0.4]
        r = [-0.25, 0.5, 0.1, float("inf")]
        out_l, out_r = proc.process_stereo(l, r, AETHER_PRESETS["Neutral Stereo"])
        self.assertEqual(out_l, [0.25, -0.5, 0.0, 0.4])
        self.assertEqual(out_r, [-0.25, 0.5, 0.1, 0.0])

        # Binaural mode respects -1 dBFS ceiling (0.89125)
        hot = [0.95] * 64
        bl, br = proc.process_stereo(hot, [-0.95] * 64, AETHER_PRESETS["AETHER Wide"])
        self.assertTrue(all(abs(x) <= 0.8913 for x in bl + br))

    def test_scene_classifier_hysteresis_and_unknown_fallback(self) -> None:
        clf = LocalSceneClassifier(min_confidence=0.60, dwell_steps=2)
        self.assertEqual(clf.classify(0.0, 0.1, 1.0).scene, SceneClass.UNKNOWN)
        self.assertEqual(clf.classify(0.2, 0.30, 4.0).scene, SceneClass.UNKNOWN)  # 1st step: dwell=2
        self.assertEqual(clf.classify(0.2, 0.30, 4.0).scene, SceneClass.SPEECH_PODCAST)  # 2nd step: switches

    def test_canonical_case_battery_preserves_zero_and_unavailable_0x7f(self) -> None:
        # L=0% (valid 0!), R=70%, Case=0x7F (unavailable)
        res = parse_fast_pair_to_canonical("sess1", bytes.fromhex("00 33 00 46 7f"), monotonic_now=100.0)
        self.assertEqual(res[BatteryComponent.LEFT_BUD].level_percent, 0)
        self.assertEqual(res[BatteryComponent.LEFT_BUD].availability, ComponentAvailability.AVAILABLE)
        self.assertEqual(res[BatteryComponent.CASE].level_percent, None)
        self.assertEqual(res[BatteryComponent.CASE].availability, ComponentAvailability.UNAVAILABLE)

        stale = evaluate_freshness(res[BatteryComponent.RIGHT_BUD], monotonic_now=350.0, stale_threshold_ms=180_000.0)
        self.assertEqual(stale.availability, ComponentAvailability.STALE)

        bas = parse_gatt_bas_level("sess1", BatteryComponent.CASE, bytes([85]), monotonic_now=100.0)
        self.assertEqual(bas.level_percent, 85)
        self.assertEqual(parse_gatt_bas_level("sess1", BatteryComponent.CASE, bytes([150]), 100.0).availability, ComponentAvailability.ERROR)


if __name__ == "__main__":
    unittest.main()
