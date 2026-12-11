# WP4.2 — Redmi Buds 4 Lite (`M2231E1`) Evidence Capture Protocol (`NEEDS_HUMAN`)

**Status:** `NEEDS_HUMAN` (Physical earbuds were `STATE_DISCONNECTED` and `persist.bluetooth.btsnooplogmode` was disabled during WP4).

## Step 1: Enable Bluetooth HCI Snoop Log on Redmi Note 13 Pro
1. On the phone, open **Settings -> Additional settings -> Developer options**.
2. Enable **Bluetooth HCI snoop log** (select **Filtered** or **Full** / **Enabled**).
3. Toggle **Bluetooth OFF**, wait 3 seconds, then toggle **Bluetooth ON**.

## Step 2: Replay the 5 Battery / Lid Scenarios + 1 Short Call
With **HORUS** open on the **Earbuds** tab (or **nRF Connect** scanning for UUID `0xFE2C`), perform each scenario for ~10 seconds and note the timestamp:
1. **Case closed** (both buds inside, lid shut).
2. **Lid open, both buds in**.
3. **One bud out** (remove Left bud, leave Right bud in case).
4. **Charging** (plug USB-C charger into the case).
5. **Low battery** (when either bud or case is <= 20%, if reproducible).
6. **One short HFP call** (10 seconds) so HFP AT battery events / SCO frames appear in the snoop log.

Save raw/sanitized `0xFE2C` hex payloads (with MAC addresses redacted to `XX:XX:XX:XX:XX:XX`) into `docs/evidence/earbuds/fast_pair_scenarios.txt`.

## Step 3: Pull Bugreport & Analyze `btsnoop_hci.log`
Run on PC:
```powershell
F:\Android\Sdk\platform-tools\adb.exe -s qwwkus4tca9xvwj7 bugreport docs\evidence\earbuds\bugreport_wp4.zip
```
Extract `FS/data/misc/bluetooth/logs/btsnoop_hci.log` from the zip and inspect in **Wireshark** / **tshark**:
- Fast Pair `0xFE2C` BLE frames: `btcommon.eir_ad.entry.uuid_16 == 0xfe2c`
- Classic RFCOMM / HFP / GATT ATT: `btrfcomm || bthfp || btatt`
- HFP AT battery commands: `bthfp contains "AT+" || bthfp contains "+BIND" || bthfp contains "IPHONEACCEV" || bthfp contains "XIAOMI"`

Capture screenshots of the **Earbuds** tab while connected (`docs/evidence/ui/wp4_earbuds_connected.png`).
