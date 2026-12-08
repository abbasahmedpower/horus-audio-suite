# HORUS UI/UX Reference Audit (Google Stitch)

Source inspected: `D:\projects and VS\New folder\stitch_horus_audio_super_app_system(4)\stitch_horus_audio_super_app_system`

## Inventory
- **Design System Spec:** `horus_audio_design_system.md` (198 lines)
- **Screen Exports (26 directories):** Dark & Light bilingual AR/EN specs covering `home`, `earbuds`, `music_player`, `video_library_mx_file_browser`, `video_player_mx_style`, `iptv_player_smarters_style`, `sound_eq_maxboost`, `ble_scan_diagnostics_advanced`, `onboarding_permissions`, `settings_about`, `splash_app_icon`, `states_dialogs_switch_spec`, `horus_widgets_pack`, `foldable_cover_screen_344_882`, `home_media_foldable_unfolded_884_1104`, `home_android_tablet_800_1280`, `media_ipad_split_view_1180_820`, `desktop_app_1440_900`, and `horus_audio_pro_app_icon`.

## Extracted Core Tokens
- **Dark Surface Hierarchy (no pure `#000000`):** `background #0F1117` → `surface #171A23` → `surface-elevated #1F2330`, `primary (Horus Gold) #E0B94A`, `secondary (Teal-Cyan) #5CD6E6`, `on-surface #E8EAF0`.
- **Light Surface Hierarchy (no pure `#FFFFFF`):** `background #F7F5F0` → `surface #FCFBF8` → `surface-elevated #F0EDE5`, `primary #9A7B16`, `secondary #0C7A8A`, `on-surface #1D2029`.
- **Typography:** IBM Plex Sans Arabic (AR RTL, +10% line-height) + Inter (`tabular-nums` for dB, battery %, Hz, timestamps).
- **Runtime Policy:** Tokens implemented directly in Jetpack Compose (`HorusDesignTokens.kt` / `QuickPanelActivity.kt`); zero runtime dependency on Stitch, Canva, or Figma.
