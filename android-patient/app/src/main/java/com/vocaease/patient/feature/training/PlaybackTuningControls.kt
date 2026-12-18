package com.vocaease.patient.feature.training

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vocaease.patient.core.media.PlaybackTuning
import kotlin.math.round

/** 每次点按立即应用；点击中间数值分别恢复原调、原速。 */
@Composable
fun PlaybackTuningControls(
    tuning: PlaybackTuning,
    onChange: (PlaybackTuning) -> Unit,
    enabled: Boolean = true,
    dark: Boolean = true,
) {
    val color = if (dark) Color(0xFFE4EFE8) else Color(0xFF173529)
    Row(Modifier.fillMaxWidth().height(48.dp).testTag("playback-tuning-controls")
        .background(if (dark) Color(0xFF0D1B14) else Color(0xFFE8F2EC), RoundedCornerShape(12.dp)),
        verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { onChange(tuning.copy(semitones = tuning.semitones - 1)) },
            enabled = enabled && tuning.semitones > -6,
            modifier = Modifier.width(48.dp).testTag("pitch-down").semantics { contentDescription = "降调" }) {
            Text("−", color = color, fontSize = 20.sp)
        }
        TextButton(onClick = { onChange(tuning.copy(semitones = 0)) }, enabled = enabled,
            modifier = Modifier.weight(1f).testTag("pitch-reset").semantics { contentDescription = "恢复原调" },
            contentPadding = PaddingValues(0.dp)) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(tuning.pitchLabel, color = color, fontSize = 11.sp, maxLines = 1)
                Text("音调", color = color.copy(alpha = .6f), fontSize = 9.sp)
            }
        }
        TextButton(onClick = { onChange(tuning.copy(semitones = tuning.semitones + 1)) },
            enabled = enabled && tuning.semitones < 6,
            modifier = Modifier.width(48.dp).testTag("pitch-up").semantics { contentDescription = "升调" }) {
            Text("+", color = color, fontSize = 20.sp)
        }
        Box(Modifier.width(1.dp).height(24.dp).background(color.copy(alpha = .15f)))
        TextButton(onClick = { onChange(tuning.copy(speed = (round((tuning.speed - .1f) * 10) / 10).coerceAtLeast(.5f))) },
            enabled = enabled && tuning.speed > .5f,
            modifier = Modifier.width(48.dp).testTag("speed-down").semantics { contentDescription = "减速" }) {
            Text("−", color = color, fontSize = 20.sp)
        }
        TextButton(onClick = { onChange(tuning.copy(speed = 1f)) }, enabled = enabled,
            modifier = Modifier.weight(1f).testTag("speed-reset").semantics { contentDescription = "恢复原速" },
            contentPadding = PaddingValues(0.dp)) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(tuning.speedLabel, color = color, fontSize = 12.sp, maxLines = 1)
                Text("速度", color = color.copy(alpha = .6f), fontSize = 9.sp)
            }
        }
        TextButton(onClick = { onChange(tuning.copy(speed = (round((tuning.speed + .1f) * 10) / 10).coerceAtMost(2f))) },
            enabled = enabled && tuning.speed < 2f,
            modifier = Modifier.width(48.dp).testTag("speed-up").semantics { contentDescription = "加速" }) {
            Text("+", color = color, fontSize = 20.sp)
        }
    }
}
