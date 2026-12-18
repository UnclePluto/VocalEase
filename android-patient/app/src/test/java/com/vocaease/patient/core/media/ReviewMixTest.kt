package com.vocaease.patient.core.media

import com.vocaease.patient.core.network.dto.MusicFeedbackDto
import com.vocaease.patient.core.network.dto.MusicPhraseDto
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class ReviewMixTest {
    private val metadata = PlaybackMetadata(
        schemaVersion = 2, sampleRate = 48000,
        sourceAssetId = "22222222-2222-4222-8222-222222222222",
        accompanimentAssetId = "33333333-3333-4333-8333-333333333333",
        referenceVersion = null, modeChanges = emptyList(),
        anchors = listOf(
            PlaybackAnchor(0, 100, SongPlaybackMode.ACCOMPANIMENT, true, 0, 3, .8f),
            PlaybackAnchor(1000, 900, SongPlaybackMode.ORIGINAL, false, 0),
            PlaybackAnchor(1150, 900, SongPlaybackMode.ORIGINAL, true, 0),
            PlaybackAnchor(1400, 300, SongPlaybackMode.ACCOMPANIMENT, true, 1),
            PlaybackAnchor(2000, 900, SongPlaybackMode.ACCOMPANIMENT, false, 1),
        ),
    )

    @Test fun `暂停和末尾静音且重来不跨段插值`() {
        assertNull(metadata.reviewCue(1050, 0, 0))
        assertNull(metadata.reviewCue(2000, 0, 0))
        assertNull(metadata.reviewCue(15, 0, 30))
        assertEquals(1000L, metadata.reviewCue(1250, 0, 0)?.positionMs)
        assertEquals(300L, metadata.reviewCue(1400, 0, 0)?.positionMs)
        val cue = requireNotNull(metadata.reviewCue(570, 120, 70))
        assertEquals(620L, cue.positionMs)
        assertEquals(.8f, cue.speed)
        assertEquals(1.1892f, cue.pitch, .0001f)
    }

    @Test fun `原声逐样本一致且混响会衰减和清空`() {
        val filter = VoiceFilter(48000)
        for (value in Short.MIN_VALUE..Short.MAX_VALUE) {
            assertEquals(value.toShort(), filter.process(value.toShort(), VoicePreset.ORIGINAL))
        }
        filter.process(24000, VoicePreset.ROOM)
        val tail = ShortArray(48000) { filter.process(0, VoicePreset.ROOM) }
        assertTrue(tail.take(3000).any { it > 1000 })
        assertTrue(tail.takeLast(5000).all { kotlin.math.abs(it.toInt()) < 2 })
        filter.process(24000, VoicePreset.ROOM)
        filter.reset()
        repeat(5000) { assertEquals(0, filter.process(0, VoicePreset.ROOM).toInt()) }
    }

    @Test fun `逐句反馈按实际录音来源及边界校验`() {
        val phrase = MusicPhraseDto(100, 600, 280, 85, -18)
        val feedback = MusicFeedbackDto(1, "recorded_audio", 1000, listOf(phrase))
        val data = Json.encodeToString(MusicFeedbackDto.serializer(), feedback)
        assertTrue(data.contains("within_50_cents_percent"))
        assertTrue(Json.decodeFromString(MusicFeedbackDto.serializer(), data).isRecordedFeedback())
        assertFalse(feedback.copy(source = "mock").isRecordedFeedback())
        assertFalse(feedback.copy(durationMs = 400).isRecordedFeedback())
        assertFalse(feedback.copy(phrases = listOf(phrase.copy(voicedMs = 800))).isRecordedFeedback())
    }
}
