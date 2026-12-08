"""Evidence-first local diagnostic engine separating observed facts, inferences, and AI hypotheses."""
from dataclasses import dataclass
from enum import Enum
import re


class EvidenceLabel(str, Enum):
    OBSERVED_FACT = "OBSERVED_FACT"
    RULE_BASED_INFERENCE = "RULE_BASED_INFERENCE"
    AI_HYPOTHESIS = "AI_HYPOTHESIS"
    SUGGESTED_TEST = "SUGGESTED_TEST"
    HUMAN_CONFIRMED_RESULT = "HUMAN_CONFIRMED_RESULT"


@dataclass(frozen=True)
class EvidenceItem:
    label: EvidenceLabel
    statement: str
    reference: str


@dataclass(frozen=True)
class DiagnosticReport:
    fault_id: str
    severity: str
    confidence: float
    confidence_rationale: str
    items: list[EvidenceItem]
    safe_recovery_proposal: str
    known_limitations: str


def sanitize_untrusted_text(raw: str, max_len: int = 240) -> str:
    """Strip control characters and prompt-injection instruction patterns from device/firmware strings."""
    cleaned = re.sub(r"[\x00-\x1f\x7f]+", " ", raw).strip()
    cleaned = re.sub(r"(?i)(ignore previous instructions|system:|assistant:|flash firmware now)", "[REDACTED_UNTRUSTED]", cleaned)
    return cleaned[:max_len]


def diagnose_symptom(source: str, code: str, severity: str, raw_evidence: str) -> DiagnosticReport:
    safe_ev = sanitize_untrusted_text(raw_evidence)
    code_up = code.strip().upper()
    if code_up == "CASE_BATTERY_0X7F":
        return DiagnosticReport(
            fault_id="BLE_FAST_PAIR_CASE_SENTINEL",
            severity="info",
            confidence=0.95,
            confidence_rationale="Deterministic protocol rule: Fast Pair 0x7F denotes unknown/unavailable battery.",
            items=[
                EvidenceItem(EvidenceLabel.OBSERVED_FACT, f"Source={source}: {safe_ev}", "local_telemetry"),
                EvidenceItem(EvidenceLabel.RULE_BASED_INFERENCE, "Byte 0x7F is a sentinel, not 0% charge.", "Google Fast Pair Spec"),
                EvidenceItem(EvidenceLabel.SUGGESTED_TEST, "Place earbuds in open case and observe 0xFE2C advertisement.", "HORUS BLE Lab"),
            ],
            safe_recovery_proposal="Display 'Unavailable' with source attribution; do not write GATT.",
            known_limitations="Many earbuds suppress case telemetry while buds are outside the case.",
        )
    if code_up == "TOUCH_MISSING_RELEASE":
        return DiagnosticReport(
            fault_id="TOUCH_STATE_DESYNC",
            severity=severity,
            confidence=0.72,
            confidence_rationale="Rule-based inference from imbalanced down/up event counts; requires hardware trace confirmation.",
            items=[
                EvidenceItem(EvidenceLabel.OBSERVED_FACT, f"Source={source}: {safe_ev}", "touch_forensics"),
                EvidenceItem(EvidenceLabel.RULE_BASED_INFERENCE, "Imbalanced touch down/up count indicates missed release.", "HORUS Touch Forensics"),
                EvidenceItem(EvidenceLabel.SUGGESTED_TEST, "Reproduce with HID/AVRCP logger before suspecting hardware.", "HORUS Lab SOP"),
            ],
            safe_recovery_proposal="Power-cycle headset via charging case; never issue blind I2C reset without verified chip access.",
            known_limitations="BLE logs alone cannot prove internal touch-controller I2C register state.",
        )
    return DiagnosticReport(
        fault_id="UNKNOWN_SYMPTOM",
        severity=severity,
        confidence=0.25,
        confidence_rationale="No deterministic rule matched; marked low confidence pending additional measurements.",
        items=[
            EvidenceItem(EvidenceLabel.OBSERVED_FACT, f"Source={source}, code={code_up}: {safe_ev}", "raw_input"),
            EvidenceItem(EvidenceLabel.SUGGESTED_TEST, "Collect sanitized BLE/audio/event logs and re-run triage.", "HORUS Lab SOP"),
        ],
        safe_recovery_proposal="Read-only observation only; no automated write or firmware action permitted.",
        known_limitations="Offline rule set does not cover unverified vendor-proprietary fault codes.",
    )
