"""Observable touch & gesture event forensics.
Never assumes GT911/FT6206 on Bluetooth earbuds; normal inactivity is NEVER classified as a hardware hang.
"""
from dataclasses import dataclass


@dataclass(frozen=True)
class TouchFinding:
    finding_id: str
    severity: str
    evidence: str
    probable_cause: str
    recommended_next_test: str


def analyze_touch_events(
    events: list[dict],
    stuck_threshold_sec: float = 2.0,
    i2c_nak_ratio_threshold: float = 0.05,
) -> list[TouchFinding]:
    """Analyze observable HID/AVRCP/BLE/debug-probe touch events cleanly."""
    findings: list[TouchFinding] = []
    if not events:
        return findings

    downs = [e for e in events if e.get("kind") == "down"]
    ups = [e for e in events if e.get("kind") == "up"]
    if len(downs) > len(ups):
        findings.append(
            TouchFinding(
                finding_id="TOUCH_MISSING_RELEASE",
                severity="high",
                evidence=f"Observed {len(downs)} down events vs {len(ups)} up events.",
                probable_cause="Release event dropped or gesture state machine failed to return to idle.",
                recommended_next_test="Capture full HID/AVRCP trace during single-tap and long-press cycles.",
            )
        )

    # Gesture stuck: must verify SAME track_id + SAME coordinates held continuously > stuck_threshold_sec
    active_hold: dict[int, tuple[float, int | None, int | None]] = {}
    for ev in sorted(events, key=lambda item: float(item.get("t", 0.0))):
        kind = ev.get("kind")
        tid = int(ev.get("track_id", 0))
        t = float(ev.get("t", 0.0))
        x = ev.get("x")
        y = ev.get("y")
        if kind in ("down", "move"):
            if tid not in active_hold:
                active_hold[tid] = (t, x, y)
            else:
                start_t, start_x, start_y = active_hold[tid]
                if x == start_x and y == start_y and (t - start_t) > stuck_threshold_sec:
                    findings.append(
                        TouchFinding(
                            finding_id="GESTURE_STUCK_IDENTICAL_POINT",
                            severity="high",
                            evidence=f"track_id={tid} unchanged at ({x},{y}) for {t - start_t:.2f}s",
                            probable_cause="Stuck capacitive sample or unacknowledged gesture state.",
                            recommended_next_test="Inspect raw touch release events; do not reset unknown I2C hardware.",
                        )
                    )
                    active_hold.pop(tid, None)
                elif x != start_x or y != start_y:
                    active_hold[tid] = (t, x, y)
        elif kind == "up":
            active_hold.pop(tid, None)

    i2c_events = [e for e in events if e.get("kind") == "i2c"]
    if i2c_events:
        naks = sum(1 for e in i2c_events if e.get("ok") is False)
        if (naks / len(i2c_events)) > i2c_nak_ratio_threshold:
            findings.append(
                TouchFinding(
                    finding_id="I2C_NAK_BURST",
                    severity="high",
                    evidence=f"{naks}/{len(i2c_events)} I2C transactions returned NAK.",
                    probable_cause="Bus contention, weak pull-ups, or power rail sag on probed hardware.",
                    recommended_next_test="Measure SDA/SCL and supply rail with oscilloscope/logic analyzer.",
                )
            )

    return findings
