package com.vocaease.patient.core.media

import kotlin.math.*

data class PitchSample(val recordingMs: Long, val frequencyHz: Float?, val confidence: Float)
fun pitchToMidi(frequencyHz: Float): Float = (69 + 12 * log2(frequencyHz / 440.0)).toFloat()

/** 单声部 YIN。降采样仅用于分析，编码仍收到完整原始 PCM。 */
class PitchDetector {
    fun detect(pcm: ShortArray, sampleRate: Int, recordingMs: Long): PitchSample {
        require(sampleRate > 0)
        val step = max(1, sampleRate / 8000)
        val rate = sampleRate.toDouble() / step
        val frame = analysisFrame(pcm, step)
        val maximum = min((rate / MIN_HZ).toInt(), frame.size / 2)
        if (maximum < 3 || frame.isEmpty()) return PitchSample(recordingMs, null, 0f)
        val rms = sqrt(frame.sumOf { it * it } / frame.size)
        if (rms < MIN_RMS) return PitchSample(recordingMs, null, 0f)
        val normalized = DoubleArray(maximum + 1) { 1.0 }
        val length = frame.size - maximum
        var cumulative = 0.0
        for (lag in 1..maximum) {
            var difference = 0.0
            for (i in 0 until length) { val delta = frame[i] - frame[i + lag]; difference += delta * delta }
            cumulative += difference
            normalized[lag] = if (cumulative > 0) difference * lag / cumulative else 1.0
        }
        var lag = max(2, (rate / MAX_HZ).toInt())
        while (lag < maximum) {
            if (normalized[lag] < YIN_THRESHOLD) {
                while (lag + 1 < maximum && normalized[lag + 1] < normalized[lag]) lag++
                val left = normalized[lag - 1]; val center = normalized[lag]; val right = normalized[lag + 1]
                val denominator = left - 2 * center + right
                val refined = lag + if (abs(denominator) > 1e-12) .5 * (left - right) / denominator else 0.0
                val hz = (rate / refined).toFloat()
                return if (hz in MIN_HZ..MAX_HZ) PitchSample(recordingMs, hz, (1 - center).toFloat()) else PitchSample(recordingMs, null, 0f)
            }
            lag++
        }
        return PitchSample(recordingMs, null, 0f)
    }
    // 仅对分析副本滤波。对称 FIR 只计算抽取点，首尾裁去同样长度，保留采样窗中心。
    private fun analysisFrame(pcm: ShortArray, step: Int): DoubleArray {
        if (step == 1) return DoubleArray(pcm.size) { pcm[it] / 32768.0 }
        val taps = when (step) {
            6 -> FILTER_48K
            5 -> FILTER_44K
            else -> lowPass(step)
        }
        if (pcm.size < taps.size) return DoubleArray(0)
        val size = (pcm.size - taps.size) / step + 1
        val pad = (pcm.size - taps.size - (size - 1) * step) / 2
        val half = taps.size / 2
        return DoubleArray(size) { index ->
            val left = pad + index * step
            var value = pcm[left + half] * taps[half]
            for (i in 0 until half) {
                value += (pcm[left + i] + pcm[left + taps.lastIndex - i]) * taps[i]
            }
            value / 32768.0
        }
    }

    companion object {
        private fun lowPass(step: Int): DoubleArray {
            val radius = 5 * step
            val cutoff = .34 / step
            val kernel = DoubleArray(2 * radius + 1) { index ->
                val n = index - radius
                val sinc = if (n == 0) 2 * cutoff else sin(2 * PI * cutoff * n) / (PI * n)
                sinc * (.54 + .46 * cos(PI * n / radius))
            }
            val scale = kernel.sum()
            for (i in kernel.indices) kernel[i] /= scale
            return kernel
        }
        private val FILTER_48K = lowPass(6)
        private val FILTER_44K = lowPass(5)
        const val MIN_HZ = 65f
        const val MAX_HZ = 1000f
        const val MIN_RMS = .008
        const val YIN_THRESHOLD = .15
    }
}
