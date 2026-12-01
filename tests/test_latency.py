import io
import struct
import sys
import unittest
import wave
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

from buds_lab.audio.latency_analyzer import (
    compute_latency_stats,
    generate_impulse_signal,
    measure_offset_ms,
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

        self.assertEqual(sr_loaded, sr)
        measured = measure_offset_ms(ref, cap_loaded, sample_rate=sr)
        self.assertAlmostEqual(measured, delay_ms, delta=0.5)

    def test_latency_stats_summary(self) -> None:
        stats = compute_latency_stats("low_latency_on", [62.0, 65.0, 64.0, 70.0, 63.0])
        self.assertEqual(stats.count, 5)
        self.assertEqual(stats.min_ms, 62.0)
        self.assertEqual(stats.median_ms, 64.0)
        self.assertEqual(stats.max_ms, 70.0)
        self.assertGreater(stats.variance_ms2, 0.0)


if __name__ == "__main__":
    unittest.main()
