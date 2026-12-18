package com.vocaease.patient.core.media

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong

enum class ReviewBackingState { UNAVAILABLE, LOADING, READY, FAILED }
enum class VoicePreset(val title: String) { ORIGINAL("原声"), CLEAR("清亮"), ROOM("小剧场") }

/** 参数仅属于当前回看页，绝不写入录制文件或上传元数据。正延时让伴奏更晚进入。 */
data class ReviewMix(
    val enabled: Boolean = true,
    val voice: Float = 1f,
    val backing: Float = .42f,
    val delayMs: Int = 0,
    val preset: VoicePreset = VoicePreset.ORIGINAL,
) {
    init {
        require(voice in 0f..1f && backing in 0f..1f && delayMs in -300..300)
    }
}

data class ReviewCue(val positionMs: Long, val speed: Float, val pitch: Float, val segment: Int)

/** 以录制媒体为主时钟。暂停、跨段和录制边界均不能跨越插值。 */
fun PlaybackMetadata.reviewCue(recordingMs: Long, offsetMs: Long, delayMs: Int): ReviewCue? {
    val time = recordingMs - delayMs
    if (time < anchors.first().recordingMs || time >= anchors.last().recordingMs) return null
    val found = anchors.binarySearchBy(time) { it.recordingMs }
    val index = if (found >= 0) found else -found - 2
    val start = anchors[index]
    if (!start.playing) return null
    val end = anchors[index + 1]
    val rate = if (end.segment == start.segment) {
        (end.songMs - start.songMs).toDouble() / (end.recordingMs - start.recordingMs)
    } else start.speed.toDouble()
    if (rate <= 0) return null
    val position = start.songMs + ((time - start.recordingMs) * rate).roundToLong() + offsetMs
    if (position < 0) return null
    return ReviewCue(position, start.speed, 2.0.pow(start.pitchSemitones / 12.0).toFloat(), start.segment)
}

/** 每声道独立状态。直接回听原件走逐字节旁路。 */
internal class VoiceFilter(sampleRate: Int) {
    private val highPass = exp(-2.0 * Math.PI * 78.0 / sampleRate).toFloat()
    private val release = exp(-1.0 / (.085 * sampleRate)).toFloat()
    private val early = FloatArray((sampleRate * .0297).roundToInt().coerceAtLeast(1))
    private val late = FloatArray((sampleRate * .0433).roundToInt().coerceAtLeast(1))
    private var earlyIndex = 0
    private var lateIndex = 0
    private var input = 0f
    private var output = 0f
    private var envelope = 0f
    private var damp = 0f

    fun reset() {
        input = 0f
        output = 0f
        envelope = 0f
        damp = 0f
        early.fill(0f)
        late.fill(0f)
    }

    fun process(sample: Short, preset: VoicePreset): Short {
        if (preset == VoicePreset.ORIGINAL) return sample
        val x = sample / 32768f
        output = highPass * (output + x - input)
        input = x
        envelope = maxOf(abs(output), envelope * release)
        var y = output * 1.18f / (1f + .85f * (envelope - .32f).coerceAtLeast(0f))
        if (preset == VoicePreset.ROOM) {
            val a = early[earlyIndex]
            val b = late[lateIndex]
            damp += .55f * (b - damp)
            early[earlyIndex] = y + .48f * damp
            late[lateIndex] = y + .41f * a
            if (++earlyIndex == early.size) earlyIndex = 0
            if (++lateIndex == late.size) lateIndex = 0
            y = y * .9f + .13f * a + .10f * b
        }
        return (y * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
    }
}
