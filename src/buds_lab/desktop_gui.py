"""
HORUS Audio Suite — Desktop GUI (Tkinter / ttk).

Real launchable desktop application providing:
- Home / Dashboard (Live host Bluetooth/AudioEndpoint status + bounded passive BLE 0xFE2C scan)
- Device Center (Discovered BLE devices + DeviceAdapterRegistry capability matrix)
- Audio Studio (10-band EQ, presets, safe preamp calculation, Equalizer APO export)
- Multipoint & Diagnostics (Host link state + JSON diagnostic report export)
- Settings (Theme Dark/Light, Language EN/AR, Read-Only Safety Policy)
"""

from __future__ import annotations

import asyncio
import hashlib
import json
import sys
import threading
import shutil
import socket
import tkinter as tk
from pathlib import Path
from tkinter import filedialog, messagebox, ttk
from typing import Any

from buds_lab.audio.aether_spatial import (
    AETHER_PRESETS,
    AetherRenderMode,
    inspect_windows_spatial_sound,
)
from buds_lab.audio.dsp_engine import BiquadFilter, compute_safe_preamp
from buds_lab.core.device_sdk import DeviceAdapterRegistry
from buds_lab.engineering_lab import (
    OperationClass,
    OperationRequest,
    SafetyGate,
    VirtualDeviceModel,
    analyze_touch_events,
    triage_firmware_file,
)
from buds_lab.monitoring.battery_monitor import FastPairParseStatus, decode_fast_pair
from buds_lab.monitoring.case_battery import BatteryComponent, parse_fast_pair_to_canonical
from buds_lab.sentry_init import init_sentry

PROJECT_ROOT = Path(__file__).resolve().parents[2]
BAND_CENTERS_HZ = [31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000]

PRESETS: dict[str, list[float]] = {
    "Original (Bypass)": [0.0] * 10,
    "Balanced": [1.0, 1.5, 1.0, 0.5, 0.0, 0.0, -0.5, 0.0, 1.0, 1.0],
    "Controlled Bass": [3.0, 4.0, 3.0, 1.0, -0.5, 0.0, 0.0, 0.5, 0.5, 0.0],
    "Vocal Clarity": [-2.5, -1.5, -0.5, 0.5, 1.5, 2.5, 2.0, 1.0, 0.5, 0.0],
}


class HorusDesktopApp:
    def __init__(self, root: tk.Tk) -> None:
        self.root = root
        self.root.title("HORUS Audio Suite — Desktop")
        self.root.geometry("920x640")
        self.root.minsize(760, 520)
        ico_path = PROJECT_ROOT / "docs" / "branding" / "horus_app_icon.ico"
        if ico_path.exists():
            try:
                self.root.iconbitmap(str(ico_path))
            except Exception:
                pass

        self.dark_mode = tk.BooleanVar(value=True)
        self.lang_ar = tk.BooleanVar(value=False)
        self.scanning = False
        self._closing = False
        self.root.protocol("WM_DELETE_WINDOW", self.shutdown)

        self.registry = DeviceAdapterRegistry(allow_code_adapters=False)
        devices_dir = PROJECT_ROOT / "devices"
        if devices_dir.exists():
            self.registry.discover_packs(devices_dir)

        self.host_status_var = tk.StringVar(value="Host link: Not inspected yet")
        self.ble_status_var = tk.StringVar(value="BLE 0xFE2C: Idle (click Scan BLE)")
        self.battery_var = tk.StringVar(value="Left: --  |  Right: --  |  Case: Unavailable")
        self.preamp_var = tk.StringVar(value="Safe Preamp: 0.0 dB")
        self.preset_var = tk.StringVar(value="Balanced")
        self.maxboost_enabled_var = tk.BooleanVar(value=False)
        self.maxboost_percent_var = tk.IntVar(value=0)
        self.maxboost_status_var = tk.StringVar(
            value="HORUS Preview DSP: OFF (+0.0 dB) | System-wide Windows APO: NOT ACTIVE"
        )

        self.eq_vars = [tk.DoubleVar(value=v) for v in PRESETS["Balanced"]]
        self.discovered_rows: list[dict[str, Any]] = []

        self._build_ui()
        self._apply_theme()
        self.refresh_host_status()

    def _build_ui(self) -> None:
        self.header = ttk.Frame(self.root, padding=10)
        self.header.pack(fill="x")
        self.title_lbl = ttk.Label(self.header, text="HORUS Audio Suite", font=("Segoe UI", 15, "bold"))
        self.title_lbl.pack(side="left")
        ttk.Label(self.header, text="Eng/Abbas AboAlatta • CyberHorus Tech • Read-Only Safe Mode").pack(side="right")

        self.nb = ttk.Notebook(self.root)
        self.nb.pack(fill="both", expand=True, padx=10, pady=(0, 10))

        self.tab_home = ttk.Frame(self.nb, padding=12)
        self.tab_devices = ttk.Frame(self.nb, padding=12)
        self.tab_audio = ttk.Frame(self.nb, padding=12)
        self.tab_spatial = ttk.Frame(self.nb, padding=12)
        self.tab_diag = ttk.Frame(self.nb, padding=12)
        self.tab_lab = ttk.Frame(self.nb, padding=12)
        self.tab_settings = ttk.Frame(self.nb, padding=12)

        self.nb.add(self.tab_home, text="Home")
        self.nb.add(self.tab_devices, text="Device Center")
        self.nb.add(self.tab_audio, text="Audio Studio")
        self.nb.add(self.tab_spatial, text="Spatial (AETHER)")
        self.nb.add(self.tab_diag, text="Diagnostics")
        self.nb.add(self.tab_lab, text="Engineering Lab")
        self.nb.add(self.tab_settings, text="Settings")

        self._build_home()
        self._build_devices()
        self._build_audio()
        self._build_spatial()
        self._build_diag()
        self._build_lab()
        self._build_settings()

    def _build_home(self) -> None:
        mb_frame = ttk.LabelFrame(self.tab_home, text="HORUS MaxBoost Quick Panel", padding=10)
        mb_frame.pack(fill="x", pady=(0, 10))
        mb_top = ttk.Frame(mb_frame)
        mb_top.pack(fill="x")
        ttk.Checkbutton(
            mb_top,
            text="Volume Boost Preview (Requested +0..+64 dB, -1.0 dBTP limiter; >+20 dB caution)",
            variable=self.maxboost_enabled_var,
            command=self._update_maxboost_state,
        ).pack(side="left")
        ttk.Scale(
            mb_frame,
            from_=0,
            to=100,
            orient="horizontal",
            variable=self.maxboost_percent_var,
            command=lambda _v: self._update_maxboost_state(),
        ).pack(fill="x", pady=6)
        ttk.Label(mb_frame, textvariable=self.maxboost_status_var).pack(anchor="w")

        ttk.Label(self.tab_home, textvariable=self.host_status_var, font=("Segoe UI", 11, "bold")).pack(anchor="w", pady=4)
        ttk.Label(self.tab_home, textvariable=self.battery_var, font=("Segoe UI", 13)).pack(anchor="w", pady=6)
        ttk.Label(self.tab_home, textvariable=self.ble_status_var).pack(anchor="w", pady=4)

        btn_row = ttk.Frame(self.tab_home)
        btn_row.pack(fill="x", pady=10)
        ttk.Button(btn_row, text="Refresh Host Audio/BT", command=self.refresh_host_status).pack(side="left", padx=(0, 8))
        self.scan_btn = ttk.Button(btn_row, text="Scan BLE 0xFE2C (5s)", command=self.start_ble_scan)
        self.scan_btn.pack(side="left")

        ttk.Label(
            self.tab_home,
            text="Safety: Read-only passive observation. Never writes GATT, NVRAM, or firmware.",
        ).pack(anchor="w", pady=12)

    def _update_maxboost_state(self) -> None:
        pct = max(0, min(100, int(self.maxboost_percent_var.get())))
        gain_db = (pct / 100.0) * 64.0 if self.maxboost_enabled_var.get() else 0.0
        warn = " [HIGH-GAIN CAUTION >+20 dB]" if gain_db > 20.0 else ""
        state_str = f"REQUESTED (+{gain_db:.1f} dB, {pct}%){warn}" if self.maxboost_enabled_var.get() else "OFF (+0.0 dB)"
        self.maxboost_status_var.set(
            f"HORUS Preview DSP: {state_str} | Limiter: -1.0 dBTP | System-wide Windows APO: NOT ACTIVE (export APO in Audio Studio)"
        )

    def _build_devices(self) -> None:
        cols = ("name", "id_hash", "rssi", "left", "right", "case", "status")
        self.dev_tree = ttk.Treeview(self.tab_devices, columns=cols, show="headings", height=10)
        for c in cols:
            self.dev_tree.heading(c, text=c.upper())
            self.dev_tree.column(c, width=115)
        self.dev_tree.pack(fill="both", expand=True)

        packs_text = "Registered Device Packs: " + ", ".join(self.registry.registered_pack_ids() or ["None"])
        ttk.Label(self.tab_devices, text=packs_text).pack(anchor="w", pady=8)

    def _build_audio(self) -> None:
        top = ttk.Frame(self.tab_audio)
        top.pack(fill="x", pady=(0, 8))
        ttk.Label(top, text="Preset:").pack(side="left")
        preset_box = ttk.Combobox(top, textvariable=self.preset_var, values=list(PRESETS.keys()), state="readonly", width=22)
        preset_box.pack(side="left", padx=8)
        preset_box.bind("<<ComboboxSelected>>", lambda _e: self._apply_preset())
        ttk.Label(top, textvariable=self.preamp_var).pack(side="left", padx=12)
        ttk.Button(top, text="Export Equalizer APO...", command=self._export_apo).pack(side="right")

        sliders_frame = ttk.Frame(self.tab_audio)
        sliders_frame.pack(fill="x", pady=6)
        for idx, freq in enumerate(BAND_CENTERS_HZ):
            col = ttk.Frame(sliders_frame, padding=4)
            col.pack(side="left", expand=True, fill="y")
            ttk.Label(col, text=f"{int(freq)}Hz").pack()
            s = ttk.Scale(
                col,
                from_=12.0,
                to=-12.0,
                orient="vertical",
                length=180,
                variable=self.eq_vars[idx],
                command=lambda _v: self._recompute_preamp(),
            )
            s.pack()

        self.apo_preview = tk.Text(self.tab_audio, height=8, wrap="word")
        self.apo_preview.pack(fill="both", expand=True, pady=6)
        self._recompute_preamp()

    def _build_spatial(self) -> None:
        self.aether_mode_var = tk.StringVar(value=AetherRenderMode.STEREO_BYPASS.value)
        self.aether_preset_var = tk.StringVar(value="Neutral Stereo")
        self.win_spatial_var = tk.StringVar(value="Windows Spatial Sound: Not checked yet")

        ttk.Label(
            self.tab_spatial,
            text="HORUS AETHER Spatial Engine (Generic HRTF Approximation — NOT Dolby Atmos)",
            font=("Segoe UI", 11, "bold"),
        ).pack(anchor="w", pady=(0, 6))
        ttk.Label(self.tab_spatial, textvariable=self.win_spatial_var).pack(anchor="w", pady=4)

        row = ttk.Frame(self.tab_spatial)
        row.pack(fill="x", pady=8)
        ttk.Label(row, text="Active Path:").pack(side="left")
        ttk.Combobox(
            row,
            textvariable=self.aether_mode_var,
            values=[m.value for m in AetherRenderMode],
            state="readonly",
            width=28,
        ).pack(side="left", padx=8)
        ttk.Label(row, text="AETHER Preset:").pack(side="left", padx=(12, 0))
        ttk.Combobox(
            row,
            textvariable=self.aether_preset_var,
            values=list(AETHER_PRESETS.keys()),
            state="readonly",
            width=20,
        ).pack(side="left", padx=8)

        btn_row = ttk.Frame(self.tab_spatial)
        btn_row.pack(fill="x", pady=8)
        ttk.Button(btn_row, text="Check Windows Spatial / Dolby Status", command=self._refresh_spatial_status).pack(side="left", padx=(0, 8))
        ttk.Button(btn_row, text="Open Windows Sound Settings", command=self._open_sound_settings).pack(side="left")
        ttk.Label(
            self.tab_spatial,
            text="Scope: In-app HORUS playback only. System-wide processing requires a signed Windows APO (not installed).",
        ).pack(anchor="w", pady=8)

    def _refresh_spatial_status(self) -> None:
        info = inspect_windows_spatial_sound()
        self.win_spatial_var.set(
            f"Windows Sonic: {info.get('windows_sonic')} | Dolby Access Installed: {info.get('dolby_access_installed')} | Active: {info.get('active_renderer')}",
        )

    def _open_sound_settings(self) -> None:
        if sys.platform == "win32":
            import subprocess
            subprocess.Popen(["cmd", "/c", "start", "ms-settings:sound"], shell=False)

    def _build_diag(self) -> None:
        self.diag_text = tk.Text(self.tab_diag, height=18, wrap="word")
        self.diag_text.pack(fill="both", expand=True)
        ttk.Button(self.tab_diag, text="Export Diagnostic JSON...", command=self._export_diag_json).pack(anchor="e", pady=6)

    def _build_settings(self) -> None:
        ttk.Checkbutton(self.tab_settings, text="Dark Theme", variable=self.dark_mode, command=self._apply_theme).pack(anchor="w", pady=4)
        ttk.Checkbutton(self.tab_settings, text="Arabic Labels (العربية)", variable=self.lang_ar, command=self._apply_language).pack(anchor="w", pady=4)
        ttk.Label(
            self.tab_settings,
            text="Privacy: MAC addresses are SHA-256 redacted in UI/exports. No telemetry leaves this machine.",
        ).pack(anchor="w", pady=12)

    def _apply_theme(self) -> None:
        bg = "#0F1117" if self.dark_mode.get() else "#F7F5F0"
        fg = "#E8EAF0" if self.dark_mode.get() else "#1D2029"
        self.root.configure(bg=bg)
        style = ttk.Style()
        style.theme_use("clam")
        style.configure("TFrame", background=bg)
        style.configure("TLabel", background=bg, foreground=fg)
        style.configure("TCheckbutton", background=bg, foreground=fg)

    def _apply_language(self) -> None:
        if self.lang_ar.get():
            self.title_lbl.configure(text="حورس للصوتيات | HORUS")
            for i, name in enumerate(["الرئيسية", "الأجهزة", "استوديو الصوت", "الصوت المحيطي", "التشخيص", "المعمل الهندسي", "الإعدادات"]):
                self.nb.tab(i, text=name)
        else:
            self.title_lbl.configure(text="HORUS Audio Suite")
            for i, name in enumerate(["Home", "Device Center", "Audio Studio", "Spatial (AETHER)", "Diagnostics", "Engineering Lab", "Settings"]):
                self.nb.tab(i, text=name)

    def _build_lab(self) -> None:
        self.safety_gate = SafetyGate()
        ttk.Label(
            self.tab_lab,
            text="HORUS Engineering Workshop — Read-Only Safe Mode (DESTRUCTIVE_OR_FIRMWARE_WRITE disabled by default)",
            font=("Segoe UI", 10, "bold"),
        ).pack(anchor="w", pady=(0, 8))
        row = ttk.Frame(self.tab_lab)
        row.pack(fill="x", pady=(0, 8))
        ttk.Button(row, text="Load Virtual Device (SIMULATED)", command=self._run_virtual_device).pack(side="left", padx=(0, 8))
        ttk.Button(row, text="Triage Firmware File (Read-Only)", command=self._run_firmware_triage).pack(side="left", padx=(0, 8))
        ttk.Button(row, text="Run Sample Touch Forensics", command=self._run_sample_touch_forensics).pack(side="left")
        self.lab_output = tk.Text(self.tab_lab, height=16)
        self.lab_output.pack(fill="both", expand=True)
        self._run_virtual_device()

    def _run_virtual_device(self) -> None:
        decision = self.safety_gate.evaluate(
            OperationRequest("lab_sim", OperationClass.SIMULATION, "SIM-GENERIC-01", "virtual_model")
        )
        snap = VirtualDeviceModel().snapshot()
        self.lab_output.delete("1.0", "end")
        self.lab_output.insert("1.0", json.dumps({"safety_gate": decision.reason, "virtual_device": snap.__dict__}, indent=2))

    def _run_firmware_triage(self) -> None:
        path = filedialog.askopenfilename(title="Select authorized firmware binary (read-only triage)")
        if not path:
            return
        try:
            rep = triage_firmware_file(path)
            self.lab_output.delete("1.0", "end")
            self.lab_output.insert("1.0", json.dumps(rep.__dict__, indent=2))
        except Exception as exc:
            messagebox.showerror("HORUS Firmware Triage", str(exc))

    def _run_sample_touch_forensics(self) -> None:
        findings = analyze_touch_events([
            {"t": 1.0, "kind": "down", "track_id": 1, "x": 40, "y": 40},
            {"t": 3.4, "kind": "move", "track_id": 1, "x": 40, "y": 40},
        ])
        self.lab_output.delete("1.0", "end")
        self.lab_output.insert("1.0", json.dumps({"provenance": "SIMULATED_SAMPLE", "findings": [f.__dict__ for f in findings]}, indent=2))

    def _apply_preset(self) -> None:
        vals = PRESETS.get(self.preset_var.get(), [0.0] * 10)
        for var, val in zip(self.eq_vars, vals):
            var.set(val)
        self._recompute_preamp()

    def _recompute_preamp(self) -> None:
        bands = [round(v.get(), 2) for v in self.eq_vars]
        filters = [BiquadFilter(freq_hz=float(f), gain_db=g, q=1.41, filter_type="PK") for f, g in zip(BAND_CENTERS_HZ, bands)]
        _, _, preamp = compute_safe_preamp(filters)
        self.preamp_var.set(f"Safe Preamp: {preamp:.2f} dB")
        lines = ["# HORUS Audio Suite — Equalizer APO Export", f"Preamp: {preamp:.2f} dB"]
        for f, g in zip(BAND_CENTERS_HZ, bands):
            lines.append(f"Filter: ON PK Fc {int(f)} Hz Gain {g:.2f} dB Q 1.41")
        apo = "\n".join(lines) + "\n"
        self.apo_preview.delete("1.0", "end")
        self.apo_preview.insert("1.0", apo)

    def _export_apo(self) -> None:
        path = filedialog.asksaveasfilename(defaultextension=".txt", filetypes=[("Equalizer APO", "*.txt")])
        if path:
            Path(path).write_text(self.apo_preview.get("1.0", "end"), encoding="utf-8")
            messagebox.showinfo("HORUS", f"Saved Equalizer APO config to {path}")

    def _export_diag_json(self) -> None:
        path = filedialog.asksaveasfilename(defaultextension=".json", filetypes=[("JSON", "*.json")])
        if path:
            Path(path).write_text(self.diag_text.get("1.0", "end"), encoding="utf-8")
            messagebox.showinfo("HORUS", f"Saved diagnostic report to {path}")

    def refresh_host_status(self) -> None:
        def _worker() -> None:
            info: dict[str, Any] = {"platform": sys.platform}
            if sys.platform == "win32":
                from buds_lab.platforms.windows.multipoint_manager import inspect_windows_host_link

                st = inspect_windows_host_link("Redmi Buds 4 Lite")
                info.update(st.__dict__)
                summary = (
                    f"Host: Windows | Redmi Buds 4 Lite — Paired: {st.paired}, "
                    f"ACL: {st.active_acl}, A2DP: {st.active_a2dp}, HFP: {st.active_hfp}"
                )
            else:
                summary = f"Host: {sys.platform} | Use Linux PipeWire/BlueZ diagnostics"
            if not self._closing:
                try:
                    self.root.after(0, lambda: self._update_host_ui(summary, info))
                except (tk.TclError, RuntimeError):
                    pass

        threading.Thread(target=_worker, daemon=True).start()

    def _update_host_ui(self, summary: str, info: dict[str, Any]) -> None:
        self.host_status_var.set(summary)
        self.diag_text.delete("1.0", "end")
        self.diag_text.insert("1.0", json.dumps(info, indent=2))

    def start_ble_scan(self) -> None:
        if self.scanning:
            return
        self.scanning = True
        self.ble_status_var.set("BLE 0xFE2C: Scanning for 5s (passive, read-only)...")

        def _worker() -> None:
            rows: list[dict[str, Any]] = []
            err: str | None = None
            try:
                from bleak import BleakScanner

                async def _scan() -> None:
                    seen: dict[str, dict[str, Any]] = {}

                    def cb(dev: Any, adv: Any) -> None:
                        name = dev.name or adv.local_name or "Unknown"
                        svc = adv.service_data.get("0000fe2c-0000-1000-8000-00805f9b34fb")
                        if "redmi" in name.lower() or svc is not None:
                            h = hashlib.sha256(dev.address.encode()).hexdigest()[:8]
                            pkt = decode_fast_pair(svc) if svc else None
                            seen[h] = {
                                "name": name,
                                "id_hash": h,
                                "rssi": adv.rssi,
                                "left": pkt.left.level if pkt and pkt.left else None,
                                "right": pkt.right.level if pkt and pkt.right else None,
                                "case": pkt.case.level if pkt and pkt.case else None,
                                "status": pkt.status.value if pkt else "NO_0xFE2C",
                            }

                    scanner = BleakScanner(detection_callback=cb)
                    await scanner.start()
                    await asyncio.sleep(5.0)
                    await scanner.stop()
                    rows.extend(seen.values())

                asyncio.run(_scan())
            except Exception as exc:
                err = str(exc)
            if not self._closing:
                try:
                    self.root.after(0, lambda: self._on_ble_done(rows, err))
                except (tk.TclError, RuntimeError):
                    pass

        threading.Thread(target=_worker, daemon=True).start()

    def shutdown(self) -> None:
        self._closing = True
        self.scanning = False
        try:
            self.root.destroy()
        except tk.TclError:
            pass

    def _on_ble_done(self, rows: list[dict[str, Any]], err: str | None) -> None:
        self.scanning = False
        if err:
            self.ble_status_var.set(f"BLE Scan error: {err}")
            return
        for item in self.dev_tree.get_children():
            self.dev_tree.delete(item)
        for r in rows:
            self.dev_tree.insert(
                "",
                "end",
                values=(r["name"], r["id_hash"], r["rssi"], r["left"], r["right"], r["case"], r["status"]),
            )
        redmi = next((r for r in rows if "redmi" in r["name"].lower() and r["status"] == FastPairParseStatus.SUCCESS.value), None)
        if redmi:
            l_txt = f"{redmi['left']}%" if redmi["left"] is not None else "--"
            r_txt = f"{redmi['right']}%" if redmi["right"] is not None else "--"
            c_txt = f"{redmi['case']}%" if redmi["case"] is not None else "Unavailable"
            self.battery_var.set(f"Left: {l_txt}  |  Right: {r_txt}  |  Case: {c_txt}")
            self.ble_status_var.set(f"BLE 0xFE2C: Observed Redmi Buds 4 Lite ({redmi['rssi']} dBm)")
        else:
            self.ble_status_var.set(f"BLE 0xFE2C: Completed ({len(rows)} matching advertisements)")


# Optional Qt6 desktop overhaul. Tkinter remains a deliberate fallback for minimal
# installations and for the existing JVM/Python smoke tests.
try:  # pragma: no cover - availability is platform/environment dependent
    from PySide6.QtCore import Qt, QTimer
    from PySide6.QtGui import QColor, QFont, QIcon, QPixmap
    from PySide6.QtWidgets import (
        QApplication,
        QCheckBox,
        QComboBox,
        QFileDialog,
        QFrame,
        QGridLayout,
        QHBoxLayout,
        QLabel,
        QListWidget,
        QListWidgetItem,
        QMainWindow,
        QMessageBox,
        QPushButton,
        QProgressBar,
        QScrollArea,
        QSlider,
        QStackedWidget,
        QStyle,
        QVBoxLayout,
        QWidget,
    )
    PYSIDE6_AVAILABLE = True
except ImportError:  # clean fallback: no Qt import is required to use the Tk app
    PYSIDE6_AVAILABLE = False


QT_DARK_QSS = """
QMainWindow, QWidget { background: #0B1016; color: #E8EEF5; font-family: 'Segoe UI'; }
QFrame#sidebar, QFrame#card { background: #141C24; border: 1px solid #22303D; border-radius: 18px; }
QFrame#sidebar { border: 0; }
QLabel#brand { color: #F4F7FA; font-size: 19px; font-weight: 700; }
QLabel#muted, QLabel[role="muted"] { color: #8B9AAA; }
QLabel#title { color: #F4F7FA; font-size: 28px; font-weight: 700; }
QLabel#metric { color: #EAB308; font-size: 30px; font-weight: 700; }
QLabel#section { color: #EAB308; font-size: 16px; font-weight: 700; }
QPushButton { background: #1B2732; color: #DBE6EF; border: 1px solid #2B3A49; border-radius: 12px; padding: 10px 14px; }
QPushButton:hover { border-color: #EAB308; color: #F8D76A; }
QPushButton#nav { text-align: left; border: 0; padding: 13px 16px; background: transparent; color: #93A4B4; }
QPushButton#nav:hover { background: #1D2A35; color: #E8EEF5; }
QPushButton#nav[active="true"] { background: #EAB308; color: #0B1016; font-weight: 700; }
QPushButton#accent { background: #EAB308; color: #0B1016; font-weight: 700; border: 0; }
QPushButton#teal { background: #14B8A6; color: #061411; font-weight: 700; border: 0; }
QComboBox, QListWidget { background: #101821; color: #DCE7F0; border: 1px solid #2B3A49; border-radius: 10px; padding: 8px; }
QSlider::groove:horizontal { height: 5px; background: #2A3948; border-radius: 2px; }
QSlider::handle:horizontal { width: 16px; margin: -6px 0; background: #EAB308; border-radius: 8px; }
QProgressBar { background: #0F1720; border: 0; border-radius: 7px; height: 12px; text-align: center; color: #0B1016; }
QProgressBar::chunk { background: #14B8A6; border-radius: 7px; }
QScrollArea { border: 0; }
"""

QT_LIGHT_QSS = """
QMainWindow, QWidget { background: #F7F5F0; color: #1D2029; font-family: 'Segoe UI'; }
QFrame#sidebar, QFrame#card { background: #FCFBF8; border: 1px solid #E3DFD3; border-radius: 18px; }
QFrame#sidebar { border: 0; }
QLabel#brand, QLabel#title { color: #1D2029; font-weight: 700; }
QLabel#brand { font-size: 19px; } QLabel#title { font-size: 28px; }
QLabel#muted, QLabel[role="muted"] { color: #5C6070; }
QLabel#metric, QLabel#section { color: #9A7B16; font-weight: 700; }
QLabel#metric { font-size: 30px; } QLabel#section { font-size: 16px; }
QPushButton { background: #F0EDE5; color: #1D2029; border: 1px solid #E3DFD3; border-radius: 12px; padding: 10px 14px; }
QPushButton:hover { border-color: #9A7B16; }
QPushButton#nav { text-align: left; border: 0; padding: 13px 16px; background: transparent; color: #5C6070; }
QPushButton#nav:hover { background: #F0EDE5; color: #1D2029; }
QPushButton#nav[active="true"] { background: #9A7B16; color: #151515; font-weight: 700; }
QPushButton#accent { background: #9A7B16; color: #151515; font-weight: 700; border: 0; }
QPushButton#teal { background: #0C7A8A; color: #FFFFFF; font-weight: 700; border: 0; }
QComboBox, QListWidget { background: #FFFFFF; color: #1D2029; border: 1px solid #E3DFD3; border-radius: 10px; padding: 8px; }
QSlider::groove:horizontal { height: 5px; background: #D7D2C7; border-radius: 2px; }
QSlider::handle:horizontal { width: 16px; margin: -6px 0; background: #9A7B16; border-radius: 8px; }
QProgressBar { background: #E3DFD3; border: 0; border-radius: 7px; height: 12px; text-align: center; color: #1D2029; }
QProgressBar::chunk { background: #0C7A8A; border-radius: 7px; }
QScrollArea { border: 0; }
"""


def _qt_card() -> QFrame:
    card = QFrame()
    card.setObjectName("card")
    card.setFrameShape(QFrame.Shape.StyledPanel)
    return card


def _qt_label(text: str, object_name: str | None = None) -> QLabel:
    label = QLabel(text)
    if object_name:
        label.setObjectName(object_name)
    label.setWordWrap(True)
    return label


if PYSIDE6_AVAILABLE:
    class HorusQtApp(QMainWindow):
        """Five-workspace Qt6 desktop shell backed by existing read-only engines."""

        def __init__(self) -> None:
            super().__init__()
            self.setWindowTitle("HORUS Audio Suite — Desktop")
            self.resize(1440, 900)
            self.setMinimumSize(1100, 720)
            ico = PROJECT_ROOT / "docs" / "branding" / "horus_app_icon.ico"
            if ico.exists():
                self.setWindowIcon(QIcon(str(ico)))
            self.setStyleSheet(QT_DARK_QSS)
            self.eq_values = list(PRESETS["Balanced"])
            self.eq_sliders: list[QSlider] = []
            self.discovered_peers: list[dict[str, Any]] = []
            self.light_theme = False
            self.nav_buttons: list[QPushButton] = []
            self.pages = QStackedWidget()
            self.status_label = _qt_label("Read-only safe mode • measurements are shown only when observed", "muted")
            self._build_shell()
            self._show_workspace(0)

        def _build_shell(self) -> None:
            root = QWidget()
            outer = QHBoxLayout(root)
            outer.setContentsMargins(20, 20, 20, 20)
            outer.setSpacing(20)
            outer.addWidget(self._build_sidebar(), 0)
            main = QVBoxLayout()
            main.setSpacing(16)
            main.addWidget(self.pages, 1)
            footer = _qt_card()
            footer_layout = QHBoxLayout(footer)
            footer_layout.setContentsMargins(18, 10, 18, 10)
            footer_layout.addWidget(self.status_label, 1)
            self.audio_path_label = _qt_label("Audio path: not inspected", "muted")
            footer_layout.addWidget(self.audio_path_label)
            main.addWidget(footer, 0)
            outer.addLayout(main, 1)
            self.setCentralWidget(root)

        def _build_sidebar(self) -> QFrame:
            sidebar = QFrame()
            sidebar.setObjectName("sidebar")
            sidebar.setFixedWidth(260)
            layout = QVBoxLayout(sidebar)
            layout.setContentsMargins(18, 24, 18, 18)
            layout.setSpacing(10)
            brand = QHBoxLayout()
            icon = QLabel()
            icon_path = PROJECT_ROOT / "docs" / "branding" / "horus_app_icon_256.png"
            if icon_path.exists():
                icon.setPixmap(QPixmap(str(icon_path)).scaled(44, 44, Qt.AspectRatioMode.KeepAspectRatio, Qt.TransformationMode.SmoothTransformation))
            brand.addWidget(icon)
            brand_text = QVBoxLayout()
            brand_text.addWidget(_qt_label("HORUS Audio", "brand"))
            brand_text.addWidget(_qt_label("CyberHorus Desktop", "muted"))
            brand.addLayout(brand_text)
            layout.addLayout(brand)
            layout.addSpacing(28)
            workspaces = [
                ("Boost & EQ Studio", "↗"),
                ("Earbuds & Battery Hub", "◉"),
                ("Noise Control & AI Clarity", "≈"),
                ("Multipoint Control Center", "⇄"),
                ("Engineering Lab & Settings", "⚙"),
            ]
            for index, (name, glyph) in enumerate(workspaces):
                button = QPushButton(f"{glyph}   {name}")
                button.setObjectName("nav")
                button.setProperty("active", False)
                button.clicked.connect(lambda _checked=False, i=index: self._show_workspace(i))
                layout.addWidget(button)
                self.nav_buttons.append(button)
            layout.addStretch(1)
            safe = _qt_card()
            safe_layout = QVBoxLayout(safe)
            safe_layout.addWidget(_qt_label("SAFE MODE", "section"))
            safe_layout.addWidget(_qt_label("Bluetooth and firmware operations are read-only.", "muted"))
            layout.addWidget(safe)
            return sidebar

        def _page(self, title: str, subtitle: str) -> tuple[QWidget, QVBoxLayout]:
            scroll = QScrollArea()
            scroll.setWidgetResizable(True)
            content = QWidget()
            layout = QVBoxLayout(content)
            layout.setContentsMargins(4, 4, 8, 4)
            layout.setSpacing(16)
            layout.addWidget(_qt_label(title, "title"))
            layout.addWidget(_qt_label(subtitle, "muted"))
            scroll.setWidget(content)
            self.pages.addWidget(scroll)
            return content, layout

        def _show_workspace(self, index: int) -> None:
            if self.pages.count() == 0:
                self._build_pages()
            self.pages.setCurrentIndex(index)
            for i, button in enumerate(self.nav_buttons):
                button.setProperty("active", i == index)
                button.style().unpolish(button)
                button.style().polish(button)

        def _build_pages(self) -> None:
            self._build_boost_page()
            self._build_earbuds_page()
            self._build_noise_page()
            self._build_multipoint_page()
            self._build_lab_page()

        def _build_boost_page(self) -> None:
            page, layout = self._page("Boost & EQ Studio", "Tactile gain control, safe headroom, and platform-native preset output")
            grid = QGridLayout()
            hero = _qt_card(); hero_l = QVBoxLayout(hero)
            hero_l.addWidget(_qt_label("HORUS Gain", "section"))
            self.gain_metric = _qt_label("+0.0 dB", "metric"); hero_l.addWidget(self.gain_metric)
            self.gain_slider = QSlider(Qt.Orientation.Horizontal); self.gain_slider.setRange(0, 64); self.gain_slider.valueChanged.connect(self._gain_changed)
            hero_l.addWidget(self.gain_slider)
            hero_l.addWidget(_qt_label("Requested gain only • no automatic escalation", "muted"))
            grid.addWidget(hero, 0, 0, 1, 2)
            meter = _qt_card(); meter_l = QVBoxLayout(meter)
            meter_l.addWidget(_qt_label("Headroom", "section")); meter_l.addWidget(_qt_label("Limiter ceiling: -1.0 dBTP"))
            self.headroom_bar = QProgressBar(); self.headroom_bar.setRange(0, 100); self.headroom_bar.setValue(100); self.headroom_bar.setFormat("100% safe headroom")
            meter_l.addWidget(self.headroom_bar); grid.addWidget(meter, 0, 2)
            layout.addLayout(grid)
            eq_card = _qt_card(); eq_l = QVBoxLayout(eq_card); eq_l.addWidget(_qt_label("10-band live EQ", "section"))
            sliders = QHBoxLayout()
            for idx, freq in enumerate(BAND_CENTERS_HZ):
                col = QVBoxLayout(); value = _qt_label(f"{self.eq_values[idx]:+.1f}", "muted"); value.setAlignment(Qt.AlignmentFlag.AlignCenter)
                slider = QSlider(Qt.Orientation.Vertical); slider.setRange(-120, 120); slider.setValue(int(self.eq_values[idx] * 10)); slider.setMinimumHeight(180)
                slider.valueChanged.connect(lambda val, i=idx, out=value: self._eq_changed(i, val, out))
                self.eq_sliders.append(slider); col.addWidget(value); col.addWidget(slider); col.addWidget(_qt_label(f"{freq} Hz", "muted")); sliders.addLayout(col)
            eq_l.addLayout(sliders); layout.addWidget(eq_card)
            controls = _qt_card(); controls_l = QHBoxLayout(controls)
            self.bass_check = QCheckBox("Bass Boost"); self.night_check = QCheckBox("Night Mode"); self.autoeq_check = QCheckBox("AutoEQ")
            controls_l.addWidget(self.bass_check); controls_l.addWidget(self.night_check); controls_l.addWidget(self.autoeq_check)
            preset = QComboBox(); preset.addItems(PRESETS.keys()); preset.setCurrentText("Balanced"); preset.currentTextChanged.connect(self._qt_apply_preset); controls_l.addWidget(preset)
            import_btn = QPushButton("Import ParametricEQ.txt"); import_btn.clicked.connect(self._import_autoeq); controls_l.addWidget(import_btn)
            export_btn = QPushButton("Export / Apply preset"); export_btn.setObjectName("accent"); export_btn.clicked.connect(self._apply_dsp); controls_l.addWidget(export_btn)
            layout.addWidget(controls)
            self.dsp_status = _qt_label("Preset not generated yet", "muted"); layout.addWidget(self.dsp_status)

        def _gain_changed(self, value: int) -> None:
            self.gain_metric.setText(f"+{value:.1f} dB")
            self.headroom_bar.setValue(max(0, 100 - int(value * 1.25)))

        def _eq_changed(self, index: int, value: int, output: QLabel) -> None:
            gain = value / 10.0; self.eq_values[index] = gain; output.setText(f"{gain:+.1f}")

        def _qt_apply_preset(self, name: str) -> None:
            values = PRESETS.get(name, [0.0] * 10)
            self.eq_values = list(values)
            for slider, value in zip(self.eq_sliders, values): slider.setValue(int(value * 10))

        def _filters(self) -> list[BiquadFilter]:
            return [BiquadFilter(freq_hz=float(freq), gain_db=float(gain), q=1.41, filter_type="PK") for freq, gain in zip(BAND_CENTERS_HZ, self.eq_values)]

        def _apply_dsp(self) -> None:
            try:
                from buds_lab.audio.dsp_preset_generator import export_easyeffects, export_equalizer_apo
                filters = self._filters(); _, peak, preamp = compute_safe_preamp(filters)
                profile = {"name": "HORUS Desktop", "status": "user_selected", "verified_by_measurement": False}
                apo = export_equalizer_apo(profile, filters, preamp, peak)
                easyeffects = json.dumps(export_easyeffects(profile, filters, preamp), indent=2)
                if sys.platform == "win32":
                    target, _ = QFileDialog.getSaveFileName(self, "Write Equalizer APO config", "horus_equalizer.txt", "Text (*.txt)")
                    if target: Path(target).write_text(apo, encoding="utf-8")
                    detail = "Equalizer APO text written to the selected path; activation remains user-controlled."
                else:
                    from buds_lab.platforms.linux.easyeffects import install_easyeffects_preset
                    target, _ = QFileDialog.getSaveFileName(self, "Write EasyEffects JSON", "horus_output.json", "JSON (*.json)")
                    if target: Path(target).write_text(easyeffects, encoding="utf-8")
                    detail = "EasyEffects JSON written to the selected path; reload it in EasyEffects to activate."
                self.dsp_status.setText(f"Generated safely: peak {peak:+.2f} dB, preamp {preamp:+.2f} dB. {detail}")
            except Exception as exc:
                self.dsp_status.setText(f"Preset generation failed: {exc}")

        def _import_autoeq(self) -> None:
            path, _ = QFileDialog.getOpenFileName(self, "Import AutoEQ ParametricEQ.txt", "", "Text (*.txt);;All files (*)")
            if not path: return
            try:
                text = Path(path).read_text(encoding="utf-8", errors="replace")
                parsed: list[tuple[int, float]] = []
                import re
                for match in re.finditer(r"Filter\s+\d+:?\s+ON\s+\w+\s+Fc\s+(\d+(?:\.\d+)?)\s+Hz\s+Gain\s+([+-]?\d+(?:\.\d+)?)", text, re.I):
                    parsed.append((int(float(match.group(1))), float(match.group(2))))
                for i, freq in enumerate(BAND_CENTERS_HZ):
                    nearest = min(parsed, key=lambda pair: abs(pair[0] - freq), default=None)
                    if nearest and abs(nearest[0] - freq) <= max(20, freq * 0.25): self.eq_sliders[i].setValue(int(nearest[1] * 10))
                self.dsp_status.setText(f"Imported {len(parsed)} AutoEQ filters (mapped to the 10-band editor).")
            except Exception as exc: self.dsp_status.setText(f"AutoEQ import failed: {exc}")

        def _build_earbuds_page(self) -> None:
            page, layout = self._page("Earbuds & Battery Hub", "Live host Bluetooth inspection with honest battery and codec provenance")
            row = QHBoxLayout(); self.device_status = _qt_label("Not inspected", "section"); row.addWidget(self.device_status, 1)
            scan = QPushButton("Detect connected headset"); scan.setObjectName("teal"); scan.clicked.connect(self._detect_headset); row.addWidget(scan); layout.addLayout(row)
            cards = QGridLayout()
            self.battery_labels: dict[str, QLabel] = {}
            for col, slot in enumerate(("Full", "Left", "Right", "Case")):
                card = _qt_card(); cl = QVBoxLayout(card); image = QLabel("Bundled fallback\\n(no cached earbud photo)"); image.setAlignment(Qt.AlignmentFlag.AlignCenter); image.setMinimumSize(150, 130)
                icon = PROJECT_ROOT / "docs" / "branding" / "horus_app_icon_256.png"
                if icon.exists(): image.setPixmap(QPixmap(str(icon)).scaled(120, 120, Qt.AspectRatioMode.KeepAspectRatio, Qt.TransformationMode.SmoothTransformation))
                cl.addWidget(image); cl.addWidget(_qt_label(slot, "section")); metric = _qt_label("not exposed by this device", "muted"); cl.addWidget(metric); self.battery_labels[slot] = metric; cards.addWidget(card, 0, col)
            layout.addLayout(cards)
            info = _qt_card(); il = QVBoxLayout(info); self.codec_label = _qt_label("Codec: not exposed by this host", "section"); il.addWidget(self.codec_label); il.addWidget(_qt_label("Supported display: LDAC / aptX / AAC / SBC / LC3 when the host reports it; unknown is not inferred." , "muted")); layout.addWidget(info)
            triage = QPushButton("Read-only firmware triage"); triage.clicked.connect(self._triage); layout.addWidget(triage, 0, Qt.AlignmentFlag.AlignLeft)

        def _detect_headset(self) -> None:
            try:
                if sys.platform == "win32":
                    from buds_lab.platforms.windows.multipoint_manager import inspect_windows_host_link
                    state = inspect_windows_host_link(""); self.device_status.setText(f"Windows headset scan: paired={state.paired}, A2DP={state.active_a2dp}, HFP={state.active_hfp}")
                else:
                    from buds_lab.platforms.linux.pipewire_audit import audit_pipewire
                    status = audit_pipewire(); self.device_status.setText(f"Linux headset scan: codec={status.negotiated_codec or 'not exposed'}, route={status.evidence_source}")
                    self.codec_label.setText(f"Codec: {status.negotiated_codec or 'not exposed by this host'}")
            except Exception as exc: self.device_status.setText(f"Detection failed: {exc}")

        def _build_noise_page(self) -> None:
            page, layout = self._page("Noise Control & AI Clarity", "Host-side clarity tools are distinct from hardware ANC and remain capability-gated")
            card = _qt_card(); cl = QVBoxLayout(card); cl.addWidget(_qt_label("Mode", "section")); mode = QComboBox(); mode.addItems(["Normal", "Transparency (host mic)", "Virtual Noise Shield / LMS"]); cl.addWidget(mode); cl.addWidget(_qt_label("Broadband ANC over Bluetooth is not claimed; A2DP latency makes that path physically infeasible.", "muted")); layout.addWidget(card)
            mask_card = _qt_card(); ml = QVBoxLayout(mask_card); ml.addWidget(_qt_label("Adaptive acoustic masking", "section")); mask = QSlider(Qt.Orientation.Horizontal); mask.setRange(0, 100); mask.setValue(0); ml.addWidget(mask); ml.addWidget(_qt_label("Digital-only control; acoustic SPL and loop latency remain unmeasured until a lab capture exists.", "muted")); layout.addWidget(mask_card)
            toggles = _qt_card(); tl = QHBoxLayout(toggles); rn = QCheckBox("RNNoise / Voice Clarity"); rn.setEnabled(False); rn.setToolTip("Backend not exposed in this desktop build"); tl.addWidget(rn); refresh = QPushButton("Refresh WASAPI / PipeWire latency"); refresh.clicked.connect(self._refresh_latency); tl.addWidget(refresh); self.latency_label = _qt_label("Latency: UNMEASURED", "section"); tl.addWidget(self.latency_label); layout.addWidget(toggles)

        def _refresh_latency(self) -> None:
            if sys.platform == "linux":
                try:
                    status = __import__("buds_lab.platforms.linux.pipewire_audit", fromlist=["audit_pipewire"]).audit_pipewire(); self.latency_label.setText("Latency: UNMEASURED (PipeWire route detected; no loopback measurement)")
                except Exception as exc: self.latency_label.setText(f"Latency check failed: {exc}")
            else: self.latency_label.setText("Latency: UNMEASURED (WASAPI loopback capture required)")

        def _build_multipoint_page(self) -> None:
            page, layout = self._page("Multipoint Control Center", "LAN discovery uses the HORUS beacon shape; handoff remains explicit and reversible")
            row = QHBoxLayout(); discover = QPushButton("Discover HORUS phone"); discover.setObjectName("teal"); discover.clicked.connect(self._discover_peers); row.addWidget(discover); handoff = QPushButton("Audio Handoff"); handoff.setObjectName("accent"); handoff.clicked.connect(self._handoff); row.addWidget(handoff); layout.addLayout(row)
            self.peer_list = QListWidget(); layout.addWidget(self.peer_list)
            self.multipoint_status = _qt_label("No peer discovery has run.", "muted"); layout.addWidget(self.multipoint_status)

        def _discover_peers(self) -> None:
            self.peer_list.clear(); self.discovered_peers.clear()
            try:
                with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as sock:
                    sock.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
                    sock.settimeout(0.35)
                    beacon = json.dumps({"type": "HORUS_DISCOVER", "platform": "desktop"}).encode("utf-8")
                    sock.sendto(beacon, ("<broadcast>", 47821))
                    while True:
                        try:
                            raw, address = sock.recvfrom(8192)
                        except socket.timeout:
                            break
                        try:
                            data = json.loads(raw.decode("utf-8"))
                        except (UnicodeDecodeError, json.JSONDecodeError):
                            continue
                        if data.get("type") != "HORUS_BEACON":
                            continue
                        peer = {"host": address[0], "peerId": str(data.get("peerId", "unknown")), "hostName": str(data.get("hostName", address[0])), "tcpPort": int(data.get("tcpPort", 47822)), "headset": str(data.get("headset", "not exposed")), "audioActive": bool(data.get("audioActive", False))}
                        self.discovered_peers.append(peer)
                        self.peer_list.addItem(f"{peer['hostName']}  •  {peer['host']}:{peer['tcpPort']}  •  {peer['headset']}")
                self.multipoint_status.setText(f"Discovery complete: {len(self.discovered_peers)} HORUS_BEACON peer(s) observed.")
            except OSError as exc:
                self.multipoint_status.setText(f"LAN discovery unavailable: {exc}")

        def _handoff(self) -> None:
            row = self.peer_list.currentRow()
            if row < 0 or row >= len(self.discovered_peers):
                self.multipoint_status.setText("Select an observed HORUS phone peer first; no handoff sent.")
                return
            peer = self.discovered_peers[row]
            request = {"type": "HANDOFF_REQUEST", "fromPeerId": "horus-desktop", "fromHost": socket.gethostname(), "targetHeadset": peer["headset"]}
            try:
                with socket.create_connection((peer["host"], peer["tcpPort"]), timeout=3.0) as conn:
                    conn.sendall((json.dumps(request) + "\\n").encode("utf-8"))
                    reply = conn.makefile("r", encoding="utf-8").readline().strip()
                self.multipoint_status.setText(f"Handoff response: {reply or 'empty response'}")
            except OSError as exc:
                self.multipoint_status.setText(f"Handoff failed: {exc}")

        def _build_lab_page(self) -> None:
            page, layout = self._page("Engineering Lab & Settings", "Safe diagnostics, language/theme controls, and platform health")
            row = QHBoxLayout(); language = QComboBox(); language.addItems(["English", "العربية"]); language.currentTextChanged.connect(lambda value: self.status_label.setText(f"Language preference: {value}")); row.addWidget(language); theme = QPushButton("Toggle dark/light theme"); theme.clicked.connect(self._toggle_theme); row.addWidget(theme); health = QPushButton("Run APO / EasyEffects health check"); health.clicked.connect(self._health_check); row.addWidget(health); layout.addLayout(row)
            self.lab_output = QListWidget(); layout.addWidget(self.lab_output)
            triage = QPushButton("Read-only firmware triage"); triage.clicked.connect(self._triage); layout.addWidget(triage, 0, Qt.AlignmentFlag.AlignLeft)

        def _toggle_theme(self) -> None:
            self.light_theme = not self.light_theme
            self.setStyleSheet(QT_LIGHT_QSS if self.light_theme else QT_DARK_QSS)
            self.status_label.setText("Light theme active." if self.light_theme else "Dark theme active.")

        def _health_check(self) -> None:
            if sys.platform == "win32":
                self.lab_output.addItem("Equalizer APO: inspection requires a user-selected config path; no system write performed.")
            else:
                self.lab_output.addItem(f"EasyEffects installer: {'available' if shutil.which('easyeffects') else 'not exposed'}; no preset applied.")

        def _triage(self) -> None:
            path, _ = QFileDialog.getOpenFileName(self, "Select firmware binary for read-only triage", "", "All files (*)")
            if not path: return
            try:
                report = triage_firmware_file(path); text = json.dumps(report.__dict__, indent=2, default=str)
                if hasattr(self, "lab_output"): self.lab_output.addItem(text)
                QMessageBox.information(self, "HORUS firmware triage", "Read-only triage completed; see Engineering Lab output.")
            except Exception as exc: QMessageBox.warning(self, "HORUS firmware triage", str(exc))


def qt_available() -> bool:
    """Return whether the optional PySide6 runtime is importable."""
    return PYSIDE6_AVAILABLE


def launch() -> None:
    init_sentry()
    if PYSIDE6_AVAILABLE:
        app = QApplication.instance() or QApplication(sys.argv)
        window = HorusQtApp()
        window.show()
        if "--smoke-test" in sys.argv:
            QTimer.singleShot(0, app.quit)
        app.exec()
        return
    root = tk.Tk()
    HorusDesktopApp(root)
    root.mainloop()


if __name__ == "__main__":
    launch()
