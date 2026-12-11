"""
HORUS Universal Device Adapter SDK & Device Pack Registry.

Architectural Rules:
- Core contains ZERO vendor-specific UUIDs, commands, or hardcoded device assumptions.
- All capabilities default to UNKNOWN or NOT_TESTED until backed by evidence metadata.
- Read-only by default: no undocumented GATT writes or firmware flashing.
"""

from __future__ import annotations

import importlib.util
import json
import sys
from abc import ABC, abstractmethod
from dataclasses import dataclass, field
from enum import Enum
from pathlib import Path
from typing import Any


SCHEMA_VERSION = "1.0.0"
MAX_PACK_JSON_BYTES = 256 * 1024


class SdkCapabilityState(str, Enum):
    SUPPORTED = "SUPPORTED"
    READABLE = "READABLE"
    WRITABLE = "WRITABLE"
    UNSUPPORTED = "UNSUPPORTED"
    UNKNOWN = "UNKNOWN"
    NOT_TESTED = "NOT_TESTED"
    EXPERIMENTAL = "EXPERIMENTAL"


class CapabilityAccessMode(str, Enum):
    READABLE = "READABLE"
    WRITABLE = "WRITABLE"
    UNSUPPORTED = "UNSUPPORTED"
    UNKNOWN = "UNKNOWN"


@dataclass(frozen=True)
class CapabilityEvidence:
    evidence_source: str = "none"
    evidence_file: str | None = None
    telemetry_source: str = "UNKNOWN"
    firmware_version: str | None = None
    hardware_revision: str | None = None
    test_result: str = "not_run"
    confidence: str = "none"
    last_verified_time: str | None = None
    platform_limitations: tuple[str, ...] = ()


@dataclass(frozen=True)
class CapabilityEntry:
    name: str
    state: SdkCapabilityState = SdkCapabilityState.UNKNOWN
    access_mode: CapabilityAccessMode = CapabilityAccessMode.UNKNOWN
    evidence: CapabilityEvidence = field(default_factory=CapabilityEvidence)


@dataclass(frozen=True)
class DeviceIdentity:
    brand: str
    model: str
    model_number: str
    hardware_revision: str | None = None
    firmware_revision: str | None = None
    transport_address: str | None = None


@dataclass(frozen=True)
class BatterySnapshot:
    left_percent: int | None = None
    right_percent: int | None = None
    case_percent: int | None = None
    left_charging: bool = False
    right_charging: bool = False
    case_charging: bool = False
    freshness: str = "UNAVAILABLE"
    confidence: str = "None"
    source: str = "None"


@dataclass(frozen=True)
class TouchEvent:
    gesture: str
    side: str = "UNKNOWN"  # LEFT / RIGHT / BOTH / UNKNOWN (never fabricate side)
    timestamp_s: float = 0.0
    source: str = "host_media_session"


@dataclass(frozen=True)
class MatchingRules:
    name_substrings: tuple[str, ...] = ()
    service_uuids: tuple[str, ...] = ()
    manufacturer_ids: tuple[int, ...] = ()


@dataclass(frozen=True)
class DeviceProfile:
    schema_version: str
    pack_id: str
    identity: DeviceIdentity
    protocol_version: str
    matching_rules: MatchingRules
    capabilities: dict[str, CapabilityEntry]
    audio_defaults: dict[str, Any] = field(default_factory=dict)
    pack_dir: Path | None = None


class ProfileValidationError(ValueError):
    """Raised when a device pack manifest or capability file fails schema validation."""


def validate_device_profile(device_data: dict[str, Any], capabilities_data: dict[str, Any] | None = None, pack_dir: Path | None = None) -> DeviceProfile:
    required_top = ("schema_version", "pack_id", "brand", "model", "model_number", "protocol_version", "matching_rules")
    for key in required_top:
        if key not in device_data or not str(device_data[key]).strip():
            raise ProfileValidationError(f"Missing or empty required field: {key}")

    schema_ver = str(device_data["schema_version"])
    if not schema_ver.startswith("1."):
        raise ProfileValidationError(f"Unsupported schema_version '{schema_ver}' (expected 1.x)")

    rules_raw = device_data["matching_rules"]
    if not isinstance(rules_raw, dict):
        raise ProfileValidationError("matching_rules must be an object")

    rules = MatchingRules(
        name_substrings=tuple(str(x) for x in rules_raw.get("name_substrings", ())),
        service_uuids=tuple(str(x).lower() for x in rules_raw.get("service_uuids", ())),
        manufacturer_ids=tuple(int(x) for x in rules_raw.get("manufacturer_ids", ())),
    )

    caps: dict[str, CapabilityEntry] = {}
    raw_caps = (capabilities_data or {}).get("capabilities", {})
    if not isinstance(raw_caps, dict):
        raise ProfileValidationError("capabilities must be a mapping")

    for cap_name, raw_entry in raw_caps.items():
        if not isinstance(raw_entry, dict):
            raise ProfileValidationError(f"Capability '{cap_name}' must be an object")
        state_str = str(raw_entry.get("state", "UNKNOWN"))
        try:
            state = SdkCapabilityState(state_str)
        except ValueError as exc:
            raise ProfileValidationError(f"Invalid capability state '{state_str}' for '{cap_name}'") from exc
        raw_access = raw_entry.get("access_mode")
        if raw_access is not None:
            try:
                access_mode = CapabilityAccessMode(str(raw_access))
            except ValueError as exc:
                raise ProfileValidationError(f"Invalid access_mode '{raw_access}' for '{cap_name}'") from exc
        else:
            access_mode = {
                SdkCapabilityState.READABLE: CapabilityAccessMode.READABLE,
                SdkCapabilityState.WRITABLE: CapabilityAccessMode.WRITABLE,
                SdkCapabilityState.SUPPORTED: CapabilityAccessMode.READABLE,
                SdkCapabilityState.UNSUPPORTED: CapabilityAccessMode.UNSUPPORTED,
            }.get(state, CapabilityAccessMode.UNKNOWN)

        ev_raw = raw_entry.get("evidence", {})
        evidence = CapabilityEvidence(
            evidence_source=str(ev_raw.get("evidence_source", "none")),
            evidence_file=ev_raw.get("evidence_file"),
            telemetry_source=str(ev_raw.get("telemetry_source", "UNKNOWN")),
            firmware_version=ev_raw.get("firmware_version"),
            hardware_revision=ev_raw.get("hardware_revision"),
            test_result=str(ev_raw.get("test_result", "not_run")),
            confidence=str(ev_raw.get("confidence", "none")),
            last_verified_time=ev_raw.get("last_verified_time"),
            platform_limitations=tuple(str(p) for p in ev_raw.get("platform_limitations", ())),
        )
        caps[cap_name] = CapabilityEntry(name=cap_name, state=state, access_mode=access_mode, evidence=evidence)

    return DeviceProfile(
        schema_version=schema_ver,
        pack_id=str(device_data["pack_id"]),
        identity=DeviceIdentity(
            brand=str(device_data["brand"]),
            model=str(device_data["model"]),
            model_number=str(device_data["model_number"]),
            hardware_revision=device_data.get("hardware_revision"),
            firmware_revision=device_data.get("firmware_revision"),
        ),
        protocol_version=str(device_data["protocol_version"]),
        matching_rules=rules,
        capabilities=caps,
        audio_defaults=dict(device_data.get("audio_defaults", {})),
        pack_dir=pack_dir,
    )


class EarbudDeviceAdapter(ABC):
    """Unified read-only-by-default Device Adapter SDK contract."""

    def __init__(self, profile: DeviceProfile) -> None:
        self.profile = profile
        self.connected = False

    @property
    def identity(self) -> DeviceIdentity:
        return self.profile.identity

    def matches(self, device_name: str | None, service_uuids: tuple[str, ...] = (), manufacturer_ids: tuple[int, ...] = ()) -> bool:
        rules = self.profile.matching_rules
        if device_name:
            lowered = device_name.lower()
            if any(sub.lower() in lowered for sub in rules.name_substrings):
                return True
        norm_uuids = {u.lower() for u in service_uuids}
        if any(u in norm_uuids for u in rules.service_uuids):
            return True
        if any(m in manufacturer_ids for m in rules.manufacturer_ids):
            return True
        return False

    def capability_state(self, capability_name: str) -> SdkCapabilityState:
        entry = self.profile.capabilities.get(capability_name)
        return entry.state if entry is not None else SdkCapabilityState.UNKNOWN

    @abstractmethod
    def connect(self) -> bool: ...

    @abstractmethod
    def disconnect(self) -> None: ...

    @abstractmethod
    def parse_telemetry(self, payload: bytes, service_uuid: str | None = None) -> BatterySnapshot: ...

    def interpret_touch(self, raw_event: dict[str, Any]) -> TouchEvent:
        return TouchEvent(
            gesture=str(raw_event.get("gesture", "UNKNOWN")),
            side="UNKNOWN",
            timestamp_s=float(raw_event.get("timestamp_s", 0.0)),
            source="host_media_session",
        )

    def firmware_capability_report(self) -> dict[str, Any]:
        return {
            "pack_id": self.profile.pack_id,
            "ota_supported": self.capability_state("vendor_ota_update") == SdkCapabilityState.SUPPORTED,
            "virtual_lab_supported": True,
        }

    def diagnostics(self) -> dict[str, Any]:
        return {
            "pack_id": self.profile.pack_id,
            "brand": self.identity.brand,
            "model": self.identity.model,
            "model_number": self.identity.model_number,
            "connected": self.connected,
            "protocol_version": self.profile.protocol_version,
        }


class SimpleProfileAdapter(EarbudDeviceAdapter):
    """Case 1 adapter for devices that need only profile + capabilities + fixtures (no custom protocol)."""

    def connect(self) -> bool:
        self.connected = True
        return True

    def disconnect(self) -> None:
        self.connected = False

    def parse_telemetry(self, payload: bytes, service_uuid: str | None = None) -> BatterySnapshot:
        return BatterySnapshot(freshness="UNAVAILABLE", confidence="None", source="SimpleProfile")


class GenericUnknownProtocolAdapter(EarbudDeviceAdapter):
    """Case 3 fallback adapter for unrecognized devices: exposes identity, marks unknown features UNKNOWN, never writes."""

    def connect(self) -> bool:
        self.connected = True
        return True

    def disconnect(self) -> None:
        self.connected = False

    def parse_telemetry(self, payload: bytes, service_uuid: str | None = None) -> BatterySnapshot:
        return BatterySnapshot(freshness="UNAVAILABLE", confidence="None", source="UnknownProtocol")


class DeviceAdapterRegistry:
    """Discovers and registers device packs safely without modifying Core.

    Security:
    - Declarative JSON packs only by default (`allow_code_adapters=False`).
    - Rejects path traversal, symlinks escaping `pack_dir`, oversized files (>256 KiB),
      and duplicate `pack_id` registrations.
    """

    def __init__(self, allow_code_adapters: bool = False) -> None:
        self._factories: dict[str, tuple[DeviceProfile, type[EarbudDeviceAdapter]]] = {}
        self.allow_code_adapters = allow_code_adapters

    @staticmethod
    def _safe_read_json(pack_root: Path, candidate: Path) -> dict[str, Any]:
        resolved_root = pack_root.resolve()
        resolved_file = candidate.resolve()
        try:
            resolved_file.relative_to(resolved_root)
        except ValueError as exc:
            raise ProfileValidationError(f"Path traversal blocked: {candidate}") from exc
        if resolved_file.stat().st_size > MAX_PACK_JSON_BYTES:
            raise ProfileValidationError(f"Pack file exceeds {MAX_PACK_JSON_BYTES} bytes: {candidate.name}")
        data = json.loads(resolved_file.read_text(encoding="utf-8"))
        if not isinstance(data, dict):
            raise ProfileValidationError(f"Expected JSON object in {candidate.name}")
        return data

    def register_pack_dir(self, pack_dir: Path) -> DeviceProfile:
        device_file = pack_dir / "device.json"
        caps_file = pack_dir / "capabilities.json"
        if not device_file.exists():
            raise ProfileValidationError(f"Missing device.json in {pack_dir}")

        device_data = self._safe_read_json(pack_dir, device_file)
        caps_data = self._safe_read_json(pack_dir, caps_file) if caps_file.exists() else {}
        profile = validate_device_profile(device_data, caps_data, pack_dir=pack_dir)

        if profile.pack_id in self._factories:
            raise ProfileValidationError(f"Duplicate pack_id '{profile.pack_id}'")

        adapter_cls: type[EarbudDeviceAdapter] = SimpleProfileAdapter
        adapter_py = pack_dir / "protocol" / "adapter.py"
        if self.allow_code_adapters and adapter_py.exists():
            resolved_py = adapter_py.resolve()
            try:
                resolved_py.relative_to(pack_dir.resolve())
            except ValueError as exc:
                raise ProfileValidationError(f"Adapter path traversal blocked: {adapter_py}") from exc
            mod_name = f"horus_pack_{profile.pack_id.replace('-', '_')}"
            spec = importlib.util.spec_from_file_location(mod_name, resolved_py)
            if spec and spec.loader:
                mod = importlib.util.module_from_spec(spec)
                sys.modules[mod_name] = mod
                spec.loader.exec_module(mod)
                if hasattr(mod, "create_adapter_class"):
                    adapter_cls = mod.create_adapter_class()
                elif hasattr(mod, "Adapter"):
                    adapter_cls = mod.Adapter

        self._factories[profile.pack_id] = (profile, adapter_cls)
        return profile

    def discover_packs(self, devices_root: Path) -> list[DeviceProfile]:
        loaded: list[DeviceProfile] = []
        if not devices_root.exists():
            return loaded
        for device_json in sorted(devices_root.glob("*/*/device.json")):
            loaded.append(self.register_pack_dir(device_json.parent))
        return loaded

    def resolve_adapter(
        self,
        device_name: str | None,
        service_uuids: tuple[str, ...] = (),
        manufacturer_ids: tuple[int, ...] = (),
    ) -> EarbudDeviceAdapter:
        for profile, adapter_cls in self._factories.values():
            candidate = adapter_cls(profile)
            if candidate.matches(device_name, service_uuids, manufacturer_ids):
                return candidate

        fallback_profile = DeviceProfile(
            schema_version=SCHEMA_VERSION,
            pack_id="generic_unknown",
            identity=DeviceIdentity(
                brand="Unknown",
                model=device_name or "Unknown Bluetooth Audio Device",
                model_number="UNKNOWN",
            ),
            protocol_version="0.0.0",
            matching_rules=MatchingRules(),
            capabilities={},
        )
        return GenericUnknownProtocolAdapter(fallback_profile)

    def registered_pack_ids(self) -> list[str]:
        return sorted(self._factories.keys())
