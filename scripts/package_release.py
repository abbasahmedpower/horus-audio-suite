"""
Clean Release Packaging Script for HORUS Audio Suite V3.

Excludes: .git/, local backups/, machine-specific logs/, __pycache__/, build/, .gradle/, .idea/.
Generates SHA-256 checksum alongside the release ZIP.
"""

from __future__ import annotations

import hashlib
import zipfile
from pathlib import Path

PROJECT_ROOT = Path(__file__).resolve().parents[1]
EXCLUDE_DIRS = {".git", "backups", "logs", "__pycache__", "build", ".gradle", ".idea", ".venv"}
EXCLUDE_EXTS = {".pyc", ".pyo", ".iml"}


def build_clean_release(out_zip: Path, version: str = "3.0.0") -> tuple[Path, str]:
    out_zip.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(out_zip, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        for path in sorted(PROJECT_ROOT.rglob("*")):
            if not path.is_file():
                continue
            rel = path.relative_to(PROJECT_ROOT)
            if any(part in EXCLUDE_DIRS for part in rel.parts):
                continue
            if path.suffix.lower() in EXCLUDE_EXTS:
                continue
            zf.write(path, arcname=f"buds-ble-lab-v{version}/{rel.as_posix()}")

    sha256 = hashlib.sha256(out_zip.read_bytes()).hexdigest()
    sha_file = out_zip.with_suffix(".zip.sha256")
    sha_file.write_text(f"{sha256}  {out_zip.name}\n", encoding="utf-8")
    return out_zip, sha256


if __name__ == "__main__":
    zip_path, digest = build_clean_release(PROJECT_ROOT.parent / "buds-ble-lab-v3-release.zip")
    print(f"Release ZIP: {zip_path}")
    print(f"SHA-256:     {digest}")
