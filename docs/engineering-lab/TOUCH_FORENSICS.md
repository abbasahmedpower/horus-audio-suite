# Touch & Gesture Forensics
Implemented in `src/buds_lab/engineering_lab/touch_forensics.py`.
Consumes observable HID/AVRCP/BLE/debug-probe events (`down`, `move`, `up`, `i2c`). Normal inactivity produces zero fault findings. Stuck-gesture detection requires identical `(track_id, x, y)` held continuously beyond threshold. Never assumes GT911/FT6206 on Bluetooth earbuds.
