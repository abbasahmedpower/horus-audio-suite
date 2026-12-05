import json
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

from buds_lab.monitoring.battery_monitor import decode_fast_pair


class TestFastPairConformance(unittest.TestCase):
    def test_shared_conformance_vectors(self) -> None:
        fixture_path = Path(__file__).resolve().parents[1] / "devices" / "shared" / "fixtures" / "fast_pair_conformance.json"
        vectors = json.loads(fixture_path.read_text(encoding="utf-8"))
        for vec in vectors:
            with self.subTest(name=vec["name"]):
                raw = bytes.fromhex(vec["hex"]) if vec["hex"] else b""
                pkt = decode_fast_pair(raw)
                self.assertEqual(pkt.status.value, vec["expected_status"])
                for slot_key in ("left", "right", "case"):
                    expected = vec[slot_key]
                    actual = getattr(pkt, slot_key)
                    if expected is None:
                        self.assertIsNone(actual)
                    else:
                        self.assertIsNotNone(actual)
                        self.assertEqual(actual.level, expected["level"])
                        self.assertEqual(actual.charging, expected["charging"])


if __name__ == "__main__":
    unittest.main()
