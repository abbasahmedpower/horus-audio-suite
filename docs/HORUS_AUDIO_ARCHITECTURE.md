# HORUS Audio Architecture

## Unified Signal Chain & Session Ownership

1. **HORUS-Owned Playback (Music & Video):**
   - Media3 `ExoPlayer` -> `HorusMedia3AudioProcessor` (`SoftwarePcmProcessor`: NaN/Inf guard -> Headroom Preamp -> 10-band Biquad EQ -> MaxBoost Gain (`0..+12 dB`) -> Sample-Peak Envelope Limiter (`-1.0 dBFS`)) -> `DefaultAudioSink`.
   - Independent `eqBypass` vs `fullDryBypass`: `SoundProfile.ORIGINAL` bypasses EQ only, preserving MaxBoost and the safety limiter.
2. **Third-Party Session Boost (`audio/boost/`):**
   - `HorusVolumeBoostEngine` + `HorusAudioSessionRegistry` + `AndroidLoudnessEnhancerFactory` (normal priority `0`, never `Integer.MAX_VALUE`, 0 re-creations on slider drag, single-release cleanup).
   - Explicitly skips `com.horus.audiocompanion` sessions so native `LoudnessEnhancer` is never stacked on top of `HorusMedia3AudioProcessor`.
3. **System Media Volume (`HorusSystemVolumeController`):**
   - Separate `AudioManager.STREAM_MUSIC` discrete step synchronization with 120ms debounce to prevent feedback loops.
4. **Cross-Stream Coordination (`AudioSessionCoordinator`):**
   - Enforces exclusive active stream ownership across `HORUS_MUSIC`, `HORUS_VIDEO`, `FIND_MY_BUDS`, `TRANSPARENCY_MONITOR`, and `TEST_TONE`.
