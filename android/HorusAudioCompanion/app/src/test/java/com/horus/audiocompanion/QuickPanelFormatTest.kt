package com.horus.audiocompanion

import org.junit.Assert.assertEquals
import org.junit.Test

class QuickPanelFormatTest {
    @Test
    fun `boost badge and engine status line format cleanly without squishing`() {
        assertEquals("0% (+0.0 dB)", QuickPanelStatusFormatter.formatBoostBadge(0, 0.0f))
        assertEquals("100% (+64.0 dB)", QuickPanelStatusFormatter.formatBoostBadge(100, 64.0f))
        assertEquals(
            "Active · Session-0 Global Mix",
            QuickPanelStatusFormatter.resolveEngineLine(boostEnabled = true, sessionZeroReady = true, fallbackHeadline = "UNSUPPORTED"),
        )
        assertEquals(
            "Ready · Session-0 Global Mix",
            QuickPanelStatusFormatter.resolveEngineLine(boostEnabled = false, sessionZeroReady = true, fallbackHeadline = "UNSUPPORTED"),
        )
        assertEquals(
            "Standby",
            QuickPanelStatusFormatter.resolveEngineLine(boostEnabled = false, sessionZeroReady = false, fallbackHeadline = "UNSUPPORTED"),
        )
    }
}
