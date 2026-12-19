package com.vocaease.patient.feature.profile

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.util.UnstableApi
import com.vocaease.patient.core.media.CachedSong
import com.vocaease.patient.core.media.SongAudioCache
import com.vocaease.patient.core.media.SongCacheIndex
import com.vocaease.patient.ui.theme.*
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
internal fun SongCacheScreen(scopeHash: String, active: () -> Boolean, onBack: () -> Unit) {
    val app = LocalContext.current.applicationContext
    var songs by remember(scopeHash) { mutableStateOf<List<CachedSong>?>(null) }
    var confirm by remember(scopeHash) { mutableStateOf<CachedSong?>(null) }
    var removing by remember(scopeHash) { mutableStateOf<String?>(null) }
    var reload by remember(scopeHash) { mutableIntStateOf(0) }
    var error by remember(scopeHash) { mutableStateOf<String?>(null) }
    LaunchedEffect(scopeHash, reload) {
        val id = removing
        error = null
        try {
            val result = withContext(Dispatchers.IO) {
                check(active())
                val index = SongCacheIndex(SongAudioCache.get(app), scopeHash)
                if (id != null) index.remove(id)
                index.list()
            }
            if (active()) songs = result
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            error = if (id == null) "读取失败，请重试" else "删除失败，请刷新后重试"
        } finally {
            removing = null
        }
    }

    Column(Modifier.fillMaxSize().background(AppBackground).padding(horizontal = 20.dp)) {
        Box(Modifier.fillMaxWidth().height(58.dp), contentAlignment = Alignment.Center) {
            TextButton(onClick = onBack, modifier = Modifier.align(Alignment.CenterStart)) {
                Text("‹  返回", color = BrandForest, fontSize = 16.sp)
            }
            Text("歌曲缓存", color = TextPrimary, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        }
        val rows = songs
        if (rows != null) {
            Column(Modifier.fillMaxWidth().background(BrandForest, RoundedCornerShape(22.dp)).padding(20.dp)) {
                Text("本机已缓存 ${rows.size} 首", color = AppSurfaceVariant, fontSize = 14.sp)
                Text(formatBytes(rows.sumOf { it.bytes }), color = AppWhite, fontSize = 32.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                Text("删除缓存不影响录音、作品和草稿。", color = AppSurfaceVariant, fontSize = 13.sp)
            }
        }
        if (error != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(error.orEmpty(), Modifier.weight(1f), color = TextPrimary)
                TextButton(onClick = { reload++ }) { Text("刷新") }
            }
        } else if (rows == null || rows.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (rows == null) CircularProgressIndicator(color = BrandGreen)
                else Text("点歌后，缓存的歌曲会显示在这里", color = TextSecondary, fontSize = 14.sp)
            }
        }
        if (!rows.isNullOrEmpty()) {
            LazyColumn(
                contentPadding = PaddingValues(vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(rows, key = { it.id }) { song ->
                    Row(
                        Modifier.fillMaxWidth().background(AppWhite, RoundedCornerShape(18.dp))
                            .padding(start = 16.dp, end = 6.dp, top = 12.dp, bottom = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(song.title, color = TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val suffix = if (song.complete) "" else "  ·  部分缓存"
                            Text("${song.artist}  ·  ${formatBytes(song.bytes)}$suffix", color = TextSecondary,
                                fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        TextButton(
                            onClick = { confirm = song }, enabled = removing == null,
                            modifier = Modifier.testTag("remove-cache-${song.id}"),
                        ) {
                            if (removing == song.id) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            else Text("删除", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        }
    }
    confirm?.let { song ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("删除《${song.title}》的缓存？") },
            text = { Text("可释放 ${formatBytes(song.bytes)}。下次点这首歌时将重新下载。") },
            confirmButton = {
                TextButton(onClick = {
                    confirm = null
                    removing = song.id
                    reload++
                }) {
                    Text("删除缓存", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("取消") } },
        )
    }
}

private fun formatBytes(bytes: Long) = when {
    bytes == 0L -> "0 MB"
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024 -> String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0)
    else -> String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024))
}
