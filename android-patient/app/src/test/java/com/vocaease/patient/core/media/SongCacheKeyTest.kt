package com.vocaease.patient.core.media

import org.junit.Assert.*
import org.junit.Test

class SongCacheKeyTest {
    private val path = "https://cdn.example.org/prod/song_source/2026/12/19/0123456789abcdef0123456789abcdef"
    private val url = "$path?e=123&token=secret"
    @Test fun signingChangesDoNotDuplicateAudio() {
        val key = songCacheKey("account", url)!!
        assertTrue(key.matches(Regex("[a-f0-9]{64}")))
        assertEquals(key, songCacheKey("account", "$path?token=renewed&e=456"))
        assertNotEquals(key, songCacheKey("other", url))
        assertNotEquals(key, songCacheKey("account", url.replace("source", "accompaniment")))
        assertNotEquals(key, songCacheKey("account", url.replace("0123", "4321")))
        assertNotEquals(key, songCacheKey("account", url.replace("cdn.", "different.")))
    }

    @Test fun unknownOrPersonalResourcesAreNotCached() {
        for (candidate in listOf(path, url.replace("song_source", "singing_audio"),
            url.replace("https:", "http:"), "$url&transform=x", "$url&e=777",
            "$path?signature=x", "file:///local.wav", "https://example.org/play?e=1&token=x")) {
            assertNull(songCacheKey("account", candidate))
        }
        assertNull(songCacheKey("", url))
    }
}
