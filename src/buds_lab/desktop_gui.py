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


def launch() -> None:
    root = tk.Tk()
    HorusDesktopApp(root)
    root.mainloop()


if __name__ == "__main__":
    launch()
