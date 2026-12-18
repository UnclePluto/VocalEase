package com.vocaease.patient.feature.training

import androidx.lifecycle.ViewModel
import com.vocaease.patient.core.database.AccountScopedDraftStorage
import com.vocaease.patient.core.database.SessionBindingMismatchException
import com.vocaease.patient.core.database.StaleAccountScopeException
import com.vocaease.patient.core.media.RecordingCoordinator
import com.vocaease.patient.core.media.RecordingStagingIdentity
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private const val TRACK_UNAVAILABLE = "音轨暂时不可用，继续播放当前音轨"

data class RecordingDraftInfo(
    val draftId: String,
    val songTitle: String,
    val totalDurationMillis: Long,
    val accountScopeHash: String = "",
    val sessionId: String = "",
    val creationKey: String = "",
    val songId: String = "",
)

interface RecordingDraftGateway {
    suspend fun load(draftId: String): RecordingDraftInfo
    suspend fun acknowledgeHandoff(draftId: String)
    suspend fun markInterrupted(draftId: String, reason: RecordingInterruption, durationMillis: Long)
    suspend fun discard(draftId: String) = Unit
}

class AccountScopedRecordingDraftGateway(
    private val storage: AccountScopedDraftStorage,
) : RecordingDraftGateway {
    override suspend fun load(draftId: String): RecordingDraftInfo {
        val draft = storage.findDraft(draftId) ?: throw SessionBindingMismatchException()
        val preparation = storage.findPreparationDraft(draftId) ?: throw SessionBindingMismatchException()
        if (preparation.serverSessionId != draft.sessionId || preparation.songId != draft.songId) {
            throw SessionBindingMismatchException()
        }
        return RecordingDraftInfo(
            draftId,
            preparation.songTitle,
            preparation.songDurationSeconds.coerceAtLeast(0) * 1_000L,
            storage.accountScopeHash,
            draft.sessionId,
            draft.creationKey,
            draft.songId,
        )
    }

    override suspend fun acknowledgeHandoff(draftId: String) {
        if (!storage.acknowledgePreparationHandoff(draftId)) throw SessionBindingMismatchException()
    }

    override suspend fun markInterrupted(
        draftId: String,
        reason: RecordingInterruption,
        durationMillis: Long,
    ) {
        storage.markRecordingInterrupted(draftId, durationMillis, reason.safeMessage())
    }
    override suspend fun discard(draftId: String) = storage.deleteReviewDraft(draftId)
}

class RecordingViewModel(
    private val draftId: String,
    private val coordinator: RecordingCoordinator,
    private val gateway: RecordingDraftGateway,
    private val countdownTick: suspend (Int) -> Unit,
    dispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val cleanupDispatcher: CoroutineDispatcher = dispatcher,
    private val referenceRepository: ReferencePitchRepository? = null,
    private val lyricsRepository: LyricsRepository? = null,
    private val cameraStreaming: (() -> Boolean)? = null,
) : ViewModel() {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val lifecycleMutex = Mutex()
    private val exitMutex = Mutex()
    private val stopPending = AtomicBoolean()
    private val playbackChange = AtomicReference<Job?>()
    private val acknowledged = AtomicBoolean()
    private val left = AtomicBoolean()
    private var ticker: Job? = null
    private var pitchJob: Job? = null
    private var lyricsJob: Job? = null
    private var lyricsSongId: String? = null
    private var referenceJob: Job? = null
    private var resumeAfterExit = false
    @Volatile private var cleanupJob: Job? = null
    private val mutableState = MutableStateFlow(RecordingUiState())
    val state: StateFlow<RecordingUiState> = mutableState.asStateFlow()

    init {
        scope.launch {
            coordinator.state.collect(::onRecordingState)
        }
        pitchJob = scope.launch {
            coordinator.pitch.collect { sample ->
                updateState { current ->
                    if (left.get() || coordinator.state.value !is RecordingState.Recording || current.switchingMode || current.tuningBusy) current
                    else current.copy(
                        patientPitch = sample,
                        playbackAnchors = coordinator.anchors,
                        recordingDurationMillis = coordinator.recordingDurationMillis,
                        playbackPositionMillis = coordinator.playbackPositionMillis,
                        pitchHistory = appendPitch(current.pitchHistory, sample),
                    )
                }
            }
        }
    }

    private fun appendPitch(
        history: List<com.vocaease.patient.core.media.PitchSample>,
        sample: com.vocaease.patient.core.media.PitchSample,
    ): List<com.vocaease.patient.core.media.PitchSample> {
        if (history.lastOrNull()?.recordingMs == sample.recordingMs) return history
        return buildList(minOf(200, history.size + 1)) {
            for (i in maxOf(0, history.size - 199) until history.size) add(history[i])
            add(sample)
        }
    }

    suspend fun start() = lifecycleMutex.withLock {
        if (left.get() || mutableState.value.songTitle.isNotEmpty()) return@withLock
        try {
            val info = gateway.load(draftId)
            updateState { it.copy(
                songTitle = info.songTitle,
                totalDurationMillis = info.totalDurationMillis,
                tuning = coordinator.tuning.value,
            ) }
            lyricsSongId = info.songId
            retryLyrics()
            retryReferencePitch()
            if (info.accountScopeHash.isNotBlank() && info.sessionId.isNotBlank() && info.creationKey.isNotBlank()) {
                coordinator.takeOver(
                    draftId,
                    RecordingStagingIdentity(info.accountScopeHash, draftId, info.sessionId, info.creationKey),
                )
            } else {
                coordinator.takeOver(draftId)
            }
            if (cameraStreaming != null) {
                val ready = kotlinx.coroutines.withTimeoutOrNull(8_000) {
                    while (!cameraStreaming.invoke() && !left.get() && coordinator.state.value is RecordingState.Countdown) delay(50)
                    cameraStreaming.invoke()
                }
                if (left.get() || coordinator.state.value !is RecordingState.Countdown) return@withLock
                check(ready == true) { "前置相机未就绪" }
            }
            for (second in 3 downTo 1) {
                if (!canContinueCountdown()) return@withLock
                updateState { it.copy(recordingState = RecordingState.Countdown(second), cameraReady = true) }
                countdownTick(second)
            }
            if (canContinueCountdown()) coordinator.onCountdownFinished()
        } catch (error: CancellationException) {
            throw error
        } catch (_: StaleAccountScopeException) {
            interruptLocally(RecordingInterruption.ACCOUNT_CHANGED)
            runCatching { coordinator.interrupt(RecordingInterruption.ACCOUNT_CHANGED) }
        } catch (_: Exception) {
            interruptLocally(RecordingInterruption.CAMERA)
            runCatching { coordinator.interrupt(RecordingInterruption.CAMERA) }
        }
    }

    private suspend fun canContinueCountdown(): Boolean {
        if (left.get() || coordinator.state.value !is RecordingState.Countdown) return false
        if (mutableState.value.showExitConfirmation) {
            mutableState.first { !it.showExitConfirmation || it.recordingState !is RecordingState.Countdown }
        }
        if (left.get() || coordinator.state.value !is RecordingState.Countdown) return false
        check(cameraStreaming?.invoke() != false) { "前置相机预览已中断" }
        return true
    }

    fun retryLyrics() {
        val repository = lyricsRepository ?: return
        val id = lyricsSongId ?: return
        if (left.get()) return
        lyricsJob?.cancel()
        lyricsJob = scope.launch {
            updateState { it.copy(lyrics = LyricsState.Loading) }
            val result = repository.load(id)
            if (!left.get()) updateState { it.copy(lyrics = result) }
        }
    }

    fun retryReferencePitch() {
        if (left.get()) return
        val id = lyricsSongId ?: return
        val repository = referenceRepository ?: return
        val binding = coordinator.playbackBinding
        val version = binding?.referenceVersion ?: return
        if (!binding.alignmentVerified || binding.accompanimentOffsetMs == null) {
            updateState { it.copy(referencePitch = ReferencePitchState.Unaligned) }
            return
        }
        referenceJob?.cancel()
        referenceJob = scope.launch {
            updateState { it.copy(referencePitch = ReferencePitchState.Loading) }
            val result = repository.load(id, version)
            if (!left.get()) updateState { it.copy(referencePitch = result) }
        }
    }

    suspend fun requestExit() = exitMutex.withLock {
        if (left.get() || mutableState.value.showExitConfirmation || mutableState.value.showRestartConfirmation) return@withLock
        updateState { it.copy(exitBusy = true) }
        try {
            if (cameraStreaming != null && coordinator.state.value is RecordingState.Countdown) {
                updateState { it.copy(showExitConfirmation = true, canResumeRecording = true) }
                return@withLock
            }
            val active = kotlinx.coroutines.withTimeoutOrNull(10_000) {
                coordinator.state.first { it !is RecordingState.Countdown && it !== RecordingState.Starting }
            }
            val paused = when (active) {
                is RecordingState.Recording -> coordinator.pause()
                is RecordingState.Paused -> true
                else -> false
            }
            resumeAfterExit = active is RecordingState.Recording && paused
            if (active == null || (!paused && coordinator.state.value is RecordingState.Recording)) {
                coordinator.interrupt(RecordingInterruption.CAMERA)
            }
            if (!left.get()) updateState { it.copy(showExitConfirmation = true, canResumeRecording = paused) }
        } finally { updateState { it.copy(exitBusy = false) } }
    }

    suspend fun cancelExit() = exitMutex.withLock {
        if (left.get() || !mutableState.value.showExitConfirmation) return@withLock
        updateState { it.copy(exitBusy = true) }
        try {
            val resumed = if (resumeAfterExit) coordinator.resume() else
                coordinator.state.value is RecordingState.Paused || coordinator.state.value is RecordingState.Countdown
            updateState { it.copy(
                showExitConfirmation = false,
                errorMessage = if (resumed) null else "录制已中断，请返回准备页重新开始",
                navigateReviewDraftId = if (coordinator.state.value is RecordingState.Reviewable) draftId else null,
            ) }
        } finally { updateState { it.copy(exitBusy = false) } }
    }

    suspend fun confirmExit(): Boolean = exitMutex.withLock {
        if (!mutableState.value.showExitConfirmation || mutableState.value.exitBusy) return@withLock false
        updateState { it.copy(exitBusy = true, canResumeRecording = false) }
        try {
            leave()
            gateway.discard(draftId)
            updateState { it.copy(showExitConfirmation = false, navigateReviewDraftId = null) }
            true
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            updateState { it.copy(errorMessage = "录制已停止，清理失败，请再次确认返回") }
            false
        } finally { updateState { it.copy(exitBusy = false) } }
    }

    suspend fun togglePause() {
        if (mutableState.value.switchingMode) playbackChange.get()?.cancel()
        exitMutex.withLock {
            val current = mutableState.value
            if (left.get() || current.showExitConfirmation || current.showRestartConfirmation || current.exitBusy || current.controlBusy) return@withLock
            updateState { it.copy(controlBusy = true) }
            try {
                val changed = when (coordinator.state.value) {
                    is RecordingState.Recording -> coordinator.pause()
                    is RecordingState.Paused -> coordinator.resume()
                    else -> return@withLock
                }
                if (!changed) updateState { it.copy(errorMessage = "录制状态切换失败，请保存已录部分或重新录制") }
            } finally { updateState { it.copy(controlBusy = false) } }
        }
    }

    suspend fun requestRestart() = exitMutex.withLock {
        val current = mutableState.value
        if (left.get() || current.showExitConfirmation || current.showRestartConfirmation || current.exitBusy || current.controlBusy) return@withLock
        if (coordinator.state.value !is RecordingState.Recording && coordinator.state.value !is RecordingState.Paused && coordinator.state.value !is RecordingState.Interrupted) return@withLock
        updateState { it.copy(controlBusy = true) }
        try {
            if (coordinator.state.value is RecordingState.Recording && !coordinator.pause()) return@withLock
            updateState { it.copy(showRestartConfirmation = true) }
        } finally { updateState { it.copy(controlBusy = false) } }
    }

    suspend fun cancelRestart() = exitMutex.withLock {
        if (!mutableState.value.controlBusy) updateState { it.copy(showRestartConfirmation = false,
            navigateReviewDraftId = if (coordinator.state.value is RecordingState.Reviewable) draftId else it.navigateReviewDraftId) }
    }

    suspend fun confirmRestart(): Boolean = exitMutex.withLock {
        if (!mutableState.value.showRestartConfirmation || mutableState.value.controlBusy) return@withLock false
        updateState { it.copy(controlBusy = true) }
        try {
            leave()
            gateway.discard(draftId)
            updateState { it.copy(showRestartConfirmation = false, navigateReviewDraftId = null) }
            true
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            updateState { it.copy(errorMessage = "清理本次录制失败，请重试") }
            false
        } finally { updateState { it.copy(controlBusy = false) } }
    }

    suspend fun stop() {
        if (!stopPending.compareAndSet(false, true)) return
        try {
            playbackChange.get()?.cancel()
            exitMutex.withLock {
                val current = mutableState.value
                if (left.get() || current.showExitConfirmation || current.showRestartConfirmation || current.exitBusy || current.controlBusy) return@withLock
                if (coordinator.state.value !is RecordingState.Recording && coordinator.state.value !is RecordingState.Paused) return@withLock
                updateState { it.copy(controlBusy = true) }
                try { coordinator.stop() }
                finally { updateState { it.copy(controlBusy = false) } }
            }
        } finally {
            stopPending.set(false)
        }
    }

    // 只取消正在等待的音轨/调音操作，不取消界面的调用协程，也不打断草稿提交。
    private suspend fun changePlayback(block: suspend () -> Unit) = exitMutex.withLock {
        if (left.get() || stopPending.get()) return@withLock
        try {
            coroutineScope {
                val job = currentCoroutineContext().job
                playbackChange.set(job)
                try {
                    if (!stopPending.get()) block()
                } finally {
                    playbackChange.compareAndSet(job, null)
                }
            }
        } catch (_: CancellationException) {
            currentCoroutineContext().ensureActive()
        }
    }

    suspend fun onHostStopped() = coordinator.interrupt(RecordingInterruption.CAMERA)

    suspend fun onAudioFocusLost() = coordinator.interrupt(RecordingInterruption.AUDIO)

    suspend fun leave() {
        if (!left.compareAndSet(false, true)) {
            cleanupJob?.join()
            return
        }
        cancelAndClose()
    }

    fun disposeRoute() {
        if (!left.compareAndSet(false, true)) return
        if (mutableState.value.recordingState is RecordingState.Reviewable) {
            coordinator.close()
            ticker?.cancel()
            pitchJob?.cancel()
            lyricsJob?.cancel()
            referenceJob?.cancel()
            return
        }
        val cleanupScope = CoroutineScope(SupervisorJob() + cleanupDispatcher)
        cleanupJob = cleanupScope.launch {
            try {
                cancelAndClose()
            } finally {
                cleanupScope.cancel()
            }
        }
    }

    suspend fun switchMode(mode:com.vocaease.patient.core.media.SongPlaybackMode) = changePlayback {
        if(mutableState.value.switchingMode || mutableState.value.showExitConfirmation || mutableState.value.exitBusy || coordinator.state.value !is RecordingState.Recording) return@changePlayback
        updateState { it.copy(switchingMode = true, errorMessage = it.errorMessage?.takeUnless { message -> message == TRACK_UNAVAILABLE }) }
        try {
            val changed = try { coordinator.switchMode(mode) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { false }
            currentCoroutineContext().ensureActive()
            if (left.get() || stopPending.get() || coordinator.state.value !is RecordingState.Recording) return@changePlayback
            updateState { it.copy(
                activeMode = coordinator.activeMode.value,
                playbackAnchors = coordinator.anchors,
                errorMessage = if (changed) null else TRACK_UNAVAILABLE,
            ) }
        } finally { updateState { it.copy(switchingMode = false) } }
    }

    suspend fun setTuning(value: com.vocaease.patient.core.media.PlaybackTuning) = changePlayback {
        val current = mutableState.value
        if (left.get() || current.controlBusy || current.exitBusy || current.showExitConfirmation ||
            current.showRestartConfirmation || current.switchingMode ||
            (coordinator.state.value !is RecordingState.Recording && coordinator.state.value !is RecordingState.Paused)) return@changePlayback
        updateState { it.copy(tuningBusy = true) }
        try {
            val applied = coordinator.setTuning(value)
            updateState { it.copy(tuning = coordinator.tuning.value, playbackAnchors = coordinator.anchors,
                playbackPositionMillis = coordinator.playbackPositionMillis,
                errorMessage = if (applied) null else "音调或速度调整失败，已保留原设置") }
        } finally { updateState { it.copy(tuningBusy = false) } }
    }

    fun consumeReviewNavigation() {
        updateState { it.copy(navigateReviewDraftId = null) }
    }

    override fun onCleared() {
        disposeRoute()
        scope.cancel()
    }

    private suspend fun cancelAndClose() {
        try {
            runCatching { coordinator.interrupt(RecordingInterruption.CANCELLED) }
            runCatching {
                gateway.markInterrupted(
                    draftId,
                    RecordingInterruption.CANCELLED,
                    coordinator.recordingDurationMillis,
                )
            }
        } finally {
            coordinator.close()
            ticker?.cancel()
            pitchJob?.cancel()
            lyricsJob?.cancel()
            referenceJob?.cancel()
        }
    }

    private suspend fun onRecordingState(recordingState: RecordingState) {
        if (left.get()) return
        updateState {
            it.copy(
                recordingState = recordingState,
                keepScreenOn = recordingState === RecordingState.Starting ||
                    recordingState is RecordingState.Recording || recordingState is RecordingState.Paused || recordingState === RecordingState.Finalizing,
                recordingDurationMillis = coordinator.recordingDurationMillis,
                playbackPositionMillis = coordinator.playbackPositionMillis,
            )
        }
        when (recordingState) {
            is RecordingState.Recording -> {
                if (acknowledged.compareAndSet(false, true)) {
                    try {
                        gateway.acknowledgeHandoff(draftId)
                    } catch (_: StaleAccountScopeException) {
                        interruptLocally(RecordingInterruption.ACCOUNT_CHANGED)
                        coordinator.interrupt(RecordingInterruption.ACCOUNT_CHANGED)
                        return
                    } catch (_: Exception) {
                        interruptLocally(RecordingInterruption.STORAGE)
                        coordinator.interrupt(RecordingInterruption.STORAGE)
                        return
                    }
                }
                startTicker(recordingState)
            }
            is RecordingState.Reviewable -> {
                ticker?.cancel()
                updateState {
                    it.copy(
                        recordingDurationMillis = recordingState.durationMillis,
                        navigateReviewDraftId = if (it.showExitConfirmation || it.showRestartConfirmation || it.exitBusy) null else draftId,
                    )
                }
            }
            is RecordingState.Interrupted -> {
                ticker?.cancel()
                runCatching {
                    gateway.markInterrupted(draftId, recordingState.reason, coordinator.recordingDurationMillis)
                }
                updateState { it.copy(errorMessage = recordingState.reason.patientMessage()) }
            }
            is RecordingState.Paused -> {
                ticker?.cancel()
                val silence = com.vocaease.patient.core.media.PitchSample(coordinator.recordingDurationMillis, null, 0f)
                updateState { it.copy(patientPitch = silence, pitchHistory = (it.pitchHistory + silence).takeLast(200)) }
            }
            else -> Unit
        }
    }

    private fun startTicker(generation: RecordingState.Recording) {
        if (ticker?.isActive == true) return
        ticker = scope.launch {
            while (coordinator.state.value is RecordingState.Recording) {
                val duration = coordinator.recordingDurationMillis
                val playbackPosition = coordinator.playbackPositionMillis
                updateState { current ->
                    if (current.recordingState == generation && coordinator.state.value == generation) {
                        current.copy(
                            recordingDurationMillis = duration,
                            playbackPositionMillis = playbackPosition,
                            activeMode = coordinator.activeMode.value,
                            playbackAnchors = coordinator.anchors,
                            tuning = coordinator.tuning.value,
                        )
                    } else {
                        current
                    }
                }
                delay(32)
            }
        }
    }

    private suspend fun interruptLocally(reason: RecordingInterruption) {
        runCatching { gateway.markInterrupted(draftId, reason, coordinator.recordingDurationMillis) }
        updateState {
            it.copy(
                recordingState = RecordingState.Interrupted(reason),
                keepScreenOn = false,
                errorMessage = reason.patientMessage(),
            )
        }
    }

    private inline fun updateState(transform: (RecordingUiState) -> RecordingUiState) {
        mutableState.update(transform)
    }
}

private fun RecordingInterruption.safeMessage(): String = when (this) {
    RecordingInterruption.CAMERA -> "相机录制中断"
    RecordingInterruption.AUDIO -> "麦克风录制中断"
    RecordingInterruption.FINALIZE -> "录制封装失败"
    RecordingInterruption.VALIDATION -> "录制媒体校验失败"
    RecordingInterruption.STORAGE -> "录制保存失败"
    RecordingInterruption.ACCOUNT_CHANGED -> "账号切换导致录制中断"
    RecordingInterruption.CANCELLED -> "录制已取消"
}

private fun RecordingInterruption.patientMessage(): String = when (this) {
    RecordingInterruption.ACCOUNT_CHANGED -> "账号已切换，录制已中断"
    RecordingInterruption.CAMERA -> "摄像头不可用，录制已中断"
    RecordingInterruption.AUDIO -> "麦克风不可用，录制已中断"
    RecordingInterruption.CANCELLED -> "录制已取消"
    else -> "录制未能安全保存，请重新录制"
}
