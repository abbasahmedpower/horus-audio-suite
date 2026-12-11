# HORUS Music & Video Library — Phase 5 Live Hardware Verification

- **Device:** Xiaomi Redmi Note 13 Pro (`23117RA68G`, Android 16 / SDK 36, HyperOS `OS3.0.308.0.WNFMIXM`)
- **Capture Date:** `2026-12-11`
- **Raw Evidence:** `docs/evidence/live_device_verification_v3.txt`, `docs/evidence/ui/05_lab_diagnostics.png`

## Live Measured MediaStore & Search Metrics

| Check | Measured Live Value on `qwwkus4tca9xvwj7` | Verdict |
|---|---|---|
| `READ_MEDIA_AUDIO` Permission | `granted = true` | **VERIFIED** |
| `READ_MEDIA_VIDEO` / Partial Visual State | `FULL_ACCESS` (`READ_MEDIA_VISUAL_USER_SELECTED` supported in `LibrarySyncUseCase`) | **VERIFIED** |
| Live Audio Rows Scanned | **`2,595` tracks** in **`1,115 ms`** (earlier UI diagnostics scan: `734 ms`) | **VERIFIED** |
| `duration=NULL` Audio Tracks Recovered | **`506` tracks** recovered (`zeroDurRecovered=506` — previously silently hidden by `DURATION > 0` filter) | **VERIFIED** |
| Live Video Rows Scanned | **`2,421` videos** in **`635 ms`** | **VERIFIED** |
| Arabic Normalization Rules | `"أحمد" == "احمد"`, `"مدرسة" == "مدرسه"`, `"كِتَاب" == "كتاب"` (`normChecksOk=true`) | **VERIFIED** |
| Live Arabic Search on User Library | Query `"قران"` -> **`47` matching tracks**; Query `"سورة"` -> **`151` matching tracks** | **VERIFIED** |
| Off-Main-Thread Debounced Filtering & 4 Empty States | Verified by `HorusLibrarySearchAndPerfTest` (10k-track benchmark + `NO_PERMISSION` / `LIBRARY_EMPTY` / `NO_SEARCH_RESULTS` / `SCAN_FAILED`) | **VERIFIED** |
