package com.vocaease.patient.feature.training

import com.vocaease.patient.core.media.PlaybackAnchor
import com.vocaease.patient.core.media.PlaybackTuning
import com.vocaease.patient.core.media.PitchSample
import com.vocaease.patient.core.media.SongPlaybackMode
import com.vocaease.patient.core.network.dto.ReferenceNoteDto
import kotlin.math.pow
import org.junit.Assert.*
import org.junit.Test

class KaraokePitchGuideTest {
    @Test fun sustainedRunsDoNotBridgeSilenceNoiseOrInvalidTargets() {
        val first = listOf(sample(0, 60f), sample(46, 60f), sample(92, 60f))
        val second = listOf(sample(184, 60f), sample(230, 60f), sample(276, 60f))
        for (gap in listOf(sample(138, null), sample(138, 60f, .2f), sample(138, 72f))) {
            val history = first + gap + second
            assertEquals(listOf(KaraokeMatchSpan(0, 92), KaraokeMatchSpan(184, 276)),
                feedback(history, 276).matchedSpans)
            val tail = feedback(history + sample(322, null), 322)
            assertEquals(feedback(history, 276).matchedSpans, tail.matchedSpans)
            assertFalse(tail.isMatching)
        }
        val invalid = listOf(note(0, 2000, Float.NaN))
        assertTrue(karaokeFeedback(invalid, first, anchors, first.last(), 92, 92, true).matchedSpans.isEmpty())
    }

    @Test fun twoHundredSamplesOfSustainedVoiceCombineIntoOneExactInterval() {
        val history = List(200) { sample(it * 46L, 60f) }
        val now = history.last().recordingMs
        val result = karaokeFeedback(listOf(note(0, 12000, 60f)), history, anchors, history.last(), now, now, true)
        assertEquals(listOf(KaraokeMatchSpan(0, now)), result.matchedSpans)
        assertTrue(result.isMatching)
    }

    @Test fun previousNoteNeverProducesAFalseDirectionOrLightsTheNewTarget() {
        val notes = listOf(note(0, 1000, 69f), note(1000, 2000, 72f))
        val history = listOf(sample(850, 69f), sample(896, 69f), sample(942, 69f))
        val feedback = karaokeFeedback(notes, history, anchors, history.last(), 1002, 1002, true)
        assertFalse(feedback.isMatching)
        assertEquals(listOf(KaraokeMatchSpan(850, 942)), feedback.matchedSpans)
        val cue = singingPitchCue(notes, history, history.last(), 1002, 1002, true, feedback.isMatching)
        assertEquals("跟着亮线唱", cue.label)
        assertEquals(72f, cue.target?.midiNote)
        assertNull(cue.cents)
        val fast = singingPitchCue(notes, history, history.last(), 1002, 1090, true, false, sampleSongMs = 970)
        assertNull(fast.cents)
        val wrong = singingPitchCue(notes, history, history.last(), 1002, 1090, true, false, sampleSongMs = 1030)
        assertEquals(-300, wrong.cents)
    }

    @Test fun visibleRangeAndAnchorSearchHandleEdgesAndLargeScores() {
        val notes = List(100000) { note(it * 100L, it * 100L + 90, 60f) }
        assertEquals(0, firstNoteEndingAfter(notes, -2000))
        assertEquals(99999, firstNoteEndingAfter(notes, 9999890))
        assertEquals(notes.size, firstNoteEndingAfter(notes, 10000000))
        val points = List(10000) { PlaybackAnchor(it * 100L, it * 100L, SongPlaybackMode.ORIGINAL, true, 0) }
        assertNull(anchorAtOrBefore(points, -1))
        assertEquals(points[9998], anchorAtOrBefore(points, 999899))
        assertEquals(points.last(), anchorAtOrBefore(points, 999900))
    }

    @Test fun transposedTargetMatchesNewPitchAndRejectsOriginalPitchInBothDirections() {
        for (shift in listOf(-3, 3)) {
            val tuning = PlaybackTuning(shift, .8f)
            val playback = listOf(anchors.single().copy(pitchSemitones = shift, speed = .8f))
            for (midi in listOf(60f, 60f + shift)) {
                val history = listOf(sample(400, midi), sample(450, midi), sample(500, midi))
                val result = karaokeFeedback(target, history, playback, history.last(), 500, 400, true, tuning)
                assertEquals(midi != 60f, result.isMatching)
            }
        }
    }

    @Test fun fastAndSlowPlaybackLookUpTargetOnSongClockInsteadOfRecordingClock() {
        val melody = listOf(note(0, 1000, 60f), note(1000, 2000, 62f))
        for ((speed, midi, songMs) in listOf(Triple(2f, 62f, 1200L), Triple(.5f, 60f, 300L))) {
            val history = listOf(sample(500, midi), sample(550, midi), sample(600, midi))
            val tuning = PlaybackTuning(speed = speed)
            assertTrue(karaokeFeedback(melody, history, listOf(anchors.single().copy(speed = speed)),
                history.last(), 600, songMs, true, tuning).isMatching)
        }
    }

    @Test fun midSongTuningDoesNotRejudgeEarlierSamplesAndNeedsNewStableVoice() {
        val playback = anchors + PlaybackAnchor(500, 500, SongPlaybackMode.ACCOMPANIMENT, true, 1, 2, 1f)
        val old = listOf(sample(300, 60f), sample(350, 60f), sample(400, 60f))
        val fresh = old + sample(500, 62f)
        val tuning = PlaybackTuning(2)
        assertFalse(karaokeFeedback(target, fresh, playback, fresh.last(), 500, 500, true, tuning).isMatching)
        val history = fresh + sample(550, 62f) + sample(600, 62f)
        val result = karaokeFeedback(target, history, playback, history.last(), 600, 600, true, tuning)
        assertTrue(result.isMatching)
        assertEquals(listOf(KaraokeMatchSpan(300, 400, 0), KaraokeMatchSpan(500, 600, 2)), result.matchedSpans)
    }

    private fun note(start: Long, end: Long, midi: Float, confidence: Float = .98f) =
        ReferenceNoteDto(start, end, midi, confidence)
    private fun sample(time: Long, midi: Float?, confidence: Float = .98f) =
        PitchSample(time, midi?.let { (440.0 * 2.0.pow((it - 69) / 12.0)).toFloat() }, confidence)
    private val anchors = listOf(PlaybackAnchor(0, 0, SongPlaybackMode.ACCOMPANIMENT, true, 0))
    private val target = listOf(note(0, 2000, 60f))
    private fun feedback(history: List<PitchSample>, now: Long, songMs: Long = now,
        playback: List<PlaybackAnchor> = anchors, playing: Boolean = true) =
        karaokeFeedback(target, history, playback, history.last(), now, songMs, playing)

    @Test fun pitchCueSuppressesSingleFrameBreathNoiseAndStaleSamples() {
        val single = listOf(sample(500, 60f))
        assertNull(singingPitchCue(target, single, single.last(), 500, 500, true, false).detectedMidi)
        val stable = listOf(sample(400, 60.2f), sample(450, 60.1f), sample(500, 60.3f))
        assertNotNull(singingPitchCue(target, stable, stable.last(), 500, 500, true, true).detectedMidi)
        assertNull(singingPitchCue(target, stable, stable.last(), 900, 900, true, false).detectedMidi)
        val noise = stable + sample(550, 70f, .2f)
        assertNull(singingPitchCue(target, noise, noise.last(), 550, 550, true, false).detectedMidi)
    }

    @Test fun pitchCueShowsDirectionAndDoesNotFoldWrongOctaveIntoTarget() {
        for ((midi, expected) in listOf(58f to "再唱高一点", 62f to "再唱低一点", 72f to "唱低一点")) {
            val history = List(5) { sample(300 + it * 50L, midi) }
            val cue = singingPitchCue(target, history, history.last(), 500, 500, true, false)
            assertTrue(cue.label.endsWith(expected))
            assertEquals(midi, requireNotNull(cue.detectedMidi), .01f)
        }
        assertEquals("C4", midiNoteName(60f))
        assertEquals("F♯3", midiNoteName(54f))
    }

    @Test fun pauseAndRestNeverShowAStaleVoiceOrAnIncorrectPitchWarning() {
        val history = listOf(sample(400, 62f), sample(450, 62f), sample(500, 62f))
        val paused = singingPitchCue(target, history, history.last(), 500, 500, false, false)
        assertEquals("已暂停", paused.label)
        assertNull(paused.detectedMidi)
        val rest = singingPitchCue(target, history, history.last(), 500, 2200, true, false)
        assertEquals("间奏 / 休止", rest.label)
        assertNull(rest.cents)
    }

    @Test fun missingReferenceCanStillShowStableVoiceWithoutInventingATarget() {
        val history = listOf(sample(400, 60f), sample(450, 60f), sample(500, 60f))
        val cue = singingPitchCue(emptyList(), history, history.last(), 500, 500, true, false)
        assertEquals("当前 C4", cue.label)
        assertNotNull(cue.detectedMidi)
        assertNull(cue.target)
        assertNull(cue.cents)
    }

    @Test fun oneSemitoneEitherWayLightsAfterTwoVoicedFramesAndRewardsSustainedFollowing() {
        for (pitch in listOf(58.75f, 59f, 61f, 61.25f)) {
            val history = List(10) { sample(it * 46L, pitch) }
            assertFalse(feedback(history.take(1), 0).isMatching)
            val early = feedback(history.take(2), 46)
            assertTrue(early.isMatching)
            assertEquals(46L, early.matchedDurationMs)
            val result = feedback(history, 414)
            val cue = singingPitchCue(target, history, history.last(), 414, 414, true,
                result.isMatching, matchedDurationMs = result.matchedDurationMs)
            assertEquals("唱得很稳", cue.label)
            assertEquals(pitch, requireNotNull(cue.detectedMidi), .01f)
        }
    }

    @Test fun onlyConsistentDeviationOnTheSameNoteProducesGuidance() {
        val history = List(6) { sample(250 + it * 50L, 62f) }
        fun cue(samples: List<PitchSample>, songMs: Long = 500, speed: Float = 1f) =
            singingPitchCue(target, samples, samples.last(), 500, songMs, true, false, speed = speed)
        assertEquals("很接近了", cue(history.takeLast(3)).label)
        assertEquals("很接近了", cue(history, 100).label)
        assertEquals("很接近了", cue(history, 300, 2f).label)
        assertEquals("很接近了", cue(listOf(sample(350, null)) + history.takeLast(3)).label)
        assertEquals("很接近了", cue(listOf(sample(350, 58f)) + history.takeLast(3)).label)
        assertEquals("很接近了，再唱低一点", cue(history).label)
        assertNull(singingPitchCue(target, history, history.last(), 500, 500, true, false,
            segmentStartMs = 480).detectedMidi)
    }

    @Test fun absorbsShortNeighborNotesAndAnOctaveGlitchWithoutLosingSustainedChanges() {
        val raw = listOf(note(0, 340, 63f), note(340, 440, 75f), note(440, 700, 63f),
            note(700, 820, 62f), note(820, 1040, 63f), note(1040, 1340, 66f),
            note(1340, 1710, 63f), note(1910, 2310, 63f))
        assertEquals(listOf(note(0, 1040, 63f), note(1040, 1340, 66f),
            note(1340, 1710, 63f), note(1910, 2310, 63f)), buildKaraokeGuide(raw))
        assertEquals(75f, raw[1].midiNote)
    }

    @Test fun aGlideKeepsItsDirectionAndDoesNotBecomeOneFlatLine() {
        val raw = List(22) { note(it * 50L, (it + 1) * 50L, 55f + it * .4f) }
        val guide = buildKaraokeGuide(raw)
        assertTrue(guide.size in 2..6)
        assertTrue(guide.zipWithNext().all { (a, b) -> a.midiNote < b.midiNote && a.endMs == b.startMs })
        assertTrue(guide.last().midiNote - guide.first().midiNote >= 4f)
        assertEquals(0L, guide.first().startMs)
        assertEquals(1100L, guide.last().endMs)
    }

    @Test fun shortMissingFramesAreJoinedButSilenceAndSustainedSemitoneStepsRemain() {
        val raw = listOf(note(0, 180, 60f), note(260, 500, 60f), note(500, 1200, 61f),
            note(1200, 1500, 61f, .3f), note(1500, 2300, 61f), note(2500, 2540, 80f))
        assertEquals(listOf(note(0, 500, 60f), note(500, 1200, 61f), note(1500, 2300, 61f)), buildKaraokeGuide(raw))
    }

    @Test fun relaxationAppliesToDetectedPcmAtBothSupportedSampleRates() {
        for (rate in listOf(44100, 48000)) {
            val detector = com.vocaease.patient.core.media.PitchDetector()
            for ((frequency, hit) in listOf(277.18 to true, 246.94 to true, 329.63 to false, 523.25 to false, 0.0 to false)) {
                val count = rate * 46 / 1000
                val history = List(10) { frame ->
                    val pcm = ShortArray(count) { i ->
                        (9000 * kotlin.math.sin(2 * Math.PI * frequency * (frame * count + i) / rate)).toInt().toShort()
                    }
                    detector.detect(pcm, rate, frame * 46L)
                }
                assertEquals("rate=$rate frequency=$frequency", hit, feedback(history, 414).isMatching)
            }
        }
    }

    @Test fun aNearlyEmptyScoreDoesNotTurnAWholeSongIntoRests() {
        val few = listOf(note(17000, 17500, 64f))
        assertTrue(sparseGuide(few, 72000))
        assertFalse(sparseGuide(few, 0))
        assertFalse(sparseGuide(few, 10000))
        assertFalse(sparseGuide(listOf(note(17000, 21500, 64f)), 72000))
    }

    @Test fun vibratoBecomesOneHorizontalNote() {
        val raw = (0..19).map { note(it * 40L, (it + 1) * 40L, if (it % 2 == 0) 59.65f else 60.35f) }
        val guide = buildKaraokeGuide(raw)
        assertEquals(listOf(note(0, 800, 60f)), guide)
    }
    @Test fun keepsSustainedNoteChangesAndRealSilence() {
        val guide = buildKaraokeGuide(listOf(note(0, 300, 60.1f), note(300, 600, 62.1f), note(800, 1200, 62.2f)))
        assertEquals(listOf(60f, 62f, 62f), guide.map { it.midiNote })
        assertEquals(listOf(0L, 300L, 800L), guide.map { it.startMs })
        assertEquals(listOf(300L, 600L, 1200L), guide.map { it.endMs })
    }
    @Test fun ignoresBriefOctaveSpikeAndLowConfidenceNoise() {
        val guide = buildKaraokeGuide(listOf(note(0, 300, 60f), note(300, 320, 72f),
            note(320, 600, 60f), note(600, 900, 67f, .2f), note(900, 1200, 64f)))
        assertEquals(listOf(60f, 64f), guide.map { it.midiNote })
        assertEquals(600L, guide.first().endMs)
        assertEquals(900L, guide.last().startMs)
    }
    @Test fun cannotTurnGreenJustBecauseReferencePassed() {
        val result = feedback(listOf(sample(900, 64f), sample(950, 64f), sample(1000, 64f)), 1000)
        assertFalse(result.isMatching)
        assertTrue(result.matchedSpans.isEmpty())
    }
    @Test fun sustainedClosePitchTurnsGreenOnlyOverActuallySungTime() {
        val result = feedback(listOf(sample(400, 60.3f), sample(450, 60.4f), sample(500, 60.2f)), 500)
        assertTrue(result.isMatching)
        assertEquals(listOf(KaraokeMatchSpan(400, 500)), result.matchedSpans)
    }
    @Test fun aSingleNoiseFrameDoesNotGlowAndLargeErrorsOrOctavesDoNotMatch() {
        assertFalse(feedback(listOf(sample(500, 60f)), 500).isMatching)
        for (midi in listOf(58f, 62f, 48f, 72f)) {
            assertFalse(feedback(listOf(sample(400, midi), sample(450, midi), sample(500, midi)), 500).isMatching)
        }
    }
    @Test fun silenceLowConfidenceStaleSampleAndPauseImmediatelyStopGlow() {
        val correct = listOf(sample(400, 60f), sample(450, 60f), sample(500, 60f))
        assertFalse(feedback(correct + sample(550, null), 550).isMatching)
        assertFalse(feedback(correct + sample(550, 60f, .2f), 550).isMatching)
        assertFalse(feedback(correct, 900).isMatching)
        assertFalse(feedback(correct, 500, playing = false).isMatching)
        assertFalse(feedback(correct, 500, songMs = 2500).isMatching)
    }
    @Test fun usesRecordingToSongAnchorsAndDoesNotBridgePlaybackSwitchOrMissingSamples() {
        val shifted = listOf(PlaybackAnchor(0, 1000, SongPlaybackMode.ACCOMPANIMENT, true, 0))
        val result = feedback(listOf(sample(100, 60f), sample(150, 60f), sample(200, 60f)), 200, 1200, shifted)
        assertEquals(listOf(KaraokeMatchSpan(1100, 1200)), result.matchedSpans)
        assertTrue(result.isMatching)
        val switched = anchors + PlaybackAnchor(480, 480, SongPlaybackMode.ORIGINAL, true, 1)
        assertFalse(feedback(listOf(sample(400, 60f), sample(450, 60f), sample(500, 60f)), 500, playback = switched).isMatching)
        assertFalse(feedback(listOf(sample(100, 60f), sample(500, 60f)), 500).isMatching)
    }
    @Test fun toleranceHysteresisPreventsBoundaryFlickerButStopsForClearlyWrongPitch() {
        val history = listOf(sample(400, 60.6f), sample(450, 60.6f), sample(500, 60.6f))
        assertTrue(feedback(history + sample(550, 61.5f), 550).isMatching)
        assertFalse(feedback(history + sample(550, 61.7f), 550).isMatching)
        assertFalse(feedback(List(3) { sample(it * 46L, 61.5f) }, 92).isMatching)
    }
}
