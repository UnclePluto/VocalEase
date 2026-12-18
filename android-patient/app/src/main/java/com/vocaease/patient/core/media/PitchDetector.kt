package com.vocaease.patient.core.media

import kotlin.math.*

data class PitchSample(val recordingMs: Long, val frequencyHz: Float?, val confidence: Float)
fun pitchToMidi(frequencyHz: Float): Float = (69 + 12 * log2(frequencyHz / 440.0)).toFloat()

/** 单声部 YIN。降采样仅用于分析，编码仍收到完整原始 PCM。 */
class PitchDetector {
    private var scratch = DoubleArray(0)

    // 每次录制的检测协程独占一个实例，按实际长度复用分析窗。
    @Synchronized
    fun detect(pcm: ShortArray, sampleRate: Int, recordingMs: Long): PitchSample {
        require(sampleRate > 0)
        val step = max(1, sampleRate / 8000)
        val rate = sampleRate.toDouble() / step
        // 对称滤波后峰值至多为输入峰值乘以滤波器绝对增益。
        // 即使按最大增益估算仍达不到 RMS 门限时，才省略滤波。
        val quietLimit = when (step) {
            6 -> QUIET_48K
            5 -> QUIET_44K
            else -> 0
        }
        if (quietLimit > 0 && pcm.all { abs(it.toInt()) < quietLimit }) {
            return PitchSample(recordingMs, null, 0f)
        }
        val frame = analysisFrame(pcm, step)
        val maximum = min((rate / MIN_HZ).toInt(), frame.size / 2)
        if (maximum < 3) return PitchSample(recordingMs, null, 0f)
        val rms = sqrt(frame.sumOf { it * it } / frame.size)
        if (rms < MIN_RMS) return PitchSample(recordingMs, null, 0f)
        val minimum = max(2, (rate / MAX_HZ).toInt())
        val length = frame.size - maximum
        var cumulative = 0.0
        var left = 1.0
        var center = 1.0
        for (lag in 1..maximum) {
            val difference = squaredDifference(frame, length, lag)
            cumulative += difference
            val right = if (cumulative > 0) difference * lag / cumulative else 1.0
            // 先确认上一个滞后点是阈值下的首个谷底，再用左右邻点插值。
            // maximum 仅作最后一个候选点的右邻点。
            if (lag > minimum && center < YIN_THRESHOLD && (right >= center || lag == maximum)) {
                val denominator = left - 2 * center + right
                val refined = (lag - 1) + if (abs(denominator) > 1e-12) .5 * (left - right) / denominator else 0.0
                val hz = (rate / refined).toFloat()
                return if (hz in MIN_HZ..MAX_HZ) PitchSample(recordingMs, hz, (1 - center).toFloat()) else PitchSample(recordingMs, null, 0f)
            }
            left = center
            center = right
        }
        return PitchSample(recordingMs, null, 0f)
    }

    private fun squaredDifference(frame: DoubleArray, length: Int, lag: Int): Double {
        var difference = 0.0
        for (i in 0 until length) {
            val delta = frame[i] - frame[i + lag]
            difference += delta * delta
        }
        return difference
    }

    private fun analysisBuffer(size: Int): DoubleArray {
        if (scratch.size != size) scratch = DoubleArray(size)
        return scratch
    }

    // 仅对分析副本滤波。对称 FIR 只计算抽取点，首尾裁去同样长度，保留采样窗中心。
    private fun analysisFrame(pcm: ShortArray, step: Int): DoubleArray {
        if (step == 1) {
            val output = analysisBuffer(pcm.size)
            for (i in pcm.indices) output[i] = pcm[i] / 32768.0
            return output
        }
        val taps = when (step) {
            6 -> FILTER_48K
            5 -> FILTER_44K
            else -> lowPass(step)
        }
        if (pcm.size < taps.size) return analysisBuffer(0)
        val size = (pcm.size - taps.size) / step + 1
        val pad = (pcm.size - taps.size - (size - 1) * step) / 2
        val half = taps.size / 2
        val output = analysisBuffer(size)
        for (index in output.indices) {
            val left = pad + index * step
            var value = pcm[left + half] * taps[half]
            for (i in 0 until half) {
                value += (pcm[left + i] + pcm[left + taps.lastIndex - i]) * taps[i]
            }
            output[index] = value / 32768.0
        }
        return output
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
        private val QUIET_48K = (MIN_RMS * 32768 / FILTER_48K.sumOf { abs(it) }).toInt()
        private val QUIET_44K = (MIN_RMS * 32768 / FILTER_44K.sumOf { abs(it) }).toInt()
    }
}
