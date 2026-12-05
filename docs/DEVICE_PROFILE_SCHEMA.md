# HORUS Device Profile Schema (`v1.0.0`)

Validated by `validate_device_profile()` in `src/buds_lab/core/device_sdk.py`.

## `device.json`
- `schema_version` (`string`, required): Must match `1.x` (e.g., `"1.0.0"`).
- `pack_id` (`string`, required): Unique snake_case identifier.
- `brand` (`string`, required): Vendor name.
- `model` (`string`, required): Human-readable model name.
- `model_number` (`string`, required): Exact hardware model identifier (e.g., `"M2231E1"`).
- `protocol_version` (`string`, required): Pack protocol version.
- `matching_rules` (`object`, required): `name_substrings`, `service_uuids`, `manufacturer_ids`.
- `audio_defaults` (`object`, optional): Recommended preset and documented profiles.

## `capabilities.json`
Maps capability keys to:
- `state`: One of `SUPPORTED`, `UNSUPPORTED`, `UNKNOWN`, `NOT_TESTED`, `EXPERIMENTAL`.
- `evidence`: `evidence_source`, `firmware_version`, `hardware_revision`, `test_result`, `confidence`, `last_verified_time`, `platform_limitations`.
