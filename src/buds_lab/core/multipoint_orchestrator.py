"""
HORUS V3 Multi-Host Connectivity & Audio Orchestration Engine.

Distinguishes:
- Paired devices, Remembered devices, Active ACL connections,
  Active A2DP connections, Active HFP connections,
  Current audio source, Current call source, and Audible streams.

Operating Modes:
- MODE_A_NATIVE_MULTIPOINT: Allowed ONLY if `native_multipoint` is VERIFIED_SUPPORTED.
- MODE_B_CALL_PRIORITY_RESUMPTION: Safe fallback when hardware switches instead of mixing.
"""

from __future__ import annotations

import json
from dataclasses import asdict, dataclass, field
from datetime import datetime, timezone
from enum import Enum
from pathlib import Path
from typing import Callable

from buds_lab.core.capability_registry import CapabilityRegistry


class MultipointMode(str, Enum):
    MODE_A_NATIVE_MULTIPOINT = "MODE_A_NATIVE_MULTIPOINT"
    MODE_B_CALL_PRIORITY_RESUMPTION = "MODE_B_CALL_PRIORITY_RESUMPTION"


class ConnectionProfileName(str, Enum):
    ANDROID_WINDOWS = "ANDROID_WINDOWS"
    ANDROID_FEDORA = "ANDROID_FEDORA"
    DUAL_ANDROID = "DUAL_ANDROID"
    WINDOWS_FEDORA = "WINDOWS_FEDORA"


@dataclass
class HostLinkState:
    host_id: str
    os_name: str
    paired: bool = False
    remembered: bool = False
    active_acl: bool = False
    active_a2dp: bool = False
    active_hfp: bool = False
    media_playing: bool = False
    call_active: bool = False
    audible_verified: bool = False


@dataclass
class SavedConnectionProfile:
    name: ConnectionProfileName
    primary_host: str
    secondary_host: str
    preferred_mode: MultipointMode = MultipointMode.MODE_B_CALL_PRIORITY_RESUMPTION
    pause_computer_on_call: bool = True
    resume_computer_after_call: bool = True


@dataclass
class OrchestrationEvent:
    timestamp: str
    event_type: str
    mode: str
    details: str


class MultipointOrchestrator:
    """Coordinates call priority, media pause/resume, and source switching."""

    def __init__(
        self,
        registry: CapabilityRegistry,
        profile: SavedConnectionProfile,
        pause_media_cb: Callable[[], bool] | None = None,
        resume_media_cb: Callable[[], bool] | None = None,
    ) -> None:
        self.registry = registry
        self.profile = profile
        self._pause_media_cb = pause_media_cb
        self._resume_media_cb = resume_media_cb
        self.hosts: dict[str, HostLinkState] = {}
        self.current_media_source: str | None = None
        self.current_call_source: str | None = None
        self.media_paused_by_call: bool = False
        self.events: list[OrchestrationEvent] = []

    def effective_mode(self) -> MultipointMode:
        """Enforce Mode A ONLY when native multipoint is physically verified."""
        if (
            self.profile.preferred_mode == MultipointMode.MODE_A_NATIVE_MULTIPOINT
            and self.registry.is_verified_supported("native_multipoint")
        ):
            return MultipointMode.MODE_A_NATIVE_MULTIPOINT
        return MultipointMode.MODE_B_CALL_PRIORITY_RESUMPTION

    def update_host_state(self, state: HostLinkState) -> None:
        self.hosts[state.host_id] = state
        if state.media_playing and state.active_a2dp:
            self.current_media_source = state.host_id
        if state.call_active and state.active_hfp:
            self.current_call_source = state.host_id

    def _log(self, event_type: str, details: str) -> None:
        self.events.append(
            OrchestrationEvent(
                timestamp=datetime.now(timezone.utc).isoformat(),
                event_type=event_type,
                mode=self.effective_mode().value,
                details=details,
            )
        )

    def on_incoming_call(self, phone_host_id: str) -> str:
        """Handle incoming cellular call while computer media may be playing."""
        if phone_host_id in self.hosts:
            self.hosts[phone_host_id].call_active = True
        self.current_call_source = phone_host_id
        mode = self.effective_mode()

        if mode == MultipointMode.MODE_A_NATIVE_MULTIPOINT:
            self._log("CALL_ARRIVED_MODE_A", f"Native multipoint call active on {phone_host_id}.")
            return "CALL_ACTIVE_NATIVE_MULTIPOINT"

        # Mode B: Call Priority & Audio Resumption
        if self.profile.pause_computer_on_call and not self.media_paused_by_call:
            if self._pause_media_cb and self._pause_media_cb():
                self.media_paused_by_call = True
                self._log("MEDIA_PAUSED_FOR_CALL", f"Paused computer media for call on {phone_host_id}.")
                return "MEDIA_PAUSED_CALL_PRIORITY"
        self._log("CALL_ARRIVED_MODE_B", f"Call priority activated for {phone_host_id}.")
        return "CALL_PRIORITY_ACTIVE"

    def on_call_ended(self, phone_host_id: str) -> str:
        """Handle call termination and restore computer media if paused by orchestrator."""
        if phone_host_id in self.hosts:
            self.hosts[phone_host_id].call_active = False
        if self.current_call_source == phone_host_id:
            self.current_call_source = None

        if self.media_paused_by_call and self.profile.resume_computer_after_call:
            if self._resume_media_cb and self._resume_media_cb():
                self.media_paused_by_call = False
                self._log("MEDIA_RESUMED_AFTER_CALL", f"Resumed computer media after {phone_host_id} call ended.")
                return "MEDIA_RESUMED"

        self.media_paused_by_call = False
        self._log("CALL_ENDED", f"Call ended on {phone_host_id}.")
        return "CALL_ENDED"

    def save_profile(self, path: Path) -> None:
        path.parent.mkdir(parents=True, exist_ok=True)
        data = asdict(self.profile)
        data["name"] = self.profile.name.value
        data["preferred_mode"] = self.profile.preferred_mode.value
        path.write_text(json.dumps(data, indent=2), encoding="utf-8")
