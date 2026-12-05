import sys
import time
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

from buds_lab.monitoring.battery_monitor import decode_fast_pair


class TestPerformanceBenchmarks(unittest.TestCase):
    def test_fast_pair_decoder_throughput_budget(self) -> None:
        payload = bytes.fromhex("00 50 ca 1c 83 44 02 11 ad 34 46 50 7f")
        iterations = 10_000
        t0 = time.perf_counter()
        for _ in range(iterations):
            decode_fast_pair(payload)
        elapsed_ms = (time.perf_counter() - t0) * 1000.0
        per_call_us = (elapsed_ms * 1000.0) / iterations
        # Budget: 10,000 decodes must finish well under 1,000 ms (<100 us/packet) on any CI host
        self.assertLess(elapsed_ms, 1000.0, f"FastPair decode regression: {elapsed_ms:.2f} ms for {iterations} calls ({per_call_us:.2f} us/call)")


if __name__ == "__main__":
    unittest.main()
