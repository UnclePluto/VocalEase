package com.vocaease.patient.feature.update

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AppUpdateRepositoryTest {
    @get:Rule val temporary = TemporaryFolder()
    private val id = "00000000-0000-0000-0000-000000000007"
    private fun descriptor(server: MockWebServer, content: String) = AppReleaseDto(
        id, "com.vocaease.patient", "preview", 7, "1.1.1", "更新优化", 29,
        content.toByteArray().size.toLong(), MessageDigest.getInstance("SHA-256").digest(content.toByteArray()).joinToString("") { "%02x".format(it) },
        server.url("package.apk").toString(), "2099-01-01T00:00:00+00:00",
    )
    private fun repository(server: MockWebServer) = AppUpdateRepository(server.url("/").toString(),
        "com.vocaease.patient", "preview", 6, sdk = 35, allowHttp = true, client = OkHttpClient())

    @Test fun queryUsesCurrentPackageChannelVersionAndSupportsNoUpdate() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"code":"ok","message":"","request_id":"test","data":{"release":null}}"""))
            assertNull(repository(server).latest())
            val request = server.takeRequest()
            assertEquals("com.vocaease.patient", request.requestUrl?.queryParameter("application_id"))
            assertEquals("preview", request.requestUrl?.queryParameter("channel"))
            assertEquals("6", request.requestUrl?.queryParameter("version_code"))
            assertNull(request.getHeader("Authorization"))
        }
    }

    @Test fun completeDownloadIsVerifiedAndRenamedOnlyAfterSuccess() = runBlocking {
        MockWebServer().use { server ->
            val content = "APK fixture content"
            server.enqueue(MockResponse().setBody(content))
            val file = File(temporary.root, "package.apk")
            val progress = mutableListOf<Int>()
            repository(server).download(descriptor(server, content), file) { progress += it }
            assertEquals(content, file.readText())
            assertEquals(100, progress.last())
            assertFalse(File(temporary.root, "$id.part").exists())
        }
    }

    @Test fun wrongHashOrLengthNeverProducesAnInstallableFile() = runBlocking {
        for (wrongSize in listOf(false, true)) MockWebServer().use { server ->
            val content = "APK fixture content"
            server.enqueue(MockResponse().setBody(content))
            val release = descriptor(server, content).let { if (wrongSize) it.copy(size = it.size + 1) else it.copy(sha256 = "0".repeat(64)) }
            val file = File(temporary.root, "invalid.apk")
            try { repository(server).download(release, file) {}; fail("损坏安装包应被拒绝") }
            catch (_: IOException) { }
            assertFalse(file.exists())
            assertFalse(File(temporary.root, "$id.part").exists())
        }
    }

    @Test fun descriptorRejectsWrongPackageChannelVersionAndUnsupportedSdk() {
        MockWebServer().use { server ->
            val good = descriptor(server, "fixture")
            for (invalid in listOf(good.copy(applicationId = "other.app"), good.copy(channel = "stable"),
                good.copy(versionCode = 6), good.copy(minSdk = 36), good.copy(size = 0))) {
                assertThrows(IllegalArgumentException::class.java) { invalid.validate("com.vocaease.patient", "preview", 6, 35) }
            }
        }
    }

    @Test fun oversizedChunkedVersionResponseIsRejected() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setChunkedBody("x".repeat(70_000), 8192))
            try { repository(server).latest(); fail("超大版本响应应被拒绝") }
            catch (_: IOException) { }
        }
    }
}
