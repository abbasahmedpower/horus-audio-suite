# Charging-Case Battery Compatibility Matrix

| Device Model | Source Tested | Left Bud | Right Bud | Case Battery | Evidence |
|---|---|---|---|---|---|
| **Xiaomi Redmi Buds 4 Lite (`M2231E1`)** | Passive BLE `0xFE2C` (Windows 10, `BleakScanner`) | `VERIFIED` (`60%`) | `VERIFIED` (`70%`) | `UNAVAILABLE` (`0x7F` in tested state) | `docs/hardware/CONNECTED_HEADSET_VALIDATION.md` |
| **Xiaomi Redmi Buds 4 Lite (`M2231E1`)** | Windows `DEVPKEY_Bluetooth_Battery` | `NOT EXPOSED` | `NOT EXPOSED` | `NOT EXPOSED` | `Get-PnpDeviceProperty` returned `null` |
| **Xiaomi Redmi Buds 4 Lite (`M2231E1`)** | BLE GATT BAS (`0x180F`/`0x2A19`) | `BLOCKED` | `BLOCKED` | `BLOCKED` | `BleakClient` timed out while Classic A2DP+HFP active |
| **Other Vendor Models** | Declarative Device Packs | `NOT TESTED` | `NOT TESTED` | `NOT TESTED` | Pending hardware validation |
