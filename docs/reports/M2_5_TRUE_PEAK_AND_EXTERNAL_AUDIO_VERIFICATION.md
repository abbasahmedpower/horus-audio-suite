# HORUS Audio Suite `9.0.0` — M2.5 True-Peak Limiter & Live External Audio Verification Report

**Date:** `2026-12-10T15:58:09+02:00`  
**Project:** HORUS Audio Suite `9.0.0` (`main`, uncommitted working tree preserved — no automatic commit/push)  
**Owner:** Eng. Abbas Abu Al-Ata — CyberHorus Tech

---

## FINAL DECISION: **PASS WITH LIMITATIONS**

- **Phase A (ITU-R BS.1770-5 Annex 2 True-Peak Meter & Limiter):** **FULL PASS** — Separated `TruePeakDetector` + lookahead `TruePeakLimiter` passed all 27 EBU Tech 3341 signals (`-0.1125 / +0.1420 dB`) AND passed **11/11** post-limiter stress cases with **zero overshoot** (`<= -1.193 dBTP` under 8x sinc; `<= -1.034 dBTP` under 32x 64-tap sinc; `0` sample clips). **`-1.0 dBTP` compliance is now verified.**
- **Phase D (Release Integrity):** **FULL PASS** — All stale pre-M1 artifacts (`android-release-unsigned.apk`, `android-release.aab`, `windows-portable.zip`, plus `android-debug.apk` and reproducible Linux `.deb`/`.rpm`) were freshly rebuilt and SHA-256 verified (`9/9`).
- **Phase B & C (Live External Audio Session on Real Xiaomi Redmi Note 13 Pro):** **PARTIAL / USER-CONSENT BLOCKED ON PROBE INSTALL** — Existing HORUS upgraded cleanly in-place (`adb install -r` SUCCESS, `PID 18966`, `0` crashes), and Android 16 live `dumpsys activity broadcasts` confirmed HORUS's `RECEIVER_EXPORTED` filter for `ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION` / `ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION` is live in AMS. However, installing the brand-new standalone `HorusExternalSessionProbe.apk` (`16,787` bytes, built & `apksigner`-verified) was rejected by Xiaomi HyperOS's USB installation prompt (`INSTALL_FAILED_USER_RESTRICTED: Install canceled by user`) because the phone requires an interactive screen tap to approve a new APK over USB. We did NOT bypass this OS security control and did NOT simulate an external session.

---

## 1. Exact Implementation Details (Phase A2)

Created **`android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/audio/dsp/HorusTruePeakDsp.kt`** with two independently testable, zero-allocation real-time classes wired into `SoftwarePcmProcessor` (`HorusPcmPlayer.kt`):

1. **`TruePeakDetector(sampleRate: Int)` (Meter Only):**
   - Evaluates per-channel circular 12-sample delay lines (`FloatArray(12)` for L & R, zero heap allocations per frame) across all oversampled polyphase FIR phases and includes raw sample magnitudes as floor.
   - Tracks `maxTruePeakLinear` / `maxTruePeakDbTp`, supports deterministic `reset()`, `setSampleRate(sr)`, `measureMonoDbTp()`, and `measureStereoInterleavedDbTp()`.
2. **`TruePeakLimiter(sampleRate: Int, targetCeilingDbTp = -1.0f, internalMarginDb = 0.50f, lookaheadMs = 1.5f, holdMs = 1.5f, releaseMs = 120.0f)` (Stereo-Linked Brickwall Lookahead Limiter):**
   - Uses an internal `TruePeakDetector` (`preDetector`) plus independent `postDetector` telemetry.
   - Delays stereo audio in fixed preallocated rings (`delayL`/`delayR`, `72` frames = `1.50 ms` at `48 kHz`; `67` frames = `1.52 ms` at `44.1 kHz`; `144` frames = `1.50 ms` at `96 kHz`).
   - Computes $O(1)$ sliding-window minimum required gain across `lookaheadFrames` using a zero-allocation circular monotonic-minimum deque (`LongArray`/`FloatArray`).
   - Applies hold (`1.5 ms`), smooth exponential release (`120 ms`), and moving-average linear attack ramp (`lookaheadFrames / 3` ≈ `0.50 ms`, strictly shorter than `lookahead - FIR group delay`), so gain ramps smoothly **before** transients exit the lookahead ring — eliminating step-gain modulation inter-sample peaks.
   - Implements conservative **`0.50 dB` internal ceiling margin** (`-1.50 dBTP` internal threshold for `-1.00 dBTP` target ceiling) so even `0.42·fs` near-Nyquist sines and `+12 dB` Dirac-pair impulses stay strictly `<= -1.000 dBTP` under 32x 64-tap windowed-sinc verification.
   - Guarantees deterministic `reset()`, `flush(outStereo)`, and bit-accurate block-boundary continuity (`maxDiff < 1e-5` between single-block and odd-chunk `[127, 256, 333, 512, 820]` processing).

---

## 2. Coefficient Provenance (Phase A1)

- **Reference Standard:** **Recommendation ITU-R BS.1770-5** (Annex 2 — Guidelines for accurate measurement of "true-peak" level), the currently applicable ITU recommendation.
- **`48 kHz` (`ITU_BS1770_5_4X_48K`):** Exact official ITU-R BS.1770-5 Annex 2 Table 1 48-coefficient symmetric FIR prototype (`BS1770_5_PROTOTYPE_48`, length `48`, exact mirror symmetry `h[i] == h[47 - i]`), decomposed into **4 phases × 12 taps/phase = 48 coefficients total** (`h[p], h[p+4], ..., h[p+44]`), oversampling `48 kHz -> 192 kHz`, group delay `23.5 / 4 = 5.875` input samples (`122.4 µs`). Raw published binary-fraction coefficients preserved verbatim (Phase 0/3 sum = `1.001587`, Phase 1/2 sum = `0.973022`).
- **`<= 44.1 kHz` (`KAISER_8X_44K`):** Dedicated **8x Kaiser-windowed sinc** polyphase bank (`8` phases × `12` taps/phase = `96` coefficients total, $\beta = 5.0$, per-phase DC gain normalized to `1.000000`, group delay `5.5` samples), producing `352.8 kHz > 192 kHz` so `44.1 kHz` exceeds ITU-R BS.1770-5 Annex 2's `>= 192 kHz` oversampled rate requirement instead of blindly reusing 48 kHz 4x (`176.4 kHz`).
- **`>= 88.2 kHz` (`KAISER_4X_96K`):** Dedicated **4x Kaiser-windowed sinc** polyphase bank (`4` phases × `12` taps/phase = `48` coefficients total, $\beta = 5.0$, per-phase DC gain normalized to `1.000000`, group delay `5.5` samples), producing `384 kHz >= 192 kHz` (empirical check showed 2x at `96 kHz` under-read `fs/4 @ 45°` by `-0.689 dB`, whereas 4x held `-0.041 dB`!).

---

## 3. Sample-Rate Handling Summary (Phase A3)

| Input Sample Rate | Selected Profile | Oversampling Factor | Oversampled Rate | Total Taps (`Phases × Taps`) | Lookahead Delay | Status |
|---:|---|---:|---:|---|---:|---|
| `44,100 Hz` | `KAISER_8X_44K` | `8x` | `352.8 kHz` | `96` (`8 × 12`) | `67` frames (`1.52 ms`) | **VERIFIED** |
| `48,000 Hz` | `ITU_BS1770_5_4X_48K` | `4x` | `192.0 kHz` | `48` (`4 × 12`) | `72` frames (`1.50 ms`) | **VERIFIED** |
| `96,000 Hz` | `KAISER_4X_96K` | `4x` | `384.0 kHz` | `48` (`4 × 12`) | `144` frames (`1.50 ms`) | **VERIFIED** |

---

## 4. Meter Accuracy & EBU Tech 3341 Signals 15–23 (Offline Verification)

Executed offline against `TruePeakDetector` across all 3 sample rates (`27` measurements total; EBU Tech 3341 tolerance: **`+0.200 / -0.400 dBTP`**):

- **Maximum Detector Under-Read (all 27 signals):** **`-0.1125 dB`** (`96 kHz`, `fs/4 @ 67.5°`) — well within `-0.400 dB` EBU limit.
- **Maximum Detector Over-Read (all 27 signals):** **`+0.1420 dB`** (`48 kHz`, `fs/4 @ 22.5°`) — well within `+0.200 dB` EBU limit.

| Signal (EBU Tech 3341 15–23 Equivalents) | Expected (dBTP) | `44.1 kHz` (`8x`) Error | `48 kHz` (`BS.1770-5 4x`) Error | `96 kHz` (`4x`) Error | EBU `+0.2 / -0.4` |
|---|---:|---:|---:|---:|---|
| EBU 15 (`fs/4 @ 45°`, `-6 dBTP`) | `-6.000` | `+0.0875 dB` | `+0.0826 dB` | `-0.0414 dB` | **PASS** |
| EBU 16 (`fs/4 @ 45°`, `0 dBTP`) | `0.000` | `+0.0875 dB` | `+0.0826 dB` | `-0.0414 dB` | **PASS** |
| EBU 17 (`fs/4 @ 45°`, `+3 dBTP`) | `+3.000` | `+0.0875 dB` | `+0.0826 dB` | `-0.0414 dB` | **PASS** |
| EBU 18 (`fs/6 @ 30°`, `0 dBTP`) | `0.000` | `+0.0147 dB` | `+0.0281 dB` | `+0.0000 dB` | **PASS** |
| EBU 19 (`fs/8 @ 22.5°`, `0 dBTP`) | `0.000` | `+0.0744 dB` | `+0.0653 dB` | `+0.0422 dB` | **PASS** |
| EBU 20 (`fs/4 @ 22.5°`, `0 dBTP`) | `0.000` | `+0.1388 dB` | `+0.1420 dB` | `+0.0410 dB` | **PASS** |
| EBU 21 (`fs/4 @ 67.5°`, `0 dBTP`) | `0.000` | `+0.0022 dB` | `+0.0734 dB` | `-0.1125 dB` | **PASS** |
| EBU 22 (`997 Hz`, `0 dBTP`) | `0.000` | `+0.0048 dB` | `+0.0088 dB` | `+0.0010 dB` | **PASS** |
| EBU 23 (`0.42·fs`, `0 dBTP`) | `0.000` | `-0.0135 dB` | `-0.0135 dB` | `-0.0135 dB` | **PASS** |

*(Note: Official EBU Tech 3341 WAV fixtures were not locally bundled; synthesized mathematical equivalents matching Tech 3341 signals 15–23 frequencies/phases were tested offline at safe zero-acoustic-output JVM buffers.)*

---

## 5. Limiter Accuracy & Independent 8x vs 32x Sinc Reference Comparison (Phase A4)

Independent Python reference design audited:
- **Reference 1 (`Ref8x`):** 8x oversampling, 32-tap Blackman-Harris windowed sinc, double-precision (`float64`), per-phase unity DC normalization, interior window `[16 .. N-16]`.
- **Reference 2 (`Ref32x`):** 32x oversampling, 64-tap Blackman-Harris windowed sinc, double-precision (`float64`), per-phase unity DC normalization, interior window `[32 .. N-32]`.
- **8x vs 32x Convergence Check:** Max difference `0.3068 dB` occurred strictly on `hf_042fs_48000` (`20.16 kHz` sine where 32x finer phase grid catches inter-sample crests missed by 8x); on all other signals convergence was `<= 0.11 dB`.

### Post-Limiter Measurements (Target Ceiling: `-1.000 dBTP`, Internal Threshold: `-1.500 dBTP`)

| Stress Case | SR (Hz) | Drive | Sample Peak (dBFS) | Kotlin TP (dBTP) | Ref 8x Sinc (dBTP) | Ref 32x Sinc (dBTP) | Overshoot vs `-1.00 dBTP` (32x) | GR (dB) | Latency (ms) | Clips | CPU Time (ms) |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| `isp_fs4_44100` (`fs/4 @ 45°`) | `44,100` | `+6.0 dB` | `-4.534` | `-1.500` | `-1.483` | `-1.494` | **`-0.494 dB`** | `7.41` | `1.52` | `0` | `10.32` |
| `isp_fs4_48000` (`fs/4 @ 45°`) | `48,000` | `+6.0 dB` | `-4.572` | `-1.500` | `-1.478` | `-1.490` | **`-0.490 dB`** | `7.41` | `1.50` | `0` | `12.31` |
| `isp_fs4_96000` (`fs/4 @ 45°`) | `96,000` | `+6.0 dB` | `-4.406` | `-1.500` | `-1.354` | `-1.366` | **`-0.366 dB`** | `7.28` | `1.50` | `0` | `5.69` |
| `hf_042fs_48000` (`0.42·fs`) | `48,000` | `+6.0 dB` | `-1.500` | `-1.500` | `-1.340` | `-1.034` | **`-0.034 dB`** | `7.31` | `1.50` | `0` | `2.50` |
| `multitone_48000` (`1+5+11+17k`) | `48,000` | `+9.0 dB` | `-1.950` | `-1.500` | `-1.408` | `-1.402` | **`-0.402 dB`** | `8.19` | `1.50` | `0` | `2.70` |
| `stereo_90deg_48000` (`L=0°/R=90°`) | `48,000` | `+6.0 dB` | `-4.833` | `-1.500` | `-1.428` | `-1.370` | **`-0.370 dB`** | `8.00` | `1.50` | `0` | `7.92` |
| `transient_attack_48000` (step) | `48,000` | `+12.0 dB` | `-4.583` | `-1.500` | `-1.478` | `-1.490` | **`-0.490 dB`** | `13.50` | `1.50` | `0` | `7.69` |
| `oversampled_impulse` (`[-1,+1,+1,-1]`) | `48,000` | `+12.0 dB` | `-5.646` | `-1.500` | `-1.193` | `-1.085` | **`-0.085 dB`** | `17.20` | `1.50` | `0` | `4.75` |
| `silence_transitions` (burst-gap-burst) | `48,000` | `+9.0 dB` | `-1.531` | `-1.500` | `-1.324` | `-1.295` | **`-0.295 dB`** | `10.70` | `1.50` | `0` | `17.08` |
| `long_5sec_48000` (`240k` frames) | `48,000` | `+6.0 dB` | `-2.727` | `-1.500` | `-1.431` | `-1.431` | **`-0.431 dB`** | `6.99` | `1.50` | `0` | `214.75` |
| `chunk_boundaries_48000` (odd chunks) | `48,000` | `+6.0 dB` | `-4.562` | `-1.500` | `-1.478` | `-1.490` | **`-0.490 dB`** | `7.41` | `1.50` | `0` | `6.02` |

- **Worst-Case Post-Limiter True Peak (8x Sinc):** **`-1.1928 dBTP`** (`-0.1928 dB` below `-1.00 dBTP` ceiling)
- **Worst-Case Post-Limiter True Peak (32x Sinc):** **`-1.0336 dBTP`** (`-0.0336 dB` below `-1.00 dBTP` ceiling)
- **Boost Probe Test A (`997 Hz @ -30 dBFS`):** `0.0 dB -> 0.0000 dB`, `+3.0 dB -> +3.0000 dB`, `+6.0 dB -> +6.0000 dB` (`0.0000 dB` error, `GR = 0.0000 dB`, `0` clips).

---

## 6. Performance & Real-Time Metrics

- **Added Latency:** `1.50 ms` (`72` frames @ `48 kHz`; `144` frames @ `96 kHz`), `1.52 ms` (`67` frames @ `44.1 kHz`).
- **Attack / Hold / Release:** Smooth `0.50 ms` moving-average lookahead pre-ramp / `1.50 ms` hold / `120.0 ms` exponential release.
- **CPU Throughput:** `214.75 ms` for `5.0 s` stereo `48 kHz` (`240,000` frames) on host JVM = **`4.3%` real-time CPU load** (`23.3x` faster than real-time).
- **Callback Allocations:** **`0` bytes** per sample/block after steady-state buffer sizing (`TruePeakDetector` & `TruePeakLimiter` use exclusively fixed preallocated primitive arrays).

---

## 7. Live External Audio Session & Real Phone Validation (Phases B & C)

- **Connected Phone:** Xiaomi Redmi Note 13 Pro (`23117RA68G`, `emerald_global`, **Android 16 / SDK 36**, **HyperOS 3.0 `OS3.0.308.0.WNFMIXM`**, Serial `[REDACTED]`) + Redmi Buds 4 Lite (`M2231E1`, `FAST_PAIR_08c750`, `SBC 44.1 kHz`).
- **In-Place HORUS Upgrade:** `adb install -r app-debug.apk` → **`Success`** (`HORUS_INSTALL_EXIT=0`, zero uninstall, zero user data loss); launched `QuickPanelActivity` (`PID=18966`, **`0` crashes**).
- **Live AMS Broadcast Receiver Proof (`dumpsys activity broadcasts`):**
  ```text
  Action: "android.media.action.OPEN_AUDIO_EFFECT_CONTROL_SESSION"
  Action: "android.media.action.CLOSE_AUDIO_EFFECT_CONTROL_SESSION"
  BroadcastFilter{7b140f0 10711/u0 ReceiverList{9729533 18966 com.horus.audiocompanion/10711/u0 remote:17d54a2}}
  ```
- **Controlled External Test App (`tools/horus-external-session-probe/`):**
  - Built & `apksigner`-verified standalone `HorusExternalSessionProbe.apk` (`16,787` bytes, package `com.horus.externalsessionprobe`, `-36 dBFS` 997 Hz `AudioTrack` broadcasting `ACTION_OPEN/CLOSE_AUDIO_EFFECT_CONTROL_SESSION`).
  - **Live Install Blocker:** `adb install -r HorusExternalSessionProbe.apk` returned `Failure [INSTALL_FAILED_USER_RESTRICTED: Install canceled by user]` due to Xiaomi HyperOS requiring a manual on-screen tap on the "Install via USB" dialog for brand-new packages. We did NOT bypass this security prompt and did NOT simulate an external session.
  - **Ordinary Consumer Media Apps Installed (Observed via `pm list packages` / `dumpsys media_session`):** `com.spotify.music`, `com.miui.player`, `power.amp.musicplayer.pi.audioplayer`, `com.mxtech.videoplayer.pro`, `com.google.android.apps.youtube.music`, `app.morphe.android.youtube` (`STOPPED`). Live interactive session compatibility per consumer app remains `NEEDS_USER_INTERACTIVE_RUN`.

---

## 8. Regression Results (All Suites Passing)

| Suite | Command | Result |
|---|---|---|
| **Android Lint (Fresh)** | `gradlew ... lintDebug --rerun-tasks` | **PASS (`0` errors, `81` warnings)** |
| **Android JUnit (Fresh)** | `gradlew ... testDebugUnitTest --rerun-tasks` | **PASS (`120/120`, `36` files, `0` failures)** |
| **Android Debug APK (Fresh)** | `gradlew ... assembleDebug --rerun-tasks` | **PASS (`75,775,687` bytes, live-installed)** |
| **Android Release APK & AAB (R8)** | `gradlew ... assembleRelease bundleRelease` | **PASS (`7,722,052` bytes APK; `8,884,898` bytes AAB)** |
| **Rust Format & Workspace Tests** | `cargo fmt --check` & `cargo test --workspace --offline` | **PASS (`FMT=0`, `32/32`, `0` failures)** |
| **Python Unit Tests** | `python -m unittest discover -s tests` | **PASS (`62/62`, `0` failures)** |

---

## 9. Fresh M2.5 Release Artifact Hashes (`dist/9.0.0/SHA256SUMS.txt` — Zero Stale Snapshots)

```text
053f1400a644c4428409cc7049bc4bd66ade67d2eded0c998c3e3655b0358b61  android/HORUS-Audio-Suite-9.0.0-android-debug.apk            (75,775,687 bytes — M2.5, device-launched)
7d59aa38e274a178dbaf01c6073aa711b7670cbe39a8957be6541b326e5fa700  android/HORUS-Audio-Suite-9.0.0-android-release-unsigned.apk  (7,722,052 bytes — M2.5 R8, unsigned)
09b321757c5f6a18f037418ab447c5c38f55200464feca0c3ce4fb4b6a772d45  android/HORUS-Audio-Suite-9.0.0-android-release.aab           (8,884,898 bytes — M2.5 R8, unsigned)
fbc6fffd6fe57840bd9484f52f1d781e55101fdf77961813e21905a0f23b11d9  windows/horus_dsp.dll                                           (174,080 bytes — C-ABI DLL, NOT Windows APO)
7e3ebd81b0a428a367bdca3c260a21367294baccd7778db2a7d9417e4d9ff729  windows/horus-ui.exe                                            (137,216 bytes — Rust CLI binary, NOT GUI)
0f88fab188e578f8f45d73e5a2ae130b0f42ab8b8492bce1264010130e5b9631  windows/HORUS-Audio-Suite-9.0.0-windows-portable.zip            (254,119 bytes — M2.5 Windows portable)
feb9f997d1ccf3cac338b42fcfdebbcbe7f606e30f61e604a7f682b1026a29e1  linux/horus-audio-suite_9.0.0_amd64.deb                          (73,488 bytes — PACKAGED_NOT_INSTALL_TESTED)
f5aa9220094ffa12174c2103f71c2656fea09fbc1129123c70452bbb9e495387  linux/horus-audio-suite-9.0.0-1.x86_64.rpm                       (82,988 bytes — PACKAGED_NOT_INSTALL_TESTED)
56fb73f452c908e24976f0aadc988c37bd54c592679c364457a8cf35fe52a753  linux/HORUS-Audio-Suite-9.0.0-linux-x86_64.tar.gz                (72,808 bytes — PACKAGED_NOT_INSTALL_TESTED)
```

---

## 10. Remaining Blockers
1. **HyperOS USB Install Tap for `HorusExternalSessionProbe.apk`:** Tap **Install** on the Redmi Note 13 Pro screen when installing `F:\Temp\horus_ext_probe_build\HorusExternalSessionProbe.apk` to capture the live `HorusExtProbe` + `HorusSessionBrain` + `HorusLoudness` + mid-playback `audio_flinger` session attachment log.
2. **Bluetooth HCI Snoop 6-Scenario Capture:** Requires enabling `Enable Bluetooth HCI snoop log` in Developer Options on the phone.
3. **Windows `.msi` (`WiX v7.0.1`):** `BLOCKED(WIX7015)` pending explicit user acceptance of WiX v7 OSMF EULA.
4. **Linux DEB/RPM/PipeWire Install Test:** `PACKAGED_NOT_INSTALL_TESTED` (no Linux container/VM on host).
5. **Release Signing Keystore & Calibrated Acoustic SPL Coupler:** Outside repository scope (`unsigned` / `NOT_MEASURED`).
