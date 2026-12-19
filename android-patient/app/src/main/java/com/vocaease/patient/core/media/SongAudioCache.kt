package com.vocaease.patient.core.media

import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import java.io.File
import java.io.InterruptedIOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive

private const val MIB = 1024L * 1024
private const val LIMIT = 500 * MIB

@androidx.annotation.OptIn(UnstableApi::class)
internal object SongAudioCache {
    // 播放器的加载线程与后台任务共享一个目录锁，避免在主线程扫描磁盘。
    @Volatile private var instance: Cache? = null
    fun get(context: Context): Cache = instance ?: synchronized(this) {
        instance ?: SimpleCache(
            File(context.cacheDir, "song-audio-v1"),
            LeastRecentlyUsedCacheEvictor(LIMIT),
            StandaloneDatabaseProvider(context.applicationContext),
        ).also { instance = it }
    }

    // 主动预取留足录唱空间，不将系统可回收的其它应用缓存算作可用空间。
    fun canPrefetch(context: Context): Boolean =
        context.cacheDir.usableSpace >= 1024 * MIB && get(context).cacheSpace < LIMIT - 100 * MIB

    fun complete(cache: Cache, key: String): Boolean {
        val length = ContentMetadata.getContentLength(cache.getContentMetadata(key))
        return length > 0 && cache.isCached(key, 0, length)
    }

    fun source(
        cache: Cache,
        key: String,
        upstream: DataSource.Factory = DefaultHttpDataSource.Factory(),
        writable: Boolean = true,
    ): CacheDataSource {
        val factory = CacheDataSource.Factory()
            .setCache(cache)
            .setCacheKeyFactory { key }
            .setUpstreamDataSourceFactory { OriginalUriSource(upstream.createDataSource()) }
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        if (!writable) factory.setCacheWriteDataSinkFactory(null)
        return factory.createDataSource()
    }

    suspend fun fill(cache: Cache, key: String, url: String, source: CacheDataSource = source(cache, key)) {
        if (complete(cache, key)) return
        val job = currentCoroutineContext()
        job.ensureActive()
        val spec = DataSpec.Builder().setUri(url).setKey(key).build()
        // CacheWriter 仅补缺失区间。网络变化、切号或点歌时从下一个数据块停止。
        CacheWriter(source, spec, null) { _, _, _ ->
            if (!job.isActive) throw InterruptedIOException()
        }.cache()
    }

    // Media3 默认将重定向后的完整地址记入索引。只向它返回请求时的 URI，
    // 保留 HTTP 层正常跟随重定向的能力，避免落盘保存带签名的地址。
    private class OriginalUriSource(private val upstream: DataSource) : DataSource by upstream {
        private var original: Uri? = null
        override fun open(dataSpec: DataSpec): Long {
            original = dataSpec.uri
            return upstream.open(dataSpec)
        }
        override fun getUri(): Uri? = original
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
internal fun ExoPlayer.setSongTrack(context: Context, scopeHash: String?, url: String) {
    val item = MediaItem.fromUri(url)
    val key = scopeHash?.let { songCacheKey(it, url) }
    if (key == null) {
        setMediaItem(item)
        return
    }
    val factory = DataSource.Factory {
        try {
            SongAudioCache.source(
                SongAudioCache.get(context), key,
                writable = context.cacheDir.usableSpace >= 512 * MIB,
            )
        } catch (_: Exception) {
            DefaultHttpDataSource.Factory().createDataSource()
        }
    }
    setMediaSource(ProgressiveMediaSource.Factory(factory).createMediaSource(item))
}
