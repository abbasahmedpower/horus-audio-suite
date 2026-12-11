# ADR-002: Virtual ANC Physics Feasibility Policy & Engine Separation

- **Status:** Accepted
- **Date:** 2026-12-10
- **Owner:** Eng. Abbas AboAlatta — CyberHorus Tech

## Context
Host-processed active noise cancellation is strictly bounded by acoustic causality. Earlier prototype code used hard-coded latency assumptions (`21.3 ms`, `140 ms`, `10 ms`, `30 ms`, `0.25 ms`), risking misleading feasibility verdicts.

## Decision
1. **Zero Hard-Coded Latencies (`UNMEASURED` Gate):**
   - Every latency field defaults to `null` / `UNMEASURED` (`AudioRouteLatencyBreakdown.UNMEASURED`, Rust `Option<f32>::None`).
   - While `UNMEASURED`, anti-noise generation is unconditionally disabled (`0.0`).
2. **Physics Causality Budget:**
   - **Broadband feedforward ANC** requires measured total round-trip loop delay `<= 1.5 ms` with two verified independent microphone streams (`DualMicrophoneAcquisition`).
   - **Bluetooth Classic A2DP** (typically `100–300 ms`) is physically infeasible for broadband ANC; selecting a Bluetooth headset mic also forces HFP/SCO and drops stereo A2DP (`ROUTE_CONFLICT_HFP_DROPS_A2DP`).
   - **Narrowband periodic noise (e.g. motor hum)** may be experimented with ONLY on measured wired/USB-C routes (`<= 25 ms`) using a synchronized quadrature reference and a calibrated secondary-path estimate $\hat{S}(z)$.
3. **No Stream Duplication:**
   - If only one real microphone opens or both streams carry bit-identical samples, status MUST become `DEGRADED_SINGLE_MIC_ONLY` / `BYPASSED_DUPLICATE_STREAM`.
4. **Strict 4-Engine Separation:**
   - `Experimental Virtual ANC`, `Adaptive Noise Reduction`, `Call Noise Suppression (ENC)`, and `Ambient Passthrough` have separate states and UI labels. UI NEVER labels host noise reduction, call ENC, or ambient passthrough as "ANC".
5. **Safety & Acceptance:**
   - Mandatory `-1.0 dBTP` output limiter, zero volume-compensation boost (`0.0 dB`), instant bypass on route change, mic loss, deadline miss, clipping, or filter divergence.
   - Any residual reduction measured without a calibrated in-ear/coupler microphone MUST be labelled **`digital-only, acoustic NOT measured`**.

## Consequences
- Negative feasibility verdicts on Bluetooth A2DP and unmeasured routes are expected, documented, and surfaced honestly in the Lab UI (`AncLatencyLabCard`) and `docs/reports/VIRTUAL_ANC_LATENCY_LAB_REPORT.md`.
