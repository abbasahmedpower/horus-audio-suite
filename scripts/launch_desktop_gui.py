"""Launch script for HORUS Audio Suite Desktop GUI."""

import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

from buds_lab.desktop_gui import launch

if __name__ == "__main__":
    launch()
