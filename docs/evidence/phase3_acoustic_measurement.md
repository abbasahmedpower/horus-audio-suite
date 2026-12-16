# Phase 3 — Acoustic Measurement Lab Report (`P0` Loopback `A3`, `P1` Environment Analyzer & `44.1 vs 48 kHz` ABBA Audit)

**Date:** `2026-12-16` (07:59–08:07 local)
**Worktree / Branch:** `D:\projects and VS\projects\buds-ble-lab-omega` (`feat/horus-omega`, base commit `bfbfab8`)
**Device:** Xiaomi Redmi Note 13 Pro (`23117RA68G`, `emerald_global`, serial `qwwkus4tca9xvwj7`, Android 16 / SDK 36, HyperOS `OS3.0.308.0.WNFMIXM`)
**Headset:** Redmi Buds 4 Lite (`M2231E1`), **OFF-EAR** on desk/bench throughout measurement
**Physical Geometry & Environment:** Phone placed flat on desk with Redmi Buds 4 Lite off-ear at bench separation (not acoustically coupled into a coupler or pressed against mic port); indoor quiet room (~`-52` to `-61 dBFS` ambient digital floor on phone mic). Conservative `-18 dBFS` (`0.125` linear) probe pulse amplitude; gain never auto-increased after failed captures. Zero raw microphone PCM written to disk (volatile RAM arrays scrubbed in `finally`); zero Bluetooth MAC addresses logged.

---

## 1. Code Facts (Verified Implementation & DSP Specifications)

### `P0` — Multi-Pulse Acoustic Loopback Engine (`A3`) — [HorusLatencyLab.kt](../../android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/audio/anc/HorusLatencyLab.kt)
- **Strict Measurement Identity:**
  - Bluetooth routes: `A2DP_SPEAKER_TO_PHONE_MIC_ACOUSTIC_LOOPBACK_LATENCY`
  - Non-Bluetooth routes: `SPEAKER_TO_PHONE_MIC_ACOUSTIC_LOOPBACK_LATENCY`
  - Derived strictly from actual `AudioTrack.getRoutedDevice().type` (never assumed from pre-open device lists) and NEVER labeled mic-to-ear latency, earbud internal transparency latency, or human-perceived latency.
- **Complete Signal Path & Timing Architecture:**
  1. Reference pulse: 1024-sample Hann-windowed 800–4800 Hz linear chirp at conservative `-18 dBFS` (`0.125` linear), spaced across **5 pulses** (`0.20, 0.75, 1.30, 1.85, 2.40 s` inside a `3.05 s` window).
  2. Playback submission: `AudioTrack` (`USAGE_MEDIA`, `CONTENT_TYPE_MUSIC`, `ENCODING_PCM_FLOAT`, mono, `setPreferredDevice` pinned to active headset, `lowLatency=false` on BT A2DP to prevent HyperOS frameCount underrun collapse).
  3. Capture: `AudioRecord` (`UNPROCESSED` with fallback to `MIC`, `setPreferredDevice` pinned to `TYPE_BUILTIN_MIC` so Bluetooth never hijacks into HFP/SCO).
  4. Monotonic alignment: `System.nanoTime()` + `AudioTrack.getTimestamp` / `AudioRecord.getTimestamp(TIMEBASE_MONOTONIC)` where supported to separate TX/RX thread-startup skew from acoustic delay.
- **Detection & Statistical Integrity (`CrossCorrelationDelayEstimator`):**
  - Rejects silence (`RMS < 1e-4`), clipping (`abs(s) >= 0.99` on `>= 1%` / `>= 4` samples), low correlation (`< 0.25`), low peak-to-sidelobe ratio (`PSR < 1.60`), and multipath secondary-peak ambiguity (`secondPeak / mainPeak >= 0.85` outside `±32` samples).
  - 3-point parabolic interpolation for fractional-sample delay (`fractionalLagSamples`).
  - Multi-pulse robust statistics: `median`, std-dev `jitterMs`, `MAD`, `IQR`, Type-7 linear-interpolated `P95` gated by minimum valid trials (`< 3` → `UNVERIFIED`, `3..4` → `PRELIMINARY`, `>= 5` → `VERIFIED`), robust `CI95` half-width (`1.96 * 1.4826 * MAD / sqrt(n)`), and multi-pulse sample-clock drift PPM.
- **Deterministic JVM Tests ([HorusLoopbackP0Test.kt](../../android/HorusAudioCompanion/app/src/test/java/com/horus/audiocompanion/audio/anc/HorusLoopbackP0Test.kt)):** `5/5 PASS` (40/120/240 ms delays, fractional `+0.38` sample interpolation, multipath/clipping/silence/noise rejection, `MAD`/`IQR`/drift/P95 gating, identity & JSON codec).

### `P1` — Off-Thread Environment Band-Energy Analyzer — [HorusEnvironmentAnalyzer.kt](../../android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/audio/anc/HorusEnvironmentAnalyzer.kt)
- **Explicit DSP Spec:**
  - `FFT_SIZE = 1024`, `HOP_SIZE = 512` (`50%` overlap), Periodic Hann window `w[n] = 0.5 * (1 - cos(2πn/N))`.
  - One-sided power normalization: `P[k] = scale * (re[k]^2 + im[k]^2) / (N * sum(w^2))` (`scale = 1` at DC/Nyquist, `2` elsewhere); `dBFS = 10 * log10(max(P, 1e-12))` (full-scale sine verified at `-3.01 dBFS ±0.25 dB`).
  - Band boundaries (clamped strictly to Nyquist `sampleRateHz / 2`):
    - **Low:** `20 – 250 Hz`
    - **Mid (speech-band energy — NOT speech recognition):** `250 – 2000 Hz`
    - **High:** `2000 – min(8000 Hz, Nyquist)`
  - Asymmetric noise-floor tracker: `alphaDown = 0.15`, `alphaUp = 0.015` on digital `totalDbfs` (`absoluteSplStatus = "UNVERIFIED"`).
- **Real-Time Safety & Allocation Methodology:**
  - Code-level hot-path audit of `OffThreadEnvironmentAnalyzer.submitFromAudioThread(...)`: writes directly into preallocated lock-free `SpscFloatRingBuffer` (`FloatArray` + `AtomicLong` indices) with **zero `synchronized` blocks, zero FFT calls, zero disk I/O, and zero object/array allocations** on the producer path. Non-real-time daemon thread (`HorusEnvAnalyzerWorker`, `MIN_PRIORITY`) performs in-place radix-2 FFT on preallocated `fftRe`/`fftIm`/`cosTable`/`sinTable` arrays and publishes immutable `EnvironmentBandSnapshot` to `StateFlow`. Note: JVM unit tests verify functional/concurrency behavior rather than native ART heap profiling; allocation freedom on the hot path is established by direct code inspection of `submitFromAudioThread` and `SpscFloatRingBuffer.write`.
- **Deterministic JVM Tests ([HorusEnvironmentAnalyzerP1Test.kt](../../android/HorusAudioCompanion/app/src/test/java/com/horus/audiocompanion/audio/anc/HorusEnvironmentAnalyzerP1Test.kt)):** `4/4 PASS` (`-3.01 dBFS` calibration, Low/Mid/High/Quiet separation, 8 kHz Nyquist clamp + noise-floor burst rejection, off-thread handoff & idempotent teardown).

---

## 2. Measured Results (Live Device `qwwkus4tca9xvwj7`, `Redmi Buds 4 Lite` on BT A2DP)

### Negotiated Bluetooth Codec (Observed Directly from `dumpsys bluetooth_manager`)
- **Codec:** `SBC` (`mCodecType: 0`, `mCodecPriority: 1001`)
- **Negotiated Sample Rate:** **`44,100 Hz`** (`mSampleRate: 0x1(44100)`)
- **Bit Depth / Channel Mode:** `16-bit` (`0x1(16)`), `STEREO` (`0x2(STEREO)`)

### Controlled `44.1 kHz` vs `48 kHz` ABBA Experiment (BT A2DP Routed — `PID 16250`)

| Trial (Order) | Requested `AudioTrack` SR | Granted `AudioTrack` SR | AudioFlinger Mixer Thread & Rate | Negotiated BT Codec & SR | Resampling Stage Observed | Playback Track (`Id` / `FrmCnt` / `FrmRdy` / `Underruns`) | AudioFlinger Output Buffer Latency (NOT End-to-End) | Input Thread & Device (`Source` / `Sil`) | CPU Time / Wall Time | `A2DP_SPEAKER_TO_PHONE_MIC_ACOUSTIC_LOOPBACK_LATENCY` |
|---|---|---|---|---|---|---|---|---|---|---|
| **A1** (`44.1k`) | `44,100 Hz` | `44,100 Hz` | `AudioOut_66D` (`44,100 Hz`, HAL `448`, `0x80 AUDIO_DEVICE_OUT_BLUETOOTH_A2DP`) | `SBC` `44,100 Hz` 16-bit Stereo | **None** (`44.1k -> 44.1k` 1:1) | `6841` / `9900` / `7212` / **`0`** | `175.13 ms` | `AudioIn_866` (`44,100 Hz`), `0x80000004 (AUDIO_DEVICE_IN_BUILTIN_MIC)`, `Source=9 (UNPROCESSED)`, `Sil=n` | `744.8 ms` / `4524.4 ms` | **`UNMEASURED`** (`0/5` valid pulses, `corr=0.097`, `LOW_SNR_OR_NOISE_ONLY`; off-ear bench distance) |
| **B1** (`48.0k`) | `48,000 Hz` | `48,000 Hz` | `AudioOut_66D` (`44,100 Hz`, HAL `448`, `0x80 AUDIO_DEVICE_OUT_BLUETOOTH_A2DP`) | `SBC` `44,100 Hz` 16-bit Stereo | **Active in AudioFlinger** (`48.0k -> 44.1k`) | `6845` / `10802` / `10802` / **`0`** | `225.69 ms` | `AudioIn_86E` (`48,000 Hz`), `0x80000004 (AUDIO_DEVICE_IN_BUILTIN_MIC)`, `Source=9 (UNPROCESSED)`, `Sil=n` | `595.5 ms` / `3942.6 ms` | **`UNMEASURED`** (`0/5` valid pulses, `corr=0.079`, `LOW_SNR_OR_NOISE_ONLY`; off-ear bench distance) |
| **B2** (`48.0k`) | `48,000 Hz` | `48,000 Hz` | `AudioOut_66D` (`44,100 Hz`, `AUDIO_DEVICE_OUT_BLUETOOTH_A2DP`) | `SBC` `44,100 Hz` 16-bit Stereo | **Active in AudioFlinger** (`48.0k -> 44.1k`) | `xruns=0` (`grantedSr=48000`) | *(AudioFlinger sampled on A1/B1)* | `AUDIO_DEVICE_IN_BUILTIN_MIC` | `592.0 ms` / `3931.9 ms` | **`UNMEASURED`** (`0/5` valid pulses, `corr=0.088`, `LOW_SNR_OR_NOISE_ONLY`) |
| **A2** (`44.1k`) | `44,100 Hz` | `44,100 Hz` | `AudioOut_66D` (`44,100 Hz`, `AUDIO_DEVICE_OUT_BLUETOOTH_A2DP`) | `SBC` `44,100 Hz` 16-bit Stereo | **None** (`44.1k -> 44.1k` 1:1) | `xruns=0` (`grantedSr=44100`) | *(AudioFlinger sampled on A1/B1)* | `AUDIO_DEVICE_IN_BUILTIN_MIC` | `549.5 ms` / `3908.6 ms` | **`UNMEASURED`** (`0/5` valid pulses, `corr=0.082`, `LOW_SNR_OR_NOISE_ONLY`) |

> **Diagnostic Note (Route-Honesty Bug Caught & Fixed During Phase 3):** An initial pre-fix run (`PID 10041`) using `CONTENT_TYPE_SONIFICATION` without `setPreferredDevice` was silently routed by HyperOS to `AudioOut_D` (`0x2 AUDIO_DEVICE_OUT_SPEAKER`, `48000 Hz`) despite Redmi Buds 4 Lite being connected (`corr=0.73–0.76`, `5/5` pulses). Switching `HorusLatencyLabMeasurer` to `CONTENT_TYPE_MUSIC` + `setPreferredDevice` + deriving `actualRouteKind` strictly from `AudioTrack.routedDevice.type` fixed routing onto `AudioOut_66D` (`0x80 AUDIO_DEVICE_OUT_BLUETOOTH_A2DP`) and prevented false A2DP attribution.

### Live `P1` Off-Thread Environment Analyzer Captures (2.0 s Volatile RAM Phone Mic `48 kHz`)

| Capture | Input Device | FFT Frames Processed | Dropped Samples (Audio Thread) | Low (`20–250 Hz`) | Mid (`250–2000 Hz`) | High (`2000–8000 Hz`) | Total `dBFS` | Est. Noise Floor `dBFS` | Dominant Bin | Band-Energy Profile | Absolute SPL |
|---|---|---|---|---|---|---|---|---|---|---|---|
| Run 1 (`07:59:56`) | `23117RA68G (type=15 BUILTIN_MIC)` | `178` | **`0`** | `-51.84 dBFS` | `-34.97 dBFS` | `-32.76 dBFS` | `-30.62 dBFS` | `-41.38 dBFS` | `375.0 Hz` | `BROADBAND_BALANCED` | `UNVERIFIED` |
| Run 2 (`08:01:14`) | `23117RA68G (type=15 BUILTIN_MIC)` | `178` | **`0`** | `-53.03 dBFS` | `-62.12 dBFS` | `-76.87 dBFS` | `-52.50 dBFS` | `-58.34 dBFS` | `140.6 Hz` | `LOW_BAND_DOMINANT` | `UNVERIFIED` |
| Run 3 (`08:06:55`) | `23117RA68G (type=15 BUILTIN_MIC)` | `180` | **`0`** | `-65.67 dBFS` | `-62.97 dBFS` | `-77.13 dBFS` | `-60.98 dBFS` | `-66.48 dBFS` | `375.0 Hz` | `BROADBAND_BALANCED` | `UNVERIFIED` |

---

## 3. Production Sample-Rate Policy Decision (No Dummy Commit 2B)

- **Observation:** On `23117RA68G` + Redmi Buds 4 Lite (`SBC 44.1 kHz`), `44,100 Hz` avoids AudioFlinger resampling (`44.1k -> 44.1k`, `0` underruns, `175.13 ms` AudioFlinger buffer latency vs `225.69 ms` at `48 kHz`), while both rates achieved `0` underruns.
- **Decision:** **RETAIN existing production `48 kHz` configuration (`TransparencyMonitorEngine.kt` untouched; NO Commit 2B created)** because acoustic `A2DP_SPEAKER_TO_PHONE_MIC_ACOUSTIC_LOOPBACK_LATENCY` was `UNMEASURED` (`0/5` valid pulses) at off-ear bench distance, so end-to-end acoustic latency improvement and audio-quality parity remain unverified. Changing production defaults without verified acoustic loopback improvement would violate Phase 3 Section 5.

---

## 4. Unverified Items

1. **`A2DP_SPEAKER_TO_PHONE_MIC_ACOUSTIC_LOOPBACK_LATENCY` (Physical Acoustic Value on Redmi Buds 4 Lite):** `UNVERIFIED_REQUIRES_COUPLER` / `UNVERIFIED_INSUFFICIENT_ACOUSTIC_COUPLING_OFF_EAR` — conservative `-18 dBFS` chirp from tiny in-ear drivers at desk separation did not exceed the phone mic ambient floor (`corr = 0.08–0.10 < 0.25`); requires placing an earbud nozzle ~1–2 cm from the phone mic port or an acoustic coupler without raising gain.
2. **Absolute Acoustic Sound Pressure Level (`dB SPL`):** `UNVERIFIED` — all `P0` and `P1` measurements are digital `dBFS` only; uncalibrated phone microphone cannot establish physical `dB SPL`.
3. **Sub-Component Breakdown Inside Bluetooth Transport (SBC encode / RF link / earbud decode / DAC / air path):** `UNVERIFIED` — inseparable without external hardware RF/acoustic probe; AudioFlinger buffer latency (`175.13 ms` / `225.69 ms`) is strictly internal Android buffering, NOT end-to-end latency.
4. **True In-Ear Mic-to-Ear Latency & Hardware Coupler Attenuation:** `UNVERIFIED_REQUIRES_COUPLER`.
5. **Android Runtime (ART) Memory Allocation Profiling of `P1`:** `UNVERIFIED_ART_PROFILER` — producer hot-path zero-allocation is verified by static code audit + JVM `ThreadMXBean.getThreadAllocatedBytes()` test (`0 net bytes` in Phase 3.1 below), not an on-device ART profiler trace.

---

## 5. Phase 3.1 Measurement Closure (Close-Range OFF-EAR ABBA + P1 `8–20 kHz` & 0-Alloc Proof)

### 5.1 Pre-Capture Hardware, Volume & Negotiated BT Codec State (`qwwkus4tca9xvwj7`)
- **Physical Geometry (OFF-EAR):** Redmi Buds 4 Lite (`XX:XX:XX:XX:6B:DE`) **OFF-EAR** on desk, one earbud nozzle positioned ~1–2 cm directly facing the Redmi Note 13 Pro (`23117RA68G`) bottom microphone in a quiet room.
- **Manual BT `STREAM_MUSIC` Volume (`dumpsys audio`):** `Muted: false`, `Devices: bt_a2dp(80)`, `80 (bt_a2dp): 15` (`Min: 0`, `Max: 15`, fixed manual volume; no automatic gain or pulse amplitude increase).
- **Negotiated BT A2DP Codec (`dumpsys bluetooth_manager`):** `SBC` (`mCodecType: 0`), **`44,100 Hz`** (`mSampleRate: 0x1(44100)`), `16-bit`, `STEREO`; selectable capabilities `[SBC 44100]` only.
- **Probe Signal:** Unchanged conservative `-18 dBFS` (`0.125` linear) chirp (`1000–4000 Hz`, `18 ms`, 5 pulses/trial); raw PCM kept strictly in volatile RAM (zero files written, zero raw MACs logged).

### 5.2 Close-Range OFF-EAR ABBA Capture (`PID 18285`, `A2DP_SPEAKER_TO_PHONE_MIC_ACOUSTIC_LOOPBACK_LATENCY`)

| Trial (Order) | Req / Granted SR | Negotiated BT Codec & SR | AF Input Track (`Id` / `SR` / `Source` / `Sil` / `HAL Frm`) | Accepted / Rejected Pulses | Max `corr` | Rejection Reason | `xruns` | `cpuMs` / `wallMs` | `Median` / `P95` / `IQR` / `MAD` / `CI95` | Verdict |
|---|---|---|---|---|---|---|---|---|---|---|
| **A1_44100** | `44,100 / 44,100 Hz` | `SBC 44,100 Hz` | `6938` / `44100` / `9 (UNPROCESSED)` / `n` / `896` | `0 / 5` | `0.131` | `LOW_SNR_OR_NOISE_ONLY` | `0` | `2169.3 / 6082.3 ms` *(cold JIT)* | `null` (`p95Status=UNVERIFIED`) | **`UNMEASURED`** |
| **B1_48000** | `48,000 / 48,000 Hz` | `SBC 44,100 Hz` | `6942` / `48000` / `9 (UNPROCESSED)` / `n` / `960` | `0 / 5` | `0.076` | `LOW_SNR_OR_NOISE_ONLY` | `0` | `566.5 / 3929.0 ms` | `null` (`p95Status=UNVERIFIED`) | **`UNMEASURED`** |
| **B2_48000** | `48,000 / 48,000 Hz` | `SBC 44,100 Hz` | `6946` / `48000` / `9 (UNPROCESSED)` / `n` / `960` | `0 / 5` | `0.145` | `LOW_SNR_OR_NOISE_ONLY` | `0` | `583.9 / 3946.8 ms` | `null` (`p95Status=UNVERIFIED`) | **`UNMEASURED`** |
| **A2_44100** | `44,100 / 44,100 Hz` | `SBC 44,100 Hz` | `6950` / `44100` / `9 (UNPROCESSED)` / `n` / `896` | `0 / 5` | `0.120` | `LOW_SNR_OR_NOISE_ONLY` | `0` | `537.2 / 3920.9 ms` | `null` (`p95Status=UNVERIFIED`) | **`UNMEASURED`** |

- **Live `PHASE3_P1` Concurrent Room-Floor Check (`PID 18285`, `48,000 Hz`, `23117RA68G type=15`):** `frames=180`, **`dropped=0`**, `lowDb=-63.91 dBFS`, `midDb=-52.48 dBFS`, `highDb=-56.57 dBFS`, `totalDb=-50.68 dBFS`, `floorDb=-49.76 dBFS`, `domHz=1031.3 Hz`, `profile=BROADBAND_BALANCED`, `spl=UNVERIFIED`.
- **Honest Scientific Conclusion on `P0`:** Close-range positioning (`~1–2 cm`) increased peak normalized cross-correlation from `0.08–0.10` (desk distance) to `0.120–0.145`, but open-air unsealed radiation from the small Redmi Buds 4 Lite in-ear driver at conservative `-18 dBFS` remained below the `0.25` matched-filter acceptance threshold against the `-50.68 dBFS` unsealed `AUDIO_SOURCE_UNPROCESSED` mic floor. Per safety and statistical integrity rules, **gain/amplitude was NOT raised**, `0` clipping occurred, `0` XRuns occurred, and `A2DP_SPEAKER_TO_PHONE_MIC_ACOUSTIC_LOOPBACK_LATENCY` remains honestly **`UNMEASURED` (`NEEDS_HUMAN: sealed acoustic coupler / close-coupled fixture or higher-SNR external BT reference speaker`)**.

### 5.3 `P1` Hot-Path Allocation Proof & `8–20 kHz` Ultra-High Band Audit
- **`8–20 kHz` Ultra-High / Hiss Band Added (`HorusEnvironmentAnalyzer.kt`):**
  - Added `ULTRA_HIGH_MAX_HZ = 20_000.0`, `ultraHighBandDbfs: Float` on `EnvironmentBandSnapshot`, and `BandEnergyProfile.ULTRA_HIGH_BAND_DOMINANT` (`8000–20000 Hz`), clamped strictly to Nyquist `min(20_000 Hz, sampleRateHz / 2)`.
  - Verified by `HorusEnvironmentAnalyzerP1Test.ultraHighBand_8to20kHz_detects12kHzToneAndClampsCleanlyAtLowNyquist` (`12,000 Hz` bin-256 sine at `48 kHz` -> `ULTRA_HIGH_BAND_DOMINANT`, `> +15 dB` above Low/Mid/High, `absoluteSplStatus="UNVERIFIED"`; at `8 kHz` SR / `4 kHz` Nyquist -> `FLOOR_DBFS` with zero OOB error).
- **Hot-Path Allocation Proof (`OffThreadEnvironmentAnalyzer.submitFromAudioThread`):**
  - **Static Call-Graph Audit:** `running.get()` (`AtomicBoolean`) -> `coerceIn` (`Int`) -> `SpscFloatRingBuffer.write()` (preallocated `FloatArray` + `AtomicLong.lazySet`) -> `droppedSamples.addAndGet()` (`AtomicLong`) -> `ring.availableToRead()` (`AtomicLong`) -> `LockSupport.unpark(wt)`. Zero FFT, zero `synchronized`/blocking locks, zero disk I/O, zero object allocations.
  - **Deterministic JVM `ThreadMXBean` Proof (`HorusEnvironmentAnalyzerP1Test.hotPathSubmitFromAudioThread_allocatesZeroBytesOnWarmedJvmThread`):** Using `com.sun.management.ThreadMXBean.getThreadAllocatedBytes(tid)` after 2,000-call JIT warmup and 500-call reflection accessor warmup (subtracting exact constant empty-pair harness overhead `48 bytes`), measured **`0 net bytes`** over `2,000` invocations AND **`0 net bytes`** over `10,000` invocations (**PASS**). On-device ART profiler trace remains `UNVERIFIED_ART_PROFILER`.

### 5.4 Final `44.1 kHz` vs `48 kHz` Assessment
- **Decision:** **RETAIN production `48 kHz`** (`TransparencyMonitorEngine.kt` untouched; no production sample-rate change).
- **Rationale:** Although AudioFlinger confirms `44,100 Hz` matches the negotiated `SBC 44,100 Hz` A2DP mixer 1:1 with `0` underruns, physical `A2DP_SPEAKER_TO_PHONE_MIC_ACOUSTIC_LOOPBACK_LATENCY` remains `UNMEASURED` (`0/5` accepted pulses in both `44.1 kHz` and `48 kHz` ABBA trials), so no statistically validated acoustic latency improvement exists to justify altering production defaults.

### 5.5 Phase 3.1 Verification Summary
- **Targeted `P0` + `P1` Tests:** `11/11 PASS` (`HorusLoopbackP0Test`: `5/5`, `HorusEnvironmentAnalyzerP1Test`: `6/6`).
- **Full Android Gradle Suite (`--no-daemon --max-workers=1`, in-process):** `:earbuds-core:test` (`4/4`) + `:app:testDebugUnitTest` (`250/250`, `60` suites) = **`254/254 PASS`**, `:app:assembleDebug` **BUILD SUCCESSFUL**.
- **Read-Only Rust Workspace (`cargo test --workspace`):** **`53/53 PASS`** (`horus-core`: `11/11`, `horus-dsp`: `42/42`).
