package com.vocaease.patient.core.media
import kotlin.math.*
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class PitchDetectorTest {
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
