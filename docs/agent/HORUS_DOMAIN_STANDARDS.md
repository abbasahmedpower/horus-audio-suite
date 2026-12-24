# HORUS Domain Standards — On-demand reference

Load only the sections relevant to the active Work Package. These standards supplement, and never override, `AGENTS.md` or `ENGINEERING_CONSTITUTION.md`.

## Audio / boost
- Keep requested gain, effect-reported gain, digital measured delta, and acoustic SPL separate.
- Session-0/external playback behavior is route- and OEM-dependent; prove it on each target route.
- Never infer external audio processing from effect construction, enabled state, or a session ID.
- True-peak limiting requires a validated oversampled measurement; sample peak is insufficient.
- No “safe SPL” claim without calibrated acoustic measurement of the actual transducer chain.
- On disconnect/route change, fail safely and do not leave stale external-session processing attached.

## Noise control
- Do not label software EQ, masking, noise compensation, AEC, or NS as hardware ANC.
- Assess topology and end-to-end latency before attempting active phase cancellation.
- State microphone count, route, latency, stability and measured outcome. If not measured, say so.

## Bluetooth / Fast Pair
- Treat Fast Pair identifiers as discovery hints, not complete model identity or proof of feature support.
- Read-only by default. No undocumented GATT/AT writes.
- Separate supported, requested, negotiated, and active codec/feature states.
- Treat RSSI as probabilistic proximity only; no precise distance claims without validated ranging hardware.

## IPTV / Media3
- Verify APIs against pinned Media3 versions.
- Validate URL scheme, redirect behavior, userinfo, cleartext policy and error handling.
- Distinguish internal/external playback preference from SW/HW decoder selection.
- Report actual decoder/codec only when observable. A selected preference is not proof of active decoder.
- Decoder switching must be serialized, state-preserving, rollback-capable, and tested against HLS/DASH and local media.

## Evidence
For every feature, state the evidence layer: STATIC, COMPILE, UNIT, INTEGRATION, ON_DEVICE, ACOUSTIC/HARDWARE, or RELEASE. Record exact device, OS/ROM, route, app version and test conditions when applicable.
