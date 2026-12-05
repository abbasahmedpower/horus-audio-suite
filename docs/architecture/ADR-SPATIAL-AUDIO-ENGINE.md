# ADR-SPATIAL-AUDIO-ENGINE: HORUS AETHER & Platform Boundaries

- **Decision:** Implement `HORUS AETHER` (`src/buds_lab/audio/aether_spatial.py`) as an explicitly HORUS-branded stereo-to-binaural processor (generic ITD/ILD crossfeed + rules-fallback `LocalSceneClassifier` with hysteresis), completely separate from platform `Spatializer` (`HorusSpatializerInspector.kt`) and Windows Spatial Sound / Dolby Access detection (`inspect_windows_spatial_sound()`).
- **Consequences:** Never conflates generic HRTF approximation with Dolby Atmos; never claims system-wide Windows APO or global Android EQ without signed/verified OS integration.
