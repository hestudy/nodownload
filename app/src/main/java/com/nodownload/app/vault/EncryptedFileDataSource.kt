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
import javax.crypto.Cipher

/**
 * Custom Media3 ExoPlayer DataSource that decrypts AES-256-CTR vault files on the fly
 * with full arbitrary-offset random seeking and zero plaintext temporary files on disk.
 */
@OptIn(UnstableApi::class)
class EncryptedFileDataSource(
    private val keyBytes: ByteArray
) : BaseDataSource(/* isNetwork = */ false) {

    class Factory(private val keyBytes: ByteArray) : DataSource.Factory {
        override fun createDataSource(): DataSource = EncryptedFileDataSource(keyBytes)
    }

    private var uri: Uri? = null
    private var raf: RandomAccessFile? = null
    private var cipher: Cipher? = null
    private var bytesRemaining: Long = 0L
    private var opened = false
    private var scratch = ByteArray(64 * 1024)

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        transferInitializing(dataSpec)

        val path = dataSpec.uri.path ?: throw IOException("Missing path in vault URI")
        val file = File(path)
        if (!file.exists()) throw IOException("Encrypted vault file not found: $path")

        val randomAccess = RandomAccessFile(file, "r")
        raf = randomAccess

        val headerBytes = ByteArray(VaultCipher.HEADER_SIZE)
        randomAccess.readFully(headerBytes)
        val header = VaultCipher.parseHeader(headerBytes)

        val position = dataSpec.position
        if (position > header.plaintextLength) {
            throw IOException("Seek position $position exceeds plaintext length ${header.plaintextLength}")
        }

        randomAccess.seek(VaultCipher.HEADER_SIZE.toLong() + position)
        cipher = VaultCipher.createCtrCipherAtOffset(keyBytes, header.baseIv, position)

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
        if (scratch.size < toRead) {
            scratch = ByteArray(toRead)
        }

        val read = raf?.read(scratch, 0, toRead) ?: -1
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
            raf?.close()
        } finally {
            raf = null
            if (opened) {
                opened = false
                transferEnded()
            }
        }
    }
}
