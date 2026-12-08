"""Model-based Virtual Device / Virtual Firmware simulator.
Every snapshot explicitly carries provenance='SIMULATED' so it can NEVER be confused with live hardware.
"""
from dataclasses import dataclass


@dataclass(frozen=True)
class VirtualDeviceSnapshot:
    provenance: str
    device_name: str
    model_id: str
    connected_classic: bool
    connected_ble: bool
    left_battery_pct: int | None
    right_battery_pct: int | None
    case_battery_pct: int | None
    hardware_anc_supported: bool
    multipoint_native_supported: bool
    dsp_requested_gain_db: float
    dsp_limiter_ceiling_dbtp: float
    virtual_firmware_note: str


class VirtualDeviceModel:
    def __init__(
        self,
        device_name: str = "Simulated Generic Earbuds",
        model_id: str = "SIM-GENERIC-01",
        hardware_anc_supported: bool = False,
        multipoint_native_supported: bool = False,
    ) -> None:
        self.device_name = device_name
        self.model_id = model_id
        self.connected_classic = True
        self.connected_ble = True
        self.left_battery_pct: int | None = 80
        self.right_battery_pct: int | None = 78
        self.case_battery_pct: int | None = None  # simulates 0x7F unavailable
        self.hardware_anc_supported = hardware_anc_supported
        self.multipoint_native_supported = multipoint_native_supported
        self.dsp_requested_gain_db = 0.0

    def snapshot(self) -> VirtualDeviceSnapshot:
        return VirtualDeviceSnapshot(
            provenance="SIMULATED",
            device_name=self.device_name,
            model_id=self.model_id,
            connected_classic=self.connected_classic,
            connected_ble=self.connected_ble,
            left_battery_pct=self.left_battery_pct,
            right_battery_pct=self.right_battery_pct,
            case_battery_pct=self.case_battery_pct,
            hardware_anc_supported=self.hardware_anc_supported,
            multipoint_native_supported=self.multipoint_native_supported,
            dsp_requested_gain_db=self.dsp_requested_gain_db,
            dsp_limiter_ceiling_dbtp=-1.0,
            virtual_firmware_note="Host-side virtual profile only — NOT firmware installed inside physical earbuds.",
        )
