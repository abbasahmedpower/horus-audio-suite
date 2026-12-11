"""Central Safety Gate for HORUS Engineering Lab.
Enforces read-only defaults and blocks DESTRUCTIVE_OR_FIRMWARE_WRITE from autonomous/AI execution.
"""
from dataclasses import dataclass, field
from enum import Enum
import time


class OperationClass(str, Enum):
    READ_ONLY = "READ_ONLY"
    SIMULATION = "SIMULATION"
    MEASUREMENT = "MEASUREMENT"
    REVERSIBLE_CONFIGURATION = "REVERSIBLE_CONFIGURATION"
    DESTRUCTIVE_OR_FIRMWARE_WRITE = "DESTRUCTIVE_OR_FIRMWARE_WRITE"


@dataclass(frozen=True)
class OperationRequest:
    operation_id: str
    operation_class: OperationClass
    target_device: str
    capability_evidence: str
    initiated_by_ai: bool = False
    has_verified_backup: bool = False
    explicit_human_approval_token: str | None = None
    dry_run: bool = True


@dataclass(frozen=True)
class SafetyDecision:
    allowed: bool
    reason: str
    timestamp_unix: float
    operation_id: str
    operation_class: OperationClass


class SafetyGate:
    """Central policy gate. AI callers can never bypass destructive/write blocks."""

    def __init__(self, allow_reversible_with_backup: bool = True) -> None:
        self.allow_reversible_with_backup = allow_reversible_with_backup
        self.audit_log: list[SafetyDecision] = []

    def evaluate(self, req: OperationRequest) -> SafetyDecision:
        now = time.time()
        if req.operation_class in (
            OperationClass.READ_ONLY,
            OperationClass.SIMULATION,
            OperationClass.MEASUREMENT,
        ):
            decision = SafetyDecision(True, "Allowed under non-destructive policy.", now, req.operation_id, req.operation_class)
        elif req.operation_class == OperationClass.REVERSIBLE_CONFIGURATION:
            if req.initiated_by_ai and not req.dry_run:
                decision = SafetyDecision(False, "AI cannot execute non-dry-run configuration writes.", now, req.operation_id, req.operation_class)
            elif not req.dry_run and not (self.allow_reversible_with_backup and req.has_verified_backup):
                decision = SafetyDecision(False, "Reversible configuration write requires a verified backup.", now, req.operation_id, req.operation_class)
            elif not req.dry_run and not (req.explicit_human_approval_token and req.explicit_human_approval_token.strip()):
                decision = SafetyDecision(False, "Non-dry-run write requires explicit human confirmation token.", now, req.operation_id, req.operation_class)
            else:
                decision = SafetyDecision(True, "Reversible operation approved with backup/dry-run guard.", now, req.operation_id, req.operation_class)
        else:
            # DESTRUCTIVE_OR_FIRMWARE_WRITE is disabled by default and strictly forbidden for AI.
            if req.initiated_by_ai:
                decision = SafetyDecision(False, "BLOCKED: AI is strictly forbidden from destructive/firmware writes.", now, req.operation_id, req.operation_class)
            else:
                decision = SafetyDecision(
                    False,
                    "BLOCKED: DESTRUCTIVE_OR_FIRMWARE_WRITE is disabled by default; requires separate approved workflow.",
                    now,
                    req.operation_id,
                    req.operation_class,
                )
        self.audit_log.append(decision)
        return decision
