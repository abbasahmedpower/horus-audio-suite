# Third-Party Licenses & Provenance (`HORUS Audio`)

All code in HORUS Audio is original or uses permissive/LGPL open-source dependencies listed below. Zero code, assets, strings, or identifiers from decompiled proprietary apps (`MX Player Pro`, `Coocent Volume Booster Pro`) are included.

| Component | License | Usage in HORUS |
|---|---|---|
| AndroidX Media3 (`media3-exoplayer`, `media3-ui`, `media3-session` 1.5.1) | Apache-2.0 | Unified Music & Video playback, `BaseAudioProcessor`, A/V sync |
| Jetpack Compose, Material3, Glance, Lifecycle, Core-KTX | Apache-2.0 | Android UI, adaptive widgets, lifecycle |
| Dagger Hilt (`2.54`) & Kotlin Coroutines | Apache-2.0 | Dependency injection & structured concurrency |
| AndroidX DataStore & WorkManager | Apache-2.0 | Persisted preferences & background widget updates |
| Python `bleak` (`3.1.0`) | MIT | Passive BLE `0xFE2C` observation on desktop |
| Python `Pillow` (`12.3.0`) | HPND / MIT-CMU | Build-time branding icon generation |
| *Optional Future Native Extensions (Not bundled in current APK)* | | |
| Media3 FFmpeg Decoder Extension | LGPL-2.1+ | Planned for SW fallback on AC3/E-AC3/DTS/TrueHD when NDK build is added |
| `libass` / `fribidi` / `freetype` | ISC / LGPL / FTL | Planned for full native ASS/SSA styling when NDK build is added |
