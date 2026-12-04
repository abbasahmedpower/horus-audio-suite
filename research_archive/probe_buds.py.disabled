"""
WARNING — ISOLATED RESEARCH ARCHIVE TOOL ONLY!
تحذير: هذه أداة بحثية معزولة وتجريبية فقط.
يحتوي هذا الملف على أوامر write_gatt_char ولا يجب تشغيله في بيئة الإنتاج
أو استخدامه لإرسال بايتات عشوائية (Fuzzing) لتجنب إتلاف ذاكرة السماعة (Hard Brick).
"""

import asyncio
# pyrefly: ignore[missing-import]
from bleak import BleakScanner, BleakClient

TARGET_NAME = "Redmi Buds 4 Lite"
CHAR_1234 = "00001234-0000-1000-8000-00805f9b34fb"
CHAR_1235 = "00001235-0000-1000-8000-00805f9b34fb"
CHAR_1236 = "00001236-0000-1000-8000-00805f9b34fb"
CHAR_1237 = "00001237-0000-1000-8000-00805f9b34fb"

def on_notify(sender, data):
    print(f"  [<< REPLY] from {sender.uuid[4:8]}: {data.hex(' ')}")

async def main():
    device = await BleakScanner.find_device_by_filter(
        lambda d, ad: TARGET_NAME.lower() in (d.name or ad.local_name or "").lower(),
        timeout=10.0,
    )
    if not device:
        print("Device not found!")
        return

    async with BleakClient(device) as client:
        print(f"Connected to {device.address}")
        for uuid in [CHAR_1234, CHAR_1235, CHAR_1236, CHAR_1237]:
            await client.start_notify(uuid, on_notify)

        # تجربة 1: إرسال طلب استعلام قياسي (Message Type 0x00 - Key-based Pairing Request)
        # مكون من 16 بايت (بايت النوع 0x00 + بايت الفلاج 0x00 + 14 بايت أصفار كاختبار آمن)
        probe_packet = bytes([0x00, 0x00] + [0x00] * 14)
        print(f"[>> SENDING] to 1234: {probe_packet.hex(' ')}")
        try:
            await client.write_gatt_char(CHAR_1234, probe_packet, response=True)
        except Exception as e:
            print(f"Write error: {e}")

        await asyncio.sleep(3)

        # تجربة 2: طلب بيانات إضافية (Message Type 0x10 - Action Request)
        action_packet = bytes([0x10, 0x00] + [0x00] * 14)
        print(f"[>> SENDING] to 1237: {action_packet.hex(' ')}")
        try:
            await client.write_gatt_char(CHAR_1237, action_packet, response=True)
        except Exception as e:
            print(f"Write error: {e}")

        await asyncio.sleep(3)

asyncio.run(main())