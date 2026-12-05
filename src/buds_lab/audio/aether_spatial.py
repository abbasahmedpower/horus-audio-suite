"""
HORUS AETHER Spatial Engine & Local Scene Classifier (Prototype / Beta).

Architectural & Legal Boundaries:
- HORUS AETHER is a HORUS-owned stereo-to-binaural renderer using generic ITD/ILD/crossfeed DSP.
- It is NOT Dolby Atmos, does NOT decode protected Atmos bitstreams, and does NOT claim
  personalized HRTF or head tracking without verified hardware sensors.
- Local AI scene classification uses bounded feature windows + hysteresis with a deterministic
  rules-only fallback and explicit UNKNOWN class.
"""

from __future__ import annotations

import math
import subprocess
import sys
from dataclasses import dataclass
from enum import Enum
from typing import Any


class AetherRenderMode(str, Enum):
    STEREO_BYPASS = "STEREO_BYPASS"
    HORUS_AETHER_BINAURAL = "HORUS_AETHER_BINAURAL"
    NATIVE_SPATIAL_PLATFORM = "NATIVE_SPATIAL_PLATFORM"
    DOLBY_ATMOS_PLATFORM_ACTIVE = "DOLBY_ATMOS_PLATFORM_ACTIVE"
    UNAVAILABLE = "UNAVAILABLE"
    NOT_VERIFIED = "NOT_VERIFIED"


class SceneClass(str, Enum):
    MUSIC = "MUSIC"
    FILM_TV = "FILM_TV"
    GAME = "GAME"
    SPEECH_PODCAST = "SPEECH_PODCAST"
    MEETING_CALL = "MEETING_CALL"
    UNKNOWN = "UNKNOWN"


@dataclass(frozen=True)
class AetherPreset:
    name: str
    width: float       # 0.0 (narrow) .. 1.0 (wide)
    ambience: float    # 0.0 .. 0.35 (restrained early reflection mix)
    bass_trim_db: float
    is_bypass: bool = False


AETHER_PRESETS: dict[str, AetherPreset] = {
    "Neutral Stereo": AetherPreset("Neutral Stereo", width=0.0, ambience=0.0, bass_trim_db=0.0, is_bypass=True),
    "AETHER Wide": AetherPreset("AETHER Wide", width=0.75, ambience=0.12, bass_trim_db=0.0),
    "Cinema": AetherPreset("Cinema", width=0.85, ambience=0.18, bass_trim_db=1.5),
    "Gaming": AetherPreset("Gaming", width=0.80, ambience=0.06, bass_trim_db=-1.0),
    "Dialogue": AetherPreset("Dialogue", width=0.35, ambience=0.04, bass_trim_db=-1.5),
    "Music Reference": AetherPreset("Music Reference", width=0.50, ambience=0.08, bass_trim_db=0.0),
}


@dataclass(frozen=True)
class SceneClassification:
    scene: SceneClass
    confidence: float
    suggested_preset: str
    engine: str = "rules_fallback_v1"


class LocalSceneClassifier:
    """Bounded, off-callback deterministic scene classifier with hysteresis."""

    def __init__(self, min_confidence: float = 0.60, dwell_steps: int = 2) -> None:
        self.min_confidence = min_confidence
        self.dwell_steps = max(1, dwell_steps)
        self._current_scene = SceneClass.UNKNOWN
        self._candidate_scene = SceneClass.UNKNOWN
        self._candidate_count = 0

    def classify(self, rms: float, zero_crossing_rate: float, crest_factor: float) -> SceneClassification:
        if not (math.isfinite(rms) and math.isfinite(zero_crossing_rate) and math.isfinite(crest_factor)):
            return SceneClassification(SceneClass.UNKNOWN, 0.0, "Neutral Stereo")
        if rms < 1e-4 or rms > 2.0:
            return SceneClassification(SceneClass.UNKNOWN, 0.2, "Neutral Stereo")

        if zero_crossing_rate > 0.22 and crest_factor > 3.5:
            raw_scene, conf, preset = SceneClass.SPEECH_PODCAST, 0.78, "Dialogue"
        elif crest_factor > 5.0 and rms < 0.35:
            raw_scene, conf, preset = SceneClass.FILM_TV, 0.72, "Cinema"
        elif rms >= 0.15 and zero_crossing_rate <= 0.22:
            raw_scene, conf, preset = SceneClass.MUSIC, 0.75, "Music Reference"
        else:
            raw_scene, conf, preset = SceneClass.UNKNOWN, 0.40, "Neutral Stereo"

        if conf < self.min_confidence:
            return SceneClassification(SceneClass.UNKNOWN, conf, "Neutral Stereo")

        if raw_scene == self._candidate_scene:
            self._candidate_count += 1
        else:
            self._candidate_scene = raw_scene
            self._candidate_count = 1

        if self._candidate_count >= self.dwell_steps:
            self._current_scene = raw_scene

        return SceneClassification(self._current_scene, conf, preset)


class AetherBinauralProcessor:
    """
    Generic HRTF-approximation stereo-to-binaural DSP processor (rules-based ITD/ILD crossfeed).
    Not personalized HRTF and not Dolby Atmos.
    """

    def __init__(self, sample_rate: int = 48000) -> None:
        if sample_rate not in (44100, 48000, 88200, 96000):
            raise ValueError(f"Unsupported sample rate: {sample_rate}")
        self.sample_rate = sample_rate
        self.delay_samples = max(1, int(round(sample_rate * 0.00028)))  # ~0.28 ms ITD
        self._buf_l = [0.0] * (self.delay_samples + 1)
        self._buf_r = [0.0] * (self.delay_samples + 1)
        self._idx = 0

    def reset(self) -> None:
        self._buf_l = [0.0] * (self.delay_samples + 1)
        self._buf_r = [0.0] * (self.delay_samples + 1)
        self._idx = 0

    def process_stereo(self, left: list[float], right: list[float], preset: AetherPreset) -> tuple[list[float], list[float]]:
        if len(left) != len(right):
            raise ValueError("Left and right channel lengths must match")
        if preset.is_bypass:
            out_l = [x if math.isfinite(x) else 0.0 for x in left]
            out_r = [x if math.isfinite(x) else 0.0 for x in right]
            return out_l, out_r

        width = max(0.0, min(1.0, preset.width))
        cross = 0.22 * (1.0 - 0.5 * width)
        side_gain = 1.0 + 0.35 * width
        ceiling = 0.89125  # -1.0 dBFS safety ceiling

        out_l: list[float] = []
        out_r: list[float] = []
        n = len(self._buf_l)
        for s_l, s_r in zip(left, right):
            sl = s_l if math.isfinite(s_l) else 0.0
            sr = s_r if math.isfinite(s_r) else 0.0
            mid = 0.5 * (sl + sr)
            side = 0.5 * (sl - sr) * side_gain
            wl = mid + side
            wr = mid - side

            delayed_idx = (self._idx + 1) % n
            dl = self._buf_l[delayed_idx]
            dr = self._buf_r[delayed_idx]
            self._buf_l[self._idx] = wl
            self._buf_r[self._idx] = wr
            self._idx = delayed_idx

            y_l = (wl * (1.0 - cross)) + (dr * cross)
            y_r = (wr * (1.0 - cross)) + (dl * cross)
            peak = max(abs(y_l), abs(y_r))
            if peak > ceiling:
                scale = ceiling / peak
                y_l *= scale
                y_r *= scale
            out_l.append(y_l)
            out_r.append(y_r)
        return out_l, out_r


def inspect_windows_spatial_sound() -> dict[str, Any]:
    """Read-only check of Windows Spatial Sound / Dolby Access app presence (never modifies OS)."""
    if sys.platform != "win32":
        return {"platform": sys.platform, "windows_sonic": "UNAVAILABLE", "dolby_access_installed": False, "active_renderer": "UNKNOWN"}
    ps = "if (Get-AppxPackage -Name '*Dolby*Atmos*','*DolbyAccess*' -ErrorAction SilentlyContinue) { 'DOLBY_APP_PRESENT' } else { 'NO_DOLBY_APP' }"
    proc = subprocess.run(["powershell", "-NoProfile", "-NonInteractive", "-Command", ps], capture_output=True, text=True, timeout=6)
    dolby_app = proc.returncode == 0 and "DOLBY_APP_PRESENT" in proc.stdout
    return {
        "platform": "win32",
        "windows_sonic": "AVAILABLE",
        "dolby_access_installed": dolby_app,
        "active_renderer": "UNKNOWN (Requires user confirmation in Windows Sound settings)",
        "settings_uri": "ms-settings:sound",
    }
