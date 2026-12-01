"""
Phase 2: DSP Preset Generator for Windows (Equalizer APO) & Linux (EasyEffects).

Reads profile JSONs from `dsp_profiles/redmi_buds4_lite/`, calculates true summed
filter peak and safe negative Preamp via `dsp_engine`, and exports:
- `dsp_profiles/windows/redmi_buds4_lite_eq.txt`
- `dsp_profiles/linux/redmi_buds4_lite.easyeffects`
"""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

from rich.console import Console
from rich.panel import Panel
from rich.table import Table

from buds_lab.audio.dsp_engine import PeakingFilter, compute_safe_preamp

if sys.platform == "win32":
    try:
        sys.stdout.reconfigure(encoding="utf-8")
        sys.stderr.reconfigure(encoding="utf-8")
    except Exception:
        pass

console = Console()

PROJECT_ROOT = Path(__file__).resolve().parents[3]
PROFILES_DIR = PROJECT_ROOT / "dsp_profiles" / "redmi_buds4_lite"
WINDOWS_OUT = PROJECT_ROOT / "dsp_profiles" / "windows" / "redmi_buds4_lite_eq.txt"
LINUX_OUT = PROJECT_ROOT / "dsp_profiles" / "linux" / "redmi_buds4_lite.easyeffects"


def load_profile(profile_name: str) -> dict:
    path = PROFILES_DIR / f"{profile_name}.json"
    if not path.exists():
        raise FileNotFoundError(f"Profile not found: {path}")
    return json.loads(path.read_text(encoding="utf-8"))


def export_equalizer_apo(profile: dict, filters: list[PeakingFilter], preamp_db: float, max_peak_db: float) -> str:
    """
    Generate valid Equalizer APO config using `Preamp:` and `Filter: ON PK ...`.
    Does NOT emit unsupported `Limiter:` commands.
    """
    lines = [
        f"# HORUS Redmi Buds 4 Lite — Profile: {profile.get('name', 'unnamed')}",
        f"# Status: {profile.get('status', 'experimental')} | Verified by measurement: {profile.get('verified_by_measurement', False)}",
        f"# Calculated summed EQ peak: {max_peak_db:+.2f} dB -> Safe Preamp: {preamp_db:.2f} dB",
        "# Note: Equalizer APO has no native Limiter command; use a VST Limiter if needed.",
        f"Preamp: {preamp_db:.2f} dB",
    ]
    for idx, flt in enumerate(filters, start=1):
        lines.append(f"Filter {idx}: ON PK Fc {flt.freq_hz:.0f} Hz Gain {flt.gain_db:+.2f} dB Q {flt.q:.2f}")
    lines.append("")
    return "\n".join(lines)


def export_easyeffects(profile: dict, filters: list[PeakingFilter], preamp_db: float) -> dict:
    """Generate EasyEffects (PipeWire) output equalizer JSON."""
    bands = {}
    for idx, flt in enumerate(filters):
        bands[f"band{idx}"] = {
            "frequency": float(flt.freq_hz),
            "gain": float(flt.gain_db),
            "mode": "RLC (BT)",
            "mute": False,
            "q": float(flt.q),
            "slope": "x1",
            "solo": False,
            "type": "Bell",
            "width": 4.0,
        }
    return {
        "output": {
            "blocklist": [],
            "plugins_order": ["equalizer#0"],
            "equalizer#0": {
                "balance": 0.0,
                "bypass": False,
                "input-gain": float(preamp_db),
                "left": bands,
                "mode": "IIR",
                "num-bands": len(filters),
                "output-gain": 0.0,
                "pitch-left": 0.0,
                "pitch-right": 0.0,
                "right": dict(bands),
                "split-channels": False,
            },
            "meta": {
                "name": f"Redmi Buds 4 Lite ({profile.get('name', 'default')})",
                "verified_by_measurement": bool(profile.get("verified_by_measurement", False)),
            },
        }
    }


def generate_from_profile(profile_name: str = "default", headroom_db: float = 1.0) -> tuple[Path, Path, float, float]:
    profile = load_profile(profile_name)
    filters = [
        PeakingFilter(freq_hz=float(b["freq_hz"]), gain_db=float(b["gain_db"]), q=float(b.get("q", 1.41)))
        for b in profile.get("filters", [])
    ]
    peak_freq, max_peak_db, preamp_db = compute_safe_preamp(filters, headroom_db=headroom_db)

    WINDOWS_OUT.parent.mkdir(parents=True, exist_ok=True)
    LINUX_OUT.parent.mkdir(parents=True, exist_ok=True)

    WINDOWS_OUT.write_text(export_equalizer_apo(profile, filters, preamp_db, max_peak_db), encoding="utf-8")
    LINUX_OUT.write_text(json.dumps(export_easyeffects(profile, filters, preamp_db), indent=2), encoding="utf-8")
    return WINDOWS_OUT, LINUX_OUT, max_peak_db, preamp_db


def main() -> int:
    parser = argparse.ArgumentParser(description="Generate Equalizer APO & EasyEffects presets with summed-peak Preamp.")
    parser.add_argument(
        "--profile",
        choices=["default", "experimental_bass", "ear_tips_converter"],
        default="default",
        help="Profile JSON in dsp_profiles/redmi_buds4_lite/ (default: default).",
    )
    parser.add_argument("--headroom", type=float, default=1.0, help="Extra safety headroom in dB (default: 1.0).")
    args = parser.parse_args()

    profile = load_profile(args.profile)
    win_path, lin_path, max_peak_db, preamp_db = generate_from_profile(args.profile, args.headroom)

    table = Table(title=f"DSP Profile: {args.profile}", expand=False)
    table.add_column("Freq", style="cyan", justify="right")
    table.add_column("Gain", justify="right")
    table.add_column("Q", style="dim", justify="right")
    for b in profile.get("filters", []):
        table.add_row(f"{b['freq_hz']} Hz", f"{b['gain_db']:+.1f} dB", f"{b.get('q', 1.41):.2f}")

    console.print(
        Panel.fit(
            f"[bold cyan]HORUS DSP Engine (v2)[/bold cyan]\n"
            f"Profile: [bold]{args.profile}[/bold] | Verified by measurement: "
            f"[{'green' if profile.get('verified_by_measurement') else 'yellow'}]{profile.get('verified_by_measurement', False)}[/]\n"
            f"Summed Peak: [yellow]{max_peak_db:+.2f} dB[/yellow] | Calculated Preamp: [bold green]{preamp_db:.2f} dB[/bold green]",
            border_style="cyan",
        )
    )
    console.print(table)
    console.print(f"[green]✓ Windows Equalizer APO:[/green] {win_path}")
    console.print(f"[green]✓ Linux EasyEffects:[/green]     {lin_path}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
