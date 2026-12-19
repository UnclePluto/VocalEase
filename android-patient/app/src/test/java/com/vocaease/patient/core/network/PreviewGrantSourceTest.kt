package com.vocaease.patient.core.network

import com.vocaease.patient.core.media.SongPlaybackMode
import com.vocaease.patient.BuildConfig
import com.vocaease.patient.core.network.dto.PrivateUrlDto
import com.vocaease.patient.feature.training.VocaEasePreviewGrantSource
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import okhttp3.HttpUrl.Companion.toHttpUrl

class PreviewGrantSourceTest {
    @Test fun expiredAuthorizationCannotOpenCachedAudio() = runBlocking {
        val api = java.lang.reflect.Proxy.newProxyInstance(
            PatientApi::class.java.classLoader, arrayOf(PatientApi::class.java),
        ) { _, _, _ ->
            ApiEnvelope("ok", "", PrivateUrlDto("/old", "2000-01-01T00:00:00Z"), "preview")
        } as PatientApi
        val failure = runCatching { VocaEasePreviewGrantSource(api).fetch("song") }.exceptionOrNull()
        org.junit.Assert.assertTrue(failure is NetworkContractException)
    }

    @Test fun pairedPreviewGrantsAreConsumedOnceAndFallbackWorksOnLegacyResponse() = runBlocking {
        val expires = "2099-01-01T00:00:00Z"
        for (hasPair in listOf(true, false)) {
            val calls = mutableListOf<String>()
            val accompaniment = PrivateUrlDto("/backing", expires, true, 123)
            val api = java.lang.reflect.Proxy.newProxyInstance(
                PatientApi::class.java.classLoader, arrayOf(PatientApi::class.java),
            ) { _, method, arguments ->
                calls += method.name
                val grant = when (method.name) {
                    "previewSongPair" -> PrivateUrlDto("/original", expires, accompaniment = accompaniment.takeIf { hasPair })
                    "previewSong" -> {
                        assertEquals("accompaniment", arguments!![1])
                        accompaniment
                    }
                    else -> error("不应调用 ${method.name}")
                }
                ApiEnvelope("ok", "", grant, "pair")
            } as PatientApi
            val source = VocaEasePreviewGrantSource(api, "https://audio.example.invalid/")
            source.prepareTracks("song")
            val backing = source.fetch("song", SongPlaybackMode.ACCOMPANIMENT, null)
            assertEquals(123L, backing.timelineOffsetMillis)
            assertEquals("https://audio.example.invalid/backing", backing.url)
            assertEquals("https://audio.example.invalid/original", source.fetch("song").url)
            assertEquals(if (hasPair) 1 else 2, calls.size)
            source.fetch("song", SongPlaybackMode.ACCOMPANIMENT, null)
            assertEquals(if (hasPair) 2 else 3, calls.size)
        }
    }

    @Test fun aFreshSessionUsesItsOwnBindingAndStillChecksEveryAuthorizedAsset() = runBlocking {
        val binding = com.vocaease.patient.core.network.dto.PlaybackBindingDto(
            sourceAssetId = "source", accompanimentAssetId = "backing"
        )
        var calls = 0
        var asset = "source"
        val api = java.lang.reflect.Proxy.newProxyInstance(
            PatientApi::class.java.classLoader, arrayOf(PatientApi::class.java),
        ) { _, method, _ ->
            assertEquals("sessionSongPlayback", method.name)
            calls++
            ApiEnvelope("ok", "", com.vocaease.patient.core.network.dto.SongPlaybackGrantDto(
                asset, "/authorized", "2099-01-01T00:00:00Z"), "bound")
        } as PatientApi
        val source = VocaEasePreviewGrantSource(api)
        source.rememberBinding("session", binding)
        assertEquals("source", source.fetch("song", SongPlaybackMode.ORIGINAL, "session").assetId)
        asset = "backing"
        assertEquals("backing", source.fetch("song", SongPlaybackMode.ACCOMPANIMENT, "session").assetId)
        val error = runCatching { source.fetch("song", SongPlaybackMode.ORIGINAL, "session") }.exceptionOrNull()
        org.junit.Assert.assertTrue(error is NetworkContractException)
        assertEquals(3, calls)
    }

    @Test fun configuredApiBaseIsUsedWhileAbsoluteCdnUrlsStayUnchanged() = runBlocking {
        var url = "/api/v1/media/private/audio?signature=fixture%2Bencoded%3D"
        val api = java.lang.reflect.Proxy.newProxyInstance(
            PatientApi::class.java.classLoader, arrayOf(PatientApi::class.java),
        ) { _, method, _ ->
            check(method.name == "previewSong")
            ApiEnvelope("ok", "", PrivateUrlDto(url, "2099-01-01T00:00:00Z"), "preview")
        } as PatientApi
        val source = VocaEasePreviewGrantSource(api, "https://preview.example.invalid:8443/backend/")
        assertEquals("https://preview.example.invalid:8443$url", source.fetch("song").url)
        url = "https://cdn.example.invalid/audio.mp3?token=fixture%2Bencoded%3D"
        assertEquals(url, source.fetch("song").url)
    }

    @Test fun relativePreviewUrlsUseApiOriginForOriginalAndAccompaniment() = runBlocking {
        val relative = "/api/v1/media/private/local/audio?signature=fixture%2Bvalue%2Fencoded%3D"
        val api = java.lang.reflect.Proxy.newProxyInstance(
            PatientApi::class.java.classLoader, arrayOf(PatientApi::class.java),
        ) { _, method, _ ->
            check(method.name == "previewSong")
            ApiEnvelope("ok", "", PrivateUrlDto(relative, "2099-01-01T00:00:00Z"), "preview")
        } as PatientApi
        val source = VocaEasePreviewGrantSource(api)
        for (mode in SongPlaybackMode.entries) {
            val grant = source.fetch("song", mode, null)
            assertEquals(BuildConfig.API_BASE_URL.toHttpUrl().resolve(relative).toString(), grant.url)
        }
    }

    @Test fun relativeBoundSessionUrlsUseApiOriginAndKeepMediaBinding() = runBlocking {
        val fixture = java.io.File("src/test/resources/fixtures/session.json").readText()
        val response = apiJson.decodeFromString<ApiEnvelope<com.vocaease.patient.core.network.dto.SingingSessionDto>>(fixture)
        val asset = "44444444-4444-4444-8444-444444444444"
        val binding = com.vocaease.patient.core.network.dto.PlaybackBindingDto(sourceAssetId = asset, accompanimentAssetId = asset)
        val session = response.copy(data = response.data.copy(playback = binding))
        var sessionReads = 0
        val relative = "/api/v1/media/private/local/bound?signature=fixture%2Bvalue%3D"
        val api = java.lang.reflect.Proxy.newProxyInstance(
            PatientApi::class.java.classLoader, arrayOf(PatientApi::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "session" -> { sessionReads++; session }
                "sessionSongPlayback" -> ApiEnvelope("ok", "", com.vocaease.patient.core.network.dto.SongPlaybackGrantDto(asset, relative, "2099-01-01T00:00:00Z"), "playback")
                else -> error("不应调用 ${method.name}")
            }
        } as PatientApi
        val source = VocaEasePreviewGrantSource(api)
        for (mode in SongPlaybackMode.entries) {
            val grant = source.fetch("song", mode, session.data.id)
            assertEquals(BuildConfig.API_BASE_URL.toHttpUrl().resolve(relative).toString(), grant.url)
            assertEquals(asset, grant.assetId)
            assertEquals(binding, grant.binding)
        }
        assertEquals(1, sessionReads)
    }

    @Test fun unalignedAccompanimentCanBeListenedToFromItsOwnStart() = runBlocking {
        val api = java.lang.reflect.Proxy.newProxyInstance(
            PatientApi::class.java.classLoader, arrayOf(PatientApi::class.java),
        ) { _, method, arguments ->
            check(method.name == "previewSong")
            check(arguments!![1] == "accompaniment")
            ApiEnvelope("ok", "", PrivateUrlDto("https://example.invalid/backing.wav", "2099-10-01T08:00:00+00:00"), "preview")
        } as PatientApi
        val grant = VocaEasePreviewGrantSource(api).fetch("song", SongPlaybackMode.ACCOMPANIMENT, null)
        assertEquals("https://example.invalid/backing.wav", grant.url)
        assertEquals(0L, grant.timelineOffsetMillis)
    }
    @Test fun recordingCanStartWithItsBoundUnalignedAccompaniment() = runBlocking {
        val fixture = java.io.File("src/test/resources/fixtures/session.json").readText()
        val response = apiJson.decodeFromString<ApiEnvelope<com.vocaease.patient.core.network.dto.SingingSessionDto>>(fixture)
        val asset = "44444444-4444-4444-8444-444444444444"
        val session = response.copy(data = response.data.copy(playback = com.vocaease.patient.core.network.dto.PlaybackBindingDto(accompanimentAssetId = asset)))
        val api = java.lang.reflect.Proxy.newProxyInstance(PatientApi::class.java.classLoader, arrayOf(PatientApi::class.java)) { _, method, _ ->
            when(method.name) {
                "session" -> session
                "sessionSongPlayback" -> ApiEnvelope("ok", "", com.vocaease.patient.core.network.dto.SongPlaybackGrantDto(asset,"https://example.invalid/backing.wav","2099-10-01T08:00:00+00:00"),"test")
                else -> error("不应调用 ${method.name}")
            }
        } as PatientApi
        val grant = VocaEasePreviewGrantSource(api).fetch("song",SongPlaybackMode.ACCOMPANIMENT,session.data.id)
        assertEquals(asset, grant.assetId)
        assertEquals(0L, grant.timelineOffsetMillis)
    }
}
