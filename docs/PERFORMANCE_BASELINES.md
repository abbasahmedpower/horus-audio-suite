# HORUS Performance Baselines (`v4.0.0`)

Measured on Windows 10 Pro `10.0.19045` (64-bit), Python `3.14.7`, JVM 17/20:

| Workload | Budget | Observed / Gate | Verification |
|---|---|---|---|
| Python `decode_fast_pair` (10,000 packets) | `< 1000 ms` (`< 100 us/pkt`) | **PASS** (smoke budget) | `tests/test_performance_benchmarks.py` |
| Android `SoftwarePcmProcessor` (512-frame stereo block, 200 blocks) | `< 2.0 ms/block` (deadline `10.67 ms @ 48 kHz`) | **PASS** | `HorusPerformanceBenchmarkTest` |
| `LockFreeAudioRingBuffer` SPSC (10,000 frames) | `0` underruns | **PASS** | `HorusPerformanceBenchmarkTest` |
| `LockFreeAudioRingBuffer` 2-thread wraparound (5,000 frames) | `0` sequence errors | **PASS** | `HorusEngineTest` |
| Physical Redmi Buds 4 Lite 8s RSSI stability | Observation only | `7` samples, `-65..-60 dBm` (median `-65 dBm`) | Live `BleakScanner` |
