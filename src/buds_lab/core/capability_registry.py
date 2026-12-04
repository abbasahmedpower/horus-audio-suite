"""
HORUS V3 Device Capability Discovery & Evidence Registry.

Rules:
- NEVER hardcode multipoint, dual-A2DP, internal audio mixing, or auto call-priority
  as VERIFIED_SUPPORTED. All default to NOT_TESTED / UNKNOWN until physical evidence
  is recorded.
"""

from __future__ import annotations

import json
from dataclasses import asdict, dataclass
from datetime import datetime, timezone
from enum import Enum
from pathlib import Path


class CapabilityStatus(str, Enum):
    OFFICIAL_SUPPORTED = "OFFICIAL_SUPPORTED"
    VERIFIED_SUPPORTED = "VERIFIED_SUPPORTED"
    OBSERVED_ONLY = "OBSERVED_ONLY"
    PARTIALLY_SUPPORTED = "PARTIALLY_SUPPORTED"
    VERIFIED_UNSUPPORTED = "VERIFIED_UNSUPPORTED"
    NOT_TESTED = "NOT_TESTED"
    UNKNOWN = "UNKNOWN"


MULTIPOINT_CAPABILITIES = (
    "native_multipoint",
    "two_simultaneous_a2dp_streams",
    "a2dp_plus_hfp_cross_host",
    "internal_audio_mixing",
    "automatic_call_priority",
    "automatic_media_resumption",
)


@dataclass
class CapabilityRecord:
    capability_name: str
    detection_method: str
    hardware_model: str
    firmware_version: str | None
    operating_system: str
    test_conditions: str
    actual_result: str
    evidence: str
    confidence: str
    last_verification_time: str | None
    status: CapabilityStatus = CapabilityStatus.NOT_TESTED


class CapabilityRegistry:
    """Persistent capability registry defaulting all unverified hardware claims to NOT_TESTED."""

    def __init__(self, hardware_model: str = "Redmi Buds 4 Lite", operating_system: str = "Windows/Linux/Android") -> None:
        self.hardware_model = hardware_model
        self.operating_system = operating_system
        self._records: dict[str, CapabilityRecord] = {
            cap: CapabilityRecord(
                capability_name=cap,
                detection_method="physical_test_matrix",
                hardware_model=hardware_model,
                firmware_version=None,
                operating_system=operating_system,
                test_conditions="Not yet executed on physical hardware",
                actual_result="Not tested",
                evidence="None",
                confidence="None",
                last_verification_time=None,
                status=CapabilityStatus.NOT_TESTED,
            )
            for cap in MULTIPOINT_CAPABILITIES
        }

    def get(self, capability_name: str) -> CapabilityRecord:
        return self._records[capability_name]

    def record_evidence(
        self,
        capability_name: str,
        status: CapabilityStatus,
        actual_result: str,
        evidence: str,
        test_conditions: str,
        operating_system: str,
        detection_method: str = "physical_device_test",
        confidence: str = "High",
        firmware_version: str | None = None,
    ) -> CapabilityRecord:
        rec = CapabilityRecord(
            capability_name=capability_name,
            detection_method=detection_method,
            hardware_model=self.hardware_model,
            firmware_version=firmware_version,
            operating_system=operating_system,
            test_conditions=test_conditions,
            actual_result=actual_result,
            evidence=evidence,
            confidence=confidence,
            last_verification_time=datetime.now(timezone.utc).isoformat(),
            status=status,
        )
        self._records[capability_name] = rec
        return rec

    def is_verified_supported(self, capability_name: str) -> bool:
        rec = self._records.get(capability_name)
        return rec is not None and rec.status == CapabilityStatus.VERIFIED_SUPPORTED

    def save(self, path: Path) -> None:
        path.parent.mkdir(parents=True, exist_ok=True)
        serializable = {k: {**asdict(v), "status": v.status.value} for k, v in self._records.items()}
        path.write_text(json.dumps(serializable, indent=2, ensure_ascii=False), encoding="utf-8")

    @classmethod
    def load(cls, path: Path) -> "CapabilityRegistry":
        reg = cls()
        if not path.exists():
            return reg
        raw = json.loads(path.read_text(encoding="utf-8"))
        for k, v in raw.items():
            v["status"] = CapabilityStatus(v["status"])
            reg._records[k] = CapabilityRecord(**v)
        return reg
