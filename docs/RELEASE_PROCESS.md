# HORUS Release Process (`v4.0.0`)

1. Ensure `VERSION`, `pyproject.toml`, and `android/HorusAudioCompanion/app/build.gradle.kts` share version `4.0.0`.
2. Run Android verification:
   ```powershell
   .\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleRelease --no-daemon --console=plain --max-workers=2
   ```
3. Run Python verification:
   ```powershell
   python -m unittest discover -s tests -v
   ```
4. Build and audit the clean release archive:
   ```powershell
   python scripts/package_release.py
   ```
   Verify `Archive Audit: PASS (0 violations)` and record the `.zip.sha256` digest.
