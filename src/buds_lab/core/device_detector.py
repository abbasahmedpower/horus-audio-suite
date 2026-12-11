"""
Device detection and capability discovery for Redmi Buds 4 Lite.

Core Principle:
- Never assume a capability (e.g., Case battery, charging state, or SBC-XQ) is supported
  until observed in live telemetry or OS diagnostics.
- BLE RSSI reflects BLE advertising signal only, not Bluetooth Classic A2DP audio link quality.
"""

from __future__ import annotations

from dataclasses import dataclass, field

DEFAULT_TARGET_NAME = "Redmi Buds 4 Lite"
FAST_PAIR_SERVICE_UUID = "0000fe2c-0000-1000-8000-00805f9b34fb"

# Documented Xiaomi hardware behavior for Redmi Buds 4 Lite
HARDWARE_SPECS = {
    "model": "Redmi Buds 4 Lite",
    "driver_mm": 12,
    "documented_profiles": ("A2DP", "AVRCP", "HFP"),
    "low_latency_activation": "Press and hold touch areas on BOTH earbuds simultaneously for 1.5s.",
    "low_latency_deactivation": "Place both earbuds in the charging case and close the lid.",
}


@dataclass
class DeviceCapabilities:
    """Observed (not assumed) capabilities of the connected earbuds."""

    left_battery_observed: bool = False
    right_battery_observed: bool = False
    case_battery_observed: bool = False
    charging_state_observed: bool = False
    fast_pair_observed: bool = False
    gatt_services: list[str] = field(default_factory=list)


# IEEE MAC OUI prefixes (public IEEE MA-L registrations; heuristic fallback ONLY — never model proof)
KNOWN_AUDIO_OUIS: dict[str, str] = {
    "28:6C:07": "Xiaomi",
    "64:CE:01": "Xiaomi",
    "7C:1C:68": "Xiaomi",
    "D4:97:0B": "Xiaomi",
    "04:52:C7": "Bose",
    "2C:41:A1": "Bose",
    "00:1A:80": "Sony",
    "AC:80:0A": "Sony",
    "3C:5A:B4": "Google",
    "F4:F5:D8": "Google",
}


@dataclass(frozen=True)
class IdentificationResult:
    display_name: str
    brand: str | None
    model_id: str | None
    stage: str
    confidence_score: float
    source: str
    oui_vendor: str | None = None
    is_catalog_match: bool = False


def lookup_oui_vendor(mac_address: str | None) -> str | None:
    if not mac_address:
        return None
    parts = [p for p in mac_address.upper().replace("-", ":").split(":") if len(p) == 2]
    if len(parts) < 3:
        return None
    prefix = ":".join(parts[:3])
    return KNOWN_AUDIO_OUIS.get(prefix)


def identify_earbuds_pipeline(
    catalog_entries: list[dict[str, object]],
    *,
    bt_name: str | None = None,
    mac_address: str | None = None,
    fast_pair_model_id_hex: str | None = None,
    manufacturer_ids: tuple[int, ...] = (),
) -> IdentificationResult:
    """4-stage read-only identification pipeline:
    1. Fast Pair 24-bit Model ID -> catalog (confidence 0.98)
    2. Exact Bluetooth name -> catalog (confidence 0.90 with vendor ID / 0.85 name only)
    3. Name / Vendor ID / OUI heuristics (confidence 0.55..0.70, NOT a catalog match)
    4. Unknown fallback (confidence 0.10)
    """
    clean_name = (bt_name or "").strip()
    oui_vendor = lookup_oui_vendor(mac_address)
    norm_fp = (fast_pair_model_id_hex or "").strip().lower().removeprefix("0x")

    # Stage 1: Fast Pair Model ID
    if len(norm_fp) == 6:
        for entry in catalog_entries:
            if str(entry.get("fast_pair_model_id") or "").strip().lower() == norm_fp:
                return IdentificationResult(
                    display_name=str(entry["display_name"]),
                    brand=str(entry.get("brand") or ""),
                    model_id=str(entry["model_id"]),
                    stage="FAST_PAIR_MODEL_ID",
                    confidence_score=0.98,
                    source="FAST_PAIR_ADVERTISEMENT",
                    oui_vendor=oui_vendor,
                    is_catalog_match=True,
                )

    # Stage 2: Exact BT name match in catalog
    if clean_name:
        for entry in catalog_entries:
            exact_names = [str(n).lower() for n in (entry.get("exact_bt_names") or ())]
            if clean_name.lower() in exact_names:
                vid_raw = str(entry.get("vendor_id") or "").lower().removeprefix("0x")
                vid_int = int(vid_raw, 16) if vid_raw else None
                vid_match = vid_int is not None and vid_int in manufacturer_ids
                return IdentificationResult(
                    display_name=str(entry["display_name"]),
                    brand=str(entry.get("brand") or ""),
                    model_id=str(entry["model_id"]),
                    stage="CATALOG_EXACT_NAME",
                    confidence_score=0.90 if vid_match else 0.85,
                    source="FAST_PAIR_ADVERTISEMENT" if vid_match else "AUDIO_MANAGER_HEADSET",
                    oui_vendor=oui_vendor,
                    is_catalog_match=True,
                )

    # Stage 3: Name / Vendor ID / OUI heuristics (explicitly non-catalog, never fabricates model_id)
    name_lower = clean_name.lower()
    inferred_brand: str | None = None
    score = 0.0
    if 0x038F in manufacturer_ids or any(tok in name_lower for tok in ("redmi", "xiaomi", "mi ")):
        inferred_brand = "Xiaomi"
        score = 0.68 if 0x038F in manufacturer_ids else 0.60
    elif 0x009E in manufacturer_ids or "bose" in name_lower:
        inferred_brand = "Bose"
        score = 0.68 if 0x009E in manufacturer_ids else 0.60
    elif 0x00E0 in manufacturer_ids or "pixel buds" in name_lower:
        inferred_brand = "Google"
        score = 0.65
    elif oui_vendor is not None:
        inferred_brand = oui_vendor
        score = 0.55

    if inferred_brand is not None:
        return IdentificationResult(
            display_name=clean_name or f"Unknown {inferred_brand} Audio Device",
            brand=inferred_brand,
            model_id=None,
            stage="NAME_OR_OUI_HEURISTIC",
            confidence_score=score,
            source="UNKNOWN",
            oui_vendor=oui_vendor,
            is_catalog_match=False,
        )

    # Stage 4: Unknown fallback
    return IdentificationResult(
        display_name=clean_name or "Unknown Bluetooth Device",
        brand=None,
        model_id=None,
        stage="UNKNOWN_FALLBACK",
        confidence_score=0.10,
        source="UNKNOWN",
        oui_vendor=oui_vendor,
        is_catalog_match=False,
    )


def is_target_device(
    name: str | None,
    address: str,
    known_addresses: set[str],
    target_name: str = DEFAULT_TARGET_NAME,
) -> bool:
    """Return True if the BLE advertisement matches the target device name or tracked RPA."""
    if address in known_addresses:
        return True
    if name and target_name.lower() in name.lower():
        known_addresses.add(address)
        return True
    return False
