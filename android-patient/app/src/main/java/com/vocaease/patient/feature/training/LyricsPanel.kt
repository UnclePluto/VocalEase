package com.vocaease.patient.feature.training

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun PreparationLyrics(state: LyricsState, onRetry: () -> Unit, positionMillis: Long = 0) {
    val panelHeight = with(LocalDensity.current) {
        val rows = if (fontScale > 1.3f) 4 else 5
        (22.sp.toDp() + 10.dp) * rows + 20.dp
    }
    Box(
        Modifier.fillMaxWidth().height(if (state is LyricsState.Ready) panelHeight else 76.dp)
            .clip(RoundedCornerShape(22.dp)).background(StudioPanel).testTag("preview-lyrics"),
        contentAlignment = Alignment.Center,
    ) {
        if (state is LyricsState.Ready) {
            val listState = rememberLazyListState()
            val active = state.activeIndex(positionMillis)
            LaunchedEffect(state, active) {
                listState.scrollToItem((active - 1).coerceAtLeast(0))
            }
            LazyColumn(
                modifier = Modifier.fillMaxSize()
                    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                    .drawWithCache {
                        val fade = (12.dp.toPx() / size.height.coerceAtLeast(1f)).coerceAtMost(.45f)
                        val mask = Brush.verticalGradient(
                            0f to Color.Transparent, fade to Color.Black,
                            (1f - fade) to Color.Black, 1f to Color.Transparent,
                        )
                        onDrawWithContent {
                            drawContent()
                            drawRect(mask, blendMode = BlendMode.DstIn)
                        }
                    },
                state = listState,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            ) {
                itemsIndexed(state.lines) { index, line ->
                    val current = active == index
                    Text(
                        line.text.ifBlank { "间奏" }, Modifier.fillMaxWidth().padding(vertical = 5.dp)
                            .then(if (current) Modifier.testTag("preview-current-lyric") else Modifier),
                        color = if (current) StudioAccent else StudioMuted,
                        fontWeight = if (current) FontWeight.Bold else FontWeight.Normal,
                        textAlign = TextAlign.Center, fontSize = 16.sp, lineHeight = 22.sp,
                    )
                }
            }
        } else LyricsStatus(state, onRetry)
    }
}

@Composable
fun RecordingLyrics(state: LyricsState, positionMillis: Long, onRetry: () -> Unit) {
    RecordingLyrics(state, onRetry) { positionMillis }
}

@Composable
internal fun RecordingLyrics(state: LyricsState, onRetry: () -> Unit, positionMillis: () -> Long) {
    if (state !is LyricsState.Ready) {
        LyricsStatus(state, onRetry)
        return
    }
    val index by remember(state, positionMillis) {
        derivedStateOf { state.activeIndex(positionMillis()) }
    }
    fun line(i: Int) = state.lines.getOrNull(i)?.text?.ifBlank { "间奏" }
    // 只更新当前句和前后句，跳转或急速切句时不等待列表滚动。
    LyricWindow(index, line(index - 1), line(index) ?: "前奏", line(index + 1))
}

@Composable
private fun LyricWindow(index: Int, previous: String?, current: String, next: String?) {
    BoxWithConstraints(Modifier.fillMaxSize().testTag("scrolling-recording-lyrics")) {
        val scale = LocalDensity.current.fontScale
        val showPrevious = maxHeight >= 89.dp * scale
        val showNext = maxHeight >= 69.dp * scale
        val small = maxWidth < 320.dp || current.length > 20
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceEvenly) {
            if (showPrevious) PreviewLyric(index - 1, previous)
            Text(
                current,
                modifier = Modifier.fillMaxWidth().testTag("current-lyric"),
                color = StudioAccent, fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center, fontSize = if (small) 19.sp else 22.sp,
                lineHeight = if (small) 23.sp else 26.sp,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            if (showNext) PreviewLyric(index + 1, next)
        }
    }
}

@Composable
private fun PreviewLyric(index: Int, line: String?) {
    Text(
        line.orEmpty(), color = StudioMuted,
        modifier = Modifier.fillMaxWidth().testTag("preview-lyric-$index"),
        textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis,
        fontSize = 14.sp, lineHeight = 18.sp,
    )
}

@Composable
private fun LyricsStatus(state: LyricsState, onRetry: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            when (state) {
                LyricsState.Loading -> "歌词加载中…"
                LyricsState.Failed -> "歌词加载失败"
                else -> "歌词暂未提供"
            },
            color = StudioMuted, fontSize = 14.sp,
        )
        if (state == LyricsState.Failed) TextButton(onClick = onRetry) { Text("重试歌词", color = StudioAccent) }
    }
}
