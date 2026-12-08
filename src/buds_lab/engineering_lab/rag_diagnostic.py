"""Schema-validated local RAG diagnostic module enforcing OBSERVED_FACT vs AI_HYPOTHESIS separation."""
from __future__ import annotations

import json
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

from .ai_diagnostic import EvidenceItem, EvidenceLabel

REQUIRED_KB_FIELDS = ("id", "sources", "codes", "hypothesis", "safe_actions")


@dataclass(frozen=True)
class FaultSymptom:
    source: str
    code: str
    severity: str
    raw_data: dict[str, Any] = field(default_factory=dict)


@dataclass(frozen=True)
class RagDiagnosticOutput:
    safety_gate_mode: str
    observed_facts: list[EvidenceItem]
    ai_hypotheses: list[EvidenceItem]
    safe_user_actions: list[str]
    confidence: float


def validate_kb_entry(entry: Any) -> bool:
    if not isinstance(entry, dict):
        return False
    for key in REQUIRED_KB_FIELDS:
        if key not in entry:
            return False
    if not isinstance(entry["id"], str) or not entry["id"].strip():
        return False
    if not isinstance(entry["sources"], list) or not all(isinstance(s, str) for s in entry["sources"]):
        return False
    if not isinstance(entry["codes"], list) or not all(isinstance(c, str) for c in entry["codes"]):
        return False
    if not isinstance(entry["hypothesis"], str) or not entry["hypothesis"].strip():
        return False
    if not isinstance(entry["safe_actions"], list) or not all(isinstance(a, str) for a in entry["safe_actions"]):
        return False
    return True


DEFAULT_REPAIR_KB: list[dict[str, Any]] = [
    {
        "id": "KB_TOUCH_CHATTER",
        "sources": ["touch", "avrcp", "hid"],
        "codes": ["OBSERVED_TOUCH_CHATTER_BURST", "OBSERVED_PROLONGED_TOUCH_HOLD"],
        "hypothesis": "Capacitive stem moisture, debris, or low-voltage touch controller reset.",
        "safe_actions": [
            "Wipe earbud touch area dry with a microfiber cloth.",
            "Charge earbuds above 25% in the case and re-test.",
        ],
    },
    {
        "id": "KB_AUDIO_LIMITER_OVERLOAD",
        "sources": ["audio", "dsp"],
        "codes": ["DSP_LIMITER_ENGAGED", "HIGH_GAIN_OVERLOAD"],
        "hypothesis": "Excessive digital boost is saturating the -1.0 dBTP safety limiter.",
        "safe_actions": [
            "Reduce HORUS MaxBoost by 6-12 dB to restore dynamic range.",
            "Reset 10-band EQ to 0 dB flat and verify headroom.",
        ],
    },
    {
        "id": "KB_BATTERY_UNAVAILABLE",
        "sources": ["ble", "fast_pair"],
        "codes": ["BATTERY_UNAVAILABLE", "LOW_BATTERY"],
        "hypothesis": "Case or earbud battery telemetry is unavailable (0x7F sentinel) or low-voltage.",
        "safe_actions": [
            "Open the charging case lid near the host to refresh passive Fast Pair broadcast.",
            "Do not perform undocumented GATT writes.",
        ],
    },
]


class RepairKnowledgeBase:
    def __init__(self, kb_path: str | Path | None = None) -> None:
        self.entries: list[dict[str, Any]] = []
        if kb_path is not None:
            path = Path(kb_path)
            if path.is_file():
                loaded = json.loads(path.read_text(encoding="utf-8"))
                if not isinstance(loaded, list):
                    raise ValueError("Repair KB JSON root must be a list of entries")
                self.entries = [e for e in loaded if validate_kb_entry(e)]
        if not self.entries:
            self.entries = [e for e in DEFAULT_REPAIR_KB if validate_kb_entry(e)]

    def search(self, symptom: FaultSymptom, top_k: int = 3) -> list[dict[str, Any]]:
        scored: list[tuple[int, dict[str, Any]]] = []
        for entry in self.entries:
            score = (
                (2 if symptom.source in entry["sources"] else 0)
                + (5 if symptom.code in entry["codes"] else 0)
            )
            if score > 0:
                scored.append((score, entry))
        scored.sort(key=lambda item: item[0], reverse=True)
        return [item[1] for item in scored[: max(top_k, 1)]]


def diagnose_with_rag(
    symptom: FaultSymptom,
    kb: RepairKnowledgeBase | None = None,
) -> RagDiagnosticOutput:
    """Produces a safety-gated diagnostic output strictly separating OBSERVED_FACT from AI_HYPOTHESIS."""
    knowledge = kb or RepairKnowledgeBase()
    matches = knowledge.search(symptom, top_k=3)

    observed = [
        EvidenceItem(
            label=EvidenceLabel.OBSERVED_FACT,
            statement=f"Observed {symptom.code} (severity={symptom.severity}) with payload keys={sorted(symptom.raw_data.keys())}",
            reference=symptom.source,
        )
    ]

    if not matches:
        return RagDiagnosticOutput(
            safety_gate_mode="READ_ONLY",
            observed_facts=observed,
            ai_hypotheses=[
                EvidenceItem(
                    label=EvidenceLabel.AI_HYPOTHESIS,
                    statement="No local KB match found; collect additional passive telemetry before taking action.",
                    reference="rag_diagnostic",
                )
            ],
            safe_user_actions=["Keep device in read-only monitoring mode and capture fresh logs."],
            confidence=0.25,
        )

    hypotheses: list[EvidenceItem] = []
    actions: list[str] = []
    for m in matches:
        hypotheses.append(
            EvidenceItem(
                label=EvidenceLabel.AI_HYPOTHESIS,
                statement=m["hypothesis"],
                reference=f"rag_kb:{m['id']}",
            )
        )
        for act in m["safe_actions"]:
            if act not in actions:
                actions.append(act)

    top_exact = symptom.code in matches[0]["codes"]
    return RagDiagnosticOutput(
        safety_gate_mode="READ_ONLY",
        observed_facts=observed,
        ai_hypotheses=hypotheses,
        safe_user_actions=actions,
        confidence=0.85 if top_exact else 0.55,
    )
