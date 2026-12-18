package com.vocaease.patient.feature.update

import android.os.Build
import com.vocaease.patient.BuildConfig
import com.vocaease.patient.core.network.ApiEnvelope
import com.vocaease.patient.core.network.NetworkModule
import com.vocaease.patient.core.network.apiJson
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.time.OffsetDateTime
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

@Serializable
data class AppReleaseDto(
    val id: String,
    @SerialName("application_id") val applicationId: String,
    val channel: String,
    @SerialName("version_code") val versionCode: Long,
    @SerialName("version_name") val versionName: String,
    val notes: String,
    @SerialName("min_sdk") val minSdk: Int,
    val size: Long,
    val sha256: String,
    @SerialName("download_url") val downloadUrl: String,
    @SerialName("expires_at") val expiresAt: String,
) {
    fun validate(applicationId: String, channel: String, installedVersion: Long, sdk: Int) {
        require(this.applicationId == applicationId && this.channel == channel) { "更新包与当前应用渠道不匹配" }
        require(versionCode > installedVersion && minSdk in 29..sdk) { "更新包版本或系统要求不匹配" }
        require(id.matches(Regex("[0-9a-fA-F-]{36}"))) { "更新版本标识无效" }
        require(size in 1..256L * 1024 * 1024 && sha256.matches(Regex("[0-9a-f]{64}"))) { "更新包校验信息无效" }
        require(versionName.isNotBlank() && versionName.length <= 64 && notes.length <= 4000) { "更新说明无效" }
        OffsetDateTime.parse(expiresAt)
    }
}

@Serializable
private data class LatestReleaseDto(val release: AppReleaseDto?)

class AppUpdateRepository(
    baseUrl: String,
    private val applicationId: String,
    private val channel: String,
    private val installedVersion: Long,
    private val sdk: Int = Build.VERSION.SDK_INT,
    private val allowHttp: Boolean = BuildConfig.DEBUG,
    private val client: OkHttpClient = NetworkModule.createHttpClient().newBuilder()
        .followSslRedirects(false).callTimeout(20, TimeUnit.MINUTES).readTimeout(30, TimeUnit.SECONDS).build(),
) {
    private val base: HttpUrl = baseUrl.toHttpUrl()
    private val activeDownload = AtomicReference<Call?>()

    suspend fun latest(): AppReleaseDto? = withContext(Dispatchers.IO) {
        val url = requireNotNull(base.resolve("api/v1/app-updates/latest/")).newBuilder()
            .addQueryParameter("application_id", applicationId)
            .addQueryParameter("channel", channel)
            .addQueryParameter("version_code", installedVersion.toString())
            .addQueryParameter("sdk", sdk.toString()).build()
        client.newCall(Request.Builder().url(checkedUrl(url.toString())).build()).execute().use { response ->
            if (!response.isSuccessful) throw IOException("检查更新失败（${response.code}）")
            val body = response.body ?: throw IOException("更新服务响应为空")
            val source = body.source()
            source.request(64 * 1024 + 1L)
            if (source.buffer.size > 64 * 1024) throw IOException("更新服务响应异常")
            val envelope = apiJson.decodeFromString(ApiEnvelope.serializer(LatestReleaseDto.serializer()), source.readUtf8())
            if (envelope.code != "ok") throw IOException("更新服务暂时不可用")
            envelope.data.release?.also { it.validate(applicationId, channel, installedVersion, sdk) }
        }
    }

    suspend fun download(release: AppReleaseDto, target: File, onProgress: (Int) -> Unit) = withContext(Dispatchers.IO) {
        release.validate(applicationId, channel, installedVersion, sdk)
        val url = checkedUrl(release.downloadUrl)
        val temporary = File(target.parentFile, "${release.id}.part")
        val call = client.newCall(Request.Builder().url(url).build())
        check(activeDownload.compareAndSet(null, call)) { "正在下载更新" }
        var complete = false
        try {
            call.execute().use { response ->
                if (!response.isSuccessful) throw IOException("下载失败（${response.code}），请重试")
                val body = response.body ?: throw IOException("安装包内容为空")
                if (body.contentLength() != -1L && body.contentLength() != release.size) throw IOException("安装包大小不匹配")
                val digest = MessageDigest.getInstance("SHA-256")
                var received = 0L
                var lastProgress = -1
                body.byteStream().use { input ->
                    temporary.outputStream().buffered().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            received += count
                            if (received > release.size) throw IOException("安装包大小超出预期")
                            digest.update(buffer, 0, count)
                            output.write(buffer, 0, count)
                            val progress = (received * 100 / release.size).toInt()
                            if (progress != lastProgress) { onProgress(progress); lastProgress = progress }
                        }
                    }
                }
                val hash = digest.digest().joinToString("") { "%02x".format(it) }
                if (received != release.size || hash != release.sha256) throw IOException("安装包完整性校验失败，请重新下载")
            }
            currentCoroutineContext().ensureActive()
            if (target.exists() && !target.delete()) throw IOException("无法替换已下载的安装包")
            if (!temporary.renameTo(target)) throw IOException("无法保存安装包")
            complete = true
        } finally {
            activeDownload.compareAndSet(call, null)
            if (!complete) temporary.delete()
        }
    }

    fun cancelDownload() { activeDownload.get()?.cancel() }

    private fun checkedUrl(value: String): HttpUrl {
        val url = requireNotNull(base.resolve(value)) { "更新地址无效" }
        require(url.isHttps || allowHttp) { "更新地址必须使用 HTTPS" }
        require(url.username.isEmpty() && url.password.isEmpty()) { "更新地址无效" }
        return url
    }
}
