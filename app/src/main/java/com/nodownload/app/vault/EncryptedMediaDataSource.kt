package com.nodownload.app.vault

import android.media.MediaDataSource
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Android MediaDataSource adapter for MediaMetadataRetriever over AES-256-CTR encrypted vault files.
 * Decrypts arbitrary byte ranges directly in memory with zero plaintext temporary files on disk,
 * reusing a cached Cipher across sequential reads to avoid per-call provider/key re-initialization.
 */
class EncryptedMediaDataSource(
    encryptedFile: File,
    keyBytes: ByteArray
) : MediaDataSource() {

    private val raf: RandomAccessFile
    private val header: VaultCipher.EncryptedFileHeader
    private val keySpec = SecretKeySpec(keyBytes, "AES")
    private val cipher: Cipher = Cipher.getInstance("AES/CTR/NoPadding")
    private var cipherPosition: Long = -1L
    private var scratch = ByteArray(64 * 1024)

    init {
        if (!encryptedFile.exists()) {
            throw IOException("Encrypted vault file not found: ${encryptedFile.absolutePath}")
        }
        raf = RandomAccessFile(encryptedFile, "r")
        val headerBytes = ByteArray(VaultCipher.HEADER_SIZE)
        raf.readFully(headerBytes)
        header = VaultCipher.parseHeader(headerBytes)
    }

    @Synchronized
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (size <= 0) return 0
        if (position < 0L || position >= header.plaintextLength) return -1

        val toRead = minOf(size.toLong(), header.plaintextLength - position).toInt()
        if (scratch.size < toRead) {
            scratch = ByteArray(toRead)
        }

        if (position != cipherPosition) {
            raf.seek(VaultCipher.HEADER_SIZE.toLong() + position)
            val blockIndex = position / 16L
            val intraBlockOffset = (position % 16L).toInt()
            val counterIv = VaultCipher.computeCtrIv(header.baseIv, blockIndex)
            cipher.init(Cipher.DECRYPT_MODE, keySpec, IvParameterSpec(counterIv))
            if (intraBlockOffset > 0) {
                cipher.update(ByteArray(intraBlockOffset))
            }
            cipherPosition = position
        }

        val read = raf.read(scratch, 0, toRead)
        if (read <= 0) return -1

        val decrypted = cipher.update(scratch, 0, read, buffer, offset)
        cipherPosition += read
        return decrypted
    }

    override fun getSize(): Long = header.plaintextLength

    @Synchronized
    override fun close() {
        runCatching { raf.close() }
    }
}
