package com.vocaease.patient.feature.catalog

import androidx.activity.ComponentActivity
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
