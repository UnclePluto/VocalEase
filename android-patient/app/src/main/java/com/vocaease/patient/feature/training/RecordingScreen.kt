package com.vocaease.patient.feature.training

import androidx.compose.foundation.background
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

data class RecordingUiState(
    val tuning: com.vocaease.patient.core.media.PlaybackTuning = com.vocaease.patient.core.media.PlaybackTuning(),
    val tuningBusy: Boolean = false,
    val songTitle: String = "",
    val lyrics: LyricsState = LyricsState.Unavailable,
    val totalDurationMillis: Long = 0,
    val playbackPositionMillis: Long = 0,
    val recordingDurationMillis: Long = 0,
    val recordingState: RecordingState = RecordingState.Countdown(3),
    val activeMode: com.vocaease.patient.core.media.SongPlaybackMode = com.vocaease.patient.core.media.SongPlaybackMode.ACCOMPANIMENT,
    val switchingMode: Boolean = false,
    val referencePitch: ReferencePitchState = ReferencePitchState.Unavailable,
    val patientPitch: com.vocaease.patient.core.media.PitchSample = com.vocaease.patient.core.media.PitchSample(0,null,0f),
    val pitchHistory: List<com.vocaease.patient.core.media.PitchSample> = emptyList(),
    val playbackAnchors: List<com.vocaease.patient.core.media.PlaybackAnchor> = emptyList(),
    val faceStatus: String = "请让嘴部、下颌和颈部位于引导区域内",
    val keepScreenOn: Boolean = false,
    val cameraReady: Boolean = false,
    val navigateReviewDraftId: String? = null,
    val errorMessage: String? = null,
    val showExitConfirmation: Boolean = false,
    val exitBusy: Boolean = false,
    val canResumeRecording: Boolean = true,
    val controlBusy: Boolean = false,
    val showRestartConfirmation: Boolean = false,
)

@Composable
fun RecordingScreen(
    state: RecordingUiState,
    preview: @Composable () -> Unit,
    onStop: () -> Unit,
    onClose: () -> Unit,
    onModeChange: (com.vocaease.patient.core.media.SongPlaybackMode) -> Unit = {},
    onRetryLyrics: () -> Unit = {},
    onRetryReferencePitch: () -> Unit = {},
    onConfirmExit: () -> Unit = {},
    onCancelExit: () -> Unit = {},
    onPauseToggle: () -> Unit = {},
    onRequestRestart: () -> Unit = {},
    onConfirmRestart: () -> Unit = {},
    onCancelRestart: () -> Unit = {},
    onTuningChange: (com.vocaease.patient.core.media.PlaybackTuning) -> Unit = {},
) {
    val paused = state.recordingState is RecordingState.Paused
    val active = paused || state.recordingState is RecordingState.Recording
    val interrupted = state.recordingState is RecordingState.Interrupted
    val available = !state.controlBusy && !state.exitBusy && !state.showExitConfirmation && !state.showRestartConfirmation
    // 停止录制始终优先于切换音轨或调音。两种操作可能要等待远端资源。
    val canStop = active && available
    val canChange = available && !state.tuningBusy && !state.switchingMode
    var tuningOpen by remember { mutableStateOf(false) }
    LaunchedEffect(state.errorMessage) { if (state.errorMessage != null) tuningOpen = false }
    val expanded = active && tuningOpen
    BackHandler(enabled = expanded && available) { tuningOpen = false }

    BoxWithConstraints(
        Modifier.fillMaxSize().background(StudioBackground).safeDrawingPadding()
            .testTag("recording-root").padding(horizontal = 14.dp),
    ) {
        val compact = maxHeight < 660.dp
        val gap = if (compact) 5.dp else 10.dp
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            RecordingHeader(
                title = state.songTitle, recordingState = state.recordingState, cameraReady = state.cameraReady,
                elapsedSeconds = state.recordingDurationMillis.coerceAtLeast(0) / 1_000,
                positionSeconds = state.playbackPositionMillis.coerceAtLeast(0) / 1_000,
                totalSeconds = state.totalDurationMillis.coerceAtLeast(0) / 1_000,
                enabled = !state.controlBusy && !state.exitBusy, onClose = onClose,
            )
            StudioProgress(state.playbackPositionMillis, state.totalDurationMillis)
            Box(
                modifier = Modifier.fillMaxWidth().weight(if (compact) .26f else .23f).testTag("recording-lyrics"),
                contentAlignment = Alignment.Center,
            ) {
                RecordingLyrics(state.lyrics, state.playbackPositionMillis, onRetryLyrics)
            }
            if (state.recordingState is RecordingState.Countdown && state.cameraReady) {
                Column(
                    Modifier.fillMaxWidth().weight(.37f).clip(RoundedCornerShape(20.dp))
                        .background(Color(0x80051410)).testTag("recording-countdown"),
                    verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(state.recordingState.remainingSeconds.toString(), color = Color(0xFF70EABC),
                        fontSize = if (compact) 40.sp else 64.sp, fontWeight = FontWeight.Bold)
                    Text("调整好位置，即将开唱", color = StudioText, fontSize = 15.sp)
                }
            } else SingingPitchTimeline(
                state,
                Modifier.fillMaxWidth().weight(.37f).clip(RoundedCornerShape(20.dp))
                    .background(Color(0x80051410)).padding(horizontal = 12.dp, vertical = if (compact) 5.dp else 12.dp),
                onRetryReferencePitch,
            )
            Spacer(Modifier.height(gap))
            // 展开调音不重建或缩放取景器，保持 CameraX 绑定的裁切范围。
            Box(
                modifier = Modifier.fillMaxWidth().weight(if (compact) .37f else .40f)
                    .clip(RoundedCornerShape(20.dp)).background(StudioPanel).testTag("front-camera-preview"),
            ) {
                preview()
                LowerFaceNeckGuide(Modifier.fillMaxSize().padding(bottom = 24.dp))
                Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    if (expanded) StudioTuner(state.tuning, canChange, onTuningChange)
                    val error = state.errorMessage
                    Text(
                        error ?: state.faceStatus,
                        modifier = Modifier.fillMaxWidth().background(Color(0xD507100C))
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                            .semantics { if (error != null) liveRegion = LiveRegionMode.Polite },
                        color = if (error == null) StudioText else StudioWarning,
                        textAlign = TextAlign.Center, fontSize = 12.sp, lineHeight = 16.sp,
                    )
                }
            }
            Spacer(Modifier.height(gap))
            StudioControls(
                recording = true, activeMode = state.activeMode, tuning = state.tuning, expanded = expanded,
                modeEnabled = state.recordingState is RecordingState.Recording && canChange,
                tuningEnabled = active && canChange, onModeChange = onModeChange, onToggleTuning = { tuningOpen = !tuningOpen },
            )
            Row(
                Modifier.fillMaxWidth().padding(vertical = gap),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (!interrupted) RecordingAction(
                    label = if (paused) "继续演唱" else "暂停",
                    onClick = onPauseToggle, enabled = active && available,
                    primary = paused, modifier = Modifier.weight(1f).testTag("recording-pause"),
                )
                RecordingAction(
                    label = if (paused) "保存已录部分" else "结束并保存",
                    onClick = onStop, enabled = canStop, primary = !paused && !interrupted,
                    modifier = Modifier.weight(if (paused) 1.4f else 1.65f)
                        .semantics { contentDescription = "结束录制" },
                )
                if (paused || interrupted) RecordingAction(
                    label = "重新录制", onClick = onRequestRestart, enabled = canChange, primary = interrupted,
                    modifier = Modifier.weight(1f).testTag("recording-restart"),
                )
            }
        }
    }
    if (state.showExitConfirmation) {
        AlertDialog(
            onDismissRequest = { if (!state.exitBusy && state.canResumeRecording) onCancelExit() },
            title = { Text("确认不保存并返回？") },
            text = { Text(if (state.canResumeRecording) "歌曲和录制已暂停。返回后，本次录制将被丢弃。" else state.errorMessage ?: "本次录制将被丢弃，返回演唱准备页。") },
            confirmButton = { TextButton(onClick = onConfirmExit, enabled = !state.exitBusy) { Text(if (state.exitBusy) "正在返回…" else "不保存并返回") } },
            dismissButton = { TextButton(onClick = onCancelExit, enabled = !state.exitBusy && state.canResumeRecording) { Text("取消，继续演唱") } },
        )
    }
    if (state.showRestartConfirmation) AlertDialog(
        onDismissRequest = { if (!state.controlBusy) onCancelRestart() },
        title = { Text("重新录制这首歌？") },
        text = { Text("本次已录内容将被丢弃，从头重新开始。取消后仍保持暂停。") },
        confirmButton = { TextButton(onClick = onConfirmRestart, enabled = !state.controlBusy) { Text("丢弃并重新录制") } },
        dismissButton = { TextButton(onClick = onCancelRestart, enabled = !state.controlBusy) { Text("保留本次录制") } },
    )
}

@Composable
private fun RecordingHeader(
    title: String,
    recordingState: RecordingState,
    cameraReady: Boolean,
    elapsedSeconds: Long,
    positionSeconds: Long,
    totalSeconds: Long,
    enabled: Boolean,
    onClose: () -> Unit,
) {
    val status = when (recordingState) {
        is RecordingState.Countdown -> if (cameraReady) "准备录制 ${recordingState.remainingSeconds}" else "正在打开相机"
        RecordingState.Starting -> "正在启动录制"
        is RecordingState.Recording -> "●  REC  ${formatTime(elapsedSeconds)}"
        is RecordingState.Paused -> "录制已暂停"
        RecordingState.Finalizing -> "正在保存录制…"
        is RecordingState.Reviewable -> "录制已保存"
        is RecordingState.Interrupted -> "录制已中断"
    }
    Row(Modifier.fillMaxWidth().heightIn(min = 54.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(
            onClick = onClose, enabled = enabled,
            modifier = Modifier.size(48.dp).semantics {
                contentDescription = "返回演唱准备"
                role = Role.Button
            },
        ) {
            Text("×", color = StudioText, fontSize = 26.sp)
        }
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            Text(title, color = StudioText, fontSize = 16.sp, lineHeight = 21.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold)
            Text("${formatTime(positionSeconds)} / ${formatTime(totalSeconds)}",
                color = StudioMuted, fontSize = 12.sp, lineHeight = 16.sp)
        }
        Text(
            status, color = if (recordingState is RecordingState.Recording) Color(0xFFFFBBAD) else StudioText,
            fontSize = 12.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.background(Color(0x64071510), RoundedCornerShape(50)).padding(horizontal = 10.dp, vertical = 6.dp),
        )
    }
}

@Composable
private fun RecordingAction(
    label: String, onClick: () -> Unit, enabled: Boolean, primary: Boolean, modifier: Modifier,
) {
    Button(
        onClick = onClick, enabled = enabled, modifier = modifier.heightIn(min = 58.dp),
        shape = RoundedCornerShape(18.dp), contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (primary) StudioAccent else StudioPanel,
            contentColor = if (primary) StudioInk else StudioText,
            disabledContainerColor = StudioPanel, disabledContentColor = StudioMuted,
        ),
    ) {
        Text(label, fontSize = 15.sp, lineHeight = 19.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
    }
}

private fun formatTime(totalSeconds: Long): String = "%02d:%02d".format(totalSeconds / 60, totalSeconds % 60)
