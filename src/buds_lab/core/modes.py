"""
HORUS V3 Operating Modes & Evidence Classification.

Enforces Safety-First Architecture:
- Default mode is READ-ONLY (AUDIT).
- APPLY and RESTORE require explicit confirmation and a validated backup.
"""

from __future__ import annotations

from enum import Enum


class OperatingMode(str, Enum):
    AUDIT = "AUDIT"
    MONITOR = "MONITOR"
    MEASURE = "MEASURE"
    GENERATE = "GENERATE"
    APPLY = "APPLY"
    RESTORE = "RESTORE"


class EvidenceLevel(str, Enum):
    VERIFIED_HARDWARE = "Verified on physical hardware"
    VERIFIED_SIMULATION = "Verified through software simulation"
    VERIFIED_UNIT_TEST = "Verified through unit tests"
    INFERRED_PROTOCOL = "Inferred from protocol documentation"
    NOT_YET_VERIFIED = "Not yet verified"
