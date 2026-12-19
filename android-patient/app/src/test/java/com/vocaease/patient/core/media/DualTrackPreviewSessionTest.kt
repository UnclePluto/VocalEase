package com.vocaease.patient.core.media

import com.vocaease.patient.core.network.dto.PlaybackBindingDto
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class DualTrackPreviewSessionTest {
    @Test fun bindingAlwaysStartsWithBackingAndMutedFailureDoesNotMaskCompletion() = runBlocking<Unit> {
        val original = FakeTrack()
        val backing = FakeTrack()
        val player = DualTrackPreviewSession(original.track, backing.track, Dispatchers.Unconfined)
        try {
            player.prepare("song")
            assertEquals(SongPlaybackMode.ORIGINAL, player.activeMode.value)
            assertTrue(player.rewindToStart())
            assertTrue(player.bindSession("session"))
            assertTrue(player.play())
            assertEquals(SongPlaybackMode.ACCOMPANIMENT, player.activeMode.value)
            assertEquals(0f, original.engine.gain)
            assertEquals(1f, backing.engine.gain)
            original.session.state.value = PreviewState.Error("静音轨失败")
            assertEquals(PreviewState.Playing, player.state.value)
            assertFalse(player.switchMode(SongPlaybackMode.ORIGINAL))
            backing.session.state.value = PreviewState.Ended
            assertEquals(PreviewState.Ended, player.state.value)
        } finally { player.release() }
    }

    @Test fun failureAtPrepareCanRetryAndBufferingTargetDoesNotBlockPause() = runBlocking<Unit> {
        val first = FakeTrack()
        val second = FakeTrack()
        val player = DualTrackPreviewSession(first.track, second.track, Dispatchers.Unconfined)
        try {
            second.session.failPrepare = true
            player.prepare("song")
            assertTrue(player.state.value is PreviewState.Error)
            assertFalse(player.play())
            second.session.failPrepare = false
            player.prepare("song")
            assertTrue(player.play())
            second.session.state.value = PreviewState.Buffering
            kotlinx.coroutines.withTimeout(500) {
                assertFalse(player.switchMode(SongPlaybackMode.ACCOMPANIMENT))
                assertTrue(player.pause())
            }
            assertEquals(1f, first.engine.gain)
        } finally { player.release() }
    }

    @Test fun briefAlignmentAndTuningBufferCanRecoverWithoutReloadingOrChangingTheActiveClock() = runBlocking<Unit> {
        val first = FakeTrack()
        val second = FakeTrack()
        val player = DualTrackPreviewSession(first.track, second.track, Dispatchers.Unconfined)
        try {
            player.prepare("song")
            assertTrue(player.play())
            assertTrue(player.setTuning(PlaybackTuning(1, .9f)))
            first.engine.position = 1_200
            second.engine.position = 1_000
            second.engine.onSeek = { second.session.state.value = PreviewState.Buffering }
            val switching = async(Dispatchers.Unconfined) { player.switchMode(SongPlaybackMode.ACCOMPANIMENT) }
            assertEquals(PreviewState.Buffering, second.session.state.value)
            assertFalse(switching.isCompleted)
            assertEquals(1f, first.engine.gain)
            assertEquals(0f, second.engine.gain)
            kotlinx.coroutines.delay(30)
            second.session.state.value = PreviewState.Playing
            assertTrue(switching.await())
            assertEquals(SongPlaybackMode.ACCOMPANIMENT, player.activeMode.value)
            assertEquals(1, second.session.prepareCount)
            assertEquals(1_200L, player.currentPositionMillis)
            assertEquals(PlaybackTuning(1, .9f), second.session.tuning.value)
        } finally { player.release() }
    }

    @Test fun reverseWhilePlayingDoesNotSeekAgainForTheTimeSpentBuffering() = runBlocking<Unit> {
        val original = FakeTrack()
        val backing = FakeTrack()
        val player = DualTrackPreviewSession(original.track, backing.track, Dispatchers.Unconfined)
        try {
            player.prepare("song")
            assertTrue(player.play())
            assertTrue(player.switchMode(SongPlaybackMode.ACCOMPANIMENT))
            backing.engine.position = 8_000
            original.engine.position = 7_880
            original.engine.onSeek = { original.session.state.value = PreviewState.Buffering }
            val switching = async(Dispatchers.Unconfined) { player.switchMode(SongPlaybackMode.ORIGINAL) }
            assertEquals(PreviewState.Buffering, original.session.state.value)
            // 静音原唱定位期间，正在播放的伴奏仍向前走了 100ms。
            kotlinx.coroutines.delay(100)
            backing.engine.position += 100
            original.session.state.value = PreviewState.Playing
            val switched = switching.await()
            assertEquals(1, original.engine.seekCount)
            assertTrue(switched)
            assertEquals(SongPlaybackMode.ORIGINAL, player.activeMode.value)
            assertEquals(1f, original.engine.gain)
            assertEquals(0f, backing.engine.gain)
        } finally { player.release() }
    }

    @Test fun reverseWhilePausedWaitsForTheOriginalToFinishSeeking() = runBlocking<Unit> {
        val original = FakeTrack()
        val backing = FakeTrack()
        val player = DualTrackPreviewSession(original.track, backing.track, Dispatchers.Unconfined)
        try {
            player.prepare("song")
            assertTrue(player.play())
            assertTrue(player.switchMode(SongPlaybackMode.ACCOMPANIMENT))
            assertTrue(player.pause())
            backing.engine.position = 16_000
            original.engine.position = 15_880
            original.engine.onSeek = { original.session.state.value = PreviewState.Buffering }
            val switching = async(Dispatchers.Unconfined) { player.switchMode(SongPlaybackMode.ORIGINAL) }
            assertEquals(PreviewState.Buffering, original.session.state.value)
            kotlinx.coroutines.delay(320)
            original.session.state.value = PreviewState.Buffered
            assertTrue(switching.await())
            assertEquals(1, original.engine.seekCount)
            assertEquals(SongPlaybackMode.ORIGINAL, player.activeMode.value)
            assertEquals(16_000L, player.currentPositionMillis)
            assertEquals(PreviewState.Buffered, original.session.state.value)
        } finally { player.release() }
    }

    @Test fun pausedSwitchWaitsForRendererEvenWhenStateEventsAreLate() = runBlocking<Unit> {
        val original = FakeTrack()
        val backing = FakeTrack()
        val player = DualTrackPreviewSession(original.track, backing.track, Dispatchers.Unconfined)
        try {
            player.prepare("song")
            original.engine.position = 16_000
            backing.engine.onSeek = { backing.engine.rendererReady = false }
            val switching = async(Dispatchers.Unconfined) { player.switchMode(SongPlaybackMode.ACCOMPANIMENT) }
            kotlinx.coroutines.delay(60)
            assertFalse(switching.isCompleted)
            assertEquals(SongPlaybackMode.ORIGINAL, player.activeMode.value)
            assertEquals(0f, backing.engine.gain)
            backing.engine.rendererReady = true
            assertTrue(switching.await())
            assertEquals(1, backing.engine.seekCount)
        } finally { player.release() }
    }

    @Test fun aSingleOutlyingPositionSampleAfterSeekingDoesNotCancelTheSwitch() = runBlocking<Unit> {
        val original = FakeTrack()
        val backing = FakeTrack()
        val player = DualTrackPreviewSession(original.track, backing.track, Dispatchers.Unconfined)
        try {
            player.prepare("song")
            original.engine.position = 8_000
            backing.engine.position = 7_750
            assertTrue(player.play())
            // 每次淡入时两路独立采样交错，偏差在 95ms 和 145ms 之间跳动。
            backing.engine.onSeek = { backing.engine.position = 7_905 }
            backing.engine.onVolume = { gain ->
                if (backing.engine.seekCount > 0) backing.engine.position = if (gain in 0.1f..0.3f) 7_855 else 7_905
            }
            assertTrue(player.switchMode(SongPlaybackMode.ACCOMPANIMENT))
            assertEquals(1, backing.engine.seekCount)
            assertEquals(SongPlaybackMode.ACCOMPANIMENT, player.activeMode.value)
        } finally { player.release() }
    }

    @Test fun reverseCatchesUpOnlyTheMutedEngineAndRestoresUserTuningBeforeFadeIn() = runBlocking<Unit> {
        val original = FakeTrack()
        val backing = FakeTrack()
        val player = DualTrackPreviewSession(original.track, backing.track, Dispatchers.Unconfined)
        val user = PlaybackTuning(1, .9f)
        val faster = user.copy(speed = 1.3f)
        try {
            player.prepare("song")
            assertTrue(player.setTuning(user))
            assertTrue(player.play())
            assertTrue(player.switchMode(SongPlaybackMode.ACCOMPANIMENT))
            backing.engine.position = 8_000
            original.engine.position = 7_720
            original.engine.onSeek = { original.engine.position = 7_760 }
            val firstAudibleTuning = CompletableDeferred<PlaybackTuning?>()
            original.engine.onVolume = { gain ->
                if (gain > 0f) firstAudibleTuning.complete(original.engine.appliedTunings.lastOrNull())
            }
            val switching = async(Dispatchers.Unconfined) { player.switchMode(SongPlaybackMode.ORIGINAL) }
            assertEquals(faster, kotlinx.coroutines.withTimeout(800) { original.engine.firstTuning.await() })
            assertEquals(0f, original.engine.gain)
            assertEquals(1f, backing.engine.gain)
            assertEquals(user, player.tuning.value)
            assertEquals(user, backing.session.tuning.value)
            // 追到仅剩 60ms 偏差时，恢复用户参数后才能听到原唱。
            original.engine.position = 7_940
            assertTrue(switching.await())
            assertEquals(user, kotlinx.coroutines.withTimeout(500) { firstAudibleTuning.await() })
            assertEquals(listOf(faster, user), original.engine.appliedTunings)
            assertTrue(backing.engine.appliedTunings.isEmpty())
            assertEquals(1, original.engine.seekCount)
            assertEquals(0, backing.engine.seekCount)
            assertEquals(user, player.tuning.value)
            assertEquals(SongPlaybackMode.ORIGINAL, player.activeMode.value)
        } finally { player.release() }
    }

    @Test fun interruptingMutedCatchUpRestoresSpeedBeforeTheNextOperation() = runBlocking<Unit> {
        for (interruption in listOf("暂停", "重新选择原唱", "取消")) {
            val original = FakeTrack()
            val backing = FakeTrack()
            val player = DualTrackPreviewSession(original.track, backing.track, Dispatchers.Unconfined)
            val user = PlaybackTuning(1, 1.9f)
            val capped = user.copy(speed = 2f)
            try {
                player.prepare("song")
                assertTrue(player.setTuning(user))
                assertTrue(player.play())
                original.engine.position = 8_000
                backing.engine.position = 7_720
                backing.engine.onSeek = { backing.engine.position = 7_760 }
                val switching = async(Dispatchers.Unconfined) { player.switchMode(SongPlaybackMode.ACCOMPANIMENT) }
                assertEquals(capped, kotlinx.coroutines.withTimeout(800) { backing.engine.firstTuning.await() })
                when (interruption) {
                    "暂停" -> assertTrue(player.pause())
                    "重新选择原唱" -> assertTrue(player.switchMode(SongPlaybackMode.ORIGINAL))
                    else -> { switching.cancel(); switching.join() }
                }
                assertEquals(interruption, listOf(capped, user), backing.engine.appliedTunings)
                if (!switching.isCancelled) assertFalse(switching.await())
                assertEquals(interruption, listOf(capped, user), backing.engine.appliedTunings)
                assertEquals(1, backing.engine.seekCount)
                assertTrue(original.engine.appliedTunings.isEmpty())
                assertEquals(user, backing.session.tuning.value)
                assertEquals(user, player.tuning.value)
                assertEquals(SongPlaybackMode.ORIGINAL, player.activeMode.value)
                assertEquals(1f, original.engine.gain)
                assertEquals(0f, backing.engine.gain)
            } finally { player.release() }
        }
    }

    @Test fun reverseWithHalfASecondOfResidualLagKeepsTheBackingAudible() = runBlocking<Unit> {
        val original = FakeTrack()
        val backing = FakeTrack()
        val player = DualTrackPreviewSession(original.track, backing.track, Dispatchers.Unconfined)
        try {
            player.prepare("song")
            assertTrue(player.play())
            assertTrue(player.switchMode(SongPlaybackMode.ACCOMPANIMENT))
            backing.engine.position = 8_000
            original.engine.position = 7_500
            original.engine.onSeek = { original.session.state.value = PreviewState.Buffering }
            val switching = async(Dispatchers.Unconfined) { player.switchMode(SongPlaybackMode.ORIGINAL) }
            assertEquals(PreviewState.Buffering, original.session.state.value)
            // Media3 先报告目标位置，解码恢复后报告的实际位置仍落后 500ms。
            original.engine.position = backing.engine.position - 500
            original.session.state.value = PreviewState.Playing
            assertFalse(switching.await())
            assertTrue(original.engine.appliedTunings.isEmpty())
            assertEquals(1, original.engine.seekCount)
            assertEquals(SongPlaybackMode.ACCOMPANIMENT, player.activeMode.value)
            assertEquals(0f, original.engine.gain)
            assertEquals(1f, backing.engine.gain)
        } finally { player.release() }
    }

    @Test fun pausePreemptsWaitingAndCrossfadeAndLateReadyCannotCommitASwitch() = runBlocking<Unit> {
        for (buffering in listOf(true, false)) {
            val first = FakeTrack()
            val second = FakeTrack()
            val player = DualTrackPreviewSession(first.track, second.track, Dispatchers.Unconfined)
            try {
                player.prepare("song")
                assertTrue(player.play())
                if (buffering) second.session.state.value = PreviewState.Buffering
                val switching = async(Dispatchers.Unconfined) { player.switchMode(SongPlaybackMode.ACCOMPANIMENT) }
                assertFalse(switching.isCompleted)
                if (!buffering) assertTrue(second.engine.gain in .01f..0.99f)
                val pausing = async(Dispatchers.Unconfined) { player.pause() }
                // 假播放器的暂停是同步的。如果切换还持有控制锁，这里就无法立即完成。
                assertTrue(pausing.isCompleted)
                assertTrue(pausing.await())
                assertFalse(switching.await())
                assertEquals(SongPlaybackMode.ORIGINAL, player.activeMode.value)
                assertEquals(1f, first.engine.gain)
                assertEquals(0f, second.engine.gain)
            } finally { player.release() }
        }
    }

    @Test fun aTransientBufferDuringCrossfadeRestartsFromTheOriginalGain() = runBlocking<Unit> {
        val first = FakeTrack()
        val second = FakeTrack()
        val player = DualTrackPreviewSession(first.track, second.track, Dispatchers.Unconfined)
        try {
            player.prepare("song")
            assertTrue(player.play())
            val restored = CompletableDeferred<Unit>()
            var buffered = false
            second.engine.onVolume = { gain ->
                if (!buffered && gain > 0f) {
                    buffered = true
                    second.session.state.value = PreviewState.Buffering
                } else if (buffered && gain == 0f) restored.complete(Unit)
            }
            val switching = async(Dispatchers.Unconfined) { player.switchMode(SongPlaybackMode.ACCOMPANIMENT) }
            kotlinx.coroutines.withTimeout(500) { restored.await() }
            assertEquals(1f, first.engine.gain)
            second.session.state.value = PreviewState.Playing
            assertTrue(switching.await())
            assertEquals(1f, second.engine.gain)
        } finally { player.release() }
    }

    @Test fun switchingBetweenNearbyPlaybackClocksDoesNotMoveTimeBackwards() = runBlocking<Unit> {
        val first = FakeTrack()
        val second = FakeTrack()
        val player = DualTrackPreviewSession(first.track, second.track, Dispatchers.Unconfined)
        try {
            player.prepare("song")
            first.engine.position = 1_200
            second.engine.position = 1_170
            assertEquals(1_200L, player.currentPositionMillis)
            assertTrue(player.play())
            assertTrue(player.switchMode(SongPlaybackMode.ACCOMPANIMENT))
            assertEquals(1_200L, player.currentPositionMillis)
            assertTrue(player.rewindToStart())
            assertEquals(0L, player.currentPositionMillis)
        } finally { player.release() }
    }

    @Test fun bothTracksKeepPlayingAndSwitchingOnlyChangesTheirVolumes() = runBlocking<Unit> {
        val first = FakeTrack()
        val second = FakeTrack()
        val player = DualTrackPreviewSession(first.track, second.track, Dispatchers.Unconfined)
        try {
            player.prepare("song")
            assertTrue(player.play())
            assertTrue(player.switchMode(SongPlaybackMode.ACCOMPANIMENT))
            assertEquals(PreviewState.Playing, first.session.state.value)
            assertEquals(PreviewState.Playing, second.session.state.value)
            assertEquals(1, first.session.prepareCount)
            assertEquals(1, second.session.prepareCount)
            assertEquals(0f, first.engine.gain, .001f)
            assertEquals(1f, second.engine.gain, .001f)
            assertTrue(player.pause())
            assertEquals(PreviewState.Buffered, first.session.state.value)
            assertEquals(PreviewState.Buffered, second.session.state.value)
        } finally { player.release() }
    }

    @Test fun silentTrackIsAlignedWithoutLosingItsPhysicalTimelineOffset() = runBlocking<Unit> {
        val first = FakeTrack()
        val second = FakeTrack(offsetMillis = 250)
        val player = DualTrackPreviewSession(first.track, second.track, Dispatchers.Unconfined)
        try {
            player.prepare("song")
            first.engine.position = 1_200
            second.engine.position = 1_230
            assertTrue(player.play())
            assertTrue(player.switchMode(SongPlaybackMode.ACCOMPANIMENT))
            assertEquals(1_450L, second.engine.position)
            assertEquals(1_200L, player.currentPositionMillis)
            assertEquals(1_200L, first.engine.position)
        } finally { player.release() }
    }

    @Test fun persistentLagAndShortSeekRecoveriesCannotCreateASeekLoop() {
        val alignment = DualTrackPreviewSession.BackgroundAlignment()
        var seeks = 0
        // 30 秒内反复出现 seek 后的缓冲、瞬时对齐和解码滞后。
        repeat(300) { tick ->
            val drift = when (tick % 10) {
                0 -> null
                1, 2 -> 0L
                else -> 160L
            }
            if (alignment.shouldSeek(drift)) seeks++
        }
        assertEquals(1, seeks)
        repeat(30) { assertFalse(alignment.shouldSeek(20L)) }
        assertFalse(alignment.shouldSeek(-120L))
        assertFalse(alignment.shouldSeek(-120L))
        assertTrue(alignment.shouldSeek(-120L))
    }

    @Test fun aTransientBufferOrDirectionChangeBreaksTheBackgroundDriftStreak() {
        val alignment = DualTrackPreviewSession.BackgroundAlignment()
        for (delta in listOf(100L, 100L, null, 100L, 100L, -90L, -90L, -80L, -90L, -90L)) {
            assertFalse(alignment.shouldSeek(delta))
        }
        assertTrue(alignment.shouldSeek(-90L))
    }

    @Test fun clickStillCorrectsCalibratedBackingImmediatelyAfterABackgroundSeek() = runBlocking<Unit> {
        val original = FakeTrack()
        val backing = FakeTrack(offsetMillis = 250)
        val player = DualTrackPreviewSession(original.track, backing.track, Dispatchers.Unconfined)
        try {
            player.prepare("song")
            original.engine.position = 1_200
            backing.engine.position = 1_000
            val corrected = CompletableDeferred<Unit>()
            backing.engine.onSeek = { corrected.complete(Unit) }
            assertTrue(player.play())
            kotlinx.coroutines.withTimeout(2_000) { corrected.await() }
            assertEquals(1_450L, backing.engine.position)
            original.engine.position = 1_281
            assertTrue(player.switchMode(SongPlaybackMode.ACCOMPANIMENT))
            assertEquals(1_531L, backing.engine.position)
            assertEquals(2, backing.engine.seekCount)
            assertEquals(0, original.engine.seekCount)
            assertEquals(1_281L, player.currentPositionMillis)
        } finally { player.release() }
    }

    @Test fun bufferedMutedTrackDoesNotSeekUntilPlayingAndClickBypassesDebounce() = runBlocking<Unit> {
        val original = FakeTrack()
        val backing = FakeTrack()
        val player = DualTrackPreviewSession(original.track, backing.track, Dispatchers.Unconfined)
        try {
            player.prepare("song")
            assertTrue(player.bindSession("session"))
            assertTrue(player.play())
            original.session.state.value = PreviewState.Buffered
            backing.engine.position = 900
            kotlinx.coroutines.delay(450)
            assertEquals(0, original.engine.seekCount)
            original.session.state.value = PreviewState.Playing
            assertTrue(player.switchMode(SongPlaybackMode.ORIGINAL))
            assertEquals(900L, original.engine.position)
            assertEquals(1, original.engine.seekCount)
            assertEquals(0, backing.engine.seekCount)
        } finally { player.release() }
    }

    @Test fun sessionHandoffKeepsTuningAndRejectsDifferentMediaSnapshots() = runBlocking<Unit> {
        val first = FakeTrack()
        val second = FakeTrack()
        val player = DualTrackPreviewSession(first.track, second.track, Dispatchers.Unconfined)
        try {
            player.prepare("song")
            val tuning = PlaybackTuning(2, .8f)
            assertTrue(player.setTuning(tuning))
            assertTrue(player.bindSession("session"))
            assertEquals(first.session.binding, player.playbackBinding)
            assertEquals(tuning, first.session.tuning.value)
            assertEquals(tuning, second.session.tuning.value)
            second.session.binding = second.session.binding.copy(referenceVersion = "different")
            assertFalse(player.bindSession("session"))
        } finally { player.release() }
    }

    @Test fun releaseDuringCrossfadeDoesNotPublishASuccessfulSwitch() = runBlocking<Unit> {
        val first = FakeTrack()
        val second = FakeTrack()
        val volumeChanged = CompletableDeferred<Unit>()
        second.engine.onVolume = { if (it > 0f && it < 1f) volumeChanged.complete(Unit) }
        val player = DualTrackPreviewSession(first.track, second.track, Dispatchers.Unconfined)
        player.prepare("song")
        player.play()
        val switching = async(Dispatchers.Unconfined) { player.switchMode(SongPlaybackMode.ACCOMPANIMENT) }
        volumeChanged.await()
        player.release()
        assertFalse(switching.await())
        assertEquals(PreviewState.Released, player.state.value)
        assertEquals(1, first.session.releaseCount)
        assertEquals(1, second.session.releaseCount)
    }

    private class FakeTrack(offsetMillis: Long = 0) {
        val engine = FakeEngine()
        val session = FakeSession(engine, offsetMillis)
        val track = DualTrackPreviewSession.Track(session, engine)
    }

    private class FakeSession(private val engine: FakeEngine, private val offset: Long) : PreviewSession {
        override val state = MutableStateFlow<PreviewState>(PreviewState.Idle)
        override val tuning = MutableStateFlow(PlaybackTuning())
        override val currentPositionMillis get() = (engine.position - offset).coerceAtLeast(0)
        var binding = PlaybackBindingDto(sourceAssetId = "source", accompanimentAssetId = "backing")
        override var playbackBinding: PlaybackBindingDto? = null
        var failPrepare = false
        var prepareCount = 0
        var releaseCount = 0
        override suspend fun prepare(songId: String) { prepareCount++; state.value = if (failPrepare) PreviewState.Error("失败") else PreviewState.Buffered }
        override suspend fun play(): Boolean { state.value = PreviewState.Playing; return true }
        override suspend fun pause(): Boolean { state.value = PreviewState.Buffered; return true }
        override suspend fun rewindToStart(): Boolean { engine.position = offset; return true }
        override suspend fun switchMode(mode: SongPlaybackMode): Boolean = error("切换不应重新加载单个播放器")
        override suspend fun bindSession(sessionId: String): Boolean {
            playbackBinding = binding
            state.value = PreviewState.Buffered
            return true
        }
        override suspend fun setTuning(value: PlaybackTuning): Boolean { tuning.value = value; return true }
        override fun release() { releaseCount++; state.value = PreviewState.Released }
        override suspend fun awaitReleased() = Unit
    }

    private class FakeEngine : PreviewEngine {
        var rendererReady = true
        override fun isReadyForSwitch(playing: Boolean) = rendererReady
        @Volatile var position = 0L
        val firstTuning = CompletableDeferred<PlaybackTuning>()
        val appliedTunings = java.util.concurrent.CopyOnWriteArrayList<PlaybackTuning>()
        override suspend fun setTuning(value: PlaybackTuning): Boolean {
            appliedTunings.add(value)
            firstTuning.complete(value)
            return true
        }
        var seekCount = 0
        var gain = 1f
        var onVolume: (Float) -> Unit = {}
        var onSeek: () -> Unit = {}
        override val currentPositionMillis get() = position
        override fun setVolume(volume: Float) { gain = volume; onVolume(volume) }
        override fun setListener(listener: suspend (PreviewEngineEvent) -> Unit) = Unit
        override fun load(url: String) = error("不应因切换重载")
        override fun seekTo(positionMillis: Long) { seekCount++; position = positionMillis; onSeek() }
        override fun play() = Unit
        override fun pause() = Unit
        override suspend fun releaseAndAwait() = Unit
    }
}
