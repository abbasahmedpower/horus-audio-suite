# HORUS V4.0.0 — Baseline Report

- **Timestamp:** 2026-12-04T21:33:11+02:00
- **Branch:** `main` (tracking `origin/main`)
- **HEAD:** `dc329742af73f81affbab13d228fb70a5ca77f0b`
- **External Patch Backup (Tracked Diffs):** `D:\projects and VS\projects\buds-ble-lab-backups\baseline_tracked.patch`
- **Untracked Files (Non-Ignored):** None (`git ls-files --others --exclude-standard` returned empty)

## 1. `git status --short`
```text
 M .gitignore
 M RUN_WINDOWS_AUDIT.bat
 M android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/audio/HorusDspEngine.kt
 M android/HorusAudioCompanion/app/src/main/java/com/horus/audiocompanion/engine/LockFreeAudioRingBuffer.kt
 M desktop/horus-desktop/crates/horus-core/src/lib.rs
```

## 2. Whitespace vs Logic Diffs (`git diff -w --stat`)
All 5 modified files contain genuine logical changes (no pure CRLF/BOM-only diffs).

## 3. Baseline Test Results
- `python -m unittest discover -s tests -v`: **33/33 OK in 2.439s**
- Android Gradle & Rust `cargo test`: Blocked on this host by `C:` having `0 GB` free disk space (SDK licenses & Rust toolchain cannot install onto `C:`).
