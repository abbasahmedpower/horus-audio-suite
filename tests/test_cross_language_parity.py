"""Cross-language parity test executing tests/fixtures/core_parity_vectors.json on Python (+ Rust FFI DLL when built)."""

from __future__ import annotations

import ctypes
import json
import math
import unittest
from pathlib import Path

from buds_lab.monitoring.battery_monitor import decode_fast_pair
from buds_lab.monitoring.case_battery import decode_fast_pair_lid_event

REPO_ROOT = Path(__file__).resolve().parent.parent
VECTORS_PATH = REPO_ROOT / "tests" / "fixtures" / "core_parity_vectors.json"
RUST_DLL_CANDIDATES = (
    REPO_ROOT / "desktop" / "horus-desktop" / "target" / "debug" / "horus_dsp.dll",
    REPO_ROOT / "desktop" / "horus-desktop" / "target" / "release" / "horus_dsp.dll",
)

TIER_MAX = {"DEFAULT_SAFE": 24.0, "EXTENDED": 64.0, "LAB": 120.0}
TIER_CODE = {"DEFAULT_SAFE": 0, "EXTENDED": 1, "LAB": 2}
BACKEND_CODE = {
    "NONE": 0,
    "HORUS_PCM_DSP": 1,
    "ANDROID_LOUDNESS_ENHANCER": 2,
    "ANDROID_DYNAMICS_PROCESSING": 3,
    "EXPERIMENTAL_SESSION_ZERO": 4,
    "EXPERIMENTAL_PLAYBACK_CAPTURE": 5,
}


def py_clamp_gain_db(requested_db: float, tier: str, backend: str) -> float:
    if not math.isfinite(requested_db) or requested_db <= 0.0:
        return 0.0
    t_max = TIER_MAX[tier]
    if backend == "NONE":
        cap = 0.0
    elif backend in ("HORUS_PCM_DSP", "EXPERIMENTAL_PLAYBACK_CAPTURE"):
        cap = min(t_max, 120.0)
    elif backend in ("ANDROID_LOUDNESS_ENHANCER", "ANDROID_DYNAMICS_PROCESSING"):
        cap = min(t_max, 120.0)
    elif backend == "EXPERIMENTAL_SESSION_ZERO":
        cap = min(t_max, 120.0)
    else:
        cap = 0.0
    return min(max(requested_db, 0.0), cap)


def py_warning_tier(gain_db: float) -> int | None:
    if not math.isfinite(gain_db) or gain_db <= 20.0:
        return None
    if gain_db > 64.0:
        return 64
    if gain_db > 48.0:
        return 48
    if gain_db > 36.0:
        return 36
    return 20


def py_intensity_to_db(percent: int, tier: str) -> float:
    pct = float(min(max(percent, 0), 100))
    max_db = TIER_MAX[tier]
    if max_db <= 12.0:
        return (pct / 100.0) * max_db
    if pct <= 50.0:
        return (pct / 50.0) * 12.0
    return 12.0 + ((pct - 50.0) / 50.0) * (max_db - 12.0)


def py_truth_state(v: dict[str, object]) -> str:
    if not v["boost_enabled"]:
        return "IDLE_OFF"
    if v["failed"]:
        return "FAILED"
    if v["control_lost"]:
        return "EFFECT_CONTROL_LOST"
    if (v["horus_pcm_active"] or v["external_session_detected"]) and v["effect_verified"]:
        return "PROCESSING_ACTIVE"
    if v["external_session_detected"]:
        return "PLAYBACK_DETECTED"
    return "UNSUPPORTED_SESSION"


class TestCrossLanguageParity(unittest.TestCase):
    def setUp(self) -> None:
        self.vectors = json.loads(VECTORS_PATH.read_text(encoding="utf-8"))
        self.rust_lib = None
        for p in RUST_DLL_CANDIDATES:
            if p.exists():
                try:
                    lib = ctypes.CDLL(str(p))
                    if not hasattr(lib, "horus_policy_clamp_gain_db"):
                        continue
                    lib.horus_policy_clamp_gain_db.argtypes = [ctypes.c_float, ctypes.c_uint32, ctypes.c_uint32]
                    lib.horus_policy_clamp_gain_db.restype = ctypes.c_float
                    lib.horus_policy_intensity_to_db.argtypes = [ctypes.c_int32, ctypes.c_uint32]
                    lib.horus_policy_intensity_to_db.restype = ctypes.c_float
                    lib.horus_limiter_apply_ceiling.argtypes = [ctypes.c_float, ctypes.c_float]
                    lib.horus_limiter_apply_ceiling.restype = ctypes.c_float
                    self.rust_lib = lib
                    break
                except OSError:
                    continue

    def test_gain_policy_intensity_truth_limiter_and_fast_pair_parity(self) -> None:
        for v in self.vectors["gain_policy_vectors"]:
            clamped = py_clamp_gain_db(v["requested_db"], v["tier"], v["backend"])
            self.assertAlmostEqual(clamped, v["expected_clamped_db"], places=4, msg=v["id"])
            self.assertEqual(round(clamped * 100.0), v["expected_millibels"], msg=v["id"])
            self.assertEqual(py_warning_tier(v["requested_db"]), v["expected_warning_tier_db"], msg=v["id"])
            if self.rust_lib is not None:
                rust_val = self.rust_lib.horus_policy_clamp_gain_db(
                    ctypes.c_float(v["requested_db"]),
                    ctypes.c_uint32(TIER_CODE[v["tier"]]),
                    ctypes.c_uint32(BACKEND_CODE[v["backend"]]),
                )
                self.assertAlmostEqual(rust_val, v["expected_clamped_db"], places=4, msg=f"Rust FFI {v['id']}")

        for v in self.vectors["intensity_mapping_vectors"]:
            db = py_intensity_to_db(v["percent"], v["tier"])
            self.assertAlmostEqual(db, v["expected_db"], places=4)
            if self.rust_lib is not None:
                rust_db = self.rust_lib.horus_policy_intensity_to_db(
                    ctypes.c_int32(v["percent"]),
                    ctypes.c_uint32(TIER_CODE[v["tier"]]),
                )
                self.assertAlmostEqual(rust_db, v["expected_db"], places=4)

        for v in self.vectors["truth_model_vectors"]:
            self.assertEqual(py_truth_state(v), v["expected_state"], msg=v["id"])

        for v in self.vectors["limiter_math_vectors"]:
            ceiling = 10.0 ** (min(v["ceiling_dbtp"], -1.0) / 20.0)
            self.assertAlmostEqual(ceiling, v["expected_ceiling_linear"], places=5, msg=v["id"])
            out = max(-ceiling, min(ceiling, v["input_linear"]))
            self.assertAlmostEqual(out, v["expected_output_linear"], places=5, msg=v["id"])
            if self.rust_lib is not None:
                rust_out = self.rust_lib.horus_limiter_apply_ceiling(
                    ctypes.c_float(v["input_linear"]),
                    ctypes.c_float(v["ceiling_dbtp"]),
                )
                self.assertAlmostEqual(rust_out, v["expected_output_linear"], places=5, msg=f"Rust FFI {v['id']}")

        for v in self.vectors["fast_pair_vectors"]:
            raw = bytes.fromhex(v["raw_hex"])
            pkt = decode_fast_pair(raw)
            self.assertEqual(pkt.status.value, v["expected_status"], msg=v["id"])
            self.assertEqual(pkt.left.level if pkt.left else None, v["expected_left"], msg=v["id"])
            self.assertEqual(pkt.right.level if pkt.right else None, v["expected_right"], msg=v["id"])
            self.assertEqual(pkt.case.level if pkt.case else None, v["expected_case"], msg=v["id"])
            self.assertEqual(pkt.model_id, v["expected_model_id"], msg=v["id"])
            lid_state, _ = decode_fast_pair_lid_event(raw)
            self.assertEqual(lid_state.value, v["expected_lid_event"], msg=v["id"])


if __name__ == "__main__":
    unittest.main()
