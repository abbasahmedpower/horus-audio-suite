# ADR-001: Desktop GUI Framework (`tkinter` / `ttk` MVP)

- **Status:** Accepted (`M2`)
- **Context:** `desktop/horus-desktop/crates/horus-ui` is currently a CLI placeholder, `PySide6`/`PyQt6` and `PyInstaller` are not installed on the target offline Windows workstation, and `rustup` is blocked by a missing toolchain manifest. Meanwhile, Python `3.14.7` includes `tkinter`/`ttk`, `bleak`, `rich`, and `numpy`, and `buds_lab` already holds the tested Device Pack SDK, Fast Pair decoder, DSP engine, and Windows/Linux platform adapters.
- **Decision:** Build the real Desktop GUI MVP in `src/buds_lab/desktop_gui.py` using Python standard-library `tkinter`/`ttk` with Dark/Light themes and EN/AR switching.
- **Trade-offs:** Zero new external dependencies, immediate execution and UI smoke testing on Windows and Linux, direct reuse of `buds_lab`. Later migration to PySide6 or Tauri remains open once CI/Qt packaging is desired.
