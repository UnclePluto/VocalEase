package com.vocaease.patient.core.media
import kotlin.math.*
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class PitchDetectorTest {
    private fun tone(rate: Int, hz: Double, amplitude: Int = 9000) =
        ShortArray((rate * .046).toInt()) { (amplitude * sin(2 * PI * hz * it / rate)).toInt().toShort() }

    @Test fun firstAndLastCandidateStillUseBothNeighborsForInterpolation() {
        val detector = PitchDetector()
        // 48 kHz 抽取后为 8 kHz。分别覆盖最小候选点和谷底仍在向右下降的末候选点。
        val high = detector.detect(tone(48000, 990.0), 48000, 23)
        assertEquals(997.167f, requireNotNull(high.frequencyHz), .01f)
        assertEquals(.998047f, high.confidence, .00001f)
        val low = detector.detect(tone(48000, 65.15), 48000, 69)
        assertEquals(65.148f, requireNotNull(low.frequencyHz), .01f)
        assertEquals(.999233f, low.confidence, .00001f)
    }

    @Test fun quietFramesAndShortReadsNeverReuseThePreviousPitch() {
        val detector = PitchDetector()
        for (rate in listOf(48000, 44100, 8000, 48000)) {
            val voice = tone(rate, 220.0, amplitude = 390)
            val original = voice.copyOf()
            val detected = detector.detect(voice, rate, 23)
            assertEquals(220f, requireNotNull(detected.frequencyHz), .1f)
            assertEquals(PitchSample(69, null, 0f), detector.detect(tone(rate, 220.0, 90), rate, 69))
            assertEquals(PitchSample(115, null, 0f), detector.detect(tone(rate, 220.0, 360), rate, 115))
            assertEquals(PitchSample(161, null, 0f), detector.detect(ShortArray(5) { 2000 }, rate, 161))
            assertEquals(detected.copy(recordingMs = 207), detector.detect(voice, rate, 207))
            assertArrayEquals(original, voice)
        }
    }

    @Test fun decimationDoesNotTurnHighFrequenciesIntoAConfidentA3() {
        val detector = PitchDetector()
        for ((rate, alias) in listOf(48000 to 7780, 44100 to 8600)) {
            val input = ShortArray((rate * .046).toInt()) { (10000 * sin(2 * PI * alias * it / rate)).toInt().toShort() }
            val original = input.copyOf()
            assertNull(detector.detect(input, rate, 0).frequencyHz)
            assertArrayEquals(original, input)
            val mixed = ShortArray(input.size) {
                (input[it] + 5000 * sin(2 * PI * 330 * it / rate)).toInt().toShort()
            }
            assertEquals(330f, requireNotNull(detector.detect(mixed, rate, 0).frequencyHz), 2f)
        }
    }

    @Test fun sampleTimeUsesWindowCenterWithoutShiftingEncodedOrigin() {
        val block = PcmBlock(ShortArray(2208), 48000, 1_000_000_000)
        assertEquals(23L, block.centerMillisSince(1_000_000_000))
        assertEquals(43L, block.centerMillisSince(980_000_000))
        assertEquals(0L, block.centerMillisSince(1_100_000_000))
        assertEquals(1_000_000_000L, block.firstSampleNanos)
    }

    @Test fun detectsKnownPitchAtBothSampleRates() {
        for (rate in listOf(48000,44100)) for (frequency in listOf(110,220,440)) {
            val pcm=ShortArray((rate*.046).toInt()) { (12000*sin(2*PI*frequency*it/rate)).toInt().toShort() }
            val sample=PitchDetector().detect(pcm,rate,0)
            assertNotNull(sample.frequencyHz)
            assertEquals(pitchToMidi(frequency.toFloat()),pitchToMidi(sample.frequencyHz!!),.5f)
        }
    }
    @Test fun silenceAndNoiseHaveNoPitch() {
        val detector=PitchDetector()
        assertNull(detector.detect(ShortArray(2208),48000,0).frequencyHz)
        val random=Random(7)
        assertNull(detector.detect(ShortArray(2208) { random.nextInt(-12000,12000).toShort() },48000,0).frequencyHz)
    }
    @Test fun harmonicRichVoiceAvoidsOctaveError() {
        val pcm=ShortArray(2208) { (5000*sin(2*PI*110*it/48000)+9000*sin(2*PI*220*it/48000)+4000*sin(2*PI*330*it/48000)).toInt().toShort() }
        assertEquals(pitchToMidi(110f),pitchToMidi(PitchDetector().detect(pcm,48000,0).frequencyHz!!),.5f)
    }
}
