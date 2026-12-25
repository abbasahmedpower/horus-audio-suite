# HORUS Control Inventory & Forensics (`controls_bass_haptic`)

- **Repository:** `main` @ `c630f747e087baeb5932c641d57300b39dabeae8`
- **Resources:** `C: 6.23 GB | D: 14.99 GB | F: 2.40 GB | RAM_FREE_MB=1922.4 | FREE_COMMIT_MB=2347.7`
- **Manifest `VIBRATE` Check:** `Select-String "VIBRATE" AndroidManifest.xml` -> 0 matches (`UNAVAILABLE_PERMISSION_NOT_DECLARED` enforced honestly).
- **Live `PID 4709` Root Cause:** `HorusSessionBrain.updateGenesisMasteringConfig` and `syncExtremeBoostIndex` forwarded stale `enabled=false` when `boostIndex > 0` or profile/bass was tapped after a disconnect reset. Fixed via `HorusControlCoordinator` coherent reduction (`masterBoostEnabled = idx > 0` / profile/bass activation).
- **Control Inventory Covered:** Processing Profiles (`GENESIS_DP`, `DIRECT_LE`, `CLEAN_STUDIO`), Route Profiles (`DEAD_EARBUD_RESCUE`, `EARBUDS_HEADPHONES`, `SUBWOOFER_PA_DJ`, `PHONE_SPEAKER`), Exposure (`PERSONAL`, `EXTERNAL_SPEAKER_PA` + Chinese Subwoofer pinning), 7 AI Enhancement modes, BT Codec Hub (`Auto Best`, `LDAC`, `aptX Lossless`, `AAC`, `SBC` + Open BT Settings), 10-band EQ + AutoEQ + Reset Flat, Preamp + Reset Preamp, Pro Bass (`Deep Sub`, `Punchy Kick`, `Clean Warm`, Strength, Reset Bass, Smart Bass Limiter), and Haptic Bass Sync (`Off`, `Soft`, `Club`, `Max`).
