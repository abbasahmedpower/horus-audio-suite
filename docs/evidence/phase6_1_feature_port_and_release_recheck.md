# HORUS Audio Suite — Phase 6.1 Surgical Feature Port & Release Recheck (`v1.1 Candidate`)

## 1. Executive Summary & Commit Ledger

All **Phase 6.1** surgical ports, Section 1.3 security/honesty/provenance hardenings, and full Debug + unsigned Release verifications completed cleanly inside `D:\projects and VS\projects\buds-ble-lab-omega` (`feat/horus-omega`), while keeping `D:\projects and VS\projects\buds-ble-lab` (`main`, `orig_dirty=70`) and `D:\projects and VS\backups\horus-main-dirty-70` (`5,277` files) **100% untouched**.

| Commit | Scope | Summary |
|---|---|---|
| `c4adcb9` | Port Manifest | `docs/evidence/phase6_1_port_manifest.md` — full 70-entry source manifest + pre-edit SHA-256 integrity baselines |
| `3892a61` | Video & IPTV (`S1`/`S2`/`S3`) | `HorusPlaybackService` UID/system-notification `onConnect` gate, `HorusVideoUriValidator` URI/failover checks, `HorusLog.redactSecrets` error banner redaction + `HorusVideoAndPlaybackSecurityTest` |
| `acbf9dc` | AutoEQ, TouchGuard, Multipoint & UI | `autoeq_profiles.json` license/provenance + `HorusCatalogMetadata`/NaN guard, `TouchGuardFilter.assessDeviceSupport` non-universal AVRCP fallback, Multipoint software-vs-firmware separation, `HorusVideoScreen.kt` 323-line budget compliance + unit tests |
| *(Commit 4)* | Release Recheck | Full `:earbuds-core:test`, `:app:testDebugUnitTest`, `:app:assembleDebug`, `:app:assembleRelease` (R8 + lintVitalRelease), Merged Release Manifest + `zipfile` APK audit, and read-only Rust/Python checks |

---

## 2. Section 1.3 Acceptance, Security & Honesty Hardening

1. **Video / IPTV (`3892a61`):**
   - `HorusPlaybackService.kt`: Added `HorusMediaSessionAccessPolicy.classifyController(...)` and overrode `MediaSession.Callback.onConnect` & `onAddMediaItems` so arbitrary third-party UIDs are rejected (`ConnectionResult.reject()`), `SYSTEM_UID`/trusted platform controllers receive transport-only commands (no `COMMAND_SET_MEDIA_ITEM` / `COMMAND_CHANGE_MEDIA_ITEMS` injection), and only own-app / Media3 notification controllers get full session control.
   - `HorusVideoExoPlayerHolder.kt` & `HorusVideoScreen.kt`: Added `HorusVideoUriValidator` reusing `ExternalAudioIntentResolver.isSafeMediaUri(...)` + `HorusIptvParser.isSafeStreamUrl(...)`, set `setAllowCrossProtocolRedirects(false)`, gated `FailoverAction.SwitchToBackup`, gated `HorusVideoScreen` `exoPlayer.setMediaItem(...)`, and sanitized player errors through `HorusVideoUriValidator.sanitizePlayerErrorNotice(...)` (`Bearer <token>` + `HorusLog.redactSecrets`).
   - `HorusIptvDrawerAndGrid.kt`: Gated channel `onPlay` with `HorusVideoUriValidator.isSafeNetworkStreamUrl(ch.streamUrl)`.
2. **AutoEQ (`acbf9dc`):**
   - Added explicit `license` (`CC0-1.0 / MIT-compatible`) and `provenance` to `app/src/main/assets/autoeq_profiles.json` (zero third-party copyrighted curves bundled; zero R8 JSON reflection keep rules needed since `HorusMiniJson` is used).
   - Added `AutoEqCatalogMetadata`, `parseCatalogMetadata`, `loadFromStream`, `loadMetadataFromAssets`, and `.takeIf { it.isFinite() }` guards against `NaN`/`Inf` in `AutoEqCatalogResolver.kt`.
3. **TouchGuard (`acbf9dc`):**
   - Removed the universal-headset compatibility claim in `HorusTouchGuardController.kt` and added `TouchGuardFilter.assessDeviceSupport(capabilities: List<Capability>)` + `applyDeviceCapabilities(...)`, defaulting safely to `AVRCP_MEDIA_KEYS_ONLY_SAFE_DEFAULT` with an explicit notice when device capability is `UNKNOWN` or `NOT_SUPPORTED`.
4. **Multipoint (`acbf9dc`):**
   - Removed the conflation in `MultipointStatusManager.updateDiscoveredPeers()` and `AndroidMultipointRepository.refreshObservedLink()` that marked `nativeMultipointStatus = PARTIALLY_SUPPORTED` upon LAN peer discovery.
   - Updated `MultipointScreen.kt` to display `Native FW Multipoint` separately from `Software LAN Routing`.
5. **Preserved Omega Phase 1B–6 Invariants:**
   - `allowBackup="false"`, `fullBackupContent="@xml/backup_rules"`, `networkSecurityConfig="@xml/network_security_config"`, `HorusSecurityAuditTest` PASS, `NS=OFF, AEC=OFF, 48 kHz`, `ThreadMXBean` `0 net bytes` proof, `P2`/`P4` standalone `optInEnabled=false`, `0` `libhorus_dsp.so`, `0` debug receivers in Release.

---

## 3. Build, Test & APK Verification Evidence

### 3.1 Gradle Combined Verification (In-Process)
```text
.\gradlew.bat :earbuds-core:test :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease '-Pkotlin.compiler.execution.strategy=in-process' '-Dorg.gradle.jvmargs=-Xmx1024m -XX:MaxMetaspaceSize=384m' --no-daemon --max-workers=1 --console=plain
BUILD SUCCESSFUL in 31s (108 actionable tasks)
```
- **`:earbuds-core:test`**: `1` suite, **`4/4` passed**, `0` failed, `0` errors, `0` skipped.
- **`:app:testDebugUnitTest`**: `63` suites, **`265/265` passed**, `0` failed, `0` errors, `0` skipped.
- **Total Android Unit Tests**: **`269/269` PASS**.
- **`:app:lintVitalRelease`**: `BUILD SUCCESSFUL` (`0` errors).

### 3.2 Read-Only Rust & Python Checks
- **Rust (`cargo test --workspace --quiet`):** **`65` active passed** (`11` + `54`), `1` ignored, `0` failed, `0` warnings.
- **Python (`python -m unittest tests/test_dsp.py tests/test_virtual_anc_latency_lab.py tests/dsp/test_dsp_boundaries.py`):** **`10/10` passed** (`OK` in `0.106s`).

### 3.3 Debug & Unsigned Release APK + Merged Manifest Audit (`zipfile`)
- **Debug APK:** `android/HorusAudioCompanion/app/build/outputs/apk/debug/app-debug.apk`
  - Size: **`81,247,894` bytes (`77.48 MiB`)**
  - SHA-256: `2f9221973e592c72ef741fa6d4e6b8a878453cac7d53998d419feaaa8ce005fc`
  - Native `.so` count: `8` (`0` `libhorus_dsp.so`)
  - Bundled `assets/autoeq_profiles.json` SHA-256: `70e4efaa9d522cb0a4e9b07d58bf23ad3573501ddfda6994a3b000a517985bff`
- **Release Unsigned APK:** `android/HorusAudioCompanion/app/build/outputs/apk/release/app-release-unsigned.apk`
  - Size: **`8,178,651` bytes (`7.80 MiB`)**
  - SHA-256: `686299cef90e8890936aca395b4df4de04605a69f14d5c2f1f6f663bdad73af4`
  - Native `.so` count: `8` (`0` `libhorus_dsp.so`)
  - Bundled `assets/autoeq_profiles.json` SHA-256: `70e4efaa9d522cb0a4e9b07d58bf23ad3573501ddfda6994a3b000a517985bff`
  - Debug receivers/actions in Release DEX (`HorusDebugVerificationReceiver`, `DEBUG_RUN_PHASE3_ABBA`): **`False` / `0` occurrences**
- **Merged Release Manifest** (`android/HorusAudioCompanion/app/build/intermediates/merged_manifests/release/processReleaseManifest/AndroidManifest.xml`):
  - `android:allowBackup="false"` (`True`)
  - `android:fullBackupContent="@xml/backup_rules"` (`True`)
  - `android:networkSecurityConfig="@xml/network_security_config"` (`True`)
  - `HorusPlaybackService` (`True`), `HorusDebugVerificationReceiver` (`False`), `DEBUG_RUN_PHASE3_ABBA` (`False`)

---

## 4. Source & Backup Non-Modification Verification

- `D:\projects and VS\projects\buds-ble-lab`: `orig_dirty=70`, `expanded=5274`, `src_agg_digest=ac0c6ffdae58daa290add55b318b7d716b57c21adf87a7254337eb24f90c6176` (**100% unchanged**)
- `D:\projects and VS\backups\horus-main-dirty-70`: `files=5277`, `bak_agg_digest=d49ce91488cab6f0795b823c510176eda51a6a79f1e398706efc6dfbd493bb2e` (**100% unchanged**)
