package com.vocaease.patient.core.media

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer

@UnstableApi
internal class ReviewVoiceProcessor : BaseAudioProcessor() {
    @Volatile var preset = VoicePreset.ORIGINAL
    private var previous = VoicePreset.ORIGINAL
    private var channels = emptyArray<VoiceFilter>()

    override fun onConfigure(input: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat =
        if (input.encoding == C.ENCODING_PCM_16BIT && input.channelCount in 1..2) input
        else AudioProcessor.AudioFormat.NOT_SET

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        channels = Array(inputAudioFormat.channelCount.coerceIn(0, 2)) { VoiceFilter(inputAudioFormat.sampleRate) }
    }

    override fun queueInput(input: ByteBuffer) {
        // Media3 用同一个 EMPTY_BUFFER 轮询空输入，不能把它再 put 给自己。
        if (!input.hasRemaining()) return
        val output = replaceOutputBuffer(input.remaining())
        val selected = preset
        if (previous != selected) {
            channels.forEach { it.reset() }
            previous = selected
        }
        if (selected == VoicePreset.ORIGINAL || channels.isEmpty()) {
            output.put(input)
        } else {
            while (input.remaining() >= 2 * channels.size) {
                for (channel in channels) output.putShort(channel.process(input.short, selected))
            }
            output.put(input)
        }
        output.flip()
    }
}
