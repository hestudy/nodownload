package com.nodownload.app.vault

import android.media.MediaDataSource
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Android [MediaDataSource] backed by OkHttp HTTP Range requests with an in-memory block cache,
 * allowing [android.media.MediaMetadataRetriever] to extract live keyframes from both plaintext
 * remote router videos and AES-256-CTR (`NDVLT001`) encrypted remote vault videos with zero
 * temporary files on disk.
 */
class RemoteHttpMediaDataSource(
    private val url: String,
    baseClient: OkHttpClient,
    private val headers: Map<String, String> = emptyMap(),
    private val vaultKeyBytes: ByteArray? = null,
    private val blockSize: Int = DEFAULT_BLOCK_SIZE,
    private val maxCachedBlocks: Int = DEFAULT_MAX_CACHED_BLOCKS
) : MediaDataSource() {

    private val client: OkHttpClient = baseClient.newBuilder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build()

    private val isEncrypted: Boolean = vaultKeyBytes != null
    private val keySpec: SecretKeySpec? = vaultKeyBytes?.let { SecretKeySpec(it, "AES") }
    private val cipher: Cipher? = if (isEncrypted) Cipher.getInstance("AES/CTR/NoPadding") else null
    private var cipherPosition: Long = -1L

    private var initialized: Boolean = false
    private var rawFileSize: Long = -1L
    private var plaintextLength: Long = -1L
    private var vaultHeader: VaultCipher.EncryptedFileHeader? = null

    @Volatile
    private var closed: Boolean = false

    @Volatile
    private var activeCall: Call? = null

    // Access-ordered LRU block cache so MP4 moov/stbl parsing & adjacent reads avoid repeated RTTs
    private val blockCache = object : LinkedHashMap<Long, ByteArray>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>?): Boolean {
            return size > maxCachedBlocks
        }
    }

    @Synchronized
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (closed) return -1
        if (size <= 0) return 0
        if (position < 0L) return -1

        ensureInitialized()
        if (closed) return -1

        val totalPlain = plaintextLength
        if (totalPlain <= 0L || position >= totalPlain) return -1

        val toRead = minOf(size.toLong(), totalPlain - position).toInt()
        val rawStart = if (isEncrypted) VaultCipher.HEADER_SIZE.toLong() + position else position

        var copied = 0
        while (copied < toRead) {
            if (closed) return -1
            val currentRawPos = rawStart + copied
            val blockIndex = currentRawPos / blockSize.toLong()
            val offsetInBlock = (currentRawPos % blockSize.toLong()).toInt()
            val block = getOrFetchBlock(blockIndex) ?: return if (copied > 0) copied else -1
            if (offsetInBlock >= block.size) break

            val chunkLen = minOf(toRead - copied, block.size - offsetInBlock)
            System.arraycopy(block, offsetInBlock, buffer, offset + copied, chunkLen)
            copied += chunkLen
        }

        if (copied <= 0) return -1

        if (isEncrypted) {
            decryptInPlace(position, buffer, offset, copied)
        }
        return copied
    }

    @Synchronized
    override fun getSize(): Long {
        if (closed) return -1L
        return try {
            ensureInitialized()
            plaintextLength
        } catch (_: Exception) {
            -1L
        }
    }

    override fun close() {
        closed = true
        runCatching { activeCall?.cancel() }
        activeCall = null
        synchronized(this) {
            blockCache.clear()
        }
    }

    private fun ensureInitialized() {
        if (initialized) return
        if (closed) throw IOException("RemoteHttpMediaDataSource closed")

        // Fetch block 0 in a single RTT: gives Content-Range total size, block 0 bytes, and NDVLT001 header
        val block0 = fetchRangeBlock(0L)
            ?: throw IOException("Failed to fetch initial remote media range")

        val resolvedRawSize = if (rawFileSize < 0L) block0.size.toLong() else rawFileSize

        if (isEncrypted) {
            if (block0.size < VaultCipher.HEADER_SIZE) {
                throw IOException("Truncated remote vault header (${block0.size} bytes)")
            }
            val header = VaultCipher.parseHeader(block0)
            vaultHeader = header
            val maxPossiblePlain = (resolvedRawSize - VaultCipher.HEADER_SIZE.toLong()).coerceAtLeast(0L)
            plaintextLength = minOf(header.plaintextLength, maxPossiblePlain)
        } else {
            plaintextLength = resolvedRawSize
        }
        rawFileSize = resolvedRawSize
        blockCache[0L] = block0
        initialized = true
    }

    private fun getOrFetchBlock(blockIndex: Long): ByteArray? {
        blockCache[blockIndex]?.let { return it }
        val fetched = fetchRangeBlock(blockIndex) ?: return null
        blockCache[blockIndex] = fetched
        return fetched
    }

    private fun fetchRangeBlock(blockIndex: Long): ByteArray? {
        if (closed) return null
        val start = blockIndex * blockSize.toLong()
        if (rawFileSize >= 0L && start >= rawFileSize) return null
        val end = if (rawFileSize > 0L) {
            minOf(start + blockSize.toLong() - 1L, rawFileSize - 1L)
        } else {
            start + blockSize.toLong() - 1L
        }

        val reqBuilder = Request.Builder()
            .url(url)
            .header("Range", "bytes=$start-$end")
        headers.forEach { (k, v) -> reqBuilder.header(k, v) }

        val call = client.newCall(reqBuilder.build())
        activeCall = call
        if (closed) {
            call.cancel()
            activeCall = null
            return null
        }
        return try {
            call.execute().use { resp ->
                if (closed) return null
                if (resp.code != 200 && resp.code != 206) {
                    throw IOException("Remote media range HTTP ${resp.code}")
                }

                // Parse total file length from Content-Range (206) or Content-Length (200)
                if (resp.code == 206) {
                    parseTotalLengthFromContentRange(resp.header("Content-Range"))?.let { total ->
                        if (total > 0L) rawFileSize = total
                    }
                } else if (resp.code == 200) {
                    val contentLen = resp.header("Content-Length")?.toLongOrNull()
                    if (contentLen != null && contentLen > 0L) {
                        rawFileSize = contentLen
                    }
                }

                val bodyStream = resp.body?.byteStream() ?: return null
                if (resp.code == 200 && start > 0L) {
                    skipFully(bodyStream, start)
                }

                val expected = (end - start + 1L).toInt().coerceAtMost(blockSize)
                val data = readUpTo(bodyStream, expected)
                // If server ignored Range (200) on a large file, cancel immediately after reading the block
                if (resp.code == 200 && rawFileSize > start + data.size) {
                    call.cancel()
                }
                data
            }
        } catch (t: Throwable) {
            if (closed) null else throw t
        } finally {
            if (activeCall === call) {
                activeCall = null
            }
        }
    }

    private fun decryptInPlace(position: Long, buffer: ByteArray, offset: Int, length: Int) {
        val c = cipher ?: return
        val ks = keySpec ?: return
        val hdr = vaultHeader ?: return

        if (position != cipherPosition) {
            val blockIndex = position / 16L
            val intraBlockOffset = (position % 16L).toInt()
            val counterIv = VaultCipher.computeCtrIv(hdr.baseIv, blockIndex)
            c.init(Cipher.DECRYPT_MODE, ks, IvParameterSpec(counterIv))
            if (intraBlockOffset > 0) {
                c.update(ByteArray(intraBlockOffset))
            }
            cipherPosition = position
        }

        val plain = c.update(buffer, offset, length)
        if (plain != null && plain.isNotEmpty()) {
            System.arraycopy(plain, 0, buffer, offset, minOf(plain.size, length))
        }
        cipherPosition += length
    }

    companion object {
        const val DEFAULT_BLOCK_SIZE = 256 * 1024 // 256 KB per cached range block
        const val DEFAULT_MAX_CACHED_BLOCKS = 24  // 6 MB max cache per extractor

        internal fun parseTotalLengthFromContentRange(header: String?): Long? {
            if (header.isNullOrBlank()) return null
            val slashIdx = header.lastIndexOf('/')
            if (slashIdx < 0 || slashIdx == header.lastIndex) return null
            val totalPart = header.substring(slashIdx + 1).trim()
            if (totalPart == "*") return null
            return totalPart.toLongOrNull()
        }

        private fun skipFully(stream: java.io.InputStream, count: Long) {
            var remaining = count
            val buf = ByteArray(16 * 1024)
            while (remaining > 0L) {
                val n = stream.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                if (n <= 0) break
                remaining -= n
            }
        }

        private fun readUpTo(stream: java.io.InputStream, maxBytes: Int): ByteArray {
            val out = ByteArray(maxBytes)
            var filled = 0
            while (filled < maxBytes) {
                val n = stream.read(out, filled, maxBytes - filled)
                if (n <= 0) break
                filled += n
            }
            return if (filled == maxBytes) out else out.copyOf(filled)
        }
    }
}
