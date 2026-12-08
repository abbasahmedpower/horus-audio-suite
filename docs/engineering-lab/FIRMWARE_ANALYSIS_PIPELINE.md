# Firmware Analysis Pipeline (Read-Only)
Implemented in `src/buds_lab/engineering_lab/firmware_triage.py`:
1. Immutable file input & SHA-256 checksum.
2. Resource limit enforcement (`MAX_FIRMWARE_BYTES = 128 MiB`).
3. Streaming 4 KiB block Shannon entropy & ASCII string sampling.
4. Magic-byte indicator tagging (never treated as definitive chipset proof).
5. Safe `build_ghidra_headless_argv(...)` subprocess argument list with `-readOnly` and strict script filename validation.
