package com.vocaease.patient.feature.training

import com.vocaease.patient.core.media.PlaybackAnchor
import com.vocaease.patient.core.media.PlaybackTuning
import com.vocaease.patient.core.media.songTimeAt
import com.vocaease.patient.core.media.PitchSample
import com.vocaease.patient.core.media.pitchToMidi
import com.vocaease.patient.core.network.dto.ReferenceNoteDto
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.round
import kotlin.math.roundToInt

private const val MIN_CONFIDENCE = .85f
private const val NOTE_HOLD_MS = 80L
private const val VOICED_GAP_MS = 60L
private const val MEDIAN_RADIUS_MS = 60L
private const val ENTER_TOLERANCE = .75f
private const val EXIT_TOLERANCE = .9f
private const val MAX_SAMPLE_GAP_MS = 120L
internal const val MAX_SAMPLE_AGE_MS = 150L

/** 展示层音符：时长加权中位数去抖、整数半音量化、持续换音确认。保留原始参考数据。 */
fun buildKaraokeGuide(raw: List<ReferenceNoteDto>): List<ReferenceNoteDto> {
    val voiced = raw.filter { it.startMs >= 0 && it.endMs > it.startMs &&
        it.midiNote.isFinite() && it.midiNote in 0f..127f &&
        it.confidence.isFinite() && it.confidence >= MIN_CONFIDENCE }
    val result = mutableListOf<ReferenceNoteDto>()
    var runStart = 0
    while (runStart < voiced.size) {
        var runEnd = runStart + 1
        while (runEnd < voiced.size && voiced[runEnd].startMs - voiced[runEnd - 1].endMs <= VOICED_GAP_MS) runEnd++
        val run = voiced.subList(runStart, runEnd)
        var start = run.first().startMs
        var end = start
        var pitch = round(run.first().midiNote)
        var confidence = run.first().confidence
        var pendingPitch: Float? = null
        var pendingStart = 0L
        var pendingDuration = 0L
        for (note in run) {
            val center = note.startMs + (note.endMs - note.startMs) / 2
            val low = center - MEDIAN_RADIUS_MS
            val high = center + MEDIAN_RADIUS_MS
            // 区段不重叠，以二分查找限制到120ms邻域，避免逐音符扫描整首歌。
            var left = 0
            var right = run.size
            while (left < right) {
                val middle = (left + right) / 2
                if (run[middle].endMs <= low) left = middle + 1 else right = middle
            }
            val neighbors = mutableListOf<Pair<Float, Long>>()
            var index = left
            while (index < run.size && run[index].startMs < high) {
                val other = run[index++]
                val overlap = min(other.endMs, high) - maxOf(other.startMs, low)
                if (overlap > 0) neighbors += other.midiNote to overlap
            }
            val sorted = neighbors.sortedBy { it.first }
            val half = sorted.sumOf { it.second } / 2.0
            var duration = 0L
            val median = sorted.firstOrNull { duration += it.second; duration >= half }?.first ?: note.midiNote
            val nextPitch = if (abs(median - pitch) <= .65f) pitch else round(median)
            confidence = min(confidence, note.confidence)
            if (nextPitch == pitch) {
                pendingPitch = null
                pendingDuration = 0
            } else {
                if (pendingPitch != nextPitch) {
                    pendingPitch = nextPitch
                    pendingStart = note.startMs
                    pendingDuration = 0
                }
                pendingDuration += note.endMs - note.startMs
                if (pendingDuration >= NOTE_HOLD_MS) {
                    if (pendingStart - start >= NOTE_HOLD_MS) result += ReferenceNoteDto(start, pendingStart, pitch, confidence)
                    start = pendingStart
                    pitch = nextPitch
                    pendingPitch = null
                    pendingDuration = 0
                }
            }
            end = note.endMs
        }
        if (end - start >= NOTE_HOLD_MS) result += ReferenceNoteDto(start, end, pitch, confidence)
        runStart = runEnd
    }
    return result
}

data class KaraokeMatchSpan(val startMs: Long, val endMs: Long, val pitchSemitones: Int = 0)
data class KaraokeFeedback(val isMatching: Boolean, val matchedSpans: List<KaraokeMatchSpan>)

internal fun firstNoteEndingAfter(notes: List<ReferenceNoteDto>, time: Long): Int {
    var left = 0
    var right = notes.size
    while (left < right) {
        val middle = (left + right) / 2
        if (notes[middle].endMs <= time) left = middle + 1 else right = middle
    }
    return left
}

private fun targetAt(notes: List<ReferenceNoteDto>, time: Long): ReferenceNoteDto? =
    notes.getOrNull(firstNoteEndingAfter(notes, time))?.takeIf { time >= it.startMs && time < it.endMs }

internal fun anchorAtOrBefore(anchors: List<PlaybackAnchor>, recordingMs: Long): PlaybackAnchor? {
    var left = 0
    var right = anchors.size
    while (left < right) {
        val middle = (left + right) ushr 1
        if (anchors[middle].recordingMs <= recordingMs) left = middle + 1 else right = middle
    }
    return anchors.getOrNull(left - 1)
}

fun midiNoteName(midi: Float): String {
    val note = midi.roundToInt().coerceIn(0, 127)
    val names = listOf("C", "C♯", "D", "D♯", "E", "F", "F♯", "G", "G♯", "A", "A♯", "B")
    return "${names[note % 12]}${note / 12 - 1}"
}

data class SingingPitchCue(
    val target: ReferenceNoteDto?,
    val detectedMidi: Float?,
    val cents: Int?,
    val label: String,
)

/** 连续两帧稳定人声才显示提示；不把孤立噪声、静音或旧样本画成跑调。 */
fun singingPitchCue(
    notes: List<ReferenceNoteDto>,
    history: List<PitchSample>,
    current: PitchSample,
    recordingMs: Long,
    songMs: Long,
    playing: Boolean,
    matching: Boolean,
    sampleSongMs: Long? = songMs - (recordingMs - current.recordingMs).coerceAtLeast(0),
): SingingPitchCue {
    val target = targetAt(notes, songMs)
    if (!playing) return SingingPitchCue(target, null, null, "已暂停")
    if (target == null && notes.isNotEmpty()) return SingingPitchCue(null, null, null, "间奏 / 休止")
    fun valid(sample: PitchSample): Boolean = sample.frequencyHz?.let { it.isFinite() && it > 0 } == true &&
        sample.confidence.isFinite() && sample.confidence >= MIN_CONFIDENCE
    // 横条与目标标签跟随当前播放位置；上一音的样本只能点亮历史区间，不能给下一音报偏高低。
    val sampledTarget = sampleSongMs?.let { targetAt(notes, it) }
    if (sampledTarget != target) return SingingPitchCue(target, null, null, "等待稳定人声")
    val previous = history.getOrNull(history.lastIndex - 1)
    val stable = history.lastOrNull() == current && recordingMs - current.recordingMs in 0..MAX_SAMPLE_AGE_MS &&
        previous != null && valid(previous) && valid(current) &&
        current.recordingMs - previous.recordingMs in 20..MAX_SAMPLE_GAP_MS &&
        abs(pitchToMidi(requireNotNull(current.frequencyHz)) - pitchToMidi(requireNotNull(previous.frequencyHz))) <= 1.2f
    if (!stable) return SingingPitchCue(target, null, null, "等待稳定人声")
    val midi = pitchToMidi(requireNotNull(current.frequencyHz))
    if (target == null) return SingingPitchCue(null, midi, null, "当前 ${midiNoteName(midi)}")
    val cents = ((midi - requireNotNull(sampledTarget).midiNote) * 100).roundToInt()
    val label = when {
        matching -> "音准合适"
        abs(cents) <= (ENTER_TOLERANCE * 100).roundToInt() -> "保持这个音"
        cents < 0 -> "偏低，稍升一点"
        else -> "偏高，稍降一点"
    }
    return SingingPitchCue(target, midi, cents, label)
}

/** 仅记录真实同音域命中；播放经过、错音、静音、低置信度及切换停顿均不点亮。 */
fun karaokeFeedback(
    notes: List<ReferenceNoteDto>,
    history: List<PitchSample>,
    anchors: List<PlaybackAnchor>,
    currentSample: PitchSample,
    recordingMs: Long,
    songMs: Long,
    playing: Boolean,
    tuning: PlaybackTuning = PlaybackTuning(),
): KaraokeFeedback {
    val spans = mutableListOf<KaraokeMatchSpan>()
    var runRecordingStart: Long? = null
    var runSongStart = 0L
    var previousRecording = -1L
    var previousSong = -1L
    var previousAnchor: PlaybackAnchor? = null
    var stable = false
    for (sample in history) {
        val anchor = anchorAtOrBefore(anchors, sample.recordingMs)
        val time = anchor?.songTimeAt(sample.recordingMs)
        val target = time?.let { targetAt(notes, it) }
        val hz = sample.frequencyHz
        val valid = anchor?.playing == true && hz != null && hz.isFinite() && hz > 0 &&
            sample.confidence.isFinite() && sample.confidence >= MIN_CONFIDENCE && target != null
        val contiguous = sample.recordingMs > previousRecording && sample.recordingMs - previousRecording <= MAX_SAMPLE_GAP_MS &&
            anchor != null && anchor.segment == previousAnchor?.segment && anchor.track == previousAnchor.track &&
            anchor.pitchSemitones == previousAnchor.pitchSemitones && anchor.speed == previousAnchor.speed &&
            time != null && time > previousSong && time - previousSong <= MAX_SAMPLE_GAP_MS * anchor.speed + 50
        if (!contiguous) { runRecordingStart = null; stable = false }
        val matches = valid && abs(pitchToMidi(requireNotNull(hz)) - (requireNotNull(target).midiNote + requireNotNull(anchor).pitchSemitones)) <=
            if (stable) EXIT_TOLERANCE else ENTER_TOLERANCE
        if (matches) {
            if (runRecordingStart == null) { runRecordingStart = sample.recordingMs; runSongStart = requireNotNull(time) }
            stable = sample.recordingMs - requireNotNull(runRecordingStart) >= NOTE_HOLD_MS
            if (stable) {
                val span = KaraokeMatchSpan(runSongStart, requireNotNull(time), requireNotNull(anchor).pitchSemitones)
                if (spans.lastOrNull()?.let { it.startMs == span.startMs && it.pitchSemitones == span.pitchSemitones } == true) spans[spans.lastIndex] = span else spans += span
            }
        } else { runRecordingStart = null; stable = false }
        previousRecording = sample.recordingMs
        previousSong = time ?: -1L
        previousAnchor = anchor
    }
    val age = recordingMs - currentSample.recordingMs
    val sampledTarget = targetAt(notes, previousSong)
    val matchesNow = playing && stable && previousAnchor?.pitchSemitones == tuning.semitones &&
        previousAnchor.speed == tuning.speed && history.lastOrNull() == currentSample && age in 0..MAX_SAMPLE_AGE_MS &&
        sampledTarget != null && sampledTarget == targetAt(notes, songMs)
    return KaraokeFeedback(matchesNow, spans)
}
