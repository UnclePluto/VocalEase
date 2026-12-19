package com.vocaease.patient.core.media

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** 两条音轨预先准备并同步播放，切换只改变音量。 */
class DualTrackPreviewSession(
    private val original: Track,
    private val accompaniment: Track,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val grantSource: PreviewGrantSource? = null,
    private val onReleased: () -> Unit = {},
) : PreviewSession {
    class Track(val session: PreviewSession, val engine: PreviewEngine)

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val operations = Mutex()
    private val closed = AtomicBoolean()
    private val positionFloor = AtomicLong()
    private val switchGeneration = AtomicLong()
    private val switching = AtomicLong()
    private val preparationFailure = MutableStateFlow<PreviewState.Error?>(null)
    private val mode = MutableStateFlow(SongPlaybackMode.ORIGINAL)
    override val activeMode = mode.asStateFlow()
    private val mutableState = MutableStateFlow<PreviewState>(PreviewState.Idle)
    override val state = mutableState.asStateFlow()
    override val tuning get() = original.session.tuning
    override val playbackBinding get() = original.session.playbackBinding
    override val currentPositionMillis: Long
        get() {
            val position = track(mode.value).session.currentPositionMillis
            return positionFloor.updateAndGet { maxOf(it, position) }
        }
    private var synchronization: Job? = null

    init {
        applyVolumes()
        scope.launch {
            combine(original.session.state, accompaniment.session.state, mode, preparationFailure) { first, second, selected, failure ->
                val active = if (selected == SongPlaybackMode.ORIGINAL) first else second
                when {
                    failure != null -> failure
                    active is PreviewState.Error -> active
                    active == PreviewState.Ended || active == PreviewState.Playing -> active
                    // 录制已绑定后静音轨的错误不应覆盖主轨的播放、暂停和结束状态。
                    playbackBinding != null -> active
                    first is PreviewState.Error -> first
                    second is PreviewState.Error -> second
                    ready(first) && ready(second) -> PreviewState.Buffered
                    first == PreviewState.Idle && second == PreviewState.Idle -> PreviewState.Idle
                    else -> PreviewState.Buffering
                }
            }.collect { if (!closed.get()) mutableState.value = it }
        }
    }

    override suspend fun prepare(songId: String) = withContext(dispatcher) {
        operations.withLock {
            check(!closed.get())
            invalidateSwitch()
            synchronization?.cancel()
            preparationFailure.value = null
            val prepared = withTimeoutOrNull(20_000) {
                grantSource?.prepareTracks(songId)
                coroutineScope {
                    val first = async { original.session.prepare(songId) }
                    val second = async { accompaniment.session.prepare(songId) }
                    first.await()
                    second.await()
                }
                awaitBothReady()
            }
            if (prepared != true) {
                val failure = PreviewState.Error("原唱或伴奏加载失败，请重试")
                preparationFailure.value = failure
                if (!closed.get()) mutableState.value = failure
                return@withLock
            }
            positionFloor.set(0)
            applyVolumes()
        }
    }

    override suspend fun play(): Boolean = withContext(dispatcher) {
        operations.withLock {
            if (closed.get() || preparationFailure.value != null) return@withLock false
            invalidateSwitch()
            val active = track(mode.value)
            val muted = otherTrack()
            if (!active.session.play()) return@withLock false
            if (!muted.session.play() && playbackBinding == null) {
                active.session.pause()
                return@withLock false
            }
            synchronization?.cancel()
            synchronization = scope.launch {
                val alignment = BackgroundAlignment()
                while (isActive) {
                    delay(ALIGNMENT_INTERVAL_MS)
                    operations.withLock {
                        alignInactiveTrack(alignment)
                    }
                }
            }
            true
        }
    }

    override suspend fun pause(): Boolean = withContext(dispatcher) {
        operations.withLock {
            if (closed.get()) return@withLock false
            invalidateSwitch()
            synchronization?.cancel()
            val paused = track(mode.value).session.pause()
            otherTrack().session.pause()
            paused
        }
    }

    override suspend fun rewindToStart(): Boolean = withContext(dispatcher) {
        operations.withLock {
            if (closed.get()) return@withLock false
            invalidateSwitch()
            synchronization?.cancel()
            val first = original.session.rewindToStart()
            val second = accompaniment.session.rewindToStart()
            if (first && second) positionFloor.set(0)
            first && second
        }
    }

    // 只调整静音引擎，用户设置及录制时间锚点始终读取 session.tuning。
    private var accelerated: Track? = null

    private suspend fun restoreSpeed() {
        val track = accelerated ?: return
        if (track.engine.setTuning(track.session.tuning.value)) accelerated = null
    }

    private suspend fun invalidateSwitch(): Long {
        val generation = switchGeneration.incrementAndGet()
        switching.set(0)
        applyVolumes()
        restoreSpeed()
        return generation
    }

    private inner class MutedRecovery(private val destination: Track) {
        private var lagSince: Long? = null
        private var attempted = false
        private var settleUntil = 0L

        suspend fun waiting(lag: Long, now: Long): Boolean {
            if (accelerated != null) {
                if (lag <= 60L) {
                    restoreSpeed()
                    settleUntil = now + POSITION_SAMPLE_INTERVAL_MS
                }
                return true
            }
            if (attempted) return now < settleUntil
            // 定位后连续两次采样仍落后才追赶。大幅错位交给超时保护。
            if (lag <= MAX_RECOVERY_DRIFT_MS || lag > 400L) {
                lagSince = null
                return false
            }
            val start = lagSince ?: now.also { lagSince = it }
            if (now - start >= 2 * POSITION_SAMPLE_INTERVAL_MS) {
                attempted = true
                val user = destination.session.tuning.value
                val faster = user.copy(speed = (user.speed + .4f).coerceAtMost(2f))
                if (faster != user) {
                    accelerated = destination
                    if (!destination.engine.setTuning(faster)) restoreSpeed()
                }
            }
            return true
        }
    }

    override suspend fun switchMode(mode: SongPlaybackMode): Boolean = withContext(dispatcher) {
        val selected = this@DualTrackPreviewSession.mode
        val generation = operations.withLock {
            if (closed.get()) return@withContext false
            val next = invalidateSwitch()
            if (selected.value == mode) return@withContext true
            if (accelerated != null) return@withContext false
            switching.set(next)
            next
        }
        val destination = track(mode)
        val recovery = MutedRecovery(destination)
        val target = destination.session
        var step = 0
        var sought = false
        val started = TimeSource.Monotonic.markNow()
        try {
            // 仅本次主动定位时延长等待。等待和淡入淡出都在控制锁外，暂停可抢占。
            withTimeoutOrNull(SEEK_TIMEOUT_MS) {
                var result: Boolean? = null
                while (result == null) {
                    result = operations.withLock {
                        if (closed.get() || generation != switchGeneration.get()) return@withLock false
                        if (!sought && started.elapsedNow().inWholeMilliseconds >= SWITCH_TIMEOUT_MS) return@withLock false
                        val source = track(selected.value)
                        val active = source.session
                        val state = active.state.value
                        if (terminal(state) || terminal(target.state.value) ||
                            state == PreviewState.Idle || target.state.value == PreviewState.Idle) return@withLock false
                        // 先按正常容差准入。两轨独立采样，淡入后留一个采样周期的
                        // 回差，避免相邻采样在阈值两侧反复重置音量。
                        val playing = state == PreviewState.Playing
                        val tolerance = when {
                            !playing -> MAX_DRIFT_MS
                            step == 0 -> MAX_RECOVERY_DRIFT_MS
                            else -> MAX_RECOVERY_DRIFT_MS + POSITION_SAMPLE_INTERVAL_MS
                        }
                        val lag = if (sought) active.currentPositionMillis - target.currentPositionMillis else 0L
                        val bothReady = ready(state) && target.state.value == state && active.state.value == state &&
                            source.engine.isReadyForSwitch(playing) && destination.engine.isReadyForSwitch(playing)
                        val recovering = bothReady && playing && sought && step == 0 &&
                            recovery.waiting(lag, started.elapsedNow().inWholeMilliseconds)
                        // 播放器状态通过协程异步传递。定位后还需核对主线程上的实际状态。
                        if (!bothReady || recovering || accelerated != null || abs(lag) > tolerance) {
                            if (step > 0) applyVolumes()
                            step = 0
                        } else if (step == 0 && !sought && alignInactiveTrack()) {
                            // Media3 先报告目标位置，后异步缓冲。每次点击仅定位一次，
                            // 避免把缓冲期间主轨前进的距离当成新的定位请求。
                            sought = true
                        } else if (state == PreviewState.Buffered || step == 5) {
                            positionFloor.updateAndGet { maxOf(it, active.currentPositionMillis) }
                            selected.value = mode
                            return@withLock true
                        } else {
                            val gain = ++step / 5f
                            original.engine.setVolume(if (mode == SongPlaybackMode.ORIGINAL) gain else 1 - gain)
                            accompaniment.engine.setVolume(if (mode == SongPlaybackMode.ACCOMPANIMENT) gain else 1 - gain)
                        }
                        null
                    }
                    if (result == null) delay(10)
                }
                result
            } == true
        } finally {
            // 只有本次请求还持有音量控制权时才能复位，避免覆盖随后点击的新模式。
            withContext(NonCancellable) {
                operations.withLock {
                    switching.compareAndSet(generation, 0)
                    if (!closed.get() && generation == switchGeneration.get()) {
                        applyVolumes()
                        restoreSpeed()
                    }
                }
            }
        }
    }

    override suspend fun rememberBinding(sessionId: String, binding: com.vocaease.patient.core.network.dto.PlaybackBindingDto) {
        grantSource?.rememberBinding(sessionId, binding)
    }

    override suspend fun bindSession(sessionId: String): Boolean = withContext(dispatcher) {
        operations.withLock {
            if (closed.get()) return@withLock false
            invalidateSwitch()
            synchronization?.cancel()
            original.session.pause()
            accompaniment.session.pause()
            val loaded = coroutineScope {
                val first = async { original.session.bindSession(sessionId) }
                val second = async { accompaniment.session.bindSession(sessionId) }
                first.await() && second.await()
            }
            if (!loaded) return@withLock false
            if (withTimeoutOrNull(20_000) { awaitBothReady() } != true) return@withLock false
            val binding = original.session.playbackBinding
            if (binding == null || binding != accompaniment.session.playbackBinding || closed.get()) return@withLock false
            mode.value = SongPlaybackMode.ACCOMPANIMENT
            positionFloor.set(0)
            applyVolumes()
            true
        }
    }

    override suspend fun setTuning(value: PlaybackTuning): Boolean = withContext(dispatcher) {
        operations.withLock {
            if (closed.get()) return@withLock false
            if (switching.get() != 0L) invalidateSwitch()
            val previous = tuning.value
            if (!original.session.setTuning(value)) return@withLock false
            if (!accompaniment.session.setTuning(value)) {
                original.session.setTuning(previous)
                return@withLock false
            }
            accelerated = null
            true
        }
    }

    private fun alignInactiveTrack(background: BackgroundAlignment? = null): Boolean {
        val active = track(mode.value)
        val inactive = otherTrack()
        if (background != null && (
                switching.get() != 0L || active.session.state.value != PreviewState.Playing ||
                    inactive.session.state.value != PreviewState.Playing
            )
        ) {
            background.shouldSeek(null)
            return false
        }
        if (!ready(inactive.session.state.value)) return false
        val difference = active.session.currentPositionMillis - inactive.session.currentPositionMillis
        // 点击切换仍按歌曲时间立即对齐。将差值加到媒体物理位置，保留伴奏校准偏移。
        val needsSeek = background?.shouldSeek(difference) ?: (abs(difference) > MAX_DRIFT_MS)
        if (needsSeek) inactive.engine.seekTo((inactive.engine.currentPositionMillis + difference).coerceAtLeast(0))
        return needsSeek
    }

    /**
     * Media3 在 seek 后会先报告目标位置，再缓冲、解码。不能据此立刻判定同步已恢复，
     * 否则每次重新起播的延迟都会触发下一次 Range 请求。只在持续同向漂移时修正一次，
     * 两轨连续稳定播放 3 秒后才允许下一次后台修正。null 表示本轮没有可比较的播放时钟。
     */
    internal class BackgroundAlignment {
        private var driftStreak = 0
        private var remainingStableMillis = 0L

        fun shouldSeek(difference: Long?): Boolean {
            if (remainingStableMillis > 0) {
                remainingStableMillis = if (difference != null && abs(difference) <= MAX_DRIFT_MS) {
                    remainingStableMillis - ALIGNMENT_INTERVAL_MS
                } else STABLE_PERIOD_MS
                return false
            }
            val direction = when {
                difference == null || abs(difference) <= MAX_DRIFT_MS -> 0
                difference > 0 -> 1
                else -> -1
            }
            driftStreak = if (driftStreak * direction > 0) driftStreak + direction else direction
            if (abs(driftStreak) < 3) return false
            driftStreak = 0
            remainingStableMillis = STABLE_PERIOD_MS
            return true
        }
    }

    private companion object {
        const val SWITCH_TIMEOUT_MS = 300L
        const val SEEK_TIMEOUT_MS = 1_200L
        const val MAX_DRIFT_MS = 80L
        // 仅在播放中定位刚恢复时留出额外 40ms，日常校准阈值不变。
        const val MAX_RECOVERY_DRIFT_MS = 120L
        const val ALIGNMENT_INTERVAL_MS = 100L
        const val STABLE_PERIOD_MS = 3_000L
    }

    private suspend fun awaitBothReady(): Boolean =
        combine(original.session.state, accompaniment.session.state) { first, second ->
            when {
                ready(first) && ready(second) -> true
                terminal(first) || terminal(second) -> false
                else -> null
            }
        }.first { it != null } == true

    private fun terminal(state: PreviewState) = state is PreviewState.Error || state == PreviewState.Released || state == PreviewState.Ended
    private fun otherTrack() = if (mode.value == SongPlaybackMode.ORIGINAL) accompaniment else original

    private fun track(mode: SongPlaybackMode) = if (mode == SongPlaybackMode.ORIGINAL) original else accompaniment
    private fun ready(state: PreviewState) = state == PreviewState.Buffered || state == PreviewState.Playing
    private fun applyVolumes() {
        original.engine.setVolume(if (mode.value == SongPlaybackMode.ORIGINAL) 1f else 0f)
        accompaniment.engine.setVolume(if (mode.value == SongPlaybackMode.ACCOMPANIMENT) 1f else 0f)
    }

    override fun release() {
        if (!closed.compareAndSet(false, true)) return
        mutableState.value = PreviewState.Released
        scope.cancel()
        original.session.release()
        accompaniment.session.release()
        onReleased()
    }

    override suspend fun awaitReleased() {
        original.session.awaitReleased()
        accompaniment.session.awaitReleased()
    }
}
