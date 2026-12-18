package com.vocaease.patient.core.media

import android.media.*
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*

data class PcmBlock(val samples: ShortArray, val sampleRate: Int, val firstSampleNanos: Long) {
    // YIN 使用整个采样窗，时间戳取窗中心。编码起点仍严格使用首个样本。
    fun centerMillisSince(originNanos: Long): Long =
        ((firstSampleNanos - originNanos + samples.size * 500_000_000L / sampleRate) / 1_000_000L).coerceAtLeast(0)
}
data class AudioCaptureResult(val sampleRate: Int, val captureStartNanos: Long, val durationMillis: Long)
interface PatientMicrophone {
    var onFailure: (Throwable) -> Unit get() = {}
        set(value) {}
    fun start(output: File, onPcm: (PcmBlock) -> Unit)
    fun pause() { error("采音暂停未实现") }
    fun resume() { error("采音恢复未实现") }
    suspend fun stop(): AudioCaptureResult
    fun release()
}

/** 唯一 AudioRecord 所有者；在 IO 线程同步编码，不丢弃编码 PCM。 */
class MicrophonePcmCapture : PatientMicrophone {
    override var onFailure: (Throwable) -> Unit = {}
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val stopping = AtomicBoolean()
    private var recorder: AudioRecord? = null
    private var result = CompletableDeferred<AudioCaptureResult>()
    private var worker: Job? = null
    private val recordingGate = PcmRecordingGate()
    override fun pause() = recordingGate.pause()
    override fun resume() = recordingGate.resume()
    override fun start(output: File, onPcm: (PcmBlock) -> Unit) {
        check(worker == null)
        worker = scope.launch {
            var encoder: PatientAudioEncoder? = null
            try {
                val audio = createRecorder(); recorder = audio
                val rate = audio.sampleRate
                val activeEncoder = PatientAudioEncoder(output, rate)
                encoder = activeEncoder
                val buffer = ShortArray((rate * .046).toInt())
                audio.startRecording()
                val startEstimate = System.nanoTime()
                var origin: Long? = null
                val stamp = AudioTimestamp()
                while (!stopping.get()) {
                    val count = audio.read(buffer, 0, buffer.size, AudioRecord.READ_BLOCKING)
                    if (stopping.get()) break
                    check(count > 0) { "麦克风读取失败" }
                    if (origin == null) {
                        origin = if (audio.getTimestamp(stamp, AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS) stamp.nanoTime - stamp.framePosition * 1_000_000_000L / rate else startEstimate
                    }
                    recordingGate.encode(count) { frames ->
                        // 先交给可丢弃旧帧的检测通道，不让 AAC 输出等待进入本帧提示延迟。
                        onPcm(PcmBlock(buffer.copyOf(count), rate, origin!! + frames * 1_000_000_000L / rate))
                        activeEncoder.write(buffer, count, frames * 1_000_000L / rate)
                    }
                }
                val frames = recordingGate.frameCount
                encoder.finish(frames * 1_000_000L / rate)
                result.complete(AudioCaptureResult(rate, origin ?: startEstimate, frames * 1000 / rate))
            } catch (error: Throwable) {
                result.completeExceptionally(error); onFailure(error); output.delete()
            } finally {
                runCatching { recorder?.stop() };recorder?.release();recorder=null
                encoder?.release()
            }
        }
    }
    override suspend fun stop(): AudioCaptureResult {
        stopping.set(true)
        runCatching { recorder?.stop() }
        return withTimeout(10_000) { result.await() }
    }
    override fun release() {
        stopping.set(true);runCatching { recorder?.stop() };scope.cancel()
    }
    private fun createRecorder(): AudioRecord {
        for (rate in intArrayOf(48000,44100)) {
            val minimum = AudioRecord.getMinBufferSize(rate,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT)
            if (minimum <= 0) continue
            val record = try { AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build())
                .setBufferSizeInBytes(maxOf(minimum * 2,rate / 5)).build()
            } catch (denied: SecurityException) {
                throw IllegalStateException("麦克风权限已撤销", denied)
            } catch (_: IllegalArgumentException) { continue }
            if (record.state == AudioRecord.STATE_INITIALIZED) return record
            record.release()
        }
        error("麦克风不支持所需采样率")
    }
}

/** 暂停期间继续排空系统采音缓冲，但不编码、不发出音高样本；恢复接在同一有效时间轴上。 */
internal class PcmRecordingGate {
    private var paused = false
    private var frames = 0L
    val frameCount: Long @Synchronized get() = frames
    @Synchronized fun pause() { paused = true }
    @Synchronized fun resume() { paused = false }
    fun encode(count: Int, write: (Long) -> Unit): Boolean {
        // 采集只有一个写线程。锁内只确认这一块归属，暂停无需等待音频编码或磁盘写入。
        val firstFrame = synchronized(this) {
            if (paused) return false
            frames.also { frames += count }
        }
        write(firstFrame)
        return true
    }
}
