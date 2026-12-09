# HORUS Audio Suite — System Architecture (`v9.0.0`)

**Project:** HORUS Audio Suite (حورس للصوتيات)  
**Author / Owner:** Eng. Abbas AboAlatta — CyberHorus Tech  
**Repository:** `https://github.com/abbasahmedpower/horus-audio-suite`  
**Clean-Room Standard:** 100% original Kotlin, Jetpack Compose, Rust, and Python implementation built from first principles.

---

## 1. High-Level Architectural Philosophy

HORUS Audio Suite uses a **Clean-Room Hybrid Micro-Kernel Architecture** with strict separation of concerns between OS lifecycle management, real-time DSP math, safety guards, and cross-platform UI:

1. **Kotlin + Jetpack Compose (Android Layer):** Owns Android lifecycle, `Activity`, `ForegroundService`, `Media3 ExoPlayer` & `MediaSessionService`, `AudioFocus`, `AudioEffect` (`LoudnessEnhancer` / `DynamicsProcessing`), `Room`, `DataStore`, `EncryptedSharedPreferences`, runtime permissions, and adaptive Compose UI. Never runs DSP math inside Activities/Composables (`UI -> ViewModel -> UseCase/Controller -> Repository/Engine`).
2. **Rust (`desktop/horus-desktop/crates/horus-dsp` & `horus-core`):** Owns deterministic, real-time-safe audio signal processing (non-linear gain mapping, 5/10-band biquad EQ, lookahead peak limiter with `-0.3 dBFS` hard ceiling, lock-free `AtomicU32`/`AtomicBool` parameter snapshots), M3U/M3U8 streaming parser, and read-only GT911/firmware forensics. **Zero `Mutex` locks, zero heap allocations, and zero logging on the audio callback path.**
3. **Python (`src/buds_lab/`):** Provides desktop companion diagnostics, read-only BLE/Classic inspection, offline firmware triage (`SHA-256`, Shannon entropy, string triage), audio loopback calibration, and Engineering Lab CLI/Tk UI.
4. **Honesty-First & Safety-First Invariants:**
   - **Never claim `Boost Active`** unless an audio effect or owned PCM processor was created, enabled, and verified (`HonestyGuard`).
   - **Never perform undocumented GATT writes, firmware flashes, or NVRAM mutations** (read-only by default).
   - **Never display `0%` for unread earbud batteries** — decode `0x7F`/absent data strictly as `"Not available" / "غير متاح"`.
   - **Never mislabel phone-mic ENC or experimental `TransparencyMonitorEngine` as hardware earbud ANC.**

---

## 2. System Data & Audio Flow Diagram

```mermaid
flowchart LR
    subgraph UI["Adaptive Compose UI (Phone / Tablet / Foldable / Desktop)"]
        QP["QuickPanelActivity (dim=0.25)"]
        EXTA["ExternalPlayerActivity (Translucent Sheet)"]
        MAIN["MainActivity -> HorusApp (Stitch Tokens, AR/EN RTL)"]
        SET["HorusSettingsScreen (6 Sections + Backup)"]
    end

    subgraph VM["ViewModels & StateFlows"]
        HVM["HorusViewModel"]
        DVM["DspViewModel"]
        PVM["PlayerViewModel"]
        MBVM["MaxBoostViewModel"]
    end

    subgraph GUARDS["HORUS 8 Safety Guards (Flow<GuardStatus>)"]
        G1["LimiterGuard (-1.0 dBTP / -0.3 dBFS)"]
        G2["HearingGuard (Exposure & Cap)"]
        G3["SessionGuard / ControlGuard / RouteGuard"]
        G4["PermissionGuard / ThermalGuard / HonestyGuard"]
    end

    subgraph AUDIO["3-Tier Audio Engine"]
        T1["Tier A (Owned PCM): Media3 AudioProcessor -> horus-dsp (Rust/Kotlin)"]
        T2["Tier B (External Sessions): Dynamic OPEN/CLOSE_AUDIO_EFFECT_CONTROL_SESSION -> LoudnessEnhancer"]
        T3["Tier C (Opt-In Global Session 0): Probed Best-Effort Only"]
        TR["TransparencyMonitorEngine (Phone Mic -> HPF -> Limiter -> Headset)"]
    end

    subgraph MEDIA["Media, IPTV & Storage"]
        LIB["LocalAudioLibraryRepository + Debounced ContentObservers"]
        IPTV["M3U (Rust/Kotlin) + XtreamCodesClient -> Room DB"]
        VAULT["IptvCredentialVault (EncryptedSharedPreferences)"]
        CAT["EarbudsIdentityCatalog (assets/earbuds_catalog.json + FastPairDecoder)"]
    end

    UI --> VM
    VM --> GUARDS
    VM --> AUDIO
    VM --> MEDIA
    T1 -->|"PCM Output (-1.0 dBTP Ceiling)"| OUT["A2DP / Wired / Speaker"]
    T2 -->|"Verified Effect Session"| OUT
    T3 -.->|"Best-Effort Only"| OUT
    TR -->|"Headset Route Required"| OUT
```

---

## 3. Core Subsystems

### 3.1 Three-Tier Audio Boost & Session Brain
- **Tier A — Owned Media3 PCM (`HorusMedia3AudioProcessor` + `horus-dsp`):** Intercepts decoded PCM from HORUS Music Player, Local Video Player, IPTV Player, and `ExternalPlayerActivity`. Applies smoothed gain, 10-band EQ, and lookahead limiting with a hard ceiling (`-1.0 dBTP` in Kotlin PCM chain; `-0.3 dBFS` hard maximum in Rust `horus-dsp`). Fully deterministic across all Android OEMs.
- **Tier B — Third-Party Session Broadcasts (`HorusBoosterForegroundService` + `HorusVolumeBoostEngine`):** Dynamically registers a receiver (`RECEIVER_EXPORTED`) for `ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION` and `ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION`. Validates package name (ignores own package), creates one `LoudnessEnhancer` per active `audioSessionId`, updates target gain in-place (never recreates on slider drags), listens for control-loss events, and releases cleanly on close.
- **Tier C — Global Session 0 (Opt-In Only):** Disabled by default (`enableGlobalMixByDefault = false`). Attempted only after explicit user probe, clearly labeled as `BEST_EFFORT` due to Android deprecation and OEM HAL restrictions.
- **Playback Detection vs. Control Separation:** `HorusMediaNotificationListener` observes playback metadata for detection only; it never fabricates audio session ownership.

### 3.2 Rust Shared Core (`desktop/horus-desktop/crates/horus-dsp`)
Compiled as a native library for desktop (`horus_dsp.dll`) and Android (`arm64-v8a/libhorus_dsp.so` — 0.36 MB; `armeabi-v7a/libhorus_dsp.so` — 0.25 MB):
- `gain.rs`: Non-linear documented curve (`percent -> dB -> millibels`), rejects `NaN`/`Inf`, enforces configurable ceiling.
- `biquad.rs`: Sample-rate-aware peaking/shelf biquad filter bank (5 or 10 bands, numerically stable coefficients).
- `limiter.rs`: Lookahead peak limiter with configurable attack/release and mandatory `-0.3 dBFS` hard ceiling.
- `state.rs` & `error.rs`: Explicit state machine (`Idle`, `Configured`, `Active`, `Degraded`, `Failed`).
- `iptv.rs`: Streaming M3U/M3U8 parser with Unicode Arabic/English normalization and strict URL scheme filtering (`http`/`https` only).
- `lib.rs`: Lock-free `HorusAtomicDspBridge` + `#[no_mangle] pub extern "C"` FFI exports (`horus_dsp_percent_to_millibels`, `horus_dsp_bridge_create`, `horus_dsp_bridge_destroy`, `horus_dsp_bridge_set_params`, `horus_dsp_bridge_process_f32`).

### 3.3 HORUS Safety Guards (`audio/guards/`)
Eight independent, unit-tested guards aggregated by `HorusGuardsRegistry` into `Flow<List<GuardStatus>>` and surfaced live in `DiagnosticsScreen` and toggleable in `HorusSettingsScreen`:
`LimiterGuard`, `HearingGuard`, `SessionGuard`, `ControlGuard`, `RouteGuard`, `PermissionGuard`, `ThermalGuard`, and `HonestyGuard`.

### 3.4 Media Library, IPTV & External Player
- **Media Library:** Unified Arabic/English search via `HorusTextNormalizer` (normalizes Alef variants `أ/إ/آ -> ا`, Teh Marbuta `ة -> ه`, Alef Maksura `ى -> ي`, and strips tashkeel). Live updates via debounced `ContentObserver`s, Android 14 `READ_MEDIA_VISUAL_USER_SELECTED` partial-access banner, and DataStore-persisted sort/filter preferences.
- **IPTV + Xtream Codes:** Streaming M3U/M3U8 + 7-endpoint `XtreamCodesClient` (`get_live_categories`, `get_vod_categories`, `get_series_categories`, `get_live_streams`, `get_vod_streams`, `get_series`, `get_short_epg`), Room persistence (`HorusIptvDatabase`), EPG TTL cache, encrypted credential vault (`EncryptedSharedPreferences`), scoped `network_security_config.xml`, and exponential-backoff live `DefaultLoadControl` + backup failover.
- **External Audio Window (`ExternalPlayerActivity`):** Translucent bottom-sheet (`Theme.Horus.External`, `windowIsTranslucent=true`, `backgroundDimEnabled=false`) supporting `ACTION_VIEW` for `content://` and `file://` audio URIs without requiring storage permissions.

### 3.5 Earbuds Identity Catalog & Adaptive Stitch UI
- **Earbuds Identity:** Local versioned `assets/earbuds_catalog.json` with mandatory `model_id`, `vendor_id`, `source_url`, and `last_verified_date` (includes Xiaomi Redmi Buds 4 Lite `M2231E1` `0x038F`/`0x02B0`). Strict fallback to generic vector art + real Bluetooth name for unknown models.
- **Design System & Adaptive Chrome:** Built from Google Stitch tokens (`Color.kt`, `HorusDesignTokens.kt`, `Type.kt`, `Theme.kt`, `HorusSwitch.kt`). `HorusAdaptiveLayout` switches automatically between `NavigationBar` (Phone `< 600dp`), `NavigationRail` (Tablet `800x1280` & Foldable `884x1104` with fold posture hinge gap), and a `220dp` persistent sidebar (Desktop `>= 1200dp`).
