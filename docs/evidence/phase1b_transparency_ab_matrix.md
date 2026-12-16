# Phase 1B — Transparency Mode 4-Config Live A/B Telemetry Matrix (`A1`)

**Date:** `2026-12-16` (03:17–03:18 local)
**Worktree / Branch:** `D:\projects and VS\projects\buds-ble-lab-omega` (`feat/horus-omega`, base commit `6e470bc`)
**Device:** Xiaomi Redmi Note 13 Pro (`23117RA68G`, `emerald_global`, serial `qwwkus4tca9xvwj7`, Android 16 / SDK 36, HyperOS `OS3.0.308.0.WNFMIXM`)
**Output Headset:** Redmi Buds 4 Lite (`M2231E1`) connected over Classic Bluetooth A2DP (`0x80 AUDIO_DEVICE_OUT_BLUETOOTH_A2DP`), **OFF-EAR** throughout test
**Gain Setting:** Conservative off-ear cap `gainDb = +6.0 dB` (enforced by DEBUG harness)
**Audio Route Note:** Capture ran strictly from the **phone built-in microphone** (`0x80000004 AUDIO_DEVICE_IN_BUILTIN_MIC`, `inMic=23117RA68G`) — NOT an earbud microphone. Playback ran on `AudioOut_60D` (`44100 Hz` MIXER, `HAL frame count: 448`, `AUDIO_DEVICE_OUT_BLUETOOTH_A2DP`) with `AudioTrack` at `48000 Hz` PCM_FLOAT mono (`USAGE_MEDIA`, `CONTENT_TYPE_MUSIC`, `lowLatency=false`, `trkBufBytes=21604`, `FrmCnt=10802`).

---

## 1. Trigger & Reset Protocol

Each configuration was isolated cleanly using:
1. `adb -s qwwkus4tca9xvwj7 shell am force-stop com.horus.audiocompanion` (+2.0 s settle)
2. `adb -s qwwkus4tca9xvwj7 shell logcat -c`
3. `adb -s qwwkus4tca9xvwj7 shell am start -W -n com.horus.audiocompanion/.MainActivity --ez horus_start_transparency true --ez horus_ns_enabled <true|false> --ez horus_aec_enabled <true|false>`
4. **T0 (Foreground, +3.5 s):** Captured `dumpsys media.audio_flinger`, `dumpsys activity services com.horus.audiocompanion/.service.HorusBoosterForegroundService`, and `logcat -d -v time -s HorusTransparency HorusBoosterFGS HorusMain`.
5. Sent `adb -s qwwkus4tca9xvwj7 shell input keyevent KEYCODE_HOME` (+5.0 s background persistence wait, `>= 4 s`).
6. **T1 (Background, +5.0 s after HOME):** Re-captured all three telemetry sources.

---

## 2. Measured 4-Config Matrix (Raw Verified Values)

| Config | Requested (`NS` / `AEC`) | PID | Output Thread & Device | Playback Track (`Id` / `Session` / `FrmCnt`) | `T0` Playback (`FrmRdy` / `Underruns` / AF Buf Lat) | `T1` +5s HOME Playback (`FrmRdy` / `Underruns` / `ΔUnderruns` / AF Buf Lat) | Input Thread, Device, `Source`, `Sil` (`T0 -> T1`) | Record Track (`Id` / `Session` / `FrmCnt` / `T0->T1 FrmRdy`) | Verified `NoiseSuppressor` (`logcat` + AudioFlinger) | Verified `AcousticEchoCanceler` (`logcat` + AudioFlinger) | Background FGS +5s (`isForeground` / `types`) |
|---|---|---|---|---|---|---|---|---|---|---|---|
| **A** | `OFF` / `OFF` | `29494` | `AudioOut_60D` (`44100 Hz`), `0x80 (AUDIO_DEVICE_OUT_BLUETOOTH_A2DP)` | `6252` / `49209` / `10802` | `9826` / `0` / `205.17 ms` | `9827` / `0` / **`0`** / `205.62 ms` | `AudioIn_7B6` (`48000 Hz`), `0x80000004 (AUDIO_DEVICE_IN_BUILTIN_MIC)`, `Source=1 (MIC)`, `Sil=n -> n` | `6250` / `49201` / `9600` / `2880 -> 1440` | Not requested (`0` effects on `49201`) | Not requested (`0` effects on `49201`) | `isForeground=true`, `id=4077`, `types=0x00000082` (`MEDIA_PLAYBACK\|MICROPHONE`) |
| **B** | `ON` / `OFF` | `29747` | `AudioOut_60D` (`44100 Hz`), `0x80 (AUDIO_DEVICE_OUT_BLUETOOTH_A2DP)` | `6256` / `49225` / `10802` | `8852` / `0` / `197.88 ms` | `9827` / `0` / **`0`** / `216.97 ms` | `AudioIn_7BE` (`48000 Hz`), `0x80000004 (AUDIO_DEVICE_IN_BUILTIN_MIC)`, `Source=1 (MIC)`, `Sil=n -> n` | `6254` / `49217` / `9600` / `1920 -> 960` | **VERIFIED:** `logcat` `attached to session 49217, enabled=true`; AF `Effect ID 58715` (`Noise Suppression`, AOSP), `Session=49217`, `State=003`, `Registered=y`, `Enabled=y`, `Suspended=n` (`T0 & T1`) | Not requested (not attached) | `isForeground=true`, `id=4077`, `types=0x00000082` |
| **C** | `OFF` / `ON` | `30222` | `AudioOut_60D` (`44100 Hz`), `0x80 (AUDIO_DEVICE_OUT_BLUETOOTH_A2DP)` | `6260` / `49241` / `10802` | `9730` / `0` / `203.43 ms` | `7389` / `0` / **`0`** / `165.57 ms` | `AudioIn_7C6` (`48000 Hz`), `0x80000004 (AUDIO_DEVICE_IN_BUILTIN_MIC)`, `Source=1 (MIC)`, `Sil=n -> n` | `6258` / `49233` / `9600` / `0 -> 960` | Not requested (not attached) | **VERIFIED:** `logcat` `attached to session 49233, enabled=true`; AF `Effect ID 58731` (`Acoustic Echo Canceler`, AOSP), `Session=49233`, `State=003`, `Registered=y`, `Enabled=y`, `Suspended=n` (`T0 & T1`) | `isForeground=true`, `id=4077`, `types=0x00000082` |
| **D** | `ON` / `ON` | `30619` | `AudioOut_60D` (`44100 Hz`), `0x80 (AUDIO_DEVICE_OUT_BLUETOOTH_A2DP)` | `6264` / `49257` / `10802` | `10315` / `0` / `225.37 ms` | `9827` / `0` / **`0`** / `205.35 ms` | `AudioIn_7CE` (`48000 Hz`), `0x80000004 (AUDIO_DEVICE_IN_BUILTIN_MIC)`, `Source=1 (MIC)`, `Sil=n -> n` | `6262` / `49249` / `9600` / `2400 -> 2400` | **VERIFIED:** `logcat` `attached to session 49249, enabled=true`; AF `Effect ID 58747` (`Noise Suppression`, AOSP), `Session=49249`, `State=003`, `Registered=y`, `Enabled=y`, `Suspended=n` (`T0 & T1`) | **VERIFIED:** `logcat` `attached to session 49249, enabled=true`; AF `Effect ID 58755` (`Acoustic Echo Canceler`, AOSP), `Session=49249`, `State=003`, `Registered=y`, `Enabled=y`, `Suspended=n` (`T0 & T1`) | `isForeground=true`, `id=4077`, `types=0x00000082` |

---

## 3. Verbatim Key Logcat Excerpts

```text
# Config A (NS=false, AEC=false)
12-16 03:17:41.990 I/HorusBoosterFGS(29494): DEBUG: Transparency NS=false AEC=false gainDb=6.0
12-16 03:17:43.237 I/HorusTransparency(29494): Pipeline initialized: source=MIC sr=48000 lowLatency=false minIn=3840 minOut=21604 trkBufBytes=21604 inMic=23117RA68G outHeadset=Redmi Buds 4 Lite
12-16 03:17:43.464 I/HorusTransparency(29494): Transparency active: headset=Redmi Buds 4 Lite source=MIC gainDb=6.0

# Config B (NS=true, AEC=false)
12-16 03:17:55.483 I/HorusBoosterFGS(29747): DEBUG: Transparency NS=true AEC=false gainDb=6.0
12-16 03:17:55.751 I/HorusTransparency(29747): Pipeline initialized: source=MIC sr=48000 lowLatency=false minIn=3840 minOut=21604 trkBufBytes=21604 inMic=23117RA68G outHeadset=Redmi Buds 4 Lite
12-16 03:17:56.173 I/HorusTransparency(29747): NoiseSuppressor attached to session 49217, enabled=true
12-16 03:17:56.194 I/HorusTransparency(29747): Transparency active: headset=Redmi Buds 4 Lite source=MIC gainDb=6.0

# Config C (NS=false, AEC=true)
12-16 03:18:10.056 I/HorusBoosterFGS(30222): DEBUG: Transparency NS=false AEC=true gainDb=6.0
12-16 03:18:10.793 I/HorusTransparency(30222): Pipeline initialized: source=MIC sr=48000 lowLatency=false minIn=3840 minOut=21604 trkBufBytes=21604 inMic=23117RA68G outHeadset=Redmi Buds 4 Lite
12-16 03:18:11.029 I/HorusTransparency(30222): AcousticEchoCanceler attached to session 49233, enabled=true
12-16 03:18:11.508 I/HorusTransparency(30222): Transparency active: headset=Redmi Buds 4 Lite source=MIC gainDb=6.0

# Config D (NS=true, AEC=true)
12-16 03:18:24.876 I/HorusBoosterFGS(30619): DEBUG: Transparency NS=true AEC=true gainDb=6.0
12-16 03:18:25.267 I/HorusTransparency(30619): Pipeline initialized: source=MIC sr=48000 lowLatency=false minIn=3840 minOut=21604 trkBufBytes=21604 inMic=23117RA68G outHeadset=Redmi Buds 4 Lite
12-16 03:18:25.523 I/HorusTransparency(30619): NoiseSuppressor attached to session 49249, enabled=true
12-16 03:18:26.002 I/HorusTransparency(30619): AcousticEchoCanceler attached to session 49249, enabled=true
12-16 03:18:26.100 I/HorusTransparency(30619): Transparency active: headset=Redmi Buds 4 Lite source=MIC gainDb=6.0
```

---

## 4. Measurement Limitations & Explicit Non-Claims

1. **AudioFlinger Buffer Latency ≠ End-to-End Mic-to-Ear Latency:**
   - The `Latency` column in `dumpsys media.audio_flinger` (`165.57–225.37 ms` playback buffer + `5.05–81.87 ms` record buffer) reflects internal AudioFlinger/HAL buffering only. It **does NOT** measure true acoustic mic-to-ear round-trip delay (which additionally includes A2DP SBC packetization, Bluetooth radio link, earbud decode/DAC, and acoustic propagation, plus the observed `48000 Hz -> 44100 Hz` mixer resampling on `AudioOut_60D`).
   - True mic-to-ear latency remains **`UNVERIFIED`** pending Phase 3 physical loopback / coupler measurement.
2. **Acoustic Quality Metrics:**
   - **Howling margin (feedback stability near ear):** `UNVERIFIED_REQUIRES_COUPLER_OR_LISTENING`
   - **Speech intelligibility / ambient naturalness / NS/AEC pumping artifacts:** `UNVERIFIED_REQUIRES_COUPLER_OR_LISTENING`
3. **Startup Transient Observation:**
   - In Config D (`NS=ON, AEC=ON`), AudioFlinger recorded an extra `AT::remove` (`03:18:25.881`) followed by `AT::add` (`03:18:26.058`) on track `6264` during initial effect attachment, though steady-state underruns remained `0` (`ΔUnderruns = 0`).
   - In Config C (`NS=OFF, AEC=ON`), `T1` playback `FrmRdy` dipped to `7389/10802` and `T0` record `FrmRdy` transiently hit `0/9600` (with `0` underruns).

---

## 5. Provisional Policy Decision (Stability-Safe Default)

- **Provisional Default:** **`NS = OFF, AEC = OFF`** (already the default in `TransparencyUiState`: `noiseSuppressorRequested = false`, `aecRequested = false`).
- **Status:** **PROVISIONAL ONLY** — chosen strictly as the stability-safe baseline (zero AudioFlinger startup `AT::remove/add` re-route hitch, zero underruns, zero unverified speech-suppression/echo-canceler coloration) pending controlled human listening and acoustic coupler verification.
- **User / Lab Flexibility:** Both `NoiseSuppressor` and `AcousticEchoCanceler` are proven independently attachable and verifiable (`AudioEffect.SUCCESS`, `Enabled=y`, `Suspended=n`, `0` steady-state underruns) on `23117RA68G` + BT A2DP, and remain independently toggleable without altering the provisional default.
