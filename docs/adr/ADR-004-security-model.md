# ADR-004: Security, Read-Only Hardware Safety & Android Exposure Model

- **Status:** Accepted
- **Date:** 2026-12-10
- **Owner:** Eng. Abbas AboAlatta — CyberHorus Tech

## Context
HORUS interacts with Bluetooth hardware, external media intents, optional IPTV credentials, and Android audio/notification services. A security bug or reckless GATT write could brick hardware, leak credentials, or expose private app files.

## Decision
1. **Hardware Read-Only Default (`SafetyGate`):**
   - All Bluetooth/GATT operations are strictly read-only by default.
   - Non-dry-run reversible configuration writes require a verified backup + explicit human confirmation token; AI callers can never bypass this gate.
   - Firmware flashing / OTA writes are unconditionally blocked (`DESTRUCTIVE_OR_FIRMWARE_WRITE`); manual file pickers perform strictly read-only SHA-256, header magic, Shannon entropy, and printable-string triage.
2. **Minimum Exported Android Components (`AndroidManifest.xml`):**
   - `MainActivity`, `HorusAudioService`, `HorusBoosterForegroundService`, `QuickBoostOverlayService`, and `InitializationProvider` are `android:exported="false"`.
   - `HorusMediaNotificationListener` requires `android.permission.BIND_NOTIFICATION_LISTENER_SERVICE` and reads only media-session `packageName` (never notification text/PII).
   - `HorusTileService` requires `android.permission.BIND_QUICK_SETTINGS_TILE`.
   - `android:allowBackup="false"` prevents adb/cloud extraction of local state.
3. **Intent & Media URI Validation:**
   - `ExternalPlayerActivity` and `HorusPlaybackService` validate incoming URIs via `ExternalAudioIntentResolver`: rejecting control characters, URIs `> 2048` chars, `javascript:`/`data:` schemes, `..` path traversal, and restricted private paths (`/data/data/`, `/data/user/`, `/proc/`, `/sys/`).
4. **Network & Credential Protection:**
   - `network_security_config.xml` enforces `<base-config cleartextTrafficPermitted="false">` globally, scoping cleartext HTTP strictly to local/user IPTV gateway hosts.
   - Xtream/IPTV credentials use `EncryptedSharedPreferences`.
   - `HorusLog.log()` automatically redacts `password=`, `token=`, `api_key=`, and `Bearer` secrets before storing diagnostic lines.

## Consequences
- Verified automatically on every build via `HorusSecurityAuditTest.kt` and `tests/test_safety.py` + `tests/test_security_hardening.py` + CI Gitleaks secret scanning.
