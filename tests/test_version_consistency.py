"""Single-source-of-truth version consistency test across VERSION, Python, Rust Cargo, Gradle, and README."""

from __future__ import annotations

import re
import unittest
from pathlib import Path


class TestVersionConsistency(unittest.TestCase):
    def test_all_manifests_match_root_version_file(self) -> None:
        root = Path(__file__).resolve().parents[1]
        expected = (root / "VERSION").read_text(encoding="utf-8").strip()
        self.assertRegex(expected, r"^\d+\.\d+\.\d+$")

        # Python + all Rust Cargo crates must match VERSION exactly
        for rel in (
            "pyproject.toml",
            "desktop/horus-desktop/crates/horus-core/Cargo.toml",
            "desktop/horus-desktop/crates/horus-dsp/Cargo.toml",
            "desktop/horus-desktop/crates/horus-ui/Cargo.toml",
        ):
            text = (root / rel).read_text(encoding="utf-8")
            m = re.search(r'^version\s*=\s*"([^"]+)"', text, flags=re.MULTILINE)
            self.assertIsNotNone(m, f"Missing version in {rel}")
            self.assertEqual(
                expected,
                m.group(1),
                f"Version drift in {rel}: expected {expected}, got {m.group(1)}",
            )

        # Android Gradle must read ../../VERSION directly with no stale fallback string
        gradle_text = (root / "android/HorusAudioCompanion/app/build.gradle.kts").read_text(encoding="utf-8")
        self.assertIn('rootProject.file("../../VERSION")', gradle_text)
        self.assertNotIn('else "4.0.0"', gradle_text)

        # README headline must match VERSION
        readme_text = (root / "README.md").read_text(encoding="utf-8")
        self.assertIn(f"v{expected}", readme_text, f"README.md does not reference v{expected}")


if __name__ == "__main__":
    unittest.main()
