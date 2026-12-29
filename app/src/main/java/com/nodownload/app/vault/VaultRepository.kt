package com.nodownload.app.vault

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.Base64
import com.nodownload.app.comic.CbzArchive
import com.nodownload.app.comic.CoverImageEncoder
import com.nodownload.app.comic.LibraryComic
import com.nodownload.app.comic.VaultComic
import com.nodownload.app.download.LibraryVideo
import com.nodownload.app.download.MediaStoreExporter
import com.nodownload.app.download.VideoThumbnailCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

enum class VaultMode {
    LOCKED,
    REAL,
    DECOY
}

enum class PinVerifyResult {
    REAL,
    DECOY,
    INVALID
}

enum class CryptoOperationType {
    ENCRYPT_TO_LOCAL_VAULT,
    DECRYPT_TO_GALLERY,
    ENCRYPT_TO_REMOTE_VAULT
}

data class VaultCryptoTaskProgress(
    val id: String,
    val title: String,
    val operation: CryptoOperationType,
    val bytesProcessed: Long = 0L,
    val totalBytes: Long = 0L,
    val speedBytesPerSec: Long = 0L,
    val stageLabel: String = "",
    val isIndeterminate: Boolean = false
) {
    val progress: Float
        get() = if (totalBytes > 0L) (bytesProcessed.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
}

data class VaultVideo(
    val id: String,
    val title: String,
    val encryptedFilePath: String,
    val encryptedThumbPath: String?,
    val sizeBytes: Long,
    val durationMs: Long,
    val resolutionLabel: String,
    val addedAt: Long,
    val isDecoySpace: Boolean = false
)

class VaultRepository(
    private val context: Context,
    private val exporter: MediaStoreExporter,
    private val publicThumbCache: VideoThumbnailCache,
    private val customKeyProvider: (() -> ByteArray)? = null
) {
    private val prefs = context.getSharedPreferences("nodownload_vault_auth", Context.MODE_PRIVATE)
    private val keyManager by lazy { AndroidVaultKeyManager(context) }

    private val vaultRoot = File(context.filesDir, "vault").apply { mkdirs() }
    private val mediaDir = File(vaultRoot, "blobs").apply { mkdirs() }
    private val thumbsDir = File(vaultRoot, "thumbs").apply { mkdirs() }
    private val realIndexFile = File(vaultRoot, "index_r.enc")
    private val decoyIndexFile = File(vaultRoot, "index_d.enc")
    private val realComicIndexFile = File(vaultRoot, "comics_r.enc")
    private val decoyComicIndexFile = File(vaultRoot, "comics_d.enc")

    private val _mode = MutableStateFlow(VaultMode.LOCKED)
    val mode: StateFlow<VaultMode> = _mode.asStateFlow()

    private val _videos = MutableStateFlow<List<VaultVideo>>(emptyList())
    val videos: StateFlow<List<VaultVideo>> = _videos.asStateFlow()

    private val _comics = MutableStateFlow<List<VaultComic>>(emptyList())
    val comics: StateFlow<List<VaultComic>> = _comics.asStateFlow()

    private val _cryptoTasks = MutableStateFlow<Map<String, VaultCryptoTaskProgress>>(emptyMap())
    val cryptoTasks: StateFlow<Map<String, VaultCryptoTaskProgress>> = _cryptoTasks.asStateFlow()

    private val _coverRevision = MutableStateFlow(0L)
    val coverRevision: StateFlow<Long> = _coverRevision.asStateFlow()

    fun isCryptoInProgress(id: String): Boolean = _cryptoTasks.value.containsKey(id)

    val isConfigured: Boolean
        get() = !prefs.getString(KEY_REAL_HASH, null).isNullOrBlank()

    val hasDecoyPin: Boolean
        get() = !prefs.getString(KEY_DECOY_HASH, null).isNullOrBlank()

    val isBiometricEnabled: Boolean
        get() = prefs.getBoolean(KEY_BIOMETRIC, true)

    val hasRemoteVaultPinBinding: Boolean
        get() = !prefs.getString(KEY_WRAPPED_REAL_PIN, null).isNullOrBlank()

    fun dataKey(): ByteArray = customKeyProvider?.invoke() ?: keyManager.getOrCreateDataKey()

    /**
     * Derives the portable 256-bit Remote Vault key from the user's 6-digit real PIN and
     * the router's 16-byte public salt (PBKDF2-HMAC-SHA256, 100k iterations).
     * Never returns a key when locked/decoy if [requireRealUnlocked] is true.
     */
    fun deriveRemoteVaultKey(routerSalt: ByteArray, requireRealUnlocked: Boolean = false): ByteArray? {
        if (routerSalt.size != 16) return null
        if (requireRealUnlocked && _mode.value != VaultMode.REAL) return null
        val wrappedB64 = prefs.getString(KEY_WRAPPED_REAL_PIN, null) ?: return null
        return runCatching {
            val plainPin = VaultCipher.decryptGcm(
                Base64.decode(wrappedB64, Base64.NO_WRAP),
                dataKey()
            ).toString(Charsets.UTF_8)
            VaultCipher.hashPin(plainPin, routerSalt)
        }.getOrNull()
    }

    private fun storeWrappedRealPin(realPin: String) {
        runCatching {
            val enc = VaultCipher.encryptGcm(
                realPin.toByteArray(Charsets.UTF_8),
                dataKey()
            )
            prefs.edit()
                .putString(KEY_WRAPPED_REAL_PIN, Base64.encodeToString(enc, Base64.NO_WRAP))
                .apply()
        }
    }

    fun setupPins(realPin: String, decoyPin: String?, enableBiometric: Boolean) {
        require(realPin.length == 6) { "密码必须为 6 位数字" }
        if (!decoyPin.isNullOrBlank()) {
            require(decoyPin.length == 6 && decoyPin != realPin) { "诱饵密码必须为 6 位且与主密码不同" }
        }

        val realSalt = VaultCipher.generateSalt()
        val realHash = VaultCipher.hashPin(realPin, realSalt)

        val editor = prefs.edit()
            .putString(KEY_REAL_SALT, Base64.encodeToString(realSalt, Base64.NO_WRAP))
            .putString(KEY_REAL_HASH, Base64.encodeToString(realHash, Base64.NO_WRAP))
            .putBoolean(KEY_BIOMETRIC, enableBiometric)

        if (!decoyPin.isNullOrBlank()) {
            val decoySalt = VaultCipher.generateSalt()
            val decoyHash = VaultCipher.hashPin(decoyPin, decoySalt)
            editor
                .putString(KEY_DECOY_SALT, Base64.encodeToString(decoySalt, Base64.NO_WRAP))
                .putString(KEY_DECOY_HASH, Base64.encodeToString(decoyHash, Base64.NO_WRAP))
        } else {
            editor.remove(KEY_DECOY_SALT).remove(KEY_DECOY_HASH)
        }
        editor.apply()

        // Ensure data key exists, cache wrapped PIN for remote vault key derivation, and unlock REAL vault
        dataKey()
        storeWrappedRealPin(realPin)
        unlock(VaultMode.REAL)
    }

    fun verifyPinAndUnlock(pin: String): PinVerifyResult {
        val realSaltB64 = prefs.getString(KEY_REAL_SALT, null)
        val realHashB64 = prefs.getString(KEY_REAL_HASH, null)
        if (realSaltB64 != null && realHashB64 != null) {
            val ok = VaultCipher.verifyPinHash(
                pin,
                Base64.decode(realSaltB64, Base64.NO_WRAP),
                Base64.decode(realHashB64, Base64.NO_WRAP)
            )
            if (ok) {
                storeWrappedRealPin(pin)
                unlock(VaultMode.REAL)
                return PinVerifyResult.REAL
            }
        }

        val decoySaltB64 = prefs.getString(KEY_DECOY_SALT, null)
        val decoyHashB64 = prefs.getString(KEY_DECOY_HASH, null)
        if (decoySaltB64 != null && decoyHashB64 != null) {
            val ok = VaultCipher.verifyPinHash(
                pin,
                Base64.decode(decoySaltB64, Base64.NO_WRAP),
                Base64.decode(decoyHashB64, Base64.NO_WRAP)
            )
            if (ok) {
                unlock(VaultMode.DECOY)
                return PinVerifyResult.DECOY
            }
        }
        return PinVerifyResult.INVALID
    }

    fun unlockViaBiometric() {
        if (isConfigured) {
            unlock(VaultMode.REAL)
        }
    }

    fun lock() {
        _mode.value = VaultMode.LOCKED
        _videos.value = emptyList()
        _comics.value = emptyList()
    }

    private fun unlock(targetMode: VaultMode) {
        _mode.value = targetMode
        val decoy = targetMode == VaultMode.DECOY
        _videos.value = loadIndex(isDecoy = decoy)
        _comics.value = loadComicIndex(isDecoy = decoy)
    }

    /**
     * Encrypts a freshly downloaded MP4 straight into the real vault without touching MediaStore.
     */
    suspend fun ingestMp4Directly(
        sourceMp4: File,
        title: String,
        qualityLabel: String?,
        onProgress: ((bytesProcessed: Long, totalBytes: Long) -> Unit)? = null
    ): VaultVideo = withContext(Dispatchers.IO) {
        val (durationMs, metaRes) = exporter.inspectVideoMetadata(sourceMp4)
        val resLabel = qualityLabel?.takeIf { it.isNotBlank() } ?: metaRes
        val id = UUID.randomUUID().toString()
        val encVideoFile = File(mediaDir, "$id.enc")
        val encThumbFile = File(thumbsDir, "$id.tenc")
        val key = dataKey()

        // 1. Encrypt thumbnail in memory (never leaves plaintext JPG in cacheDir)
        val thumbSaved = extractAndEncryptThumbnail(sourceMp4, durationMs, encThumbFile, key)

        // 2. Full-file AES-256-CTR encryption
        val totalLen = sourceMp4.length()
        try {
            sourceMp4.inputStream().buffered(256 * 1024).use { input ->
                encVideoFile.outputStream().buffered(256 * 1024).use { output ->
                    VaultCipher.encryptStreamToFile(input, totalLen, output, key, onProgress)
                }
            }
        } catch (t: Throwable) {
            encVideoFile.delete()
            if (thumbSaved) encThumbFile.delete()
            throw t
        }

        val entry = VaultVideo(
            id = id,
            title = title,
            encryptedFilePath = encVideoFile.absolutePath,
            encryptedThumbPath = if (thumbSaved) encThumbFile.absolutePath else null,
            sizeBytes = totalLen,
            durationMs = durationMs,
            resolutionLabel = resLabel,
            addedAt = System.currentTimeMillis(),
            isDecoySpace = false
        )

        val current = loadIndex(isDecoy = false)
        val updated = listOf(entry) + current
        saveIndex(updated, isDecoy = false)
        if (_mode.value == VaultMode.REAL) {
            _videos.value = updated
        }
        entry
    }

    /**
     * Streams plaintext bytes directly into a locally encrypted VaultVideo without writing
     * any plaintext file to disk or MediaStore (used for zero-plaintext remote vault pull-back).
     */
    suspend fun ingestDecryptedStreamDirectly(
        plaintextStream: java.io.InputStream,
        plaintextLength: Long,
        title: String,
        durationMs: Long,
        resolutionLabel: String,
        preExtractedThumbBytes: ByteArray? = null
    ): VaultVideo = withContext(Dispatchers.IO) {
        val id = UUID.randomUUID().toString()
        val encVideoFile = File(mediaDir, "$id.enc")
        val encThumbFile = File(thumbsDir, "$id.tenc")
        val key = dataKey()

        try {
            encVideoFile.outputStream().buffered().use { output ->
                VaultCipher.encryptStreamToFile(plaintextStream, plaintextLength, output, key)
            }
        } catch (t: Throwable) {
            encVideoFile.delete()
            throw t
        }

        val thumbSaved = if (preExtractedThumbBytes != null && preExtractedThumbBytes.isNotEmpty()) {
            encryptCoverBytes(preExtractedThumbBytes, encThumbFile, key)
        } else {
            extractAndEncryptEncryptedVideoThumbnail(encVideoFile, durationMs, encThumbFile, key)
        }

        val entry = VaultVideo(
            id = id,
            title = title,
            encryptedFilePath = encVideoFile.absolutePath,
            encryptedThumbPath = if (thumbSaved) encThumbFile.absolutePath else null,
            sizeBytes = plaintextLength,
            durationMs = durationMs,
            resolutionLabel = resolutionLabel.ifBlank { "MP4" },
            addedAt = System.currentTimeMillis(),
            isDecoySpace = false
        )
        val current = loadIndex(isDecoy = false)
        val updated = listOf(entry) + current
        saveIndex(updated, isDecoy = false)
        if (_mode.value == VaultMode.REAL) {
            _videos.value = updated
        }
        entry
    }

    /**
     * Moves an existing public LibraryVideo into the encrypted Vault and deletes its public Gallery copy.
     */
    suspend fun hideExistingLibraryVideo(video: LibraryVideo): VaultVideo = withContext(Dispatchers.IO) {
        val srcFile = File(video.filePath)
        require(srcFile.exists()) { "原视频文件不存在" }
        if (_cryptoTasks.value.containsKey(video.id)) {
            throw IllegalStateException("该视频正在加密入库中")
        }

        val totalBytes = srcFile.length().coerceAtLeast(video.sizeBytes)
        var lastSampleMs = System.currentTimeMillis()
        var lastSampleBytes = 0L
        _cryptoTasks.update {
            it + (
                video.id to VaultCryptoTaskProgress(
                    id = video.id,
                    title = video.title,
                    operation = CryptoOperationType.ENCRYPT_TO_LOCAL_VAULT,
                    bytesProcessed = 0L,
                    totalBytes = totalBytes,
                    stageLabel = "准备 AES-256 加密入库…"
                )
            )
        }

        try {
            val entry = ingestMp4Directly(
                sourceMp4 = srcFile,
                title = video.title,
                qualityLabel = video.resolutionLabel
            ) { done, total ->
                val now = System.currentTimeMillis()
                val elapsed = (now - lastSampleMs).coerceAtLeast(1L)
                val speed = if (elapsed >= 120L) {
                    val spd = ((done - lastSampleBytes).coerceAtLeast(0L) * 1000L) / elapsed
                    lastSampleMs = now
                    lastSampleBytes = done
                    spd
                } else {
                    _cryptoTasks.value[video.id]?.speedBytesPerSec ?: 0L
                }
                _cryptoTasks.update { current ->
                    current + (
                        video.id to VaultCryptoTaskProgress(
                            id = video.id,
                            title = video.title,
                            operation = CryptoOperationType.ENCRYPT_TO_LOCAL_VAULT,
                            bytesProcessed = done,
                            totalBytes = total.coerceAtLeast(totalBytes),
                            speedBytesPerSec = speed,
                            stageLabel = "AES-256-CTR 加密入库中"
                        )
                    )
                }
            }

            _cryptoTasks.update { current ->
                current + (
                    video.id to VaultCryptoTaskProgress(
                        id = video.id,
                        title = video.title,
                        operation = CryptoOperationType.ENCRYPT_TO_LOCAL_VAULT,
                        bytesProcessed = totalBytes,
                        totalBytes = totalBytes,
                        stageLabel = "清理相册明文副本…"
                    )
                )
            }

            // Remove local public copy + public thumbnail + MediaStore gallery copy
            srcFile.delete()
            publicThumbCache.invalidate(video.filePath)
            video.mediaStoreUri?.let { uriStr ->
                runCatching {
                    context.contentResolver.delete(Uri.parse(uriStr), null, null)
                }
            }
            // Also best-effort remove any matching filename in Movies/noDownload/ via MediaStore query
            runCatching {
                val fileName = srcFile.name
                context.contentResolver.delete(
                    android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                    "${android.provider.MediaStore.Video.Media.DISPLAY_NAME} = ?",
                    arrayOf(fileName)
                )
            }
            entry
        } finally {
            _cryptoTasks.update { it - video.id }
        }
    }

    /**
     * Decrypts a vault video back out to Movies/noDownload/ and removes the encrypted vault blob.
     */
    suspend fun unhideToGallery(video: VaultVideo) = withContext(Dispatchers.IO) {
        val encFile = File(video.encryptedFilePath)
        require(encFile.exists()) { "加密文件不存在" }
        if (_cryptoTasks.value.containsKey(video.id)) {
            throw IllegalStateException("该视频正在解密还原中")
        }

        val key = dataKey()
        val tempFile = File(context.cacheDir, "unhide_${video.id}.mp4")
        val expectedTotal = video.sizeBytes.coerceAtLeast((encFile.length() - VaultCipher.HEADER_SIZE).coerceAtLeast(0L))
        var lastSampleMs = System.currentTimeMillis()
        var lastSampleBytes = 0L

        _cryptoTasks.update {
            it + (
                video.id to VaultCryptoTaskProgress(
                    id = video.id,
                    title = video.title,
                    operation = CryptoOperationType.DECRYPT_TO_GALLERY,
                    bytesProcessed = 0L,
                    totalBytes = expectedTotal,
                    stageLabel = "AES-256-CTR 解密中"
                )
            )
        }

        try {
            encFile.inputStream().buffered(256 * 1024).use { input ->
                tempFile.outputStream().buffered(256 * 1024).use { output ->
                    VaultCipher.decryptFileToStream(input, output, key) { done, total ->
                        val now = System.currentTimeMillis()
                        val elapsed = (now - lastSampleMs).coerceAtLeast(1L)
                        val speed = if (elapsed >= 120L) {
                            val spd = ((done - lastSampleBytes).coerceAtLeast(0L) * 1000L) / elapsed
                            lastSampleMs = now
                            lastSampleBytes = done
                            spd
                        } else {
                            _cryptoTasks.value[video.id]?.speedBytesPerSec ?: 0L
                        }
                        _cryptoTasks.update { current ->
                            current + (
                                video.id to VaultCryptoTaskProgress(
                                    id = video.id,
                                    title = video.title,
                                    operation = CryptoOperationType.DECRYPT_TO_GALLERY,
                                    bytesProcessed = done,
                                    totalBytes = total.coerceAtLeast(expectedTotal),
                                    speedBytesPerSec = speed,
                                    stageLabel = "AES-256-CTR 解密中"
                                )
                            )
                        }
                    }
                }
            }
            _cryptoTasks.update { current ->
                current + (
                    video.id to VaultCryptoTaskProgress(
                        id = video.id,
                        title = video.title,
                        operation = CryptoOperationType.DECRYPT_TO_GALLERY,
                        bytesProcessed = expectedTotal,
                        totalBytes = expectedTotal,
                        stageLabel = "正在导出至系统相册…"
                    )
                )
            }
            exporter.exportToGallery(tempFile, video.title)
            deleteVaultVideo(video)
        } finally {
            tempFile.delete()
            _cryptoTasks.update { it - video.id }
        }
    }

    suspend fun deleteVaultVideo(video: VaultVideo) = withContext(Dispatchers.IO) {
        File(video.encryptedFilePath).delete()
        video.encryptedThumbPath?.let { File(it).delete() }
        val isDecoy = video.isDecoySpace || _mode.value == VaultMode.DECOY
        val updated = loadIndex(isDecoy = isDecoy).filterNot { it.id == video.id }
        saveIndex(updated, isDecoy = isDecoy)
        if ((isDecoy && _mode.value == VaultMode.DECOY) || (!isDecoy && _mode.value == VaultMode.REAL)) {
            _videos.value = updated
        }
    }

    suspend fun loadDecryptedThumbnail(video: VaultVideo): Bitmap? = withContext(Dispatchers.IO) {
        val key = dataKey()
        val path = video.encryptedThumbPath
        if (path != null) {
            val file = File(path)
            if (file.exists()) {
                val decoded = runCatching {
                    val plainJpeg = VaultCipher.decryptGcm(file.readBytes(), key)
                    BitmapFactory.decodeByteArray(plainJpeg, 0, plainJpeg.size)
                }.getOrNull()
                if (decoded != null) return@withContext decoded
            }
        }
        // Lazy zero-plaintext backfill for legacy pulled vault videos missing encrypted thumbnails
        val encVideoFile = File(video.encryptedFilePath)
        if (!encVideoFile.exists()) return@withContext null
        val encThumbFile = File(thumbsDir, "${video.id}.tenc")
        val saved = extractAndEncryptEncryptedVideoThumbnail(encVideoFile, video.durationMs, encThumbFile, key)
        if (!saved) return@withContext null
        updateVideoThumbPathInIndex(video, encThumbFile.absolutePath)
        runCatching {
            val plainJpeg = VaultCipher.decryptGcm(encThumbFile.readBytes(), key)
            BitmapFactory.decodeByteArray(plainJpeg, 0, plainJpeg.size)
        }.getOrNull()
    }

    /**
     * Encrypts a CBZ comic archive straight into the private vault (`.cenc`) with an encrypted
     * cover thumbnail (`.ctenc`), leaving zero plaintext files in public storage.
     */
    suspend fun ingestCbzDirectly(
        sourceCbz: File,
        title: String,
        pageCountHint: Int = 0,
        customCoverBytes: ByteArray? = null,
        onProgress: ((bytesProcessed: Long, totalBytes: Long) -> Unit)? = null
    ): VaultComic = withContext(Dispatchers.IO) {
        val summary = runCatching {
            CbzArchive.inspectCbz(sourceCbz, readCover = customCoverBytes == null)
        }.getOrNull()
        val pageCount = summary?.pageCount?.takeIf { it > 0 } ?: pageCountHint
        val id = UUID.randomUUID().toString()
        val encCbzFile = File(mediaDir, "$id.cenc")
        val encThumbFile = File(thumbsDir, "$id.ctenc")
        val key = dataKey()

        val coverSource = customCoverBytes?.takeIf { it.isNotEmpty() } ?: summary?.coverBytes
        val thumbSaved = coverSource?.let { coverRaw ->
            encryptCoverBytes(coverRaw, encThumbFile, key)
        } ?: false

        val totalLen = sourceCbz.length()
        try {
            sourceCbz.inputStream().buffered(256 * 1024).use { input ->
                encCbzFile.outputStream().buffered(256 * 1024).use { output ->
                    VaultCipher.encryptStreamToFile(input, totalLen, output, key, onProgress)
                }
            }
        } catch (t: Throwable) {
            encCbzFile.delete()
            if (thumbSaved) encThumbFile.delete()
            throw t
        }

        val entry = VaultComic(
            id = id,
            title = title,
            encryptedFilePath = encCbzFile.absolutePath,
            encryptedThumbPath = if (thumbSaved) encThumbFile.absolutePath else null,
            sizeBytes = totalLen,
            pageCount = pageCount,
            addedAt = System.currentTimeMillis(),
            isDecoySpace = false
        )

        val updated = listOf(entry) + loadComicIndex(isDecoy = false)
        saveComicIndex(updated, isDecoy = false)
        if (_mode.value == VaultMode.REAL) {
            _comics.value = updated
        }
        entry
    }

    /**
     * Streams plaintext CBZ bytes straight into an AES-256-CTR encrypted `.cenc` vault archive
     * without writing any plaintext CBZ temp file to disk, then extracts and encrypts the cover
     * thumbnail strictly in RAM via [CbzArchive.openEncrypted].
     */
    suspend fun ingestDecryptedComicStreamDirectly(
        plaintextStream: java.io.InputStream,
        plaintextLength: Long,
        title: String,
        pageCountHint: Int = 0,
        customCoverBytes: ByteArray? = null,
        onProgress: ((bytesProcessed: Long, totalBytes: Long) -> Unit)? = null
    ): VaultComic = withContext(Dispatchers.IO) {
        val id = UUID.randomUUID().toString()
        val encCbzFile = File(mediaDir, "$id.cenc")
        val encThumbFile = File(thumbsDir, "$id.ctenc")
        val key = dataKey()

        try {
            encCbzFile.outputStream().buffered(256 * 1024).use { output ->
                VaultCipher.encryptStreamToFile(plaintextStream, plaintextLength, output, key, onProgress)
            }
        } catch (t: Throwable) {
            encCbzFile.delete()
            throw t
        }

        var resolvedPageCount = pageCountHint
        var thumbSaved = customCoverBytes?.takeIf { it.isNotEmpty() }?.let { raw ->
            encryptCoverBytes(raw, encThumbFile, key)
        } ?: false
        runCatching {
            CbzArchive.openEncrypted(encCbzFile, key).use { src ->
                if (src.pageCount > 0) {
                    resolvedPageCount = src.pageCount
                    if (!thumbSaved) {
                        val coverBytes = src.readPageBytes(0)
                        thumbSaved = encryptCoverBytes(coverBytes, encThumbFile, key)
                    }
                }
            }
        }

        val entry = VaultComic(
            id = id,
            title = title,
            encryptedFilePath = encCbzFile.absolutePath,
            encryptedThumbPath = if (thumbSaved) encThumbFile.absolutePath else null,
            sizeBytes = plaintextLength,
            pageCount = resolvedPageCount,
            addedAt = System.currentTimeMillis(),
            isDecoySpace = false
        )
        val updated = listOf(entry) + loadComicIndex(isDecoy = false)
        saveComicIndex(updated, isDecoy = false)
        if (_mode.value == VaultMode.REAL) {
            _comics.value = updated
        }
        entry
    }

    suspend fun hideExistingLibraryComic(
        comic: LibraryComic,
        customCoverBytes: ByteArray? = null
    ): VaultComic = withContext(Dispatchers.IO) {
        val srcFile = File(comic.filePath)
        require(srcFile.exists()) { "原漫画文件不存在" }
        val entry = ingestCbzDirectly(
            sourceCbz = srcFile,
            title = comic.title,
            pageCountHint = comic.pageCount,
            customCoverBytes = customCoverBytes
        )
        srcFile.delete()
        comic.publicUri?.let { uriStr ->
            runCatching { context.contentResolver.delete(Uri.parse(uriStr), null, null) }
        }
        entry
    }

    suspend fun unhideComicToDownloads(comic: VaultComic) = withContext(Dispatchers.IO) {
        val encFile = File(comic.encryptedFilePath)
        require(encFile.exists()) { "加密漫画文件不存在" }
        val key = dataKey()
        val tempCbz = File(context.cacheDir, "unhide_comic_${comic.id}.cbz")
        try {
            encFile.inputStream().buffered(256 * 1024).use { input ->
                tempCbz.outputStream().buffered(256 * 1024).use { output ->
                    VaultCipher.decryptFileToStream(input, output, key)
                }
            }
            exporter.exportComicToDownloads(tempCbz, comic.title)
            deleteVaultComic(comic)
        } finally {
            tempCbz.delete()
        }
    }

    suspend fun deleteVaultComic(comic: VaultComic) = withContext(Dispatchers.IO) {
        File(comic.encryptedFilePath).delete()
        comic.encryptedThumbPath?.let { File(it).delete() }
        val isDecoy = comic.isDecoySpace || _mode.value == VaultMode.DECOY
        val updated = loadComicIndex(isDecoy = isDecoy).filterNot { it.id == comic.id }
        saveComicIndex(updated, isDecoy = isDecoy)
        if ((isDecoy && _mode.value == VaultMode.DECOY) || (!isDecoy && _mode.value == VaultMode.REAL)) {
            _comics.value = updated
        }
    }

    suspend fun loadDecryptedComicCover(comic: VaultComic): Bitmap? = withContext(Dispatchers.IO) {
        val key = dataKey()
        val path = comic.encryptedThumbPath
        if (path != null) {
            val file = File(path)
            if (file.exists()) {
                val decoded = runCatching {
                    val plainJpeg = VaultCipher.decryptGcm(file.readBytes(), key)
                    BitmapFactory.decodeByteArray(plainJpeg, 0, plainJpeg.size)
                }.getOrNull()
                if (decoded != null) return@withContext decoded
            }
        }
        // Lazy zero-plaintext backfill from page 0 of encrypted .cenc archive
        val encFile = File(comic.encryptedFilePath)
        if (!encFile.exists()) return@withContext null
        val encThumbFile = File(thumbsDir, "${comic.id}.ctenc")
        val extracted = runCatching {
            CbzArchive.openEncrypted(encFile, key).use { src ->
                if (src.pageCount <= 0) return@use null
                val rawPage0 = src.readPageBytes(0)
                val encoded = CoverImageEncoder.encodeToJpeg(rawPage0, maxWidth = 480, maxHeight = 640, quality = 82)
                    ?: return@use null
                val (bmp, jpegBytes) = encoded
                val enc = VaultCipher.encryptGcm(jpegBytes, key)
                writeFileAtomic(encThumbFile, enc)
                updateComicThumbPathInIndex(comic, encThumbFile.absolutePath)
                bmp
            }
        }.getOrNull()
        extracted
    }

    /**
     * Replaces a local private vault comic's cover strictly in RAM and persists only the
     * AES-256-GCM encrypted `.ctenc` thumbnail (zero plaintext written to disk).
     */
    suspend fun updateVaultComicCover(comic: VaultComic, imageBytes: ByteArray): Result<Bitmap> =
        withContext(Dispatchers.IO) {
            runCatching {
                val encoded = CoverImageEncoder.encodeToJpeg(
                    rawBytes = imageBytes,
                    maxWidth = 640,
                    maxHeight = 960,
                    quality = 85
                ) ?: throw IllegalArgumentException("无法解析所选封面图片")
                val (bmp, jpegBytes) = encoded
                val key = dataKey()
                val encThumbFile = File(thumbsDir, "${comic.id}.ctenc")
                val enc = VaultCipher.encryptGcm(jpegBytes, key)
                writeFileAtomic(encThumbFile, enc)
                updateComicThumbPathInIndex(comic, encThumbFile.absolutePath)
                _coverRevision.value += 1L
                bmp
            }
        }

    /**
     * Resets a local private vault comic's cover back to page 0 strictly in RAM.
     */
    suspend fun resetVaultComicCover(comic: VaultComic): Result<Bitmap> = withContext(Dispatchers.IO) {
        runCatching {
            val encFile = File(comic.encryptedFilePath)
            require(encFile.exists()) { "加密漫画文件不存在" }
            val key = dataKey()
            val page0Bytes = CbzArchive.openEncrypted(encFile, key).use { src ->
                require(src.pageCount > 0) { "漫画不含可用页面" }
                src.readPageBytes(0)
            }
            updateVaultComicCover(comic, page0Bytes).getOrThrow()
        }
    }

    private fun updateComicThumbPathInIndex(comic: VaultComic, thumbPath: String) {
        val isDecoy = comic.isDecoySpace || _mode.value == VaultMode.DECOY
        val current = loadComicIndex(isDecoy = isDecoy)
        val updated = current.map { item ->
            if (item.id == comic.id) item.copy(encryptedThumbPath = thumbPath) else item
        }
        saveComicIndex(updated, isDecoy = isDecoy)
        if ((isDecoy && _mode.value == VaultMode.DECOY) || (!isDecoy && _mode.value == VaultMode.REAL)) {
            _comics.value = updated
        }
    }

    private fun updateVideoThumbPathInIndex(video: VaultVideo, thumbPath: String) {
        val isDecoy = video.isDecoySpace || _mode.value == VaultMode.DECOY
        val current = loadIndex(isDecoy = isDecoy)
        val updated = current.map { item ->
            if (item.id == video.id) item.copy(encryptedThumbPath = thumbPath) else item
        }
        saveIndex(updated, isDecoy = isDecoy)
        if ((isDecoy && _mode.value == VaultMode.DECOY) || (!isDecoy && _mode.value == VaultMode.REAL)) {
            _videos.value = updated
        }
    }

    private fun writeFileAtomic(target: File, data: ByteArray) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeBytes(data)
        if (target.exists()) target.delete()
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
    }

    private fun extractAndEncryptEncryptedVideoThumbnail(
        encVideoFile: File,
        durationMs: Long,
        targetEncThumb: File,
        key: ByteArray
    ): Boolean {
        val retriever = MediaMetadataRetriever()
        var encSrc: EncryptedMediaDataSource? = null
        return try {
            encSrc = EncryptedMediaDataSource(encVideoFile, key)
            retriever.setDataSource(encSrc)
            val resolvedDurationMs = if (durationMs > 0L) {
                durationMs
            } else {
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull() ?: 0L
            }
            val sampleUs = when {
                resolvedDurationMs > 10_000L -> minOf((resolvedDurationMs * 0.15).toLong(), 8_000L) * 1000L
                resolvedDurationMs > 2_000L -> (resolvedDurationMs / 3L) * 1000L
                else -> 500_000L
            }
            val bmp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                retriever.getScaledFrameAtTime(sampleUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 480, 270)
                    ?: retriever.getScaledFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 480, 270)
            } else {
                retriever.getFrameAtTime(sampleUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            } ?: return false
            val baos = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 80, baos)
            bmp.recycle()
            val enc = VaultCipher.encryptGcm(baos.toByteArray(), key)
            writeFileAtomic(targetEncThumb, enc)
            true
        } catch (_: Throwable) {
            false
        } finally {
            runCatching { retriever.release() }
            runCatching { encSrc?.close() }
        }
    }

    private fun encryptCoverBytes(rawImageBytes: ByteArray, targetEncThumb: File, key: ByteArray): Boolean {
        return runCatching {
            val encoded = CoverImageEncoder.encodeToJpeg(rawImageBytes, maxWidth = 480, maxHeight = 640, quality = 82)
                ?: return@runCatching false
            val (bmp, jpegBytes) = encoded
            bmp.recycle()
            val enc = VaultCipher.encryptGcm(jpegBytes, key)
            writeFileAtomic(targetEncThumb, enc)
            true
        }.getOrDefault(false)
    }

    private fun loadComicIndex(isDecoy: Boolean): List<VaultComic> {
        val file = if (isDecoy) decoyComicIndexFile else realComicIndexFile
        if (!file.exists()) return emptyList()
        return runCatching {
            val plain = VaultCipher.decryptGcm(file.readBytes(), dataKey())
            val arr = JSONArray(plain.toString(Charsets.UTF_8))
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val path = o.getString("encryptedFilePath")
                    if (File(path).exists()) {
                        add(
                            VaultComic(
                                id = o.getString("id"),
                                title = o.getString("title"),
                                encryptedFilePath = path,
                                encryptedThumbPath = o.optString("encryptedThumbPath").takeIf { it.isNotBlank() && it != "null" },
                                sizeBytes = o.getLong("sizeBytes"),
                                pageCount = o.optInt("pageCount", 0),
                                addedAt = o.getLong("addedAt"),
                                isDecoySpace = isDecoy
                            )
                        )
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun saveComicIndex(list: List<VaultComic>, isDecoy: Boolean) {
        val file = if (isDecoy) decoyComicIndexFile else realComicIndexFile
        val arr = JSONArray()
        list.forEach { c ->
            arr.put(
                JSONObject().apply {
                    put("id", c.id)
                    put("title", c.title)
                    put("encryptedFilePath", c.encryptedFilePath)
                    put("encryptedThumbPath", c.encryptedThumbPath ?: JSONObject.NULL)
                    put("sizeBytes", c.sizeBytes)
                    put("pageCount", c.pageCount)
                    put("addedAt", c.addedAt)
                }
            )
        }
        val enc = VaultCipher.encryptGcm(arr.toString().toByteArray(Charsets.UTF_8), dataKey())
        file.writeBytes(enc)
    }

    private fun extractAndEncryptThumbnail(
        sourceMp4: File,
        durationMs: Long,
        targetEncThumb: File,
        key: ByteArray
    ): Boolean {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(sourceMp4.absolutePath)
            val sampleUs = when {
                durationMs > 10_000L -> minOf((durationMs * 0.15).toLong(), 8_000L) * 1000L
                durationMs > 2_000L -> (durationMs / 3L) * 1000L
                else -> 500_000L
            }
            val bmp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                retriever.getScaledFrameAtTime(sampleUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 480, 270)
                    ?: retriever.getScaledFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 480, 270)
            } else {
                retriever.getFrameAtTime(sampleUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            } ?: return false

            val baos = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 80, baos)
            bmp.recycle()
            val enc = VaultCipher.encryptGcm(baos.toByteArray(), key)
            targetEncThumb.writeBytes(enc)
            true
        } catch (_: Throwable) {
            false
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun loadIndex(isDecoy: Boolean): List<VaultVideo> {
        val file = if (isDecoy) decoyIndexFile else realIndexFile
        if (!file.exists()) return emptyList()
        return runCatching {
            val plain = VaultCipher.decryptGcm(file.readBytes(), dataKey())
            val arr = JSONArray(plain.toString(Charsets.UTF_8))
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val path = o.getString("encryptedFilePath")
                    if (File(path).exists()) {
                        add(
                            VaultVideo(
                                id = o.getString("id"),
                                title = o.getString("title"),
                                encryptedFilePath = path,
                                encryptedThumbPath = o.optString("encryptedThumbPath").takeIf { it.isNotBlank() && it != "null" },
                                sizeBytes = o.getLong("sizeBytes"),
                                durationMs = o.getLong("durationMs"),
                                resolutionLabel = o.optString("resolutionLabel", "MP4"),
                                addedAt = o.getLong("addedAt"),
                                isDecoySpace = isDecoy
                            )
                        )
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun saveIndex(list: List<VaultVideo>, isDecoy: Boolean) {
        val file = if (isDecoy) decoyIndexFile else realIndexFile
        val arr = JSONArray()
        list.forEach { v ->
            arr.put(
                JSONObject().apply {
                    put("id", v.id)
                    put("title", v.title)
                    put("encryptedFilePath", v.encryptedFilePath)
                    put("encryptedThumbPath", v.encryptedThumbPath ?: JSONObject.NULL)
                    put("sizeBytes", v.sizeBytes)
                    put("durationMs", v.durationMs)
                    put("resolutionLabel", v.resolutionLabel)
                    put("addedAt", v.addedAt)
                }
            )
        }
        val enc = VaultCipher.encryptGcm(arr.toString().toByteArray(Charsets.UTF_8), dataKey())
        file.writeBytes(enc)
    }

    companion object {
        private const val KEY_REAL_SALT = "real_pin_salt"
        private const val KEY_REAL_HASH = "real_pin_hash"
        private const val KEY_DECOY_SALT = "decoy_pin_salt"
        private const val KEY_DECOY_HASH = "decoy_pin_hash"
        private const val KEY_BIOMETRIC = "biometric_enabled"
        private const val KEY_WRAPPED_REAL_PIN = "wrapped_real_pin_gcm"
    }
}
