package com.vocaease.patient.feature.catalog

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vocaease.patient.ui.theme.AppBackground
import com.vocaease.patient.ui.theme.AppSurfaceVariant
import com.vocaease.patient.ui.theme.AppWhite
import com.vocaease.patient.ui.theme.BrandForest
import com.vocaease.patient.ui.theme.BrandGreen
import com.vocaease.patient.ui.theme.MinimumTouchTargetSize
import com.vocaease.patient.ui.theme.TextPrimary
import com.vocaease.patient.ui.theme.TextSecondary
import java.util.Locale

@Composable
fun CatalogScreen(
    state: CatalogUiState,
    onSearch: (String) -> Unit,
    onPatientRetry: () -> Unit,
    onRetry: () -> Unit,
    onLoadMore: () -> Unit,
    onSongClick: (CatalogSongUi) -> Unit,
    modifier: Modifier = Modifier,
    downloadSong: suspend (CatalogSongUi) -> Unit = {},
) {
    var selected by remember { mutableStateOf<CatalogSongUi?>(null) }
    var failure by remember(state.keyword) { mutableStateOf<Pair<java.util.UUID, String>?>(null) }
    BackHandler(enabled = selected != null) { selected = null }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { selected = null }
    LaunchedEffect(selected, state.canStartTraining) {
        val song = selected ?: return@LaunchedEffect
        if (!state.canStartTraining) {
            selected = null
            return@LaunchedEffect
        }
        try {
            downloadSong(song)
            ensureActive()
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            if (selected == song) {
                val message = if (error is InsufficientSongSpace) "空间不足，请清理缓存" else "下载失败，点击重试"
                failure = song.id to message
                selected = null
            }
            return@LaunchedEffect
        }
        if (selected == song) {
            selected = null
            onSongClick(song)
        }
    }

    val focus = LocalFocusManager.current
    var searchVisible by remember { mutableStateOf(state.keyword.isNotBlank()) }
    var query by remember(state.keyword) { mutableStateOf(state.keyword) }
    val clearSearch: () -> Unit = {
        focus.clearFocus()
        query = ""
        selected = null
        if (state.keyword.isNotBlank()) onSearch("")
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(AppBackground),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(
            start = 20.dp,
            top = 0.dp,
            end = 20.dp,
            bottom = 20.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            CatalogHeader(
                searchVisible = searchVisible,
                query = query,
                onQueryChange = { query = it },
                onClearSearch = clearSearch,
                onSearchToggle = {
                    selected = null
                    if (searchVisible) clearSearch()
                    searchVisible = !searchVisible
                },
                onSearch = {
                    focus.clearFocus()
                    selected = null
                    query = query.trim()
                    if (query.isNotEmpty() || state.keyword.isNotBlank()) onSearch(query)
                },
            )
        }
        item {
            TreatmentProgressCard(
                progress = state.treatmentProgress,
                status = state.patientStatus,
                errorMessage = state.patientErrorMessage,
                onRetry = onPatientRetry,
            )
        }
        if (state.patientErrorMessage != null && state.treatmentProgress != null) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(state.patientErrorMessage, color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                    Spacer(Modifier.weight(1f))
                    Button(onClick = onPatientRetry, modifier = Modifier.height(MinimumTouchTargetSize)) {
                        Text("重试")
                    }
                }
            }
        }
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp, bottom = 1.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    when {
                        state.errorMessage != null && state.songs.isNotEmpty() -> "上次加载的歌曲"
                        state.keyword.isNotBlank() && state.isLoading -> "正在搜索…"
                        state.keyword.isNotBlank() -> "搜索结果"
                        else -> "全部歌曲"
                    },
                    color = TextPrimary,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                )
                if (state.keyword.isNotBlank() && state.errorMessage == null) {
                    Text(
                        "“${state.keyword}”",
                        modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                        color = TextSecondary,
                        fontSize = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else Spacer(Modifier.weight(1f))
                if (!state.isLoading) Text("${state.totalSongCount} 首", color = TextSecondary, fontSize = 12.sp)
            }
        }
        if (state.isLoading && state.songs.isEmpty()) item {
            Box(Modifier.fillMaxWidth().height(96.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(26.dp).semantics { contentDescription = "正在加载歌曲" })
            }
        }
        if (!state.isLoading && state.errorMessage == null && state.songs.isEmpty() &&
            state.patientStatus != PatientUiStatus.INITIAL
        ) item {
            Column(Modifier.fillMaxWidth().padding(vertical = 18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                val filtering = state.keyword.isNotBlank()
                Text(if (filtering) "没有找到匹配的歌曲或歌手" else "曲库暂时没有歌曲", color = TextSecondary)
                TextButton(onClick = if (filtering) clearSearch else onRetry) {
                    Text(if (filtering) "查看全部歌曲" else "重新加载")
                }
            }
        }
        state.errorMessage?.let { message ->
            item {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(message, color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
                    Button(onClick = onRetry, modifier = Modifier.height(MinimumTouchTargetSize)) {
                        Text("重试")
                    }
                }
            }
        }
        itemsIndexed(state.songs, key = { _, song -> song.id }) { index, song ->
            SongCard(
                song = song,
                coverColor = songCoverColor(index),
                enabled = state.canStartTraining,
                downloading = selected?.id == song.id,
                error = failure?.takeIf { it.first == song.id }?.second,
                onClick = {
                    failure = null
                    selected = song
                },
            )
        }
        if (state.canLoadMore) {
            item {
                Button(
                    onClick = onLoadMore,
                    enabled = !state.isLoadingMore,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(MinimumTouchTargetSize),
                ) {
                    if (state.isLoadingMore) {
                        CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                    } else {
                        Text("加载更多")
                    }
                }
            }
        }
    }
}

@Composable
private fun CatalogHeader(
    searchVisible: Boolean,
    query: String,
    onQueryChange: (String) -> Unit,
    onClearSearch: () -> Unit,
    onSearchToggle: () -> Unit,
    onSearch: () -> Unit,
) {
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text(
                    "VOCAEASE",
                    color = BrandGreen,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    "今天唱什么？",
                    color = TextPrimary,
                    fontSize = 26.sp,
                    lineHeight = 38.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
            Spacer(Modifier.weight(1f))
            if (searchVisible) {
                TextButton(onClick = onSearchToggle, modifier = Modifier.heightIn(min = MinimumTouchTargetSize)) {
                    Text("取消", color = TextPrimary)
                }
            } else IconButton(
                onClick = onSearchToggle,
                modifier = Modifier
                    .size(MinimumTouchTargetSize)
                    .testTag("search-toggle")
                    .semantics {
                        contentDescription = "搜索"
                        role = Role.Button
                    },
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .background(AppSurfaceVariant, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("⌕", color = TextPrimary, fontSize = 22.sp)
                }
            }
        }
        if (searchVisible) {
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    placeholder = { Text("搜索歌曲或歌手") },
                    trailingIcon = {
                        if (query.isNotEmpty()) IconButton(
                            onClick = onClearSearch,
                            modifier = Modifier.semantics { contentDescription = "清空搜索" },
                        ) { Text("×", color = TextPrimary, fontSize = 20.sp) }
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { onSearch() }),
                    modifier = Modifier.weight(1f).testTag("catalog-search"),
                )
                Button(
                    onClick = onSearch,
                    modifier = Modifier.heightIn(min = MinimumTouchTargetSize),
                    colors = ButtonDefaults.buttonColors(containerColor = BrandForest),
                ) { Text("搜索") }
            }
        }
    }
}

@Composable
private fun SongCard(
    song: CatalogSongUi,
    coverColor: Color,
    enabled: Boolean,
    downloading: Boolean,
    error: String?,
    onClick: () -> Unit,
) {
    Card(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 72.dp)
            .testTag("song-card-${song.id}"),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = AppWhite,
            disabledContainerColor = AppWhite.copy(alpha = 0.62f),
        ),
        border = BorderStroke(1.dp, if (downloading) BrandGreen else Color(0xFFDEE8E2)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(50.dp)
                    .background(coverColor, RoundedCornerShape(14.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Text("♪", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.width(13.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    song.title,
                    color = TextPrimary,
                    fontSize = 15.sp,
                    lineHeight = 22.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    error ?: "${song.artist}  ·  ${song.durationSeconds.asDuration()}",
                    color = if (error != null) MaterialTheme.colorScheme.error else TextSecondary,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (downloading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp).testTag("song-loading-${song.id}"),
                    strokeWidth = 2.dp,
                    color = BrandForest,
                    trackColor = AppSurfaceVariant,
                )
                Spacer(Modifier.width(7.dp))
                Text("下载中", color = BrandForest, fontSize = 12.sp)
            } else {
                Text("›", color = TextSecondary, fontSize = 22.sp)
            }
        }
    }
}

private fun Int.asDuration(): String = String.format(Locale.CHINA, "%d:%02d", this / 60, this % 60)

private fun songCoverColor(index: Int): Color = listOf(
    Color(0xFFC65B86),
    Color(0xFF3D8EB5),
    Color(0xFFE67B43),
    Color(0xFF4CA87C),
)[index % 4]
