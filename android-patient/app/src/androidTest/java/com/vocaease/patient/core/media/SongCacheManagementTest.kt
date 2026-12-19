package com.vocaease.patient.core.media

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.test.platform.app.InstrumentationRegistry
import com.vocaease.patient.core.database.MutableAuthenticatedAccountSession
import com.vocaease.patient.core.network.dto.PrivateUrlDto
import com.vocaease.patient.core.network.dto.ReferencePitchDto
import com.vocaease.patient.core.security.ChunkedAesGcmFileStore
import com.vocaease.patient.feature.catalog.CatalogSongUi
import com.vocaease.patient.feature.catalog.SongDownloads
import com.vocaease.patient.feature.profile.SongCacheScreen
import com.vocaease.patient.ui.theme.VocaEaseTheme
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

@androidx.annotation.OptIn(UnstableApi::class)
class SongCacheManagementTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val cache = SongAudioCache.get(context)
    private val user = UUID.randomUUID().toString()
    private val owner = ChunkedAesGcmFileStore.sha256(user)
    private val index = SongCacheIndex(cache, owner)

    private suspend fun seed(key: String, size: Int) {
        val source = SongAudioCache.source(cache, key, DataSource.Factory { ByteArrayDataSource(ByteArray(size)) })
        SongAudioCache.fill(cache, key, "memory://test", source)
    }

    @Test fun onlySelectedSongIsAuthorizedOnceAndCachedPairIsReused() = runBlocking<Unit> {
        val accounts = MutableAuthenticatedAccountSession()
        accounts.authenticate(user)
        val song = CatalogSongUi(UUID.randomUUID(), "成都", "赵雷", 300)
        val id = song.id.toString()
        val requests = mutableListOf<String>()
        fun url(mode: SongPlaybackMode) =
            "https://offline.invalid/prod/song_${mode.wire}/2026/12/19/0123456789abcdef0123456789abcdef?e=456&token=fake"
        val expires = "2099-01-01T00:00:00Z"
        val pair = PrivateUrlDto(url(SongPlaybackMode.ORIGINAL), expires,
            accompaniment = PrivateUrlDto(url(SongPlaybackMode.ACCOMPANIMENT), expires))
        val downloads = SongDownloads(context, accounts, "https://offline.invalid/") { requests += it; pair }
        try {
            for (mode in SongPlaybackMode.entries) seed(songCacheKey(owner, url(mode))!!, 1000)
            assertTrue(requests.isEmpty())
            downloads.download(song)
            assertEquals(listOf(id), requests)
            assertSame(pair, downloads.take(id))
            assertNull(downloads.take(id))
            assertEquals(CachedSong(id, "成都", "赵雷", 2000, true), index.list().single())
            downloads.download(song)
            accounts.authenticate("other")
            assertNull(downloads.take(id))
        } finally {
            index.remove(id)
        }
    }

    @Test fun deleteOneSongRemovesAllItsVersionsAndGuidesButKeepsOtherSongsAndAccounts() {
        val other = SongCacheIndex(cache, "another-$owner")
        runBlocking {
            for ((i, track) in listOf("source", "source", "accompaniment").withIndex()) {
                index.tag("$owner-$i", "a", "成都", "赵雷", track)
                seed("$owner-$i", 1024 * 1024)
            }
            index.tag("$owner-b", "b", "小幸运", "田馥甄", "source")
            seed("$owner-b", 512 * 1024)
            other.tag("$owner-c", "a", "另一账号", "歌手", "source")
            seed("$owner-c", 1024)
            SongGuideCache(context, owner).pitch("a", null) { ReferencePitchDto("ready", "v1") }
        }
        try {
            assertTrue(index.list().first().bytes > 3 * 1024 * 1024)
            ui.setContent { VocaEaseTheme { SongCacheScreen(owner, { true }) {} } }
            ui.waitUntil(5000) { ui.onAllNodesWithText("成都").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText("本机已缓存 2 首").assertIsDisplayed()
            val image = ui.onRoot().captureToImage().asAndroidBitmap()
            java.io.File(ui.activity.cacheDir, "song-cache.png").outputStream().use {
                image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
            ui.onNodeWithText("另一账号").assertDoesNotExist()
            ui.onNodeWithTag("remove-cache-a").performClick()
            ui.onNodeWithText("取消").performClick()
            assertEquals(2, index.list().size)
            ui.onNodeWithTag("remove-cache-a").performClick()
            ui.onNodeWithText("删除缓存").performClick()
            ui.waitUntil(5000) { index.list().size == 1 }
            ui.onNodeWithText("本机已缓存 1 首").assertIsDisplayed()
            ui.onNodeWithText("小幸运").assertIsDisplayed()
            assertEquals(512L * 1024, index.list().single().bytes)
            assertFalse(index.list().single().complete)
            assertEquals(1024L, other.list().single().bytes)
            runBlocking {
                val result = SongGuideCache(context, owner).pitch("a", "v1") { ReferencePitchDto("unavailable", null) }
                assertEquals("unavailable", result.status)
            }
        } finally {
            index.remove("a")
            index.remove("b")
            other.remove("a")
        }
    }
}
