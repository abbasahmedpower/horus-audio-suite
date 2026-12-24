# HORUS Engineering Constitution

**Purpose:** Full engineering reference for HORUS Audio Suite. This is loaded on demand; `AGENTS.md` remains the concise always-on execution contract.

## 1. Authority and operating model
1. The owner-approved Work Package (WP) defines scope. This constitution defines safety and quality constraints; it does not authorize unrelated work.
2. Inspect the live repository before relying on historical notes, branch names, paths, device identifiers, dependency versions, or prior agent reports.
3. Treat prior measurements and findings as historical evidence, not timeless truth. Revalidate when device, ROM, route, app version, firmware, dependencies, or code changes.
4. If facts cannot be measured, use `UNKNOWN` or `NEEDS_HUMAN`; do not fill gaps with plausible guesses.

## 2. Work Package discipline
At the start of each WP, state briefly:
- WP identifier and acceptance criteria;
- exact files expected to be read/changed;
- verification commands and environment constraints;
- explicit out-of-scope items and rollback strategy.

Execute in small steps: inspect → reproduce → identify root cause → minimal patch → targeted test → review diff → required broader verification. Do not narrate repeated plans. Do not continue beyond approved scope. If a scope expansion is necessary, stop and request approval.

## 3. Repository and change protection
- Never run `git reset --hard`, `git clean`, `git push`, `git rebase`, `git commit --amend`, or `git add -A`.
- Never recursively force-delete project/user/backup/key/cache folders.
- Never stage or overwrite unrelated pre-existing changes. Protect Sentry/desktop changes, `.gemini`, `.cursor`, backups, keys, local configuration, and untracked user data.
- Use `git status --short`, `git diff --`, and explicit path inspection before staging. Stage exact paths only.
- Commit only when the WP or owner explicitly requests it. Never amend existing commits.
- Backups must be non-destructive and verified. A backup is not a substitute for preserving the original working tree.

## 4. Environment and resource awareness
1. Discover OS, shell, toolchain, SDK, dependency versions, available RAM, and free disk before expensive operations.
2. Prefer project-local or owner-approved cache locations. On Windows, use `F:\Temp` and `F:\.gradle` only after confirming the drive exists, is writable, and has sufficient free space. Never assume a particular drive on another machine.
3. Do not force heap size, parallel workers, build cache, or configuration cache without resource evidence. Avoid concurrent Gradle builds on constrained machines.
4. Start with the narrowest useful compile/test. Run the full verification set once at the WP acceptance boundary unless failures or the WP require otherwise.
5. Never delete caches to recover space without listing their size, purpose, owning process, and consequences, then obtaining owner approval.

## 5. Evidence taxonomy
Use these exact status labels:
- `VERIFIED`: reproducible result with named device/configuration and saved evidence.
- `PARTIAL`: some but not all acceptance criteria evidenced.
- `UNSUPPORTED(reason)`: platform/device/API limitation established by evidence.
- `FAILED(exact error)`: attempted operation failed; include command and error.
- `UNKNOWN`: not measured or insufficient evidence.
- `NEEDS_HUMAN(exact action)`: requires owner interaction, physical access, credentials, or a trusted host environment.

Keep evidence layers separate:
- `STATIC`: source/configuration inspection.
- `COMPILE`: compilation only.
- `UNIT`: isolated automated tests.
- `INTEGRATION`: connected components or controlled integration tests.
- `ON_DEVICE`: actual app/device execution with device + OS/ROM recorded.
- `ACOUSTIC/HARDWARE`: physical route, microphone, speaker/earbud, measurement chain and test conditions.
- `RELEASE`: signed/unsigned artifact, reproducibility, install/upgrade and distribution checks.

A green build or unit test never proves Bluetooth compatibility, actual decoder selection, acoustic output, SPL, latency, ANC, or release readiness. Save raw command output/logs/screenshots under a new evidence path; never rewrite prior evidence. Record tool version, date/time, device/ROM, route, settings, and test conditions when relevant.

## 6. Android, ADB and device matrix
1. Never hard-code one phone or earbud as the universal target. Discover device identity and capabilities at runtime.
2. Use ADB only from an explicitly approved host environment. Sandboxed agents must not assume host USB access. On `0xC0000005`, timeout, hang, or transport instability, stop immediately; no retry loops, server resets, driver changes, uninstall, or data clearing. Ask the owner to run a narrowly specified command on the host.
3. Never run `adb uninstall` or `adb shell pm clear`.
4. Never flash firmware or write GATT/AT characteristics by default. Any exceptional write workflow requires documented protocol, dry-run, rollback/safety gate, and explicit owner confirmation.
5. Maintain a device matrix: manufacturer/model, Android version/API, ROM/build, app version, route, earbud model/firmware if exposed, codec/profile, and evidence status. Redact serials and Bluetooth addresses in shareable logs.

## 7. Audio and DSP truth
1. Distinguish dB gain, dBFS, dBTP, and acoustic dB SPL. They are not interchangeable.
2. Distinguish requested gain, applied digital gain, measured digital output, and measured acoustic output.
3. A limiter, compressor, LoudnessEnhancer, DynamicsProcessing, or successful effect attachment does not prove safe or linear acoustic gain.
4. True-peak claims require an appropriate oversampled true-peak measurement method and stated standard/configuration. Sample peak is not true peak.
5. A digital limiter cannot guarantee safe ear-level SPL without calibrated acoustic measurement of the complete device/earbud chain.
6. Do not advertise unlimited/extreme boost. Enforce conservative, documented limits and clear warnings; fail safe on route changes/disconnects. Any policy change requires tests and owner-approved scope.
7. Audio effects are route/session/device dependent. A successful constructor, control handle, enabled flag, or session ID is not proof that the intended external stream is processed.
8. Record OEM DSP interactions, route, stream/session, volume, sample rate, channel layout, content, measurement tool, and uncertainty.
9. Noise cancellation claims must state the physical topology and latency budget. Host-side EQ, masking, or noise compensation is not hardware ANC.

## 8. Bluetooth and earbud interoperability
- Identify each earbud model independently. Do not infer support from brand, marketing, Fast Pair ID, or another model.
- Separate protocol discovery, characteristic read, command support, UI state, and verified physical behavior.
- Unknown battery/case/codec/range/firmware fields remain unknown. Do not turn sentinel values into percentages.
- Treat RSSI as noisy proximity evidence, not precise distance. State filtering, sample window, confidence, and limitations.
- Keep default operations read-only. Do not send undocumented vendor commands.
- Test left/right/case states, reconnect, charging, sleep, multipoint, call/media profile transitions, and unsupported devices separately.

## 9. Media player, IPTV and decoder behavior
- Distinguish playback target (internal/external/ask) from decoder policy (software/hardware/fallback); never conflate the settings.
- Confirm Media3/ExoPlayer APIs against pinned dependencies. A requested decoder mode is not proof of the codec actually selected.
- On decoder transition, preserve media item/playlist, position, playWhenReady, pause state, tracks, subtitles, repeat/shuffle, audio configuration, and origin where supported. Serialize transitions on the player's application looper; prevent overlapping rebuilds and stale callbacks.
- If a transition fails, preserve or restore the prior working playback state and report the actual fallback/codec. Unsupported modes must fail gracefully, not crash or silently mislabel.
- Validate HLS/DASH, local files, common codecs, subtitle formats, rapid toggles, buffering, rotation, background/foreground and repeated transitions.
- IPTV URL handling must validate schemes, redirects, credentials, cleartext policy, and user-visible errors. Do not weaken app-wide network security to make one stream work.

## 10. UI architecture, accessibility and localization
- Inspect existing automated architecture tests before changing source structure.
- If `HorusUiArchitectureAuditTest` or an equivalent test enforces a 325-line maximum for audited Compose screens, preserve that constraint. Do not bypass or weaken the test without explicit approval and an architectural migration plan.
- Prefer small composables, state hoisting, unidirectional data flow, lifecycle-aware collection, stable keys, and explicit loading/error/empty states.
- User-facing strings belong in Android resources with locale variants. Avoid mixed-language sentences in one resource; respect RTL, pluralization, formatting and accessibility labels.
- Avoid nested scrolling containers unless their behavior is intentional and tested. Test compact screens, large fonts, landscape, keyboard, system bars, rotation and process recreation where relevant.

## 11. Security, privacy and legal
- Do not bypass Android security, exploit privileges, scrape private endpoints, or perform privilege escalation.
- Shizuku/root integrations, if ever approved, must be opt-in, documented, least-privilege, disabled by default and safely removable.
- Never commit API keys, tokens, passwords, keystores, private URLs, Bluetooth addresses, serials, or personal logs. Redact secrets in logs and evidence.
- Commercial applications/decompilations may be used only to observe generic behavior. Never copy proprietary source, assets, identifiers, strings, or protected designs.
- Image/URL assets must come from owner-supplied sources or a fetched source with recorded URL, date, license/terms review; otherwise use an original or bundled fallback.

## 12. Build, tests and release
- Verify exact Gradle tasks and module names from the repository. Do not invent task names.
- Run targeted tests during iteration. At acceptance, run the WP-required suite (typically relevant module tests, app unit tests, lint and assemble).
- Capture actual command output and exit codes. A failed command remains failed even if a later command succeeds.
- Release readiness requires checking versioning, signing configuration, permissions, manifest/network policy, dependency/license/security checks, install/upgrade behavior and artifact hashes.
- Never call an unsigned debug APK a production release. Never claim a release is signed without verifying its signature.

## 13. Historical project context
Historical findings, device readings, commit IDs, paths, and prior root causes are not current facts until checked against the live repository/device. The Redmi Note 13 Pro and Redmi Buds 4 Lite are reference test devices only, not universal assumptions. Preserve old evidence and append new results rather than rewriting history.

## 14. Completion report
Report concisely:
1. WP and acceptance status;
2. root cause and implementation summary;
3. exact changed files and diff summary;
4. commands, exit codes, and real test outcomes;
5. evidence paths and evidence layer;
6. Git branch/HEAD/status, with no push;
7. remaining limitations and exact `NEEDS_HUMAN` steps.

Never say “100% working,” “all devices,” or “DONE” without evidence covering the stated claim.
