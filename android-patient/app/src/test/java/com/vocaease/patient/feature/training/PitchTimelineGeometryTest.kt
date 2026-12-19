package com.vocaease.patient.feature.training

import com.vocaease.patient.core.media.PitchSample
import com.vocaease.patient.core.network.dto.ReferenceNoteDto
import com.vocaease.patient.core.network.dto.LyricLineDto
import org.junit.Assert.*
import org.junit.Test

class PitchTimelineGeometryTest {
    @Test fun phraseRangeFollowsMelodyInsteadOfEntireSongOrPlaybackFrame() {
        val notes = listOf(ReferenceNoteDto(0, 1000, 48f, 1f), ReferenceNoteDto(4000, 5000, 72f, 1f))
        val phrases = buildPitchDisplayPhrases(notes, listOf(LyricLineDto(0, "低音句"), LyricLineDto(4000, "高音句")))
        val low = requireNotNull(pitchDisplayPhraseAt(phrases, 200))
        assertSame(low, pitchDisplayPhraseAt(phrases, 2500))
        val high = requireNotNull(pitchDisplayPhraseAt(phrases, 4100))
        assertEquals(12f, low.range.second - low.range.first, .01f)
        assertEquals(24f, high.range.first - low.range.first, .01f)
        assertTrue(high.notes.all { it.midiNote in high.range.first..high.range.second })
        assertSame(low, pitchDisplayPhraseAt(phrases, 0)) // 拖回前句也能恢复正确范围。
    }

    @Test fun sustainedNoteAcrossLyricBoundaryIsSplitWithoutLosingTimeOrPitch() {
        val notes = listOf(ReferenceNoteDto(1000, 6000, 57f, 1f))
        val phrases = buildPitchDisplayPhrases(notes, listOf(LyricLineDto(1000, "前句"), LyricLineDto(3000, "后句")))
        val pieces = phrases.flatMap { it.notes }
        assertEquals(listOf(1000L to 3000L, 3000L to 6000L), pieces.map { it.startMs to it.endMs })
        assertTrue(pieces.all { it.midiNote == 57f })
        assertSame(phrases.first(), pitchDisplayPhraseAt(phrases, 2999))
        assertSame(phrases.last(), pitchDisplayPhraseAt(phrases, 3000))
    }

    @Test fun referenceBarCrossesFixedPlayheadWithoutChangingWidth() {
        val width = 320f
        val startMs = 3000L
        val endMs = 3800L
        for (position in listOf(2500L, 3000L, 3500L)) {
            assertEquals(80f, timelineX(position, position, width), .01f)
            assertEquals(45.714f, timelineX(endMs, position, width) - timelineX(startMs, position, width), .01f)
        }
        assertTrue(timelineX(startMs, 2500, width) > 80f)
        assertEquals(80f, timelineX(startMs, 3000, width), .01f)
        assertTrue(timelineX(startMs, 3500, width) < 80f)
    }

    @Test fun missingLyricsUsesRestOrLengthAndShowsUpcomingPhraseBeforeSinging() {
        val notes = listOf(ReferenceNoteDto(2000, 3000, 48f, 1f), ReferenceNoteDto(7000, 8000, 60f, 1f),
            ReferenceNoteDto(15_000, 16_000, 64f, 1f))
        val phrases = buildPitchDisplayPhrases(notes, emptyList())
        assertEquals(3, phrases.size)
        assertSame(phrases.first(), pitchDisplayPhraseAt(phrases, 0))
        assertSame(phrases[1], pitchDisplayPhraseAt(phrases, 6100))
        assertSame(phrases.last(), pitchDisplayPhraseAt(phrases, 40_000))
        val continuous = (0..10).map { ReferenceNoteDto(it * 1000L, it * 1000L + 1000, 60f, 1f) }
        assertEquals(2, buildPitchDisplayPhrases(continuous, emptyList()).size)
        assertNull(pitchDisplayPhraseAt(emptyList(), 0))
    }

    @Test fun timelineMovesReferenceLeft() {
        assertEquals(142.857f, timelineX(3000, 1000, 800f) - timelineX(3000, 2000, 800f), .1f)
        assertEquals(200f, timelineX(1000, 1000, 800f), .1f)
    }
    @Test fun fallbackShowsThreeSemitonesWithVisibleMovement() {
        val range = pitchRange(emptyList())
        assertTrue(kotlin.math.abs(pitchY(57f, range, 200f) - pitchY(60f, range, 200f)) >= 30f)
    }
    @Test fun songRangeUsesSustainedMelodyInsteadOfShortOctaveOutliers() {
        val notes = listOf(ReferenceNoteDto(0, 4000, 55f, .95f), ReferenceNoteDto(4000, 8000, 67f, .95f),
            ReferenceNoteDto(8000, 8020, 100f, .95f), ReferenceNoteDto(8020, 9000, 20f, .2f))
        val range = referencePitchRange(notes)
        assertEquals(53f, range.first, .01f)
        assertEquals(69f, range.second, .01f)
        assertTrue(pitchY(55f, range, 200f) - pitchY(67f, range, 200f) >= 140f)
    }
    @Test fun narrowMelodyHasMinimumRangeAndSameNoteMapsToSameY() {
        val range = referencePitchRange(listOf(ReferenceNoteDto(0, 2000, 60f, 1f)))
        assertEquals(12f, range.second - range.first, .01f)
        assertEquals(100f, pitchY(60f, range, 200f), .01f)
    }
    @Test fun patientViewportUsesStableRecentVoiceAndIgnoresOneSpike() {
        val viewport = PatientPitchViewport()
        val voice = (0..12).map { PitchSample(it * 50L, 110f, .98f) }
        val range = viewport.update(voice)
        assertTrue(45f in range.first..range.second)
        assertEquals(range, viewport.update(voice + PitchSample(700, 880f, .99f)))
        assertEquals(range, viewport.update(voice + PitchSample(750, null, 0f)))
    }
}
