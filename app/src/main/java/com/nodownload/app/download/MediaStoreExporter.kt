package com.nodownload.app.download

import android.content.ContentValues
import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

data class ExportResult(
    val localFile: File,
    val mediaStoreUri: Uri?,
    val syncedToGallery: Boolean
)

class MediaStoreExporter(private val context: Context) {

    val localVideosDir: File
        get() = File(context.filesDir, "videos").apply { mkdirs() }

    suspend fun exportToGallery(sourceMp4: File, displayTitle: String): ExportResult =
        withContext(Dispatchers.IO) {
            val safeName = Formatters.sanitizeFileName(displayTitle)
            val fileName = "${safeName}_${System.currentTimeMillis() % 10000}.mp4"
            val localTarget = File(localVideosDir, fileName)
            if (sourceMp4.absolutePath != localTarget.absolutePath) {
                sourceMp4.copyTo(localTarget, overwrite = true)
            }

            val galleryUri = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = ContentValues().apply {
                        put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
                        put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                        put(
                            MediaStore.Video.Media.RELATIVE_PATH,
                            "${Environment.DIRECTORY_MOVIES}/noDownload"
                        )
                        put(MediaStore.Video.Media.IS_PENDING, 1)
                    }
                    val resolver = context.contentResolver
                    val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                        ?: return@runCatching null
                    resolver.openOutputStream(uri)?.use { out ->
                        localTarget.inputStream().use { input -> input.copyTo(out) }
                    }
                    values.clear()
                    values.put(MediaStore.Video.Media.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                    uri
                } else {
                    @Suppress("DEPRECATION")
                    val moviesDir = File(
                        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES),
                        "noDownload"
                    ).apply { mkdirs() }
                    val publicFile = File(moviesDir, fileName)
                    localTarget.copyTo(publicFile, overwrite = true)
                    Uri.fromFile(publicFile)
                }
            }.getOrNull()

            ExportResult(
                localFile = localTarget,
                mediaStoreUri = galleryUri,
                syncedToGallery = galleryUri != null
            )
        }

    fun inspectVideoMetadata(file: File): Pair<Long, String> {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            val durationMs = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
            val height = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                ?.toIntOrNull()
            val width = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                ?.toIntOrNull()
            val shortSide = listOfNotNull(width, height).minOrNull()
            val label = when {
                shortSide != null && shortSide >= 2160 -> "4K"
                shortSide != null && shortSide >= 1080 -> "1080P"
                shortSide != null && shortSide >= 720 -> "720P"
                shortSide != null && shortSide >= 480 -> "480P"
                shortSide != null && shortSide > 0 -> "${shortSide}P"
                else -> "MP4"
            }
            durationMs to label
        } catch (_: Throwable) {
            0L to "MP4"
        } finally {
            runCatching { retriever.release() }
        }
    }
}
