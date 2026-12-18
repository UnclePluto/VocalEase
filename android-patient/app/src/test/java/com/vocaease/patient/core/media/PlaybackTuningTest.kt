package com.vocaease.patient.core.media

import org.junit.Assert.*
import org.junit.Test

class PlaybackTuningTest {
    @Test fun pitchAndTempoAreIndependentAndValidated() {
        assertEquals(2f, PlaybackTuning(6, .5f).pitchFactor * PlaybackTuning(6, 2f).pitchFactor, .001f)
        assertEquals(1f, PlaybackTuning(-6).pitchFactor * PlaybackTuning(6).pitchFactor, .001f)
        for (invalid in listOf({ PlaybackTuning(7) }, { PlaybackTuning(speed = Float.NaN) }, { PlaybackTuning(speed = .4f) })) {
            assertThrows(IllegalArgumentException::class.java) { invalid() }
        }
    }

    @Test fun songClockUsesActualSpeedAndStopsWhilePaused() {
        val anchor = PlaybackAnchor(1000, 3000, SongPlaybackMode.ACCOMPANIMENT, true, 0, -2, .5f)
        assertEquals(3500L, anchor.songTimeAt(2000))
        assertEquals(5000L, anchor.copy(speed = 2f).songTimeAt(2000))
        assertEquals(3000L, anchor.copy(playing = false).songTimeAt(2000))
    }
}
