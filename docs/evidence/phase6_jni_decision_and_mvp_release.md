# HORUS Audio Suite — OMEGA Phase 6: JNI/Oboe `NO-GO` ADR & MVP v1.0 Release Verification

- **Worktree:** `D:\projects and VS\projects\buds-ble-lab-omega` (`feat/horus-omega`)
- **Base Commit:** `5168f5d` (Phase 5 closed; Pre-Phase-6 Read-Only Audit verdict: `READY_FOR_PHASE_6`)
- **Phase 6 Commits:**
  1. `384fbbe` — `chore(native): record Phase 6 JNI NO-GO and remove stale pre-S3 libhorus_dsp.so binaries`
  2. *(Skipped — no empty commit)* — `:app:assembleRelease` (R8 minification + resource shrinking + `lintVitalRelease`) succeeded on `384fbbe` with zero additional ProGuard/manifest edits required.
  3. *(this commit)* — `docs(release): add Phase 6 JNI NO-GO ADR and MVP v1.0 release verification`

---

## 1. Architecture Decision Record (ADR-006): Formal `NO-GO` on Android JNI / Oboe for MVP v1.0 (`R1`)

### 1.1 Decision
**FORMAL `NO-GO` on Android JNI / Oboe native integration in `HorusAudioCompanion` for MVP v1.0.**
- Removed both unreferenced prebuilt `libhorus_dsp.so` binaries (`643,456` bytes total) from `android/HorusAudioCompanion/app/src/main/jniLibs/` and removed dead `horus_dsp` keep rules (`L33-L39`) from `app/proguard-rules.pro`.
- Preserved `desktop/horus-desktop/crates/horus-dsp` 100% untouched as the offline/desktop Rust DSP crate and Tier B/C hardware research baseline.

### 1.2 Evidence-Backed Engineering Rationale
1. **Bluetooth Transport Physics Dominates Latency (Phase 3.1):** On `Xiaomi 23117RA68G` + `Redmi Buds 4 Lite` (negotiated BT A2DP `SBC 44,100 Hz`), Android AudioFlinger output buffer latency alone is `175.13–225.69 ms` (plus Bluetooth SBC/RF link delay `~100–300 ms`), exceeding the `<= 1.5 ms` broadband feedforward ANC causal budget by `> 100×`. Adding JNI/Oboe cannot bypass Bluetooth A2DP codec/RF transport latency.
2. **Zero Real-Time Bottleneck in Kotlin Audio Pipeline (Phase 1B, 3.1, 5):** Pure Kotlin `TransparencyMonitorEngine` achieved **`0` underruns** across all 4 `NS`/`AEC` configurations in foreground and background, and `OffThreadEnvironmentAnalyzer.submitFromAudioThread()` achieved **`0 net bytes`** heap allocation over `2,000` and `10,000` warmed invocations (`ThreadMXBean`).
3. **Security & Binary Provenance Hygiene (`S3` / `R1`):** Repo-wide search confirmed `0` calls to `System.loadLibrary` or `external fun` in `app/src/main`, and the prebuilt `jniLibs/*/libhorus_dsp.so` binaries predated Phase 2B `S3` FFI pointer/alignment/overlap guards (`016d556`) and Phase 4/4.1 DSP mathematical fixes (`c1f4aea`). Removing them eliminates `643,456` bytes of stale unverified native code from MVP v1.0 APKs.

### 1.3 Pre-Deletion Binary Audit Trail (Recoverable from Git Commit `5168f5d`)
| Deleted File | ABI | Exact Size (Bytes) | SHA-256 Hash |
|---|---|---|---|
| `android/HorusAudioCompanion/app/src/main/jniLibs/arm64-v8a/libhorus_dsp.so` | `arm64-v8a` | `378,768` | `AA33C2DCDF1E3F59793D08A16E096189212CFDF453E03C2E93DE993282CC0C0D` |
| `android/HorusAudioCompanion/app/src/main/jniLibs/armeabi-v7a/libhorus_dsp.so` | `armeabi-v7a` | `264,688` | `D210A65699214B54D5E745C3FBEC9FAF593C1EB040E1D836AEE772A81EA45E6D` |

---

## 2. Merged Release Manifest & Release APK Security Verification

### 2.1 Merged Release Manifest Audit
- **Path:** `android/HorusAudioCompanion/app/build/intermediates/merged_manifests/release/processReleaseManifest/AndroidManifest.xml` (`16,542` bytes)
- **App Metadata & Security Attributes:**
  - `package="com.horus.audiocompanion"`, `versionCode="100100"`, `versionName="10.1.0"`, `minSdkVersion="28"`, `targetSdkVersion="35"`
  - `android:allowBackup="false"`, `android:dataExtractionRules="@xml/data_extraction_rules"`, `android:fullBackupContent="@xml/backup_rules"`
  - `android:networkSecurityConfig="@xml/network_security_config"` (`<base-config cleartextTrafficPermitted="false">`; *Low-risk release note:* Phase 2 `S1`-locked `network_security_config.xml` was preserved untouched to avoid splitting/duplicating `S1` XML rules; single-host RFC-1918 `10.0.2.2` `includeSubdomains="false"` sits alongside `localhost`/`127.0.0.1`/LAN IPTV domains and does not weaken external internet HTTPS)
  - `BLUETOOTH_SCAN` carries `android:usesPermissionFlags="neverForLocation"`
  - `HorusDebugVerificationReceiver`: **`0` occurrences (`False`)**
  - `DEBUG_RUN_PHASE3_ABBA` / `DEBUG_RUN_LIVE_VERIFICATION`: **`0` occurrences (`False`)**
  - `usesCleartextTraffic`: **`0` occurrences (`False`)**
  - Internal services `HorusAudioService`, `HorusBoosterForegroundService` (`mediaPlayback|microphone`), `QuickBoostOverlayService`, `MultiInstanceInvalidationService`, `InitializationProvider`: all **`android:exported="false"`**.

### 2.2 Complete Inventory of `android:exported="true"` Components in Merged Release Manifest
| Type | Component Name | Permission Guard | Intent Filters in Release | Purpose / Status |
|---|---|---|---|---|
| `activity` | `com.horus.audiocompanion.MainActivity` | None (Launcher; debug extras stripped by `BuildConfig.DEBUG == false`) | `MAIN` + `LAUNCHER` | Primary app entry |
| `activity` | `com.horus.audiocompanion.QuickPanelActivity` | None | `com.horus.audiocompanion.ACTION_QUICK_PANEL` (`DEFAULT`) | Quick Panel overlay entry (`S6` accepted) |
| `activity` | `com.horus.audiocompanion.ExternalPlayerActivity` | None (URI traversal/private-dir hardened via `ExternalAudioIntentResolver`) | `VIEW` (`DEFAULT`, `BROWSABLE`) `content://` & `file://` `audio/*` | Local audio file player |
| `service` | `com.horus.audiocompanion.service.HorusPlaybackService` | None (standard Media3 session) | `androidx.media3.session.MediaSessionService` | Media3 playback session |
| `service` | `com.horus.audiocompanion.service.HorusMediaNotificationListener` | `android.permission.BIND_NOTIFICATION_LISTENER_SERVICE` | `android.service.notification.NotificationListenerService` | System-bound media listener |
| `service` | `com.horus.audiocompanion.service.HorusTileService` | `android.permission.BIND_QUICK_SETTINGS_TILE` | `android.service.quicksettings.action.QS_TILE` | System-bound QS tile |
| `receiver` | `com.horus.audiocompanion.widget.HorusBudsWidgetReceiver` | None (Glance AppWidget) | `android.appwidget.action.APPWIDGET_UPDATE` | Home screen widget (`S6` accepted) |
| `service` | `androidx.glance.appwidget.GlanceRemoteViewsService` | `android.permission.BIND_REMOTEVIEWS` | *(none)* | AndroidX Glance internal |
| `service` | `androidx.work.impl.background.systemjob.SystemJobService` | `android.permission.BIND_JOB_SERVICE` | *(none)* | AndroidX WorkManager internal |
| `receiver` | `androidx.work.impl.diagnostics.DiagnosticsReceiver` | `android.permission.DUMP` | `androidx.work.diagnostics.REQUEST_DIAGNOSTICS` | AndroidX WorkManager system dump |
| `receiver` | `androidx.profileinstaller.ProfileInstallReceiver` | `android.permission.DUMP` | `INSTALL_PROFILE`, `SKIP_FILE`, `SAVE_PROFILE`, `BENCHMARK_OPERATION` | AndroidX ProfileInstaller |

*(Note: `androidx.core.widget.RemoteViewsCompatService` has no `intent-filter` and is guarded by `android.permission.BIND_REMOTEVIEWS`.)*

### 2.3 Built APK Size & Native `.so` Inventory (`zipfile` Binary Inspection)
| Artifact | Byte Size | SHA-256 | `libhorus_dsp.so` | Debug Symbols / Receivers in DEX+Manifest | Remaining `.so` Libraries (`8` files, `60,292` B total) |
|---|---|---|---|---|---|
| `app-debug.apk` (BEFORE) | `81,248,046` B | *(pre-Commit-1)* | Present (`2` ABIs) | Debug source set | AndroidX + stale `libhorus_dsp.so` |
| `app-debug.apk` (AFTER) | `81,247,894` B *(incremental Zipflinger debug container)* | `5cbb317bcfc4380e88a945fa0f101e7b23c32d332776d37ff914afb25fb86021` | **`False` (`0`)** | Debug source set | `libandroidx.graphics.path.so` + `libdatastore_shared_counter.so` (4 ABIs) |
| **`app-release-unsigned.apk`** | **`8,178,499` B (`7.80 MiB`)** | `0dc9160c6716a095c1b1c8d73203dc9aaf16bfc77451a6824622e5729279db50` | **`False` (`0`)** | **`0` occurrences** (`HorusDebugVerificationReceiver`, `DEBUG_RUN_PHASE3_ABBA`, `DEBUG_RUN_LIVE_VERIFICATION`, `libhorus_dsp` all `False`) | `lib/{arm64-v8a,armeabi-v7a,x86,x86_64}/libandroidx.graphics.path.so` & `libdatastore_shared_counter.so` ONLY |

---

## 3. Cross-Stack Verification Gate & Phase 0–6 Closure Ledger

| Gate / Command | Exit Code | Result |
|---|---|---|
| Android Combined In-Process Gate: `.\gradlew.bat :earbuds-core:test :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease '-Pkotlin.compiler.execution.strategy=in-process' '-Dorg.gradle.jvmargs=-Xmx1024m -XX:MaxMetaspaceSize=384m' --no-daemon --max-workers=1 --console=plain` | `0` | **`261/261 PASS`** (`4/4` `earbuds-core` + `257/257` `app` across `62` suites), `lintVitalRelease` + R8 + `shrinkReleaseRes` **`BUILD SUCCESSFUL`** |
| Rust Workspace (Read-Only): `cargo test --workspace --quiet` | `0` | **`65` active passed** (`11` `horus-core` + `54` `horus-dsp`), `1` ignored, `0` failed, **`0` warnings** |
| Python Non-`rich` DSP Suite (Read-Only): `python -m unittest tests/test_dsp.py tests/test_virtual_anc_latency_lab.py tests/test_cross_language_parity.py tests/dsp/test_dsp_boundaries.py` | `0` | **`11/11 PASS`** |

### Phase 0–6 Program Closure Summary
- **Phase 0 (`a491e30`):** Clean isolated worktree recovery (`59` SHA-256-verified files imported; original `buds-ble-lab` 70 dirty entries & backup preserved untouched).
- **Phase 1A & 1B (`7dcb3ed`..`5fc647f`):** Android 14–16 mic FGS lifecycle (`H2`), idempotent `AudioPlaybackCallback` (`H3`), Compose concurrency (`H4`), and live 4-config off-ear Transparency A/B matrix (`0` underruns, provisional `NS=OFF, AEC=OFF`, `48 kHz`).
- **Phase 2 & 2B (`4d74159`..`bfbfab8`):** `S1` HTTPS/redirect/backup hardening, `S2` MAC & credential log redaction, `S3` Rust FFI pointer/alignment/overlap guards (`016d556`), `D3` `0` pip-audit vulnerabilities.
- **Phase 3 & 3.1 (`375ac00`..`fbc589d`):** `P0` statistical loopback engine, `P1` `8–20 kHz` off-thread analyzer with `ThreadMXBean` `0 net bytes` hot-path proof, live close-range `SBC 44.1 kHz` ABBA audit.
- **Phase 4 & 4.1 (`81271de`..`c1f4aea`):** Leaky FxNLMS math & 2-sub-window divergence guard (`A2`), `f64` NCO precision & `P3` calibration invalidation (`A4`), `O(1)` ring-buffer history update (`1.21x–1.54x` speedup at `0.00%` bypass, `0 ULP` equivalence).
- **Phase 5 (`74cbf06`..`5168f5d`):** Off-thread `P2` spectral scene classifier with hysteresis/dwell + `P4` strictly opt-in bounded adaptive policy controller & 5 fail-safe interlocks.
- **Phase 6 (`384fbbe`..HEAD):** Formal JNI/Oboe `NO-GO` ADR, stale pre-S3 `.so` removal, and verified `7.80 MiB` R8-minified unsigned Release APK.

---

## 4. Explicit Remaining Backlog & Honest Limitations
1. **Release Signing Keystore (`NEEDS_HUMAN`):** `app-release-unsigned.apk` is unsigned; production distribution requires human-supplied release keystore / Play App Signing credentials (never committed to Git).
2. **`D1` (`androidx.security:security-crypto:1.1.0` -> Keystore + Tink AES-GCM):** Remains `TEMPORARY / DEFERRED`.
3. **Physical Acoustic Coupler Loopback & Calibrated SPL (`UNMEASURED / UNVERIFIED`):** `A2DP_SPEAKER_TO_PHONE_MIC_ACOUSTIC_LOOPBACK_LATENCY` on Redmi Buds 4 Lite (`UNMEASURED / BLOCKED_EXTERNAL_EQUIPMENT`), `absoluteSplStatus = "UNVERIFIED"`, and on-device ART allocation trace (`UNVERIFIED_ART_PROFILER`).
4. **Phase 4.1 Offline DSP Backlog (`P5.1`–`P5.5`):** Remains `DEFERRED_NOT_STARTED` (in-loop DC blocker in `x_f`, 1-sample `process_sample` alignment, `Fs`-dependent FxLMS divergence window, `4×` ITU-R BS.1770 true-peak limiter vs sample-peak `-1.0 dBFS`, cross-language ANC vector parity).
5. **Future `P2`/`P4` Production Wiring:** Currently standalone (`0` callers in `app/src/main`); when wired in a future release, enforce `classifier.reset()` on analyzer stop / monotonic `framesProcessed` freshness gating.
6. **Phase 7 Hardware Research:** External low-latency DSP / true dual-mic hybrid ANC hardware (Tier B / Tier C) remains future hardware R&D — never simulated or claimed on Bluetooth A2DP earbuds.
