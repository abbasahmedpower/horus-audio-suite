# HORUS Engineering Lab — Safety Policy

- Default posture: **READ-ONLY**.
- `DESTRUCTIVE_OR_FIRMWARE_WRITE` is disabled by default in `src/buds_lab/engineering_lab/safety_gate.py`.
- AI callers (`initiated_by_ai=True`) are strictly blocked from non-dry-run configuration writes and all destructive/firmware writes.
- Every evaluation writes an immutable `SafetyDecision` record to `SafetyGate.audit_log`.
