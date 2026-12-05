# HORUS MaxBoost Signal Chain

## Unified Android Audio Graph (Single-Pass, No Double-Gain)

```
MediaExtractor -> MediaCodec (16-bit/float PCM)
   │
   ▼
SoftwarePcmProcessor (Lock-free @Volatile FilterSnapshot)
   ├── 1. 10-band Parametric/Graphic Biquad EQ (HorusDspPreset or Custom)
   ├── 2. Safe EQ Headroom Preamp (HorusDspMath.computeEqSafePreampDb, 1.0 dB margin)
   ├── 3. MaxBoost Digital Gain (MaxBoostMath.sliderPercentToGainDb: 0..100% -> 0.0..+12.0 dB)
   ├── 4. AudioFocus Duck Trim (0.35x on AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK, else 1.0x)
   └── 5. Soft Limiter (-1.0 dBFS ceiling, NaN/Inf sanitization)
   │
   ▼
AudioTrack (USAGE_MEDIA, CONTENT_TYPE_MUSIC, ENCODING_PCM_FLOAT)
```

## Key Invariants

- **Single Limiter Stage:** EQ and MaxBoost gain combine inside `SoftwarePcmProcessor.updateFilters(bands, preampDb, digitalGainDb)` so audio never passes through two cascaded limiters or double-boosted gain stages.
- **Bounded Output:** `MaxBoostMath.sliderPercentToGainDb(percent)` clamps `percent` to `[0, 100]` and outputs `[0.0f, 12.0f]` dB.
- **Hardware Volume Separation:** System media volume (`AudioManager.STREAM_MUSIC`) is controlled independently via `MaxBoostController.setSystemSoundPercent`, synchronized bidirectionally with `android.media.VOLUME_CHANGED_ACTION`.
