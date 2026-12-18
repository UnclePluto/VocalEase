package com.vocaease.patient.core.media

import kotlin.math.pow
import java.util.Locale

/** 速度独立于音高；歌曲时间始终使用原始音轨坐标。 */
data class PlaybackTuning(val semitones: Int = 0, val speed: Float = 1f) {
    init {
        require(semitones in -6..6)
        require(speed.isFinite() && speed in .5f..2f)
    }
    val pitchFactor: Float get() = 2.0.pow(semitones / 12.0).toFloat()
    val pitchLabel: String get() = when {
        semitones == 0 -> "原调"
        semitones > 0 -> "+$semitones 半音"
        else -> "$semitones 半音"
    }
    val speedLabel: String get() = String.format(Locale.ROOT, "%.1f×", speed)
}

fun PlaybackAnchor.songTimeAt(recordingTimeMs: Long): Long =
    songMs + if (playing) ((recordingTimeMs - recordingMs) * speed.toDouble()).toLong() else 0
