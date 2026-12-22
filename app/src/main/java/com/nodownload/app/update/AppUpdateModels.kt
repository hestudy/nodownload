package com.nodownload.app.update

import java.io.File

data class ReleaseInfo(
    val tagName: String,
    val versionName: String,
    val title: String,
    val releaseNotes: String,
    val htmlUrl: String,
    val publishedAt: String,
    val apkName: String,
    val apkDownloadUrl: String,
    val apkSizeBytes: Long,
    val sha256Url: String?,
    val expectedSha256: String?
)

sealed interface UpdateUiState {
    data object Idle : UpdateUiState

    data class Checking(val silent: Boolean) : UpdateUiState

    data class UpToDate(
        val currentVersion: String,
        val latestVersion: String,
        val checkedAtMs: Long
    ) : UpdateUiState

    data class UpdateAvailable(
        val release: ReleaseInfo,
        val currentVersion: String
    ) : UpdateUiState

    data class Downloading(
        val release: ReleaseInfo,
        val downloadedBytes: Long,
        val totalBytes: Long,
        val speedBytesPerSec: Long
    ) : UpdateUiState {
        val progressFraction: Float
            get() = if (totalBytes > 0L) {
                (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
            } else {
                0f
            }
    }

    data class Verifying(val release: ReleaseInfo) : UpdateUiState

    data class ReadyToInstall(
        val release: ReleaseInfo,
        val apkFile: File,
        val sha256Verified: Boolean
    ) : UpdateUiState

    data class Error(
        val message: String,
        val release: ReleaseInfo? = null
    ) : UpdateUiState
}

enum class InstallLaunchResult {
    LAUNCHED,
    NEED_UNKNOWN_SOURCES_PERMISSION,
    FAILED
}
