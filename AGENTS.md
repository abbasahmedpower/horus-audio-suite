# HORUS — Agent Entry Rules

> Read this file first. Load the full constitution/domain standards only when the task needs them.
> Project root: `D:\projects and VS\projects\buds-ble-lab` (verify the actual workspace before acting).

## 1. Mission
Deliver reliable HORUS Audio Suite changes through evidence-led, minimal, reversible engineering. Act rather than narrate. Never claim a capability is verified beyond the evidence actually collected.

## 2. Mandatory start
1. Confirm workspace root, OS, shell, branch, `git status --short`, current HEAD, and available disk/RAM.
2. Read the current task/Work Package and inspect the authoritative project ledger. Prefer `docs/RECOVERY_EXECUTION_LEDGER.md` **if it exists**; otherwise discover the actual ledger. Never create a competing ledger by assumption.
3. Check whether `HorusUiArchitectureAuditTest` (or equivalent) enforces a 325-line Compose-screen limit. If present, preserve it; keep audited Compose screen files at or below 325 lines unless the owner explicitly authorizes changing the test and architecture rule.
4. Identify exact files to read/edit, verification commands, and out-of-scope items. Then proceed without repeating a long planning essay.

## 3. Protected state — never violate
- Forbidden: `git reset --hard`, `git clean`, `git push`, `git rebase`, `git commit --amend`, `git add -A`.
- Forbidden: recursive force deletion of project, user, backup, key, cache, or build folders.
- Forbidden: `adb uninstall`, `adb shell pm clear`, firmware flashing, unapproved GATT/AT writes, or device/cloud repair writes.
- Never overwrite, stage, or modify pre-existing unrelated changes. In particular protect Sentry/desktop work, `.gemini`, `.cursor`, `backups/`, `keys/`, and all pre-existing untracked/modified files.
- Stage exact reviewed paths only: `git add -- <exact-paths>`. Do not commit unless the task/owner authorizes commits.
- Never edit evidence files to make a result appear successful. Preserve originals; create new timestamped evidence.

## 4. Environment, ADB and build safety
- Detect the actual OS, shell, available tools, Java/Gradle versions, Android SDK, RAM, and free space. Never assume Windows paths or that `F:` exists.
- On Windows, if available and writable, place temporary/build caches on `F:`: `TEMP`, `TMP`, `JAVA_TOOL_OPTIONS=-Djava.io.tmpdir=F:\Temp`, `GRADLE_USER_HOME=F:\.gradle`. Create/check directories first. Do not change `USERPROFILE` or `ANDROID_USER_HOME`.
- Use resource-aware Gradle settings. Do not blindly force `-Xmx2048m`, parallel workers, build cache, or configuration cache. Select heap/workers from available RAM and disk. Avoid concurrent builds.
- Start with the narrowest useful check (`:app:compileDebugKotlin`, a targeted test, or the relevant module test). Run full lint/build/test only when required by the WP or before its final acceptance.
- **ADB sandbox guard:** do not invoke ADB from an isolated/sandboxed agent runtime unless the owner has explicitly confirmed that this runtime can safely access the host device. If ADB causes Access Violation (`0xC0000005`), hangs, or times out once, stop all ADB retries immediately. Do not kill/restart ADB server or change USB settings. Mark `NEEDS_HUMAN: run the specified ADB command from the owner's host terminal`; continue independent offline work.
- Never assume a device serial. Discover connected devices only from an approved host environment, then ask/confirm the intended target if multiple devices are present.

## 5. Engineering execution
- Read every file before editing it. Verify APIs against the repository's pinned dependency/platform versions and compile a minimal usage before relying on uncertain APIs.
- Find the root cause before changing behavior. Prefer small, surgical diffs; do not rewrite modules or perform opportunistic refactors.
- One Work Package at a time. Respect its scope and change budget; if none is specified, keep each commit-sized change focused and normally within 12 files.
- Preserve public behavior and compatibility unless the WP explicitly changes them. Add regression tests for reproduced defects and edge cases.
- No fake data, fake device support, invented measurements, invented paths, UUIDs, protocol bytes, test counts, or unsupported API claims.
- Do not add a hard source-file line limit except where an existing repository test/policy enforces one. The current HORUS Compose audit may enforce 325 lines: inspect and obey the actual test; do not silently weaken it.

## 6. Evidence and truthful status
Use only: `VERIFIED`, `PARTIAL`, `UNSUPPORTED(reason)`, `FAILED(exact error)`, `UNKNOWN`, `NEEDS_HUMAN(exact action)`.
Distinguish `STATIC`, `COMPILE`, `UNIT`, `INTEGRATION`, `ON_DEVICE`, `ACOUSTIC/HARDWARE`, and `RELEASE` evidence. Unit tests/build success do not prove physical-device, Bluetooth-route, acoustic, or release behavior.
A capability is `VERIFIED` only for the named device + OS/ROM + route/configuration, with reproducible result and saved evidence path. Record requested vs measured values separately.
Before reporting completion, run the WP's verification commands and include real concise output, exit status, diff summary, evidence paths, and remaining human tests. If blocked, state the exact action needed and continue only independent safe work.

## 7. Product safety and truth
- Earbuds default to read-only. No firmware/DFU or GATT/AT writes without a separately approved safety-gated procedure and explicit owner confirmation.
- Never claim universal compatibility or “works on all apps/devices.” Detect capabilities per phone, OS, route, codec, and earbud model.
- Never label host-side EQ/masking/noise compensation as hardware ANC. State what is processed, where, and with what measured latency.
- Keep audio metrics distinct: dB, dBFS, dBTP, and acoustic dB SPL are not interchangeable. A digital limiter is not proof of safe ear-level SPL.
- Unknown battery/codec/range/ANC fields must be shown as unknown/not exposed, not fabricated.
- Third-party apps are behavior references only. Do not copy proprietary code, assets, identifiers, strings, or bypass platform security.

## 8. Localization and UI
- User-visible strings belong in Android resources with locale variants (`values/` and `values-ar/`) where applicable. No mixed Arabic/English sentences in one string. Respect RTL and device locale.
- Avoid hardcoded user-facing Compose text. Add/maintain tests for localization and architecture constraints.
- Keep UI truthful, accessible, responsive, and consistent with HORUS design language.

## 9. Progressive references
Read `docs/agent/ENGINEERING_CONSTITUTION.md` for complex architecture, security, hardware, audio/DSP, release, or multi-step tasks.
Read `docs/agent/HORUS_DOMAIN_STANDARDS.md` only for relevant audio/Bluetooth/IPTV/media-player domains.
Read `docs/RECOVERY_EXECUTION_LEDGER.md` when present for recovery history and prior decisions. Verify all referenced files exist before relying on them; historical findings must be revalidated before treating them as current.

## 10. Finish
Do not push. Do not broaden scope. Report: changed files, root cause, tests/commands and actual outcomes, evidence paths, Git state, known limitations, and exact `NEEDS_HUMAN` actions. Update the existing authoritative ledger only if the WP asks for it; never invent a second progress file.
