import io
import random
import struct
import sys
import unittest
import wave
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

from buds_lab.audio.latency_analyzer import (
    LatencyStatus,
    compute_latency_stats,
    generate_impulse_signal,
    measure_acoustic_latency,
)


class TestLatencyAnalyzer(unittest.TestCase):
    def test_synthetic_delay_detection_and_wav_roundtrip(self) -> None:
        sr = 48000
        ref = generate_impulse_signal(sample_rate=sr, duration_sec=1.0, click_offset_sec=0.1)
        delay_ms = 125.0
        shift = int(sr * delay_ms / 1000.0)
        cap = [0.0] * shift + ref[:-shift]

        buf = io.BytesIO()
        with wave.open(buf, "wb") as wf:
            wf.setnchannels(1)
            wf.setsampwidth(2)
            wf.setframerate(sr)
            wf.writeframes(b"".join(struct.pack("<h", int(max(-1.0, min(1.0, s)) * 32767)) for s in cap))

        buf.seek(0)
        with wave.open(buf, "rb") as wf:
            sr_loaded = wf.getframerate()
            raw = wf.readframes(wf.getnframes())
        cap_loaded = [v / 32768.0 for v in struct.unpack(f"<{len(raw) // 2}h", raw)]

        res = measure_acoustic_latency(ref, cap_loaded, sr, sr_loaded)
        self.assertEqual(res.status, LatencyStatus.SUCCESS)
        self.assertAlmostEqual(res.latency_ms, delay_ms, delta=0.5)
        self.assertGreater(res.confidence, 0.95)

    def test_failed_measurements_never_return_zero_ms(self) -> None:
        sr = 48000
        ref = generate_impulse_signal(sample_rate=sr, duration_sec=1.0)

        silence = [0.0] * sr
        res_sil = measure_acoustic_latency(ref, silence, sr, sr)
        self.assertEqual(res_sil.status, LatencyStatus.NO_SIGNAL)
        self.assertIsNone(res_sil.latency_ms)

        clipped = [1.0] * sr
        res_clip = measure_acoustic_latency(ref, clipped, sr, sr)
        self.assertEqual(res_clip.status, LatencyStatus.CLIPPED)
        self.assertIsNone(res_clip.latency_ms)

        res_sr = measure_acoustic_latency(ref, silence, 48000, 44100)
        self.assertEqual(res_sr.status, LatencyStatus.INVALID_SAMPLE_RATE)
        self.assertIsNone(res_sr.latency_ms)

        rng = random.Random(42)
        noise = [rng.uniform(-0.2, 0.2) for _ in range(sr)]
        res_noise = measure_acoustic_latency(ref, noise, sr, sr)
        self.assertEqual(res_noise.status, LatencyStatus.LOW_CONFIDENCE)
        self.assertIsNone(res_noise.latency_ms)

    def test_latency_stats_summary(self) -> None:
        stats = compute_latency_stats("low_latency_on", [62.0, 65.0, 64.0, 70.0, 63.0])
        self.assertEqual(stats.count, 5)
        self.assertEqual(stats.min_ms, 62.0)
        self.assertEqual(stats.median_ms, 64.0)
        self.assertEqual(stats.max_ms, 70.0)
        self.assertGreater(stats.std_dev_ms, 0.0)


if __name__ == "__main__":
    unittest.main()
