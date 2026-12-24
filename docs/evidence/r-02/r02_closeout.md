# HORUS R-02 — Preflight & Execution Closeout Report

- **Date:** `2026-12-22`
- **Primary Gate Status:** **`R02_PREFLIGHT_ONLY_BLOCKED_BY_RESOURCES`** (`BLOCKED_BY_RESOURCES`)
- **Repository Root:** `D:\projects and VS\projects\buds-ble-lab`
- **Android Project:** `D:\projects and VS\projects\buds-ble-lab\android\HorusAudioCompanion` (`com.horus.audiocompanion`)
- **Action Taken:** Mandatory Section 4 + Section 20 Preflight ONLY. Zero Kotlin/Gradle/XML source edits, zero Gradle/Cargo executions, zero cache deletions, zero ADB executions, zero Git writes.

---

## 1. Initial Repository State & Pre-Existing File Protection (`E1`)

| Field | Verified Value |
|---|---|
| Branch | `main` |
| `HEAD` | `e787a73a937056e061f6d08afbad9fa2eb3af0b8` |
| Staged Files | `0` (`git diff --cached --stat` empty) |
| Baseline APK (`app-debug.apk`) SHA-256 | `122265E496FED7CF6A1ED7613B95DD6475BC8A9A5CE268EE8A245178A5A290D9` (matches WP-03.06 reference) |
| `media/video/*` Tracked Diff Status | **Clean** (no pre-existing uncommitted modifications) |
| `HorusUiArchitectureAuditTest.kt` | **Clean** (no pre-existing uncommitted modifications) |
| `values/strings.xml` & `values-ar/strings.xml` | Pre-existing WP-02 / WP-03.06 modifications present (covered by Section 20 append-only exception) |
| Protected WP-02 / WP-03 / Sentry / Desktop / `.cursor` / `.gemini` | **100% Untouched** |

---

## 2. Live Resource Gate Measurements (Section 20 Thresholds — FAILED)

| Resource | Live Measured Value | Section 20 Required Threshold | Gate Result | Shortfall |
|---|---:|---:|---|---:|
| **`C:` Free Space** | **`0.18 GB`** | `>= 1.50 GB` | **FAIL** | `-1.32 GB` |
| **`D:` Free Space** | **`0.95 GB`** | `>= 1.00 GB` | **FAIL** | `-0.05 GB` |
| **`F:` Free Space** | **`2.55 GB`** | `>= 2.00 GB` | **PASS** | `+0.55 GB` |
| **Available RAM** | **`0.61 GB`** *(of `15.83 GB` total)* | `>= 1.80 GB` | **FAIL** | `-1.19 GB` |

Per Section 3.1 and Section 20, because **3 of the 4 resource thresholds failed** (`C:`, `D:`, and available `RAM`), execution halted immediately at Preflight with **zero source edits, zero Gradle/Cargo runs, and zero cache deletions**.

---

## 3. Verified Media3 Version, APIs & Existing Call Graph (`E1`)

- **Packaged Dependencies (`app/build.gradle.kts:89-93`):**
  - `androidx.media3:media3-exoplayer:1.5.1`
  - `androidx.media3:media3-exoplayer-hls:1.5.1`
  - `androidx.media3:media3-exoplayer-dash:1.5.1`
  - `androidx.media3:media3-ui:1.5.1`
  - `androidx.media3:media3-session:1.5.1`
  - **FFmpeg / Software Audio Extension Status:** **Absent** (zero FFmpeg/decoder extension artifacts declared or packaged; initial `HW+` status must remain `EXTENSION_ABSENT_PLATFORM_PCM_FALLBACK`).
- **Original Player & Decoder Selection Call Graph:**
  - `HorusVideoPlayerScreen` (`HorusVideoScreen.kt:121`) → `rememberSwitchableExoPlayer` (`HorusVideoPlayerHost.kt:45-91`) → `HorusVideoExoPlayerFactory.build()` (`HorusVideoExoPlayerHolder.kt:74-126`).
  - `MediaCodecSelector` delegates to `HorusDecoderSwitch.orderByVerifiedPreference(all, decoderPref, isSoftware, isHardware)` without splitting `mimeType` (`video/*` vs `audio/*`).
  - `HW+` currently calls `renderersFactory.forceEnableMediaCodecAsynchronousQueueing()` (async codec queueing, NOT a software audio extension).
  - `Player.Listener.onAudioSessionIdChanged(audioSessionId)` (`HorusVideoExoPlayerHolder.kt:163-165`) is already used under `@OptIn(UnstableApi::class)` and forwards `audioSessionId > 0` to `onAudioSessionBound`.

---

## 4. Compose Lifecycle Ownership Preflight Findings (`E1`)

Inspected `HorusVideoScreen.kt`, `HorusVideoPlayerHost.kt`, and `HorusVideoHudComponents.kt`:
- **Current Ownership:** `rememberSwitchableExoPlayer` (`HorusVideoPlayerHost.kt:54-90`) holds the single live `ExoPlayer` via `remember { mutableStateOf(...) }` and swaps it inside `LaunchedEffect(decoderPref, userAgent)` guarded by `DecoderSwitchGuard`. `HorusVideoScreen.kt:127-170` owns `DisposableEffect(exoPlayer)` cleanup.
- **Concrete Lifecycle Observations Ready for R-02 Implementation (Once Unblocked):**
  1. **Double-Release & Ordering Sequence (`HorusVideoPlayerHost.kt:65-70` + `HorusVideoScreen.kt:163-168`):** During a mode switch, `LaunchedEffect` calls `old.clearVideoSurface()`, `old.stop()`, `old.release()`, `delay(100L)`, and *only after* `old.release()` sets `playerView()?.player = null` and `old.clearVideoTextureView(it)`. Subsequently, when `player = candidate` updates state, `DisposableEffect(exoPlayer).onDispose` runs on the same `old` player and invokes `stop()`/`release()` a second time (silenced via `runCatching`). R-02 should detach `PlayerView` and `TextureView` *before* `release()` and guarantee single deterministic release per player generation.
  2. **Repository Construction Inside Composable (`HorusVideoScreen.kt:105`):** `remember(context) { HorusPreferencesRepository(context).videoOutputSettings }` constructs a new `HorusPreferencesRepository` instance directly inside the screen composable instead of consuming the Hilt-injected repository/ViewModel flow.
  3. **Semicolon Compression (`HorusVideoScreen.kt:83-97, 167`):** Multiple declarations and cleanup calls are semicolon-packed to stay at exactly `325 / 325` lines for `HorusUiArchitectureAuditTest.kt`.

---

## 5. Modified Files, Tests & Build Results

- **Modified Source/Test/Gradle/Resource Files:** **None (`0`)**
- **Tests Executed:** **None (`NOT_EXECUTED` — blocked by resource gate)**
- **Builds / APK Generated:** **None (`NOT_EXECUTED` — blocked by resource gate)**
- **ADB Executed:** **None (`NOT_EXECUTED`)**
- **Rollback Procedure:** Delete `docs/evidence/r-02/r02_closeout.md` if desired; zero tracked files were touched.

---

## 6. Owner Action Required to Unblock R-02 (`NEEDS_HUMAN`)

Before authorizing R-02 implementation (`R02-A` through `R02-E`) and Gradle execution, please free host resources to meet the Section 20 thresholds:
1. Free at least **`1.35+ GB`** on **`C:`** (currently `0.18 GB` free; target `>= 1.50 GB`, ideally `>= 3.0 GB` for Windows stability).
2. Free at least **`0.10+ GB`** on **`D:`** (currently `0.95 GB` free; target `>= 1.00 GB`, ideally `>= 2.0 GB` for `app/build` outputs).
3. Close heavy background apps to free at least **`1.20+ GB`** of RAM (currently `0.61 GB` free; target `>= 1.80 GB`).
4. Confirm whether you want to proceed with R-02 once the resource gate is green (note `docs/evidence/r-02/r02_closeout.md` now exists as the preflight record; future R-02 execution should write a new timestamped closeout or explicitly authorize updating this file).

**Next-Gate Recommendation:** Resolve `C:`/`D:` disk space and available RAM, then re-authorize **R-02 (`R02-A` → `R02-E`)**.
