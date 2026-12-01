# HORUS — Redmi Buds 4 Lite Lab (v2)

> **Evidence-First, Read-Only-by-Default Bluetooth, DSP, and Acoustic Latency Lab for Redmi Buds 4 Lite.**  
> Core modules never perform GATT writes or unverified OS mutations.

## Quick Summary (العربية)
* **المبدأ الهندسي:** الوضع الافتراضي لجميع الأدوات هو **Read-Only**؛ لا يتم تعديل إعدادات النظام أو تفعيل بروفايل EQ كحقيقة إلا بعد القياس الفعلي.
* **محرك الـ DSP:** يحسب الاستجابة المجمّعة للفلاتر عبر كامل الطيف (`20 Hz - 20 kHz`) لتحديد أعلى Peak وحساب `Preamp` سلبي آمن في Equalizer APO (بدون أوامر `Limiter:` غير المدعومة).
* **مراقبة البطارية والقدرات:** تكتشف قدرات السماعة فعلياً دون افتراض ظهور بطارية العلبة، ولا ترسل تنبيهات على قراءات قديمة أو غير متاحة (`0x7F`).
* **وضع الألعاب (Low Latency Mode):** اضغط مطولاً على منطقتي اللمس في الفردتين معاً لمدة **1.5 ثانية** لتفعيله، وضع السماعتين في العلبة وأغلقها لإيقافه.

---

## Architecture (`src/buds_lab/`)

```text
buds-ble-lab/
├── src/buds_lab/
│   ├── core/
│   │   ├── bluetooth_scanner.py     # Passive BLE advertising scanner
│   │   ├── gatt_reader.py           # Read-only GATT inspector
│   │   └── device_detector.py       # Capability-first device detection
│   ├── audio/
│   │   ├── dsp_engine.py            # RBJ biquad transfer-function summation & headroom
│   │   ├── dsp_preset_generator.py  # Exports Equalizer APO & EasyEffects presets
│   │   ├── frequency_analyzer.py    # FR deviation analyzer (measurement.json)
│   │   └── latency_analyzer.py      # External-mic acoustic cross-correlation analyzer
│   ├── monitoring/
│   │   ├── buds_monitor.py          # Live 0xFE2C telemetry & --background mode
│   │   ├── battery_monitor.py       # Staleness-safe Fast Pair battery decoder
│   │   └── notification_manager.py  # Windows Toast & audio alerts
│   └── platforms/
│       ├── windows/
│       │   ├── audio_audit.py       # Read-only Windows PnP, HFP, AVRCP audit
│       │   ├── windows_audio.py     # Isolated OS modification & rollback module
│       │   └── Windows-Audio-Diagnostic.ps1
│       └── linux/
│           ├── pipewire_audit.py    # PipeWire / WirePlumber negotiated codec audit
│           ├── wireplumber.py       # Reversible WirePlumber 0.5+ .conf helper
│           └── easyeffects.py       # EasyEffects preset installer
├── dsp_profiles/
│   ├── redmi_buds4_lite/            # default.json, experimental_bass.json, ear_tips_converter.json, measurement.json
│   ├── windows/                     # redmi_buds4_lite_eq.txt
│   └── linux/                       # redmi_buds4_lite.easyeffects
├── research_archive/                # Isolated legacy scripts (probe_buds.py, dumps, logs)
├── tests/                           # test_bluetooth.py, test_dsp.py, test_latency.py
├── pyproject.toml
├── requirements.txt
└── RUN_WINDOWS_AUDIT.bat
```

## Running Tests & Tools

```powershell
$env:PYTHONPATH = "src"

# 1. Run full automated test suite
python -m unittest discover -s tests -v

# 2. Generate DSP presets (summed-peak Preamp)
python -m buds_lab.audio.dsp_preset_generator --profile default

# 3. Read-only Windows Audio & Bluetooth audit
python -m buds_lab.platforms.windows.audio_audit

# 4. Offline Fast Pair replay test
python -m buds_lab.monitoring.buds_monitor --replay-log research_archive/traffic_log.txt --no-sound
```
