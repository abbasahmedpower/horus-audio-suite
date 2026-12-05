# HORUS Device Adapter Guide

## Adding a New Device Pack (Zero Core Edits)
Use the generator CLI:
```bash
python scripts/create_device_pack.py --vendor "VendorName" --model "Buds Model" --model-number "MDL-01" [--custom-adapter]
```

### Case 1 — Simple Device (No Custom Protocol)
Provide `device.json`, `capabilities.json`, and `fixtures/`. `DeviceAdapterRegistry` registers it with `SimpleProfileAdapter`.

### Case 2 — Vendor-Specific Device
Pass `--custom-adapter` and implement `EarbudDeviceAdapter` in `devices/<vendor>/<pack_id>/protocol/adapter.py` exposing `create_adapter_class()`. All vendor parsing stays isolated inside the pack directory.

### Case 3 — Unknown Protocol
Unrecognized devices resolve to `GenericUnknownProtocolAdapter`, exposing basic identity while keeping capabilities `UNKNOWN` and blocking all undocumented writes.

### Proof of Extensibility
`devices/mock_vendor/mock_buds_pro/` is a simulated test pack verified in `tests/test_device_packs_and_virtual_firmware.py` alongside `devices/redmi/redmi_buds_4_lite/` with zero changes to `src/buds_lab/core/`.
