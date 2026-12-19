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
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SongPreviewSessionTest {
    @Test fun aFailedStreamCanBeRetriedAndRetunedWhilePlaying() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        MockWebServer().use { server ->
            // HTTP 错误可能由 Media3 内部重试。第一份音频始终损坏，重试才返回可解码内容。
            val audio = tone(220)
            val healthy = java.util.concurrent.atomic.AtomicBoolean(false)
            server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
                override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest) =
                    MockResponse().setHeader("Content-Type", "audio/wav")
                        .setBody(Buffer().write(if (healthy.get()) audio else ByteArray(16_384)))
            }
            server.start()
            val engine = withContext(Dispatchers.Main) { ExoPreviewEngine(context) }
            val url = server.url("/retry.wav").toString()
            val session = PreviewPlayer(engine, PreviewGrantSource { PreviewGrant(url, Instant.MAX) })
            try {
                session.prepare("retry")
                withTimeout(10_000) { session.state.first { it is PreviewState.Error } }
                val failedRequests = server.requestCount
                healthy.set(true)
                session.prepare("retry")
                withTimeout(10_000) { session.state.first { it == PreviewState.Buffered } }
                assertTrue(session.play())
                for (pitch in listOf(-1, -2, -3, -4, -5, -6, -5, -4, -3, -2, -1, 0)) {
                    assertTrue(session.setTuning(PlaybackTuning(pitch)))
                    delay(90)
                }
                val before = session.currentPositionMillis
                delay(900)
                assertEquals(PreviewState.Playing, session.state.value)
                assertTrue(session.currentPositionMillis - before > 400)
                assertTrue(session.pause())
                assertTrue(session.play())
                assertEquals(failedRequests + 1, server.requestCount)
            } finally {
                session.release()
                session.awaitReleased()
            }
        }
    }

    @Test fun smallBackwardCorrectionReusesRecentlyPlayedAudio() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val audio = tone(220)
        MockWebServer().use { server ->
            // 两次应答都可播放，以实际请求数判断是否重新下载了刚播过的片段。
            repeat(2) {
                server.enqueue(MockResponse().setHeader("Content-Type", "audio/wav")
                    .setBody(Buffer().write(audio)))
            }
            server.start()
            val engine = withContext(Dispatchers.Main) { ExoPreviewEngine(context) }
            val events = Channel<PreviewEngineEvent>(Channel.UNLIMITED)
            engine.setListener { events.send(it) }
            suspend fun awaitReady() = withTimeout(10_000) {
                while (events.receive() != PreviewEngineEvent.Ready) Unit
            }
            try {
                engine.load(server.url("/audio.wav").toString())
                awaitReady()
                engine.play()
                withTimeout(10_000) {
                    while (engine.currentPositionMillis < 2_000) delay(25)
                }
                engine.pauseAndAwait()
                val before = server.requestCount
                val target = engine.currentPositionMillis - 800
                engine.seekTo(target)
                awaitReady()
                assertTrue(kotlin.math.abs(target - engine.currentPositionMillis) < 80)
                assertEquals("对齐刚播放的片段不应再次请求网络", before, server.requestCount)
            } finally {
                engine.releaseAndAwait()
            }
        }
    }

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
