import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

from buds_lab.platforms.linux.pipewire_filter_chain import generate_pipewire_filter_chain_conf


class TestPipewireFilterChain(unittest.TestCase):
    def test_generates_valid_10_band_pipewire_filter_chain(self) -> None:
        bands = [2.0, 1.5, 0.0, -1.0, 0.5, 1.0, 2.0, 1.5, 1.0, 0.5]
        conf = generate_pipewire_filter_chain_conf(bands, preamp_db=-2.0, boost_db=6.0)
        self.assertIn("libpipewire-module-filter-chain", conf)
        self.assertIn("eq_band_0", conf)
        self.assertIn("eq_band_9", conf)
        self.assertIn('"Gain" = 4.00', conf)

    def test_rejects_invalid_band_count(self) -> None:
        with self.assertRaises(ValueError):
            generate_pipewire_filter_chain_conf([0.0, 1.0])


if __name__ == "__main__":
    unittest.main()
