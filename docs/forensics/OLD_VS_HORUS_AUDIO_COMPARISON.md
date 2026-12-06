# Old Volume Booster vs HORUS — Clean-Room Forensic Comparison

- **Reference Archive:** `revese_engineering.zip` (`AndroidManifest.xml` = 32,881 bytes, 5,095 entries; inspected solely for behavioral/API study, zero decompiled code or assets copied).
- **Observed Reference APIs:** `AudioManager.STREAM_MUSIC`, session-bound `LoudnessEnhancer`, deprecated session-`0` `Equalizer`, overlay controls, and app-specific broadcast receivers.
- **Why HORUS Does Not Copy Session-0 Global Hacks:** Session-0 output-mix effects are deprecated on modern Android and fail silently on many OEMs (Xiaomi HyperOS, Samsung OneUI).
- **HORUS Clean-Room Advantage:** Lock-free `SoftwarePcmProcessor` with 10-band biquads + safe EQ headroom preamp + MaxBoost `digitalGainDb` + sample-peak envelope limiter (`-1.0 dBFS`), plus honest `STREAM_MUSIC` volume sync and `AudioSessionCoordinator`.

# Legacy Media Player Audit (`player.zip`)

- **Reference Archive:** `d:\projects and VS\New folder\player.zip` (`AndroidManifest.xml` = 272,500 bytes, 18,064 entries; inspected solely for feature/UX benchmarking, zero decompiled code copied).
- **Capabilities Compared:** Inclusive `MediaStore.Audio` categories (`ALL_AUDIO`, `MUSIC`, `PODCASTS`, `AUDIOBOOKS`, `RECORDINGS`) + `MediaStore.Video` (`READ_MEDIA_VIDEO`, `READ_MEDIA_VISUAL_USER_SELECTED`) + SAF fallback + MX-style seek/brightness/volume/double-tap gestures + bounded `SRT/VTT` subtitle parser + `AudioSessionCoordinator` unification.
- **Note on Media3/ExoPlayer:** Offline build environment lacks cached `androidx.media3` artifacts; `HorusVideoPlayerScreen` uses Android `MediaPlayer` + `SurfaceView` isolated behind `AudioSessionCoordinator` until online/CI runner enables Media3 `ExoPlayer` migration.
