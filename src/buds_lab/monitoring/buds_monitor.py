"""
Phase 3: Capability-First Live BLE Monitor & Telemetry Analyzer (Read-Only).

- Uses passive BleakScanner only (no GATT writes, no fuzzing).
- Explicitly distinguishes BLE Advertising RSSI from Classic A2DP link quality.
- Supports --background/--silent headless mode and --replay-log offline testing.
"""

from __future__ import annotations

import argparse
import asyncio
import json
import math
import re
import sys
import time
from collections import deque
from dataclasses import dataclass, field
from datetime import datetime
from pathlib import Path

from bleak import BleakScanner
from rich.console import Console
from rich.live import Live
from rich.panel import Panel
from rich.table import Table
from rich.text import Text

from buds_lab.core.device_detector import DEFAULT_TARGET_NAME, DeviceCapabilities
from buds_lab.monitoring.battery_monitor import FastPairPacket, SlotTracker, decode_fast_pair
from buds_lab.monitoring.notification_manager import NotificationManager

if sys.platform == "win32":
    try:
        sys.stdout.reconfigure(encoding="utf-8")
        sys.stderr.reconfigure(encoding="utf-8")
    except Exception:
        pass

SAFETY_MODE = "PASSIVE_READ_ONLY_ADV_SCAN"
PROJECT_ROOT = Path(__file__).resolve().parents[3]
LOGS_DIR = PROJECT_ROOT / "logs"

console = Console()


@dataclass
class RadioTelemetry:
    samples: deque[tuple[float, int]] = field(default_factory=lambda: deque(maxlen=40))
    high_jitter_streak: int = 0
    last_jitter_alert_ts: float = 0.0

    def add(self, ts: float, rssi: int | None) -> None:
        if rssi is None:
            return
        self.samples.append((ts, rssi))
        _, jitter, _, _ = self.metrics()
        if jitter is not None and jitter > 10.0:
            self.high_jitter_streak += 1
        else:
            self.high_jitter_streak = 0

    def should_alert_jitter(self, now_ts: float) -> bool:
        if self.high_jitter_streak >= 8 and (now_ts - self.last_jitter_alert_ts) > 120.0:
            self.last_jitter_alert_ts = now_ts
            return True
        return False

    def metrics(self) -> tuple[float | None, float | None, float | None, str]:
        if not self.samples:
            return (None, None, None, "Waiting...")
        rssis = [s[1] for s in self.samples]
        avg = sum(rssis) / len(rssis)
        jitter = math.sqrt(sum((x - avg) ** 2 for x in rssis) / len(rssis)) if len(rssis) >= 2 else 0.0
        span = self.samples[-1][0] - self.samples[0][0]
        rate = (len(self.samples) - 1) / span if span > 0.5 and len(rssis) > 1 else None
        if jitter > 10.0:
            risk = "[bold red]CRITICAL Jitter (>10 dBm)[/bold red]"
        elif jitter > 6.5 or avg < -82:
            risk = "[bold red]High 2.4GHz Interference[/bold red]"
        elif jitter > 3.5 or avg < -72:
            risk = "[yellow]Moderate Jitter[/yellow]"
        else:
            risk = "[green]Stable[/green]"
        return (avg, jitter, rate, risk)


@dataclass
class MonitorState:
    target_name: str
    notifier: NotificationManager
    log_telemetry: bool = True
    device_name: str = "-"
    address: str = "-"
    rssi: int | None = None
    packet_count: int = 0
    last_seen: str = "-"
    last_alert: str = "-"
    last_packet: FastPairPacket | None = None
    known_addresses: set[str] = field(default_factory=set)
    capabilities: DeviceCapabilities = field(default_factory=DeviceCapabilities)
    left_tel: SlotTracker = field(default_factory=lambda: SlotTracker("Left Earbud"))
    right_tel: SlotTracker = field(default_factory=lambda: SlotTracker("Right Earbud"))
    case_tel: SlotTracker = field(default_factory=lambda: SlotTracker("Charging Case"))
    radio: RadioTelemetry = field(default_factory=RadioTelemetry)


def build_dashboard(state: MonitorState) -> Panel:
    info = Table.grid(padding=(0, 2))
    info.add_column(style="bold cyan", width=22)
    info.add_column(style="white")

    avg_rssi, jitter, pkt_rate, risk = state.radio.metrics()
    ble_rssi_txt = f"{state.rssi} dBm" if state.rssi is not None else "N/A"
    if avg_rssi is not None and jitter is not None:
        rate_txt = f"{pkt_rate:.2f} pkt/s" if pkt_rate is not None else "calc..."
        radio_txt = f"Avg {avg_rssi:.1f} dBm | Jitter ±{jitter:.1f} dBm | {rate_txt} | {risk}"
    else:
        radio_txt = "Collecting BLE RSSI samples..."

    caps = state.capabilities
    cap_summary = (
        f"0xFE2C={'Yes' if caps.fast_pair_observed else 'No'} | "
        f"L={'Yes' if caps.left_battery_observed else 'No'} | "
        f"R={'Yes' if caps.right_battery_observed else 'No'} | "
        f"Case={'Yes' if caps.case_battery_observed else 'Not Exposed'}"
    )

    info.add_row("Safety Mode:", f"[bold green]{SAFETY_MODE}[/bold green]")
    info.add_row("Target / Seen:", f"{state.target_name} | [bold]{state.device_name}[/bold] ({state.address})")
    info.add_row("Observed Capabilities:", cap_summary)
    info.add_row("BLE Adv RSSI:", f"{ble_rssi_txt} [dim](BLE beacon only; != Classic A2DP RSSI)[/dim]")
    info.add_row("2.4GHz Stability:", radio_txt)
    info.add_row("Packets / Last:", f"{state.packet_count} | {state.last_seen}")
    info.add_row("Last Alert:", state.last_alert)

    bat = Table(title="Battery Telemetry (Reported Only When Proven Available)", expand=True)
    bat.add_column("Component", style="bold white", width=16)
    bat.add_column("Level", width=18)
    bat.add_column("Status", width=20)
    bat.add_column("Drain Rate", width=16)
    bat.add_column("Est. Left", width=14)
    bat.add_column("Raw", style="dim", width=6)

    pkt = state.last_packet
    for label, slot, tel in (
        ("Left Earbud (L)", pkt.left if pkt else None, state.left_tel),
        ("Right Earbud (R)", pkt.right if pkt else None, state.right_tel),
        ("Charging Case", pkt.case if pkt else None, state.case_tel),
    ):
        if slot is None or not slot.is_available:
            status = "Not Exposed / In-Ear" if slot else "Waiting..."
            raw_s = f"0x{slot.raw_byte:02x}" if slot else "-"
            bat.add_row(label, Text("N/A", style="dim"), status, "-", "-", raw_s)
        else:
            rate_str, eta_str = tel.drain_summary()
            color = "green" if slot.level >= 50 else ("yellow" if slot.level >= 20 else "red")
            status = "Charging" if slot.charging else "Discharging"
            bat.add_row(label, Text(f"{slot.level}%", style=color), status, rate_str, eta_str, f"0x{slot.raw_byte:02x}")

    container = Table.grid(expand=True)
    container.add_row(info)
    container.add_row("")
    container.add_row(bat)
    if pkt:
        container.add_row("")
        container.add_row(Text(f"Raw 0xFE2C Hex: {pkt.raw_hex}", style="dim"))

    return Panel(container, title="[bold cyan]HORUS — BLE Capability & Telemetry Monitor (v2)[/bold cyan]", border_style="cyan")


def process_packet(state: MonitorState, pkt: FastPairPacket, now_ts: float) -> None:
    state.capabilities.fast_pair_observed = True
    if pkt.left and pkt.left.is_available:
        state.capabilities.left_battery_observed = True
        if pkt.left.charging:
            state.capabilities.charging_state_observed = True
    if pkt.right and pkt.right.is_available:
        state.capabilities.right_battery_observed = True
        if pkt.right.charging:
            state.capabilities.charging_state_observed = True
    if pkt.case and pkt.case.is_available:
        state.capabilities.case_battery_observed = True

    for name, slot, tel in (("L", pkt.left, state.left_tel), ("R", pkt.right, state.right_tel), ("Case", pkt.case, state.case_tel)):
        msg = tel.update(slot, now_ts, state.notifier)
        if msg:
            state.last_alert = f"[{datetime.now().strftime('%H:%M:%S')}] {name}: {msg}"

    if state.radio.should_alert_jitter(now_ts):
        _, jitter, _, _ = state.radio.metrics()
        state.last_alert = f"[{datetime.now().strftime('%H:%M:%S')}] Radio: High Jitter (±{jitter:.1f} dBm)"
        state.notifier.notify("jitter", "Redmi Buds 4 Lite — 2.4GHz Interference", f"High BLE RSSI jitter (±{jitter:.1f} dBm).")

    if state.log_telemetry:
        LOGS_DIR.mkdir(parents=True, exist_ok=True)
        rec = {
            "ts": datetime.now().isoformat(timespec="seconds"),
            "address": state.address,
            "ble_rssi": state.rssi,
            "left": pkt.left.level if pkt.left else None,
            "right": pkt.right.level if pkt.right else None,
            "case": pkt.case.level if pkt.case else None,
            "raw_hex": pkt.raw_hex,
        }
        with open(LOGS_DIR / "telemetry_log.jsonl", "a", encoding="utf-8") as f:
            f.write(json.dumps(rec) + "\n")


def replay_from_log(log_path: Path, target_name: str, notifier: NotificationManager) -> int:
    if not log_path.exists():
        console.print(f"[red]Log file not found: {log_path}[/red]")
        return 1
    pattern = re.compile(r"\[(?P<ts>[^\]]+)\]\s+ADV_SVC\(0000fe2c\)\s+->\s+(?P<hex>[0-9a-fA-F ]+)")
    state = MonitorState(
        target_name=target_name,
        notifier=notifier,
        log_telemetry=False,
        device_name=f"{target_name} (Log Replay)",
        address="51:1E:C0:FB:37:72",
    )
    base_ts = time.monotonic()
    for i, line in enumerate(log_path.read_text(encoding="utf-8", errors="replace").splitlines()):
        m = pattern.search(line)
        if not m:
            continue
        pkt = decode_fast_pair(bytes.fromhex(m.group("hex").strip()))
        state.packet_count += 1
        state.last_seen = m.group("ts")
        state.last_packet = pkt
        process_packet(state, pkt, base_ts + i * 0.5)
    console.print(build_dashboard(state))
    return 0


async def run_live(target_name: str, duration: float, all_fe2c: bool, notifier: NotificationManager, background: bool) -> int:
    state = MonitorState(target_name=target_name, notifier=notifier)

    def callback(device, adv_data) -> None:
        name = (device.name or adv_data.local_name or "").strip()
        name_match = target_name.lower() in name.lower()
        addr_match = device.address in state.known_addresses
        fe2c_payload = None
        for uuid, data in (adv_data.service_data or {}).items():
            if uuid.lower().startswith("0000fe2c"):
                fe2c_payload = bytes(data)
                break
        if name_match:
            state.known_addresses.add(device.address)
        if not (name_match or addr_match or (all_fe2c and fe2c_payload is not None)):
            return
        now_ts = time.monotonic()
        state.device_name = name or state.device_name
        state.address = device.address
        state.rssi = adv_data.rssi
        state.radio.add(now_ts, adv_data.rssi)
        state.last_seen = datetime.now().strftime("%H:%M:%S.%f")[:-3]
        if fe2c_payload is not None:
            pkt = decode_fast_pair(fe2c_payload)
            state.packet_count += 1
            state.last_packet = pkt
            process_packet(state, pkt, now_ts)

    scanner = BleakScanner(detection_callback=callback)
    await scanner.start()
    start = asyncio.get_running_loop().time()
    try:
        if background:
            print(f"[{SAFETY_MODE}] Background monitor active. Logging to {LOGS_DIR / 'telemetry_log.jsonl'}")
            while True:
                await asyncio.sleep(1.0)
                if duration > 0 and (asyncio.get_running_loop().time() - start) >= duration:
                    break
        else:
            with Live(build_dashboard(state), console=console, refresh_per_second=4) as live:
                while True:
                    await asyncio.sleep(0.25)
                    live.update(build_dashboard(state))
                    if duration > 0 and (asyncio.get_running_loop().time() - start) >= duration:
                        break
    except (asyncio.CancelledError, KeyboardInterrupt):
        pass
    finally:
        await scanner.stop()
    return 0


def main() -> int:
    parser = argparse.ArgumentParser(description="Capability-first passive BLE telemetry monitor (v2).")
    parser.add_argument("--device", default=DEFAULT_TARGET_NAME)
    parser.add_argument("--duration", type=float, default=0.0)
    parser.add_argument("--all-fe2c", action="store_true")
    parser.add_argument("--no-sound", action="store_true")
    parser.add_argument("--no-toast", action="store_true")
    parser.add_argument("--background", "--silent", action="store_true", dest="background")
    parser.add_argument("--replay-log", type=Path, default=None)
    args = parser.parse_args()

    notifier = NotificationManager(sound_enabled=not args.no_sound, toast_enabled=not args.no_toast)
    if args.replay_log is not None:
        return replay_from_log(args.replay_log, args.device, notifier)
    return asyncio.run(run_live(args.device, args.duration, args.all_fe2c, notifier, args.background))


if __name__ == "__main__":
    raise SystemExit(main())
