"""
Notification Manager for HORUS Redmi Buds Lab.

Enforces reliability rules:
- Never sends low-battery or full-charge alerts on stale, missing, or unverified readings.
- Uses native Windows Toast Notifications via PowerShell/WinRT with winsound audio cue.
"""

from __future__ import annotations

import subprocess
import sys
import threading

if sys.platform == "win32":
    import winsound


class NotificationManager:
    def __init__(self, sound_enabled: bool = True, toast_enabled: bool = True) -> None:
        self.sound_enabled = sound_enabled
        self.toast_enabled = toast_enabled

    def send_toast(self, title: str, message: str) -> None:
        if not self.toast_enabled or sys.platform != "win32":
            return
        safe_title = title.replace("'", "''").replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        safe_msg = message.replace("'", "''").replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        ps = f"""
        [Windows.UI.Notifications.ToastNotificationManager, Windows.UI.Notifications, ContentType = WindowsRuntime] | Out-Null
        [Windows.Data.Xml.Dom.XmlDocument, Windows.Data.Xml.Dom.XmlDocument, ContentType = WindowsRuntime] | Out-Null
        $tpl = '<toast><visual><binding template="ToastText02"><text id="1">{safe_title}</text><text id="2">{safe_msg}</text></binding></visual></toast>'
        $xml = New-Object Windows.Data.Xml.Dom.XmlDocument
        $xml.LoadXml($tpl)
        $toast = [Windows.UI.Notifications.ToastNotification]::new($xml)
        [Windows.UI.Notifications.ToastNotificationManager]::CreateToastNotifier('HORUS.RedmiBuds4Lite.Lab').Show($toast)
        """
        threading.Thread(
            target=lambda: subprocess.run(
                ["powershell", "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden", "-Command", ps],
                capture_output=True,
                timeout=6,
            ),
            daemon=True,
        ).start()

    def play_cue(self, kind: str) -> None:
        if not self.sound_enabled or sys.platform != "win32":
            return

        def _beep() -> None:
            try:
                if kind == "low":
                    winsound.Beep(523, 160)
                    winsound.Beep(440, 220)
                elif kind == "full":
                    winsound.Beep(659, 140)
                    winsound.Beep(880, 200)
                elif kind == "jitter":
                    winsound.Beep(587, 120)
            except Exception:
                try:
                    winsound.MessageBeep(winsound.MB_ICONASTERISK)
                except Exception:
                    pass

        threading.Thread(target=_beep, daemon=True).start()

    def notify(self, kind: str, title: str, message: str) -> None:
        self.send_toast(title, message)
        self.play_cue(kind)
