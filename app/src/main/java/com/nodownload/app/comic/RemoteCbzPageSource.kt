package com.nodownload.app.comic

import android.util.LruCache
import com.nodownload.app.vault.VaultCipher
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.Inflater
import java.util.zip.ZipEntry

/**
 * Shared L0 metadata index cache for remote CBZ comics.
 * - Public comic page lists stay cached across reader opens (0 RTT reopen).
 * - Private vault ZIP Central Directory indexes stay strictly in RAM and are wiped on lock/background.
 */
object RemoteComicMemoryCache {
    internal data class CachedZipEntryMeta(
        val name: String,
        val method: Int,
        val compressedSize: Long,
        val uncompressedSize: Long,
        val localHeaderOffset: Long
    )

    internal data class CachedEncryptedIndex(
        val header: VaultCipher.EncryptedFileHeader,
        val entries: List<CachedZipEntryMeta>,
        val keyFingerprint: String
    )

    private val publicPageNames = ConcurrentHashMap<String, List<String>>()
    private val vaultIndexes = ConcurrentHashMap<String, CachedEncryptedIndex>()

    fun getPublicPages(cacheKey: String): List<String>? = publicPageNames[cacheKey]

    fun putPublicPages(cacheKey: String, pages: List<String>) {
        if (publicPageNames.size > 64) {
            publicPageNames.clear()
        }
        publicPageNames[cacheKey] = pages
    }

    internal fun getVaultIndex(streamUrl: String, keyFingerprint: String): CachedEncryptedIndex? =
        vaultIndexes[streamUrl]?.takeIf { it.keyFingerprint == keyFingerprint }

    internal fun putVaultIndex(streamUrl: String, index: CachedEncryptedIndex) {
        if (vaultIndexes.size > 32) {
            vaultIndexes.clear()
        }
        vaultIndexes[streamUrl] = index
    }

    fun clearVaultCaches() {
        vaultIndexes.clear()
    }

    fun clearAll() {
        publicPageNames.clear()
        vaultIndexes.clear()
    }

    internal fun keyFingerprint(keyBytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(keyBytes)
        return digest.take(8).joinToString("") { "%02x".format(it) }
    }
}

/**
 * Page-by-page remote comic reader for public `.cbz` files hosted on `remote-worker`.
 * Features:
 * - L0 page-list cache (0 RTT reopen)
 * - L2 RAM LRU cache (32 MiB) + optional bounded disk cache for instant back-scroll & reopen
 * - In-flight request deduplication + parallel lookahead prefetching
 * - Optional smooth-mode server downscale (`smoothMaxWidth > 0`) for slow remote links
 */
class RemotePublicCbzPageSource(
    private val okHttpClient: OkHttpClient,
    private val baseUrl: String,
    private val fileId: String,
    private val headers: Map<String, String>,
    private val smoothMaxWidth: Int = 0,
    private val diskCacheDir: File? = null
) : CbzPageSource {

    override val pageNames: List<String>
    override val pageCount: Int

    private val cleanBase = baseUrl.trimEnd('/')
    private val indexCacheKey = "$cleanBase|$fileId"
    private val qualitySuffix = if (smoothMaxWidth > 0) "w$smoothMaxWidth" else "orig"

    // L2 RAM cache for compressed page bytes (32 MiB holds ~40-80 pages)
    private val pageBytesCache = object : LruCache<Int, ByteArray>(32 * 1024) {
        override fun sizeOf(key: Int, value: ByteArray): Int = (value.size / 1024).coerceAtLeast(1)
    }

    // Deduplicates concurrent fetches for the exact same page index
    private val inFlight = ConcurrentHashMap<Int, CompletableFuture<ByteArray>>()

    private val prefetchExecutor = Executors.newFixedThreadPool(3) { r ->
        Thread(r, "comic-public-prefetch").apply { isDaemon = true }
    }

    @Volatile
    private var closed = false

    init {
        val cached = RemoteComicMemoryCache.getPublicPages(indexCacheKey)
        if (cached != null && cached.isNotEmpty()) {
            pageNames = cached
            pageCount = cached.size
        } else {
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
                if (names.isNotEmpty()) {
                    RemoteComicMemoryCache.putPublicPages(indexCacheKey, names)
                }
            }
        }
    }

    override fun readPageBytes(index: Int): ByteArray {
        pageBytesCache.get(index)?.let { return it }
        readDiskCache(index)?.let { bytes ->
            pageBytesCache.put(index, bytes)
            return bytes
        }

        val created = CompletableFuture<ByteArray>()
        val existing = inFlight.putIfAbsent(index, created)
        if (existing != null) {
            return awaitFuture(existing)
        }

        return try {
            val bytes = fetchPageFromNetwork(index)
            pageBytesCache.put(index, bytes)
            writeDiskCache(index, bytes)
            created.complete(bytes)
            bytes
        } catch (t: Throwable) {
            created.completeExceptionally(t)
            throw t
        } finally {
            inFlight.remove(index, created)
        }
    }

    override fun prefetchPages(indices: List<Int>) {
        if (closed || indices.isEmpty()) return
        for (idx in indices) {
            if (closed) break
            if (idx !in 0 until pageCount) continue
            if (pageBytesCache.get(idx) != null || inFlight.containsKey(idx)) continue
            runCatching {
                prefetchExecutor.execute {
                    if (!closed && pageBytesCache.get(idx) == null) {
                        runCatching { readPageBytes(idx) }
                    }
                }
            }
        }
    }

    override fun close() {
        closed = true
        prefetchExecutor.shutdownNow()
        pageBytesCache.evictAll()
    }

    private fun fetchPageFromNetwork(index: Int): ByteArray {
        val query = if (smoothMaxWidth > 0) "?maxWidth=$smoothMaxWidth&q=82" else ""
        val req = buildRequest("$cleanBase/api/v1/files/$fileId/pages/$index$query")
        okHttpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IOException("拉取远端第 ${index + 1} 页失败 (HTTP ${resp.code})")
            }
            return resp.body?.bytes() ?: throw EOFException("远端第 ${index + 1} 页响应为空")
        }
    }

    private fun diskCacheFile(index: Int): File? {
        val root = diskCacheDir ?: return null
        val safeId = fileId.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val dir = File(root, "${safeId}_$qualitySuffix")
        return File(dir, "p_$index.bin")
    }

    private fun readDiskCache(index: Int): ByteArray? {
        val f = diskCacheFile(index) ?: return null
        if (!f.isFile || f.length() < 64L) return null
        return runCatching {
            f.setLastModified(System.currentTimeMillis())
            f.readBytes()
        }.getOrNull()
    }

    private fun writeDiskCache(index: Int, bytes: ByteArray) {
        val f = diskCacheFile(index) ?: return
        runCatching {
            f.parentFile?.mkdirs()
            val tmp = File(f.parentFile, "${f.name}.tmp")
            tmp.writeBytes(bytes)
            if (f.exists()) f.delete()
            if (!tmp.renameTo(f)) {
                tmp.delete()
            }
            pruneDiskCacheIfNeeded(diskCacheDir)
        }
    }

    private fun buildRequest(url: String): Request {
        val b = Request.Builder()
            .url(url)
            .header("Accept-Encoding", "identity")
            .get()
        headers.forEach { (k, v) -> if (v.isNotBlank()) b.header(k, v) }
        return b.build()
    }

    companion object {
        private const val MAX_DISK_CACHE_BYTES = 160L * 1024L * 1024L

        private fun pruneDiskCacheIfNeeded(root: File?) {
            if (root == null || !root.isDirectory) return
            val allFiles = root.walkTopDown().filter { it.isFile && !it.name.endsWith(".tmp") }.toList()
            var total = allFiles.sumOf { it.length() }
            if (total <= MAX_DISK_CACHE_BYTES) return
            val sorted = allFiles.sortedBy { it.lastModified() }
            val target = (MAX_DISK_CACHE_BYTES * 3) / 4
            for (f in sorted) {
                if (total <= target) break
                val len = f.length()
                if (f.delete()) {
                    total -= len
                }
            }
        }
    }
}

/**
 * Zero-plaintext, zero-full-download remote comic reader for AES-256-CTR encrypted CBZ blobs
 * stored in the router's `.nodownload_vault/`.
 *
 * Optimizations:
 * - L0 RAM index cache (0 RTT reopen; cleared immediately on lock/background)
 * - Parallel 1-RTT open (fetches 32B header + trailing ZIP Central Directory concurrently when size is known)
 * - L2 RAM-only compressed page cache (32 MiB, zero disk writes, wiped on close)
 * - Coalesced Batch HTTP Range Prefetching: fetches physically contiguous lookahead pages
 *   in ONE Range request, decrypts in a single CTR pass, and slices into individual pages
 */
class RemoteEncryptedCbzPageSource(
    private val okHttpClient: OkHttpClient,
    private val streamUrl: String,
    private val headers: Map<String, String>,
    private val keyBytes: ByteArray,
    knownTotalCipherBytes: Long = -1L
) : CbzPageSource {

    private val header: VaultCipher.EncryptedFileHeader
    private val entries: List<RemoteComicMemoryCache.CachedZipEntryMeta>

    override val pageNames: List<String>
    override val pageCount: Int

    // RAM-only L2 cache of decrypted raw image bytes (never touches disk; wiped on close)
    private val pageBytesCache = object : LruCache<Int, ByteArray>(32 * 1024) {
        override fun sizeOf(key: Int, value: ByteArray): Int = (value.size / 1024).coerceAtLeast(1)
    }

    // Deduplicates concurrent page fetches (UI + coalesced batch prefetch)
    private val inFlight = ConcurrentHashMap<Int, CompletableFuture<ByteArray>>()

    @Volatile
    private var closed = false

    init {
        val keyFp = RemoteComicMemoryCache.keyFingerprint(keyBytes)
        val cachedIdx = RemoteComicMemoryCache.getVaultIndex(streamUrl, keyFp)
        if (cachedIdx != null) {
            header = cachedIdx.header
            entries = cachedIdx.entries
        } else {
            val (parsedHeader, parsedEntries) = openAndParseIndex(knownTotalCipherBytes)
            header = parsedHeader
            entries = parsedEntries
            RemoteComicMemoryCache.putVaultIndex(
                streamUrl,
                RemoteComicMemoryCache.CachedEncryptedIndex(header, entries, keyFp)
            )
        }
        pageNames = entries.map { it.name }
        pageCount = entries.size
    }

    override fun readPageBytes(index: Int): ByteArray {
        pageBytesCache.get(index)?.let { return it }

        val created = CompletableFuture<ByteArray>()
        val existing = inFlight.putIfAbsent(index, created)
        if (existing != null) {
            return awaitFuture(existing)
        }

        return try {
            val bytes = readSinglePageOverRange(index)
            if (!closed) {
                pageBytesCache.put(index, bytes)
            }
            created.complete(bytes)
            bytes
        } catch (t: Throwable) {
            created.completeExceptionally(t)
            throw t
        } finally {
            inFlight.remove(index, created)
        }
    }

    /**
     * Coalesces physically contiguous uncached lookahead pages into a single HTTP Range request
     * (capped at ~2.5 MiB / 4 pages per batch) to slash Mesh/WAN round-trips.
     */
    override fun prefetchPages(indices: List<Int>) {
        if (closed || indices.isEmpty() || entries.isEmpty()) return
        val wanted = indices
            .filter { it in 0 until pageCount && pageBytesCache.get(it) == null && !inFlight.containsKey(it) }
            .distinct()
        if (wanted.isEmpty()) return

        // Group entries that sit near each other in file offset order
        val sortedByOffset = wanted.sortedBy { entries[it].localHeaderOffset }
        val batches = ArrayList<MutableList<Int>>()
        for (idx in sortedByOffset) {
            val meta = entries[idx]
            val estEnd = estimateEntryEndOffset(meta)
            val currentBatch = batches.lastOrNull()
            if (currentBatch != null && currentBatch.size < MAX_COALESCED_PAGES) {
                val batchStart = entries[currentBatch.first()].localHeaderOffset
                val prevEnd = estimateEntryEndOffset(entries[currentBatch.last()])
                val gap = (meta.localHeaderOffset - prevEnd).coerceAtLeast(0L)
                val newSpan = estEnd - batchStart
                if (gap <= MAX_COALESCED_GAP_BYTES && newSpan <= MAX_COALESCED_BATCH_BYTES) {
                    currentBatch.add(idx)
                    continue
                }
            }
            batches.add(mutableListOf(idx))
        }

        for (batch in batches) {
            if (closed) break
            if (batch.size == 1) {
                runCatching { readPageBytes(batch.first()) }
            } else {
                prefetchCoalescedBatch(batch)
            }
        }
    }

    private fun prefetchCoalescedBatch(batch: List<Int>) {
        // Claim in-flight futures for every page in this batch so concurrent UI reads join this single RTT
        val claimed = LinkedHashMap<Int, CompletableFuture<ByteArray>>()
        for (idx in batch) {
            if (pageBytesCache.get(idx) != null) continue
            val fut = CompletableFuture<ByteArray>()
            if (inFlight.putIfAbsent(idx, fut) == null) {
                claimed[idx] = fut
            }
        }
        if (claimed.isEmpty()) return

        val claimedIndices = claimed.keys.toList()
        try {
            val startOffset = entries[claimedIndices.first()].localHeaderOffset
            val endOffset = claimedIndices.maxOf { estimateEntryEndOffset(entries[it]) }
                .coerceAtMost(header.plaintextLength)
            val spanLen = (endOffset - startOffset).toInt()
            if (spanLen <= 0) {
                throw IOException("Invalid coalesced span")
            }

            val decryptedChunk = readPlainBytesAt(startOffset, spanLen)
            for (idx in claimedIndices) {
                val meta = entries[idx]
                val relStart = (meta.localHeaderOffset - startOffset).toInt()
                val pageBytes = extractPageFromPlainSlice(meta, decryptedChunk, relStart)
                if (!closed) {
                    pageBytesCache.put(idx, pageBytes)
                }
                claimed[idx]?.complete(pageBytes)
            }
        } catch (t: Throwable) {
            claimed.values.forEach { it.completeExceptionally(t) }
        } finally {
            for ((idx, fut) in claimed) {
                inFlight.remove(idx, fut)
            }
        }
    }

    override fun close() {
        closed = true
        pageBytesCache.evictAll()
    }

    private fun readSinglePageOverRange(index: Int): ByteArray {
        val meta = entries[index]
        val estimatedSpan = estimateEntrySpan(meta)
        val safeLen = minOf(estimatedSpan, header.plaintextLength - meta.localHeaderOffset).toInt()
        val chunk = readPlainBytesAt(meta.localHeaderOffset, safeLen)
        return extractPageFromPlainSlice(meta, chunk, 0)
    }

    private fun extractPageFromPlainSlice(
        meta: RemoteComicMemoryCache.CachedZipEntryMeta,
        chunk: ByteArray,
        relStart: Int
    ): ByteArray {
        require(relStart >= 0 && relStart + 30 <= chunk.size) {
            "Truncated ZIP local file header in remote vault CBZ"
        }
        val lfh = ByteBuffer.wrap(chunk, relStart, 30).slice().order(ByteOrder.LITTLE_ENDIAN)
        val sig = lfh.int
        require(sig == 0x04034B50) { "Invalid ZIP local file header signature" }
        val nameLen = lfh.getShort(26).toInt() and 0xFFFF
        val extraLen = lfh.getShort(28).toInt() and 0xFFFF
        val relDataOffset = relStart + 30 + nameLen + extraLen
        val compSize = meta.compressedSize.toInt()

        val rawData = if (relDataOffset + compSize <= chunk.size) {
            chunk.copyOfRange(relDataOffset, relDataOffset + compSize)
        } else {
            readPlainBytesAt(meta.localHeaderOffset + (30 + nameLen + extraLen).toLong(), compSize)
        }

        return when (meta.method) {
            ZipEntry.STORED -> rawData
            ZipEntry.DEFLATED -> inflateRaw(rawData, meta.uncompressedSize.toInt())
            else -> throw UnsupportedOperationException("Unsupported ZIP method: ${meta.method}")
        }
    }

    private fun estimateEntrySpan(meta: RemoteComicMemoryCache.CachedZipEntryMeta): Long =
        30L + meta.name.toByteArray(Charsets.UTF_8).size + 512L + meta.compressedSize

    private fun estimateEntryEndOffset(meta: RemoteComicMemoryCache.CachedZipEntryMeta): Long =
        minOf(meta.localHeaderOffset + estimateEntrySpan(meta), header.plaintextLength)

    private fun openAndParseIndex(
        knownTotalCipherBytes: Long
    ): Pair<VaultCipher.EncryptedFileHeader, List<RemoteComicMemoryCache.CachedZipEntryMeta>> {
        // 1-RTT parallel open when encrypted file size is already known from RemoteVaultVideo metadata
        val expectedPlainLen = knownTotalCipherBytes - VaultCipher.HEADER_SIZE.toLong()
        if (knownTotalCipherBytes >= VaultCipher.HEADER_SIZE.toLong() + 22L && expectedPlainLen >= 22L) {
            val tailWindow = minOf(expectedPlainLen, TAIL_SEARCH_WINDOW_BYTES).toInt()
            val tailCipherStart = knownTotalCipherBytes - tailWindow.toLong()
            val tailCipherEnd = knownTotalCipherBytes - 1L

            val exec = Executors.newSingleThreadExecutor()
            try {
                val tailFuture = exec.submit<ByteArray> {
                    fetchCipherRange(tailCipherStart, tailCipherEnd)
                }
                val headerBytes = fetchCipherRange(0L, VaultCipher.HEADER_SIZE.toLong() - 1L)
                val parsedHeader = VaultCipher.parseHeader(headerBytes)
                val tailCipher = runCatching { tailFuture.get(20, TimeUnit.SECONDS) }.getOrNull()

                if (tailCipher != null &&
                    parsedHeader.plaintextLength == expectedPlainLen &&
                    tailCipher.size >= tailWindow
                ) {
                    val tailPlainOffset = parsedHeader.plaintextLength - tailWindow.toLong()
                    val tailSlice = if (tailCipher.size == tailWindow) tailCipher else tailCipher.copyOf(tailWindow)
                    val tailPlain = VaultCipher.createCtrCipherAtOffset(keyBytes, parsedHeader.baseIv, tailPlainOffset)
                        .doFinal(tailSlice)
                    val entries = parseCentralDirectoryFromTail(parsedHeader, tailPlainOffset, tailPlain)
                    return parsedHeader to entries
                }
                // Fallback if server size differed from cached metadata
                val entries = parseCentralDirectory(parsedHeader)
                return parsedHeader to entries
            } finally {
                exec.shutdownNow()
            }
        }

        val headerBytes = fetchCipherRange(0L, VaultCipher.HEADER_SIZE.toLong() - 1L)
        val parsedHeader = VaultCipher.parseHeader(headerBytes)
        val entries = parseCentralDirectory(parsedHeader)
        return parsedHeader to entries
    }

    private fun readPlainBytesAt(
        plaintextOffset: Long,
        length: Int,
        hdr: VaultCipher.EncryptedFileHeader = header
    ): ByteArray {
        if (length <= 0) return ByteArray(0)
        require(plaintextOffset >= 0L && plaintextOffset + length <= hdr.plaintextLength) {
            "Remote encrypted CBZ read out of bounds: offset=$plaintextOffset len=$length total=${hdr.plaintextLength}"
        }
        val start = VaultCipher.HEADER_SIZE + plaintextOffset
        val endInclusive = start + length.toLong() - 1L
        val cipherBytes = fetchCipherRange(start, endInclusive)
        require(cipherBytes.size >= length) {
            "Short HTTP Range response: expected $length bytes, got ${cipherBytes.size}"
        }
        val slice = if (cipherBytes.size == length) cipherBytes else cipherBytes.copyOf(length)
        val cipher = VaultCipher.createCtrCipherAtOffset(keyBytes, hdr.baseIv, plaintextOffset)
        return cipher.doFinal(slice)
    }

    private fun fetchCipherRange(start: Long, endInclusive: Long): ByteArray {
        val b = Request.Builder()
            .url(streamUrl)
            .get()
            .header("Accept-Encoding", "identity")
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
                val from = start.toInt().coerceAtMost(bytes.size)
                val to = (endInclusive + 1L).toInt().coerceAtMost(bytes.size)
                return bytes.copyOfRange(from, to)
            }
            return bytes
        }
    }

    private fun parseCentralDirectory(
        hdr: VaultCipher.EncryptedFileHeader
    ): List<RemoteComicMemoryCache.CachedZipEntryMeta> {
        val totalLen = hdr.plaintextLength
        require(totalLen >= 22L) { "Encrypted remote CBZ too small to be a valid ZIP" }

        val searchLen = minOf(totalLen, TAIL_SEARCH_WINDOW_BYTES).toInt()
        val tailOffset = totalLen - searchLen
        val tail = readPlainBytesAt(tailOffset, searchLen, hdr)
        return parseCentralDirectoryFromTail(hdr, tailOffset, tail)
    }

    private fun parseCentralDirectoryFromTail(
        hdr: VaultCipher.EncryptedFileHeader,
        tailOffset: Long,
        tail: ByteArray
    ): List<RemoteComicMemoryCache.CachedZipEntryMeta> {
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
            readPlainBytesAt(cdOffset, cdSize.toInt(), hdr)
        }

        val buf = ByteBuffer.wrap(cdBytes).order(ByteOrder.LITTLE_ENDIAN)
        val result = ArrayList<RemoteComicMemoryCache.CachedZipEntryMeta>(totalEntries)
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
            if (CbzArchive.isImageEntryName(name)) {
                result.add(
                    RemoteComicMemoryCache.CachedZipEntryMeta(
                        name = name,
                        method = method,
                        compressedSize = compSize,
                        uncompressedSize = uncompSize,
                        localHeaderOffset = localOffset
                    )
                )
            }
            pos += 46 + nameLen + extraLen + commentLen
        }
        return result.sortedWith(compareBy(CbzArchive.naturalSortComparator()) { it.name })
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

    companion object {
        // 128 KiB tail window covers EOCD + Central Directory for ~1500+ page CBZs in a single Range fetch
        private const val TAIL_SEARCH_WINDOW_BYTES = 131_072L
        private const val MAX_COALESCED_PAGES = 4
        private const val MAX_COALESCED_BATCH_BYTES = 2_500_000L
        private const val MAX_COALESCED_GAP_BYTES = 64L * 1024L
    }
}

private fun awaitFuture(future: CompletableFuture<ByteArray>): ByteArray {
    return try {
        future.get()
    } catch (e: java.util.concurrent.ExecutionException) {
        val cause = e.cause
        if (cause is IOException) throw cause
        throw IOException(cause?.message ?: "并发页加载失败", cause)
    } catch (ie: InterruptedException) {
        Thread.currentThread().interrupt()
        throw IOException("页加载已中断", ie)
    }
}
