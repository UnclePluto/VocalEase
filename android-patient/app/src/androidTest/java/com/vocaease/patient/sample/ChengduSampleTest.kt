package com.vocaease.patient.sample

import android.graphics.Bitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.vocaease.patient.feature.training.buildKaraokeGuide
import com.vocaease.patient.feature.training.buildPitchDisplayPhrases
import com.vocaease.patient.feature.training.pitchDisplayPhraseAt
import java.io.File
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** 本机谱面与真实伴奏预览；相机录制由 verify_chengdu_sample.py 直接驱动独立安装包验收。 */
class ChengduSampleTest {
    @get:Rule val composeRule = createAndroidComposeRule<ChengduSampleActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    @Before fun prepare() {
        assumeTrue("本机《成都》样例资源尚未准备", context.assets.list("chengdu-sample")?.contains("sample.json") == true)
        composeRule.waitUntil(10_000) { composeRule.onAllNodesWithText("先看谱面").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun localScorePreviewPlaysRealBackingAndSeeksLyrics() {
        val data = ChengduSampleData.load(context)
        assertEquals("成都", data.title)
        assertEquals(1683, data.reference.notes.size)
        assertTrue(data.lyrics.size >= 40)
        val phrases = buildPitchDisplayPhrases(buildKaraokeGuide(data.reference.notes), data.lyrics)
        assertNotEquals(pitchDisplayPhraseAt(phrases, 18_560)?.range, pitchDisplayPhraseAt(phrases, 92_000)?.range)
        composeRule.onNodeWithText("先看谱面").performClick()
        composeRule.onNodeWithText("成都 · 谱面预览").assertIsDisplayed()
        composeRule.onNodeWithTag("singing-pitch-canvas").assertIsDisplayed()
        screenshot("chengdu-preview-first-phrase.png")
        composeRule.onNodeWithText("播放伴奏").performClick()
        composeRule.waitUntil(10_000) { composeRule.onAllNodesWithText("暂停试听").fetchSemanticsNodes().isNotEmpty() }
        android.os.SystemClock.sleep(500)
        composeRule.onNodeWithText("暂停试听").performClick()
        composeRule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
            .performSemanticsAction(SemanticsActions.SetProgress) { it(92_000f) }
        composeRule.onNodeWithText("92 / 328 秒").assertIsDisplayed()
        composeRule.onNodeWithTag("current-lyric").assertIsDisplayed()
        screenshot("chengdu-preview.png")
        composeRule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
            .performSemanticsAction(SemanticsActions.SetProgress) { it(171_000f) }
        composeRule.onNodeWithText("171 / 328 秒").assertIsDisplayed()
        screenshot("chengdu-preview-low-phrase.png")
    }

    @Test fun previewTuningChangesTargetDuringPlaybackAndSurvivesReturningToPreview() {
        composeRule.onNodeWithText("先看谱面").performClick()
        val original = composeRule.onNodeWithTag("target-pitch-label").fetchSemanticsNode().config
            .getOrElse(androidx.compose.ui.semantics.SemanticsProperties.Text) { emptyList() }.joinToString()
        composeRule.onNodeWithTag("pitch-up").performClick()
        composeRule.onNodeWithText("+1 半音").assertIsDisplayed()
        val shifted = composeRule.onNodeWithTag("target-pitch-label").fetchSemanticsNode().config
            .getOrElse(androidx.compose.ui.semantics.SemanticsProperties.Text) { emptyList() }.joinToString()
        assertNotEquals(original, shifted)
        composeRule.onNodeWithTag("speed-down").performClick()
        composeRule.onNodeWithText("0.9×").assertIsDisplayed()
        composeRule.onNodeWithText("播放伴奏").performClick()
        composeRule.waitUntil(10_000) { composeRule.onAllNodesWithText("暂停试听").fetchSemanticsNodes().isNotEmpty() }
        composeRule.onNodeWithTag("pitch-down").performClick()
        composeRule.onNodeWithText("原调").assertIsDisplayed()
        composeRule.onNodeWithText("暂停试听").performClick()
        composeRule.onNodeWithText("返回试唱").performClick()
        composeRule.onNodeWithText("先看谱面").performClick()
        composeRule.onNodeWithText("0.9×").assertIsDisplayed()
        composeRule.onNodeWithTag("speed-reset").performClick()
        composeRule.onNodeWithText("1.0×").assertIsDisplayed()
        screenshot("chengdu-tuning-preview.png")
    }

    private fun screenshot(name: String) {
        val bitmap = instrumentation.uiAutomation.takeScreenshot()
        File(context.getExternalFilesDir(null), name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
