# HORUS Legacy Reuse & Provenance Matrix

| Component / Idea | Source Reference | Licence / Status | Reuse Decision | Rationale |
|---|---|---|---|---|
| Floating translucent QuickPanel card | `revese engineering` (Coocent) | Proprietary third-party APK | `CLEAN_ROOM_REIMPLEMENT` | Reimplemented independently in Kotlin/Compose (`QuickPanelActivity.kt`); zero Coocent code/assets/ads copied. |
| Video gestures, lock & SRT/VTT/ASS subtitles | `player` | Proprietary / legacy APK | `CLEAN_ROOM_REIMPLEMENT` | Reimplemented on AndroidX Media3 (`Apache-2.0`) in Kotlin; zero ripped `.so` libraries. |
| M3U/M3U8 playlist parsing & Live categories | `iptv` | Proprietary third-party APK | `CLEAN_ROOM_REIMPLEMENT` | Clean-room `HorusIptvParser.kt` with zero default/pirate playlists. |
| Music library indexing & playlists | `music player` | Proprietary / legacy APK | `CLEAN_ROOM_REIMPLEMENT` | MediaStore + SAF + `HorusPlaybackService` (`Media3`). |
| Existing HORUS DSP, Fast Pair, BLE & Desktop Lab | `buds-ble-lab` | Project-owned | `KEEP` / `ADAPT` | Proven core preserved; upgraded gain policy, callbacks, and engineering lab modules. |
| Engineering Lab prototype snippets | `engineering_lab_prototypes/` | User-supplied prototypes | `ADAPT` (after audit) | Kept quarantined; validated production versions implemented in `src/buds_lab/engineering_lab/`. |
