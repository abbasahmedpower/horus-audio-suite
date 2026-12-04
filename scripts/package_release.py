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
VERSION_FILE = PROJECT_ROOT / "VERSION"
EXCLUDE_DIRS = {".git", "backups", "logs", "__pycache__", "build", ".gradle", ".idea", ".venv", ".vs", "research_archive"}
EXCLUDE_EXTS = {".pyc", ".pyo", ".iml", ".wav", ".jsonl", ".pem", ".key"}
EXCLUDE_FILES = {"local.properties", "secrets.properties", "google-services.json"}


def build_clean_release(out_zip: Path, version: str | None = None) -> tuple[Path, str]:
    ver = version or (VERSION_FILE.read_text(encoding="utf-8").strip() if VERSION_FILE.exists() else "4.0.0")
    out_zip.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(out_zip, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        for path in sorted(PROJECT_ROOT.rglob("*")):
            if not path.is_file():
                continue
            rel = path.relative_to(PROJECT_ROOT)
            if any(part in EXCLUDE_DIRS for part in rel.parts):
                continue
            if path.name in EXCLUDE_FILES or path.name.startswith("secrets") or path.suffix.lower() in EXCLUDE_EXTS:
                continue
            zf.write(path, arcname=f"buds-ble-lab-v{ver}/{rel.as_posix()}")

    sha256 = hashlib.sha256(out_zip.read_bytes()).hexdigest()
    sha_file = out_zip.with_suffix(".zip.sha256")
    sha_file.write_text(f"{sha256}  {out_zip.name}\n", encoding="utf-8")
    return out_zip, sha256


if __name__ == "__main__":
    ver = VERSION_FILE.read_text(encoding="utf-8").strip() if VERSION_FILE.exists() else "4.0.0"
    zip_path, digest = build_clean_release(PROJECT_ROOT.parent / f"buds-ble-lab-v{ver}-release.zip", version=ver)
    print(f"Release ZIP: {zip_path}")
    print(f"SHA-256:     {digest}")
