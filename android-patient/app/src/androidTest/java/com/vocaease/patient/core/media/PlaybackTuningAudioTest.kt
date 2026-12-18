package com.vocaease.patient.core.media

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

/** 用真实 Media3 音频处理器验证时长和频率；不把按钮数值当成听感生效的证据。 */
@UnstableApi
class PlaybackTuningAudioTest {
    @Test fun audioPitchAndDurationFollowIndependentTuningParameters() {
        val sampleRate = 16000
        for (tuning in listOf(PlaybackTuning(3, .8f), PlaybackTuning(-3, 1.4f), PlaybackTuning(0, .5f))) {
            val processor = SonicAudioProcessor()
            processor.setSpeed(tuning.speed)
            processor.setPitch(tuning.pitchFactor)
            processor.configure(AudioProcessor.AudioFormat(sampleRate, 1, C.ENCODING_PCM_16BIT))
            processor.flush(AudioProcessor.StreamMetadata.DEFAULT)
            val input = ByteBuffer.allocateDirect(sampleRate * 2 * 2).order(ByteOrder.nativeOrder())
            repeat(sampleRate * 2) { input.putShort((sin(2 * PI * 440 * it / sampleRate) * 12000).toInt().toShort()) }
            input.flip()
            val collected = ByteArrayOutputStream()
            fun drain() {
                val buffer = processor.output
                val data = ByteArray(buffer.remaining())
                buffer.get(data)
                collected.write(data)
            }
            processor.queueInput(input)
            drain()
            processor.queueEndOfStream()
            repeat(10) { drain() }
            assertTrue(processor.isEnded)
            val output = ByteBuffer.wrap(collected.toByteArray()).order(ByteOrder.nativeOrder()).asShortBuffer()
            val samples = ShortArray(output.remaining()); output.get(samples)
            assertEquals(2.0 / tuning.speed, samples.size.toDouble() / sampleRate, .08)
            val start = sampleRate / 5
            val end = samples.size - sampleRate / 5
            val crossings = (start + 1 until end).count { samples[it - 1] <= 0 && samples[it] > 0 }
            val frequency = crossings.toDouble() * sampleRate / (end - start)
            assertEquals(440.0 * tuning.pitchFactor, frequency, 4.0)
            processor.reset()
        }
    }
}
