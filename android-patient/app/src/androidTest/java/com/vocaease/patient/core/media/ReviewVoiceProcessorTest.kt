package com.vocaease.patient.core.media

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@UnstableApi
class ReviewVoiceProcessorTest {
    @Test fun 空输入轮询原声逐字节保真与效果切换() {
        val processor = ReviewVoiceProcessor()
        processor.configure(AudioProcessor.AudioFormat(48000, 2, C.ENCODING_PCM_16BIT))
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)
        processor.queueInput(AudioProcessor.EMPTY_BUFFER)
        assertFalse(processor.output.hasRemaining())
        val pcm = ByteBuffer.allocateDirect(8).order(ByteOrder.nativeOrder())
        pcm.putShort(2000).putShort(0).putShort(8000).putShort(0).flip()
        processor.queueInput(pcm)
        assertEquals(pcm.rewind(), processor.output)
        processor.preset = VoicePreset.CLEAR
        processor.queueInput(pcm)
        val filtered = processor.output
        assertEquals(8, filtered.remaining())
        assertNotEquals(2000, filtered.short.toInt())
        assertEquals(0, filtered.short.toInt())
        processor.reset()
    }
}
