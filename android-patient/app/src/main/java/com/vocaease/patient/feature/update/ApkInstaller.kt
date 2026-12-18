package com.vocaease.patient.feature.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File
import java.security.MessageDigest

internal object ApkInstaller {
    fun validate(context: Context, file: File, release: AppReleaseDto) {
        val manager = context.packageManager
        val archive = manager.getPackageArchiveInfo(file.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)
            ?: error("无法解析安装包，请重新下载")
        val installed = manager.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        require(archive.packageName == context.packageName && archive.packageName == release.applicationId) { "安装包包名不匹配" }
        require(archive.longVersionCode == release.versionCode && archive.longVersionCode > installed.longVersionCode) { "安装包版本不匹配" }
        require(requireNotNull(archive.applicationInfo).minSdkVersion <= Build.VERSION.SDK_INT) { "当前系统不支持此更新" }
        val expected = installed.signingInfo?.apkContentsSigners?.map { it.toCharsString() }?.toSet()
        val actual = archive.signingInfo?.apkContentsSigners?.map { it.toCharsString() }?.toSet()
        require(!expected.isNullOrEmpty() && actual == expected) { "安装包签名与当前应用不一致" }
        require(file.length() == release.size) { "安装包大小不匹配" }
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        require(digest.digest().joinToString("") { "%02x".format(it) } == release.sha256) { "安装包完整性校验失败" }
    }

    fun open(context: Context, file: File): Boolean {
        if (!context.packageManager.canRequestPackageInstalls()) {
            context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return false
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates.files", file)
        context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
        return true
    }
}
