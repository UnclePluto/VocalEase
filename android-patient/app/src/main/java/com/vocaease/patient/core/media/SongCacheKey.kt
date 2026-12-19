package com.vocaease.patient.core.media

import com.vocaease.patient.core.security.ChunkedAesGcmFileStore
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

// 对应服务端 build_object_key 和七牛 insertOnly。只对不可覆盖的曲库对象忽略签名。
// 未知路径、处理参数、用户录制和可变的本地存储一律走原播放路径。
private val immutableTrack = Regex("/[A-Za-z0-9_-]+/song_(source|accompaniment)/[0-9]{4}/[0-9]{2}/[0-9]{2}/[0-9a-f]{32}")

internal fun songCacheKey(scopeHash: String, url: String): String? {
    val uri = url.toHttpUrlOrNull() ?: return null
    if (scopeHash.isBlank() || !uri.isHttps || !immutableTrack.matches(uri.encodedPath) ||
        uri.querySize != 2 || uri.queryParameter("token").isNullOrBlank() ||
        uri.queryParameter("e")?.toLongOrNull() == null
    ) return null
    return ChunkedAesGcmFileStore.sha256("$scopeHash|${uri.host}|${uri.port}|${uri.encodedPath}")
}
