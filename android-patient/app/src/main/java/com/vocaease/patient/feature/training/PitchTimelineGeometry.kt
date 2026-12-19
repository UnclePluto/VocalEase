package com.vocaease.patient.feature.training

import com.vocaease.patient.core.media.PitchSample
import com.vocaease.patient.core.media.pitchToMidi
import com.vocaease.patient.core.network.dto.ReferenceNoteDto
import com.vocaease.patient.core.network.dto.LyricLineDto
import kotlin.math.round

// 判定线位于左侧四分之一。留 1.4 秒回看，提前展示约 4.2 秒的旋律。
internal const val PITCH_HISTORY_MS = 1400L

fun timelineX(noteMs: Long, positionMs: Long, widthPx: Float): Float =
    widthPx / 4f + (noteMs - positionMs) * widthPx / (4f * PITCH_HISTORY_MS)

/** 只改变谱面的坐标；判准仍使用原始时间与绝对音高，不进行八度折叠。 */
data class PitchDisplayPhrase(
    val notes: List<ReferenceNoteDto>,
    val range: Pair<Float, Float>,
    val switchMs: Long,
) {
    val startMs: Long = (notes.first().startMs - 350).coerceAtLeast(0)
    val endMs: Long = maxOf(notes.last().endMs + 450, startMs + 3000)

    fun x(timeMs: Long, widthPx: Float): Float =
        (timeMs - startMs).toFloat() / (endMs - startMs) * widthPx
}

/** 优先按歌词分句；无歌词时按休止/八秒上限分组。换句才换音域，句内不追随麦克风缩放。 */
fun buildPitchDisplayPhrases(
    notes: List<ReferenceNoteDto>,
    lyrics: List<LyricLineDto>,
): List<PitchDisplayPhrase> {
    val boundaries = lyrics.map { it.timeMs }.distinct().sorted()
    val groups = mutableListOf<MutableList<ReferenceNoteDto>>()
    var boundaryIndex = 0
    var previousBucket = -1
    for (note in notes) {
        var start = note.startMs
        while (start < note.endMs) {
            while (boundaryIndex < boundaries.size && boundaries[boundaryIndex] <= start) boundaryIndex++
            val end = minOf(note.endMs, boundaries.getOrNull(boundaryIndex) ?: Long.MAX_VALUE)
            val current = groups.lastOrNull()
            if (current == null || previousBucket != boundaryIndex ||
                start - current.last().endMs > 1500 || start - current.first().startMs >= 8000) {
                groups += mutableListOf<ReferenceNoteDto>()
            }
            groups.last() += note.copy(startMs = start, endMs = end)
            previousBucket = boundaryIndex
            start = end
        }
    }
    return groups.mapIndexed { index, group ->
        // 已经过去抖的音符全部纳入局部音域，保留高低音，边缘各留至少两个半音。
        val range = pitchRange(group.map { it.midiNote })
        val previousEnd = groups.getOrNull(index - 1)?.last()?.endMs ?: 0L
        PitchDisplayPhrase(group.toList(), range, maxOf(previousEnd, group.first().startMs - 1000))
    }
}

fun pitchDisplayPhraseAt(phrases: List<PitchDisplayPhrase>, positionMs: Long): PitchDisplayPhrase? {
    if (phrases.isEmpty()) return null
    var low = 0
    var high = phrases.size
    while (low < high) {
        val middle = (low + high) ushr 1
        if (phrases[middle].switchMs <= positionMs) low = middle + 1 else high = middle
    }
    return phrases[(low - 1).coerceAtLeast(0)]
}

private fun paddedRange(low: Float, high: Float): Pair<Float, Float> {
    val center = (low + high) / 2f
    val span = (high - low + 4f).coerceAtLeast(12f)
    val bottom = (center - span / 2f).coerceIn(0f, (127f - span).coerceAtLeast(0f))
    return bottom to (bottom + span).coerceAtMost(127f)
}

fun pitchRange(notes: List<Float>): Pair<Float, Float> {
    val sorted = notes.filter { it.isFinite() && it in 0f..127f }.sorted()
    if (sorted.isEmpty()) return 52f to 68f
    return paddedRange(sorted.first(), sorted.last())
}

/** 按有声持续时间而非片段个数计算音域，短促倍频和低置信度帧不撑大显示。 */
fun referencePitchRange(notes: List<ReferenceNoteDto>): Pair<Float, Float> {
    val stable = notes.filter { it.confidence >= .85f && it.midiNote.isFinite() &&
        it.midiNote in 0f..127f && it.endMs - it.startMs >= 80 }.sortedBy { it.midiNote }
    if (stable.isEmpty()) return pitchRange(notes.filter { it.confidence >= .85f }.map { it.midiNote })
    val duration = stable.sumOf { it.endMs - it.startMs }
    fun percentile(fraction: Double): Float {
        var cumulative = 0L
        for (note in stable) {
            cumulative += note.endMs - note.startMs
            if (cumulative >= duration * fraction) return note.midiNote
        }
        return stable.last().midiNote
    }
    return paddedRange(percentile(.02), percentile(.98))
}

/** 无原唱参考时以稳定人声为中心；中间六个半音以内保持不动，防止逐帧缩放。 */
class PatientPitchViewport {
    private var center = 60f
    private var initialized = false
    fun update(history: List<PitchSample>): Pair<Float, Float> {
        val recent = history.takeLast(40).filter { it.frequencyHz != null &&
            it.frequencyHz.isFinite() && it.frequencyHz > 0f && it.confidence >= .85f }
        if (recent.size >= 8 && recent.last().recordingMs - recent.first().recordingMs >= 300) {
            val pitches = recent.map { pitchToMidi(requireNotNull(it.frequencyHz)) }.sorted()
            val median = round(pitches[pitches.size / 2]).coerceIn(8f, 119f)
            if (!initialized) { center = median; initialized = true }
            else if (kotlin.math.abs(median - center) > 3f) center += (median - center).coerceIn(-1f, 1f)
        }
        return center - 8f to center + 8f
    }
}

fun pitchY(midi: Float, range: Pair<Float, Float>, height: Float): Float =
    height * (1 - ((midi - range.first) / (range.second - range.first).coerceAtLeast(1f)).coerceIn(0f, 1f))
