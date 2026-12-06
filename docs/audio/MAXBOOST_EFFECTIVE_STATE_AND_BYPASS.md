# MaxBoost Effective State & Bypass Semantics

## Fixed V7 Signal-Chain Bug
- **Root Cause:** `HorusMusicPlayer` previously passed `bypass = abCompareOriginal || activeProfile.isBypass` into `SoftwarePcmProcessor.processStereoInterleavedRange(...)`, bypassing **MaxBoost** (`digitalGainDb`) and the safety limiter whenever `SoundProfile.ORIGINAL` or `abCompareOriginal` was active.
- **V7 Repair:** `SoftwarePcmProcessor` now separates:
  - `eqBypass`: skips 10-band EQ only (preserves `digitalGainDb` + `-1.0 dBFS` sample-peak limiter).
  - `bypass` (`fullChainDryBypass`): full dry identity bypass (disables EQ, MaxBoost, and limiter).
  - `safetyLimiterEnabled`: independent sample-peak ceiling guard.
- **Configured vs Effective UI:** `QuickBoostScreen` displays configured slider percentage (`0..100%`) alongside actual effective gain (`+0.0 dB` when switch is OFF vs `+X.X dB` when active).
- **Audio Clock:** `HorusMusicPlayer` computes rendered `positionMs` from `AudioTrack.playbackHeadPosition` with 32-bit unsigned wraparound handling and seek offset reset (`clockBaseMs`).
