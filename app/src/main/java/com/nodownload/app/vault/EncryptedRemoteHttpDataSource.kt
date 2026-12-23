package com.nodownload.app.vault

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher

/**
 * Custom Media3 ExoPlayer DataSource that streams AES-256-CTR encrypted (`NDVLT001`) files
 * directly from the remote router over bounded HTTP Range chunks and decrypts on-the-fly in
 * memory with arbitrary byte-offset random seeking, automatic transparent mid-stream recovery
 * on premature EOF/socket resets, and zero plaintext written to disk.
 */
@OptIn(UnstableApi::class)
class EncryptedRemoteHttpDataSource(
    private val okHttpClient: OkHttpClient,
    private val authHeaders: Map<String, String>,
    private val keyBytes: ByteArray,
    private val chunkSizeBytes: Long = DEFAULT_CHUNK_SIZE_BYTES
) : BaseDataSource(/* isNetwork = */ true) {

    class Factory(
        private val okHttpClient: OkHttpClient,
        private val authHeaders: Map<String, String>,
        private val keyBytes: ByteArray,
        private val transferListener: TransferListener? = null
    ) : DataSource.Factory {
        private val headerCache = ConcurrentHashMap<String, VaultCipher.EncryptedFileHeader>()

        override fun createDataSource(): DataSource =
            EncryptedRemoteHttpDataSource(okHttpClient, authHeaders, keyBytes).also { ds ->
                ds.sharedHeaderCache = headerCache
                transferListener?.let { ds.addTransferListener(it) }
            }
    }

    internal var sharedHeaderCache: ConcurrentHashMap<String, VaultCipher.EncryptedFileHeader>? = null

    private var uri: Uri? = null
    private var activeUrl: String? = null
    private var activeHeader: VaultCipher.EncryptedFileHeader? = null
    private var activeCall: Call? = null
    private var response: Response? = null
    private var inputStream: InputStream? = null
    private var cipher: Cipher? = null
    private var currentPlaintextPos: Long = 0L
    private var bytesRemaining: Long = 0L
    private var chunkBytesRemaining: Long = 0L
    private var opened = false
    @Volatile
    private var closed = false
    private var scratch = ByteArray(64 * 1024)

    // Captures raw prefix bytes [0..MAX_PREFIX_BYTES) during playback startup so RemoteHttpMediaDataSource
    // can parse NDVLT001 header + MP4 moov in 0 RTT without duplicate HTTP traffic over Mesh.
    private var prefixCaptureBuf: ByteArrayOutputStream? = null
    private var prefixCaptureTotalRawSize: Long = -1L

    override fun open(dataSpec: DataSpec): Long {
        closed = false
        uri = dataSpec.uri
        val url = dataSpec.uri.toString()
        activeUrl = url
        transferInitializing(dataSpec)

        val position = dataSpec.position
        if (position < 0L) {
            throw IOException("Seek position $position must be non-negative")
        }

        // Single-RTT fast path: when starting from byte 0 with no cached header yet, fetch header + first bounded chunk in ONE request
        val cachedHeader = sharedHeaderCache?.get(url)
        if (cachedHeader == null && position == 0L) {
            return openFromZeroInlineHeader(dataSpec, url)
        }

        val header = cachedHeader ?: fetchOrGetHeader(url)
        activeHeader = header
        if (position > header.plaintextLength) {
            throw IOException("Seek position $position out of bounds (${header.plaintextLength})")
        }

        bytesRemaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
            minOf(dataSpec.length, header.plaintextLength - position)
        } else {
            header.plaintextLength - position
        }
        currentPlaintextPos = position
        chunkBytesRemaining = 0L
        prefixCaptureBuf = null

        if (bytesRemaining == 0L) {
            opened = true
            transferStarted(dataSpec)
            return 0L
        }

        openChunkAtCurrentPosWithRetry()
        opened = true
        transferStarted(dataSpec)
        return bytesRemaining
    }

    private fun openFromZeroInlineHeader(dataSpec: DataSpec, url: String): Long {
        val requestedPlainLen = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
            minOf(dataSpec.length, chunkSizeBytes)
        } else {
            chunkSizeBytes
        }
        val endByte = VaultCipher.HEADER_SIZE.toLong() + requestedPlainLen - 1L
        val rangeHeader = "bytes=0-$endByte"

        val reqBuilder = Request.Builder()
            .url(url)
            .header("Accept-Encoding", "identity")
            .header("Range", rangeHeader)
        authHeaders.forEach { (k, v) -> reqBuilder.header(k, v) }

        val call = okHttpClient.newCall(reqBuilder.build())
        activeCall = call
        val resp = call.execute()
        if (!resp.isSuccessful && resp.code != 206) {
            val code = resp.code
            resp.close()
            activeCall = null
            throw HttpStatusException(code, "Remote vault stream HTTP $code")
        }

        val rawStream = resp.body?.byteStream() ?: run {
            resp.close()
            activeCall = null
            throw IOException("Empty response body from remote vault stream")
        }
        val bodyStream = BufferedInputStream(rawStream, READ_BUFFER_BYTES)
        val headerBytes = ByteArray(VaultCipher.HEADER_SIZE)
        val header = try {
            var offset = 0
            while (offset < VaultCipher.HEADER_SIZE) {
                val n = bodyStream.read(headerBytes, offset, VaultCipher.HEADER_SIZE - offset)
                if (n <= 0) throw IOException("Truncated remote vault header ($offset bytes)")
                offset += n
            }
            VaultCipher.parseHeader(headerBytes).also { sharedHeaderCache?.put(url, it) }
        } catch (t: Throwable) {
            call.cancel()
            runCatching { bodyStream.close() }
            runCatching { resp.close() }
            activeCall = null
            throw t
        }

        activeHeader = header
        bytesRemaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
            minOf(dataSpec.length, header.plaintextLength)
        } else {
            header.plaintextLength
        }
        currentPlaintextPos = 0L

        // Determine how many plaintext bytes this initial HTTP response will deliver
        val totalRawSize = RemoteHttpMediaDataSource.parseTotalLengthFromContentRange(resp.header("Content-Range"))
            ?: (VaultCipher.HEADER_SIZE.toLong() + header.plaintextLength)
        chunkBytesRemaining = if (resp.code == 206) {
            minOf(bytesRemaining, requestedPlainLen)
        } else {
            bytesRemaining
        }

        // Start capturing raw prefix bytes [0..MAX_PREFIX_BYTES) for 0-RTT live frame preview
        if (RemotePrefixCache.get(url) == null) {
            val initCap = minOf(RemotePrefixCache.MAX_PREFIX_BYTES.toLong(), totalRawSize)
                .toInt()
                .coerceAtLeast(VaultCipher.HEADER_SIZE)
            val cap = ByteArrayOutputStream(initCap)
            cap.write(headerBytes)
            prefixCaptureBuf = cap
            prefixCaptureTotalRawSize = totalRawSize
        }

        if (bytesRemaining == 0L) {
            flushPrefixCapture(url)
            call.cancel()
            runCatching { bodyStream.close() }
            runCatching { resp.close() }
            activeCall = null
            opened = true
            transferStarted(dataSpec)
            return 0L
        }

        response = resp
        inputStream = bodyStream
        cipher = VaultCipher.createCtrCipherAtOffset(keyBytes, header.baseIv, 0L)
        opened = true
        transferStarted(dataSpec)
        return bytesRemaining
    }

    private fun openChunkAtCurrentPosWithRetry() {
        var lastError: IOException? = null
        for (attempt in 0 until MAX_RECONNECT_ATTEMPTS) {
            if (closed || Thread.currentThread().isInterrupted) {
                throw IOException("Remote vault stream canceled")
            }
            try {
                openChunkAtCurrentPos()
                return
            } catch (httpErr: HttpStatusException) {
                closeActiveChunk(cancelInFlight = true)
                throw httpErr
            } catch (ioe: IOException) {
                closeActiveChunk(cancelInFlight = true)
                if (closed || Thread.currentThread().isInterrupted) {
                    throw ioe
                }
                lastError = ioe
                if (attempt + 1 < MAX_RECONNECT_ATTEMPTS) {
                    try {
                        Thread.sleep(RECONNECT_BACKOFF_MS[attempt.coerceAtMost(RECONNECT_BACKOFF_MS.lastIndex)])
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        throw ioe
                    }
                }
            }
        }
        throw lastError ?: IOException("Failed to open remote vault chunk")
    }

    private fun openChunkAtCurrentPos() {
        val url = activeUrl ?: throw IOException("Remote vault URL missing")
        val header = activeHeader ?: throw IOException("Remote vault header missing")

        val chunkLen = minOf(bytesRemaining, chunkSizeBytes)
        val encStart = VaultCipher.HEADER_SIZE.toLong() + currentPlaintextPos
        val encEnd = encStart + chunkLen - 1L

        val reqBuilder = Request.Builder()
            .url(url)
            .header("Accept-Encoding", "identity")
            .header("Range", "bytes=$encStart-$encEnd")
        authHeaders.forEach { (k, v) -> reqBuilder.header(k, v) }

        val call = okHttpClient.newCall(reqBuilder.build())
        activeCall = call
        val resp = call.execute()
        if (!resp.isSuccessful && resp.code != 206) {
            val code = resp.code
            resp.close()
            activeCall = null
            throw HttpStatusException(code, "Remote vault stream HTTP $code")
        }

        val rawStream = resp.body?.byteStream() ?: run {
            resp.close()
            activeCall = null
            throw IOException("Empty response body from remote vault stream")
        }
        val bodyStream = BufferedInputStream(rawStream, READ_BUFFER_BYTES)

        // If a proxy ignored Range and returned 200 from byte 0, skip forward safely
        if (resp.code == 200 && encStart > 0L) {
            skipFully(bodyStream, encStart)
        }

        response = resp
        inputStream = bodyStream
        chunkBytesRemaining = if (resp.code == 206) chunkLen else bytesRemaining
        cipher = VaultCipher.createCtrCipherAtOffset(keyBytes, header.baseIv, currentPlaintextPos)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT

        var retries = 0
        while (true) {
            if (chunkBytesRemaining <= 0L || inputStream == null) {
                closeActiveChunk(cancelInFlight = false)
                openChunkAtCurrentPosWithRetry()
            }

            val toRead = minOf(length.toLong(), bytesRemaining, chunkBytesRemaining).toInt()
            if (scratch.size < toRead) {
                scratch = ByteArray(toRead)
            }

            val readResult = try {
                inputStream?.read(scratch, 0, toRead) ?: -1
            } catch (ioe: IOException) {
                if (!closed && !Thread.currentThread().isInterrupted && retries < MAX_RECONNECT_ATTEMPTS - 1) {
                    retries++
                    closeActiveChunk(cancelInFlight = true)
                    try {
                        Thread.sleep(RECONNECT_BACKOFF_MS[(retries - 1).coerceAtMost(RECONNECT_BACKOFF_MS.lastIndex)])
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        throw ioe
                    }
                    continue
                }
                throw ioe
            }

            if (readResult <= 0) {
                // Unexpected premature EOF while bytesRemaining > 0: reconnect transparently at currentPlaintextPos
                if (!closed && !Thread.currentThread().isInterrupted && retries < MAX_RECONNECT_ATTEMPTS - 1) {
                    retries++
                    closeActiveChunk(cancelInFlight = true)
                    continue
                }
                throw IOException("Unexpected EOF from remote vault stream at offset $currentPlaintextPos ($bytesRemaining bytes remaining)")
            }

            // Capture raw prefix ciphertext for 0-RTT live preview moov parsing
            prefixCaptureBuf?.let { cap ->
                if (cap.size().toLong() == VaultCipher.HEADER_SIZE.toLong() + currentPlaintextPos) {
                    val spaceLeft = RemotePrefixCache.MAX_PREFIX_BYTES - cap.size()
                    if (spaceLeft > 0) {
                        cap.write(scratch, 0, minOf(readResult, spaceLeft))
                    }
                    if (cap.size() >= RemotePrefixCache.MAX_PREFIX_BYTES ||
                        currentPlaintextPos + readResult >= (activeHeader?.plaintextLength ?: Long.MAX_VALUE)
                    ) {
                        activeUrl?.let { flushPrefixCapture(it) }
                    }
                } else {
                    prefixCaptureBuf = null
                }
            }

            val decrypted = cipher?.update(scratch, 0, readResult, buffer, offset) ?: 0
            currentPlaintextPos += readResult
            bytesRemaining -= readResult
            chunkBytesRemaining -= readResult
            if (chunkBytesRemaining == 0L) {
                // Chunk completed cleanly; release response back to OkHttp Keep-Alive pool immediately
                closeActiveChunk(cancelInFlight = false)
            }
            bytesTransferred(decrypted)
            return decrypted
        }
    }

    private fun flushPrefixCapture(url: String) {
        val cap = prefixCaptureBuf ?: return
        prefixCaptureBuf = null
        if (cap.size() > VaultCipher.HEADER_SIZE && prefixCaptureTotalRawSize > 0L) {
            RemotePrefixCache.put(url, cap.toByteArray(), prefixCaptureTotalRawSize)
        }
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        closed = true
        activeUrl?.let { flushPrefixCapture(it) }
        uri = null
        activeUrl = null
        activeHeader = null
        cipher = null
        closeActiveChunk(cancelInFlight = chunkBytesRemaining > 0L)
        chunkBytesRemaining = 0L
        bytesRemaining = 0L
        if (opened) {
            opened = false
            transferEnded()
        }
    }

    private fun closeActiveChunk(cancelInFlight: Boolean) {
        // Cancel the in-flight HTTP call only when aborting mid-chunk so completed 2 MiB chunks
        // return their TCP socket cleanly to OkHttp's HTTP/1.1 Keep-Alive pool.
        if (cancelInFlight) {
            try {
                activeCall?.cancel()
            } catch (_: Throwable) {
            }
        }
        activeCall = null
        try {
            inputStream?.close()
        } catch (_: Throwable) {
        } finally {
            inputStream = null
            try {
                response?.close()
            } catch (_: Throwable) {
            } finally {
                response = null
            }
        }
    }

    private class HttpStatusException(val statusCode: Int, message: String) : IOException(message)

    companion object {
        private const val READ_BUFFER_BYTES = 256 * 1024
        const val DEFAULT_CHUNK_SIZE_BYTES = 2L * 1024 * 1024 // 2 MiB bounded Range chunks keep Keep-Alive healthy across pauses
        private const val MAX_RECONNECT_ATTEMPTS = 3
        private val RECONNECT_BACKOFF_MS = longArrayOf(150L, 400L, 800L)
    }

    private fun fetchOrGetHeader(url: String): VaultCipher.EncryptedFileHeader {
        sharedHeaderCache?.get(url)?.let { return it }

        RemotePrefixCache.get(url)?.let { cached ->
            if (cached.prefixBytes.size >= VaultCipher.HEADER_SIZE) {
                val parsed = VaultCipher.parseHeader(cached.prefixBytes)
                sharedHeaderCache?.put(url, parsed)
                return parsed
            }
        }

        val reqBuilder = Request.Builder()
            .url(url)
            .header("Accept-Encoding", "identity")
            .header("Range", "bytes=0-${VaultCipher.HEADER_SIZE - 1}")
        authHeaders.forEach { (k, v) -> reqBuilder.header(k, v) }

        okHttpClient.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful && resp.code != 206) {
                throw IOException("Failed to fetch remote vault header: HTTP ${resp.code}")
            }
            val stream = resp.body?.byteStream()
                ?: throw IOException("Empty remote vault header response")
            val headerBytes = ByteArray(VaultCipher.HEADER_SIZE)
            var offset = 0
            while (offset < VaultCipher.HEADER_SIZE) {
                val n = stream.read(headerBytes, offset, VaultCipher.HEADER_SIZE - offset)
                if (n <= 0) throw IOException("Truncated remote vault header ($offset bytes)")
                offset += n
            }
            val parsed = VaultCipher.parseHeader(headerBytes)
            sharedHeaderCache?.put(url, parsed)
            return parsed
        }
    }

    private fun skipFully(stream: InputStream, count: Long) {
        var remaining = count
        val buf = ByteArray(16 * 1024)
        while (remaining > 0L) {
            val n = stream.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
            if (n <= 0) throw IOException("Unexpected EOF skipping $count bytes")
            remaining -= n
        }
    }
}
