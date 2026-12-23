package com.nodownload.app.vault

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Custom Media3 ExoPlayer DataSource that decrypts AES-256-CTR vault files on the fly
 * with full arbitrary-offset random seeking, 256 KiB read buffering, and zero plaintext
 * temporary files on disk.
 */
@OptIn(UnstableApi::class)
class EncryptedFileDataSource(
    private val keyBytes: ByteArray
) : BaseDataSource(/* isNetwork = */ false) {

    class Factory(private val keyBytes: ByteArray) : DataSource.Factory {
        private val headerCache = ConcurrentHashMap<String, VaultCipher.EncryptedFileHeader>()

        override fun createDataSource(): DataSource = EncryptedFileDataSource(keyBytes).also {
            it.sharedHeaderCache = headerCache
        }
    }

    internal var sharedHeaderCache: ConcurrentHashMap<String, VaultCipher.EncryptedFileHeader>? = null

    private val keySpec = SecretKeySpec(keyBytes, "AES")
    private var cachedCipher: Cipher? = null
    private var uri: Uri? = null
    private var raf: RandomAccessFile? = null
    private var cipher: Cipher? = null
    private var bytesRemaining: Long = 0L
    private var opened = false

    // 256 KiB buffered ciphertext read-ahead to avoid per-atom syscalls and small JNI decrypts
    private val readBuf = ByteArray(READ_BUFFER_BYTES)
    private var bufPos = 0
    private var bufLimit = 0

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        transferInitializing(dataSpec)

        val path = dataSpec.uri.path ?: throw IOException("Missing path in vault URI")
        val file = File(path)
        if (!file.exists()) throw IOException("Encrypted vault file not found: $path")

        val randomAccess = RandomAccessFile(file, "r")
        raf = randomAccess

        val header = sharedHeaderCache?.get(path) ?: run {
            val headerBytes = ByteArray(VaultCipher.HEADER_SIZE)
            randomAccess.readFully(headerBytes)
            VaultCipher.parseHeader(headerBytes).also { sharedHeaderCache?.put(path, it) }
        }

        val position = dataSpec.position
        if (position < 0L || position > header.plaintextLength) {
            throw IOException("Seek position $position exceeds plaintext length ${header.plaintextLength}")
        }

        randomAccess.seek(VaultCipher.HEADER_SIZE.toLong() + position)
        bufPos = 0
        bufLimit = 0
        cipher = initCtrCipherAtOffset(header.baseIv, position)

        bytesRemaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
            minOf(dataSpec.length, header.plaintextLength - position)
        } else {
            header.plaintextLength - position
        }

        opened = true
        transferStarted(dataSpec)
        return bytesRemaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT

        val toRead = minOf(length.toLong(), bytesRemaining).toInt()
        if (bufPos >= bufLimit) {
            val fillSize = minOf(readBuf.size.toLong(), bytesRemaining).toInt()
            val n = raf?.read(readBuf, 0, fillSize) ?: -1
            if (n <= 0) {
                return C.RESULT_END_OF_INPUT
            }
            bufPos = 0
            bufLimit = n
        }

        val chunk = minOf(toRead, bufLimit - bufPos)
        val decrypted = cipher?.update(readBuf, bufPos, chunk, buffer, offset) ?: 0
        bufPos += chunk
        bytesRemaining -= chunk
        bytesTransferred(decrypted)
        return decrypted
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        uri = null
        cipher = null
        bufPos = 0
        bufLimit = 0
        try {
            raf?.close()
        } finally {
            raf = null
            if (opened) {
                opened = false
                transferEnded()
            }
        }
    }

    private fun initCtrCipherAtOffset(baseIv: ByteArray, byteOffset: Long): Cipher {
        val blockIndex = byteOffset / 16L
        val intraBlockOffset = (byteOffset % 16L).toInt()
        val counterIv = VaultCipher.computeCtrIv(baseIv, blockIndex)
        val c = cachedCipher ?: Cipher.getInstance("AES/CTR/NoPadding").also { cachedCipher = it }
        c.init(Cipher.DECRYPT_MODE, keySpec, IvParameterSpec(counterIv))
        if (intraBlockOffset > 0) {
            c.update(ByteArray(intraBlockOffset))
        }
        return c
    }

    companion object {
        private const val READ_BUFFER_BYTES = 256 * 1024
    }
}
