"""HORUS Engineering Lab — Fault-isolated, safety-gated diagnostic & virtual-firmware modules."""
from .safety_gate import OperationClass, OperationRequest, SafetyDecision, SafetyGate
from .firmware_triage import FirmwareTriageReport, build_ghidra_headless_argv, triage_firmware_file
from .touch_forensics import TouchFinding, analyze_touch_events
from .ai_diagnostic import EvidenceLabel, EvidenceItem, DiagnosticReport, diagnose_symptom
from .virtual_device import VirtualDeviceModel, VirtualDeviceSnapshot
from .adaptive_filter import AdaptiveEncConfig, CircularBufferAdaptiveEncFilter
from .audio_lab import LoopbackLatencyResult, anc_feasibility_verdict, estimate_loopback_latency_xcorr
from .hal_ble import (
    ALLOWED_READONLY_UUIDS,
    BleInspectionSummary,
    decode_ble_battery_byte,
    inspect_gatt_inventory,
    redact_mac,
)
from .fw_triage import StreamingFirmwareTriage, stream_triage_firmware
from .rag_diagnostic import FaultSymptom, RagDiagnosticOutput, RepairKnowledgeBase, diagnose_with_rag

__all__ = [
    "OperationClass",
    "OperationRequest",
    "SafetyDecision",
    "SafetyGate",
    "FirmwareTriageReport",
    "build_ghidra_headless_argv",
    "triage_firmware_file",
    "TouchFinding",
    "analyze_touch_events",
    "EvidenceLabel",
    "EvidenceItem",
    "DiagnosticReport",
    "diagnose_symptom",
    "VirtualDeviceModel",
    "VirtualDeviceSnapshot",
    "AdaptiveEncConfig",
    "CircularBufferAdaptiveEncFilter",
    "LoopbackLatencyResult",
    "anc_feasibility_verdict",
    "estimate_loopback_latency_xcorr",
    "ALLOWED_READONLY_UUIDS",
    "BleInspectionSummary",
    "decode_ble_battery_byte",
    "inspect_gatt_inventory",
    "redact_mac",
    "StreamingFirmwareTriage",
    "stream_triage_firmware",
    "FaultSymptom",
    "RagDiagnosticOutput",
    "RepairKnowledgeBase",
    "diagnose_with_rag",
]
