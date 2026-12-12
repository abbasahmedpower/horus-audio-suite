# HORUS Audio Suite 10.1.0 — Final Engineering Report (English)

- **Product:** HORUS Audio Suite `10.1.0` (`versionCode=100100`)
- **Branch:** `work/horus-next-integration-2026-12-08`
- **Owner / engineer:** Eng. Abbas AboAlatta — CyberHorus Tech
- **Report date:** `2026-12-12`
- **Authorized device:** Xiaomi Redmi Note 13 Pro (`23117RA68G`, `emerald_global`, serial `qwwkus4tca9xvwj7`, Android 16 / SDK 36, HyperOS `OS3.0.308.0.WNFMIXM`)
- **Reference earbuds:** Redmi Buds 4 Lite (`M2231E1`, Fast Pair `0x08C750`, A2DP SBC-only)
- **Engineering promise (no overclaim):** *The strongest possible volume boost on THIS device, with full honesty, plus earbuds identification and a capable media player.*

---

## 0. WP12 anti-drift (R-13)

| Item | Value |
|---|---|
| **WP id** | WP12 — Live UI Screenshots & Final Bilingual Engineering Report |
| **Files touched** | `docs/evidence/ui/{boost,earbuds,library,lab}_live.png`, `docs/evidence/boost/a2dp_flinger_dump.txt` (only if A2DP connected), `docs/FINAL_REPORT_EN.md`, `docs/FINAL_REPORT_AR.md`, `docs/PROGRESS.md` |
| **Verification commands** | `adb -s qwwkus4tca9xvwj7 devices -l`; `dumpsys power` → `mWakefulness=Awake`; `exec-out screencap` ×4 tabs; optional `dumpsys media.audio_flinger` for A2DP; hash check of `dist/10.1.0/SHA256SUMS.txt` (`9/9 MATCH`) |
| **OUT of scope** | Firmware/GATT writes; claiming A2DP boost without a connected dump; inventing acoustic SPL; regenerating release binaries |

---

## 1. Which external apps are boosted on `23117RA68G` (speaker vs A2DP) — and why

### 1A. Built-in speaker — VERIFIED

On the phone speaker route, Session-0 `LoudnessEnhancer(0)` attaches to the **`AudioOut_15` DEEP_BUFFER mixer** that also carries OEM `MiSound` and `Dolby DAP`. Live measurement with `Visualizer.SCALING_MODE_AS_PLAYED` + `MEASUREMENT_MODE_PEAK_RMS` proved soft-knee (sub-linear) digital gain:

| Requested | Measured digital RMS delta | Evidence |
|---:|---:|---|
| `+6.0 dB` | **`+3.42 dB`** | `docs/evidence/live_device_verification_v3.txt`, `docs/evidence/boost/flinger_dump_session0_active.txt` |
| `+12.0 dB` | **`+7.27 dB`** | same |
| Effect | `Loudness Enhancer` Effect ID `9619`, `Enabled=y`, Session `0`, on `AudioOut_15` beside YouTube `session 8449` | `docs/evidence/boost/flinger_dump_session0_active.txt` |

**Why external apps get boost on speaker:** apps that play media into the same DEEP_BUFFER mixer (`AudioOut_15`) share Session-0 insert effects. YouTube was observed live on that thread. Spotify / Chrome / MX Player Pro are installed and normally deep-buffer on this ROM, so they are reached by the same T-A Session-0 path when that mixer is active — but they were not playing at capture time, so their status is **PARTIAL** (architecture-reachable, not live-session-measured). Acoustic SPL is **NOT_MEASURED** everywhere (no calibrated mic).

**Strongest path (route-independent for HORUS-owned PCM):** Tier-1 HORUS Media3/PCM DSP with ITU-R BS.1770-5 **`-1.0 dBTP`** limiter: `0/+3/+6/+12 dB` → exact measured `0.00/+3.00/+6.00/+12.00 dB` (0 clips). This boosts **HORUS Music / Video / Open-with**, not arbitrary third-party players, unless those players feed audio into a shared Session-0 mixer under T-A.

**Decision ladder:** T-A Session-0 auto-activates only after a persisted Truth Probe for the exact `(device, ROM, route)` shows `≥ +1.5 dB` measured delta; route change clears Session-0 and requires re-probe (WP1). Cap source of truth: `HorusBoostPolicy` (`0..+64 dB` Tier-1; Session-0 experimental cap `0..+12 dB`).

### 1B. Bluetooth A2DP (Redmi Buds 4 Lite) — NEEDS_HUMAN

No live A2DP output-thread Truth Probe exists for this WP12 run:

- Step C `dumpsys audio` showed **empty** `Connected devices` / `APM Connected device (A2DP sink only)` (`docs/evidence/boost/stepC_audio_dump.txt` ≈L1403–1406).
- WP12 live ADB session: **device not attached** at report generation (`adb devices` empty; USB PnP nodes for `qwwkus4tca9xvwj7` were `Status=Unknown`).
- Therefore **`docs/evidence/boost/a2dp_flinger_dump.txt` was NOT fabricated**. Verdict: **`NEEDS_HUMAN(connect Redmi Buds 4 Lite, play media, re-run Truth Probe, capture a2dp_flinger_dump.txt)`**.

Broadband ANC over A2DP remains **UNSUPPORTED** (A2DP latency ≫ ANC budget; Buds 4 Lite have no known hardware ANC). Host-side feature is **Noise compensation** (WP6), never labeled “ANC”.

---

## 2. Exact status table (every major feature)

Allowed states only: `VERIFIED` | `PARTIAL` | `UNSUPPORTED` | `FAILED` | `NEEDS_HUMAN` | `UNKNOWN`.

| Feature | State | Measured / reason | Evidence path(s) | Commit |
|---|---|---|---|---|
| Tier-1 HORUS PCM boost (`-1.0 dBTP`) | **VERIFIED** | Exact `0/+3/+6/+12 dB` linear; ISP `-1.50 dBTP`; 0 clips | `docs/evidence/live_device_verification_v3.txt` | `7d58748` |
| T-A Session-0 LE on speaker (`AudioOut_15`) | **VERIFIED** | `+3.42 dB @ +6`; `+7.27 dB @ +12`; Effect `9619` Enabled=y | `docs/evidence/boost/flinger_dump_session0_active.txt`, `docs/BOOST_DEVICE_MATRIX.md` | `7d58748` |
| Own-session LoudnessEnhancer | **VERIFIED** | `+3.80 dB @ +6` requested | `docs/evidence/live_device_verification_v3.txt` | `7d58748` |
| Own-session DynamicsProcessing | **VERIFIED** | `+9.90 dB @ +6` requested | same | `7d58748` |
| LE+DP stack / Session-0 DP | **UNKNOWN** | Explicitly untested on device | AGENTS.md ground truth | — |
| External YouTube on speaker via T-A | **VERIFIED** | YouTube `sid=8449` on `AudioOut_15` with LE Session-0 | `flinger_dump_session0_active.txt` | `7d58748` |
| Spotify / Chrome / MX on speaker | **PARTIAL** | Installed; deep-buffer architecture; not playing at capture; SPL NOT_MEASURED | `docs/BOOST_DEVICE_MATRIX.md` | `7d58748` |
| External-app boost on A2DP | **NEEDS_HUMAN** | Earbuds disconnected / no A2DP flinger dump this run | (no `a2dp_flinger_dump.txt`) | — |
| Acoustic SPL | **NEEDS_HUMAN** | No calibrated microphone measurement | — | — |
| WP1 auto-cal + route re-probe loop | **PARTIAL** | Code+JVM verified; live A2DP/HW stack `NEEDS_HUMAN` | `docs/evidence/tests/wp1_android_build.txt` | `7874232` |
| WP2 launcher → MainActivity / deep links / single scroll | **PARTIAL** | JVM verified; live 4-tab scroll was blocked earlier by USB | `docs/evidence/tests/wp2_android_build.txt` | `a51e7c8` |
| WP3 i18n / no mixed AR+EN / honest 0 dB label | **VERIFIED** | EN+AR screenshots + audit tests | `docs/evidence/ui/wp3_*.png`, `wp3_android_build.txt` | `9f92460` |
| WP4 BT auto-detect / battery UI / honest sound modes | **PARTIAL** | JVM+catalog verified; live connected Buds + HCI snoop `NEEDS_HUMAN` | `wp4_android_build.txt`, `docs/evidence/earbuds/README_CAPTURE_STEPS.md` | `10f2a8f` |
| WP5 4-view earbud images | **PARTIAL** | Schema/repo/tests verified; owner photos/URLs `NEEDS_HUMAN` | `wp5_android_build.txt` | `21b79dc` |
| WP6 Noise compensation + Latency Lab chirp | **PARTIAL** | Engine+tests verified; live multi-route latency `NEEDS_HUMAN` | `wp6_android_build.txt` | `a2fd5ee` |
| WP7 video error banner / decoder fallback | **PARTIAL** | Code verified; `9/12` matrix prior; live player shots `NEEDS_HUMAN` | `video_matrix.md`, `wp7_wp8_android_build.txt` | `c5f7c4e` |
| WP8 music/video MediaStore library | **PARTIAL** | Live counts verified earlier; interactive playback/AVRCP `NEEDS_HUMAN` | `docs/evidence/music_library_live.md` | `c5f7c4e` |
| WP9 header truncation / a11y tokens | **PARTIAL** | JVM verified; fresh unlocked EN+AR Dark/Light shots pending device | `wp9_android_build.txt` | `22caec9` |
| Step A AutoEQ ParametricEQ importer | **VERIFIED** (JVM) | `185→` suite growth; compile PASS | `docs/evidence/tests/stepA_gradle.txt` | `318d8d0` |
| Step B1 scroll audit + landscape video | **VERIFIED** (JVM) | Nested-scroll audit + orientation controller | `stepB1_gradle.txt` | `ce2fe82` |
| Step B2 IPTV HTTP consent + earbud image persist | **VERIFIED** (JVM) | **191/191** JUnit claimed at B2 | `stepB2_gradle.txt` | `a2f9db6` |
| Step C install + flinger/audio dumps + packaging | **VERIFIED** | Live dumps + `dist/10.1.0` + hashes | `stepC_*`, `dist/10.1.0/SHA256SUMS.txt` | `8b4ea76`, `ed27a01` |
| WP12 live unlocked tab screenshots | **NEEDS_HUMAN** | ADB saw **0 devices** while screen claimed unlocked; USB nodes `Unknown` | `docs/evidence/ui/wp12_adb_poll.txt` | — |
| Dual mic / Virtual ANC | **UNSUPPORTED** (hw ANC) / **PARTIAL** (lab) | `DEGRADED_SINGLE_MIC_ONLY`; no fake ANC in UI | Phase 3 reports | `283df91` |
| Hardware ANC / transparency on Buds 4 Lite | **UNSUPPORTED** | Not present in hardware/capabilities | `capabilities.json` / Phase 2 | — |
| GATT BAS `0x180F` / DIS / charge cycles on M2231E1 | **UNSUPPORTED** | Not exposed in GATT dump | `research_archive/gatt_dump.txt` | — |
| Optional BT codecs AAC/LDAC/aptX/LC3 on M2231E1 | **UNSUPPORTED** | SBC only | Phase 2 evidence | — |
| Video matrix on device | **PARTIAL** / **FAILED** subset | **9/12** play; **3/12** non-standard `.mp4` → `FAILED` | `docs/evidence/video_matrix.md` | Phase 4 |
| Music library Arabic search | **VERIFIED** | 2595 audio / 2421 video; `"قران"` 47 / `"سورة"` 151 | `docs/evidence/music_library_live.md` | Phase 5 |
| Android release signing | **NEEDS_HUMAN** | `KEYSTORE_FILES=0` in repo | `docs/INSTALL_UNINSTALL.md` | — |
| Shizuku Tier T-B | **NEEDS_HUMAN** | Shizuku not installed/authorized on phone | `BOOST_DEVICE_MATRIX.md` | — |
| Linux DEB/RPM install test | **PARTIAL** | Packaged on Windows via nFPM; not install-tested on Linux | `dist/10.1.0/*.{deb,rpm}` | `8b4ea76` |
| Rust / Android / Python automated gates | **VERIFIED** | See §3 | `docs/evidence/tests/stepC_*.txt`, `RELEASE_MANIFEST.json` | `8b4ea76` |

---

## 3. Real automated test counts (Step C evidence)

| Suite | Count | Result | Evidence |
|---|---:|---|---|
| **Rust** `cargo test --workspace` | **36** (`14` `horus_core` + **22** `horus_dsp`) | all passed | `docs/evidence/tests/stepC_cargo_test.txt` |
| **Android** JUnit (`testDebugUnitTest`) | **191** | all passed (Step B2/C packaging record) | `dist/10.1.0/RELEASE_MANIFEST.json`; `docs/PROGRESS.md` Step B2/C; `docs/evidence/tests/stepB2_gradle.txt` / `stepC_gradle_release.txt` (`BUILD SUCCESSFUL`) |
| **Python** `unittest discover -s tests` | **70** | `OK` in `22.077s` | `docs/evidence/tests/stepC_python_test.txt` |

Note: `RELEASE_MANIFEST.json` summarized Rust as `"22 passed"` (the `horus_dsp` crate line). The raw workspace log shows **36** total. This report prefers the measured log (R-01/R-02).

---

## 4. `dist/10.1.0/` artifact table (sizes + SHA-256)

Verified on disk `2026-12-12`: **9/9 MATCH** against `dist/10.1.0/SHA256SUMS.txt`.

| Artifact | Bytes | SHA-256 |
|---|---:|---|
| `horus-audio-suite_10.1.0_amd64.deb` | 79,244 | `8c731005b260d790e8ee7da89c8a190332499ce39c955a936f9a0b961b3baac0` |
| `horus-audio-suite-10.1.0-1.x86_64.rpm` | 88,718 | `11678fa9b07e7d3ba6b0a2542ac4c92e77093724155044c3e5b38570c242d112` |
| `HORUS-Audio-Suite-10.1.0-android-debug.apk` | 78,073,784 | `05bd8c77ca96cc40951e7fc11580eba6911d5bb89d1116b47c058fd8730d77a3` |
| `HORUS-Audio-Suite-10.1.0-android-release-unsigned.aab` | 9,375,716 | `ec01955babfad4a719ea16873e5227c56bcc4293cdf071e12e7afb5aaae4852f` |
| `HORUS-Audio-Suite-10.1.0-android-release-unsigned.apk` | 8,190,431 | `49e33a74bfcf222856a4027639b4aa098a0149817749681d47c64609c8b8188a` |
| `HORUS-Audio-Suite-10.1.0-windows-portable.zip` | 168,424 | `bc61b91721d3dfc03d7b871880f04e17f8e05b306eac48267c8a08b78542706f` |
| `HORUS-Audio-Suite-10.1.0-x64.msi` | 122,880 | `3f37bdac098c58d0bd08feebd1d66dcfdf29f8f45dce1ce54494a7705b33939d` |
| `HORUS-Audio-Suite-version-10.1.0-debug.apk` | 76,839,895 | `3908d5fb75058cdf1161e3e9fefc791cbf52eba20a0c765f151d95de731f4199` |
| `HORUS-Audio-Suite-version-10.1.0-release-unsigned.apk` | 8,081,010 | `2277750aa618dcc19641a305c722c2b399acc6d524cab3f2462c8ef0bf122620` |

Manifest metadata: product `HORUS Audio Suite`, version `10.1.0`, packaging commit recorded as `a2f9db6`, generated `2026-12-11T18:14:39+02:00`, Android release **unsigned** (no keystore in repo), MSI via WiX 7.0.1.

---

## 5. Live UI screenshots (WP12)

| Target file | State |
|---|---|
| `docs/evidence/ui/boost_live.png` | **NEEDS_HUMAN** — ADB device `qwwkus4tca9xvwj7` not present |
| `docs/evidence/ui/earbuds_live.png` | **NEEDS_HUMAN** — same |
| `docs/evidence/ui/library_live.png` | **NEEDS_HUMAN** — same |
| `docs/evidence/ui/lab_live.png` | **NEEDS_HUMAN** — same |

**Exact human action required:** plug the Redmi Note 13 Pro USB cable, set USB mode to **File transfer / MTP**, keep **USB debugging** on, unlock the screen, accept the RSA authorization prompt if shown, then confirm `adb -s qwwkus4tca9xvwj7 devices -l` lists `device` and `dumpsys power` shows `mWakefulness=Awake`. Prior UI hierarchy dump `docs/evidence/ui/horus_wp12.xml` proves the Boost tab layout existed in an earlier connected session, but it is **not** a PNG screenshot substitute (R-01).

---

## 6. Honesty limits (R-08 / R-10 / R-14)

- Never claim “works on all apps”.
- Never show bare `UNSUPPORTED` without a reason.
- Show requested vs measured gain; LoudnessEnhancer is soft-knee / sub-linear.
- Keep `-1.0 dBTP` limiter; hearing warnings at 20/36/48 dB Tier-1; instant release on route change; no auto gain escalation.
- Host processing is **Noise compensation**, not ANC.

---

*End of English final report — HORUS Audio Suite 10.1.0.*
