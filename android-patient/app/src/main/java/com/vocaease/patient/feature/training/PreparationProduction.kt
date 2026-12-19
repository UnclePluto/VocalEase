package com.vocaease.patient.feature.training

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Network
import android.os.StatFs
import androidx.camera.core.CameraSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.SavedStateHandle
import com.vocaease.patient.BuildConfig
import com.vocaease.patient.core.media.PreviewGrant
import com.vocaease.patient.core.media.PreviewGrantSource
import com.vocaease.patient.core.media.SongPlaybackMode
import com.vocaease.patient.core.network.dto.PlaybackBindingDto
import com.vocaease.patient.core.network.dto.PrivateUrlDto
import com.vocaease.patient.core.network.NetworkContractException
import com.vocaease.patient.core.network.PatientApi
import com.vocaease.patient.core.network.dto.CreateSessionRequestDto
import com.vocaease.patient.core.network.dto.asInstant
import com.vocaease.patient.core.network.dto.toDomain
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.util.concurrent.TimeUnit

class VocaEasePreparationSongSource(
    private val api: PatientApi,
) : PreparationSongSource {
    override suspend fun load(songId: String): PreparationSong {
        val song = api.song(songId).data.toDomain()
        if (song.durationSeconds <= 0) throw NetworkContractException("歌曲时长无效")
        return PreparationSong(song.id, song.title, song.artist, song.durationSeconds)
    }
}

class VocaEasePreviewGrantSource(
    private val api: PatientApi,
    baseUrl: String = BuildConfig.API_BASE_URL,
    private val takeDownloadedPair: (String) -> PrivateUrlDto? = { null },
) : PreviewGrantSource {
    private val apiBaseUrl = baseUrl.toHttpUrl()
    // 每个播放器持有独立实例。仅复用该会话不可变的媒体绑定，授权 URL 仍按轨获取与刷新。
    private val bindingMutex = Mutex()
    private var cachedBinding: Pair<String, PlaybackBindingDto>? = null
    private val initialGrants = java.util.concurrent.ConcurrentHashMap<Pair<String, SongPlaybackMode>, PrivateUrlDto>()

    override suspend fun prepareTracks(songId: String) {
        initialGrants.clear()
        val pair = takeDownloadedPair(songId) ?: api.previewSongPair(songId).data
        initialGrants[songId to SongPlaybackMode.ORIGINAL] = pair.copy(accompaniment = null)
        pair.accompaniment?.let { initialGrants[songId to SongPlaybackMode.ACCOMPANIMENT] = it }
    }

    override suspend fun rememberBinding(sessionId: String, binding: PlaybackBindingDto) {
        if (binding.sourceAssetId.isNullOrBlank() || binding.accompanimentAssetId.isNullOrBlank()) return
        bindingMutex.withLock { cachedBinding = sessionId to binding }
    }

    private suspend fun sessionBinding(sessionId: String) = bindingMutex.withLock {
        cachedBinding?.takeIf { it.first == sessionId }?.second ?: run {
            val session = api.session(sessionId).data
            if (session.id != sessionId) throw NetworkContractException("播放会话不匹配")
            val binding = session.playback ?: throw NetworkContractException("会话缺少媒体快照")
            cachedBinding = sessionId to binding
            binding
        }
    }

    private fun playbackUrl(url: String, expiresAt: java.time.Instant): String {
        if (!expiresAt.isAfter(java.time.Instant.now())) throw NetworkContractException("音频授权已失效")
        return apiBaseUrl.resolve(url)?.toString() ?: throw NetworkContractException("音频地址无效")
    }

    override suspend fun fetch(songId: String): PreviewGrant = fetch(songId, com.vocaease.patient.core.media.SongPlaybackMode.ORIGINAL, null)
    override suspend fun fetch(songId: String, mode: com.vocaease.patient.core.media.SongPlaybackMode, sessionId: String?): PreviewGrant {
        if (sessionId == null) {
            // 聚合响应只消费一次。旧服务端没有嵌套伴奏、或签名过期时按轨重新授权。
            val grant = initialGrants.remove(songId to mode) ?: api.previewSong(songId, mode.wire).data
            val offset=if(mode==com.vocaease.patient.core.media.SongPlaybackMode.ACCOMPANIMENT) {
                if (grant.alignmentVerified) grant.accompanimentOffsetMs ?: throw NetworkContractException("伴奏同步数据不完整") else 0L
            } else 0L
            val url=grant.toDomain()
            return PreviewGrant(playbackUrl(url.url, url.expiresAt),url.expiresAt,timelineOffsetMillis=offset)
        }
        val binding = sessionBinding(sessionId)
        val grant = api.sessionSongPlayback(sessionId, mode.wire).data
        val expected = if (mode == com.vocaease.patient.core.media.SongPlaybackMode.ORIGINAL) binding.sourceAssetId else binding.accompanimentAssetId
        if (grant.assetId.isBlank() || grant.assetId != expected) throw NetworkContractException("会话媒体版本不一致")
        val offset=if(mode==com.vocaease.patient.core.media.SongPlaybackMode.ACCOMPANIMENT) {
            if (binding.alignmentVerified) binding.accompanimentOffsetMs ?: throw NetworkContractException("会话伴奏同步数据不完整") else 0L
        } else 0L
        val expiresAt = grant.expiresAt.asInstant("grant.expires_at")
        return PreviewGrant(playbackUrl(grant.url, expiresAt), expiresAt, grant.assetId, binding,offset)
    }
}

class VocaEaseTrainingSessionCreator(
    private val api: PatientApi,
) : TrainingSessionCreator {
    override suspend fun create(songId: java.util.UUID, creationKey: String): CreatedTrainingSession {
        val session = api.createSession(creationKey, CreateSessionRequestDto(songId.toString())).data.toDomain()
        return CreatedTrainingSession(
            sessionId = session.id,
            patientId = session.patient.id,
            playback = session.playback,
            song = PreparationSong(
                id = session.song.id,
                title = session.song.title,
                artist = session.song.artist,
                durationSeconds = session.song.durationSeconds,
            ),
        )
    }
}

class SavedStatePreparationState(
    private val handle: SavedStateHandle,
) : PreparationSavedState {
    override var draftId: String?
        get() = handle[DRAFT_ID]
        set(value) { handle[DRAFT_ID] = value }

    override var accountScopeHash: String?
        get() = handle[ACCOUNT_SCOPE_HASH]
        set(value) { handle[ACCOUNT_SCOPE_HASH] = value }

    private companion object {
        const val DRAFT_ID = "preparation_draft_id"
        const val ACCOUNT_SCOPE_HASH = "preparation_account_scope_hash"
    }
}

class AndroidReadinessSource(
    private val activity: Activity,
    private val permissionsRequested: () -> Boolean,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val isOnline: () -> Boolean = { AndroidAppConnectivity(activity.applicationContext).isOnline() },
) : ReadinessSource {
    override suspend fun inspect(durationSeconds: Long, previewBuffered: Boolean): DeviceReadiness {
        val context = activity.applicationContext
        return DeviceReadiness(
            cameraPermission = permissionState(Manifest.permission.CAMERA),
            audioPermission = permissionState(Manifest.permission.RECORD_AUDIO),
            availableBytes = StatFs(context.filesDir.absolutePath).availableBytes,
            durationSeconds = durationSeconds,
            previewBuffered = previewBuffered,
            online = isOnline(),
            frontCameraAvailable = withContext(ioDispatcher) {
                runCatching {
                    ProcessCameraProvider.getInstance(context).get(
                        CAMERA_PROVIDER_TIMEOUT_SECONDS,
                        TimeUnit.SECONDS,
                    ).hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)
                }.getOrDefault(false)
            },
            headphonesConnected = context.headphonesConnected(),
        )
    }

    private fun permissionState(permission: String): PermissionReadiness {
        if (ContextCompat.checkSelfPermission(activity, permission) == PackageManager.PERMISSION_GRANTED) {
            return PermissionReadiness.GRANTED
        }
        return if (
            permissionsRequested() &&
            !ActivityCompat.shouldShowRequestPermissionRationale(activity, permission)
        ) {
            PermissionReadiness.PERMANENTLY_DENIED
        } else {
            PermissionReadiness.DENIED
        }
    }

    private companion object {
        const val CAMERA_PROVIDER_TIMEOUT_SECONDS = 5L
    }
}

class AndroidPreparationEnvironmentMonitor(context: Context) : PreparationEnvironmentMonitor {
    private val connectivity = context.applicationContext.getSystemService(ConnectivityManager::class.java)
    private val lock = Any()
    private var callback: ConnectivityManager.NetworkCallback? = null

    override fun start(onChanged: () -> Unit) {
        val manager = connectivity ?: return
        synchronized(lock) {
            if (callback != null) return
            val registered = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = notifyIfCurrent(this, onChanged)
                override fun onLost(network: Network) = notifyIfCurrent(this, onChanged)
                override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) =
                    notifyIfCurrent(this, onChanged)
            }
            callback = registered
            try {
                manager.registerDefaultNetworkCallback(registered)
            } catch (error: RuntimeException) {
                callback = null
                throw error
            }
        }
    }

    override fun stop() {
        val manager = connectivity ?: return
        val registered = synchronized(lock) { callback.also { callback = null } } ?: return
        runCatching { manager.unregisterNetworkCallback(registered) }
    }

    private fun notifyIfCurrent(
        source: ConnectivityManager.NetworkCallback,
        listener: () -> Unit,
    ) {
        if (synchronized(lock) { callback === source }) listener()
    }
}

interface AppConnectivity {
    fun isOnline(): Boolean
    fun environmentMonitor(): PreparationEnvironmentMonitor
}

class AndroidAppConnectivity(context: Context) : AppConnectivity {
    private val applicationContext = context.applicationContext

    override fun isOnline(): Boolean {
        val manager = applicationContext.getSystemService(ConnectivityManager::class.java) ?: return false
        val network = manager.activeNetwork ?: return false
        val capabilities = manager.getNetworkCapabilities(network) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    override fun environmentMonitor(): PreparationEnvironmentMonitor =
        AndroidPreparationEnvironmentMonitor(applicationContext)
}

private fun Context.headphonesConnected(): Boolean {
    val audio = getSystemService(AudioManager::class.java) ?: return false
    return audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { device ->
        device.type in setOf(
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_USB_HEADSET,
        )
    }
}
