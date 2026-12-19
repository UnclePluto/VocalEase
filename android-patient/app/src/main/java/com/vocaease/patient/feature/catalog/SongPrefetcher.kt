package com.vocaease.patient.feature.catalog

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.vocaease.patient.core.database.AuthenticatedAccountSession
import com.vocaease.patient.core.media.SongGuideCache
import com.vocaease.patient.core.media.SongAudioCache
import com.vocaease.patient.core.media.songCacheKey
import com.vocaease.patient.core.network.PatientApi
import com.vocaease.patient.core.network.dto.toDomain
import com.vocaease.patient.core.security.ChunkedAesGcmFileStore
import com.vocaease.patient.feature.training.AndroidPreparationEnvironmentMonitor
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import okhttp3.HttpUrl.Companion.toHttpUrl

internal class SongPrefetcher(
    private val context: Context,
    private val accounts: AuthenticatedAccountSession,
    private val api: PatientApi,
    baseUrl: String,
) {
    private val base = baseUrl.toHttpUrl()
    private val players = MutableStateFlow(0)
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)

    fun playerOpened() = players.update { it + 1 }
    fun playerReleased() = players.update { it - 1 }

    private fun unmeteredWifi(): Boolean {
        val manager = connectivity ?: return false
        val caps = manager.getNetworkCapabilities(manager.activeNetwork) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    private fun wifi() = callbackFlow {
        val monitor = AndroidPreparationEnvironmentMonitor(context)
        fun notifyNetwork() { trySend(runCatching { unmeteredWifi() }.getOrDefault(false)) }
        try {
            monitor.start(::notifyNetwork)
            notifyNetwork()
        } catch (_: RuntimeException) {
            trySend(false)
        }
        awaitClose { monitor.stop() }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    suspend fun observe(catalog: StateFlow<SongCatalogSnapshot>) {
        // 只暖首屏所在的第一页，不因搜索或翻页扩大下载量。前台点歌优先使用带宽。
        val completed = mutableMapOf<String, List<String>>()
        var owner: String? = null
        combine(catalog, wifi(), players) { page, allowed, active ->
            if (!allowed || active != 0 || page.keyword.isNotEmpty() || page.errorMessage != null) emptyList()
            else page.songs.take(SongPagingSource.PAGE_SIZE).map { it.id.toString() }
        }.distinctUntilChanged().collectLatest { ids ->
            if (ids.isEmpty()) return@collectLatest
            val account = accounts.current() ?: return@collectLatest
            val scope = ChunkedAesGcmFileStore.sha256(account.patientId)
            if (scope != owner) {
                completed.clear()
                owner = scope
            }
            completed.keys.retainAll(ids.toSet())
            delay(1500)
            var failures = 0
            for (id in ids) {
                currentCoroutineContext().ensureActive()
                if (accounts.current() !== account) break
                try {
                    if (!unmeteredWifi() || !SongAudioCache.canPrefetch(context)) break
                    val cache = SongAudioCache.get(context)
                    if (completed[id]?.all { SongAudioCache.complete(cache, it) } == true) continue
                    val pair = api.previewSongPair(id).data
                    currentCoroutineContext().ensureActive()
                    val keys = mutableListOf<String>()
                    var added = false
                    for (dto in listOfNotNull(pair, pair.accompaniment)) {
                        currentCoroutineContext().ensureActive()
                        if (accounts.current() !== account || !unmeteredWifi() || players.value != 0) break
                        val track = dto.toDomain()
                        val url = base.resolve(track.url)?.toString() ?: continue
                        val key = songCacheKey(scope, url) ?: continue
                        if (!track.expiresAt.isAfter(Instant.now())) continue
                        if (!SongAudioCache.complete(cache, key)) {
                            SongAudioCache.fill(cache, key, url)
                            added = true
                        }
                        keys.add(key)
                    }
                    if (keys.size == 2) completed[id] = keys
                    if (added && accounts.current() === account && players.value == 0 && unmeteredWifi()) {
                        val guides = SongGuideCache(context, scope)
                        runCatching { guides.lyrics(id, null) { api.songLyrics(id).data } }
                        currentCoroutineContext().ensureActive()
                        runCatching { guides.pitch(id, null) { api.referencePitch(id, null).data.copy(origin = null) } }
                        currentCoroutineContext().ensureActive()
                    }
                    failures = 0
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    // 后台失败不覆盖前台状态。网络或磁盘异常时不连续申请整页的签名。
                    currentCoroutineContext().ensureActive()
                    if (++failures >= 2) break
                }
            }
        }
    }
}
