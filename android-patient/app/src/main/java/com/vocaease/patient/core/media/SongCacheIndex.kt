package com.vocaease.patient.core.media

import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.ContentMetadataMutations

internal data class CachedSong(
    val id: String,
    val title: String,
    val artist: String,
    val bytes: Long,
    val complete: Boolean,
)

/** 索引跟随 Media3 的缓存片段。无需联网重新遍历曲库，淘汰、断点和旧版本均按实际字节统计。 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class SongCacheIndex(private val cache: Cache, private val owner: String) {
    private companion object {
        const val OWNER = "custom_owner"
        const val SONG = "custom_song"
        const val TITLE = "custom_title"
        const val ARTIST = "custom_artist"
        const val TRACK = "custom_track"
    }

    fun tag(key: String, id: String, title: String, artist: String, track: String) {
        cache.applyContentMetadataMutations(
            key, ContentMetadataMutations().set(OWNER, owner).set(SONG, id)
                .set(TITLE, title).set(ARTIST, artist).set(TRACK, track),
        )
    }

    fun tagGuide(key: String, id: String): Boolean {
        val track = keysFor(id).map(cache::getContentMetadata).firstOrNull { it.contains(TITLE) } ?: return false
        tag(key, id, track.get(TITLE, "").orEmpty(), track.get(ARTIST, "").orEmpty(), "guide")
        return true
    }

    private fun keysFor(id: String) = cache.keys.filter { key ->
        val metadata = cache.getContentMetadata(key)
        metadata.get(OWNER, "") == owner && metadata.get(SONG, "") == id
    }

    fun list(): List<CachedSong> {
        val keys = cache.keys.filter { cache.getContentMetadata(it).get(OWNER, "") == owner }
        return keys.groupBy { cache.getContentMetadata(it).get(SONG, "").orEmpty() }.mapNotNull { (id, group) ->
            val spans = group.flatMap { cache.getCachedSpans(it) }
            val latest = spans.maxByOrNull { it.lastTouchTimestamp } ?: return@mapNotNull null
            val info = cache.getContentMetadata(latest.key)
            val ready = SongPlaybackMode.entries.all { mode ->
                group.any { cache.getContentMetadata(it).get(TRACK, "") == mode.wire && SongAudioCache.complete(cache, it) }
            }
            CachedSong(id, info.get(TITLE, "").orEmpty(), info.get(ARTIST, "").orEmpty(), spans.sumOf { it.length }, ready)
        }.sortedByDescending { it.bytes }
    }

    fun remove(id: String) {
        require(id.isNotBlank())
        keysFor(id).forEach(cache::removeResource)
        check(keysFor(id).all { cache.getCachedSpans(it).isEmpty() })
    }
}
