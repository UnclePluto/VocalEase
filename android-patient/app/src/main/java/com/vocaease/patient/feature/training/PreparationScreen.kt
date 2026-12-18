package com.vocaease.patient.feature.training

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vocaease.patient.core.media.PreviewState
import java.util.Locale

@Composable
fun PreparationScreen(
    state: PreparationUiState,
    onBack: () -> Unit,
    onStart: () -> Unit,
    onRequestPermissions: () -> Unit,
    onOpenSettings: () -> Unit,
    onRetry: () -> Unit,
    onPreviewToggle: () -> Unit = {},
    onRetryPreview: () -> Unit = {},
    modifier: Modifier = Modifier,
    onModeChange: (com.vocaease.patient.core.media.SongPlaybackMode) -> Unit = {},
    onRetryLyrics: () -> Unit = {},
    onTuningChange: (com.vocaease.patient.core.media.PlaybackTuning) -> Unit = {},
) {
    var tuningOpen by remember(state.song?.id) { mutableStateOf(false) }
    BackHandler(enabled = tuningOpen) { tuningOpen = false }
    Column(
        modifier.fillMaxSize().background(StudioBackground).safeDrawingPadding().padding(horizontal = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.fillMaxWidth().heightIn(min = 58.dp)) {
            TextButton(
                onClick = onBack, shape = CircleShape,
                modifier = Modifier.align(Alignment.CenterStart).size(48.dp).semantics { contentDescription = "返回" },
                colors = ButtonDefaults.textButtonColors(containerColor = StudioPanel),
            ) {
                Text("‹", color = StudioText, fontSize = 28.sp, lineHeight = 28.sp)
            }
            Text(
                "演唱准备", Modifier.align(Alignment.Center), color = StudioText,
                fontSize = 17.sp, fontWeight = FontWeight.Bold,
            )
        }
        val song = state.song
        if (song == null) {
            Spacer(Modifier.weight(1f))
            if (state.isLoading) {
                CircularProgressIndicator(color = StudioAccent)
            } else {
                Text(state.errorMessage ?: "正在加载演唱准备…", color = StudioMuted)
                if (state.errorMessage != null) TextButton(onClick = onRetry) { Text("重试", color = StudioAccent) }
            }
            Spacer(Modifier.weight(1f))
            return@Column
        }

        val previewReady = state.previewState == PreviewState.Buffered || state.previewState == PreviewState.Playing ||
            state.previewState == PreviewState.Ended
        Column(
            modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            SongIdentity(song, state.previewState, state.previewPositionMillis / 1_000L, !state.isCreatingSession,
                onPreviewToggle, onRetryPreview)
            StudioProgress(state.previewPositionMillis, song.durationSeconds * 1_000L)
            StudioControls(
                recording = false, activeMode = state.previewMode, tuning = state.tuning, expanded = tuningOpen,
                modeEnabled = !state.isCreatingSession && previewReady, tuningEnabled = !state.isCreatingSession && previewReady,
                onModeChange = onModeChange, onToggleTuning = { tuningOpen = !tuningOpen },
            )
            if (tuningOpen) StudioTuner(state.tuning, !state.isCreatingSession && previewReady, onTuningChange)
            PreparationLyrics(state.lyrics, onRetryLyrics, state.previewPositionMillis)
            Column(
                Modifier.fillMaxWidth().background(StudioPanel, RoundedCornerShape(22.dp)).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("开始前请确认", color = StudioText, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                PreparationTip("01", "露出嘴部、下颌和颈部", "将手机放稳，让鼻子以下到颈部出现在引导框中。")
                PreparationTip("02", "建议连接耳机", state.preflight.warning ?: "建议优先使用有线耳机，减少伴奏串音和延迟。")
            }
        }
        state.errorMessage?.takeUnless { it == (state.previewState as? PreviewState.Error)?.message }?.let {
            Text(
                it, Modifier.fillMaxWidth().padding(top = 6.dp).semantics { liveRegion = LiveRegionMode.Polite },
                color = StudioWarning, fontSize = 13.sp, lineHeight = 18.sp, textAlign = TextAlign.Center,
            )
        }
        DeviceStatus(state, onRequestPermissions, onOpenSettings)
        Button(
            onClick = onStart, enabled = previewReady && state.preflight.canStart && !state.isCreatingSession,
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).testTag("start-singing"),
            shape = RoundedCornerShape(18.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = StudioAccent, contentColor = StudioInk,
                disabledContainerColor = StudioPanel, disabledContentColor = StudioMuted,
            ),
        ) {
            Text(
                when {
                    state.countdownSecond != null -> "准备开唱  ${state.countdownSecond}"
                    state.isCreatingSession -> "正在准备伴奏…"
                    else -> "用伴奏开唱"
                },
                fontSize = 17.sp, fontWeight = FontWeight.Bold,
            )
        }
        Spacer(Modifier.height(14.dp))
    }
}

@Composable
private fun SongIdentity(
    song: PreparationSong,
    preview: PreviewState,
    elapsedSeconds: Long,
    controlsEnabled: Boolean,
    onPreviewToggle: () -> Unit,
    onRetryPreview: () -> Unit,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        StudioArtwork(Modifier.size(94.dp))
        Column(Modifier.weight(1f).padding(start = 16.dp)) {
            Text(
                song.title, color = StudioText, fontSize = 25.sp, lineHeight = 31.sp,
                fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            Text(
                "${song.artist}  ·  ${formatDuration(song.durationSeconds.toLong())}",
                color = StudioMuted, fontSize = 14.sp, lineHeight = 20.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            val label = when (preview) {
                PreviewState.Buffered -> "试听"
                PreviewState.Playing -> "暂停试听"
                PreviewState.Ended -> "再听一遍"
                is PreviewState.Error -> "重新试听"
                else -> "缓冲中"
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(
                    onClick = if (preview is PreviewState.Error) onRetryPreview else onPreviewToggle,
                    enabled = controlsEnabled && (preview is PreviewState.Error || preview == PreviewState.Buffered ||
                        preview == PreviewState.Playing || preview == PreviewState.Ended),
                    contentPadding = PaddingValues(horizontal = 10.dp),
                    modifier = Modifier.heightIn(min = 48.dp).testTag("preview-toggle")
                        .semantics { contentDescription = if (preview == PreviewState.Buffered) "试听歌曲" else label },
                ) {
                    Text(label, color = StudioAccent, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                }
                if (elapsedSeconds > 0) Text(formatDuration(elapsedSeconds), color = StudioMuted, fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun PreparationTip(number: String, title: String, description: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(number, color = StudioAccent, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        Column(Modifier.weight(1f)) {
            Text(title, color = StudioText, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            Text(description, color = StudioMuted, fontSize = 13.sp, lineHeight = 19.sp)
        }
    }
}

@Composable
private fun DeviceStatus(state: PreparationUiState, onRequestPermissions: () -> Unit, onOpenSettings: () -> Unit) {
    val checks = state.preflight
    val permissionBlocked = PreflightBlocker.CAMERA_PERMISSION in checks.blockers ||
        PreflightBlocker.AUDIO_PERMISSION in checks.blockers
    val status = when {
        checks.openSettingsRequired -> "相机或麦克风权限已关闭"
        permissionBlocked -> "需要相机与麦克风权限"
        PreflightBlocker.FRONT_CAMERA in checks.blockers -> "未检测到前置摄像头"
        PreflightBlocker.STORAGE in checks.blockers -> {
            val shortfall = checks.storageShortfallBytes
            if (shortfall <= 0) "存储空间不足" else "存储空间不足，预计还需释放 ${(shortfall - 1) / (1024 * 1024) + 1} MiB"
        }
        PreflightBlocker.OFFLINE in checks.blockers -> "请连接网络后再开唱"
        state.previewState is PreviewState.Error -> state.previewState.message
        PreflightBlocker.PREVIEW_BUFFER in checks.blockers -> "歌曲正在缓冲"
        else -> "相机与麦克风已授权"
    }
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            status, Modifier.weight(1f), textAlign = if (permissionBlocked) TextAlign.Start else TextAlign.Center,
            color = if (checks.canStart) StudioMuted else StudioWarning,
            fontSize = 13.sp, lineHeight = 18.sp,
        )
        when {
            checks.openSettingsRequired -> TextButton(onClick = onOpenSettings) { Text("前往系统设置", color = StudioAccent) }
            permissionBlocked -> TextButton(onClick = onRequestPermissions) { Text("授权", color = StudioAccent) }
        }
    }
}

private fun formatDuration(seconds: Long): String = String.format(
    Locale.CHINA, "%d:%02d", seconds.coerceAtLeast(0) / 60, seconds.coerceAtLeast(0) % 60,
)
