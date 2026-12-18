package com.vocaease.patient.feature.history

import com.vocaease.patient.core.network.dto.AnalysisTaskStatus
import com.vocaease.patient.core.network.dto.AnalysisTaskType
import com.vocaease.patient.core.network.dto.MusicPhraseDto
import com.vocaease.patient.core.network.dto.SessionStatus
import com.vocaease.patient.core.network.dto.SingingAnalysisResult
import com.vocaease.patient.core.network.dto.SingingSession
import kotlin.math.roundToInt

enum class ResultContentState {
    UNSUBMITTED,
    PROCESSING,
    FAILED,
    COMPLETED,
    RESULT_SYNCING,
    CANCELLED,
    UNKNOWN,
}

data class PitchPoint(
    val timeMillis: Long,
    val pitchHz: Float,
)

data class ResultUiModel(
    val sessionId: String,
    val songTitle: String,
    val artist: String,
    val durationSeconds: Int?,
    val contentState: ResultContentState,
    val overallScore: String?,
    val mockLabel: String?,
    val componentScores: List<String>,
    val pitchPoints: List<PitchPoint>,
    val pitchMessage: String?,
    val safeFailureSummary: String?,
    val canRetry: Boolean,
    val analysisGeneration: Int,
    val phrases: List<MusicPhraseDto> = emptyList(),
)

internal data class CurrentGenerationFailure(
    val maxAttempt: Int,
    val errorSummary: String?,
)

internal fun currentGenerationFailure(
    results: List<SingingAnalysisResult>,
    generation: Int,
): CurrentGenerationFailure {
    val selected = results.asSequence()
        .filter { it.generation == generation && it.status == AnalysisTaskStatus.FAILED }
        .maxWithOrNull(compareBy<SingingAnalysisResult> { it.attempt }.thenBy { it.id })
    return CurrentGenerationFailure(selected?.attempt?.coerceAtLeast(0) ?: 0, selected?.errorSummary)
}

object ResultMapper {
    const val MAX_PITCH_SAMPLES: Int = 10_000
    const val MAX_ANALYSIS_ATTEMPTS: Int = 3
    private const val NO_COMPONENT_SCORE = "暂无单项评分"
    private const val NO_PITCH = "暂无音准曲线"

    fun mockLabel(isMock: Boolean?): String? = if (isMock == true) "演示结果" else null

    fun overallScore(raw: Double?): String? = raw
        ?.takeIf { it.isFinite() && it in 0.0..100.0 }
        ?.roundToInt()
        ?.toString()

    fun map(session: SingingSession): ResultUiModel {
        val failure = currentGenerationFailure(session.analysisResults, session.analysisGeneration)
        val metricResult = session.analysisResults
            .asSequence()
            .filter {
                it.taskType == AnalysisTaskType.SINGING_AUDIO_METRICS &&
                    it.generation == session.analysisGeneration
            }
            .maxWithOrNull(compareBy<SingingAnalysisResult> { it.generation }.thenBy { it.id })
        val feedback = session.musicFeedback?.takeIf { it.isRecordedFeedback() }
        val state = when (session.status) {
            SessionStatus.CREATED, SessionStatus.AWAITING_UPLOAD -> ResultContentState.UNSUBMITTED
            SessionStatus.UPLOADED, SessionStatus.PROCESSING -> ResultContentState.PROCESSING
            SessionStatus.FAILED -> ResultContentState.FAILED
            SessionStatus.CANCELLED -> ResultContentState.CANCELLED
            SessionStatus.COMPLETED -> if (
                metricResult?.status == AnalysisTaskStatus.SUCCEEDED || feedback != null
            ) ResultContentState.COMPLETED else ResultContentState.RESULT_SYNCING
            else -> ResultContentState.UNKNOWN
        }
        val completed = state == ResultContentState.COMPLETED
        val mock = session.isMock || metricResult?.isMock == true
        val realMetrics = completed && !mock && metricResult?.status == AnalysisTaskStatus.SUCCEEDED
        val pitch = if (realMetrics) metricResult.validPitch() else emptyList()
        return ResultUiModel(
            sessionId = session.id.toString(),
            songTitle = session.song.title,
            artist = session.song.artist,
            durationSeconds = session.durationSeconds?.takeIf { it >= 0 },
            contentState = state,
            overallScore = if (realMetrics) overallScore(session.score?.toDouble()) else null,
            mockLabel = if (completed) mockLabel(mock) else null,
            phrases = if (completed) feedback?.phrases.orEmpty() else emptyList(),
            componentScores = List(3) { NO_COMPONENT_SCORE },
            pitchPoints = pitch,
            pitchMessage = if (state == ResultContentState.COMPLETED && pitch.isEmpty()) NO_PITCH else null,
            safeFailureSummary = if (state == ResultContentState.FAILED) {
                if (failure.maxAttempt >= MAX_ANALYSIS_ATTEMPTS) {
                    AnalysisRetryOutcome.MaxAttempts.message
                } else safeSummary(failure.errorSummary)
            } else null,
            canRetry = state == ResultContentState.FAILED && failure.maxAttempt < MAX_ANALYSIS_ATTEMPTS,
            analysisGeneration = session.analysisGeneration.coerceAtLeast(0),
        )
    }

    private fun SingingAnalysisResult?.validPitch(): List<PitchPoint> {
        val series = this?.timeSeries?.get("pitch_hz") ?: return emptyList()
        if (series.sampleIntervalMs <= 0 || series.values.isEmpty() || series.values.size > MAX_PITCH_SAMPLES) {
            return emptyList()
        }
        if (series.values.any { !it.isFinite() || it < 0.0 || it > Float.MAX_VALUE }) return emptyList()
        return series.values.mapIndexed { index, value ->
            val time = index.toLong() * series.sampleIntervalMs.toLong()
            if (time < 0) return emptyList()
            PitchPoint(time, value.toFloat())
        }
    }

    private fun safeSummary(raw: String?): String {
        val value = raw?.trim().orEmpty()
        if (value.isBlank() || value.length > 120 || value.contains("http://") || value.contains("https://")) {
            return "分析暂时失败，请稍后重试"
        }
        return value
    }
}
