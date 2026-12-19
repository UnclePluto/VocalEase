package com.vocaease.patient.feature.catalog

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.vocaease.patient.ui.theme.VocaEaseTheme
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CatalogScreenTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun 首页展示治疗进度且不展示任何提醒或待上传横幅() {
        composeRule.setContent {
            VocaEaseTheme {
                CatalogScreen(
                    state = catalogState(),
                    onSearch = {},
                    onPatientRetry = {},
                    onRetry = {},
                    onLoadMore = {},
                    onSongClick = {},
                )
            }
        }

        composeRule.onNodeWithTag("treatment-progress")
            .assertIsDisplayed()
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.ProgressBarRangeInfo,
                    ProgressBarRangeInfo(33.33f, 0f..100f, 0),
                ),
            )
        composeRule.onNodeWithText("8 / 24 次").assertIsDisplayed()
        composeRule.onNodeWithText("33%").assertIsDisplayed()
        composeRule.onNodeWithText("治疗第 3 周 · 继续保持").assertIsDisplayed()
        composeRule.onNodeWithTag("song-card-10000000-0000-0000-0000-000000000001")
            .assertIsDisplayed()

        composeRule.onNodeWithText("今日推荐").assertDoesNotExist()
        composeRule.onNodeWithText("待上传", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("上传失败", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("提醒", substring = true).assertDoesNotExist()
    }

    @Test
    fun 无治疗计划可点击歌曲自由演唱() {
        var clickCount = 0
        composeRule.setContent {
            VocaEaseTheme {
                CatalogScreen(
                    state = catalogState().copy(
                        hasActiveTreatmentPlan = false,
                        treatmentProgress = null,
                        canStartTraining = true,
                    ),
                    onSearch = {},
                    onPatientRetry = {},
                    onRetry = {},
                    onLoadMore = {},
                    onSongClick = { clickCount += 1 },
                )
            }
        }

        composeRule.onNodeWithText("自由演唱，选择喜欢的歌曲开始吧").assertIsDisplayed()
        composeRule.onNodeWithTag("song-card-10000000-0000-0000-0000-000000000001")
            .assertIsEnabled()
            .performClick()
        composeRule.runOnIdle { assertEquals(1, clickCount) }
    }

    @Test
    fun 首帧加载和请求错误绝不显示联系医生且错误可重试() {
        var retries = 0
        composeRule.setContent {
            VocaEaseTheme {
                CatalogScreen(
                    state = catalogState().copy(
                        patientStatus = PatientUiStatus.ERROR,
                        treatmentProgress = null,
                        patientErrorMessage = "患者信息加载失败，请重试",
                        canStartTraining = false,
                    ),
                    onSearch = {},
                    onPatientRetry = { retries += 1 },
                    onRetry = {},
                    onLoadMore = {},
                    onSongClick = {},
                )
            }
        }

        composeRule.onNodeWithText("自由演唱，选择喜欢的歌曲开始吧").assertDoesNotExist()
        composeRule.onNodeWithText("患者信息加载失败，请重试").assertIsDisplayed()
        composeRule.onNodeWithText("重试")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.runOnIdle { assertEquals(1, retries) }
    }

    @Test
    fun 搜索按钮提供中文按钮语义和最小触控目标() {
        composeRule.setContent {
            VocaEaseTheme {
                CatalogScreen(
                    state = catalogState(),
                    onSearch = {}, onPatientRetry = {}, onRetry = {}, onLoadMore = {}, onSongClick = {},
                )
            }
        }

        composeRule.onNodeWithContentDescription("搜索")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun 手动提交搜索保留关键词且清空后恢复全曲库() {
        val searches = mutableListOf<String>()
        val catalog = mutableStateOf(catalogState())
        composeRule.setContent {
            VocaEaseTheme {
                CatalogScreen(
                    state = catalog.value,
                    onSearch = { keyword ->
                        searches.add(keyword)
                        catalog.value = if (keyword.isEmpty()) catalogState() else catalogState().copy(
                            keyword = keyword, songs = emptyList(), totalSongCount = 0, canLoadMore = false,
                        )
                    },
                    onPatientRetry = {}, onRetry = {}, onLoadMore = {}, onSongClick = {},
                )
            }
        }

        composeRule.onNodeWithContentDescription("搜索").performClick()
        val field = composeRule.onNodeWithTag("catalog-search")
        field.performTextInput("qa")
        field.performTextInput("928")
        composeRule.runOnIdle { assertEquals(emptyList<String>(), searches) }
        composeRule.onNodeWithText("搜索").assertHeightIsAtLeast(48.dp).performClick()
        composeRule.onNodeWithText("qa928").assertIsDisplayed()
        composeRule.onNodeWithText("搜索结果").assertIsDisplayed()
        composeRule.onNodeWithText("没有找到匹配的歌曲或歌手").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("清空搜索").performClick()
        composeRule.onNodeWithText("全部歌曲").assertIsDisplayed()
        composeRule.onNodeWithText("小幸运").assertIsDisplayed()
        composeRule.onNodeWithText("取消").performClick()
        field.assertDoesNotExist()
        composeRule.runOnIdle { assertEquals(listOf("qa928", ""), searches) }
    }

    @Test
    fun 键盘提交与页面按钮共用搜索动作且未提交时清空不请求() {
        val searches = mutableListOf<String>()
        composeRule.setContent {
            VocaEaseTheme {
                CatalogScreen(
                    state = catalogState(),
                    onSearch = { searches.add(it) },
                    onPatientRetry = {}, onRetry = {}, onLoadMore = {}, onSongClick = {},
                )
            }
        }

        composeRule.onNodeWithContentDescription("搜索").performClick()
        val field = composeRule.onNodeWithTag("catalog-search")
        field.performTextInput("待清空")
        composeRule.onNodeWithContentDescription("清空搜索").performClick()
        field.performTextInput(" 小幸运 ")
        field.performImeAction()
        composeRule.runOnIdle { assertEquals(listOf("小幸运"), searches) }
    }

    @Test
    fun 点歌只下载当前行且改选后只进入最后一首() {
        val first = catalogState().songs.single()
        val second = first.copy(id = UUID.randomUUID(), title = "成都", artist = "赵雷")
        val state = catalogState().copy(songs = listOf(first, second), treatmentProgress = null)
        val downloads = mutableListOf<String>()
        val selected = mutableListOf<String>()
        val finish = kotlinx.coroutines.CompletableDeferred<Unit>()
        composeRule.setContent {
            VocaEaseTheme {
                CatalogScreen(
                    state, {}, {}, {}, {}, onSongClick = { selected += it.title },
                    downloadSong = { downloads += it.title; finish.await() },
                )
            }
        }
        composeRule.runOnIdle { assertEquals(emptyList<String>(), downloads) }
        val firstRow = composeRule.onNodeWithTag("song-card-${first.id}")
        firstRow.performClick()
        composeRule.onNodeWithTag("song-loading-${first.id}", useUnmergedTree = true).assertIsDisplayed()
        firstRow.performClick()
        composeRule.runOnIdle { assertEquals(listOf(first.title), downloads) }
        composeRule.onNodeWithTag("song-card-${second.id}").performClick()
        composeRule.onNodeWithTag("song-loading-${first.id}", useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithTag("song-loading-${second.id}", useUnmergedTree = true).assertIsDisplayed()
        val image = composeRule.onRoot().captureToImage().asAndroidBitmap()
        java.io.File(composeRule.activity.cacheDir, "song-loading.png").outputStream().use {
            image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
        composeRule.runOnIdle {
            assertEquals(emptyList<String>(), selected)
            assertEquals(listOf(first.title, second.title), downloads)
            finish.complete(Unit)
        }
        composeRule.waitForIdle()
        composeRule.runOnIdle { assertEquals(listOf(second.title), selected) }
    }

    @Test
    fun 下载失败停留在原行并允许重试() {
        var attempts = 0
        var entered = 0
        composeRule.setContent {
            VocaEaseTheme {
                CatalogScreen(
                    catalogState(), {}, {}, {}, {}, onSongClick = { entered++ },
                    downloadSong = { if (++attempts == 1) throw java.io.IOException() },
                )
            }
        }
        composeRule.onNodeWithText("小幸运").performClick()
        composeRule.onNodeWithText("下载失败，点击重试").assertIsDisplayed()
        composeRule.runOnIdle { assertEquals(0, entered) }
        composeRule.onNodeWithText("小幸运").performClick()
        composeRule.runOnIdle { assertEquals(1, entered) }
    }

    private fun catalogState() = CatalogUiState(
        patientName = "Voca",
        hasActiveTreatmentPlan = true,
        treatmentProgress = TreatmentProgressUi(8, 24, 33.33f, 3),
        lifetimeCompletedSongs = 28,
        lifetimeDurationSeconds = 8_640,
        songs = listOf(
            CatalogSongUi(
                id = UUID.fromString("10000000-0000-0000-0000-000000000001"),
                title = "小幸运",
                artist = "田馥甄",
                durationSeconds = 265,
            ),
        ),
        totalSongCount = 32,
        canLoadMore = true,
        canStartTraining = true,
        patientStatus = PatientUiStatus.CONTENT,
    )
}
