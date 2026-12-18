package com.vocaease.patient.core.media

import com.vocaease.patient.core.database.AccountScopedDraftStorage
import com.vocaease.patient.core.network.PatientApi
import com.vocaease.patient.core.network.dto.asInstant
import com.vocaease.patient.core.security.ChunkedAesGcmFileStore
import com.vocaease.patient.feature.training.ReviewDraft
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl

// 授权地址只留在媒体层，不经 UI 状态、日志或存储。
class ReviewBacking(val url: String, val metadata: PlaybackMetadata, val offsetMs: Long)

fun interface ReviewBackingSource {
    suspend fun fetch(draft: ReviewDraft): ReviewBacking?
}

class VerifiedReviewBackingSource(
    private val api: PatientApi,
    baseUrl: String,
    private val storage: AccountScopedDraftStorage,
) : ReviewBackingSource {
    private val base = baseUrl.toHttpUrl()
    override suspend fun fetch(draft: ReviewDraft): ReviewBacking? = withContext(Dispatchers.IO) {
        check(storage.isLeaseActive())
        val metadata = storage.loadPlaybackMetadata(draft.draftId) ?: return@withContext null
        if (metadata.anchors.size < 2 || metadata.anchors.none { it.playing }) return@withContext null
        val session = api.session(draft.sessionId).data
        check(storage.isLeaseActive() && session.id == draft.sessionId && session.song.id == draft.songId)
        check(ChunkedAesGcmFileStore.sha256(session.patient.id) == storage.accountScopeHash)
        val binding = session.playback ?: return@withContext null
        val offset = binding.accompanimentOffsetMs ?: return@withContext null
        if (!binding.alignmentVerified || binding.sourceAssetId != metadata.sourceAssetId ||
            binding.accompanimentAssetId != metadata.accompanimentAssetId
        ) return@withContext null
        val grant = api.sessionSongPlayback(session.id, SongPlaybackMode.ACCOMPANIMENT.wire).data
        check(storage.isLeaseActive() && grant.assetId == metadata.accompanimentAssetId)
        check(grant.expiresAt.asInstant("grant.expires_at").isAfter(Instant.now()))
        val url = requireNotNull(base.resolve(grant.url))
        // 本地调试依从 Android 的网络安全配置。发行包只接受 HTTPS。
        check(url.isHttps || (com.vocaease.patient.BuildConfig.DEBUG && url.host == base.host &&
            android.security.NetworkSecurityPolicy.getInstance().isCleartextTrafficPermitted(url.host)))
        ReviewBacking(url.toString(), metadata, offset)
    }
}
