package com.vocaease.patient.feature.update

import androidx.test.platform.app.InstrumentationRegistry
import com.vocaease.patient.BuildConfig
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class AppUpdateManagerTest {
    @Test fun cancelDuringReadReturnsToAvailableAndAllowsRetry() = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val id = "00000000-0000-0000-0000-000000000018"
        MockWebServer().use { server ->
            server.start()
            val metadata = """
                {"code":"ok","message":"","request_id":"test","data":{"release":{
                  "id":"$id","application_id":"${context.packageName}","channel":"${BuildConfig.UPDATE_CHANNEL}",
                  "version_code":${BuildConfig.VERSION_CODE + 1},"version_name":"test","notes":"test","min_sdk":29,
                  "size":262144,"sha256":"${"0".repeat(64)}","download_url":"/update.apk","expires_at":"2099-01-01T00:00:00Z"
                }}}
            """.trimIndent()
            server.enqueue(MockResponse().setBody(metadata))
            server.enqueue(MockResponse().setBody("x".repeat(262144)).throttleBody(65536, 1, TimeUnit.SECONDS))
            server.enqueue(MockResponse().setResponseCode(503))
            AppUpdateManager(context, server.url("/").toString()).use { manager ->
                withTimeout(10_000) {
                    withContext(Dispatchers.Main) { manager.check() }
                    val update = manager.state.first { it.phase != UpdatePhase.CHECKING }
                    assertEquals(update.message, UpdatePhase.AVAILABLE, update.phase)
                    withContext(Dispatchers.Main) { manager.download() }
                    manager.state.first { it.progress >= 25 }
                    // 等网络诊断预读的 64 KiB 写完，在等待下一块时模拟用户取消。
                    delay(100)
                    withContext(Dispatchers.Main) { manager.cancelDownload() }
                    val cancelled = manager.state.first { it.phase != UpdatePhase.DOWNLOADING }
                    assertEquals("下载已取消", cancelled.message)
                    assertEquals(UpdatePhase.AVAILABLE, cancelled.phase)
                    assertEquals(0, cancelled.progress)
                    assertFalse(File(context.cacheDir, "app-updates/$id.part").exists())
                    assertFalse(File(context.cacheDir, "app-updates/$id.apk").exists())
                    withContext(Dispatchers.Main) { manager.download() }
                    val failed = manager.state.first { it.phase == UpdatePhase.FAILED }
                    assertEquals("下载失败（503），请重试", failed.message)
                }
            }
        }
    }
}
