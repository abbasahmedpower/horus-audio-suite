import re
import unittest
from pathlib import Path


class TestVersionConsistency(unittest.TestCase):
    def test_all_manifests_match_root_version_file(self) -> None:
        root = Path(__file__).resolve().parents[1]
        expected = (root / "VERSION").read_text(encoding="utf-8").strip()
        self.assertRegex(expected, r"^\d+\.\d+\.\d+$")

        for rel in (
            "pyproject.toml",
            "desktop/horus-desktop/crates/horus-core/Cargo.toml",
            "desktop/horus-desktop/crates/horus-ui/Cargo.toml",
        ):
            text = (root / rel).read_text(encoding="utf-8")
            m = re.search(r'^version\s*=\s*"([^"]+)"', text, flags=re.MULTILINE)
            self.assertIsNotNone(m, f"Missing version in {rel}")
            self.assertEqual(expected, m.group(1), f"Version drift in {rel}: expected {expected}, got {m.group(1)}")


if __name__ == "__main__":
    unittest.main()
