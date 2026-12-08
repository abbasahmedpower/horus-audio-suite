# HORUS Engineering Lab — Architecture & Policy Summary

See Mermaid diagram: `docs/architecture/diagrams/horus_architecture.mmd`.

- **Orchestrator & Isolation:** Each diagnostic module (`safety_gate.py`, `firmware_triage.py`, `touch_forensics.py`, `ai_diagnostic.py`, `virtual_device.py`) runs with bounded resource limits and structured outputs so one failing engine never crashes the workstation.
- **Safety Policy (`SAFETY_POLICY.md`):** Central `SafetyGate` classifies every action into `READ_ONLY`, `SIMULATION`, `MEASUREMENT`, `REVERSIBLE_CONFIGURATION`, and `DESTRUCTIVE_OR_FIRMWARE_WRITE` (disabled by default; AI callers strictly blocked from writes).
- **Capability Schema (`DEVICE_CAPABILITY_SCHEMA.md`):** Every capability uses `VERIFIED_SUPPORTED`, `SUPPORTED_BY_SPEC`, `IMPLEMENTED_UNVERIFIED`, `UNSUPPORTED`, `UNKNOWN`, `NOT_TESTED`, or `UNAVAILABLE` with provenance metadata.
- **Firmware Pipeline (`FIRMWARE_ANALYSIS_PIPELINE.md`):** Streaming SHA-256 + block entropy (`128 MiB` cap) + safe `build_ghidra_headless_argv` (`-readOnly`, no shell interpolation).
- **Audio Lab (`AUDIO_LAB.md`):** Separates Playback ANC, Mic Noise Suppression (ENC), AEC, Transparency, and Normal playback. Phone-mic loopback cannot deliver hardware in-ear ANC over Bluetooth A2DP/HFP.
- **Touch Forensics (`TOUCH_FORENSICS.md`):** Observable HID/AVRCP/BLE/probe event analysis; idle periods never flagged as hangs; never assumes GT911 I2C on Bluetooth earbuds.
- **AI Diagnostics (`AI_DIAGNOSTICS.md`):** Separates `OBSERVED_FACT`, `RULE_BASED_INFERENCE`, `AI_HYPOTHESIS`, `SUGGESTED_TEST`, `HUMAN_CONFIRMED_RESULT`, with prompt-injection sanitization.
- **Hardware Support Matrix (`HARDWARE_SUPPORT_MATRIX.md`):** Generic discovery works for any BT headset; `Redmi Buds 4 Lite` pack stays read-only (`0x7F` case sentinel = `UNAVAILABLE`, hardware ANC = `NOT_EXPOSED`).
