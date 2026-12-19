package com.vocaease.patient.core.media

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import com.vocaease.patient.core.database.AccountScopedDraftStorage
import com.vocaease.patient.feature.training.ReviewDraft
import com.vocaease.patient.feature.training.ReviewMediaSource
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

@UnstableApi
class Media3ReviewPlayerEngine(
    context: Context,
    private val storage: AccountScopedDraftStorage,
    playerView: PlayerView? = null,
    private val backingSource: ReviewBackingSource? = null,
) : ReviewPlayerEngine {
    private val appContext = context.applicationContext
    private val voiceProcessor = ReviewVoiceProcessor()
    private val renderers = object : DefaultRenderersFactory(appContext) {
        override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enablePlaybackParams: Boolean): AudioSink =
            DefaultAudioSink.Builder(context).setAudioProcessors(arrayOf(voiceProcessor)).build()
    }
    private val player = ExoPlayer.Builder(appContext, renderers)
        .setAudioAttributes(androidx.media3.common.AudioAttributes.DEFAULT, true)
        .setHandleAudioBecomingNoisy(true)
        .build()
    private var mix = ReviewMix()
    private var backingLoad: Job? = null
    private var backing: ReviewBacking? = null
    private var follower: ExoPlayer? = null
    private var segment = -1
    private var lastCorrection = 0L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var positionTicker: Job? = null
    private var sourceListener: Player.Listener? = null
    private var activeSourceId: String? = null
    private var listener: ((ReviewEngineEvent) -> Unit)? = null
    private val released = AtomicBoolean()
    private val leaseRegistration = storage.onLeaseInvalidated {
        scope.launch {
            if (!released.get()) {
                val id = activeSourceId
                releaseBacking()
                player.stop()
                player.clearMediaItems()
                detachSourceListener()
                id?.let { listener?.invoke(ReviewEngineEvent.Failed(it)) }
            }
        }
    }

    init {
        playerView?.apply {
            player = this@Media3ReviewPlayerEngine.player
            useController = false
        }
    }

    override fun setListener(listener: (ReviewEngineEvent) -> Unit) {
        this.listener = listener
    }

    override fun load(source: ReviewMediaSource, positionMillis: Long, playWhenReady: Boolean) {
        check(storage.isLeaseActive()) { "当前账户回看已失效" }
        val relativePath = requireNotNull(source.encryptedRelativePath) { "加密媒体绑定缺失" }
        detachSourceListener()
        activeSourceId = source.opaqueId
        val immutableSourceId = source.opaqueId
        lateinit var boundListener: Player.Listener
        boundListener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                listener?.invoke(
                    ReviewEngineEvent.Playing(
                        immutableSourceId,
                        isPlaying,
                        player.currentPosition.coerceAtLeast(0),
                    ),
                )
                if (!isPlaying) stopFollowing()
                positionTicker?.cancel()
                positionTicker = if (isPlaying) scope.launch {
                    var lastUiTick = 0L
                    while (player.isPlaying && sourceListener === boundListener && storage.isLeaseActive()) {
                        follow()
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastUiTick >= UI_INTERVAL_MILLIS) {
                            lastUiTick = now
                            listener?.invoke(
                                ReviewEngineEvent.Position(immutableSourceId, player.currentPosition.coerceAtLeast(0)),
                            )
                        }
                        delay(POSITION_INTERVAL_MILLIS)
                    }
                } else null
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) {
                    listener?.invoke(ReviewEngineEvent.Ended(immutableSourceId))
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                listener?.invoke(ReviewEngineEvent.Failed(immutableSourceId))
            }
        }
        sourceListener = boundListener
        player.addListener(boundListener)
        val dataSourceFactory = DataSource.Factory { storage.encryptedMediaDataSource(relativePath) }
        val mediaItem = MediaItem.Builder()
            .setMediaId(source.opaqueId)
            .setUri(Uri.Builder().scheme("vocaease-encrypted").path(source.opaqueId).build())
            .setMimeType(source.mimeType)
            .build()
        val mediaSource = ProgressiveMediaSource.Factory(dataSourceFactory).createMediaSource(mediaItem)
        player.setMediaSource(mediaSource, positionMillis.coerceAtLeast(0))
        player.prepare()
        player.playWhenReady = playWhenReady
    }

    override fun play() {
        check(storage.isLeaseActive()) { "当前账户回看已失效" }
        if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
        player.play()
    }

    override fun pause() {
        stopFollowing()
        player.pause()
    }

    override fun seekTo(positionMillis: Long) {
        stopFollowing()
        player.seekTo(positionMillis.coerceAtLeast(0))
        follow()
    }

    override fun setMix(mix: ReviewMix) {
        if (this.mix.delayMs != mix.delayMs) stopFollowing()
        this.mix = mix
        voiceProcessor.preset = if (mix.enabled) mix.preset else VoicePreset.ORIGINAL
        player.volume = if (mix.enabled) mix.voice else 1f
        follow()
    }

    override fun prepareBacking(draft: ReviewDraft) {
        val source = backingSource ?: return
        releaseBacking()
        emitBacking(ReviewBackingState.LOADING)
        backingLoad = scope.launch {
            try {
                val track = withTimeout(12_000) { source.fetch(draft) }
                if (released.get() || !storage.isLeaseActive()) return@launch
                backing = track ?: return@launch emitBacking(ReviewBackingState.UNAVAILABLE)
                val audio = ExoPlayer.Builder(appContext).build()
                follower = audio
                audio.volume = 0f
                audio.addListener(object : Player.Listener {
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (audio !== follower || playbackState != Player.STATE_READY) return
                        emitBacking(ReviewBackingState.READY)
                        follow()
                    }
                    override fun onPlayerError(error: PlaybackException) {
                        if (audio !== follower) return
                        emitBacking(ReviewBackingState.FAILED)
                        releaseBacking()
                    }
                })
                audio.setSongTrack(appContext, storage.accountScopeHash, track.url)
                audio.prepare()
            } catch (_: TimeoutCancellationException) {
                emitBacking(ReviewBackingState.FAILED)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                emitBacking(ReviewBackingState.FAILED)
                releaseBacking()
            }
        }
    }

    private fun emitBacking(state: ReviewBackingState) {
        activeSourceId?.let { listener?.invoke(ReviewEngineEvent.Backing(it, state)) }
    }

    private fun stopFollowing() {
        segment = -1
        follower?.let {
            if (it.volume != 0f) it.volume = 0f
            if (it.playWhenReady) it.pause()
        }
    }

    private fun follow() {
        val audio = follower ?: return
        val track = backing ?: return
        if (!mix.enabled || mix.backing == 0f || !player.isPlaying || !storage.isLeaseActive()) return stopFollowing()
        val cue = track.metadata.reviewCue(player.currentPosition, track.offsetMs, mix.delayMs)
            ?: return stopFollowing()
        if (audio.duration > 0 && cue.positionMs >= audio.duration) return stopFollowing()
        if (audio.playbackState == Player.STATE_BUFFERING) {
            if (audio.volume != 0f) audio.volume = 0f
            return
        }
        val now = SystemClock.elapsedRealtime()
        val drift = abs(audio.currentPosition - cue.positionMs)
        if (segment != cue.segment || (drift > 60 && now - lastCorrection >= 600)) {
            if (audio.playbackParameters.speed != cue.speed || audio.playbackParameters.pitch != cue.pitch) {
                audio.playbackParameters = PlaybackParameters(cue.speed, cue.pitch)
            }
            segment = cue.segment
            lastCorrection = now
            if (drift > 15) {
                audio.volume = 0f
                audio.seekTo(cue.positionMs)
            }
        }
        if (!audio.playWhenReady) audio.play()
        val gain = if (abs(audio.currentPosition - cue.positionMs) > 120) 0f else mix.backing
        if (audio.volume != gain) audio.volume = gain
    }

    private fun releaseBacking() {
        backingLoad?.cancel()
        backingLoad = null
        val old = follower
        follower = null
        old?.release()
        backing = null
        segment = -1
    }

    override fun release() {
        if (!released.compareAndSet(false, true)) return
        leaseRegistration.unregister()
        detachSourceListener()
        listener = null
        releaseBacking()
        player.release()
        scope.cancel()
    }

    private fun detachSourceListener() {
        stopFollowing()
        positionTicker?.cancel()
        positionTicker = null
        sourceListener?.let(player::removeListener)
        sourceListener = null
        activeSourceId = null
    }

    private companion object {
        const val POSITION_INTERVAL_MILLIS = 50L
        const val UI_INTERVAL_MILLIS = 100L
    }
}
