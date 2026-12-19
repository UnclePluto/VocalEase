package com.vocaease.patient.feature.training

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vocaease.patient.core.media.*
import kotlin.math.roundToInt

fun songTimeAt(recordingMs: Long, anchors: List<PlaybackAnchor>): Long? {
    val anchor = anchorAtOrBefore(anchors, recordingMs) ?: return null
    return anchor.songTimeAt(recordingMs)
}

// 独立的重组边界。播放帧只更新谱面，不让外层布局和相机取景器订阅毫秒时钟。
@Composable
internal fun SingingPitchTimeline(state: State<RecordingUiState>, modifier: Modifier, onRetry: () -> Unit) {
    SingingPitchTimeline(state.value, modifier, onRetry)
}

/** 卡拉 OK 横条谱面：判定线固定，音符跟随播放时钟从右向左滚动。 */
@Composable
fun SingingPitchTimeline(state: RecordingUiState, modifier: Modifier = Modifier, onRetry: () -> Unit = {}) {
    val rawNotes = (state.referencePitch as? ReferencePitchState.Ready)?.notes ?: emptyList()
    val simplified = remember(rawNotes) { buildKaraokeGuide(rawNotes) }
    val sparse = remember(simplified, state.totalDurationMillis) { sparseGuide(simplified, state.totalDurationMillis) }
    val guide = if (sparse) emptyList() else simplified
    val notes = remember(guide, state.tuning.semitones) {
        if (state.tuning.semitones == 0) guide else guide.map { it.copy(midiNote = it.midiNote + state.tuning.semitones) }
    }
    val lyrics = (state.lyrics as? LyricsState.Ready)?.lines ?: emptyList()
    val phrases = remember(notes, lyrics) { buildPitchDisplayPhrases(notes, lyrics) }
    val phrase = pitchDisplayPhraseAt(phrases, state.playbackPositionMillis)
    val playing = state.recordingState is RecordingState.Recording && !state.switchingMode && !state.tuningBusy &&
        state.playbackAnchors.lastOrNull()?.playing == true
    val sample = state.patientPitch
    val sampleAnchor = anchorAtOrBefore(state.playbackAnchors, sample.recordingMs)
    val sampleSongMs = sampleAnchor?.takeIf {
        it.playing && it.pitchSemitones == state.tuning.semitones && it.speed == state.tuning.speed &&
            it.segment == state.playbackAnchors.lastOrNull()?.segment && it.track == state.activeMode
    }?.songTimeAt(sample.recordingMs)
    // 仅在收到新采样、校准或变调时计算历史。普通播放帧只需更新坐标和样本时效。
    val feedback = remember(guide, rawNotes, state.pitchHistory, state.playbackAnchors, sample, state.tuning, sampleSongMs) {
        karaokeFeedback(guide, state.pitchHistory, state.playbackAnchors, sample,
            sample.recordingMs, sampleSongMs ?: 0, sampleSongMs != null, state.tuning, rawNotes)
    }
    val segmentStartMs = remember(state.playbackAnchors) {
        val anchors = state.playbackAnchors
        val last = anchors.lastOrNull()
        var start = anchors.lastIndex
        while (start > 0) {
            val prior = anchors[start - 1]
            if (!prior.playing || prior.segment != last?.segment || prior.track != last.track ||
                prior.speed != last.speed || prior.pitchSemitones != last.pitchSemitones) break
            start--
        }
        anchors.getOrNull(start)?.recordingMs ?: 0L
    }
    val cue = singingPitchCue(notes, state.pitchHistory, sample, state.recordingDurationMillis,
        state.playbackPositionMillis, playing, feedback.isMatching, sampleSongMs,
        feedback.matchedDurationMs, state.tuning.speed, segmentStartMs, rawNotes, state.playbackAnchors)
    val firstNoteMs = notes.firstOrNull()?.startMs
    // 只使用谱面实际显示的首音。判定线前方的音符一旦进入可视区就恢复横条。
    val showIntro = playing && cue.target == null && firstNoteMs != null && firstNoteMs > state.playbackPositionMillis &&
        timelineX(firstNoteMs, state.playbackPositionMillis, 1f) >= 1f
    val matching = feedback.isMatching && cue.detectedMidi != null && cue.target != null
    val viewport = remember { PatientPitchViewport() }
    val range = phrase?.range ?: remember(state.pitchHistory) { viewport.update(state.pitchHistory) }
    val muted = Color(0xFF95ADA0)
    val green = Color(0xFF5CE6A5)
    val targetColor = Color(0xFFDAE6ED)
    val patientHz = sample.frequencyHz?.takeIf { it.isFinite() && it > 0 && sample.confidence >= .85f }

    Column(modifier.testTag("singing-pitch-timeline")) {
        val label = when {
            state.recordingState is RecordingState.Paused -> "休息一下，准备好后继续"
            state.recordingState is RecordingState.Countdown || state.recordingState === RecordingState.Starting -> "跟随横条，唱出目标音高"
            state.recordingState !is RecordingState.Recording -> "演唱已结束"
            notes.isEmpty() -> if (lyrics.isEmpty()) "跟着音乐唱" else "跟着歌词唱"
            showIntro -> "听伴奏，准备第一句"
            phrase != null && state.playbackPositionMillis < phrase.notes.first().startMs ->
                "${secondsUntilEntry(phrase.notes.first().startMs, state.playbackPositionMillis, state.tuning.speed)} 秒后进入本句"
            else -> cue.label
        }
        PitchHeading(cue.detectedMidi?.roundToInt(), cue.target?.midiNote?.roundToInt(), label, matching, cue.close)
        if (showIntro) {
            IntroCountdown(
                firstNoteMs = requireNotNull(firstNoteMs), positionMs = state.playbackPositionMillis,
                speed = state.tuning.speed, modifier = Modifier.fillMaxWidth().weight(1f),
            )
        } else Canvas(Modifier.fillMaxWidth().weight(1f).graphicsLayer {}.testTag("singing-pitch-canvas").semantics {
            contentDescription = patientHz?.let { "患者实时音高：${it.toInt()} Hz" } ?: "患者实时音高：静音或不稳定"
            stateDescription = if (matching) "跟上旋律，音符点亮" else label
        }) {
            val inset = 10.dp.toPx().coerceAtMost(size.width / 8f)
            val plotWidth = (size.width - inset * 2).coerceAtLeast(1f)
            val positionMs = state.playbackPositionMillis
            fun x(ms: Long) = inset + timelineX(ms, positionMs, plotWidth)
            val axis = x(positionMs)
            val padding = 14.dp.toPx().coerceAtMost(size.height / 4f)
            val usableHeight = (size.height - padding * 2).coerceAtLeast(1f)
            val noteHeight = (usableHeight / (range.second - range.first).coerceAtLeast(1f) * .72f)
                .coerceIn(4.dp.toPx(), 7.dp.toPx())
            fun y(midi: Float) = padding + pitchY(midi, range, usableHeight)
            // 少量无音名的辅助线，取消键盘式深浅条纹。
            for (midi in range.first.toInt()..range.second.toInt()) {
                if (midi % 2 == 0) {
                    val lineY = y(midi.toFloat())
                    drawLine(Color(0xFFCAD8D0).copy(alpha = .10f), Offset(inset, lineY),
                        Offset(size.width - inset, lineY), .5.dp.toPx())
                }
            }
            clipRect(left = inset, right = size.width - inset) {
                val firstIndex = firstNoteEndingAfter(notes, positionMs - PITCH_HISTORY_MS)
                for (index in firstIndex until notes.size) {
                    val note = notes[index]
                    val left = x(note.startMs)
                    if (left >= size.width - inset) break
                    val right = x(note.endMs)
                    if (right <= inset) continue
                    val centerY = y(note.midiNote)
                    val top = centerY - noteHeight / 2
                    val corner = CornerRadius(noteHeight / 2)
                    val isCurrent = note === cue.target
                    // 同一句的连续换音用细线连接。保留换气间隔，不把休止画成需要唱的长音。
                    val previous = notes.getOrNull(index - 1)
                    if (previous != null && note.startMs - previous.endMs in 0..60) {
                        drawLine(targetColor.copy(alpha = .32f),
                            Offset(x(previous.endMs) - 1.dp.toPx(), y(previous.midiNote)),
                            Offset(left + 1.dp.toPx(), centerY), 1.5.dp.toPx())
                    }
                    val color = when {
                        isCurrent -> Color.White
                        note.endMs <= positionMs -> targetColor.copy(alpha = .29f)
                        else -> targetColor.copy(alpha = .70f)
                    }
                    if (isCurrent) {
                        val pad = 3.dp.toPx()
                        drawRoundRect(Color.White.copy(alpha = .10f), Offset(left - pad, top - pad),
                            Size(right - left + 2 * pad, noteHeight + 2 * pad), CornerRadius(corner.x + pad))
                    }
                    drawRoundRect(color, Offset(left, top), Size(right - left, noteHeight), corner)
                    for (span in feedback.matchedSpans) {
                        if (span.pitchSemitones != state.tuning.semitones) continue
                        val from = maxOf(note.startMs, span.startMs)
                        val to = minOf(note.endMs, span.endMs)
                        if (to > from) {
                            val hitLeft = x(from)
                            val hitRight = x(to)
                            if (hitRight > hitLeft) drawRoundRect(green, Offset(hitLeft, top), Size(hitRight - hitLeft, noteHeight), corner)
                        }
                    }
                }
                drawLine(Color.White.copy(alpha = .35f), Offset(axis, padding / 2), Offset(axis, size.height - padding / 2), 1.dp.toPx())
                cue.detectedMidi?.let { midi ->
                    // 容错内吸附到目标横条，明显偏音仍在实际音符位置提示；不折叠八度。
                    val displayMidi = cue.target?.takeIf { matching }?.midiNote ?: midi
                    val center = Offset(axis, y(displayMidi).coerceIn(padding / 2, size.height - padding / 2))
                    val color = if (matching) green else Color.White
                    drawCircle(color.copy(alpha = .19f), 11.dp.toPx(), center)
                    drawCircle(StudioBackground, 6.5.dp.toPx(), center)
                    drawCircle(color, 5.dp.toPx(), center)
                }
            }
        }
        if (notes.isEmpty()) Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text(when (state.referencePitch) {
                ReferencePitchState.Failed -> "参考音高加载失败；仍显示您的声音"
                ReferencePitchState.Loading -> "参考音高加载中…"
                ReferencePitchState.Unaligned -> "伴奏起点未校准；仍显示您的声音"
                else -> if (sparse) "参考音太少，仅显示你的声音" else "暂无参考音高，仅显示你的声音"
            }, color = muted, fontSize = 11.sp, modifier = Modifier.weight(1f))
            if (state.referencePitch == ReferencePitchState.Failed) TextButton(onClick = onRetry) { Text("重试", color = green, fontSize = 11.sp) }
        }
    }
}

@Composable
private fun PitchHeading(patientNote: Int?, targetNote: Int?, label: String, matching: Boolean, close: Boolean) {
    val muted = Color(0xFFB0C3BA)
    val emphasis = when {
        matching -> Color(0xFF5CE6A5)
        close -> Color(0xFFFFD790)
        else -> Color.White
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("演唱音高", color = muted, fontSize = 12.sp, modifier = Modifier.weight(1f))
        patientNote?.let { midi ->
            Text("当前 ${midiNoteName(midi.toFloat())}", color = muted, fontSize = 12.sp,
                modifier = Modifier.testTag("patient-pitch-label"))
            Spacer(Modifier.width(14.dp))
        }
        Text(targetNote?.let { "目标 ${midiNoteName(it.toFloat())}" } ?: "目标 —",
            color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.testTag("target-pitch-label"))
    }
    Row(Modifier.fillMaxWidth().padding(top = 3.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = emphasis, fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f).testTag("pitch-direction-label"))
        if (targetNote != null) Text("绿线表示已跟上", color = muted, fontSize = 11.sp)
    }
}

/** 调速后展示按当前速度还需等待的秒数。暂停、缓冲或丢帧时不使用独立计时器。 */
internal fun secondsUntilEntry(firstNoteMs: Long, positionMs: Long, speed: Float): Long {
    val remaining = firstNoteMs - positionMs.coerceAtLeast(0)
    val songMillisPerSecond = (speed * 1000f).roundToInt().coerceAtLeast(1)
    return if (remaining <= 0) 0 else 1 + (remaining - 1) / songMillisPerSecond
}

@Composable
private fun IntroCountdown(firstNoteMs: Long, positionMs: Long, speed: Float, modifier: Modifier) {
    val seconds = secondsUntilEntry(firstNoteMs, positionMs, speed)
    Column(
        modifier.testTag("intro-countdown"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
    ) {
        Text("$seconds 秒后开唱", color = StudioText, fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold)
        // 刻度仅表示首句前的已播比例，避免把静态间隔误作歌曲节拍。
        Canvas(Modifier.fillMaxWidth(.72f).height(16.dp)) {
            val progress = (positionMs.toFloat() / firstNoteMs).coerceIn(0f, 1f)
            val interval = size.width / 25
            repeat(25) { index ->
                val fill = (progress * 25 - index).coerceIn(0f, 1f)
                val h = size.height * (.45f + fill * .55f)
                val width = interval * .48f
                drawRoundRect(
                    color = StudioAccent.copy(alpha = .18f + fill * .82f),
                    topLeft = Offset(interval * (index + .5f) - width / 2, (size.height - h) / 2),
                    size = Size(width, h), cornerRadius = CornerRadius(width / 2),
                )
            }
        }
    }
}
