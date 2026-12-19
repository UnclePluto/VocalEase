package com.vocaease.patient.feature.catalog

import android.content.Context
import androidx.media3.common.util.UnstableApi
import com.vocaease.patient.core.database.AuthenticatedAccountLease
import com.vocaease.patient.core.database.AuthenticatedAccountSession
import com.vocaease.patient.core.media.SongAudioCache
import com.vocaease.patient.core.media.SongCacheIndex
import com.vocaease.patient.core.media.SongPlaybackMode
import com.vocaease.patient.core.media.songCacheKey
import com.vocaease.patient.core.network.dto.PrivateUrlDto
import com.vocaease.patient.core.network.dto.toDomain
import com.vocaease.patient.core.security.ChunkedAesGcmFileStore
import java.time.Instant
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl

/** 下载入口只接收一次点选，不能从曲库刷新、翻页或网络事件触发。 */
internal class SongDownloads(
    private val context: Context,
    private val accounts: AuthenticatedAccountSession,
    baseUrl: String,
    private val authorize: suspend (String) -> PrivateUrlDto,
) {
    private val base = baseUrl.toHttpUrl()
    private val pending = AtomicReference<Pending?>()
    private val mutex = Mutex()
    private class Pending(val account: AuthenticatedAccountLease, val id: String, val pair: PrivateUrlDto)

    // 同一次点歌只申请一次授权，交接只消费一次，不落盘。
    fun take(id: String): PrivateUrlDto? {
        val minExpiry = Instant.now().plusSeconds(15)
        return pending.getAndSet(null)?.takeIf {
            it.account === accounts.current() && it.id == id &&
                it.pair.toDomain().expiresAt.isAfter(minExpiry) &&
                it.pair.accompaniment?.toDomain()?.expiresAt?.isAfter(minExpiry) == true
        }?.pair
    }

    fun clear() { pending.set(null) }

    @androidx.annotation.OptIn(UnstableApi::class)
    suspend fun download(song: CatalogSongUi) = withContext(Dispatchers.IO) {
        val account = checkNotNull(accounts.current())
        val id = song.id.toString()
        val scope = ChunkedAesGcmFileStore.sha256(account.patientId)
        mutex.withLock {
            clear()
            check(accounts.current() === account)
            val pair = authorize(id)
            val tracks = listOf(
                SongPlaybackMode.ORIGINAL to pair,
                SongPlaybackMode.ACCOMPANIMENT to checkNotNull(pair.accompaniment),
            )
            val cache = SongAudioCache.get(context)
            val index = SongCacheIndex(cache, scope)
            for ((mode, dto) in tracks) {
                currentCoroutineContext().ensureActive()
                check(accounts.current() === account)
                val track = dto.toDomain()
                check(track.expiresAt.isAfter(Instant.now()))
                val url = checkNotNull(base.resolve(track.url)).toString()
                // 非不可变音源沿用播放器的授权流式路径。
                val key = songCacheKey(scope, url) ?: continue
                index.tag(key, id, song.title, song.artist, mode.wire)
                if (!SongAudioCache.complete(cache, key)) {
                    if (context.cacheDir.usableSpace < 512L * 1024 * 1024) throw InsufficientSongSpace()
                    SongAudioCache.fill(cache, key, url)
                    check(SongAudioCache.complete(cache, key))
                }
            }
            currentCoroutineContext().ensureActive()
            check(accounts.current() === account)
            pending.set(Pending(account, id, pair))
        }
    }
}

internal class InsufficientSongSpace : Exception()
