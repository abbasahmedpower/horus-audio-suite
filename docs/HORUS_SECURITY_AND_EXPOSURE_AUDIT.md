# HORUS Security, Exposure & Architectural Decision Audit (`HMEM-01`)

## 1. BLE Telemetry & Research Capture Audit
- **`logs/telemetry_log.jsonl` (untracked on local disk):**
  - Verified `15,390` records, `2,647,410` bytes, `16` distinct BLE addresses.
  - Battery distribution is **10%-step quantized** (`10, 20, 30, 60, 70, 80`); case battery appears in only `106` of `15,390` records.
  - **Privacy Policy:** Excluded from Git (`git ls-files` confirms untracked) and excluded from release ZIP (`logs/`, `.jsonl`). Raw addresses must never be published or logged in audit outputs.
- **`research_archive/gatt_dump.txt` & `research_archive/traffic_log.txt`:**
  - Tracked in Git (`research_archive/gatt_dump.txt` contains `1` MAC-like pattern); excluded from `package_release.py` via `research_archive`.

## 2. `local.properties` Git History Exposure Report & Remediation Plan
- **Exposure:** `local.properties` was committed in `7a48b5a` and untracked in `4b93c7e`. It contains local filesystem/Android SDK paths (no signing passwords or API keys found in current check).
- **Status:** **NO HISTORY REWRITE EXECUTED** (requires explicit owner approval per Git History Protection rules).
- **Proposed Remediation Plan (Awaiting Approval):**
  1. Create verified mirror backup: `git clone --mirror . ../buds-ble-lab-backup.git`.
  2. Run `git filter-repo --path local.properties --invert-paths` on the isolated mirror and inspect `git log --all -- local.properties`.
  3. Force-push rewritten refs (`git push --force --all && git push --force --tags`) only with explicit owner authorization; notify any existing clones/forks to re-clone.

## 3. Declarative Device Pack Security (`device_sdk.py`)
- External/untrusted packs are now **declarative-only by default** (`allow_code_adapters=False`), blocking arbitrary `protocol/adapter.py` execution.
- Added path-traversal protection (`relative_to(pack_root.resolve())`), `256 KiB` JSON size limit, and duplicate `pack_id` rejection.

## 4. Android Audio Scope & `MediaSessionService` Architectural Decision Record
- **Capability Scope Matrix:**
  - `HorusMusicPlayer` + `SoftwarePcmProcessor`: **`HORUS_SESSION_SUPPORTED`** (`HORUS PLAYER DSP`, app-local PCM only).
  - Third-party players via `ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION`: **`NOT_TESTED`** / **`UNKNOWN`** (must be validated per player/OEM on physical hardware; `audioSessionId = 0` is never used as a universal shortcut).
  - Global system-wide EQ on non-root Android: **`UNSUPPORTED`**.
- **`MediaSessionService` Boundary:** Reserved strictly for `HORUS_MEDIA_PLAYBACK` (background playback, media notification, audio focus) and never coupled to third-party app DSP claims.
