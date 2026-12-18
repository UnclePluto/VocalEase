package com.vocaease.patient.feature.training

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vocaease.patient.core.media.PlaybackTuning
import com.vocaease.patient.core.media.SongPlaybackMode
import kotlin.math.round

internal val StudioBackground = Brush.verticalGradient(
    listOf(Color(0xFF204D40), Color(0xFF0C201B), Color(0xFF071711)),
)
internal val StudioAccent = Color(0xFF63EDB6)
internal val StudioInk = Color(0xFF042F20)
internal val StudioText = Color(0xFFF6FFFB)
internal val StudioMuted = Color(0xFFBBD1C9)
internal val StudioPanel = Color(0x16FFFFFF)
internal val StudioWarning = Color(0xFFFFCEA4)

/** 仅做界面装饰，不承载歌曲封面或分析信息。 */
@Composable
internal fun StudioArtwork(modifier: Modifier) {
    Canvas(modifier.clip(RoundedCornerShape(22))) {
        val w = size.width
        val h = size.height
        drawRect(Brush.verticalGradient(listOf(Color(0xFFBD7473), Color(0xFFFFBE82), Color(0xFFEB906A))))
        drawCircle(Color(0xFFFFE6AC), w * .135f, Offset(w * .64f, h * .36f))
        fun ridge(height: Float, slope: Float, color: Color) {
            val y = h * height
            drawPath(Path().apply {
                moveTo(0f, y)
                cubicTo(w * .36f, y - slope * h, w * .5f, y + slope * h, w, y - slope * h)
                lineTo(w, h)
                lineTo(0f, h)
                close()
            }, color)
        }
        ridge(.57f, .14f, Color(0xFFA4585A))
        ridge(.53f, -.23f, Color(0xFF703F52))
        ridge(.83f, .25f, Color(0xFF3E3244))
        ridge(.75f, -.18f, Color(0xFF22283A))
    }
}

/** 歌曲时钟和录音时钟在变速时并不相等。这里始终显示原曲进度。 */
@Composable
internal fun StudioProgress(positionMillis: Long, durationMillis: Long) {
    StudioProgress(durationMillis) { positionMillis }
}

@Composable
internal fun StudioProgress(durationMillis: Long, positionMillis: () -> Long) {
    fun ratio() = if (durationMillis > 0) (positionMillis().toFloat() / durationMillis).coerceIn(0f, 1f) else 0f
    Canvas(
        Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(50)).background(StudioPanel)
            .semantics { progressBarRangeInfo = ProgressBarRangeInfo(ratio(), 0f..1f) },
    ) {
        drawRect(StudioAccent, size = Size(size.width * ratio(), size.height))
    }
}

@Composable
internal fun StudioControls(
    recording: Boolean,
    activeMode: SongPlaybackMode,
    tuning: PlaybackTuning,
    expanded: Boolean,
    modeEnabled: Boolean,
    tuningEnabled: Boolean,
    onModeChange: (SongPlaybackMode) -> Unit,
    onToggleTuning: () -> Unit,
) {
    val prefix = if (recording) "recording" else "preview"
    val summary = remember(tuning) { "${tuning.pitchLabel}  ·  ${tuning.speedLabel}" }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.weight(1.5f).selectableGroup().background(StudioPanel, RoundedCornerShape(16.dp))) {
            SongPlaybackMode.entries.forEach { mode ->
                val selected = activeMode == mode
                Box(
                    Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(16.dp))
                        .background(if (selected) StudioAccent else Color.Transparent)
                        .testTag("$prefix-mode-${mode.wire}")
                        .selectable(selected, enabled = modeEnabled, role = Role.Tab, onClick = { onModeChange(mode) }),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        if (recording && selected) "✓ ${mode.label}" else mode.label,
                        color = if (selected) StudioInk else StudioText, fontWeight = FontWeight.Bold,
                        fontSize = 14.sp, lineHeight = 18.sp, textAlign = TextAlign.Center,
                    )
                }
            }
        }
        Column(
            Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(16.dp))
                .background(if (expanded) StudioAccent else StudioPanel)
                .testTag("$prefix-tuning")
                .semantics { stateDescription = if (expanded) "已展开" else "已收起" }
                .clickable(enabled = tuningEnabled || expanded, role = Role.Button, onClick = onToggleTuning),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
        ) {
            Text(if (expanded) "收起调音" else "调音", color = if (expanded) StudioInk else StudioText,
                fontWeight = FontWeight.Bold, fontSize = 14.sp, lineHeight = 18.sp)
            Text(summary, color = if (expanded) StudioInk else StudioMuted,
                fontSize = 11.sp, lineHeight = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun StudioTuner(tuning: PlaybackTuning, enabled: Boolean, onChange: (PlaybackTuning) -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(Color(0xFF17392F), RoundedCornerShape(18.dp))
            .testTag("playback-tuning-controls"),
    ) {
        TuningRow(
            "pitch", "音调", tuning.pitchLabel, "降调", "升调", "恢复原调",
            enabled, tuning.semitones > -6, tuning.semitones < 6,
        ) { step -> onChange(tuning.copy(semitones = if (step == 0) 0 else tuning.semitones + step)) }
        TuningRow(
            "speed", "速度", tuning.speedLabel, "减速", "加速", "恢复原速",
            enabled, tuning.speed > .5f, tuning.speed < 2f,
        ) { step ->
            val speed = if (step == 0) 1f else (round(tuning.speed * 10 + step) / 10).coerceIn(.5f, 2f)
            onChange(tuning.copy(speed = speed))
        }
    }
}

@Composable
private fun TuningRow(
    key: String,
    label: String,
    value: String,
    decrease: String,
    increase: String,
    reset: String,
    enabled: Boolean,
    canDecrease: Boolean,
    canIncrease: Boolean,
    change: (Int) -> Unit,
) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = StudioMuted, fontSize = 14.sp, modifier = Modifier.padding(end = 8.dp))
        for (step in -1..1) {
            val active = enabled && when (step) { -1 -> canDecrease; 1 -> canIncrease; else -> true }
            val id = when (step) { -1 -> "down"; 1 -> "up"; else -> "reset" }
            val description = when (step) { -1 -> decrease; 1 -> increase; else -> reset }
            Box(
                (if (step == 0) Modifier.weight(1f) else Modifier.width(48.dp))
                    .heightIn(min = 48.dp).testTag("$key-$id")
                    .semantics {
                        if (step == 0) stateDescription = value
                        contentDescription = description
                    }
                    .clickable(enabled = active, role = Role.Button) { change(step) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    when (step) { -1 -> "−"; 1 -> "+"; else -> value },
                    color = if (active) StudioAccent else StudioMuted,
                    fontSize = if (step == 0) 15.sp else 24.sp, fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}
