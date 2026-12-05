# HORUS V4/V5 Architecture Decision Records (Find My Buds, Transparency, On-Device AI, Video)

## 1. Find My Buds (`AcousticLocatorEngine`)
- **Problem:** Prior implementation constructed `AudioTrack` outside `try/finally`, lacked a serialized state machine, could not interrupt `WRITE_BLOCKING` during `stop()`, and treated synchronous `routedDevice == null` permissively.
- **Decision:** Introduce `LocatorStateMachine` (`IDLE`, `CHECKING_ROUTE`, `REQUESTING_FOCUS`, `STARTING`, `PLAYING`, `STOPPING`, `COMPLETED`, `BLOCKED`, `ERROR`), `lifecycleLock`, `OnRoutingChangedListener` + bounded timeout (`ROUTE_UNVERIFIED` block if not routed to Bluetooth in `PLAY_THROUGH_EARBUDS` mode), immediate `pause()/flush()/stop()` on `activeTrack`, and 4 explicit modes (`PLAY_THROUGH_EARBUDS`, `OFFICIAL_DEVICE_BEEP` defaulting to `UNAVAILABLE`, `LAST_SEEN_RADAR`, `PHONE_ALERT`).

## 2. Experimental Transparency Monitor (`TransparencyMonitorEngine`)
- **Truthfulness Constraint:** Phone microphone-to-headset monitoring is NOT hardware earbud ANC.
- **Decision:** Implement opt-in `TransparencyMonitorEngine` starting OFF, gated by in-context `RECORD_AUDIO` permission and headset output verification, using a bounded lock-free `SpscFloatRingBuffer`, 120 Hz `OnePoleHighPassFilter`, soft `-0.95f` ceiling, and live `median / p95 / p99` round-trip latency classification (`LOW_LATENCY_VERIFIED` <= 45ms, `HIGH_LATENCY` > 45ms).

## 3. Modular On-Device AI (`HorusAudioIntelligence`)
- **Decision:** Define `HorusAudioIntelligence` with `DeterministicRuleAudioIntelligence` as an offline, zero-dependency fallback running off the audio thread, returning `UNKNOWN` when confidence < 0.70f and never auto-enabling loud gain.

## 4. MX-Style Video Player (`media/video/`)
- **Decision:** Separate `HorusVideoPlayerScreen` + `HorusVideoModels` using SAF URI access (no `MANAGE_EXTERNAL_STORAGE`), MX-style seek/brightness/volume/double-tap gestures, playback speed control, and external SRT/VTT subtitle parsing (`SrtVttSubtitleParser`), isolated from `HorusMusicPlayer`'s `AudioTrack`.
