package com.vocaease.patient.feature.training

import com.vocaease.patient.core.network.dto.LyricLineDto
import com.vocaease.patient.core.network.dto.SongLyricsDto
import kotlinx.coroutines.CancellationException

sealed interface LyricsState {
    data object Loading : LyricsState
    data object Unavailable : LyricsState
    data object Failed : LyricsState
    data class Ready(val lines: List<LyricLineDto>) : LyricsState {
        fun activeIndex(positionMillis: Long): Int {
            var low = 0
            var high = lines.size
            while (low < high) {
                val mid = (low + high) ushr 1
                if (lines[mid].timeMs <= positionMillis) low = mid + 1 else high = mid
            }
            return low - 1
        }
    }
}

class LyricsRepository(private val fetch: suspend (String) -> SongLyricsDto) {
    // 仅为准备页到本次录制的交接保留最近一次成功响应。重试仍访问服务端。
    @Volatile private var prepared: Pair<String, SongLyricsDto>? = null

    fun matchingSnapshot(songId: String, fingerprint: String?): SongLyricsDto? =
        prepared?.takeIf { (id, data) ->
            id == songId && fingerprint?.length == 64 && data.lyricsFingerprint == fingerprint
        }?.second

    suspend fun load(songId: String): LyricsState = try {
        prepared = null
        val data = fetch(songId)
        val lines = data.lines
        require(lines.size <= 100000)
        require(lines.all { it.timeMs >= 0 && it.text.length <= 10000 })
        require(lines.zipWithNext().all { (a,b) -> a.timeMs <= b.timeMs })
        if (lines.none { it.text.isNotBlank() }) LyricsState.Unavailable
        else LyricsState.Ready(lines.groupBy { it.timeMs }.map { (time, group) ->
            LyricLineDto(time, group.map { it.text }.distinct().joinToString("\n"))
        }).also { prepared = songId to data }
    } catch (error: CancellationException) { throw error }
    catch (_: Exception) { LyricsState.Failed }
}
