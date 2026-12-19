package com.vocaease.patient.core.media

import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceInputStream
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.ContentMetadata
import com.vocaease.patient.core.network.dto.ReferencePitchDto
import com.vocaease.patient.core.network.dto.SongLyricsDto
import com.vocaease.patient.core.security.ChunkedAesGcmFileStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** 只读本次线上会话绑定的精确版本，歌词、音高与伴奏分别换版。 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class SongGuideCache(context: Context, private val scopeHash: String) {
    private val app = context.applicationContext

    suspend fun lyrics(id: String, fingerprint: String?, fetch: suspend () -> SongLyricsDto) =
        versioned("lyrics", id, fingerprint, fetch) { it.lyricsFingerprint?.takeIf { hash -> hash.length == 64 } }

    suspend fun pitch(id: String, version: String?, fetch: suspend () -> ReferencePitchDto) =
        versioned("pitch", id, version, fetch) { dto ->
            dto.version?.takeIf { dto.status == "ready" && dto.schemaVersion == 1 }
        }

    private suspend inline fun <reified T> versioned(
        kind: String, id: String, expected: String?,
        crossinline fetch: suspend () -> T, crossinline versionOf: (T) -> String?,
    ): T = withContext(Dispatchers.IO) {
        val prefix = "$scopeHash|$kind|$id|"
        val key = expected?.takeIf { it.isNotBlank() }?.let { ChunkedAesGcmFileStore.sha256(prefix + it) }
        val spec = DataSpec.Builder().setUri("memory://guide").build()
        if (key != null) {
            try {
                val cache = SongAudioCache.get(app)
                val size = ContentMetadata.getContentLength(cache.getContentMetadata(key))
                if (size in 1..MAX_BYTES && SongAudioCache.complete(cache, key)) {
                    val input = CacheDataSource.Factory().setCache(cache).setCacheKeyFactory { key }.createDataSource()
                    val bytes = DataSourceInputStream(input, spec).use { it.readBytes() }
                    val value = Json.decodeFromString<T>(bytes.decodeToString())
                    if (versionOf(value) == expected) return@withContext value
                }
            } catch (_: Exception) {
                // 索引或内容损坏时重新请求，绝不以其它版本代替。
                runCatching { SongAudioCache.get(app).removeResource(key) }
            }
        }
        val value = fetch()
        val version = versionOf(value)
        if (!version.isNullOrBlank() && (expected == null || expected == version)) {
            try {
                val cache = SongAudioCache.get(app)
                val target = ChunkedAesGcmFileStore.sha256(prefix + version)
                if (!SongAudioCache.complete(cache, target) && app.cacheDir.usableSpace >= 512L * 1024 * 1024) {
                    val bytes = Json.encodeToString(value).encodeToByteArray()
                    if (bytes.size <= MAX_BYTES) {
                        // 没有已点选的音轨时，不产生无法从管理页删除的孤立文件。
                        if (!SongCacheIndex(cache, scopeHash).tagGuide(target, id)) return@withContext value
                        val source = SongAudioCache.source(cache, target, DataSource.Factory { ByteArrayDataSource(bytes) })
                        SongAudioCache.fill(cache, target, spec.uri.toString(), source)
                    }
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                // 存储不可用时继续使用本次网络结果。
            }
        }
        value
    }

    private companion object {
        const val MAX_BYTES = 2 * 1024 * 1024
    }
}
