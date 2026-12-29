package com.nodownload.app.remote

import com.nodownload.app.download.DownloadStatus
import com.nodownload.app.sniffer.DetectedMedia
import com.nodownload.app.sniffer.MediaType

data class RemoteWorkerSettings(
    val enabled: Boolean = false,
    val baseUrl: String = "",
    val token: String = "",
    val defaultTargetRemote: Boolean = false
) {
    fun normalizedBaseUrl(): String {
        val raw = baseUrl.trim().trimEnd('/')
        if (raw.isEmpty()) return ""
        return if (raw.startsWith("http://", ignoreCase = true) || raw.startsWith("https://", ignoreCase = true)) {
            raw
        } else {
            "http://$raw"
        }
    }

    val isConfigured: Boolean
        get() = enabled && normalizedBaseUrl().isNotBlank()

    fun authHeaders(): Map<String, String> {
        val t = token.trim()
        return if (t.isNotEmpty()) mapOf("Authorization" to "Bearer $t") else emptyMap()
    }
}

enum class RemoteErrorKind {
    NONE,
    AUTH_OR_IP_BLOCKED,
    DISK_SPACE,
    NETWORK,
    REMUX,
    UNKNOWN;

    companion object {
        fun fromWire(raw: String?): RemoteErrorKind = when (raw?.trim()?.lowercase()) {
            "auth_or_ip_blocked" -> AUTH_OR_IP_BLOCKED
            "disk_space" -> DISK_SPACE
            "network" -> NETWORK
            "remux" -> REMUX
            "unknown" -> UNKNOWN
            else -> NONE
        }
    }
}

data class RemoteHealth(
    val status: String,
    val version: String,
    val arch: String,
    val outputDir: String,
    val mountHealthy: Boolean,
    val mountError: String? = null,
    val freeSpaceBytes: Long = 0L,
    val totalSpaceBytes: Long = 0L,
    val ffmpegAvailable: Boolean = false,
    val pureGoRemuxEnabled: Boolean = true,
    val activeTasks: Int = 0,
    val libraryCount: Int = 0
)

data class RemoteTask(
    val id: String,
    val title: String,
    val url: String,
    val audioUrl: String? = null,
    val type: MediaType,
    val headers: Map<String, String> = emptyMap(),
    val hasRawM3u8: Boolean = false,
    val qualityLabel: String? = null,
    val status: DownloadStatus,
    val progress: Float = 0f,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = -1L,
    val completedSegments: Int = 0,
    val totalSegments: Int = 0,
    val isAesEncrypted: Boolean = false,
    val isFmp4: Boolean = false,
    val isPrivate: Boolean = false,
    val titleEncB64: String? = null,
    val speedBytesPerSec: Long = 0L,
    val statusDetail: String = "",
    val errorKind: RemoteErrorKind = RemoteErrorKind.NONE,
    val errorMessage: String? = null,
    val outputFileId: String? = null,
    val outputFileName: String? = null,
    val createdAt: Long = 0L,
    val comicSpecJson: String? = null
) {
    val isActive: Boolean
        get() = status == DownloadStatus.QUEUED ||
            status == DownloadStatus.DOWNLOADING ||
            status == DownloadStatus.REMUXING

    val isAuthOrIpBlocked: Boolean
        get() = errorKind == RemoteErrorKind.AUTH_OR_IP_BLOCKED
}

data class RemoteFile(
    val id: String,
    val title: String,
    val fileName: String,
    val sizeBytes: Long,
    val durationMs: Long,
    val width: Int = 0,
    val height: Int = 0,
    val resolutionLabel: String = "",
    val hasThumbnail: Boolean = false,
    val addedAt: Long = 0L,
    val mediaKind: String = "video",
    val pageCount: Int = 0
) {
    val isComic: Boolean
        get() = mediaKind.equals("comic", ignoreCase = true) || fileName.endsWith(".cbz", ignoreCase = true)
}

data class RemoteSubmitResult(
    val task: RemoteTask? = null,
    val alreadyActive: Boolean = false,
    val errorMessage: String? = null
)

data class RemoteVaultInfo(
    val saltBase64: String,
    val fileCount: Int,
    val activeTaskCount: Int,
    val totalEncBytes: Long,
    val freeSpaceBytes: Long
)

data class RemoteVaultEncryptedFile(
    val id: String,
    val encSizeBytes: Long,
    val metaEncB64: String,
    val hasThumbnail: Boolean = false,
    val addedAt: Long
)

data class RemoteVaultVideo(
    val id: String,
    val title: String,
    val sizeBytes: Long,
    val durationMs: Long,
    val width: Int = 0,
    val height: Int = 0,
    val resolutionLabel: String = "",
    val addedAt: Long = 0L,
    val mediaKind: String = "video",
    val pageCount: Int = 0,
    val hasThumbnail: Boolean = false
) {
    val isComic: Boolean
        get() = mediaKind.equals("comic", ignoreCase = true)
}

enum class ComicTransferDirection {
    UPLOAD_TO_REMOTE,
    PULL_TO_LOCAL
}

data class RemoteComicTransferProgress(
    val id: String,
    val title: String,
    val direction: ComicTransferDirection,
    val isPrivate: Boolean,
    val bytesTransferred: Long,
    val totalBytes: Long,
    val speedBytesPerSec: Long = 0L,
    val stageLabel: String = ""
) {
    val progress: Float
        get() = if (totalBytes > 0L) (bytesTransferred.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
}

data class RemoteVaultImportProgressResponse(
    val fileId: String,
    val bytesProcessed: Long,
    val totalBytes: Long,
    val speedBytesPerSec: Long = 0L,
    val done: Boolean = false
)

data class RemoteVaultPullProgress(
    val videoId: String,
    val title: String,
    val bytesCopied: Long,
    val totalBytes: Long,
    val speedBytesPerSec: Long = 0L
) {
    val progress: Float
        get() = if (totalBytes > 0L) (bytesCopied.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
}

object RemoteDownloadPolicy {
    /**
     * Private / incognito browsing tabs never default to remote router storage to preserve
     * the app's strict privacy boundary unless the user explicitly opts in.
     */
    fun shouldDefaultToRemote(settings: RemoteWorkerSettings, isPrivateTab: Boolean): Boolean {
        if (isPrivateTab) return false
        return settings.isConfigured && settings.defaultTargetRemote
    }

    /**
     * Builds a DetectedMedia pointing at the remote worker's Range-capable stream endpoint so
     * pulling a finished video back to the phone (or into Private Vault) reuses local Mp4Downloader.
     */
    fun buildPullToLocalMedia(
        settings: RemoteWorkerSettings,
        file: RemoteFile
    ): DetectedMedia {
        val base = settings.normalizedBaseUrl()
        val streamUrl = "$base/api/v1/files/${file.id}/stream"
        return DetectedMedia(
            url = streamUrl,
            type = MediaType.MP4,
            pageUrl = base,
            pageTitle = file.title,
            headers = settings.authHeaders(),
            contentLength = file.sizeBytes.takeIf { it > 0L }
        )
    }
}
