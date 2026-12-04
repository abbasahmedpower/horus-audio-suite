"""
Read-Only Windows Bluetooth & Audio Audit for Redmi Buds 4 Lite.

SAFETY GUARDRAILS:
- Strictly READ-ONLY: inspects PnP devices, Audio Endpoints, Services, and Registry
  without modifying any system settings.
- All optional OS modifications are isolated in `windows_audio.py`.
"""

from __future__ import annotations

import argparse
import json
import subprocess
import sys
import winreg
from dataclasses import dataclass, field
from typing import Any

from rich.console import Console
from rich.panel import Panel
from rich.table import Table

if sys.platform == "win32":
    try:
        sys.stdout.reconfigure(encoding="utf-8")
        sys.stderr.reconfigure(encoding="utf-8")
    except Exception:
        pass

console = Console()

AVRCP_CT_KEY = r"SYSTEM\CurrentControlSet\Control\Bluetooth\Audio\AVRCP\CT"
DUCKING_KEY = r"Software\Microsoft\Multimedia\Audio"
BTH_A2DP_KEY = r"SYSTEM\CurrentControlSet\Services\BthA2dp\Parameters"

DUCKING_LABELS = {
    0: "Mute all other sounds (0)",
    1: "Reduce volume of other sounds by 80% (1)",
    2: "Reduce volume of other sounds by 50% (2)",
    3: "Do nothing (3) [Optimal]",
}


@dataclass
class AuditFinding:
    category: str
    item: str
    status: str  # OK, WARN, ISSUE, INFO
    details: str
    recommendation: str = ""


@dataclass
class AuditReport:
    device_name: str
    findings: list[AuditFinding] = field(default_factory=list)

    def add(self, category: str, item: str, status: str, details: str, recommendation: str = "") -> None:
        self.findings.append(AuditFinding(category, item, status, details, recommendation))


def run_powershell_json(ps_script: str) -> Any:
    cmd = ["powershell", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-Command", ps_script]
    proc = subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8", errors="replace")
    if proc.returncode != 0:
        raise RuntimeError(f"PowerShell error ({proc.returncode}): {proc.stderr.strip()}")
    stdout = proc.stdout.strip()
    if not stdout:
        return []
    data = json.loads(stdout)
    return data if isinstance(data, list) else [data]


def read_reg_dword(hive: int, subkey: str, value_name: str) -> int | None:
    try:
        with winreg.OpenKey(hive, subkey, 0, winreg.KEY_READ) as key:
            val, _ = winreg.QueryValueEx(key, value_name)
            return int(val)
    except OSError:
        return None


def audit_pnp_devices(device_name: str, report: AuditReport) -> None:
    # Static PowerShell query only — never interpolate external BLE/device names into PowerShell.
    ps_script = """
    $devs = Get-PnpDevice | Where-Object { $_.Class -in @('Bluetooth', 'AudioEndpoint', 'MEDIA') }
    $result = foreach ($d in $devs) {
        $connProp = Get-PnpDeviceProperty -InstanceId $d.InstanceId -KeyName 'DEVPKEY_Device_IsConnected' -ErrorAction SilentlyContinue
        [PSCustomObject]@{
            Status = $d.Status
            Class = $d.Class
            FriendlyName = $d.FriendlyName
            InstanceId = $d.InstanceId
            IsConnected = if ($connProp) { [bool]$connProp.Data } else { $null }
        }
    }
    $result | ConvertTo-Json -Depth 3
    """
    all_devices = run_powershell_json(ps_script)
    needle = device_name.lower()
    devices = [d for d in all_devices if needle in (d.get("FriendlyName") or "").lower()]
    if not devices:
        report.add(
            "Bluetooth Device",
            device_name,
            "ISSUE",
            "Device not found in Windows PnP device list.",
            "Pair the earbuds in Windows Bluetooth settings and ensure they are powered on.",
        )
        return

    bt_core = [d for d in devices if d.get("Class") == "Bluetooth" and "BTHENUM\\DEV_" in (d.get("InstanceId") or "")]
    if bt_core:
        dev = bt_core[0]
        connected = dev.get("IsConnected")
        status = dev.get("Status")
        if status == "OK" and connected is True:
            report.add("Connection", dev["FriendlyName"], "OK", f"Connected (Status={status}, IsConnected=True)")
        else:
            report.add("Connection", dev["FriendlyName"], "WARN", f"Status={status}, IsConnected={connected}")

    stereo_eps = [d for d in devices if d.get("Class") == "AudioEndpoint" and "stereo" in (d.get("FriendlyName") or "").lower()]
    if stereo_eps:
        ep = stereo_eps[0]
        is_ok = ep.get("Status") == "OK"
        report.add("A2DP Stereo", ep["FriendlyName"], "OK" if is_ok else "WARN", f"Status={ep.get('Status')}, IsConnected={ep.get('IsConnected')}")

    hfp_eps = [d for d in devices if "hands-free" in (d.get("FriendlyName") or "").lower() and d.get("Status") == "OK"]
    if hfp_eps:
        report.add(
            "HFP / Hands-Free",
            f"{len(hfp_eps)} active HFP endpoint(s)",
            "WARN",
            ", ".join(f"{d['FriendlyName']} ({d['Class']})" for d in hfp_eps),
            "Keep Stereo Headphones selected for media; use an external mic if HFP degrades audio.",
        )
    else:
        report.add("HFP / Hands-Free", "Hands-Free AG", "OK", "No active Hands-Free endpoints detected.")


def audit_registry(report: AuditReport) -> None:
    abs_vol = read_reg_dword(winreg.HKEY_LOCAL_MACHINE, AVRCP_CT_KEY, "DisableAbsoluteVolume")
    if abs_vol is None:
        report.add("Registry (AVRCP)", "DisableAbsoluteVolume", "INFO", "Not set (Windows default: Absolute Volume enabled).")
    elif abs_vol == 0:
        report.add("Registry (AVRCP)", "DisableAbsoluteVolume", "OK", "Value = 0 (Absolute Volume sync enabled; measure before changing).")
    else:
        report.add("Registry (AVRCP)", "DisableAbsoluteVolume", "INFO", f"Value = {abs_vol} (Absolute Volume disabled; independent OS/earbud volume).")

    ducking = read_reg_dword(winreg.HKEY_CURRENT_USER, DUCKING_KEY, "UserDuckingPreference")
    if ducking == 3:
        report.add("Registry (Audio)", "UserDuckingPreference", "OK", DUCKING_LABELS[3])
    else:
        report.add("Registry (Audio)", "UserDuckingPreference", "INFO", DUCKING_LABELS.get(ducking, f"Value = {ducking}"))

    mono = read_reg_dword(winreg.HKEY_CURRENT_USER, DUCKING_KEY, "AccessibilityMonoMixState")
    report.add("Spatial / Audio", "Mono Audio", "WARN" if mono == 1 else "OK", f"AccessibilityMonoMixState = {mono}")

    aac = read_reg_dword(winreg.HKEY_LOCAL_MACHINE, BTH_A2DP_KEY, "BluetoothAacEnable")
    report.add("Registry (Codec)", "BluetoothAacEnable", "INFO", f"Value = {aac} (None = Windows default policy)")


def audit_services(report: AuditReport) -> None:
    ps = "Get-Service -Name bthserv, BthAvctpSvc, AudioEndpointBuilder, Audiosrv -ErrorAction SilentlyContinue | Select-Object Name, DisplayName, Status | ConvertTo-Json -Depth 2"
    for svc in run_powershell_json(ps):
        running = svc.get("Status") in (4, "Running")
        report.add("Windows Service", f"{svc.get('Name')} ({svc.get('DisplayName')})", "OK" if running else "ISSUE", f"Status={svc.get('Status')}")


def render_report(report: AuditReport) -> None:
    console.print(Panel.fit(f"[bold cyan]Windows Audio & Bluetooth Audit (v2)[/bold cyan]\nTarget: [bold]{report.device_name}[/bold] | Mode: [green]READ-ONLY[/green]", border_style="cyan"))
    table = Table(show_header=True, header_style="bold magenta", expand=True)
    table.add_column("Category", style="cyan", width=18)
    table.add_column("Check", width=28)
    table.add_column("Status", width=8)
    table.add_column("Details")
    styles = {"OK": "[bold green]OK[/bold green]", "WARN": "[bold yellow]WARN[/bold yellow]", "ISSUE": "[bold red]ISSUE[/bold red]", "INFO": "[dim cyan]INFO[/dim cyan]"}
    recs = []
    for f in report.findings:
        table.add_row(f.category, f.item, styles.get(f.status, f.status), f.details)
        if f.recommendation:
            recs.append(f"• [{f.category}] {f.recommendation}")
    console.print(table)
    if recs:
        console.print(Panel("\n".join(recs), title="[bold yellow]Observations & Recommendations[/bold yellow]", border_style="yellow"))


def main() -> int:
    parser = argparse.ArgumentParser(description="Read-Only Windows Bluetooth & Audio Audit.")
    parser.add_argument("--device", default="Redmi Buds 4 Lite", help="Target Bluetooth device name.")
    args = parser.parse_args()

    report = AuditReport(device_name=args.device)
    try:
        audit_pnp_devices(args.device, report)
    except Exception as exc:
        report.add("PowerShell PnP", "Device Query", "ISSUE", str(exc))
    audit_registry(report)
    try:
        audit_services(report)
    except Exception as exc:
        report.add("Windows Service", "Service Query", "ISSUE", str(exc))
    render_report(report)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
