# HORUS Universal Earbuds Companion — Manufacturer Companion Feature Matrix (WP-03.00)

> **Research Standard:** Derived from official manufacturer support documentation, product specifications, and public Bluetooth SIG / Android platform specifications. Behavior is reference-only — zero proprietary code, assets, strings, or private protocol bytes copied. Every capability is classified per model family and transport, never assumed across an entire brand.

## Allowed Implementation States

`PUBLIC_STANDARD` · `PUBLIC_PLATFORM_API` · `VERIFIED_MODEL_PROTOCOL` · `RESEARCH_ONLY` · `OWNER_DEVICE_VERIFIED` · `UNSUPPORTED` · `OFFICIAL_APP_REQUIRED` · `UNKNOWN`

---

## 1. Cross-Vendor Companion Feature Matrix

| Manufacturer | Official Companion App | Model Family / Scope | Feature | Required Transport | Public Third-Party Access | Clean-Room Adapter Feasible | Implementation State | Source Reference | Known Limitations |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| **Anker Soundcore** | Soundcore | Liberty / Space / Life series (model-dependent) | Left/Right/Case Battery | BLE GATT / RFCOMM (model-specific) | Partial (GATT `0x180F` only if exposed) | Model-specific read-only after capture | `RESEARCH_ONLY` | https://www.soundcore.com | Packet headers/commands differ across Liberty/Space/Life generations; never guess RFCOMM UUIDs. |
| **Anker Soundcore** | Soundcore | Liberty 4 / Space Q45 / Space A40 | Hardware ANC & Transparency | Vendor RFCOMM / BLE GATT | No public spec | Only with verified per-model capture | `OFFICIAL_APP_REQUIRED` | https://www.soundcore.com | Requires vendor control frames; HORUS provides host-side EQ/Noise Shield separately. |
| **Anker Soundcore** | Soundcore | Supported models | Custom EQ / HearID | Vendor protocol + app calibration | No (HearID proprietary) | Host EQ via HORUS DSP | `OFFICIAL_APP_REQUIRED` | https://www.soundcore.com | Hardware onboard EQ/HearID stays in official app; HORUS provides host-side 10-band EQ. |
| **Anker Soundcore** | Soundcore | Supported models | Multipoint / Touch Controls / Find Earbuds / Firmware OTA | Vendor RFCOMM / OTA | No public spec | Find via connected audio route only | `OFFICIAL_APP_REQUIRED` | https://www.soundcore.com | Firmware OTA permanently hard-blocked in HORUS SafetyGate. |
| **Huawei** | HUAWEI AI Life / Audio Connect | FreeBuds series (model-dependent) | L/R/Case Battery & Charging | Proprietary BLE / SPP | No public spec | Only with verified per-model capture | `RESEARCH_ONLY` | https://consumer.huawei.com | FreeBuds generations vary in packet framing and encryption. |
| **Huawei** | HUAWEI AI Life / Audio Connect | FreeBuds Pro / 5i / 6i | ANC (Ultra/General/Cozy), Awareness, Gestures, Wear Detection, Case Tones, Firmware OTA | Proprietary SPP / BLE | No | No (without verified protocol) | `OFFICIAL_APP_REQUIRED` | https://consumer.huawei.com | Case ringing requires physical case speaker + vendor command. |
| **Xiaomi / Redmi / Poco** | Xiaomi Earbuds | Redmi Buds 4 Lite (`M2231E1`) | Device Identity (Fast Pair `0x08C750`, SDP VID `0x02B0`) | BLE `0xFE2C` + Classic SDP `0x1200` | Yes (Fast Pair + public BT) | Yes (already implemented) | `OWNER_DEVICE_VERIFIED` | https://www.mi.com/global/product/redmi-buds-4-lite/specs | Verified on physical Redmi Note 13 Pro; SBC-only; case battery sentinel `-1` (`CASE_BATTERY_NOT_EXPOSED`). |
| **Xiaomi / Redmi / Poco** | Xiaomi Earbuds | Redmi Buds 4 Lite (`M2231E1`) | Hardware ANC | N/A | N/A | N/A | `UNSUPPORTED` | https://www.mi.com/global/product/redmi-buds-4-lite/specs | Hardware does not have ANC; HORUS hides Hardware ANC and offers host-side Noise Compensation. |
| **Xiaomi / Redmi / Poco** | Xiaomi Earbuds | Redmi Buds 5/6 Pro / Xiaomi Buds series | Hardware ANC, Touch Gestures, Wear Detection, Firmware OTA | Proprietary vendor protocol | No | Model-specific research only | `OFFICIAL_APP_REQUIRED` | https://www.mi.com/global/ | Authenticated Xiaomi protocol varies by chipset/generation; firmware OTA hard-blocked. |
| **Sony** | Sony \| Sound Connect | WH-1000XM4/XM5, WF-1000XM5, LinkBuds | Battery, ANC/Ambient, Adaptive Sound, Speak-to-Chat, Multipoint, EQ, Firmware OTA | Proprietary SPP/RFCOMM | No public spec | Read-only standard BT/A2DP metadata | `OFFICIAL_APP_REQUIRED` | https://www.sony.com | Codec/route reported via Android public `AudioManager`/`BluetoothA2dp`; DSEE/Speak-to-Chat require official app. |
| **Samsung** | Galaxy Wearable | Galaxy Buds2/Pro/FE/3 series | Battery, ANC/Ambient, Voice Detect, Touch Lock, EQ, Find, Firmware OTA | Proprietary RFCOMM / BLE | No public spec | Standard BT metadata only | `OFFICIAL_APP_REQUIRED` | https://www.samsung.com | Galaxy Wearable plugins are model-generation-specific; never assume cross-gen protocol compatibility. |
| **Apple / Beats (on Android)** | N/A (iOS-native / Beats Android app) | AirPods 1–4, Pro 1–2, Max, Beats | Proximity Pairing Adv (`0x004C` type `0x07`): Model ID, L/R/Case Battery, Charging, Lid State | BLE Manufacturer Data (`0x004C`) | Reverse-engineered adv only (not public Apple API) | Yes (read-only clean-room parser) | `RESEARCH_ONLY` | Bluetooth SIG `0x004C` | Unknown nibbles (`0x0F`) map to `null`; no speculative AACP/L2CAP ANC writes; no Find My network; no firmware OTA; neighbor-device protection mandatory. |
| **JBL / Bose / Nothing / OnePlus / OPPO / realme** | Vendor Companion Apps | Fast Pair enabled models (e.g., Bose NC 700 `0xCD8256`) | Fast Pair Model ID (`0xFE2C`) & Optional Battery TLV | BLE Service Data `0xFE2C` | Yes (Google Fast Pair spec) | Yes (clean-room Fast Pair parser) | `PUBLIC_STANDARD` | https://developers.google.com/nearby/fast-pair/specifications/configuration | Fast Pair Model ID does not guarantee case battery or ANC control. |
| **Generic / Unknown BT Audio** | Android System BT | Any standard Bluetooth audio headset/earbud | Name, Audio Class, Connected State, GATT Battery (`0x180F`/`0x2A19`), DIS (`0x180A`), PnP ID (`0x2A50`), Audio Route/Codec | Android Public BT + GATT | Yes | Yes (`GenericBluetoothAudioAdapter`) | `PUBLIC_STANDARD` | Bluetooth SIG Assigned Numbers | Strictly `READ_ONLY`; never sends vendor writes; always usable with HORUS host-side EQ/Boost. |

---

## 2. Key Architectural Takeaways

1. **Public Standards First:** Standard BLE Battery Service (`0x180F`/`0x2A19`), Device Information (`0x180A`), GATT PnP ID (`0x2A50`), Classic SDP PnP (`0x1200`), Google Fast Pair (`0xFE2C`), and Android public audio-route/codec APIs form the universal baseline.
2. **Read-Only by Default:** Every unknown or unverified model operates in `READ_ONLY` mode via `SafetyGate`. Firmware flashing / DFU / arbitrary AT or RFCOMM writes are permanently hard-blocked.
3. **Honest Charging Case Telemetry:** Charging cases fall into three physical realities (`INDEPENDENTLY_OBSERVABLE`, `RELAYED_THROUGH_EARBUDS`, `CASE_BATTERY_NOT_EXPOSED`). Missing case telemetry is never fabricated or zero-filled.
4. **Coexistence with Official Apps:** Where proprietary controls or firmware updates require the official companion app, HORUS states `NEEDS_OFFICIAL_APP` truthfully without conflicting with it.
