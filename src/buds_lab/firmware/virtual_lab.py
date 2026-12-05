"""
HORUS Track A — Virtual / Host-Side Firmware Lab (SIMULATED ONLY).

Safety Notice:
- All state transitions, fault injections, and command checks in this module are
  100% VIRTUAL / SIMULATED on the host.
- Never sends BLE GATT writes, DFU packets, or bootloader commands to physical earbuds.
"""

from __future__ import annotations

from dataclasses import dataclass, field
from enum import Enum


class VirtualFirmwareState(str, Enum):
    DISCONNECTED = "DISCONNECTED"
    ADVERTISING = "ADVERTISING"
    CONNECTED_IDLE = "CONNECTED_IDLE"
    STREAMING_A2DP = "STREAMING_A2DP"
    HFP_CALL = "HFP_CALL"
    LOW_LATENCY_GAMING = "LOW_LATENCY_GAMING"


class VirtualFaultType(str, Enum):
    NONE = "NONE"
    PACKET_LOSS = "PACKET_LOSS"
    RSSI_DROP = "RSSI_DROP"
    RPA_ROTATION = "RPA_ROTATION"
    TRUNCATED_TLV = "TRUNCATED_TLV"


@dataclass
class VirtualCommandResult:
    accepted: bool
    simulated: bool
    reason: str
    new_state: VirtualFirmwareState


@dataclass
class VirtualFirmwareLab:
    model_number: str = "M2231E1"
    simulated_fw_version: str = "VIRTUAL-1.0.0-SIM"
    state: VirtualFirmwareState = VirtualFirmwareState.DISCONNECTED
    active_fault: VirtualFaultType = VirtualFaultType.NONE
    rpa_address: str = "AA:BB:CC:DD:EE:01"
    reconnection_count: int = 0
    event_log: list[str] = field(default_factory=list)

    def transition(self, target: VirtualFirmwareState) -> VirtualCommandResult:
        if self.active_fault == VirtualFaultType.PACKET_LOSS and target != VirtualFirmwareState.DISCONNECTED:
            self.event_log.append(f"FAULT_BLOCKED:{target.value}")
            return VirtualCommandResult(
                accepted=False,
                simulated=True,
                reason="Simulated PACKET_LOSS fault blocked state transition",
                new_state=self.state,
            )

        if self.state == VirtualFirmwareState.DISCONNECTED and target in (
            VirtualFirmwareState.STREAMING_A2DP,
            VirtualFirmwareState.LOW_LATENCY_GAMING,
        ):
            return VirtualCommandResult(
                accepted=False,
                simulated=True,
                reason="Cannot enter audio streaming directly from DISCONNECTED",
                new_state=self.state,
            )

        if self.state == VirtualFirmwareState.DISCONNECTED and target == VirtualFirmwareState.CONNECTED_IDLE:
            self.reconnection_count += 1

        self.state = target
        self.event_log.append(f"STATE->{target.value}")
        return VirtualCommandResult(
            accepted=True,
            simulated=True,
            reason=f"Virtual transition to {target.value}",
            new_state=self.state,
        )

    def validate_host_command(self, command_name: str, is_read_only: bool = True) -> VirtualCommandResult:
        if not is_read_only:
            self.event_log.append(f"REJECTED_WRITE:{command_name}")
            return VirtualCommandResult(
                accepted=False,
                simulated=True,
                reason="Blocked by HORUS Read-Only safety policy: undocumented GATT/DFU writes prohibited",
                new_state=self.state,
            )
        self.event_log.append(f"READ_CMD:{command_name}")
        return VirtualCommandResult(
            accepted=True,
            simulated=True,
            reason=f"Simulated read-only command '{command_name}' executed",
            new_state=self.state,
        )

    def inject_fault(self, fault: VirtualFaultType) -> None:
        self.active_fault = fault
        if fault == VirtualFaultType.RPA_ROTATION:
            suffix = (int(self.rpa_address.split(":")[-1], 16) + 1) & 0xFF
            self.rpa_address = f"AA:BB:CC:DD:EE:{suffix:02X}"
        self.event_log.append(f"FAULT->{fault.value}")
