package com.vocaease.patient.sample

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.WindowManager
import android.widget.VideoView
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.vocaease.patient.VocaEaseApplication
import com.vocaease.patient.core.media.*
import com.vocaease.patient.core.network.dto.*
import com.vocaease.patient.feature.training.*
import com.vocaease.patient.ui.theme.VocaEaseTheme
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.Json
import org.json.JSONObject

/** 仅调试包提供的离线样例；不创建账号、生产会话或上传任务。 */
class ChengduSampleActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            VocaEaseTheme {
                RecordingSystemChrome(window)
                ChengduSample()
            }
        }
    }
}

internal data class ChengduSampleData(
    val title: String,
    val durationMs: Long,
    val binding: PlaybackBindingDto,
    val reference: ReferencePitchDto,
    val lyrics: List<LyricLineDto>,
) {
    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        fun load(context: Context): ChengduSampleData {
            val root = JSONObject(context.assets.open("chengdu-sample/sample.json").bufferedReader().use { it.readText() })
            require(root.getLong("alignment_offset_ms") == 0L) { "样例音轨尚未完成零偏移校准" }
            val reference = json.decodeFromString<ReferencePitchDto>(root.getJSONObject("reference").toString())
            require(reference.status == "ready" && reference.notes.isNotEmpty())
            val lines = root.getJSONArray("lyrics")
            val assets = root.getJSONObject("assets")
            return ChengduSampleData(root.getString("title"), root.getLong("duration_ms"),
                PlaybackBindingDto(sourceAssetId = assets.getJSONObject("source").getString("id"),
                    accompanimentAssetId = assets.getJSONObject("accompaniment").getString("id"),
                    referenceVersion = reference.version, alignmentVerified = true, accompanimentOffsetMs = 0),
                reference, (0 until lines.length()).map { i ->
                    val line = lines.getJSONObject(i)
                    LyricLineDto(line.getLong("time_ms"), line.getString("text"))
                })
        }
    }
}

@Composable
private fun ChengduSample() {
    val context = LocalContext.current
    val data by produceState<Result<ChengduSampleData>?>(null) {
        value = withContext(Dispatchers.IO) { runCatching { ChengduSampleData.load(context) } }
    }
    var page by remember { mutableStateOf("home") }
    var generation by remember { mutableIntStateOf(0) }
    var saved by remember { mutableStateOf<File?>(null) }
    var tuning by remember { mutableStateOf(PlaybackTuning()) }
    var permissionError by remember { mutableStateOf(false) }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result[Manifest.permission.CAMERA] == true && result[Manifest.permission.RECORD_AUDIO] == true) {
            generation++; page = "record"
        } else permissionError = true
    }
    val song = data?.getOrNull()
    val updates = (context.applicationContext as VocaEaseApplication).container.appUpdates
    updates?.let { com.vocaease.patient.feature.update.AppUpdateHost(it, page == "home") }
    if (page != "home" && page != "record") BackHandler { page = "home" }
    when {
        song == null -> SampleColumn {
            Text(if (data == null) "正在准备《成都》…" else "尚未准备《成都》的样例资源", color = Color.White)
        }
        page == "preview" -> SamplePreview(song, tuning, { tuning = it }) { page = "home" }
        page == "record" -> key(generation) {
            SampleRecording(song, generation, tuning, { tuning = it }, { page = "home" }, { generation++ }, { file -> saved = file; page = "saved" })
        }
        page == "saved" -> SampleColumn {
            Text("已保存本次演唱", color = Color.White, fontSize = 24.sp)
            Text("录制保存在本机，可直接回看。", color = Color(0xFF95ADA0))
            saved?.let { file ->
                AndroidView(factory = { VideoView(it).apply {
                    setVideoPath(file.absolutePath)
                    setMediaController(android.widget.MediaController(it))
                    setOnPreparedListener { start() }
                } }, modifier = Modifier.fillMaxWidth().weight(1f))
            }
            Button(onClick = { page = "home" }) { Text("返回试唱") }
        }
        else -> SampleColumn {
            Text("成都", color = Color.White, fontSize = 32.sp)
            Text("试唱样例", color = Color(0xFF95ADA0), fontSize = 18.sp)
            updates?.let { manager ->
                val updateState by manager.state.collectAsState()
                TextButton(onClick = {
                    if (updateState.phase == com.vocaease.patient.feature.update.UpdatePhase.DOWNLOADING) manager.showAvailableUpdate()
                    else manager.check()
                }, enabled = updateState.phase != com.vocaease.patient.feature.update.UpdatePhase.CHECKING) {
                    Text(if (updateState.phase == com.vocaease.patient.feature.update.UpdatePhase.DOWNLOADING) "查看下载进度"
                        else "检查更新 · ${manager.installedVersion}")
                }
                if (updateState.release == null) updateState.message?.let { Text(it, color = Color(0xFF95ADA0)) }
            }
            Text("跟随音符横条演唱，唱准的部分会点亮。可以随时暂停休息、继续或保存已录部分。", color = Color.White)
            Button(onClick = { page = "preview" }, modifier = Modifier.fillMaxWidth()) { Text("先看谱面") }
            Button(onClick = {
                val granted = listOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
                    .all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }
                if (granted) { generation++; page = "record" }
                else permissions.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO))
            }, modifier = Modifier.fillMaxWidth()) { Text("开始试唱") }
            if (permissionError) Text("请允许相机和麦克风权限后开始录制。", color = Color(0xFFFFB4AB))
        }
    }
}

@Composable
private fun SampleColumn(spacing: androidx.compose.ui.unit.Dp = 20.dp, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().background(Color(0xFF06100B)).safeDrawingPadding().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(spacing, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally, content = content)
}

@Composable
private fun SamplePreview(data: ChengduSampleData, initialTuning: PlaybackTuning,
    onTuningChanged: (PlaybackTuning) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val playback = remember { SamplePlayback(context, data, initialTuning) }
    val scope = rememberCoroutineScope()
    var position by remember { mutableLongStateOf(data.reference.notes.first().startMs + 100) }
    val playbackState by playback.playbackState.collectAsState()
    val tuning by playback.tuning.collectAsState()
    var tuningError by remember { mutableStateOf(false) }
    LaunchedEffect(playback) {
        playback.seek(position)
        while (isActive) { position = playback.currentPositionMillis; delay(32) }
    }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(playback, owner) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) scope.launch { playback.pause() } }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer); playback.stop() }
    }
    SampleColumn(spacing = 12.dp) {
        Text("成都 · 谱面预览", color = Color.White, fontSize = 24.sp)
        Text(if (tuningError) "调整失败，已保留原设置" else "自动生成的谱面初稿，可先试听核对", color = Color(0xFF95ADA0), fontSize = 12.sp)
        SingingPitchTimeline(RecordingUiState(
            lyrics = LyricsState.Ready(data.lyrics),
            tuning = tuning,
            referencePitch = ReferencePitchState.Ready(requireNotNull(data.reference.version), data.reference.notes),
            playbackPositionMillis = position, recordingState = RecordingState.Recording(0, 0),
            playbackAnchors = listOf(PlaybackAnchor(0, 0, SongPlaybackMode.ACCOMPANIMENT, true, 0)),
        ), Modifier.fillMaxWidth().height(230.dp))
        PlaybackTuningControls(tuning, { value -> scope.launch {
            tuningError = !playback.setTuning(value)
            if (!tuningError) onTuningChanged(playback.tuning.value)
        } })
        RecordingLyrics(LyricsState.Ready(data.lyrics), position, {})
        Slider(value = position.toFloat(), valueRange = 0f..data.durationMs.toFloat(),
            onValueChange = { value -> position = value.toLong(); scope.launch { playback.seek(position) } })
        Text("${position / 1000} / ${data.durationMs / 1000} 秒", color = Color(0xFF95ADA0))
        Button(onClick = { scope.launch { if (playbackState is PreviewState.Playing) playback.pause() else playback.resume() } }) {
            Text(if (playbackState is PreviewState.Playing) "暂停试听" else "播放伴奏")
        }
        TextButton(onClick = onBack) { Text("返回试唱") }
    }
}

@Composable
private fun SampleRecording(data: ChengduSampleData, generation: Int, initialTuning: PlaybackTuning,
    onTuningChanged: (PlaybackTuning) -> Unit, onBack: () -> Unit, onRestart: () -> Unit, onSaved: (File) -> Unit) {
    val context = LocalContext.current
    val activity = context as ChengduSampleActivity
    val lifecycleOwner = LocalLifecycleOwner.current
    val container = (context.applicationContext as VocaEaseApplication).container
    val scope = rememberCoroutineScope()
    val preview = remember { PreviewView(context).apply { scaleType = PreviewView.ScaleType.FILL_CENTER } }
    val playback = remember { SamplePlayback(context, data, initialTuning) }
    var savedFile by remember { mutableStateOf<File?>(null) }
    val takeId = remember { UUID.randomUUID().toString() }
    val coordinator = remember {
        DefaultRecordingCoordinator(
            container.recordingCaptureFactory.create(context, lifecycleOwner, preview.surfaceProvider) { preview.viewPort },
            playback, System::nanoTime, PrivateRecordingTempFiles(context),
            publisher = RecordingArtifactPublisher { _, video, _, _, active, _ ->
                check(active())
                val directory = File(context.filesDir, "chengdu-sample/takes").apply { mkdirs() }
                val target = File(directory, "$takeId.mp4")
                try {
                    withContext(Dispatchers.IO) { video.copyTo(target); target.setReadable(false, false); target.setReadable(true, true) }
                    check(active())
                    withContext(Dispatchers.Main.immediate) { savedFile = target }
                } catch (error: Exception) { target.delete(); throw error }
            },
            persistMetadata = { _, metadata -> withContext(Dispatchers.IO) {
                val directory = File(context.filesDir, "chengdu-sample/playback").apply { mkdirs() }
                File(directory, "$takeId.json").writeText(Json.encodeToString(PlaybackMetadata.serializer(), metadata))
            } },
        )
    }
    val store = remember { object : ViewModelStoreOwner { override val viewModelStore = ViewModelStore() } }
    val factory = remember { viewModelFactory { initializer {
        RecordingViewModel("chengdu-sample-$generation", coordinator, object : RecordingDraftGateway {
            override suspend fun load(draftId: String) = RecordingDraftInfo(draftId, data.title, data.durationMs, songId = "chengdu-sample")
            override suspend fun acknowledgeHandoff(draftId: String) = Unit
            override suspend fun markInterrupted(draftId: String, reason: RecordingInterruption, durationMillis: Long) = Unit
            override suspend fun discard(draftId: String) {
                savedFile?.let { file -> withContext(Dispatchers.IO) { check(!file.exists() || file.delete()) } }
                savedFile = null
                withContext(Dispatchers.IO) { File(context.filesDir, "chengdu-sample/playback/$takeId.json").delete() }
            }
        }, countdownTick = { delay(1000) }, dispatcher = Dispatchers.Main.immediate,
            referenceRepository = ReferencePitchRepository { _, _ -> data.reference },
            lyricsRepository = LyricsRepository { SongLyricsDto(data.lyrics) })
    } } }
    val model: RecordingViewModel = viewModel(viewModelStoreOwner = store, factory = factory)
    val state by model.state.collectAsState()
    val environment = remember {
        RecordingEnvironmentInterruptionCoordinator(scope, Dispatchers.Main.immediate, AndroidRecordingAudioFocus(context)) { reason ->
            if (reason == RecordingInterruption.AUDIO) model.onAudioFocusLost() else model.onHostStopped()
        }
    }
    LaunchedEffect(model) { environment.startAndAwaitReady(); model.start() }
    LaunchedEffect(state.navigateReviewDraftId) {
        if (state.navigateReviewDraftId != null) savedFile?.let(onSaved)
    }
    DisposableEffect(model, lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) environment.onHostStopped() }
        lifecycleOwner.lifecycle.addObserver(observer)
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            environment.close()
            model.disposeRoute()
            store.viewModelStore.clear()
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }
    BackHandler { scope.launch { model.requestExit() } }
    Box(Modifier.fillMaxSize().background(Color(0xFF06100B)).safeDrawingPadding()) {
        RecordingScreen(state, { AndroidView(factory = { preview }, modifier = Modifier.fillMaxSize()) },
            onStop = { scope.launch { model.stop() } }, onClose = { scope.launch { model.requestExit() } },
            onModeChange = { scope.launch { model.switchMode(it) } },
            onTuningChange = { value -> scope.launch { model.setTuning(value); onTuningChanged(model.state.value.tuning) } },
            onConfirmExit = { scope.launch { if (model.confirmExit()) onBack() } },
            onCancelExit = { scope.launch { model.cancelExit() } },
            onPauseToggle = { scope.launch { model.togglePause() } },
            onRequestRestart = { scope.launch { model.requestRestart() } },
            onConfirmRestart = { scope.launch { if (model.confirmRestart()) onRestart() } },
            onCancelRestart = { scope.launch { model.cancelRestart() } })
    }
}

private class SamplePlayback(context: Context, data: ChengduSampleData, initialTuning: PlaybackTuning = PlaybackTuning()) : RecordingPlayback {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val engine = ExoPreviewEngine(context)
    private val stopped = AtomicBoolean()
    private var wanted = false
    private var onEnded: () -> Unit = {}
    override val playbackBinding = data.binding
    override val activeMode = MutableStateFlow(SongPlaybackMode.ACCOMPANIMENT)
    override val playbackState = MutableStateFlow<PreviewState>(PreviewState.Buffered)
    override val tuning = MutableStateFlow(PlaybackTuning())
    override suspend fun setTuning(value: PlaybackTuning): Boolean {
        if (stopped.get() || !engine.setTuning(value)) return false
        tuning.value = value
        return true
    }
    override val currentPositionMillis get() = engine.currentPositionMillis
    init {
        engine.setListener { event ->
            if (!stopped.get()) when (event) {
                PreviewEngineEvent.Ready -> { playbackState.value = PreviewState.Buffered; if (wanted) engine.play() }
                PreviewEngineEvent.Buffering -> playbackState.value = PreviewState.Buffering
                is PreviewEngineEvent.PlayingChanged -> playbackState.value = if (event.isPlaying) PreviewState.Playing else PreviewState.Buffered
                PreviewEngineEvent.Ended -> { playbackState.value = PreviewState.Ended; onEnded() }
                else -> playbackState.value = PreviewState.Idle
            }
        }
        engine.load("asset:///chengdu-sample/accompaniment.mp3")
        scope.launch { setTuning(initialTuning) }
    }
    suspend fun seek(position: Long) = withContext(Dispatchers.Main.immediate) { engine.seekTo(position) }
    override fun play() { if (!stopped.get()) { wanted = true; engine.play() } }
    override suspend fun pause(): Boolean = withContext(Dispatchers.Main.immediate) {
        if (stopped.get()) false else { wanted = false; engine.pauseAndAwait(); playbackState.value = PreviewState.Buffered; true }
    }
    override suspend fun resume(): Boolean = withContext(Dispatchers.Main.immediate) {
        if (stopped.get()) false else { play(); true }
    }
    override suspend fun switchMode(mode: SongPlaybackMode): Boolean = withContext(Dispatchers.Main.immediate) {
        if (stopped.get()) false else {
            val position = currentPositionMillis
            activeMode.value = mode
            engine.load("asset:///chengdu-sample/${if (mode == SongPlaybackMode.ORIGINAL) "source" else "accompaniment"}.mp3")
            engine.seekTo(position)
            true
        }
    }
    override fun stop() {
        if (stopped.compareAndSet(false, true)) scope.launch { engine.releaseAndAwait(); scope.cancel() }
    }
    override fun setOnEnded(listener: () -> Unit) { onEnded = listener }
}
