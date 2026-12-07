package com.horus.audiocompanion.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FindBudsManagerTest {

    @Test
    fun computeTargetVolumes_raisesQuietStreamsAndRestoresExactPreviousValues() {
        // Quiet alarm (4/15 = 26% < 75%) and quiet music (5/15 = 33% < 65%)
        val snap = FindBudsVolumePolicy.computeTargetVolumes(
            currentAlarm = 4,
            maxAlarm = 15,
            currentMusic = 5,
            maxMusic = 15,
        )
        assertEquals(13, snap.targetAlarmVolume) // 85% of 15 = 12.75 -> 13
        assertEquals(11, snap.targetMusicVolume) // 75% of 15 = 11.25 -> 11

        var alarmVol = snap.targetAlarmVolume!!
        var musicVol = snap.targetMusicVolume!!
        FindBudsVolumePolicy.restoreVolumes(
            snapshot = snap,
            setAlarmVolume = { alarmVol = it },
            setMusicVolume = { musicVol = it },
        )
        assertEquals(4, alarmVol)
        assertEquals(5, musicVol)
    }

    @Test
    fun computeTargetVolumes_leavesAlreadyLoudStreamsUntouched() {
        val snap = FindBudsVolumePolicy.computeTargetVolumes(
            currentAlarm = 14,
            maxAlarm = 15,
            currentMusic = 12,
            maxMusic = 15,
        )
        assertNull(snap.targetAlarmVolume)
        assertNull(snap.targetMusicVolume)
    }
}
