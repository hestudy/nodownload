package com.nodownload.app.comic

import com.nodownload.app.vault.VaultCipher
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.Inflater
import java.util.zip.ZipEntry

/**
 * Page-by-page remote comic reader for public `.cbz` files hosted on `remote-worker`.
 * Fetches only the page index on open and streams individual page images on demand.
 */
class RemotePublicCbzPageSource(
    private val okHttpClient: OkHttpClient,
    private val baseUrl: String,
    private val fileId: String,
    private val headers: Map<String, String>
) : CbzPageSource {

    override val pageNames: List<String>
    override val pageCount: Int

    init {
        val cleanBase = baseUrl.trimEnd('/')
        val req = buildRequest("$cleanBase/api/v1/files/$fileId/pages")
        okHttpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IOException("获取远端漫画页表失败 (HTTP ${resp.code})")
            }
            val obj = JSONObject(resp.body?.string().orEmpty())
            val arr = obj.optJSONArray("pages")
            val names = buildList {
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val s = arr.optString(i)
                        if (s.isNotBlank()) add(s)
                    }
                }
            }
            pageNames = names
            pageCount = names.size
        }
    }

    override fun readPageBytes(index: Int): ByteArray {
        val cleanBase = baseUrl.trimEnd('/')
        val req = buildRequest("$cleanBase/api/v1/files/$fileId/pages/$index")
        okHttpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IOException("拉取远端第 ${index + 1} 页失败 (HTTP ${resp.code})")
            }
            return resp.body?.bytes() ?: throw EOFException("远端第 ${index + 1} 页响应为空")
        }
    }

    override fun close() {
        // Stateless HTTP requests; nothing to close
    }

    private fun buildRequest(url: String): Request {
        val b = Request.Builder().url(url).get()
        headers.forEach { (k, v) -> if (v.isNotBlank()) b.header(k, v) }
        return b.build()
    }
}

/**
 * Zero-plaintext, zero-full-download remote comic reader for AES-256-CTR encrypted CBZ blobs
 * stored in the router's `.nodownload_vault/`.
 *
 * Uses HTTP `Range` requests to fetch only the 32-byte NDVLT001 header, ZIP Central Directory,
 * and individual compressed page slices on demand, decrypting strictly in RAM.
 */
class RemoteEncryptedCbzPageSource(
    private val okHttpClient: OkHttpClient,
    private val streamUrl: String,
    private val headers: Map<String, String>,
    private val keyBytes: ByteArray
) : CbzPageSource {

    private data class ZipEntryMeta(
        val name: String,
        val method: Int,
        val compressedSize: Long,
        val uncompressedSize: Long,
        val localHeaderOffset: Long
    )

    private val header: VaultCipher.EncryptedFileHeader
    private val entries: List<ZipEntryMeta>

    override val pageNames: List<String>
    override val pageCount: Int

    init {
        val headerBytes = fetchCipherRange(0L, VaultCipher.HEADER_SIZE.toLong() - 1L)
        header = VaultCipher.parseHeader(headerBytes)

        val parsed = parseCentralDirectory()
            .filter { CbzArchive.isImageEntryName(it.name) }
            .sortedWith(compareBy(CbzArchive.naturalSortComparator()) { it.name })
        entries = parsed
        pageNames = parsed.map { it.name }
        pageCount = parsed.size
    }

    override fun readPageBytes(index: Int): ByteArray {
        val meta = entries[index]
        val estimatedSpan = 30L + meta.name.toByteArray(Charsets.UTF_8).size + 512L + meta.compressedSize
        val safeLen = minOf(estimatedSpan, header.plaintextLength - meta.localHeaderOffset).toInt()
        val chunk = readPlainBytesAt(meta.localHeaderOffset, safeLen)
        require(chunk.size >= 30) { "Truncated ZIP local file header in remote vault CBZ" }

        val lfh = ByteBuffer.wrap(chunk, 0, 30).slice().order(ByteOrder.LITTLE_ENDIAN)
        val sig = lfh.int
        require(sig == 0x04034B50) { "Invalid ZIP local file header signature" }
        val nameLen = lfh.getShort(26).toInt() and 0xFFFF
        val extraLen = lfh.getShort(28).toInt() and 0xFFFF
        val relDataOffset = 30 + nameLen + extraLen
        val compSize = meta.compressedSize.toInt()

        val rawData = if (relDataOffset + compSize <= chunk.size) {
            chunk.copyOfRange(relDataOffset, relDataOffset + compSize)
        } else {
            readPlainBytesAt(meta.localHeaderOffset + relDataOffset.toLong(), compSize)
        }

        return when (meta.method) {
            ZipEntry.STORED -> rawData
            ZipEntry.DEFLATED -> inflateRaw(rawData, meta.uncompressedSize.toInt())
            else -> throw UnsupportedOperationException("Unsupported ZIP method: ${meta.method}")
        }
    }

    override fun close() {
        // Stateless ranged HTTP requests; nothing to close
    }

    private fun readPlainBytesAt(plaintextOffset: Long, length: Int): ByteArray {
        if (length <= 0) return ByteArray(0)
        require(plaintextOffset >= 0L && plaintextOffset + length <= header.plaintextLength) {
            "Remote encrypted CBZ read out of bounds: offset=$plaintextOffset len=$length total=${header.plaintextLength}"
        }
        val start = VaultCipher.HEADER_SIZE + plaintextOffset
        val endInclusive = start + length.toLong() - 1L
        val cipherBytes = fetchCipherRange(start, endInclusive)
        require(cipherBytes.size >= length) {
            "Short HTTP Range response: expected $length bytes, got ${cipherBytes.size}"
        }
        val slice = if (cipherBytes.size == length) cipherBytes else cipherBytes.copyOf(length)
        val cipher = VaultCipher.createCtrCipherAtOffset(keyBytes, header.baseIv, plaintextOffset)
        return cipher.doFinal(slice)
    }

    private fun fetchCipherRange(start: Long, endInclusive: Long): ByteArray {
        val b = Request.Builder()
            .url(streamUrl)
            .get()
            .header("Range", "bytes=$start-$endInclusive")
        headers.forEach { (k, v) ->
            if (!k.equals("Range", ignoreCase = true) && v.isNotBlank()) {
                b.header(k, v)
            }
        }
        okHttpClient.newCall(b.build()).execute().use { resp ->
            if (resp.code != 206 && resp.code != 200) {
                throw IOException("远端私密漫画 Range 请求失败 (HTTP ${resp.code})")
            }
            val bytes = resp.body?.bytes() ?: throw EOFException("空 Range 响应")
            if (resp.code == 200 && start > 0L) {
                // Fallback if a proxy stripped Range and returned full file
                val from = start.toInt().coerceAtMost(bytes.size)
                val to = (endInclusive + 1L).toInt().coerceAtMost(bytes.size)
                return bytes.copyOfRange(from, to)
            }
            return bytes
        }
    }

    private fun parseCentralDirectory(): List<ZipEntryMeta> {
        val totalLen = header.plaintextLength
        require(totalLen >= 22L) { "Encrypted remote CBZ too small to be a valid ZIP" }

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
        require(eocdPos >= 0) { "ZIP EOCD not found in remote encrypted CBZ" }

        val eocd = ByteBuffer.wrap(tail, eocdPos, 22).slice().order(ByteOrder.LITTLE_ENDIAN)
        val totalEntries = eocd.getShort(10).toInt() and 0xFFFF
        val cdSize = eocd.getInt(12).toLong() and 0xFFFFFFFFL
        val cdOffset = eocd.getInt(16).toLong() and 0xFFFFFFFFL

        val cdBytes = if (cdOffset >= tailOffset && (cdOffset - tailOffset + cdSize) <= tail.size) {
            val relStart = (cdOffset - tailOffset).toInt()
            tail.copyOfRange(relStart, relStart + cdSize.toInt())
        } else {
            readPlainBytesAt(cdOffset, cdSize.toInt())
        }

        val buf = ByteBuffer.wrap(cdBytes).order(ByteOrder.LITTLE_ENDIAN)
        val result = ArrayList<ZipEntryMeta>(totalEntries)
        var pos = 0
        while (pos + 46 <= cdBytes.size) {
            if (buf.getInt(pos) != 0x02014B50) break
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
