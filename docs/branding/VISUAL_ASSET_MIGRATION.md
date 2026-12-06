# HORUS Visual Asset Migration

**Authoritative Visual Reference:** User-uploaded HORUS Pro branding artwork (`media_1796546628583_a027c045.jpg`: Obsidian `#0F1419`, Antique Gold `#D4AF37`, Warm Sand `#E6C97A`, Cyan Glow `#2AD4D4`, Eye of Horus + Earbud emblem).

## Asset Mapping Table

| Old Path | New / Updated Path | Dimensions | Format | Usage |
|---|---|---|---|---|
| `res/drawable/horus_logo.png` (legacy) | `res/drawable/horus_logo.png` | 256×256 | PNG (RGBA) | Quick Boost header & in-app brand emblem |
| N/A | `res/drawable-nodpi/horus_splash_hero.png` | 512×512 | PNG (RGBA) | Android splash / hero brand artwork |
| `res/drawable/ic_launcher_foreground.xml` | `res/drawable-nodpi/horus_launcher_fg.png` | 432×432 (288×288 safe zone) | PNG (RGBA) | Adaptive launcher foreground respecting 66% safe zone |
| `res/drawable/ic_launcher_background.xml` | `res/drawable/ic_launcher_background.xml` | 108×108 dp | Vector XML | Obsidian `#0F1419` adaptive icon background |
| `res/mipmap-anydpi-v26/ic_launcher*.xml` | `res/mipmap-anydpi-v26/ic_launcher*.xml` | Adaptive | XML | Points to `@drawable/horus_launcher_fg` + `@drawable/ic_launcher_background` |
| `res/mipmap-*/ic_launcher*.png` | `res/mipmap-{mdpi,hdpi,xhdpi,xxhdpi,xxxhdpi}/ic_launcher*.png` | 48..192 px | PNG (RGBA) | Legacy & round launcher icons |
| N/A | `docs/branding/horus_app_icon.ico` | 16,32,48,64,128,256 | ICO | Windows Desktop GUI window & shortcut icon |
| N/A | `docs/branding/horus_app_icon_{256,512}.png` | 256×256, 512×512 | PNG (RGBA) | Linux Desktop & documentation icon |

## Preservation Rules Followed
- No user music album artwork, video thumbnails, hardware device photos, or diagnostic charts were replaced.
- Aspect ratio 1:1 preserved via `Image.Resampling.LANCZOS`; zero stretching or distortion.
