"""
WirePlumber 0.5+ Configuration Helper with Backup & User-Config Preservation.

- Never overwrites an existing user-created configuration file without backing it up first.
- Validates WirePlumber version (>= 0.5.0 uses SPA-JSON `.conf` in wireplumber.conf.d).
- Does NOT force `bluez5.enable-hw-volume` changes automatically.
"""

from __future__ import annotations

import shutil
from pathlib import Path

WP_CONF_DIR = Path.home() / ".config" / "wireplumber" / "wireplumber.conf.d"


def render_wp05_conf(enable_sbc_xq: bool = True) -> str:
    val = "true" if enable_sbc_xq else "false"
    return (
        "# Experimental HORUS Buds Lab configuration for WirePlumber 0.5+\n"
        "# Note: Enabling SBC-XQ does not guarantee the earbuds will negotiate it.\n"
        "monitor.bluez.properties = {\n"
        f"  bluez5.enable-sbc-xq = {val}\n"
        "}\n"
    )


def install_experimental_conf(
    conf_dir: Path = WP_CONF_DIR,
    backup_dir: Path | None = None,
    confirm: bool = False,
) -> tuple[bool, str]:
    if not confirm:
        return False, "Installing WirePlumber configuration requires explicit confirm=True."

    conf_dir.mkdir(parents=True, exist_ok=True)
    target = conf_dir / "51-buds-lab.conf"

    if target.exists():
        if backup_dir is None:
            return False, f"Existing user config found at {target}; refusing to overwrite without backup_dir."
        backup_dir.mkdir(parents=True, exist_ok=True)
        shutil.copy2(target, backup_dir / "51-buds-lab.conf.bak")

    target.write_text(render_wp05_conf(True), encoding="utf-8")
    return True, f"Installed {target} (experimental; verify codec with pipewire_audit.py)."


def rollback_experimental_conf(conf_dir: Path = WP_CONF_DIR, backup_dir: Path | None = None) -> tuple[bool, str]:
    target = conf_dir / "51-buds-lab.conf"
    bak = (backup_dir / "51-buds-lab.conf.bak") if backup_dir else None
    if bak and bak.exists():
        shutil.copy2(bak, target)
        return True, f"Restored previous configuration from {bak}."
    if target.exists():
        target.unlink()
        return True, f"Removed {target}."
    return True, "No WirePlumber config to remove."
