# HORUS Known Limitations

1. **Android System-Wide Third-Party App Processing:** Standard third-party Android apps cannot arbitrarily DSP-process external apps (Spotify, YouTube, browsers, games) unless those apps broadcast `OPEN_AUDIO_EFFECT_CONTROL_SESSION` or the device ROM honors experimental `sessionId = 0` effects (`HorusBoostPoc` on physical device required to verify).
2. **Active Noise Cancellation (ANC) Over Phone Microphone:** Physically infeasible due to Bluetooth A2DP/HFP latency (100–250+ ms vs < 1 ms acoustic phase requirement). `TransparencyMonitorEngine` is strictly labeled `EXPERIMENTAL` and `micToEarLatencyVerified = false`.
3. **Redmi Buds 4 Lite Case Battery & Native Buzzer:** Passive BLE `0xFE2C` reports `Case = 0x7F` (`Unavailable`) and `gatt_dump.txt` shows no `0x180F` Battery Service. No undocumented GATT writes or vendor buzzer commands are used.
4. **Media3 FFmpeg / `libass` Native Extensions:** Not bundled in current APK (requires NDK/LGPL dynamic build); platform `MediaCodec` + bounded Kotlin SRT/VTT/ASS parser are active.
5. **Physical Android Device Validation (`adb`):** Blocked locally (no `adb` binary or Android phone attached to this PC).
