# ADR-001: Language Layering & Cross-Platform Strategy

- **Status:** Accepted (2026-12-08)
- **Decision:** Keep native Kotlin + Jetpack Compose + Media3 + Hilt on Android; keep Python (`buds_lab`) for desktop GUI, Ghidra/engineering-lab orchestration, diagnostics, and tests; keep Rust (`horus-core` / `horus-ui`) for deterministic shared algorithms/parsers when toolchain is restored; reserve SwiftUI/Xcode on macOS for future Apple builds.
- **Alternatives Considered:** Rewriting everything into one language (e.g. pure Rust or Flutter) was rejected due to high rewrite risk, native Android AudioEffect/Media3 friction, and loss of tested modules.
- **Security & Portability:** Clean separation between domain contracts, platform adapters, and UI; no Android `Context` or OS registry inside core domain classes.
