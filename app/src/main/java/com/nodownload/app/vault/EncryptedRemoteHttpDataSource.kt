package com.nodownload.app.vault

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher

/**
 * Custom Media3 ExoPlayer DataSource that streams AES-256-CTR encrypted (`NDVLT001`) files
 * directly from the remote router over HTTP Range and decrypts on-the-fly in memory with
 * arbitrary byte-offset random seeking and zero plaintext written to disk.
 */
@OptIn(UnstableApi::class)
class EncryptedRemoteHttpDataSource(
    private val okHttpClient: OkHttpClient,
    private val authHeaders: Map<String, String>,
    private val keyBytes: ByteArray
) : BaseDataSource(/* isNetwork = */ true) {

    class Factory(
        private val okHttpClient: OkHttpClient,
        private val authHeaders: Map<String, String>,
        private val keyBytes: ByteArray
    ) : DataSource.Factory {
        private val headerCache = ConcurrentHashMap<String, VaultCipher.EncryptedFileHeader>()

        override fun createDataSource(): DataSource =
            EncryptedRemoteHttpDataSource(okHttpClient, authHeaders, keyBytes).also {
                it.sharedHeaderCache = headerCache
            }
    }

    internal var sharedHeaderCache: ConcurrentHashMap<String, VaultCipher.EncryptedFileHeader>? = null

    private var uri: Uri? = null
    private var response: Response? = null
    private var inputStream: InputStream? = null
    private var cipher: Cipher? = null
    private var bytesRemaining: Long = 0L
    private var opened = false
    private var scratch = ByteArray(64 * 1024)

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        val url = dataSpec.uri.toString()
        transferInitializing(dataSpec)

        val header = fetchOrGetHeader(url)
        val position = dataSpec.position
        if (position < 0L || position > header.plaintextLength) {
            throw IOException("Seek position $position out of bounds (${header.plaintextLength})")
        }

        bytesRemaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
            minOf(dataSpec.length, header.plaintextLength - position)
        } else {
            header.plaintextLength - position
        }

        if (bytesRemaining == 0L) {
            opened = true
            transferStarted(dataSpec)
            return 0L
        }

        val encStart = VaultCipher.HEADER_SIZE.toLong() + position
        val encEnd = encStart + bytesRemaining - 1L

        val reqBuilder = Request.Builder()
            .url(url)
            .header("Range", "bytes=$encStart-$encEnd")
        authHeaders.forEach { (k, v) -> reqBuilder.header(k, v) }

        val resp = okHttpClient.newCall(reqBuilder.build()).execute()
        if (!resp.isSuccessful && resp.code != 206) {
            val code = resp.code
            resp.close()
            throw IOException("Remote vault stream HTTP $code")
        }

        val bodyStream = resp.body?.byteStream() ?: run {
            resp.close()
            throw IOException("Empty response body from remote vault stream")
        }

        // If a proxy ignored Range and returned 200 from byte 0, skip forward safely
        if (resp.code == 200 && encStart > 0L) {
            skipFully(bodyStream, encStart)
        }

        response = resp
        inputStream = bodyStream
        cipher = VaultCipher.createCtrCipherAtOffset(keyBytes, header.baseIv, position)
        opened = true
        transferStarted(dataSpec)
        return bytesRemaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT

        val toRead = minOf(length.toLong(), bytesRemaining).toInt()
        if (scratch.size < toRead) {
            scratch = ByteArray(toRead)
        }

        val read = inputStream?.read(scratch, 0, toRead) ?: -1
        if (read <= 0) {
            return C.RESULT_END_OF_INPUT
        }

        val decrypted = cipher?.update(scratch, 0, read, buffer, offset) ?: 0
        bytesRemaining -= read
        bytesTransferred(decrypted)
        return decrypted
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        uri = null
        cipher = null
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
                if (opened) {
                    opened = false
                    transferEnded()
                }
            }
        }
    }

    private fun fetchOrGetHeader(url: String): VaultCipher.EncryptedFileHeader {
        sharedHeaderCache?.get(url)?.let { return it }

        val reqBuilder = Request.Builder()
            .url(url)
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
