package com.vocaease.patient.feature.training

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vocaease.patient.core.database.DraftState
import com.vocaease.patient.core.media.ReviewBackingState
import com.vocaease.patient.core.media.ReviewMix
import com.vocaease.patient.core.media.VoicePreset
import kotlin.math.roundToInt

private val Ink = Color(0xFF10211F)
private val Card = Color(0xFF203936)
private val Mint = Color(0xFF8DF3BF)
private val Soft = Color(0xFFBCD2CB)
private val Coral = Color(0xFFFFB6A6)

@Composable
fun ReviewScreen(
    state: ReviewUiState,
    videoContent: @Composable () -> Unit,
    onBack: () -> Unit,
    onPlayPause: () -> Unit,
    onSeek: (Long) -> Unit,
    onSwitchMedia: (ReviewMediaKind) -> Unit,
    onRerecord: () -> Unit,
    onDelete: () -> Unit,
    onConfirm: () -> Unit,
    onMix: (ReviewMix) -> Unit = {},
    onRetryBacking: () -> Unit = {},
) {
    var deleting by remember { mutableStateOf(false) }
    var rerecording by remember { mutableStateOf(false) }
    val interrupted = state.draftState == DraftState.INTERRUPTED
    val playable = state.canPlayback && !state.busy
    val actionable = !state.busy && !state.loading && state.draftState != null
    if (deleting || rerecording) {
        val close = { deleting = false; rerecording = false }
        AlertDialog(
            onDismissRequest = close,
            containerColor = Card,
            titleContentColor = Color.White,
            textContentColor = Soft,
            title = { Text(if (deleting) "删除本机草稿？" else "再唱一遍？") },
            text = {
                Text(if (deleting) "这次录制的本机音视频将被删除，删除后无法恢复。"
                    else "这次录制将保留在「我的」演唱历史中，可在草稿到期前回来对比。")
            },
            confirmButton = {
                TextButton(onClick = {
                    val action = if (deleting) onDelete else onRerecord
                    close()
                    action()
                }) { Text(if (deleting) "确认删除" else "保留并重录", color = if (deleting) Coral else Mint) }
            },
            dismissButton = { TextButton(onClick = close) { Text("取消", color = Soft) } },
        )
    }
    Column(
        Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF1D433D), Ink, Ink)))
            .testTag("review-root").padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack, enabled = !state.busy, modifier = Modifier.size(48.dp)
                .semantics { contentDescription = "返回" }) { Text("‹", color = Color.White, fontSize = 34.sp) }
            Text("本地回看", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f))
            if (actionable) TextButton(onClick = { deleting = true }) { Text("删除草稿", color = Coral) }
        }
        Column(
            Modifier.weight(1f).widthIn(max = 540.dp).fillMaxWidth().verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                Modifier.width(350.dp).height(192.dp).testTag("review-player-card")
                    .clip(RoundedCornerShape(20.dp)).background(Color(0xFF081A17)),
                contentAlignment = Alignment.Center,
            ) {
                when {
                    state.loading -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(color = Mint, modifier = Modifier.size(26.dp))
                        Text("正在检查录制文件", color = Soft, modifier = Modifier.padding(top = 14.dp))
                    }
                    !state.canPlayback -> Text("录制文件暂不可播放", color = Soft)
                    state.selectedMedia == ReviewMediaKind.VIDEO -> videoContent()
                    else -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.size(82.dp).background(Card, CircleShape), contentAlignment = Alignment.Center) {
                            Text("♫", color = Mint, fontSize = 38.sp)
                        }
                        Text(if (state.isPlaying) "正在回听" else "独立音频", color = Soft, modifier = Modifier.padding(top = 10.dp))
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(state.songTitle.ifBlank { "本地录制" }, Modifier.weight(1f), color = Color.White,
                    fontWeight = FontWeight.Bold, fontSize = 21.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text("时长 ${state.durationText}", color = Soft, fontSize = 13.sp)
            }
            if (!state.loading) Text(if (interrupted) "录制已中断" else state.validationMessage,
                Modifier.fillMaxWidth().padding(vertical = 2.dp), color = if (interrupted) Coral else Mint, fontSize = 13.sp)
            state.errorMessage?.let { Text(it, Modifier.fillMaxWidth(), color = Coral, fontSize = 14.sp) }
            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(16.dp)).background(Card)) {
                for (kind in ReviewMediaKind.entries) {
                    val label = if (kind == ReviewMediaKind.VIDEO) "视频" else "仅听音频"
                    MixChoice(label, state.selectedMedia == kind, playable, Modifier.weight(1f)
                        .semantics { contentDescription = "切换到$label" }) { onSwitchMedia(kind) }
                }
            }
            Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onPlayPause, enabled = playable, modifier = Modifier.size(48.dp)
                    .background(Mint, CircleShape).semantics { contentDescription = if (state.isPlaying) "暂停回听" else "播放录制" }) {
                    Text(if (state.isPlaying) "Ⅱ" else "▶", color = Ink, fontSize = 18.sp)
                }
                var dragging by remember { mutableStateOf<Float?>(null) }
                val end = state.durationMillis.coerceAtLeast(1).toFloat()
                val value = dragging ?: state.playbackPositionMillis.toFloat().coerceIn(0f, end)
                Slider(value, { dragging = it }, Modifier.weight(1f).padding(horizontal = 10.dp)
                    .semantics { contentDescription = "回听进度" }, enabled = playable, valueRange = 0f..end,
                    colors = mixColors(), onValueChangeFinished = { dragging?.let { onSeek(it.toLong()) }; dragging = null })
                Text(localTime(value.toLong()), color = Soft, fontSize = 13.sp)
            }
            if (state.canPlayback) MixPanel(state, onMix, onRetryBacking)
            Spacer(Modifier.height(4.dp))
        }
        Text(if (interrupted) "中断录制仅供回看，可保留后重录" else "提交保留原始录制，音效仅用于本次回听",
            color = Soft, fontSize = 12.sp, modifier = Modifier.padding(vertical = 5.dp))
        Row(Modifier.fillMaxWidth().padding(bottom = 9.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = { rerecording = true }, enabled = actionable, modifier = Modifier.weight(1f).heightIn(min = 52.dp),
                border = BorderStroke(1.dp, Soft), shape = RoundedCornerShape(18.dp)) { Text("重新录制", color = Color.White) }
            if (state.canConfirm) Button(onClick = onConfirm, enabled = actionable, modifier = Modifier.weight(1f).heightIn(min = 52.dp),
                shape = RoundedCornerShape(18.dp), colors = ButtonDefaults.buttonColors(containerColor = Mint)) {
                Text("确认提交", color = Ink, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun MixPanel(state: ReviewUiState, change: (ReviewMix) -> Unit, retry: () -> Unit) {
    val mix = state.mix
    val ready = state.backingState == ReviewBackingState.READY
    var expanded by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Card).padding(horizontal = 14.dp, vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (mix.enabled) "回听调音" else "正在听原件", color = Color.White,
                fontSize = 16.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            TextButton(onClick = { change(mix.copy(enabled = !mix.enabled)) }) {
                Text(if (mix.enabled) "对比原件" else "恢复调音", color = Mint)
            }
        }
        if (mix.enabled) {
            Row(Modifier.fillMaxWidth().background(Ink, RoundedCornerShape(14.dp))) {
                for (preset in VoicePreset.entries) {
                    MixChoice(preset.title, mix.preset == preset, !state.busy, Modifier.weight(1f)) {
                        change(mix.copy(preset = preset))
                    }
                }
            }
            if (ready) {
                MixLevel("人声", mix.voice) { change(mix.copy(voice = it)) }
                MixLevel("伴奏", mix.backing) { change(mix.copy(backing = it)) }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { expanded = !expanded }) {
                        Text(if (expanded) "收起同步微调" else "同步微调  ${mix.delayMs} ms", color = Mint)
                    }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = { change(ReviewMix()) }) { Text("重置", color = Soft) }
                }
                if (expanded) {
                    val scroll = remember { BringIntoViewRequester() }
                    LaunchedEffect(scroll) { scroll.bringIntoView() }
                    Text("伴奏延迟  ${mix.delayMs} ms  ·  负值提前，正值推迟", color = Soft, fontSize = 13.sp)
                    Slider(mix.delayMs.toFloat(), { change(mix.copy(delayMs = (it / 10).roundToInt() * 10)) },
                        Modifier.bringIntoViewRequester(scroll).semantics { contentDescription = "伴奏延迟" }, valueRange = -300f..300f, colors = mixColors())
                }
            } else Row(verticalAlignment = Alignment.CenterVertically) {
                Text(when (state.backingState) {
                    ReviewBackingState.LOADING -> "正在准备伴奏，可以先听录音"
                    ReviewBackingState.FAILED -> "伴奏暂不可用，仍可听录音"
                    else -> "缺少已校准的伴奏，仅播放本机录音"
                }, Modifier.weight(1f).padding(vertical = 10.dp), color = Soft, fontSize = 13.sp)
                if (state.backingState == ReviewBackingState.FAILED) TextButton(onClick = retry) { Text("重试", color = Mint) }
            }
        }
    }
}

@Composable
private fun MixLevel(label: String, level: Float, onChange: (Float) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Soft, fontSize = 14.sp)
        Slider(level, onChange, Modifier.weight(1f).padding(horizontal = 10.dp)
            .semantics { contentDescription = "${label}音量" }, colors = mixColors())
        Text("${(level * 100).roundToInt()}%", color = Color.White, fontSize = 13.sp, modifier = Modifier.width(44.dp))
    }
}

@Composable
private fun mixColors() = SliderDefaults.colors(thumbColor = Mint, activeTrackColor = Mint, inactiveTrackColor = Color(0xFF486861))

@Composable
private fun MixChoice(label: String, selected: Boolean, enabled: Boolean, modifier: Modifier, action: () -> Unit) {
    Box(modifier.heightIn(min = 48.dp).clickable(enabled = enabled, role = Role.Tab, onClick = action)
        .padding(4.dp).clip(RoundedCornerShape(12.dp)).background(if (selected) Mint else Color.Transparent)
        .padding(vertical = 9.dp), contentAlignment = Alignment.Center) {
        Text(label, color = if (selected) Ink else Soft, fontSize = 14.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
    }
}

private fun localTime(milliseconds: Long): String {
    val seconds = milliseconds.coerceAtLeast(0) / 1_000
    return "%02d:%02d".format(seconds / 60, seconds % 60)
}
