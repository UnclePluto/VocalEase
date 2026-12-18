package com.vocaease.patient.core.media

import androidx.test.platform.app.InstrumentationRegistry
import com.vocaease.patient.core.network.dto.PlaybackBindingDto
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Instant
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SongPreviewSessionTest {
    @Test fun switchingPreparedTracksKeepsPlayingWithoutFetchingOrBuffering() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val original = File.createTempFile("original-", ".wav", context.cacheDir)
        val backing = File.createTempFile("backing-", ".wav", context.cacheDir)
        original.writeBytes(tone(220))
        backing.writeBytes(tone(330))
        val requests = AtomicInteger()
        val binding = PlaybackBindingDto(
            sourceAssetId = "11111111-1111-4111-8111-111111111111",
            accompanimentAssetId = "22222222-2222-4222-8222-222222222222",
            referenceVersion = "33333333-3333-4333-8333-333333333333",
            alignmentVerified = true,
            accompanimentOffsetMs = 0,
        )
        val source = object : PreviewGrantSource {
            override suspend fun fetch(songId: String) = fetch(songId, SongPlaybackMode.ORIGINAL, null)
            override suspend fun fetch(songId: String, mode: SongPlaybackMode, sessionId: String?): PreviewGrant {
                requests.incrementAndGet()
                val file = if (mode == SongPlaybackMode.ORIGINAL) original else backing
                val asset = if (mode == SongPlaybackMode.ORIGINAL) binding.sourceAssetId else binding.accompanimentAssetId
                return PreviewGrant(file.toURI().toString(), Instant.MAX, asset, if (sessionId == null) null else binding)
            }
        }
        val session = withContext(Dispatchers.Main) { createSongPreviewSession(context, source) }
        try {
            session.prepare("local-audio")
            withTimeout(20_000) { session.state.first { it == PreviewState.Buffered } }
            assertTrue(session.play())
            withTimeout(10_000) { session.state.first { it == PreviewState.Playing } }
            delay(300)
            val requestsBefore = requests.get()
            val states = ConcurrentLinkedQueue<PreviewState>()
            val watcher = launch(Dispatchers.Unconfined) { session.state.collect { states += it } }
            val before = session.currentPositionMillis
            repeat(6) { index ->
                val mode = if (index % 2 == 0) SongPlaybackMode.ACCOMPANIMENT else SongPlaybackMode.ORIGINAL
                assertTrue(session.switchMode(mode))
                assertEquals(mode, session.activeMode.value)
                delay(100)
            }
            watcher.cancelAndJoin()
            assertEquals("切换不应重新申请音轨", requestsBefore, requests.get())
            assertFalse("切换不应进入缓冲状态", states.any { it == PreviewState.Buffering })
            assertTrue("切换后进度应继续推进", session.currentPositionMillis > before)
            assertTrue(session.pause())
            withTimeout(5_000) { session.state.first { it == PreviewState.Buffered } }
            assertTrue(session.bindSession("bound-session"))
            assertEquals(binding, session.playbackBinding)
            assertTrue(session.setTuning(PlaybackTuning(2, .8f)))
            assertTrue(session.play())
            val boundRequests = requests.get()
            assertTrue(session.switchMode(SongPlaybackMode.ACCOMPANIMENT))
            assertTrue(session.switchMode(SongPlaybackMode.ORIGINAL))
            assertEquals(boundRequests, requests.get())
            assertEquals(PlaybackTuning(2, .8f), session.tuning.value)
            assertTrue(session.pause())
        } finally {
            session.release()
            session.awaitReleased()
            original.delete()
            backing.delete()
        }
    }

    private fun tone(frequency: Int): ByteArray {
        val sampleRate = 16_000
        val samples = sampleRate * 20
        return ByteBuffer.allocate(44 + samples * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + samples * 2); put("WAVEfmt ".toByteArray())
            putInt(16); putShort(1); putShort(1); putInt(sampleRate); putInt(sampleRate * 2)
            putShort(2); putShort(16); put("data".toByteArray()); putInt(samples * 2)
            repeat(samples) { putShort((sin(2 * PI * frequency * it / sampleRate) * 2000).toInt().toShort()) }
        }.array()
    }
}
