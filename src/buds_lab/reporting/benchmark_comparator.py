"""
Phase 4: Cross-Device Benchmark Comparator for HORUS Audio Suite.

Reads exported JSON benchmark reports from up to 3+ Android phones plus Windows
and Fedora Linux, and generates a structured Markdown + HTML comparison report.
"""

from __future__ import annotations

import argparse
import html
import json
from dataclasses import dataclass
from pathlib import Path
from typing import Any


@dataclass
class DeviceBenchmarkEntry:
    label: str
    platform: str
    dsp_backend: str
    max_boost_db: float | None
    limiter_threshold_db: float | None
    av_sync_median_ms: float | None
    av_sync_p95_ms: float | None
    codec: str
    left_battery: int | None
    right_battery: int | None
    ble_rssi: int | None


def parse_benchmark_json(path: Path) -> DeviceBenchmarkEntry:
    raw: dict[str, Any] = json.loads(path.read_text(encoding="utf-8"))
    if "phone_model" in raw:
        label = f"{raw.get('manufacturer', '')} {raw['phone_model']}".strip()
        platform = f"Android {raw.get('android_version', '?')}"
    else:
        label = raw.get("host_name", path.stem)
        platform = raw.get("platform", "Desktop")

    return DeviceBenchmarkEntry(
        label=label,
        platform=platform,
        dsp_backend=str(raw.get("dsp_backend", "Not Verified")),
        max_boost_db=raw.get("max_boost_db"),
        limiter_threshold_db=raw.get("limiter_threshold_db"),
        av_sync_median_ms=raw.get("av_sync_median_ms"),
        av_sync_p95_ms=raw.get("av_sync_p95_ms"),
        codec=str(raw.get("codec", "Not Verified")),
        left_battery=raw.get("left_battery_percent"),
        right_battery=raw.get("right_battery_percent"),
        ble_rssi=raw.get("ble_rssi_dbm"),
    )


def render_markdown(entries: list[DeviceBenchmarkEntry]) -> str:
    lines = [
        "# HORUS Audio Suite — Multi-Device Benchmark Comparison",
        "**By Eng. Abbas Aboalatta | بواسطة المهندس عباس أبو العطا**",
        "",
        "| Device / Host | Platform | DSP Backend | MaxBoost (dB) | Limiter (dB) | Median Latency | P95 Latency | Codec | Battery (L/R) | BLE RSSI |",
        "|---|---|---|---:|---:|---:|---:|---|---|---:|",
    ]
    for e in entries:
        boost = f"+{e.max_boost_db:.1f}" if e.max_boost_db is not None else "N/A"
        lim = f"{e.limiter_threshold_db:.1f}" if e.limiter_threshold_db is not None else "N/A"
        med = f"{e.av_sync_median_ms:.1f} ms" if e.av_sync_median_ms is not None else "N/A"
        p95 = f"{e.av_sync_p95_ms:.1f} ms" if e.av_sync_p95_ms is not None else "N/A"
        bat = f"{e.left_battery if e.left_battery is not None else 'N/A'}% / {e.right_battery if e.right_battery is not None else 'N/A'}%"
        rssi = f"{e.ble_rssi} dBm" if e.ble_rssi is not None else "N/A"
        lines.append(
            f"| {e.label} | {e.platform} | {e.dsp_backend} | {boost} | {lim} | {med} | {p95} | {e.codec} | {bat} | {rssi} |"
        )
    lines.append("")
    return "\n".join(lines)


def render_html(entries: list[DeviceBenchmarkEntry]) -> str:
    rows = []
    for e in entries:
        boost = f"+{e.max_boost_db:.1f} dB" if e.max_boost_db is not None else "N/A"
        lim = f"{e.limiter_threshold_db:.1f} dB" if e.limiter_threshold_db is not None else "N/A"
        med = f"{e.av_sync_median_ms:.1f} ms" if e.av_sync_median_ms is not None else "N/A"
        p95 = f"{e.av_sync_p95_ms:.1f} ms" if e.av_sync_p95_ms is not None else "N/A"
        bat = f"{e.left_battery if e.left_battery is not None else 'N/A'}% / {e.right_battery if e.right_battery is not None else 'N/A'}%"
        rssi = f"{e.ble_rssi} dBm" if e.ble_rssi is not None else "N/A"
        rows.append(
            "<tr>"
            f"<td>{html.escape(e.label)}</td>"
            f"<td>{html.escape(e.platform)}</td>"
            f"<td>{html.escape(e.dsp_backend)}</td>"
            f"<td>{boost}</td>"
            f"<td>{lim}</td>"
            f"<td>{med}</td>"
            f"<td>{p95}</td>"
            f"<td>{html.escape(e.codec)}</td>"
            f"<td>{bat}</td>"
            f"<td>{rssi}</td>"
            "</tr>"
        )
    return (
        "<!DOCTYPE html><html lang='en'><head><meta charset='utf-8'>"
        "<title>HORUS Audio Suite Benchmark</title>"
        "<style>body{font-family:sans-serif;background:#0f141b;color:#dee2ec;padding:24px}"
        "h1{color:#ffd166}table{width:100%;border-collapse:collapse;margin-top:16px}"
        "th,td{border:1px solid #30353d;padding:10px;text-align:left}"
        "th{background:#1f2630;color:#ffd166}</style></head><body>"
        "<h1>HORUS Audio Suite — Multi-Device Benchmark Comparison</h1>"
        "<p>By Eng. Abbas Aboalatta | بواسطة المهندس عباس أبو العطا</p>"
        "<table><thead><tr>"
        "<th>Device</th><th>Platform</th><th>DSP Backend</th><th>MaxBoost</th>"
        "<th>Limiter</th><th>Median</th><th>P95</th><th>Codec</th><th>Battery L/R</th><th>BLE RSSI</th>"
        "</tr></thead><tbody>"
        + "".join(rows)
        + "</tbody></table></body></html>"
    )


def compare_reports(input_files: list[Path], out_dir: Path) -> tuple[Path, Path]:
    entries = [parse_benchmark_json(p) for p in input_files]
    out_dir.mkdir(parents=True, exist_ok=True)
    md_path = out_dir / "benchmark_comparison.md"
    html_path = out_dir / "benchmark_comparison.html"
    md_path.write_text(render_markdown(entries), encoding="utf-8")
    html_path.write_text(render_html(entries), encoding="utf-8")
    return md_path, html_path


def main() -> int:
    parser = argparse.ArgumentParser(description="Compare Android/Windows/Fedora benchmark JSON reports.")
    parser.add_argument("inputs", nargs="+", type=Path, help="Input JSON benchmark files.")
    parser.add_argument("--out-dir", type=Path, default=Path("reports"))
    args = parser.parse_args()
    md_path, html_path = compare_reports(args.inputs, args.out_dir)
    print(f"Generated Markdown: {md_path}")
    print(f"Generated HTML:     {html_path}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
