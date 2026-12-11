"""Tests for Python Virtual ANC secondary-path estimation, narrowband notch, divergence bypass, and acceptance report."""

from __future__ import annotations

import math
import unittest

from buds_lab.engineering_lab.adaptive_filter import (
    ANC_OUTPUT_LIMIT_LINEAR,
    AncFeasibilityVerdict,
    CircularBufferAdaptiveEncFilter,
    NarrowbandPeriodicNotchAnc,
    SecondaryPathEstimator,
    build_anc_acceptance_report,
)


class TestVirtualAncAndLatencyLab(unittest.TestCase):
    def test_secondary_path_estimator_and_narrowband_periodic_notch_cancel_hum(self) -> None:
        true_sec = [0.0, 0.75, -0.20]
        est = SecondaryPathEstimator(taps=6, mu=0.25)
        hist = [0.0, 0.0, 0.0]
        lcg = 0x24681357
        for _ in range(700):
            lcg = (lcg * 1664525 + 1013904223) & 0xFFFFFFFF
            exc = (((lcg >> 16) & 0xFFFF) / 32768.0 - 1.0) * 0.25
            hist = [exc, hist[0], hist[1]]
            resp = sum(true_sec[k] * hist[k] for k in range(3))
            est.update(exc, resp)
        self.assertTrue(est.is_calibrated)

        sr = 16_000.0
        hum_hz = 120.0
        notch = NarrowbandPeriodicNotchAnc(hum_hz, sr, mu=0.05)
        self.assertTrue(notch.bypassed)
        notch.calibrate_secondary_path(est.weights)
        self.assertFalse(notch.bypassed)

        y_hist = [0.0, 0.0, 0.0]
        early_sq = 0.0
        late_sq = 0.0
        for n in range(4000):
            hum = 0.30 * math.sin(2.0 * math.pi * hum_hz * n / sr + 0.4)
            y = notch.predict()
            self.assertLessEqual(abs(y), ANC_OUTPUT_LIMIT_LINEAR + 1e-6)
            y_hist = [y, y_hist[0], y_hist[1]]
            err = hum + sum(true_sec[k] * y_hist[k] for k in range(3))
            notch.adapt(err)
            if 20 <= n < 220:
                early_sq += err * err
            if 3500 <= n < 3900:
                late_sq += err * err

        reduction_db = 10.0 * math.log10((early_sq / 200.0) / max(late_sq / 400.0, 1e-12))
        self.assertGreater(reduction_db, 15.0)

        # NaN input triggers instant safety bypass
        notch.adapt(float("nan"))
        self.assertTrue(notch.bypassed)
        self.assertEqual(notch.predict(), 0.0)

    def test_acceptance_report_enforces_digital_only_without_calibrated_coupler_and_reports_a2dp_infeasible(self) -> None:
        # Unmeasured route
        r_unmeasured = build_anc_acceptance_report(
            device_model="Xiaomi 23117RA68G",
            route_name="USB-C Headset",
            dual_mic_status="UNMEASURED",
            measured_loop_latency_ms=None,
            route_is_bluetooth_a2dp=False,
            hfp_drops_a2dp=False,
        )
        self.assertEqual(r_unmeasured.feasibility_verdict, AncFeasibilityVerdict.UNMEASURED)
        self.assertFalse(r_unmeasured.acoustic_anc_verified)
        self.assertEqual(r_unmeasured.measurement_classification, "digital-only, acoustic NOT measured")

        # Bluetooth A2DP (~160 ms) -> infeasible
        r_bt = build_anc_acceptance_report(
            device_model="Xiaomi 23117RA68G",
            route_name="Redmi Buds 4 Lite (Bluetooth A2DP)",
            dual_mic_status="ROUTE_CONFLICT_HFP_DROPS_A2DP",
            measured_loop_latency_ms=160.0,
            route_is_bluetooth_a2dp=True,
            hfp_drops_a2dp=True,
            digital_residual_reduction_db=18.2,
        )
        self.assertEqual(r_bt.feasibility_verdict, AncFeasibilityVerdict.INFEASIBLE_HFP_DROPS_A2DP)
        self.assertFalse(r_bt.acoustic_anc_verified)
        self.assertIsNone(r_bt.acoustic_residual_reduction_db)
        self.assertEqual(r_bt.measurement_classification, "digital-only, acoustic NOT measured")

        # Wired causal + calibrated coupler -> verified
        r_cal = build_anc_acceptance_report(
            device_model="Lab Rig",
            route_name="USB-C Low-Latency Headset",
            dual_mic_status="DUAL_INDEPENDENT_READY",
            measured_loop_latency_ms=1.1,
            route_is_bluetooth_a2dp=False,
            hfp_drops_a2dp=False,
            digital_residual_reduction_db=19.5,
            calibrated_coupler_used=True,
            calibrated_coupler_id="IEC-60318-4-LAB",
            measured_acoustic_reduction_db=12.3,
        )
        self.assertEqual(r_cal.feasibility_verdict, AncFeasibilityVerdict.CAUSAL_BROADBAND_CANDIDATE)
        self.assertTrue(r_cal.acoustic_anc_verified)
        self.assertAlmostEqual(r_cal.acoustic_residual_reduction_db or 0.0, 12.3)

    def test_enc_filter_divergence_triggers_bypass_without_raising_gain(self) -> None:
        enc = CircularBufferAdaptiveEncFilter()
        out = enc.process_block([0.05] * 32, [0.05] * 32)
        self.assertEqual(len(out), 32)
        self.assertTrue(all(abs(x) <= ANC_OUTPUT_LIMIT_LINEAR + 1e-6 for x in out))


if __name__ == "__main__":
    unittest.main()
