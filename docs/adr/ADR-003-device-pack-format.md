# ADR-003: Declarative Device Pack Format & Provenance Registry

- **Status:** Accepted
- **Date:** 2026-12-10
- **Owner:** Eng. Abbas AboAlatta — CyberHorus Tech

## Context
Supporting new Bluetooth earbuds (starting with Xiaomi Redmi Buds 4 Lite `M2231E1`) must not require hardcoding vendor UUIDs or fabricating unsupported telemetry (such as case battery when `0x7F` or charge-cycle counts).

## Decision
1. **Isolated Declarative Packs (`devices/<vendor>/<pack_id>/`):**
   - Each pack contains `device.json` (identity, matching rules, audio defaults) and `capabilities.json`.
   - Core SDK (`src/buds_lab/core/device_sdk.py`) defaults to `allow_code_adapters=False`, enforces `<= 256 KiB` JSON size limits, blocks path traversal/symlinks escaping `pack_dir`, and rejects duplicate `pack_id`s.
2. **Explicit Capability Access Model & Evidence:**
   - Every capability declares `access_mode` in `{READABLE, WRITABLE, UNSUPPORTED, UNKNOWN}`, its `telemetry_source`, and a repository-relative `evidence_file` path.
   - Unlisted or unrecognized headsets fall back to `GenericUnknownProtocolAdapter` / `UNKNOWN` capabilities with generic offline vector artwork.
3. **4-Stage Identification Pipeline with Confidence Score:**
   - Stage 1 (`0.98`): Exact 24-bit Fast Pair Model ID -> catalog match.
   - Stage 2 (`0.85–0.90`): Exact full Bluetooth name (+ optional Vendor ID) -> catalog match.
   - Stage 3 (`0.55–0.68`): Name / Vendor ID / IEEE MAC OUI heuristic fallback (never fabricates `model_id`).
   - Stage 4 (`0.10`): Generic unknown Bluetooth device.
4. **Provenance Tagging:**
   - Every displayed telemetry field carries a `TelemetrySource` (`GATT 0x180F`, `GATT 0x180A`, `Vendor Protocol`, `Fast Pair 0xFE2C`, `Android Audio/BT API`, or `UNKNOWN`).

## Consequences
- Adding new headsets requires zero edits to core Rust/Kotlin/Python code and is verifiable offline via JSON fixtures in `tests/fixtures/`.
