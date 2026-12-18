package com.vocaease.patient.feature.update

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.util.Locale

@Composable
fun AppUpdateSettings(manager: AppUpdateManager) {
    val state by manager.state.collectAsState()
    Column(Modifier.testTag("app-update-settings")) {
        Text("应用更新", style = MaterialTheme.typography.titleLarge)
        Text("当前版本 ${manager.installedVersion}")
        state.message?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        OutlinedButton(onClick = { manager.check() }, enabled = state.phase != UpdatePhase.CHECKING && state.phase != UpdatePhase.DOWNLOADING) {
            Text(if (state.phase == UpdatePhase.CHECKING) "正在检查更新…" else "检查更新")
        }
        if (state.release != null) TextButton(onClick = manager::showAvailableUpdate) {
            Text(if (state.phase == UpdatePhase.DOWNLOADING) "查看下载进度" else "查看可用更新")
        }
    }
}

/** 仅在首页、个人页和设置页展示弹窗，演唱和保存流程结束后再提示安装。 */
@Composable
fun AppUpdateHost(manager: AppUpdateManager, safeToShow: Boolean, autoCheck: Boolean = true) {
    val state by manager.state.collectAsState()
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val currentSafe by rememberUpdatedState(safeToShow)
    SideEffect { manager.setInstallationAllowed(safeToShow && owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    DisposableEffect(manager, owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) manager.setInstallationAllowed(currentSafe)
            if (event == Lifecycle.Event.ON_PAUSE) manager.setInstallationAllowed(false)
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer); manager.setInstallationAllowed(false) }
    }
    LaunchedEffect(safeToShow, autoCheck) { if (safeToShow && autoCheck) manager.checkAutomatically() }
    val release = state.release
    if (!safeToShow || !state.showPrompt || release == null) return
    AlertDialog(
        onDismissRequest = manager::dismiss,
        title = { Text("发现新版本 ${release.versionName}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(release.notes)
                Spacer(Modifier.height(12.dp))
                Text(String.format(Locale.ROOT, "安装包 %.1f MB", release.size / 1024.0 / 1024.0))
                if (state.phase == UpdatePhase.DOWNLOADING) {
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(progress = { state.progress / 100f }, modifier = Modifier.fillMaxWidth())
                    Text("已下载 ${state.progress}%")
                }
                state.message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            when (state.phase) {
                UpdatePhase.DOWNLOADING -> TextButton(onClick = manager::cancelDownload) { Text("取消下载") }
                UpdatePhase.READY -> TextButton(onClick = { manager.install(context) }, enabled = !state.installing) {
                    Text(if (state.installing) "正在校验…" else "继续安装")
                }
                else -> TextButton(onClick = manager::download) { Text(if (state.phase == UpdatePhase.FAILED) "重新下载" else "下载更新") }
            }
        },
        dismissButton = { TextButton(onClick = manager::dismiss) { Text("稍后更新") } },
    )
}
