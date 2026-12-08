# HORUS Audio Suite — Legacy & External Library Reuse & License Audit Matrix

**Audit Date:** 2026-12-08  
**Scope:** Local archives and folders inspected under `D:\projects and VS\New folder` and `D:\projects and VS\projects\buds-ble-lab`  
**Policy:** Zero proprietary APK/JADX/Smali/`.so` reuse. Only clean-room original code under `com.horus.audiocompanion` / `horus-core` and standard OSI-approved dependencies (`Apache-2.0`, `MIT`, `BSD`) are permitted.

---

## 1. Audited Local Folders & Archives

| Folder / Archive | Observed Contents | License / Provenance | Verdict | Action Taken in HORUS |
| :--- | :--- | :--- | :--- | :--- |
| `D:\projects and VS\New folder\NICE CODE\androidx.zip` | Official AndroidX source archive | **Apache-2.0** (Google / AOSP) | **STUDY_ONLY / GRADLE_DEP** | Allowed for reading layout/Compose/Media3 patterns; HORUS consumes official Maven artifacts (`androidx.compose.*`, `androidx.media3:*`, `androidx.core:core-ktx`) via `app/build.gradle.kts` rather than vendoring raw ZIP files. |
| `D:\projects and VS\New folder\NICE CODE\coroutines.zip` | Official `kotlinx.coroutines` source archive | **Apache-2.0** (JetBrains) | **STUDY_ONLY / GRADLE_DEP** | Consumed via official Maven dependency `org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0`. |
| `D:\projects and VS\New folder\NICE CODE\driver.zip` | Host/hardware driver archive | Unverified / platform-specific | **DO_NOT_REUSE** | Excluded from Android & cross-platform builds. |
| `D:\projects and VS\New folder\stitch_horus_audio_super_app_system(4)` | Owner's Google Stitch UI design system & HTML mockups (`horus_audio_design_system.md`) | Owner-generated design assets | **REUSE_DESIGN_TOKENS** | Used for HEX palette, spacing, squircle radii, and dark/light theme guidance in `docs/CANVA_FIGMA_ASSET_GUIDE.md`. |
| `D:\projects and VS\New folder\iptv` & `horus_iot_project\iptv` | Decompiled APK (`sources/`, `resources/`, `ru.iptvremote.*`) | Proprietary third-party APK | **DO_NOT_REUSE (CLEAN_ROOM_ONLY)** | Zero files copied. Replaced by 100% original Rust `horus_iptv.rs` and Kotlin `HorusIptvParser.kt` / `HorusIptvScreen.kt`. |
| `D:\projects and VS\New folder\music player` & `horus_iot_project\music_player` | Decompiled APK (`sources/`, `resources/`) | Proprietary third-party APK | **DO_NOT_REUSE (CLEAN_ROOM_ONLY)** | Zero files copied. Replaced by original `HorusMusicPlayer.kt`, `LocalAudioLibraryRepository.kt`, and `HorusPlaybackService.kt`. |
| `D:\projects and VS\New folder\horus_iot_project\player` | Decompiled video player assets/logs | Proprietary third-party APK | **DO_NOT_REUSE (CLEAN_ROOM_ONLY)** | Zero files copied. Replaced by original Media3-based `HorusVideoModels.kt` and `HorusVideoScreen.kt` with clean-room MX-style gesture math (`MxGestureMath`). |
| `D:\projects and VS\New folder\revese engineering` & `horus_iot_project\reverse_engineering` | Decompiled APK (`sources/`, obfuscated packages `a..zb`, `resources/`) | Proprietary third-party APK | **DO_NOT_REUSE (FORBIDDEN)** | Strictly excluded. Replaced by clean-room Rust `rust_dsp_bridge.rs` and Kotlin `HorusAudioManager.kt` / `FirmwareAnalyzer.kt`. |
| `D:\projects and VS\New folder\horus_iot_project\engineering_lab_prototypes` | Quarantined internal prototypes | Owner internal draft | **QUARANTINED / AUDITED** | Audited in `docs/engineering-lab/PROTOTYPE_CODE_REVIEW.md`; no unsafe GATT writes or raw prototypes merged into production. |
| `D:\projects and VS\New folder\audio` | Personal audio sample/mixdown files | Owner personal media | **NON_CODE_MEDIA** | Not bundled into repository or APKs. |
| `D:\projects and VS\New folder\Orabi-iNjector` | Empty / unrelated directory | N/A | **DO_NOT_REUSE** | Ignored. |

---

## 2. Approved Production Dependencies & Clean-Room Replacements

| Capability | Approved Dependency / Implementation | License | Notes |
| :--- | :--- | :--- | :--- |
| Video & IPTV Playback | `androidx.media3:media3-exoplayer:1.5.1`, `media3-ui:1.5.1`, `media3-session:1.5.1` | Apache-2.0 | Official Google Media3 stack; supports HLS/M3U8, MP4, MKV, subtitles, audio tracks, and custom `AudioProcessor` (`HorusMedia3AudioProcessor`). |
| UI & Gestures | Jetpack Compose Material 3 (`androidx.compose:*`) + original `MxGestureMath` | Apache-2.0 / Owner Clean-Room | Zero third-party gesture libraries required. |
| M3U / XMLTV EPG / Arabic Search | `desktop/horus-desktop/crates/horus-core/src/horus_iptv.rs` + `HorusIptvParser.kt` | Owner Clean-Room | Zero external crates; safe `http`/`https` URL validation, Arabic diacritic/Alef normalization, deduplication, and XMLTV EPG matching. |
| Real-Time Audio DSP | `desktop/horus-desktop/crates/horus-core/src/rust_dsp_bridge.rs` + `HorusAudioManager.kt` | Owner Clean-Room | Lock-free `AtomicU32`/`AtomicBool` params, zero heap allocation, mandatory `-1.0 dBTP` limiter. |
| Player Iconography | `assets/horus_editable_icons/ic_player_*.svg` + `res/drawable/ic_player_*.xml` | Owner Clean-Room | 100% original vector geometry editable in Canva/Figma. |
