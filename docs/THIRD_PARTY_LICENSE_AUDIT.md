# HORUS Third-Party License Audit

| Dependency | Ecosystem | Version | License (SPDX) | Linking / Redistribution Notes |
|---|---|---|---|---|
| AndroidX Core / Compose / Material3 / Glance / DataStore / WorkManager / SplashScreen | Android Maven | BOM `2024.10.01`, Splash `1.0.1` | `Apache-2.0` | Permissive; retain Apache notices. |
| AndroidX Media3 (`exoplayer`, `ui`, `session`) | Android Maven | `1.5.1` | `Apache-2.0` | Permissive; no APK-ripped FFmpeg/libVLC `.so` bundled. |
| Dagger Hilt & KSP | Android Maven | `2.54` | `Apache-2.0` | Build/DI runtime permissive. |
| Kotlin Coroutines | Android Maven | `1.9.0` | `Apache-2.0` | Permissive. |
| JUnit 4 | Test only | `4.13.2` | `EPL-1.0` | Test classpath only; not shipped in APK. |
| Python `bleak`, `rich` | Desktop Python | `>=0.22.0`, `>=13.7.0` | `MIT` | Permissive. |
| WiX Toolset CLI | Packaging tool | `7.0` (`C:\Program Files\WiX Toolset v7.0\bin\wix.exe`) | Build tool only | Not linked into app binaries. |
| nFPM (`nfpm.exe`) | Packaging tool | `2.37.1` (`F:\Android\Tools\nfpm\nfpm.exe`) | `MIT` (build tool) | Cross-platform DEB/RPM packager; not shipped in app. |

**Audit verdict:** Zero `com.coocent.*`, zero `ru.iptvremote.*`, zero JADX output, and zero APK-ripped native `.so` libraries exist in `buds-ble-lab`.
