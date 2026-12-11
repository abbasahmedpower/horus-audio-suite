# HORUS Audio Suite `v9.0.0` — GitHub Release Notes

**Owner:** Eng. Abbas AboAlatta — CyberHorus Tech  
**Product Promise:** *"The strongest possible volume boost on THIS device, with full honesty, plus earbuds identification/control and a capable media player."*

---

## Highlights (Hardware-Verified on Xiaomi Redmi Note 13 Pro — Android 16 / HyperOS 3)

### 1. Measured Multi-Tier Volume Boost & Audio Integrity
- **Tier 1 (HORUS Owned PCM DSP — `0..+64 dB`):** Exact linear gain verified on ARM64 hardware (`0.00 / +3.00 / +6.00 / +12.00 dB`, `0.00 dB` error) protected by the **ITU-R BS.1770-5 `-1.0 dBTP` TruePeakLimiter** (`-1.50 dBTP` under `fs/4 @ 45°` ISP stress, `0` hard clips).
- **Tier T-A (Probe-Gated Session-0 External Boost — `0..+12 dB` safe default):** Fixed Android `Visualizer` `SCALING_MODE_NORMALIZED` blindness (`SCALING_MODE_AS_PLAYED + MEASUREMENT_MODE_PEAK_RMS`) and `DEEP_BUFFER` (`AudioOut_15`) probe routing. Live `dumpsys media.audio_flinger` + `Visualizer` RMS proved `LoudnessEnhancer(0)` (`Effect ID 9619`, `Enabled=y`) attaches to `AudioOut_15` alongside `MiSound`/`Dolby DAP` and boosts external apps on that mixer (e.g., YouTube `session 8449`) by **`+3.42 dB @ +6 dB`** and **`+7.27 dB @ +12 dB`**.
- **Layered Fallbacks & Safety:** Spoof-validated Tier T-C broadcasts (`ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION`), optional opt-in non-root Shizuku discovery (Tier T-B), optional experimental `AudioPlaybackCapture` (Tier T-D), hearing-safety warnings at `20 / 36 / 48 dB`, and instant safety release on route switch or headset disconnect.
- **Honesty Policy:** Android cannot boost every external app (DRM/offload/direct-output apps remain honestly labelled); iOS cannot boost other apps at all; macOS requires a signed CoreAudio virtual driver.

### 2. Read-Only Bluetooth Earbuds Intelligence
- Verified identity & read-only capabilities for **Xiaomi Redmi Buds 4 Lite (`M2231E1`, Fast Pair `0x08C750`, SDP `0x02B0:0x042C`, A2DP SBC-only)**.
- Strict provenance tags (`Fast Pair 0xFE2C`, `GATT 0x180F`, `Android Audio/BT API`, `UNKNOWN`) — never fabricates case battery, charge cycles, or unsupported codecs.

### 3. Capable Local Music & Video Player
- **Music Library:** Verified live on `2,595` MediaStore tracks (`506` `duration=NULL` MP3s recovered) + `2,421` videos, off-main-thread `200 ms` debounced Arabic/English search (`أحمد==احمد`, `مدرسة==مدرسه`, `كِتَاب==كتاب`), and 4 explicit empty states.
- **Video Player:** Media3 ExoPlayer `1.5.1` with `HW`/`HW+`/`SW` `MediaCodecSelector` + fallback, SRT/ASS/VTT Arabic RTL subtitles, `0.25–4.0x` playback speeds, Bluetooth A/V sync offset (`-500..+500 ms`), MX-style gestures, PiP, resume, and Tier-1 `-1.0 dBTP` DSP. Verified on `9/12` real user video files (`MP4/AVC`, `MP4/HEVC`, `MPG/MPEG-2`, `MPEG-TS`; `3/12` non-standard `.mp4` wrappers surface visible error banners).

### 4. Frozen 4-Tab Design System & Lab Scope Control
- Clean 4-tab layout (`Boost | Earbuds | Library | Lab & Settings`), animated `HorusSwitch`, WCAG AA `>= 4.5:1` Light/Dark tokens, full EN/AR RTL parity, adaptive phone/foldable/tablet layouts, and Glance home widget.
- Experimental Virtual ANC & Latency Lab stay strictly under **Lab & Settings -> Audio Lab** with zero fabricated latencies (`DEGRADED_SINGLE_MIC_ONLY` and `UNMEASURED` verified live).

---

## Release Artifacts & Checksums
See `dist/9.0.0/SHA256SUMS.txt` and `docs/INSTALL_UNINSTALL.md`.
- Android Debug APK + Unsigned Release APK & AAB (`R8` + `lintVitalRelease`; release signing requires user keystore — never bundled).
- Linux `.deb`, `.rpm`, and `.tar.gz` (`nFPM v2.37.1`, `PACKAGED_NOT_INSTALL_TESTED`).
- Windows Portable `.zip` (WiX v7 `.msi` build requires interactive user EULA acceptance `wix eula accept wix7`).
