# HORUS Engineering Lab — Prototype Code Review (`Section F`)

Source audited (kept unchanged in reference folder): `D:\projects and VS\New folder\horus_iot_project\engineering_lab_prototypes\`

| # | Prototype File | Audit Check | Finding | Production Fix (`src/buds_lab/engineering_lab/`) |
|---|---|---|---|---|
| 1 | `gt911_diagnostics.rs` | No-touch hang check | `buffer_status == 0 && touch_count == 0 && elapsed > 500ms` misclassifies normal idle inactivity as `is_hung = true`. | Production `touch_forensics.py` returns 0 findings for idle/no-event periods. |
| 2 | `gt911_diagnostics.rs` | Gesture stuck check | `points.len() == 1 && elapsed > 2s` ignores `track_id` and `(x, y)` coordinates. | Production compares identical `(track_id, x, y)` held continuously > `stuck_threshold_sec`. |
| 3 | `gt911_diagnostics.rs` | Soft reset (`0x8040`) | Unconditionally writes I2C reset without verified chip ID or approval; earbuds rarely expose GT911 I2C. | Blocked by `SafetyGate` (`DESTRUCTIVE_OR_FIRMWARE_WRITE` disabled by default). |
| 4 | `adaptive_filter.py` | Real-time allocation | `np.roll(self.ref_buffer, 1)` allocates & copies the array every sample inside the loop. | Prototype quarantined; production Android PCM uses zero-allocation `SoftwarePcmProcessor` / lock-free ring buffer. |
| 5 | `adaptive_filter.py` | LMS stability / topology | Unnormalized fixed `mu` without NLMS normalization; phone-mic + BT latency cannot perform in-ear ANC. | Documented as mathematical prototype only; ANC mode gated by verified hardware capability. |
| 6 | `adaptive_filter.py` | Limiter claim | `np.clip` is a hard sample clipper, NOT an oversampled true-peak limiter. | Production DSP uses envelope limiting (`-1.0 dBTP` ceiling) and labels sample vs true peak honestly. |
| 7 | `hal_ble.py` | UUID allowlist & privacy | Prototype iterates all services and prints raw MACs. | Production enforces allowlisted read-only UUIDs and redacts MACs by default. |
| 8 | `fw_triage.py` | Large file handling | `Path(path).read_bytes()` loads entire image into RAM with no size cap. | Production `firmware_triage.py` streams 4 KiB blocks with `128 MiB` resource cap + SHA-256. |
| 9 | `fw_triage.py` | Entropy / magic meaning | Prototype commentary implies magic bytes or high entropy prove chipset/encryption. | Production explicitly labels magic hits and entropy as triage indicators, not proof. |
| 10 | `fw_triage.py` | Ghidra invocation | Returns shell string via `shlex.join`. | Production `build_ghidra_headless_argv` returns a validated `list[str]` argv with `-readOnly` and strict script-name regex. |
| 11 | `rag_diagnostic.py` | Validation & prompt injection | Passes unsanitized `raw_data` into LLM prompt and accepts JSON directly. | Production `ai_diagnostic.py` strips control chars/injection strings and separates `OBSERVED_FACT`, `RULE_BASED_INFERENCE`, `AI_HYPOTHESIS`, `SUGGESTED_TEST`. |
| 12 | `touch_forensics.py` | BLE vs I2C boundary | Must never infer internal I2C faults from BLE logs alone. | Production `ai_diagnostic.py` explicitly states BLE logs cannot prove internal I2C register state. |
