package com.nodownload.app.download

import com.nodownload.app.sniffer.MediaType
import java.util.Locale
import java.util.UUID

enum class DownloadStatus {
    QUEUED,
    DOWNLOADING,
    PAUSED,
    REMUXING,
    COMPLETED,
    FAILED
}

data class DownloadTask(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val url: String,
    val audioUrl: String? = null,
    val type: MediaType,
    val headers: Map<String, String> = emptyMap(),
    val rawM3u8Text: String? = null,
    val comicSpecJson: String? = null,
    val qualityLabel: String? = null,
    val status: DownloadStatus = DownloadStatus.QUEUED,
    val progress: Float = 0f,                 // 0f..1f
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = -1L,
    val completedSegments: Int = 0,
    val totalSegments: Int = 0,
    val isAesEncrypted: Boolean = false,
    val isFmp4: Boolean = false,
    val isPrivate: Boolean = false,
    val speedBytesPerSec: Long = 0L,
    val statusDetail: String = "等待下载",
    val outputFilePath: String? = null,
    val mediaStoreUri: String? = null,
    val errorMessage: String? = null,
    val createdAt: Long = System.currentTimeMillis()
) {
    val isActive: Boolean
        get() = status == DownloadStatus.QUEUED ||
            status == DownloadStatus.DOWNLOADING ||
            status == DownloadStatus.REMUXING

    val isRemoteComicUpload: Boolean
        get() = type == MediaType.COMIC &&
            !comicSpecJson.isNullOrBlank() &&
            comicSpecJson.contains("\"uploadToRemoteAfterPack\":true")

    val etaSeconds: Long?
        get() {
            if (status != DownloadStatus.DOWNLOADING || speedBytesPerSec <= 0L) return null
            if (totalBytes > downloadedBytes && totalBytes > 0L) {
                return (totalBytes - downloadedBytes) / speedBytesPerSec
            }
            if (totalSegments > 0 && completedSegments in 1 until totalSegments && downloadedBytes > 0L) {
                val estTotal = (downloadedBytes.toDouble() / completedSegments * totalSegments).toLong()
                val rem = (estTotal - downloadedBytes).coerceAtLeast(0L)
                return rem / speedBytesPerSec
            }
            return null
        }
}

data class LibraryVideo(
    val id: String,
    val title: String,
    val filePath: String,
    val mediaStoreUri: String?,
    val sizeBytes: Long,
    val durationMs: Long,
    val resolutionLabel: String,
    val syncedToGallery: Boolean,
    val addedAt: Long
)

object Formatters {
    fun formatBytes(bytes: Long): String {
        if (bytes < 0L) return "未知大小"
        if (bytes < 1024L) return "$bytes\u00A0B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format(Locale.US, "%.1f\u00A0KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024.0) return String.format(Locale.US, "%.1f\u00A0MB", mb)
        val gb = mb / 1024.0
        return String.format(Locale.US, "%.2f\u00A0GB", gb)
    }

    fun formatSpeed(bytesPerSec: Long): String {
        if (bytesPerSec <= 0L) return "0 KB/s"
        return "${formatBytes(bytesPerSec)}/s"
    }

    fun formatDurationSeconds(totalSec: Long): String {
        if (totalSec <= 0L) return "00:00"
        val h = totalSec / 3600
        val m = (totalSec % 3600) / 60
        val s = totalSec % 60
        return if (h > 0) {
            String.format(Locale.US, "%02d:%02d:%02d", h, m, s)
        } else {
            String.format(Locale.US, "%02d:%02d", m, s)
        }
    }

    fun sanitizeFileName(raw: String): String {
        val cleaned = raw
            .replace(Regex("""[\\/:*?"<>|\r\n\t]+"""), "_")
            .trim()
            .take(64)
        return cleaned.ifBlank { "video_${System.currentTimeMillis()}" }
    }
}
