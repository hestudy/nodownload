package com.nodownload.app.vault

import android.media.MediaDataSource
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/**
 * Android MediaDataSource adapter for MediaMetadataRetriever over AES-256-CTR encrypted vault files.
 * Decrypts arbitrary byte ranges directly in memory with zero plaintext temporary files on disk.
 */
class EncryptedMediaDataSource(
    encryptedFile: File,
    private val keyBytes: ByteArray
) : MediaDataSource() {

    private val raf: RandomAccessFile
    private val header: VaultCipher.EncryptedFileHeader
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

        raf.seek(VaultCipher.HEADER_SIZE.toLong() + position)
        val read = raf.read(scratch, 0, toRead)
        if (read <= 0) return -1

        val cipher = VaultCipher.createCtrCipherAtOffset(keyBytes, header.baseIv, position)
        return cipher.update(scratch, 0, read, buffer, offset)
    }

    override fun getSize(): Long = header.plaintextLength

    @Synchronized
    override fun close() {
        runCatching { raf.close() }
    }
}
