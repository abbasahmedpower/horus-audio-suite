# HORUS Independent Open-Hardware Firmware Lab (nRF5340 Audio DK)

> **Status:** Scaffolding & Architecture Documentation Only — **No working firmware image exists yet.**  
> **Isolation Rule:** Completely separate from the Xiaomi Redmi Buds 4 Lite (`M2231E1`) Stock+ host-side adapter. Never merge nRF5340 firmware code into the Redmi module.

## Target Hardware
- **SoC / Kit:** Nordic Semiconductor **nRF5340 Audio DK** (Dual-core Arm Cortex-M33: Application Core + Network Core)
- **Purpose:** Future genuinely programmable LE Audio / LC3 TWS platform.

## Architecture Modules (Planned)
1. **nRF Connect SDK & Zephyr RTOS:** Dual-core IPC (`RPMsg` / `IPC_SERVICE`) between NetCore (BLE Controller) and AppCore (Audio/DSP/Application).
2. **LE Audio & LC3:** Isochronous Channels (`CIS` / `BAP` Unicast Server) with hardware-accelerated/DSP LC3 codec.
3. **TWS / CIS Topology:** Left/Right synchronized Connected Isochronous Streams (`CIS`) with presentation delay synchronization.
4. **Audio DSP:** Fixed-point / CMSIS-DSP parametric EQ, safe headroom preamp, and oversampled limiter.
5. **Touch Sensor Architecture:** Capacitive touch driver (`I2C`/GPIO interrupt) with debounced tap/hold state machine and signed configuration profile.
6. **Secure Boot & Signed DFU:** `MCUboot` immutable bootloader + ECDSA-P256 signed DFU images via SMP/Bluetooth.
7. **Power Profiling:** Nordic Power Profiler Kit II (`PPK2`) baseline measurements across Idle, Advertising, LC3 24kHz/48kHz, and Active DSP.
