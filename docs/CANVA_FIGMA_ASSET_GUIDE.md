# HORUS Audio Suite — Original Visual Identity & Canva / Figma Asset Recreation Spec

**Product:** HORUS Audio Suite (`CyberHorus Tech` — Eng. Abbas AboAlatta)  
**Design Baseline:** Clean-room original visual system aligned with HORUS Stitch Design System (`horus_audio_design_system.md`)  
**Policy:** 100% original geometry and typography. Never import, trace, or copy third-party icons, launcher assets, or proprietary artwork.

---

## 1. Color Palette (Dark-First & Light Themes)

> **Rule:** Never use pure `#000000` or pure `#FFFFFF` on large surfaces. Use three tonal surface steps (`background -> surface -> surface-elevated`). Reserve **Horus Gold** for primary actions and **Cyber Cyan** strictly for live telemetry, waveforms, and active audio links.

| Token | Dark Theme (Default) | Light Theme | Usage |
| :--- | :--- | :--- | :--- |
| `background` | `#0F1117` | `#F7F5F0` | App canvas / window base |
| `surface` | `#171A23` | `#FCFBF8` | Primary cards, bottom nav pill, dialogs |
| `surface-elevated` | `#1F2330` | `#F0EDE5` | Nested chips, telemetry tiles, quick-boost card |
| `on-surface` | `#E8EAF0` | `#1D2029` | Primary headings & body copy |
| `on-surface-variant` | `#A3A8B8` | `#5C6070` | Secondary labels, captions, units |
| `hairline` | `#2A2F40` | `#E3DFD3` | 1px subtle dividers / card strokes |
| `switch-track-off` | `#666E88` | `#767B8C` | Inactive toggle tracks |
| `primary` (**Horus Gold**) | `#E0B94A` | `#9A7B16` | Primary CTA, active boost slider fill, emblem focal highlight |
| `primary-text` | `#E0B94A` | `#7A5F0B` | Gold text links & badges (WCAG AA compliant) |
| `on-primary` | `#1A1400` | `#151515` | Text/icons placed inside gold CTA buttons |
| `secondary` (**Cyber Cyan**) | `#5CD6E6` | `#0C7A8A` | EQ curve stroke, waveform spectrum, BLE active link |
| `on-secondary` | `#062026` | `#FFFFFF` | Foreground on cyan pill badges |
| `success` | `#34C79A` | `#147555` | Connected headset, limiter nominal, passing test |
| `warning` | `#F2B04C` | `#8C5A08` | High gain (`> +18 dB`), low battery (`<= 15%`), limiter engaged |
| `error` | `#F0706F` | `#BA3532` | Hard clip warning, OEM block notice, BLE fault |

---

## 2. Typography Hierarchy

| Role | English Font (Primary / Alt) | Arabic Font (RTL) | Size / Line-Height | Weight | Tracking / Feature |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `display-lg` | `Manrope` (Stitch alt: `Inter`) | `IBM Plex Sans Arabic` | `36 px / 48 px` (Mobile `30 / 40`) | `600 SemiBold` | `-0.5 px` |
| `headline-md` | `Manrope` | `IBM Plex Sans Arabic` | `28 px / 38 px` | `600 SemiBold` | `-0.2 px` |
| `title-md` | `Instrument Sans` | `IBM Plex Sans Arabic` | `20 px / 30 px` | `500 Medium` | `0 px` |
| `body-md` | `Instrument Sans` | `IBM Plex Sans Arabic` | `16 px / 26 px` | `400 Regular` | `0 px` |
| `label-md` | `Instrument Sans` | `IBM Plex Sans Arabic` | `13 px / 20 px` | `500 Medium` | `+0.1 px` |
| `caption-sm` | `Instrument Sans` | `IBM Plex Sans Arabic` | `12 px / 18 px` | `400 Regular` | `+0.2 px` |
| `telemetry-display` | `Red Hat Mono` (`tabular-nums`) | `Red Hat Mono` (`tabular-nums`) | `32 px / 38 px` | `600 SemiBold` | `-0.5 px`, `tnum` |
| `telemetry-md` | `Red Hat Mono` (`tabular-nums`) | `Red Hat Mono` (`tabular-nums`) | `16 px / 22 px` | `500 Medium` | `0 px`, `tnum` |
| `telemetry-sm` | `Red Hat Mono` (`tabular-nums`) | `Red Hat Mono` (`tabular-nums`) | `12 px / 16 px` | `500 Medium` | `+0.1 px`, `tnum` |

> **Canva/Figma Tip:** Always lock `tabular-nums` (`tnum`) on dB, Hz, %, and millisecond readouts so numbers never jitter horizontally during live metering. Keep the EQ frequency axis (`20 Hz -> 20 kHz`) Left-to-Right even in Arabic RTL layouts.

---

## 3. Shape, Grid & Spacing Tokens

- **Grid:** Strict `4 dp / 4 px` baseline grid; minimum interactive touch target `48 × 48 dp`.
- **Corner Radii (Zero Sharp Corners):**
  - Chip / small badge: `12 dp`
  - Primary button: `16 dp`
  - Tile / quick widget card: `20 dp`
  - Album / media art: `24 dp`
  - Hero dashboard card: `28 dp`
  - Bottom sheet / modal: `32 dp`
  - Floating Quick-Access Pill & sliders: `999 dp` (full pill)
- **Shadow (Dark Mode overlays/floating pill):** `0 12px 32px -8px rgba(15, 17, 23, 0.28)`  
- **Shadow (Light Mode overlays/floating pill):** `0 8px 24px -6px rgba(29, 32, 41, 0.08)`

---

## 4. Exact Asset Dimensions & SVG Geometry Recipes (Create From Scratch in Canva / Figma)

### 4.1 HORUS App Emblem & Android Adaptive Icon

| Export Target | Canvas Size | Safe Zone | Export Format | Target Path in Repo |
| :--- | :--- | :--- | :--- | :--- |
| Master Vector Source | `1024 × 1024 px` | Center `680 × 680 px` | `.svg` + `.png` | `docs/assets/` (master) |
| Android Adaptive Foreground | `432 × 432 px` (`108 × 108 dp @ xxxhdpi`) | Center `264 × 264 px` (`66 dp` circle) | VectorDrawable `.xml` / `.png` | `android/HorusAudioCompanion/app/src/main/res/drawable/` |
| Android Adaptive Background | `432 × 432 px` | Full bleed | Solid/radial XML `#0F1117` -> `#1F2330` | `res/drawable/ic_launcher_background.xml` |
| Play Store Hi-Res Icon | `512 × 512 px` | Full squircle (`112 px` radius) | `.png` (32-bit, no transparency) | Release bundle |
| Windows `.ico` / Linux Desktop | `256, 128, 64, 48, 32, 16 px` | 10% padding | `.ico` + `.png` | `packaging/` & `desktop/` |

**Original SVG Geometry Recipe (Figma / Canva):**
1. **Background Plate:** Rounded squircle (`1024 × 1024`, radius `224 px`), fill `#0F1117`, subtle centered radial glow `#E0B94A` at `14%` opacity (`radius 380 px`), inner `2 px` hairline stroke `#2A2F40`.
2. **Outer Acoustic Ring (Falcon Eye Geometry):** Two symmetric open arcs (`stroke 28 px`, `stroke-linecap: round`) in `#E0B94A` forming a stylized geometric Eye of Horus silhouette inscribed inside a `540 px` circle.
3. **Inner Audio Waveform Core:** 5 vertical rounded capsule bars centered inside the eye (`width 28 px`, `gap 24 px`, heights `110 / 210 / 290 / 210 / 110 px`, corner radius `14 px`) in `#5CD6E6` (Cyber Cyan), representing real-time DSP PCM processing.
4. **Eye Accent Tail:** One minimal angled geometric wing-tail below the lower arc (`stroke 24 px`, rounded join) in `#E0B94A` at `85%` opacity.

---

### 4.2 Quick-Boost Floating Pill & Widget Graphic

| Asset | Dimensions | Radius | Structure |
| :--- | :--- | :--- | :--- |
| **Floating Quick-Access Pill (Collapsed)** | `148 × 48 dp` (`444 × 144 px @3x`) | `999 dp` | `#171A23` at `92%` alpha, `1 dp` `#2A2F40` stroke; left `24 dp` mini HORUS gold waveform icon, center `+12 dB` in `Red Hat Mono 14 sp SemiBold`, right `8 dp` status dot (`#34C79A` active / `#F2B04C` limiter engaged). |
| **Quick-Boost Popup Card (Expanded)** | `320 × 220 dp` (`960 × 660 px @3x`) | `28 dp` | Top row: mini emblem + title + close `X` (`48 dp` target). Middle: gold pill boost slider (`0..64 dB`) with 3-value telemetry row (`Requested` / `Applied` / `Limiter GR`). Bottom: `Reset 0 dB` + `Open Full App` buttons. |
| **Home Screen Widget (2×2 & 4×2)** | `360 × 180 dp` (`1080 × 540 px @3x`) | `28 dp` | Left: headset icon + L/R/Case tabular battery chips (`0x7F` rendered as `--`, never `0%`). Right: Quick Boost toggle + live dB readout. |

---

### 4.3 Splash Screen Visual

- **Canvas:** `1080 × 2400 px` (Mobile 9:20) and `1440 × 900 px` (Desktop).
- **Android 12+ Splash Icon:** `288 × 288 dp` vector centered inside `192 dp` safe circle on solid `#0F1117` (Dark) / `#F7F5F0` (Light) background.
- **Composition:** Centered `140 dp` HORUS emblem with subtle `10%` `#E0B94A` halo; below emblem (`24 dp` gap) wordmark `HORUS AUDIO SUITE` in `Manrope 22 sp SemiBold` (`+2.5 px` letter-spacing) and caption `CyberHorus Tech` in `Instrument Sans 12 sp` `#A3A8B8`.

---

### 4.4 Custom Iconography Inventory (`24 × 24 dp` Grid, `2 dp` Rounded Stroke)

Create all custom glyphs on a `24 × 24 px` artboard (`2 px` live padding, `2 px` stroke weight, `round` caps & joins):

| Icon ID | Module | Geometry Description |
| :--- | :--- | :--- |
| `ic_horus_emblem_mono` | App / Notification / QS Tile | Minimal monochrome Eye-arc + 3 vertical waveform bars (1-color `#FFFFFF` for Android status bar & Quick Settings tile). |
| `ic_boost_limiter` | `audio_studio` | Upward sound wave arcs capped by a horizontal flat `-1 dB` ceiling bar in `#E0B94A` / `#F2B04C`. |
| `ic_eq_10band` | `audio_studio` | 4 vertical fader tracks with staggered circular knobs; flat `0 dB` horizontal center guide. |
| `ic_enc_mic` | `audio_studio` | Capsule microphone with two damped ambient wave slashes (distinct from ANC shield to preserve hardware honesty). |
| `ic_buds_lr_case` | `device_center` | Left earbud stem, right earbud stem, and rounded charging case pill with separate battery slots. |
| `ic_find_buds_sonar` | `device_center` | Single earbud silhouette emitting 3 concentric open sonar rings. |
| `ic_ble_readonly_shield` | `device_center` | Bluetooth rune enclosed in a shield outline with an eye/lock glyph indicating Read-Only `SafetyGate`. |
| `ic_video_gestures` | `video_player` | Rounded 16:9 frame with left sun (brightness) and right speaker (volume) vertical scrub arrows. |
| `ic_music_queue` | `music_player` | Eighth note paired with 3 horizontal stacked queue lines. |
| `ic_floating_pill` | Overlay / Settings | Overlapping rounded window with a highlighted gold pill floating at top-right. |

---

## 5. Canva & Figma Quick-Start Checklist

1. **Figma:** Create Local Variables collections `Colors/Dark` and `Colors/Light` from Section 1; install Google Fonts `Manrope`, `Instrument Sans`, `Red Hat Mono`, and `IBM Plex Sans Arabic`; build every icon on `24×24` frames with `Flatten` disabled until export.
2. **Canva:** Set Brand Kit colors to `#0F1117`, `#171A23`, `#E0B94A`, `#5CD6E6`, `#E8EAF0`, `#F7F5F0`; create a `1024×1024 px` logo canvas and `1080×2400 px` mobile screen frames; export icons as transparent SVG/PNG at `1x`, `2x`, `3x`.
3. **Android Import:** Import final SVGs via Android Studio `Vector Asset` wizard into `android/HorusAudioCompanion/app/src/main/res/drawable/` so density scaling is lossless.
