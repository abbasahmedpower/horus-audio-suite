"""
WirePlumber 0.5+ Configuration Helper (Reversible & Experimental).

- Targets `~/.config/wireplumber/wireplumber.conf.d/51-buds-lab.conf` for WirePlumber >= 0.5.
- Does NOT force `bluez5.enable-hw-volume` changes automatically.
- Marks `bluez5.enable-sbc-xq = true` as experimental; actual negotiation must be
  verified via `pipewire_audit.py`.
"""

from __future__ import annotations

from pathlib import Path

WP_CONF_DIR = Path.home() / ".config" / "wireplumber" / "wireplumber.conf.d"
WP_CONF_FILE = WP_CONF_DIR / "51-buds-lab.conf"

EXPERIMENTAL_SBC_XQ_CONF = """# Experimental HORUS Buds Lab configuration for WirePlumber 0.5+
# Note: Enabling SBC-XQ does not guarantee the earbuds will negotiate it.
# Verify actual negotiated codec with `pipewire_audit.py` or `pactl list cards`.

monitor.bluez.properties = {
  bluez5.enable-sbc-xq = true
}
"""


def render_wp05_conf(enable_sbc_xq: bool = True) -> str:
    val = "true" if enable_sbc_xq else "false"
    return (
        "# Experimental HORUS Buds Lab configuration for WirePlumber 0.5+\n"
        "monitor.bluez.properties = {\n"
        f"  bluez5.enable-sbc-xq = {val}\n"
        "}\n"
    )


def install_experimental_conf(conf_dir: Path = WP_CONF_DIR) -> Path:
    conf_dir.mkdir(parents=True, exist_ok=True)
    target = conf_dir / "51-buds-lab.conf"
    target.write_text(render_wp05_conf(True), encoding="utf-8")
    return target


def remove_experimental_conf(conf_dir: Path = WP_CONF_DIR) -> bool:
    target = conf_dir / "51-buds-lab.conf"
    if target.exists():
        target.unlink()
        return True
    return False
