# HORUS Audio Suite — Frozen UI Specification (`UI_SPEC.md`)

**Owner:** Eng. Abbas AboAlatta — CyberHorus Tech  
**Product Priority:** Booster First (Hero) -> Earbuds Second -> Media Third -> Lab & Settings  
**Status:** Frozen Single Design System (v9.0.0)

---

## 1. Frozen Navigation & Screen Map (Max 4 Bottom Items)

Bottom Navigation (`HorusNavTab`) is frozen at **4 items**, with a **persistent Mini-Player (`HorusPersistentMiniPlayer`)** docked directly above the bar:

```mermaid
flowchart TB
    MINI["Persistent Mini-Player (Play/Pause, Next, Active Boost Badge)"]
    NAV["4-Tab Navigation: Boost | Earbuds | Library | Lab & Settings"]

    NAV --> T1["1. Boost (Hero) — BoostHeroScreen"]
    T1 --> T1A["Master Boost Switch + Gain/Headroom Gauge + Slider"]
    T1 --> T1B["Honest Status Card (HorusBoostStatusMapper)"]
    T1 --> T1C["Per-App External Status List (+dB measured / NOT_ANNOUNCED / REFUSED)"]
    T1 --> T1D["Expandable Sound Profiles & 10-Band EQ (SoundStudioScreen)"]

    NAV --> T2["2. Earbuds — EarbudsHubScreen (No Nested TabRow)"]
    T2 --> T2A["Earbuds Identity + Honest L/R/Case Battery (EarbudsBatteryHeroSection)"]
    T2 --> T2B["Noise Control / Transparency + Find My Buds"]
    T2 --> T2C["Detail Rows -> BLE Scanner | Signal Monitor | Multipoint"]

    NAV --> T3["3. Library — LibraryHubScreen (Internal Segmented Control)"]
    T3 --> T3A["Music (MusicPlayerScreen + MusicPlayerComponents)"]
    T3 --> T3B["Video (VideoLibraryScreen -> HorusVideoScreen)"]
    T3 --> T3C["Live (HorusIptvScreen + HorusIptvComponents)"]

    NAV --> T4["4. Lab & Settings — LabSettingsHubScreen"]
    T4 --> T4A["Audio Lab (Truth Probe, Session-0, Shizuku, Capture, OEM Battery)"]
    T4 --> T4B["Settings (Theme, Language, Boost Limits, Guards, Backup)"]
    T4 --> T4C["About & Benchmark Export"]
```

---

## 2. Single Design System (`HorusDesignTokens` + `Color.kt` + `Theme.kt`)

- **Palette (Zero Pure `#000000` / `#FFFFFF`, Verified WCAG AA `>= 4.5:1`):**
  - **Dark (Default):** Background `#0F1117`, Surface `#171A23`, SurfaceVariant `#1F2330`, Primary Horus Gold `#E0B94A`, Secondary Cyan `#5CD6E6`, Success `#34C79A`, Error `#F0706F`.
  - **Light (Warm Papyrus):** Background `#F7F5F0`, Surface `#FCFBF8`, SurfaceVariant `#F0EDE5`, Primary Gold `#7A5F0B` (`OnPrimary #FCFBF8`, contrast `5.68:1`), Secondary Teal `#0C7A8A`, Success `#147555`, Error `#BA3532`.
- **Shapes (Zero Sharp Corners):** `RadiusChip = 12dp`, `RadiusButton = 16dp`, `RadiusTile = 20dp`, `RadiusArt = 24dp`, `RadiusCard = 28dp`, `RadiusSheet = 32dp`, `RadiusPill = 999dp`.
- **Spacing & Elevation:** Strict `4dp` baseline (`4 / 8 / 12 / 16 / 20 / 24 / 32 dp`); tonal surface hierarchy (`ElevationFlat = 0dp`, `ElevationCard = 2dp`, `ElevationFloating = 6dp`).
- **Motion & Switch (`HorusSwitch.kt`):** `52×32dp` track, `26dp` circular thumb sliding (`3dp <-> 23dp`) via `animateDpAsState` + spring (`MotionSwitchThumbMs = 200ms`), track & thumb colors via `animateColorAsState` (`MotionSwitchTrackMs = 180ms`), RTL-mirrored automatically.

---

## 3. Adaptive Layouts & Glance Widget Parity (`HorusAdaptiveLayout.kt` + `HorusBudsWidget.kt`)

| Form Factor | Width / Posture | Chrome | Layout |
|---|---|---|---|
| **Phone** | `< 600dp` | 4-tab `NavigationBar` + Mini-Player | 1-column stack, push-detail for Earbuds tools |
| **Tablet** | `600..839dp` | `NavigationRail` + Mini-Player | 2-pane split (Boost+Apps / Earbuds+Detail) |
| **Foldable** | `840..1199dp` or `BOOK`/`TABLETOP` | `NavigationRail` + hinge gap (`24dp`) | 2-pane hinge-aware layout |
| **Desktop** | `>= 1200dp` | `PERSISTENT_SIDEBAR` (`228dp`) | Multi-column workspace |
| **Glance Widget** | Home Screen (`HorusBudsWidget`) | `ColorProvider(Light, Dark)` + `RadiusCard` | Boost status + Honest L/R/Case battery + Refresh |

---

## 4. Mandatory Screen States & Accessibility Contract

- **Zero Blank Screens (`HorusScreenStateCard`):** Every screen handles `LOADING`, `EMPTY`, `ERROR` (with Retry), `PERMISSION_NEEDED` (with Grant), and `OFFLINE` (for IPTV/Live).
- **Accessibility:** Minimum `48dp × 48dp` touch targets on all interactive controls, TalkBack `contentDescription` + localized `stateDescription` on switches, WCAG AA contrast `>= 4.5:1` verified by `HorusUiArchitectureAuditTest`, and `fontScale = 2.0f` verified in `HorusScreenPreviews`.
- **Bilingual Localization:** 100% EN/AR string parity enforced across `res/values/strings.xml` and `res/values-ar/strings.xml`; full RTL mirroring via `HorusAudioTheme`.
