package com.vocaease.patient.feature.training
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import android.graphics.Bitmap
import java.io.File
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.test.platform.app.InstrumentationRegistry
import com.vocaease.patient.core.media.PlaybackAnchor
import com.vocaease.patient.core.media.PlaybackTuning
import com.vocaease.patient.core.media.SongPlaybackMode
import org.junit.Assert.*
import com.vocaease.patient.core.media.PitchSample
import com.vocaease.patient.core.network.dto.ReferenceNoteDto
import org.junit.Rule
import org.junit.Test

class SingingPitchTimelineTest {
    @get:Rule val composeRule=createAndroidComposeRule<ComponentActivity>()
    @Test fun 首音进入视野前按歌曲时钟和调速倒数并在停播时隐藏() {
        val state = mutableStateOf(RecordingUiState(
            referencePitch = ReferencePitchState.Ready("bound", listOf(ReferenceNoteDto(18000, 20000, 69f, 1f))),
            playbackPositionMillis = 2000,
            recordingDurationMillis = 3200,
            recordingState = RecordingState.Recording(1, 0),
            playbackAnchors = listOf(PlaybackAnchor(0, 0, SongPlaybackMode.ACCOMPANIMENT, true, 0)),
        ))
        composeRule.setContent { SingingPitchTimeline(state.value, Modifier.width(362.dp).height(170.dp)) }
        composeRule.onNodeWithText("16 秒后开唱").assertIsDisplayed()
        composeRule.runOnIdle { state.value = state.value.copy(recordingDurationMillis = 8000, tuning = PlaybackTuning(speed = 2f)) }
        composeRule.onNodeWithText("8 秒后开唱").assertIsDisplayed()
        composeRule.runOnIdle { state.value = state.value.copy(switchingMode = true) }
        composeRule.onNodeWithTag("intro-countdown").assertDoesNotExist()
        composeRule.runOnIdle { state.value = state.value.copy(switchingMode = false, playbackPositionMillis = 13801) }
        composeRule.onNodeWithTag("intro-countdown").assertDoesNotExist()
        composeRule.onNodeWithTag("singing-pitch-canvas").assertIsDisplayed()
        composeRule.runOnIdle { state.value = state.value.copy(playbackPositionMillis = 18500) }
        composeRule.onNodeWithTag("intro-countdown").assertDoesNotExist()
        composeRule.onNodeWithText("目标 A4").assertIsDisplayed()
    }

    @Test fun relaxedGuideRewardsFollowingButKeepsTheSungNoteAndDoesNotLightOnSilence() {
        fun note(from: Long, to: Long, midi: Int) = ReferenceNoteDto(from, to, midi.toFloat(), .98f)
        val notes = listOf(
            note(0, 420, 57), note(420, 740, 59), note(740, 980, 60), note(980, 1080, 61),
            note(1080, 1380, 60), note(1380, 1470, 72), note(1470, 1850, 60), note(1850, 2260, 62),
            note(2260, 2690, 64), note(2690, 3100, 62), note(3100, 3620, 60),
            note(3910, 4320, 60), note(4320, 4840, 63), note(4840, 5440, 65), note(5440, 6100, 63),
        )
        fun stateFor(pitch: Float?, frames: Int = 15): RecordingUiState {
            val samples = List(frames) { PitchSample(1500L - (frames - 1 - it) * 50, pitch, if (pitch == null) 0f else .98f) }
            return RecordingUiState(
                referencePitch = ReferencePitchState.Ready("practice", notes),
                playbackPositionMillis = 1500, recordingDurationMillis = 1500,
                recordingState = RecordingState.Recording(0, 0), patientPitch = samples.last(), pitchHistory = samples,
                playbackAnchors = listOf(PlaybackAnchor(0, 0, SongPlaybackMode.ACCOMPANIMENT, true, 0)),
            )
        }
        val state = mutableStateOf(stateFor(277.18f)) // C♯4，距离目标 C4 一个半音
        composeRule.setContent {
            SingingPitchTimeline(state.value, Modifier.width(362.dp).height(196.dp)
                .background(Color(0xFF081910)).padding(12.dp))
        }
        fun screenshot(name: String) {
            val bitmap = composeRule.onNodeWithTag("singing-pitch-timeline").captureToImage().asAndroidBitmap()
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            File(context.cacheDir, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        composeRule.onNodeWithTag("pitch-direction-label").assertTextEquals("唱得很稳")
        composeRule.onNodeWithTag("target-pitch-label").assertTextEquals("目标 C4")
        composeRule.onNodeWithTag("patient-pitch-label").assertTextEquals("当前 C♯4")
        assertTrue(countGreenPixels() > 0)
        screenshot("guide-steady.png")
        composeRule.runOnIdle { state.value = stateFor(293.66f) }
        composeRule.onNodeWithTag("pitch-direction-label").assertTextEquals("很接近了，再唱低一点")
        assertTrue("1000 和 1050 毫秒唱在原音 C♯4 的容差内，应保留该段绿色", countGreenPixels() > 0)
        // 只看 1100 毫秒以后的错音，不应点亮，原谱中的短暂八度误检也不能加分。
        composeRule.runOnIdle { state.value = stateFor(293.66f, frames = 9) }
        composeRule.onNodeWithTag("pitch-direction-label").assertTextEquals("很接近了，再唱低一点")
        assertEquals(0, countGreenPixels())
        screenshot("guide-close.png")
        composeRule.runOnIdle { state.value = stateFor(null) }
        composeRule.onNodeWithTag("patient-pitch-label").assertDoesNotExist()
        assertEquals(0, countGreenPixels())
    }

    @Test fun 合并线内唱准原音能点亮且同一横条其他时刻不会误亮() {
        fun stateFor(start: Long, middlePitch: Float): RecordingUiState {
            val notes = listOf(
                ReferenceNoteDto(79180, 80360, 50f, .98f),
                ReferenceNoteDto(80360, 80580, middlePitch, .992f),
                ReferenceNoteDto(80580, 82620, 50f, .98f),
            )
            val samples = List(5) { PitchSample(start + it * 46L, 164.81f, .99f) } // E3
            val now = samples.last().recordingMs
            return RecordingUiState(
                referencePitch = ReferencePitchState.Ready("ornament", notes),
                playbackPositionMillis = now, recordingDurationMillis = now,
                recordingState = RecordingState.Recording(0, 0), patientPitch = samples.last(), pitchHistory = samples,
                playbackAnchors = listOf(PlaybackAnchor(0, 0, SongPlaybackMode.ACCOMPANIMENT, true, 0)),
            )
        }
        val state = mutableStateOf(stateFor(80380, 50f))
        composeRule.setContent {
            SingingPitchTimeline(state.value, Modifier.width(362.dp).height(196.dp)
                .background(Color(0xFF081910)).padding(12.dp))
        }
        composeRule.onNodeWithTag("pitch-direction-label").assertTextContains("再唱低一点", substring = true)
        assertEquals(0, countGreenPixels())
        // 只更新原谱，合并后的横条相同，也要重新计算反馈。
        composeRule.runOnIdle { state.value = stateFor(80380, 51.89f) }
        composeRule.onNodeWithTag("pitch-direction-label").assertTextEquals("跟上了")
        composeRule.onNodeWithTag("target-pitch-label").assertTextEquals("目标 D3")
        composeRule.onNodeWithTag("patient-pitch-label").assertTextEquals("当前 E3")
        assertTrue(countGreenPixels() > 0)
        val bitmap = composeRule.onNodeWithTag("singing-pitch-timeline").captureToImage().asAndroidBitmap()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        File(context.cacheDir, "guide-raw.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        composeRule.runOnIdle { state.value = stateFor(82000, 51.89f) }
        composeRule.onNodeWithTag("pitch-direction-label").assertTextContains("再唱低一点", substring = true)
        assertEquals(0, countGreenPixels())
    }

    @Test fun sparseReferenceShowsTheSingerInsteadOfAnIncorrectRest() {
        val history = List(3) { PitchSample(900 + it * 50L, 220f, .98f) }
        val state = RecordingUiState(
            totalDurationMillis = 72_000,
            referencePitch = ReferencePitchState.Ready("sparse", listOf(ReferenceNoteDto(17000, 17500, 69f, 1f))),
            playbackPositionMillis = 1000, recordingDurationMillis = 1000,
            recordingState = RecordingState.Recording(0, 0), patientPitch = history.last(), pitchHistory = history,
            playbackAnchors = listOf(PlaybackAnchor(0, 0, SongPlaybackMode.ACCOMPANIMENT, true, 0)),
        )
        composeRule.setContent { SingingPitchTimeline(state, Modifier.width(362.dp).height(170.dp)) }
        composeRule.onNodeWithTag("intro-countdown").assertDoesNotExist()
        composeRule.onNodeWithText("当前 A3").assertIsDisplayed()
        composeRule.onNodeWithText("参考音太少，仅显示你的声音").assertIsDisplayed()
        composeRule.onNodeWithTag("target-pitch-label").assertTextEquals("目标 —")
    }

    @Test fun voiceBelowTargetRangeKeepsItsPitchLabelAndVisibleMarker() {
        val history = listOf(PitchSample(900, 110f, 1f), PitchSample(950, 110f, 1f), PitchSample(1000, 110f, 1f))
        val state = RecordingUiState(
            referencePitch = ReferencePitchState.Ready("bound", listOf(ReferenceNoteDto(0, 3000, 69f, 1f))),
            playbackPositionMillis = 1000,
            recordingDurationMillis = 1000,
            recordingState = RecordingState.Recording(0, 0),
            patientPitch = history.last(),
            pitchHistory = history,
            playbackAnchors = listOf(PlaybackAnchor(0, 0, SongPlaybackMode.ACCOMPANIMENT, true, 0)),
        )
        composeRule.setContent {
            SingingPitchTimeline(state, Modifier.width(362.dp).height(170.dp).background(Color(0xFF0D1B14)))
        }
        composeRule.onNodeWithTag("patient-pitch-label").assertTextEquals("当前 A2")
        val pixels = composeRule.onNodeWithTag("singing-pitch-canvas").captureToImage().toPixelMap()
        val bottom = (pixels.height * .8f).toInt()
        assertTrue("低于谱面音域的人声标记仍应在下边缘可见", (bottom until pixels.height).any { y ->
            (0 until pixels.width).any { x ->
                val color = pixels[x, y]
                color.red > .95f && color.green > .95f && color.blue > .95f
            }
        })
    }
    @Test fun tuningMovesTargetAndOldGreenDoesNotCountAsNewPitch() {
        val history = listOf(PitchSample(1500, 261.63f, 1f), PitchSample(1550, 261.63f, 1f), PitchSample(1600, 261.63f, 1f))
        val state = mutableStateOf(RecordingUiState(referencePitch = ReferencePitchState.Ready("bound", listOf(ReferenceNoteDto(1000, 4000, 60f, 1f))),
            playbackPositionMillis = 1600, recordingDurationMillis = 1600, recordingState = RecordingState.Recording(0, 0),
            patientPitch = history.last(), pitchHistory = history,
            playbackAnchors = listOf(PlaybackAnchor(0, 0, SongPlaybackMode.ACCOMPANIMENT, true, 0))))
        composeRule.setContent { SingingPitchTimeline(state.value, Modifier.width(362.dp).height(170.dp)) }
        composeRule.onNodeWithText("目标 C4").assertIsDisplayed()
        assertTrue(countGreenPixels() > 0)
        composeRule.runOnIdle {
            state.value = state.value.copy(tuning = PlaybackTuning(2),
                playbackAnchors = state.value.playbackAnchors + PlaybackAnchor(1650, 1650, SongPlaybackMode.ACCOMPANIMENT, true, 1, 2))
        }
        composeRule.onNodeWithText("目标 D4").assertIsDisplayed()
        assertEquals(0, countGreenPixels())
        composeRule.runOnIdle {
            val fresh = listOf(PitchSample(1700, 293.66f, 1f), PitchSample(1750, 293.66f, 1f), PitchSample(1800, 293.66f, 1f))
            state.value = state.value.copy(patientPitch = fresh.last(), pitchHistory = history + fresh,
                recordingDurationMillis = 1800, playbackPositionMillis = 1800)
        }
        assertTrue("升调后的正确人声应点亮新目标", countGreenPixels() > 0)
    }
    @Test fun timelineShowsReferenceBlocksAndPatientDot() {
        val state=mutableStateOf(RecordingUiState(referencePitch=ReferencePitchState.Ready("bound",listOf(ReferenceNoteDto(0,1000,57f,1f))),patientPitch=PitchSample(500,220f,1f)))
        composeRule.setContent { SingingPitchTimeline(state.value,Modifier.width(362.dp).height(170.dp)) }
        composeRule.onNodeWithContentDescription("患者实时音高：220 Hz").assertIsDisplayed()
        composeRule.runOnIdle { state.value=state.value.copy(patientPitch=PitchSample(600,null,0f)) }
        composeRule.onNodeWithContentDescription("患者实时音高：静音或不稳定").assertIsDisplayed()
    }
    private fun countGreenPixels(): Int {
        val pixels = composeRule.onNodeWithTag("singing-pitch-canvas").captureToImage().toPixelMap()
        var count = 0
        for (y in 0 until pixels.height) for (x in 0 until pixels.width) {
            val color = pixels[x, y]
            if (color.green > .5f && color.green > color.red * 1.4f && color.green > color.blue * 1.2f) count++
        }
        return count
    }
    private fun saveCanvas(name: String) {
        val bitmap = composeRule.onNodeWithTag("singing-pitch-canvas").captureToImage().asAndroidBitmap()
        val directory = InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null)
        File(requireNotNull(directory), name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    @Test fun passedReferenceWithoutCorrectVoiceStaysGray() {
        val state = RecordingUiState(referencePitch = ReferencePitchState.Ready("bound", listOf(ReferenceNoteDto(0, 1200, 60f, 1f))),
            playbackPositionMillis = 1500, recordingDurationMillis = 1500,
            recordingState = RecordingState.Recording(0, 0), patientPitch = PitchSample(1500, 329.63f, 1f),
            pitchHistory = listOf(PitchSample(1400, 329.63f, 1f), PitchSample(1450, 329.63f, 1f), PitchSample(1500, 329.63f, 1f)),
            playbackAnchors = listOf(PlaybackAnchor(0, 0, SongPlaybackMode.ACCOMPANIMENT, true, 0)))
        composeRule.setContent { SingingPitchTimeline(state, Modifier.width(362.dp).height(170.dp)) }
        composeRule.onNodeWithTag("singing-pitch-canvas").assert(SemanticsMatcher.expectValue(
            SemanticsProperties.StateDescription, "间奏 / 休止"))
        assertEquals("经过参考线不能自动变绿", 0, countGreenPixels())
    }
    @Test fun correctVoiceLightsNoteAndGlowStopsImmediatelyWhenPitchIsWrong() {
        val history = listOf(PitchSample(1500, 261.63f, 1f), PitchSample(1550, 261.63f, 1f), PitchSample(1600, 261.63f, 1f))
        val state = mutableStateOf(RecordingUiState(referencePitch = ReferencePitchState.Ready("bound", listOf(ReferenceNoteDto(1000, 4000, 60.2f, 1f))),
            playbackPositionMillis = 1600, recordingDurationMillis = 1600,
            recordingState = RecordingState.Recording(0, 0), patientPitch = history.last(), pitchHistory = history,
            playbackAnchors = listOf(PlaybackAnchor(0, 0, SongPlaybackMode.ACCOMPANIMENT, true, 0))))
        composeRule.setContent { SingingPitchTimeline(state.value, Modifier.width(362.dp).height(170.dp).background(Color(0xFF08190F))) }
        composeRule.onNodeWithTag("singing-pitch-canvas").assert(SemanticsMatcher.expectValue(
            SemanticsProperties.StateDescription, "跟上旋律，音符点亮"))
        assertTrue("真实命中应有绿色绘制", countGreenPixels() > 0)
        saveCanvas("vocaease-karaoke-hit.png")
        composeRule.runOnIdle {
            val wrong = PitchSample(1700, 329.63f, 1f)
            state.value = state.value.copy(playbackPositionMillis = 1700, recordingDurationMillis = 1700,
                patientPitch = wrong, pitchHistory = history + wrong)
        }
        composeRule.onNodeWithTag("singing-pitch-canvas").assert(SemanticsMatcher.expectValue(
            SemanticsProperties.StateDescription, "跟着亮线唱"))
        saveCanvas("vocaease-karaoke-miss.png")
    }
}
