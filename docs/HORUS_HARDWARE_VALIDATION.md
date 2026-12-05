# HORUS Hardware Verification Checklist (`Redmi Buds 4 Lite — M2231E1`)

All software, DSP, conformance, and simulation gates passed offline. The following items require a physical `M2231E1` unit and are currently **HARDWARE NOT AVAILABLE / NOT_TESTED**:

1. **Journey 1 (Open HORUS):**
   - Verify live `0xFE2C` Fast Pair identity classification (`CONFIRMED_REDMI_BUDS_4_LITE`) and L/R battery updates on a paired physical Android phone.
   - Confirm whether the physical unit's firmware broadcasts Case battery or `0x7F` (unavailable).
2. **Journey 2 (Sound & A/B Compare):**
   - Audition `Original` vs `Balanced` vs `Bass` vs `Vocal` during local SAF playback over A2DP SBC/AAC on `M2231E1`.
3. **Journey 3 (Background & Widget):**
   - Verify Glance widget retains last valid L/R reading and updates status on manual widget Refresh after closing the app.
4. **Journey 4 (Find My Buds / Acoustic Locator):**
   - Verify whether `M2231E1` preserves Left-only vs Right-only stereo channel separation over A2DP, and test automatic stop when placing buds in case / disconnecting Bluetooth.
