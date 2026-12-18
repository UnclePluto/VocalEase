package com.vocaease.patient.feature.training

enum class PermissionReadiness {
    GRANTED,
    DENIED,
    PERMANENTLY_DENIED,
}

enum class PreflightBlocker {
    CAMERA_PERMISSION,
    AUDIO_PERMISSION,
    STORAGE,
    PREVIEW_BUFFER,
    OFFLINE,
    FRONT_CAMERA,
}

data class DeviceReadiness(
    val cameraPermission: PermissionReadiness,
    val audioPermission: PermissionReadiness,
    val availableBytes: Long,
    val durationSeconds: Long,
    val previewBuffered: Boolean,
    val online: Boolean,
    val frontCameraAvailable: Boolean,
    val headphonesConnected: Boolean,
)

data class PreflightResult(
    val blockers: Set<PreflightBlocker>,
    val warning: String?,
    val openSettingsRequired: Boolean,
    val storageShortfallBytes: Long = 0,
) {
    val canStart: Boolean = blockers.isEmpty()
}

object TrainingPreflight {
    private const val MEBIBYTE = 1024L * 1024L
    private const val MIN_STORAGE_BYTES = 512L * MEBIBYTE
    // HD 视频目标 4 Mbps，按 6 Mbps 留设备编码余量，加 AAC 音频，预留录制、封装和加密三份空间。
    private const val ESTIMATED_BYTES_PER_SECOND = (6_000_000L + 128_000L) / 8L * 3L

    fun evaluate(readiness: DeviceReadiness): PreflightResult {
        val required = requiredStorageBytes(readiness.durationSeconds)
        val shortfall = (required - readiness.availableBytes.coerceAtLeast(0L)).coerceAtLeast(0L)
        val blockers = buildSet {
            if (readiness.cameraPermission != PermissionReadiness.GRANTED) add(PreflightBlocker.CAMERA_PERMISSION)
            if (readiness.audioPermission != PermissionReadiness.GRANTED) add(PreflightBlocker.AUDIO_PERMISSION)
            if (shortfall > 0) add(PreflightBlocker.STORAGE)
            if (!readiness.previewBuffered) add(PreflightBlocker.PREVIEW_BUFFER)
            if (!readiness.online) add(PreflightBlocker.OFFLINE)
            if (!readiness.frontCameraAvailable) add(PreflightBlocker.FRONT_CAMERA)
        }
        return PreflightResult(
            blockers = blockers,
            storageShortfallBytes = shortfall,
            warning = if (readiness.headphonesConnected) null else "未检测到耳机，使用扬声器可能产生串音",
            openSettingsRequired = readiness.cameraPermission == PermissionReadiness.PERMANENTLY_DENIED ||
                readiness.audioPermission == PermissionReadiness.PERMANENTLY_DENIED,
        )
    }

    fun requiredStorageBytes(durationSeconds: Long): Long {
        val estimated = if (durationSeconds <= 0) {
            0L
        } else if (durationSeconds > Long.MAX_VALUE / ESTIMATED_BYTES_PER_SECOND) {
            Long.MAX_VALUE
        } else {
            durationSeconds * ESTIMATED_BYTES_PER_SECOND
        }
        return maxOf(MIN_STORAGE_BYTES, estimated)
    }
}
