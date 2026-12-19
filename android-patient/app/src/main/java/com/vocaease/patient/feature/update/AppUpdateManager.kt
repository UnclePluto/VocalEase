package com.vocaease.patient.feature.update

import android.content.Context
import android.os.StatFs
import com.vocaease.patient.BuildConfig
import java.io.File
import java.time.OffsetDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class UpdatePhase { IDLE, CHECKING, AVAILABLE, DOWNLOADING, READY, FAILED }

data class AppUpdateState(
    val phase: UpdatePhase = UpdatePhase.IDLE,
    val release: AppReleaseDto? = null,
    val progress: Int = 0,
    val showPrompt: Boolean = false,
    val message: String? = null,
    val installing: Boolean = false,
)

class AppUpdateManager(context: Context, baseUrl: String) : AutoCloseable {
    private val app = context.applicationContext
    private val repository = AppUpdateRepository(baseUrl, app.packageName, BuildConfig.UPDATE_CHANNEL, BuildConfig.VERSION_CODE.toLong())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutableState = MutableStateFlow(AppUpdateState())
    val state = mutableState.asStateFlow()
    val installedVersion: String = BuildConfig.VERSION_NAME
    private var autoChecked = false
    private var dismissedRelease: String? = null
    private var checkJob: Job? = null
    private var downloadJob: Job? = null
    private var readyFile: File? = null
    private var installJob: Job? = null
    private var installationAllowed = false

    fun setInstallationAllowed(allowed: Boolean) { installationAllowed = allowed }

    fun checkAutomatically() {
        if (autoChecked) return
        autoChecked = true
        check(manual = false)
    }

    fun check(manual: Boolean = true) {
        if (checkJob?.isActive == true || downloadJob?.isActive == true || installJob?.isActive == true) return
        mutableState.update { it.copy(phase = UpdatePhase.CHECKING, message = null) }
        checkJob = scope.launch {
            try {
                val release = repository.latest()
                val cached = readyFile?.takeIf { release?.id == state.value.release?.id && it.isFile }
                readyFile = cached
                mutableState.value = AppUpdateState(
                    phase = if (release == null) UpdatePhase.IDLE else if (cached != null) UpdatePhase.READY else UpdatePhase.AVAILABLE,
                    release = release, showPrompt = release != null && (manual || release.id != dismissedRelease),
                    message = if (manual && release == null) "已是最新版本" else null,
                )
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                mutableState.update { it.copy(phase = UpdatePhase.FAILED, message = if (manual) failure.message ?: "检查更新失败，请重试" else null) }
            }
        }
    }

    fun dismiss() {
        dismissedRelease = state.value.release?.id
        mutableState.update { it.copy(showPrompt = false) }
    }

    fun showAvailableUpdate() { mutableState.update { it.copy(showPrompt = it.release != null) } }

    fun download() {
        if (downloadJob?.isActive == true || checkJob?.isActive == true) return
        val selected = state.value.release ?: return
        mutableState.update { it.copy(phase = UpdatePhase.DOWNLOADING, progress = 0, message = null, showPrompt = true) }
        downloadJob = scope.launch {
            try {
                val release = if (OffsetDateTime.parse(selected.expiresAt).isAfter(OffsetDateTime.now())) selected else {
                    repository.latest()?.takeIf { it.id == selected.id } ?: error("发布版本已变化，请重新检查更新")
                }
                val directory = File(app.cacheDir, "app-updates").apply { mkdirs() }
                withContext(Dispatchers.IO) {
                    directory.listFiles()?.filter { it.isFile && (it.extension == "apk" || it.extension == "part") }
                        ?.forEach { it.delete() }
                }
                readyFile = null
                require(StatFs(directory.absolutePath).availableBytes > release.size + 10 * 1024 * 1024) { "存储空间不足，请清理后重试" }
                val target = File(directory, "${release.id}.apk")
                repository.download(release, target) { progress -> mutableState.update { it.copy(progress = progress) } }
                try { withContext(Dispatchers.IO) { ApkInstaller.validate(app, target, release) } }
                catch (failure: Exception) { target.delete(); throw failure }
                readyFile = target
                mutableState.update { it.copy(phase = UpdatePhase.READY, release = release, progress = 100, message = null) }
            } catch (failure: Exception) {
                // 中断阻塞中的读取时，OkHttp 也可能先抛出 SocketException。
                if (failure is CancellationException || !isActive) {
                    mutableState.update { it.copy(phase = UpdatePhase.AVAILABLE, progress = 0, message = "下载已取消") }
                    if (failure is CancellationException) throw failure
                    return@launch
                }
                readyFile = null
                mutableState.update { it.copy(phase = UpdatePhase.FAILED, message = failure.message ?: "下载更新失败，请重试") }
            }
        }
    }

    fun cancelDownload() {
        downloadJob?.cancel()
        repository.cancelDownload()
    }

    fun install(context: Context) {
        if (state.value.phase != UpdatePhase.READY || installJob?.isActive == true || !installationAllowed) return
        val file = readyFile ?: return
        val release = state.value.release ?: return
        mutableState.update { it.copy(installing = true) }
        installJob = scope.launch {
            try {
                try { withContext(Dispatchers.IO) { ApkInstaller.validate(app, file, release) } }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) {
                    file.delete()
                    readyFile = null
                    mutableState.update { it.copy(phase = UpdatePhase.FAILED, message = failure.message ?: "安装包校验失败，请重新下载") }
                    return@launch
                }
                if (!installationAllowed) return@launch
                val opened = ApkInstaller.open(context, file)
                mutableState.update { it.copy(message = if (opened) null else "请允许本应用安装更新，返回后点击继续安装") }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                mutableState.update { it.copy(message = failure.message ?: "无法打开安装页面，请重试") }
            } finally { mutableState.update { it.copy(installing = false) } }
        }
    }

    override fun close() {
        scope.cancel()
        repository.cancelDownload()
    }
}
