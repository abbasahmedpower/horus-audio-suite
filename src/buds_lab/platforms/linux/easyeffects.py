"""
EasyEffects Preset Installer Helper for Fedora Linux.
"""

from __future__ import annotations

import shutil
from pathlib import Path

PROJECT_ROOT = Path(__file__).resolve().parents[4]
SOURCE_PRESET = PROJECT_ROOT / "dsp_profiles" / "linux" / "redmi_buds4_lite.easyeffects"
EASYEFFECTS_OUTPUT_DIR = Path.home() / ".config" / "easyeffects" / "output"


def install_easyeffects_preset(dest_dir: Path = EASYEFFECTS_OUTPUT_DIR) -> Path:
    if not SOURCE_PRESET.exists():
        raise FileNotFoundError(f"Generated preset not found: {SOURCE_PRESET}")
    dest_dir.mkdir(parents=True, exist_ok=True)
    dest = dest_dir / "redmi_buds4_lite.json"
    shutil.copy2(SOURCE_PRESET, dest)
    return dest
