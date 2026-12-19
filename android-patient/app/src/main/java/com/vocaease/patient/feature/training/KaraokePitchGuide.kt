package com.vocaease.patient.feature.training

import com.vocaease.patient.core.media.PlaybackAnchor
import com.vocaease.patient.core.media.PlaybackTuning
import com.vocaease.patient.core.media.songTimeAt
import com.vocaease.patient.core.media.PitchSample
import com.vocaease.patient.core.media.pitchToMidi
import com.vocaease.patient.core.network.dto.ReferenceNoteDto
import kotlin.math.abs
import kotlin.math.roundToInt

private const val MIN_CONFIDENCE = .85f
private const val MAX_LEGATO_GAP_MS = 110L
private const val MIN_PHRASE_VOICE_MS = 120L
private const val CHANGE_COST = 295f
private const val MAX_PITCH_COST = 2.9f

// 仅用于实时跟唱，保留原始参考谱与原始人声供分析使用。
// 麦克风每帧约 46ms。连续两帧即可跟上，已稳定的歌声允许轻微颤音。
private const val MATCH_HOLD_MS = 40L
private const val STEADY_MS = 380L
private const val DIRECTION_HOLD_MS = 180L
private const val ENTER_TOLERANCE = 1.3f
private const val EXIT_TOLERANCE = 1.6f
private const val STABLE_STEP = 1.2f
// 合并掉的倍频跳点不能让相差一个八度的人声进入容差范围。
private const val MAX_RAW_DISTANCE = 12f - EXIT_TOLERANCE
private const val CLOSE_CENTS = 220
private const val MAX_SAMPLE_GAP_MS = 120L
internal const val MAX_SAMPLE_AGE_MS = 150L

// 整曲仅有零星检测结果时，不推断其余时间是休止。时长未知或短练习照常显示。
internal fun sparseGuide(guide: List<ReferenceNoteDto>, durationMs: Long): Boolean {
    if (guide.isEmpty() || durationMs < 30_000) return false
    val coverage = guide.sumOf { it.endMs - it.startMs }
    return coverage < 3_000 && coverage < durationMs / 100
}

private class GuideStep(val last: Int, val pitch: Int, val previous: GuideStep?)

private fun ReferenceNoteDto.isVoicedReference() =
    startMs >= 0 && endMs > startMs && midiNote in 0f..127f && confidence in MIN_CONFIDENCE..1f

/**
 * 在每个连续发声段内，找总偏差最小的一组水平线。偏差按实际有声时长加权，
 * 每次换音代价相当于偏一个半音约 0.3 秒。短暂抖动合并，持续上行会累积到足以换音。
 * 单帧代价封顶，避免短促的倍频识别错误把目标突然拉高一个八度。
 */
fun buildKaraokeGuide(raw: List<ReferenceNoteDto>): List<ReferenceNoteDto> {
    val voiced = raw.filter { it.isVoicedReference() }
    val result = mutableListOf<ReferenceNoteDto>()
    val costs = FloatArray(128)
    val prefixes = arrayOfNulls<GuideStep>(128)
    var start = 0
    while (start < voiced.size) {
        var end = start
        var duration = 0L
        var low = 127
        var high = 0
        while (end < voiced.size && (end == start ||
                voiced[end].startMs - voiced[end - 1].endMs <= MAX_LEGATO_GAP_MS)) {
            val note = voiced[end++]
            duration += note.endMs - note.startMs
            val pitch = note.midiNote.roundToInt()
            low = minOf(low, pitch)
            high = maxOf(high, pitch)
        }
        if (duration >= MIN_PHRASE_VOICE_MS) {
            costs.fill(0f, low, high + 1)
            prefixes.fill(null, low, high + 1)
            var best: GuideStep? = null
            var bestCost = 0f
            for (i in start until end) {
                val note = voiced[i]
                val weight = (note.endMs - note.startMs).toFloat()
                // 换音时所有新音高都复用上一步的最优路径，无需枚举所有音高对。
                val change = bestCost + CHANGE_COST
                var winner = low
                for (pitch in low..high) {
                    if (costs[pitch] > change) {
                        prefixes[pitch] = best
                        costs[pitch] = change
                    }
                    costs[pitch] += weight * abs(note.midiNote - pitch).coerceAtMost(MAX_PITCH_COST)
                    if (costs[pitch] < costs[winner]) winner = pitch
                }
                bestCost = costs[winner]
                best = GuideStep(i, winner, prefixes[winner])
            }
            val first = result.size
            while (best != null) {
                val from = best.previous?.let { it.last + 1 } ?: start
                var confidence = voiced[from].confidence
                for (i in from + 1..best.last) confidence = minOf(confidence, voiced[i].confidence)
                result += ReferenceNoteDto(voiced[from].startMs, voiced[best.last].endMs,
                    best.pitch.toFloat(), confidence)
                best = best.previous
            }
            result.subList(first, result.size).reverse()
        }
        start = end
    }
    return result
}

data class KaraokeMatchSpan(val startMs: Long, val endMs: Long, val pitchSemitones: Int = 0)
data class KaraokeFeedback(
    val isMatching: Boolean,
    val matchedSpans: List<KaraokeMatchSpan>,
    val matchedDurationMs: Long = 0,
)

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

/** 只补充采样当时的可信原音。休止、低置信度和疑似倍频误检都回退到横条。 */
private fun referenceMidiAt(
    shiftedGuideMidi: Float,
    rawNotes: List<ReferenceNoteDto>,
    songMs: Long,
    semitones: Int,
): Float {
    val raw = targetAt(rawNotes, songMs) ?: return shiftedGuideMidi
    if (!raw.isVoicedReference()) return shiftedGuideMidi
    val shiftedRawMidi = raw.midiNote + semitones
    return if (abs(shiftedRawMidi - shiftedGuideMidi) < MAX_RAW_DISTANCE) shiftedRawMidi else shiftedGuideMidi
}

/** 横条和当时的原音都可唱。只取更近的偏差，不把两者之间的整段音域都算对。 */
private fun pitchOffset(sungMidi: Float, guideMidi: Float, referenceMidi: Float): Float {
    val guideOffset = sungMidi - guideMidi
    val rawOffset = sungMidi - referenceMidi
    return if (abs(rawOffset) < abs(guideOffset)) rawOffset else guideOffset
}

internal fun anchorAtOrBefore(anchors: List<PlaybackAnchor>, recordingMs: Long): PlaybackAnchor? {
    var left = 0
    var right = anchors.size
    while (left < right) {
        val middle = (left + right) ushr 1
        if (anchors[middle].recordingMs <= recordingMs) left = middle + 1 else right = middle
    }
    return anchors.getOrNull(left - 1)
}

private val NOTE_NAMES = listOf("C", "C♯", "D", "D♯", "E", "F", "F♯", "G", "G♯", "A", "A♯", "B")

fun midiNoteName(midi: Float): String {
    val note = midi.roundToInt().coerceIn(0, 127)
    return "${NOTE_NAMES[note % 12]}${note / 12 - 1}"
}

data class SingingPitchCue(
    val target: ReferenceNoteDto?,
    val detectedMidi: Float?,
    val cents: Int?,
    val label: String,
    val close: Boolean = false,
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
    matchedDurationMs: Long = 0,
    speed: Float = 1f,
    segmentStartMs: Long = 0,
    rawNotes: List<ReferenceNoteDto> = emptyList(),
    anchors: List<PlaybackAnchor> = emptyList(),
): SingingPitchCue {
    val target = targetAt(notes, songMs)
    if (!playing) return SingingPitchCue(target, null, null, "已暂停")
    if (target == null && notes.isNotEmpty()) {
        val next = notes.getOrNull(firstNoteEndingAfter(notes, songMs))
        val label = if (next != null && next.startMs - songMs <= 250) "跟着亮线唱" else "间奏 / 休止"
        return SingingPitchCue(null, null, null, label)
    }
    fun valid(sample: PitchSample): Boolean = sample.frequencyHz?.let { it.isFinite() && it > 0 } == true &&
        sample.confidence.isFinite() && sample.confidence >= MIN_CONFIDENCE
    // 横条与目标标签跟随当前播放位置；上一音的样本只能点亮历史区间，不能给下一音报偏高低。
    val sampledTarget = sampleSongMs?.let { targetAt(notes, it) }
    if (sampledTarget != target) return SingingPitchCue(target, null, null, "跟着亮线唱")
    val previous = history.getOrNull(history.lastIndex - 1)
    if (history.lastOrNull() != current || recordingMs - current.recordingMs !in 0..MAX_SAMPLE_AGE_MS ||
        previous == null || previous.recordingMs < segmentStartMs || !valid(previous) || !valid(current) ||
        current.recordingMs - previous.recordingMs !in 20..MAX_SAMPLE_GAP_MS
    ) return SingingPitchCue(target, null, null, "跟着亮线唱")
    val midi = pitchToMidi(requireNotNull(current.frequencyHz))
    val previousMidi = pitchToMidi(requireNotNull(previous.frequencyHz))
    val steadyVoice = abs(midi - previousMidi) <= STABLE_STEP
    if (target == null) return if (steadyVoice) SingingPitchCue(null, midi, null, "当前 ${midiNoteName(midi)}")
        else SingingPitchCue(null, null, null, "跟着亮线唱")
    val sampleTime = requireNotNull(sampleSongMs)
    val shift = anchorAtOrBefore(anchors, current.recordingMs)?.pitchSemitones ?: 0
    fun songTime(sample: PitchSample) = anchorAtOrBefore(anchors, sample.recordingMs)?.songTimeAt(sample.recordingMs)
        ?: sampleTime - ((current.recordingMs - sample.recordingMs) * speed.toDouble()).toLong()
    fun referenceAt(time: Long) = referenceMidiAt(target.midiNote, rawNotes, time, shift)
    val reference = referenceAt(sampleTime)
    // 人声跳变时，只放行与同一横条内原谱转音一致的变化。平音上的大幅抖动仍需等待稳定。
    if (!steadyVoice) {
        val priorTime = songTime(previous)
        if (!matching || priorTime !in target.startMs until target.endMs ||
            abs((midi - reference) - (previousMidi - referenceAt(priorTime))) > STABLE_STEP
        ) return SingingPitchCue(target, null, null, "跟着亮线唱")
    }
    val cents = (pitchOffset(midi, target.midiNote, reference) * 100).roundToInt()
    val close = abs(cents) <= CLOSE_CENTS
    // 只有持续高于或低于两个目标时才给方向。唱在二者之间时不引导用户远离横条。
    fun sameDirection(sung: Float, original: Float) = if (cents < 0)
        sung < minOf(target.midiNote, original) - ENTER_TOLERANCE
    else sung > maxOf(target.midiNote, original) + ENTER_TOLERANCE
    fun sustainedOffset(): Boolean {
        if (!sameDirection(midi, reference) || sampleTime - target.startMs < DIRECTION_HOLD_MS * speed) return false
        var lastMs = current.recordingMs
        for (i in history.lastIndex - 1 downTo 0) {
            val sample = history[i]
            if (sample.recordingMs < segmentStartMs || lastMs - sample.recordingMs !in 1..MAX_SAMPLE_GAP_MS ||
                !valid(sample)) return false
            val time = songTime(sample)
            if (time < target.startMs || time >= target.endMs) return false
            if (!sameDirection(pitchToMidi(requireNotNull(sample.frequencyHz)), referenceAt(time))) return false
            if (current.recordingMs - sample.recordingMs >= DIRECTION_HOLD_MS) return true
            lastMs = sample.recordingMs
        }
        return false
    }
    val label = when {
        matching && matchedDurationMs >= STEADY_MS -> "唱得很稳"
        matching -> "跟上了"
        abs(cents) <= (ENTER_TOLERANCE * 100).roundToInt() -> "保持这个音"
        !sustainedOffset() -> if (close) "很接近了" else "跟着亮线唱"
        cents < 0 -> if (close) "很接近了，再唱高一点" else "试着唱高一点"
        else -> if (close) "很接近了，再唱低一点" else "试着唱低一点"
    }
    return SingingPitchCue(target, midi, cents, label, close && !matching)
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
    rawNotes: List<ReferenceNoteDto> = emptyList(),
): KaraokeFeedback {
    if (notes.isEmpty() || anchors.isEmpty() || history.isEmpty()) return KaraokeFeedback(false, emptyList())
    val spans = mutableListOf<KaraokeMatchSpan>()
    var runRecordingStart = -1L
    var runSongStart = 0L
    var previousRecording = -1L
    var previousSong = -1L
    var previousAnchor: PlaybackAnchor? = null
    var previousTarget: ReferenceNoteDto? = null
    var stable = false
    // 连续命中只在结束时生成一个区间。静音立即断开连续性，已唱准的区间保留。
    fun finishRun() {
        if (stable) {
            val shift = requireNotNull(previousAnchor).pitchSemitones
            val span = KaraokeMatchSpan(runSongStart, previousSong, shift)
            val prior = spans.lastOrNull()
            if (prior?.startMs == runSongStart && prior.pitchSemitones == shift) spans[spans.lastIndex] = span
            else spans.add(span)
        }
        runRecordingStart = -1L
        stable = false
    }

    for (sample in history) {
        val hz = sample.frequencyHz
        if (hz == null || !hz.isFinite() || hz <= 0 || !sample.confidence.isFinite() || sample.confidence < MIN_CONFIDENCE) {
            if (runRecordingStart >= 0) finishRun()
            continue
        }
        val anchor = anchorAtOrBefore(anchors, sample.recordingMs)
        if (anchor == null || !anchor.playing) {
            if (runRecordingStart >= 0) finishRun()
            continue
        }
        val time = anchor.songTimeAt(sample.recordingMs)
        val target = targetAt(notes, time)
        if (runRecordingStart >= 0) {
            val prior = requireNotNull(previousAnchor)
            val contiguous = sample.recordingMs - previousRecording in 1..MAX_SAMPLE_GAP_MS &&
                anchor.segment == prior.segment && anchor.track == prior.track &&
                anchor.pitchSemitones == prior.pitchSemitones && anchor.speed == prior.speed &&
                time > previousSong && time - previousSong <= MAX_SAMPLE_GAP_MS * anchor.speed + 50
            if (!contiguous) finishRun()
        }
        if (target == null || !target.midiNote.isFinite()) {
            if (runRecordingStart >= 0) finishRun()
            continue
        }
        val tolerance = if (stable && target === previousTarget) EXIT_TOLERANCE else ENTER_TOLERANCE
        val guideMidi = target.midiNote + anchor.pitchSemitones
        val reference = referenceMidiAt(guideMidi, rawNotes, time, anchor.pitchSemitones)
        if (abs(pitchOffset(pitchToMidi(hz), guideMidi, reference)) > tolerance) {
            if (runRecordingStart >= 0) finishRun()
            continue
        }
        if (runRecordingStart < 0) {
            runRecordingStart = sample.recordingMs
            runSongStart = time
        }
        stable = sample.recordingMs - runRecordingStart >= MATCH_HOLD_MS
        previousRecording = sample.recordingMs
        previousSong = time
        previousAnchor = anchor
        previousTarget = target
    }
    val matchingTail = stable
    val duration = if (stable) previousRecording - runRecordingStart else 0L
    finishRun()
    val age = recordingMs - currentSample.recordingMs
    val matchesNow = playing && matchingTail && previousAnchor?.pitchSemitones == tuning.semitones &&
        previousAnchor.speed == tuning.speed && history.lastOrNull() == currentSample && age in 0..MAX_SAMPLE_AGE_MS &&
        previousTarget != null && previousTarget === targetAt(notes, songMs)
    return KaraokeFeedback(matchesNow, spans, if (matchesNow) duration else 0L)
}
