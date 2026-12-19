package com.vocaease.patient.core.media

import android.content.Context

internal fun createSongPreviewSession(
    context: Context,
    grantSource: PreviewGrantSource,
    accountScopeHash: String? = null,
    onReleased: () -> Unit = {},
): PreviewSession {
    fun track(selectedMode: SongPlaybackMode): DualTrackPreviewSession.Track {
        val source = object : PreviewGrantSource {
            override suspend fun fetch(songId: String) = grantSource.fetch(songId, selectedMode, null)
            override suspend fun fetch(songId: String, mode: SongPlaybackMode, sessionId: String?) =
                grantSource.fetch(songId, selectedMode, sessionId)
        }
        val engine = ExoPreviewEngine(context, accountScopeHash)
        return DualTrackPreviewSession.Track(PreviewPlayer(engine, source), engine)
    }
    return DualTrackPreviewSession(
        track(SongPlaybackMode.ORIGINAL),
        track(SongPlaybackMode.ACCOMPANIMENT),
        grantSource = grantSource,
        onReleased = onReleased,
    )
}
