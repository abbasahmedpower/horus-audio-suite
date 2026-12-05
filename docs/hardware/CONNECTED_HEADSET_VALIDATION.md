# Connected Headset Hardware Validation (`Redmi Buds 4 Lite`)

- **Validation Date:** 2026-12-05
- **Host OS & Adapter:** Windows 10 Pro `10.0.19045` (64-bit), `Intel(R) Wireless Bluetooth(R)` (`USB\VID_8087&PID_0A2B`, `BTHUSB`)
- **Privacy Note:** Raw Bluetooth MAC addresses and instance serials are redacted (`5495dfb2` = truncated SHA-256 hash).

## Evidence Table
| Item | Observed Value | Source / API | Confidence | Freshness |
|---|---|---|---|---|
| Friendly Name | `Redmi Buds 4 Lite` | Windows PnP (`Get-PnpDevice`) & BLE `0xFE2C` | High | Live |
| Bluetooth Transport | Bluetooth Classic (`BTHENUM`, `IsConnected=True`) + passive BLE beacon | Windows PnP + `BleakScanner` | High | Live |
| Audio Output Endpoint | `Headphones (Redmi Buds 4 Lite Stereo)` (`OK`, `IsConnected=True`) | Windows `AudioEndpoint` | High | Live |
| Audio Input / HFP | `Headset (Redmi Buds 4 Lite Hands-Free AG Audio)` (`OK`, `IsConnected=True`) | Windows `AudioEndpoint` | High | Live |
| Windows `DEVPKEY_Bluetooth_Battery` | `null` (not exposed on this Classic link) | `Get-PnpDeviceProperty` | High | Live |
| BLE Advertisement (`0xFE2C`) | Observed `13` bytes (`fp_status=SUCCESS`), `mfg_ids=[]` | `BleakScanner` (6s + 8s) | High | Live |
| Battery (Left / Right / Case) | `Left=60%`, `Right=70%`, `Case=None (0x7F unavailable)` | `decode_fast_pair` on live `0xFE2C` | High | Live |
| RSSI Stability (8s window) | `7` samples: `min=-65 dBm`, `median=-65 dBm`, `max=-60 dBm` | `BleakScanner` | High | Live |
| BLE GATT Connect | `gatt_connected=False` (`TimeoutError` while Classic A2DP+HFP active) | `BleakClient(timeout=6.0)` | High | Live |
| Multipoint | Single host active; hardware dual-A2DP unverified | `NOT TESTED` | None | N/A |

## Safety Verification
- Zero GATT writes, zero pairing modifications, zero driver/registry edits performed.
- Re-verified Windows PnP state after tests: no persistent settings altered.
