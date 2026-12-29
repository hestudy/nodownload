package com.nodownload.app.comic

import com.nodownload.app.vault.VaultCipher
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.Inflater
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

data class CbzSummary(
    val pageCount: Int,
    val imageEntries: List<String>,
    val coverBytes: ByteArray?
)

interface CbzPageSource : Closeable {
    val pageCount: Int
    val pageNames: List<String>
    fun readPageBytes(index: Int): ByteArray
    fun prefetchPages(indices: List<Int>) {}
}

/**
 * Standard CBZ (Comic Book ZIP) packer, inspector, and random-access reader.
 * Supports both plain `.cbz` files and AES-256-CTR encrypted vault `.cenc` archives
 * with ZERO plaintext temp files written to disk.
 */
object CbzArchive {

    private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp")

    fun isImageEntryName(name: String): Boolean {
        if (name.endsWith("/") || name.startsWith("__MACOSX/") || name.substringAfterLast('/').startsWith(".")) {
            return false
        }
        val ext = name.substringAfterLast('.', "").lowercase()
        return ext in IMAGE_EXTENSIONS
    }

    fun naturalSortComparator(): Comparator<String> = Comparator { a, b ->
        naturalCompare(a, b)
    }

    /**
     * Packs ordered image files into a standard `.cbz` archive using STORED entries
     * (images are already compressed; STORED avoids wasted CPU and enables instant random seeking).
     */
    fun packToCbz(
        imageFiles: List<File>,
        outputCbz: File,
        title: String? = null,
        onProgress: ((packed: Int, total: Int) -> Unit)? = null
    ) {
        require(imageFiles.isNotEmpty()) { "至少需要 1 张图片才能打包 CBZ" }
        outputCbz.parentFile?.mkdirs()
        val tempCbz = File(outputCbz.parentFile, "${outputCbz.name}.tmp")
        val padWidth = maxOf(4, imageFiles.size.toString().length)
        val total = imageFiles.size

        try {
            ZipOutputStream(tempCbz.outputStream().buffered(256 * 1024)).use { zos ->
                imageFiles.forEachIndexed { idx, file ->
                    val bytes = file.readBytes()
                    val ext = detectImageExtension(bytes, file.extension)
                    val entryName = "${(idx + 1).toString().padStart(padWidth, '0')}.$ext"
                    writeStoredEntry(zos, entryName, bytes)
                    onProgress?.invoke(idx + 1, total)
                }

                if (!title.isNullOrBlank()) {
                    val xml = buildComicInfoXml(title, total).toByteArray(Charsets.UTF_8)
                    writeStoredEntry(zos, "ComicInfo.xml", xml)
                }
            }
            if (outputCbz.exists()) outputCbz.delete()
            if (!tempCbz.renameTo(outputCbz)) {
                tempCbz.copyTo(outputCbz, overwrite = true)
                tempCbz.delete()
            }
        } catch (t: Throwable) {
            tempCbz.delete()
            throw t
        }
    }

    fun inspectCbz(cbzFile: File, readCover: Boolean = true): CbzSummary {
        ZipFile(cbzFile).use { zip ->
            val names = zip.entries().asSequence()
                .map { it.name }
                .filter { isImageEntryName(it) }
                .sortedWith(naturalSortComparator())
                .toList()
            val cover = if (readCover && names.isNotEmpty()) {
                zip.getEntry(names.first())?.let { entry ->
                    zip.getInputStream(entry).use { it.readBytes() }
                }
            } else null
            return CbzSummary(
                pageCount = names.size,
                imageEntries = names,
                coverBytes = cover
            )
        }
    }

    fun openPlain(cbzFile: File): CbzPageSource = PlainCbzPageSource(cbzFile)

    fun openEncrypted(encFile: File, keyBytes: ByteArray): CbzPageSource =
        EncryptedCbzPageSource(encFile, keyBytes)

    fun detectImageExtension(bytes: ByteArray, fallbackExt: String = "jpg"): String {
        if (bytes.size >= 12) {
            // PNG: 89 50 4E 47
            if (bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() &&
                bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte()
            ) return "png"
            // JPEG: FF D8 FF
            if (bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()) {
                return "jpg"
            }
            // GIF87a / GIF89a
            if (bytes[0] == 'G'.code.toByte() && bytes[1] == 'I'.code.toByte() && bytes[2] == 'F'.code.toByte()) {
                return "gif"
            }
            // RIFF....WEBP
            if (bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
                bytes[2] == 'F'.code.toByte() && bytes[3] == 'F'.code.toByte() &&
                bytes[8] == 'W'.code.toByte() && bytes[9] == 'E'.code.toByte() &&
                bytes[10] == 'B'.code.toByte() && bytes[11] == 'P'.code.toByte()
            ) return "webp"
        }
        val clean = fallbackExt.lowercase().trim()
        return if (clean in IMAGE_EXTENSIONS) {
            if (clean == "jpeg") "jpg" else clean
        } else {
            "jpg"
        }
    }

    private fun writeStoredEntry(zos: ZipOutputStream, name: String, data: ByteArray) {
        val crc = CRC32().apply { update(data) }.value
        val entry = ZipEntry(name).apply {
            method = ZipEntry.STORED
            size = data.size.toLong()
            compressedSize = data.size.toLong()
            this.crc = crc
        }
        zos.putNextEntry(entry)
        zos.write(data)
        zos.closeEntry()
    }

    private fun buildComicInfoXml(title: String, pageCount: Int): String {
        val escaped = title
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
        return """<?xml version="1.0" encoding="utf-8"?>
<ComicInfo>
  <Title>$escaped</Title>
  <PageCount>$pageCount</PageCount>
</ComicInfo>
"""
    }

    private fun naturalCompare(a: String, b: String): Int {
        var ia = 0
        var ib = 0
        while (ia < a.length && ib < b.length) {
            val ca = a[ia]
            val cb = b[ib]
            if (ca.isDigit() && cb.isDigit()) {
                var ea = ia
                while (ea < a.length && a[ea].isDigit()) ea++
                var eb = ib
                while (eb < b.length && b[eb].isDigit()) eb++
                val numA = a.substring(ia, ea).trimStart('0')
                val numB = b.substring(ib, eb).trimStart('0')
                if (numA.length != numB.length) return numA.length.compareTo(numB.length)
                val cmp = numA.compareTo(numB)
                if (cmp != 0) return cmp
                ia = ea
                ib = eb
            } else {
                val cmp = ca.lowercaseChar().compareTo(cb.lowercaseChar())
                if (cmp != 0) return cmp
                ia++
                ib++
            }
        }
        return a.length.compareTo(b.length)
    }
}

class PlainCbzPageSource(cbzFile: File) : CbzPageSource {
    private val zipFile = ZipFile(cbzFile)
    override val pageNames: List<String> = zipFile.entries().asSequence()
        .map { it.name }
        .filter { CbzArchive.isImageEntryName(it) }
        .sortedWith(CbzArchive.naturalSortComparator())
        .toList()

    override val pageCount: Int
        get() = pageNames.size

    @Synchronized
    override fun readPageBytes(index: Int): ByteArray {
        val name = pageNames[index]
        val entry = zipFile.getEntry(name) ?: throw EOFException("CBZ entry missing: $name")
        return zipFile.getInputStream(entry).use { it.readBytes() }
    }

    override fun close() {
        runCatching { zipFile.close() }
    }
}

/**
 * Zero-plaintext random-access reader for AES-256-CTR encrypted CBZ vault blobs (`.cenc`).
 * Parses the ZIP Central Directory directly through CTR byte-offset decryption and reads
 * individual pages on demand without ever writing plaintext bytes to disk.
 */
class EncryptedCbzPageSource(
    encFile: File,
    private val keyBytes: ByteArray
) : CbzPageSource {

    private data class ZipEntryMeta(
        val name: String,
        val method: Int,
        val compressedSize: Long,
        val uncompressedSize: Long,
        val localHeaderOffset: Long
    )

    private val raf = RandomAccessFile(encFile, "r")
    private val header: VaultCipher.EncryptedFileHeader
    private val entries: List<ZipEntryMeta>

    override val pageNames: List<String>
    override val pageCount: Int

    init {
        val headerBuf = ByteArray(VaultCipher.HEADER_SIZE)
        raf.seek(0L)
        raf.readFully(headerBuf)
        header = VaultCipher.parseHeader(headerBuf)

        val parsed = parseCentralDirectory()
            .filter { CbzArchive.isImageEntryName(it.name) }
            .sortedWith(compareBy(CbzArchive.naturalSortComparator()) { it.name })
        entries = parsed
        pageNames = parsed.map { it.name }
        pageCount = parsed.size
    }

    @Synchronized
    override fun readPageBytes(index: Int): ByteArray {
        val meta = entries[index]
        // Local File Header is 30 bytes + nameLen + extraLen
        val lfh = readPlainBytesAt(meta.localHeaderOffset, 30)
        val lfhBuf = ByteBuffer.wrap(lfh).order(ByteOrder.LITTLE_ENDIAN)
        val sig = lfhBuf.int
        require(sig == 0x04034B50) { "Invalid ZIP local file header signature" }
        val nameLen = lfhBuf.getShort(26).toInt() and 0xFFFF
        val extraLen = lfhBuf.getShort(28).toInt() and 0xFFFF
        val dataOffset = meta.localHeaderOffset + 30L + nameLen + extraLen
        val rawData = readPlainBytesAt(dataOffset, meta.compressedSize.toInt())

        return when (meta.method) {
            ZipEntry.STORED -> rawData
            ZipEntry.DEFLATED -> inflateRaw(rawData, meta.uncompressedSize.toInt())
            else -> throw UnsupportedOperationException("Unsupported ZIP compression method: ${meta.method}")
        }
    }

    override fun close() {
        runCatching { raf.close() }
    }

    @Synchronized
    private fun readPlainBytesAt(plaintextOffset: Long, length: Int): ByteArray {
        if (length <= 0) return ByteArray(0)
        require(plaintextOffset >= 0L && plaintextOffset + length <= header.plaintextLength) {
            "Read out of decrypted CBZ bounds: offset=$plaintextOffset len=$length total=${header.plaintextLength}"
        }
        val cipherBytes = ByteArray(length)
        raf.seek(VaultCipher.HEADER_SIZE + plaintextOffset)
        raf.readFully(cipherBytes)
        val cipher = VaultCipher.createCtrCipherAtOffset(keyBytes, header.baseIv, plaintextOffset)
        return cipher.doFinal(cipherBytes)
    }

    private fun parseCentralDirectory(): List<ZipEntryMeta> {
        val totalLen = header.plaintextLength
        require(totalLen >= 22L) { "Encrypted CBZ too small to be a valid ZIP archive" }

        // Search the trailing window (up to 65535 + 22 bytes) for EOCD signature 0x06054B50
        val searchLen = minOf(totalLen, 65_557L).toInt()
        val tailOffset = totalLen - searchLen
        val tail = readPlainBytesAt(tailOffset, searchLen)

        var eocdPos = -1
        for (i in (tail.size - 22) downTo 0) {
            if (tail[i] == 0x50.toByte() &&
                tail[i + 1] == 0x4B.toByte() &&
                tail[i + 2] == 0x05.toByte() &&
                tail[i + 3] == 0x06.toByte()
            ) {
                eocdPos = i
                break
            }
        }
        require(eocdPos >= 0) { "ZIP End of Central Directory not found in encrypted CBZ" }

        val eocd = ByteBuffer.wrap(tail, eocdPos, 22).slice().order(ByteOrder.LITTLE_ENDIAN)
        val totalEntries = eocd.getShort(10).toInt() and 0xFFFF
        val cdSize = eocd.getInt(12).toLong() and 0xFFFFFFFFL
        val cdOffset = eocd.getInt(16).toLong() and 0xFFFFFFFFL

        val cdBytes = readPlainBytesAt(cdOffset, cdSize.toInt())
        val buf = ByteBuffer.wrap(cdBytes).order(ByteOrder.LITTLE_ENDIAN)
        val result = ArrayList<ZipEntryMeta>(totalEntries)
        var pos = 0
        while (pos + 46 <= cdBytes.size) {
            val sig = buf.getInt(pos)
            if (sig != 0x02014B50) break
            val method = buf.getShort(pos + 10).toInt() and 0xFFFF
            val compSize = buf.getInt(pos + 20).toLong() and 0xFFFFFFFFL
            val uncompSize = buf.getInt(pos + 24).toLong() and 0xFFFFFFFFL
            val nameLen = buf.getShort(pos + 28).toInt() and 0xFFFF
            val extraLen = buf.getShort(pos + 30).toInt() and 0xFFFF
            val commentLen = buf.getShort(pos + 32).toInt() and 0xFFFF
            val localOffset = buf.getInt(pos + 42).toLong() and 0xFFFFFFFFL

            val name = String(cdBytes, pos + 46, nameLen, Charsets.UTF_8)
            result.add(
                ZipEntryMeta(
                    name = name,
                    method = method,
                    compressedSize = compSize,
                    uncompressedSize = uncompSize,
                    localHeaderOffset = localOffset
                )
            )
            pos += 46 + nameLen + extraLen + commentLen
        }
        return result
    }

    private fun inflateRaw(compressed: ByteArray, expectedSize: Int): ByteArray {
        val inflater = Inflater(true)
        return try {
            inflater.setInput(compressed)
            val baos = ByteArrayOutputStream(expectedSize.coerceAtLeast(1024))
            val buf = ByteArray(16 * 1024)
            while (!inflater.finished()) {
                val n = inflater.inflate(buf)
                if (n <= 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) break
                } else {
                    baos.write(buf, 0, n)
                }
            }
            baos.toByteArray()
        } finally {
            inflater.end()
        }
    }
}
