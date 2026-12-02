import json
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "src"))

from buds_lab.reporting.benchmark_comparator import compare_reports


class TestBenchmarkComparator(unittest.TestCase):
    def test_generates_markdown_and_html_for_three_phones_and_desktops(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            tmp_dir = Path(tmp)
            inputs = []
            for idx, (mfg, model, boost, lat) in enumerate(
                [
                    ("Xiaomi", "Redmi Note 13", 8.0, 142.0),
                    ("Vivo", "V29", 6.5, 136.0),
                    ("Samsung", "Galaxy A54", 7.0, 148.0),
                ]
            ):
                p = tmp_dir / f"phone_{idx}.json"
                p.write_text(
                    json.dumps(
                        {
                            "manufacturer": mfg,
                            "phone_model": model,
                            "android_version": "14",
                            "dsp_backend": "DynamicsProcessing",
                            "max_boost_db": boost,
                            "limiter_threshold_db": -1.0,
                            "av_sync_median_ms": lat,
                            "av_sync_p95_ms": lat + 14.0,
                            "left_battery_percent": 70,
                            "right_battery_percent": 80,
                            "ble_rssi_dbm": -64,
                        }
                    ),
                    encoding="utf-8",
                )
                inputs.append(p)

            md_path, html_path = compare_reports(inputs, tmp_dir / "out")
            self.assertTrue(md_path.exists())
            self.assertTrue(html_path.exists())
            md_txt = md_path.read_text(encoding="utf-8")
            self.assertIn("Xiaomi Redmi Note 13", md_txt)
            self.assertIn("Vivo V29", md_txt)
            self.assertIn("Samsung Galaxy A54", md_txt)
            self.assertIn("Eng. Abbas Aboalatta", md_txt)


if __name__ == "__main__":
    unittest.main()
