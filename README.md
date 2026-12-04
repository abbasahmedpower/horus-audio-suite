![HORUS Audio Suite Banner](docs/assets/horus_banner.png)

# HORUS Audio Suite (v4.0.0) — حورس للصوتيات

> **Designed & Engineered by Eng/Abbas AboAlatta — المهندس عباس أبو العطا | سيبرحورس تك (CyberHorus Tech)**  
> **Evidence-First, Read-Only-by-Default Cross-Platform Bluetooth, DSP, Multi-Host Orchestration, and Acoustic Latency Engineering Platform for Redmi Buds 4 Lite.**

## 1. Operating Modes & Safety Architecture
- Default mode is **READ-ONLY (`AUDIT`)**.
- Explicit modes (`src/buds_lab/core/modes.py`): `AUDIT`, `MONITOR`, `MEASURE`, `GENERATE`, `APPLY`, `RESTORE`.
- `APPLY` and `RESTORE` require explicit `--confirm` and a SHA-256 validated backup (`backups/windows_v3_backup.json`).
- **GATT Write Policy**: Disabled in all production paths (`windows`, `linux`, `android`). `research_archive/probe_buds.py` is isolated for historical reference only.

## 2. Multi-Host & Multipoint Orchestration (New in V3)
- **Capability Registry (`src/buds_lab/core/capability_registry.py`):**
  - Tracks `native_multipoint`, `two_simultaneous_a2dp_streams`, `a2dp_plus_hfp_cross_host`, `internal_audio_mixing`, `automatic_call_priority`, and `automatic_media_resumption`.
  - All capabilities default to `NOT_TESTED` until physical hardware evidence is recorded.
- **Orchestrator (`src/buds_lab/core/multipoint_orchestrator.py`):**
  - Distinguishes paired, remembered, active ACL, active A2DP, active HFP, current media source, current call source, and verified audible output.
  - Supports saved connection profiles: `ANDROID_WINDOWS`, `ANDROID_FEDORA`, `DUAL_ANDROID`, `WINDOWS_FEDORA`.
  - **Mode A (`MODE_A_NATIVE_MULTIPOINT`):** Active only when `native_multipoint == VERIFIED_SUPPORTED`.
  - **Mode B (`MODE_B_CALL_PRIORITY_RESUMPTION`):** Safe fallback that pauses/ducks computer media on incoming call and resumes after call ends.
- **Platform Managers:**
  - Windows: `python -m buds_lab.platforms.windows.multipoint_manager`
  - Fedora Linux: `python -m buds_lab.platforms.linux.multipoint_manager`

## 3. Capability Matrix (Verified Status)

| Capability | Windows | Fedora | Android |
|---|---|---|---|
| BLE Discovery | Verified on hardware (`BleakScanner`) | Not yet verified on Fedora | Implemented (`BluetoothLeScanner`); requires Android Studio build & device test |
| Battery Monitoring | Verified on hardware (`0xFE2C` L/R; Case=`0x7F` when in-ear) | Not yet verified on Fedora | Unit-tested (`FastPairDecoderTest.kt`); requires device test |
| GATT Read | Verified (`READ_ONLY_GATT`) | Not yet verified on Fedora | Read-only policy enforced |
| GATT Write | Disabled by default | Disabled by default | Disabled by default |
| Audio Audit | Verified on Windows 10/11 (`audio_audit.py`) | Implemented (`pipewire_audit.py`); requires Fedora test | Implemented (`AndroidAudioInspector.kt`); requires device test |
| EQ Generation | Verified (`dsp_preset_generator.py`, summed-peak Preamp) | Verified JSON export (`redmi_buds4_lite.easyeffects`) | Session-based `AudioEffect` inspection only |
| EQ Playback | Equalizer APO (`redmi_buds4_lite_eq.txt`, manual import) | EasyEffects (manual import) | In-app session-based only (system-wide EQ not guaranteed) |
| Multipoint / Call Priority | Orchestrator & PnP inspection unit-tested (`29/29`) | BlueZ `bluetoothctl` parser unit-tested; Fedora test pending | `Multipoint Control Center` + `multipoint/` package (`MultipointStatusManagerTest.kt`) |
| Latency Measurement | Verified via simulation (`latency_analyzer.py`); mic capture pending | Same Python analyzer | Guidance & external mic workflow |
| Notifications | Implemented (`NotificationManager`, Toast + `winsound`) | Not implemented | Manifest `POST_NOTIFICATIONS` ready |

## 4. Quick Commands

```powershell
$env:PYTHONPATH = "src"

# 1. Run all Python unit, integration, safety, DSP, and latency tests
python -m unittest discover -s tests -v

# 2. Read-only Windows Audio & Multipoint inspection
python -m buds_lab.platforms.windows.audio_audit
python -m buds_lab.platforms.windows.multipoint_manager

# 3. Transaction-safe Windows Backup & Restore Dry-Run
python -m buds_lab.platforms.windows.windows_audio backup
python -m buds_lab.platforms.windows.windows_audio validate-backup
python -m buds_lab.platforms.windows.windows_audio restore

# 4. Generate DSP Presets (adaptive peak refinement + safe negative Preamp)
python -m buds_lab.audio.dsp_preset_generator --profile BALANCED

# 5. Passive BLE Monitor (replay sanitized fixture or live)
python -m buds_lab.monitoring.buds_monitor --replay-log tests/fixtures/sanitized_traffic_log.txt --no-sound

# 6. Acoustic Latency Measurement (External Microphone)
python -m buds_lab.audio.latency_analyzer generate-ref --out logs\reference_click.wav
# Record playback via external mic as logs\cap_off.wav (Low Latency OFF) and logs\cap_on.wav (Low Latency ON):
python -m buds_lab.audio.latency_analyzer analyze --ref logs\reference_click.wav --cap logs\cap_off.wav --condition low_latency_off
python -m buds_lab.audio.latency_analyzer analyze --ref logs\reference_click.wav --cap logs\cap_on.wav --condition low_latency_on
```

## 5. Android Companion (`android/HorusAudioCompanion/`)
- Includes `bluetooth/`, `audio/`, `ui/HorusApp.kt` (with **Multipoint Control Center**), and `multipoint/` (`MultipointStatusManager.kt`, `BluetoothConnectionObserver.kt`, `AudioRouteMonitor.kt`, `CallStateObserver.kt`, `DeviceProfileManager.kt`, `AudioSourceCoordinator.kt`, `ConnectionHistoryRepository.kt`).
- Open `android/HorusAudioCompanion` in **Android Studio**, let Gradle Sync download SDK/Wrapper components, then choose **Build -> Build Bundle(s) / APK(s) -> Build APK(s)**.

## 6. Hardware Low-Latency Mode (Redmi Buds 4 Lite)
- **Enable:** Press and hold touch areas on **both earbuds simultaneously for 1.5s** until the confirmation tone sounds.
- **Disable:** Place both earbuds in the charging case and close the lid.
