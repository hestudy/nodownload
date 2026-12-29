package com.nodownload.app.comic

import android.graphics.Bitmap
import android.graphics.Color
import android.util.Base64
import com.nodownload.app.download.MediaStoreExporter
import com.nodownload.app.download.VideoThumbnailCache
import com.nodownload.app.remote.RemoteFile
import com.nodownload.app.remote.RemoteSettingsStore
import com.nodownload.app.remote.RemoteVaultVideo
import com.nodownload.app.remote.RemoteWorkerRepository
import com.nodownload.app.vault.VaultCipher
import com.nodownload.app.vault.VaultRepository
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class CoverAndThumbnailFeatureTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun makeJpeg(colorInt: Int, width: Int = 200, height: Int = 300): ByteArray {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(colorInt)
        val baos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 92, baos)
        bmp.recycle()
        return baos.toByteArray()
    }

    private fun makeSampleCbz(name: String, pageColors: List<Int>): File {
        val imgs = pageColors.mapIndexed { idx, c ->
            tempFolder.newFile("${name}_$idx.jpg").apply { writeBytes(makeJpeg(c)) }
        }
        return File(tempFolder.root, "$name.cbz").also {
            CbzArchive.packToCbz(imgs, it, title = name)
        }
    }

    private fun dominantChannel(bmp: Bitmap): Char {
        val px = bmp.getPixel(bmp.width / 2, bmp.height / 2)
        val r = Color.red(px)
        val g = Color.green(px)
        val b = Color.blue(px)
        return when {
            r >= g && r >= b -> 'R'
            g >= r && g >= b -> 'G'
            else -> 'B'
        }
    }

    @Test
    fun localComicCoverStoreSupportsDefaultCustomResetAndPreservesIntoVault() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val cbz = makeSampleCbz("local_manga", listOf(Color.RED, Color.GREEN, Color.BLUE))
        val coverStore = ComicCoverStore(context)

        // 1. Default cover is page 0 (RED)
        val initial = coverStore.getOrLoadCover(cbz.absolutePath)
        assertNotNull(initial)
        assertEquals('R', dominantChannel(initial!!))
        assertFalse(coverStore.hasCustomCover(cbz.absolutePath))

        // 2. Custom cover replaces it with GREEN and bumps revision
        val revBefore = coverStore.coverRevision.value
        val greenBytes = makeJpeg(Color.GREEN)
        val setRes = coverStore.setCustomCover(cbz.absolutePath, greenBytes)
        assertTrue(setRes.isSuccess)
        assertEquals('G', dominantChannel(setRes.getOrThrow()))
        assertTrue(coverStore.coverRevision.value > revBefore)
        assertTrue(coverStore.hasCustomCover(cbz.absolutePath))

        // Persists across fresh ComicCoverStore instance
        val freshStore = ComicCoverStore(context)
        val reloaded = freshStore.getOrLoadCover(cbz.absolutePath)
        assertNotNull(reloaded)
        assertEquals('G', dominantChannel(reloaded!!))

        // 3. Hiding into Vault preserves the custom GREEN cover encrypted inside .ctenc
        val localKey = VaultCipher.generateRandomKeyBytes()
        val vaultRepo = VaultRepository(
            context = context,
            exporter = MediaStoreExporter(context),
            publicThumbCache = VideoThumbnailCache(context),
            customKeyProvider = { localKey }
        )
        vaultRepo.setupPins("123456", null, enableBiometric = false)
        val libComic = LibraryComic(
            id = "lib-1",
            title = "本地自定义封面漫画",
            filePath = cbz.absolutePath,
            sizeBytes = cbz.length(),
            pageCount = 3,
            addedAt = System.currentTimeMillis()
        )
        val customBytes = freshStore.readCustomCoverBytes(cbz.absolutePath)
        assertNotNull(customBytes)
        val hidden = vaultRepo.hideExistingLibraryComic(libComic, customCoverBytes = customBytes)
        assertNotNull(hidden.encryptedThumbPath)
        val vaultThumbFile = File(hidden.encryptedThumbPath!!)
        val rawEncThumb = vaultThumbFile.readBytes()
        // Zero plaintext JPEG header on disk
        assertFalse(rawEncThumb.size >= 3 && rawEncThumb[0] == 0xFF.toByte() && rawEncThumb[1] == 0xD8.toByte())
        val decryptedVaultCover = vaultRepo.loadDecryptedComicCover(hidden)
        assertNotNull(decryptedVaultCover)
        assertEquals('G', dominantChannel(decryptedVaultCover!!))

        // 4. Resetting custom cover on a new local CBZ reverts to page 0 (RED)
        val cbz2 = makeSampleCbz("local_manga_2", listOf(Color.RED, Color.BLUE))
        coverStore.setCustomCover(cbz2.absolutePath, makeJpeg(Color.BLUE))
        assertEquals('B', dominantChannel(coverStore.getOrLoadCover(cbz2.absolutePath)!!))
        val resetBmp = coverStore.resetCustomCover(cbz2.absolutePath).getOrThrow()
        assertNotNull(resetBmp)
        assertEquals('R', dominantChannel(resetBmp!!))
        assertFalse(coverStore.hasCustomCover(cbz2.absolutePath))
    }

    @Test
    fun localVaultComicCoverSupportsLazyBackfillCustomUpdateAndReset() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val localKey = VaultCipher.generateRandomKeyBytes()
        val vaultRepo = VaultRepository(
            context = context,
            exporter = MediaStoreExporter(context),
            publicThumbCache = VideoThumbnailCache(context),
            customKeyProvider = { localKey }
        )
        vaultRepo.setupPins("654321", null, enableBiometric = false)

        val cbz = makeSampleCbz("vault_cover_test", listOf(Color.RED, Color.BLUE))
        val ingested = vaultRepo.ingestCbzDirectly(cbz, "加密封面测试")
        assertNotNull(ingested.encryptedThumbPath)

        // Delete encrypted thumb to simulate legacy vault comic without .ctenc
        File(ingested.encryptedThumbPath!!).delete()
        val legacyComic = ingested.copy(encryptedThumbPath = null)
        val backfilled = vaultRepo.loadDecryptedComicCover(legacyComic)
        assertNotNull("Expected lazy zero-plaintext cover backfill from .cenc", backfilled)
        assertEquals('R', dominantChannel(backfilled!!))

        // Update cover to BLUE (custom) and verify revision increments & .ctenc is encrypted
        val revBefore = vaultRepo.coverRevision.value
        val updatedBmp = vaultRepo.updateVaultComicCover(ingested, makeJpeg(Color.BLUE)).getOrThrow()
        assertEquals('B', dominantChannel(updatedBmp))
        assertTrue(vaultRepo.coverRevision.value > revBefore)
        val reloaded = vaultRepo.loadDecryptedComicCover(vaultRepo.comics.value.first { it.id == ingested.id })
        assertNotNull(reloaded)
        assertEquals('B', dominantChannel(reloaded!!))

        // Reset back to page 0 (RED)
        val resetBmp = vaultRepo.resetVaultComicCover(ingested).getOrThrow()
        assertEquals('R', dominantChannel(resetBmp))
    }

    @Test
    fun remotePublicVideoAndComicCoverCachingFallbackAndCustomUpdate() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val redVideoPoster = makeJpeg(Color.RED, 320, 180)
        val blueComicPage0 = makeJpeg(Color.BLUE, 200, 300)
        val greenCustomCover = makeJpeg(Color.GREEN, 200, 300)

        val storedPublicThumbs = ConcurrentHashMap<String, ByteArray>()
        storedPublicThumbs["vid1"] = redVideoPoster
        val thumbGetCounts = ConcurrentHashMap<String, AtomicInteger>()
        val thumbPutCounts = ConcurrentHashMap<String, AtomicInteger>()

        val httpClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                when {
                    req.method == "GET" && path.endsWith("/thumb") -> {
                        val id = path.substringBefore("/thumb").substringAfterLast("/")
                        thumbGetCounts.computeIfAbsent(id) { AtomicInteger(0) }.incrementAndGet()
                        val bytes = storedPublicThumbs[id]
                        if (bytes != null) {
                            Response.Builder()
                                .request(req)
                                .protocol(Protocol.HTTP_1_1)
                                .code(200)
                                .message("OK")
                                .body(bytes.toResponseBody("image/jpeg".toMediaType()))
                                .build()
                        } else {
                            Response.Builder()
                                .request(req)
                                .protocol(Protocol.HTTP_1_1)
                                .code(404)
                                .message("Not Found")
                                .body("""{"error":"thumbnail unavailable"}""".toResponseBody("application/json".toMediaType()))
                                .build()
                        }
                    }

                    req.method == "PUT" && path.endsWith("/thumb") -> {
                        val id = path.substringBefore("/thumb").substringAfterLast("/")
                        val buf = Buffer()
                        req.body!!.writeTo(buf)
                        storedPublicThumbs[id] = buf.readByteArray()
                        thumbPutCounts.computeIfAbsent(id) { AtomicInteger(0) }.incrementAndGet()
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body("""{"id":"$id","hasThumbnail":true}""".toResponseBody("application/json".toMediaType()))
                            .build()
                    }

                    req.method == "GET" && path == "/api/v1/files/comic1/pages/0" -> {
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(blueComicPage0.toResponseBody("image/jpeg".toMediaType()))
                            .build()
                    }

                    else -> Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(404)
                        .message("Not Found")
                        .body("{}".toResponseBody("application/json".toMediaType()))
                        .build()
                }
            }
            .build()

        val settingsStore = RemoteSettingsStore(context)
        settingsStore.save(enabled = true, baseUrl = "http://router.local:8910", token = "tok", defaultTargetRemote = false)
        val thumbDir = tempFolder.newFolder("remote_pub_thumbs")
        val repo = RemoteWorkerRepository(
            settingsStore = settingsStore,
            okHttpClient = httpClient,
            publicThumbCacheDir = thumbDir
        )

        // 1. Remote public video cover loads from /thumb and caches (2nd call hits cache with 0 network GETs)
        val vidFile = RemoteFile(
            id = "vid1",
            title = "远端视频",
            fileName = "vid1.mp4",
            sizeBytes = 10_000L,
            durationMs = 60_000L,
            hasThumbnail = true,
            mediaKind = "video"
        )
        val vidBmp1 = repo.loadRemotePublicCover(vidFile)
        assertNotNull(vidBmp1)
        assertEquals('R', dominantChannel(vidBmp1!!))
        assertEquals(1, thumbGetCounts["vid1"]?.get())

        val vidBmp2 = repo.loadRemotePublicCover(vidFile)
        assertNotNull(vidBmp2)
        assertEquals(1, thumbGetCounts["vid1"]?.get())

        // 2. Remote public comic missing /thumb falls back to /pages/0 and best-effort backfills via PUT /thumb
        val comicFile = RemoteFile(
            id = "comic1",
            title = "远端旧漫画",
            fileName = "comic1.cbz",
            sizeBytes = 20_000L,
            durationMs = 0L,
            hasThumbnail = false,
            mediaKind = "comic",
            pageCount = 2
        )
        val comicBmp = repo.loadRemotePublicCover(comicFile)
        assertNotNull(comicBmp)
        assertEquals('B', dominantChannel(comicBmp!!))
        withTimeout(3_000L) {
            while ((thumbPutCounts["comic1"]?.get() ?: 0) == 0) delay(25L)
        }
        assertNotNull(storedPublicThumbs["comic1"])

        // 3. Custom cover update uploads GREEN to PUT /thumb and bumps coverRevision
        val revBefore = repo.coverRevision.value
        val updated = repo.updateRemotePublicComicCover(comicFile, greenCustomCover).getOrThrow()
        assertEquals('G', dominantChannel(updated))
        assertTrue(repo.coverRevision.value > revBefore)
        assertEquals('G', dominantChannel(repo.loadRemotePublicCover(comicFile)!!))

        // 4. Reset cover restores BLUE page 0
        val reset = repo.resetRemotePublicComicCover(comicFile).getOrThrow()
        assertEquals('B', dominantChannel(reset))
    }

    @Test
    fun remoteVaultVideoAndComicCoversDecryptFallbackBackfillUpdateAndPullPreserve() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val localKey = VaultCipher.generateRandomKeyBytes()
        val vaultRepo = VaultRepository(
            context = context,
            exporter = MediaStoreExporter(context),
            publicThumbCache = VideoThumbnailCache(context),
            customKeyProvider = { localKey }
        )
        vaultRepo.setupPins("123456", null, enableBiometric = false)

        val routerSalt = ByteArray(16) { (it + 11).toByte() }
        val remoteKey = vaultRepo.deriveRemoteVaultKey(routerSalt, requireRealUnlocked = true)!!

        // Build encrypted remote vault CBZ (page 0 = RED, page 1 = BLUE) with NO .tenc initially
        val plainCbz = makeSampleCbz("remote_vault_comic", listOf(Color.RED, Color.BLUE))
        val encComicFile = tempFolder.newFile("remote_vault_comic.enc")
        plainCbz.inputStream().use { inp ->
            encComicFile.outputStream().use { out ->
                VaultCipher.encryptStreamToFile(inp, plainCbz.length(), out, remoteKey)
            }
        }
        val encComicBytes = encComicFile.readBytes()

        // Build encrypted remote vault video blob + encrypted GREEN video poster (.tenc)
        val plainVideoBytes = ByteArray(4096) { (it % 251).toByte() }
        val encVideoFile = tempFolder.newFile("remote_vault_vid.enc")
        encVideoFile.outputStream().use { out ->
            VaultCipher.encryptStreamToFile(plainVideoBytes.inputStream(), plainVideoBytes.size.toLong(), out, remoteKey)
        }
        val encVideoBytes = encVideoFile.readBytes()
        val greenVideoThumbEnc = VaultCipher.encryptGcm(makeJpeg(Color.GREEN, 320, 180), remoteKey)

        val storedVaultThumbs = ConcurrentHashMap<String, ByteArray>()
        storedVaultThumbs["rv_vid1"] = greenVideoThumbEnc
        val vaultThumbPutCount = ConcurrentHashMap<String, AtomicInteger>()

        val httpClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                when {
                    path == "/api/v1/vault/info" -> {
                        val payload = JSONObject().apply {
                            put("saltBase64", Base64.encodeToString(routerSalt, Base64.NO_WRAP))
                            put("fileCount", 2)
                            put("activeTaskCount", 0)
                            put("totalEncBytes", encComicBytes.size + encVideoBytes.size)
                            put("freeSpaceBytes", 1_000_000_000L)
                        }.toString()
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(payload.toResponseBody("application/json".toMediaType()))
                            .build()
                    }

                    req.method == "GET" && path.startsWith("/api/v1/vault/files/") && path.endsWith("/thumb") -> {
                        val id = path.removePrefix("/api/v1/vault/files/").removeSuffix("/thumb")
                        val bytes = storedVaultThumbs[id]
                        if (bytes != null) {
                            Response.Builder()
                                .request(req)
                                .protocol(Protocol.HTTP_1_1)
                                .code(200)
                                .message("OK")
                                .body(bytes.toResponseBody("application/octet-stream".toMediaType()))
                                .build()
                        } else {
                            Response.Builder()
                                .request(req)
                                .protocol(Protocol.HTTP_1_1)
                                .code(404)
                                .message("Not Found")
                                .body("{}".toResponseBody("application/json".toMediaType()))
                                .build()
                        }
                    }

                    req.method == "PUT" && path.startsWith("/api/v1/vault/files/") && path.endsWith("/thumb") -> {
                        val id = path.removePrefix("/api/v1/vault/files/").removeSuffix("/thumb")
                        val buf = Buffer()
                        req.body!!.writeTo(buf)
                        val bodyBytes = buf.readByteArray()
                        // Verify zero plaintext JPEG header leaves the phone
                        assertFalse(bodyBytes.size >= 3 && bodyBytes[0] == 0xFF.toByte() && bodyBytes[1] == 0xD8.toByte())
                        storedVaultThumbs[id] = bodyBytes
                        vaultThumbPutCount.computeIfAbsent(id) { AtomicInteger(0) }.incrementAndGet()
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body("""{"id":"$id","hasThumbnail":true}""".toResponseBody("application/json".toMediaType()))
                            .build()
                    }

                    req.method == "GET" && path.startsWith("/api/v1/vault/files/") && path.endsWith("/stream") -> {
                        val id = path.removePrefix("/api/v1/vault/files/").removeSuffix("/stream")
                        val blob = if (id == "rv_comic1") encComicBytes else encVideoBytes
                        val rangeHeader = req.header("Range")
                        if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
                            val parts = rangeHeader.removePrefix("bytes=").split("-")
                            val start = parts[0].toInt()
                            val end = parts[1].toInt().coerceAtMost(blob.lastIndex)
                            val slice = blob.copyOfRange(start, end + 1)
                            Response.Builder()
                                .request(req)
                                .protocol(Protocol.HTTP_1_1)
                                .code(206)
                                .message("Partial Content")
                                .header("Content-Range", "bytes $start-$end/${blob.size}")
                                .body(slice.toResponseBody("application/octet-stream".toMediaType()))
                                .build()
                        } else {
                            Response.Builder()
                                .request(req)
                                .protocol(Protocol.HTTP_1_1)
                                .code(200)
                                .message("OK")
                                .body(blob.toResponseBody("application/octet-stream".toMediaType()))
                                .build()
                        }
                    }

                    else -> Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(404)
                        .message("Not Found")
                        .body("{}".toResponseBody("application/json".toMediaType()))
                        .build()
                }
            }
            .build()

        val settingsStore = RemoteSettingsStore(context)
        settingsStore.save(enabled = true, baseUrl = "http://router.local:8910", token = "tok", defaultTargetRemote = false)
        val repo = RemoteWorkerRepository(settingsStore = settingsStore, okHttpClient = httpClient)
        assertTrue(repo.resolveRemoteVaultKey(vaultRepo, requireRealUnlocked = true).isSuccess)

        // 1. Remote private video with .tenc decrypts GREEN cover strictly in RAM
        val remoteVaultVideo = RemoteVaultVideo(
            id = "rv_vid1",
            title = "软路由私密视频",
            sizeBytes = plainVideoBytes.size.toLong(),
            durationMs = 30_000L,
            mediaKind = "video",
            hasThumbnail = true
        )
        val rvVidBmp = repo.loadDecryptedRemoteVaultCover(remoteVaultVideo)
        assertNotNull(rvVidBmp)
        assertEquals('G', dominantChannel(rvVidBmp!!))

        // Pulling remote private video to local vault preserves the decrypted GREEN cover encrypted locally
        val pulledLocalVid = repo.pullRemoteVaultVideoToLocalVault(remoteVaultVideo, vaultRepo).getOrThrow()
        assertNotNull(pulledLocalVid.encryptedThumbPath)
        val localPulledVidThumb = vaultRepo.loadDecryptedThumbnail(pulledLocalVid)
        assertNotNull(localPulledVidThumb)
        assertEquals('G', dominantChannel(localPulledVidThumb!!))

        // 2. Remote private comic WITHOUT .tenc falls back to Range page 0 (RED) + backfills encrypted .tenc
        val remoteVaultComic = RemoteVaultVideo(
            id = "rv_comic1",
            title = "软路由旧私密漫画",
            sizeBytes = plainCbz.length(),
            durationMs = 0L,
            mediaKind = "comic",
            pageCount = 2,
            hasThumbnail = false
        )
        val fallbackComicBmp = repo.loadDecryptedRemoteVaultCover(remoteVaultComic)
        assertNotNull(fallbackComicBmp)
        assertEquals('R', dominantChannel(fallbackComicBmp!!))
        withTimeout(3_000L) {
            while ((vaultThumbPutCount["rv_comic1"]?.get() ?: 0) == 0) delay(25L)
        }
        assertNotNull(storedVaultThumbs["rv_comic1"])

        // 3. Update remote private comic cover to BLUE (encrypted end-to-end) and pull back to local vault
        val revBefore = repo.coverRevision.value
        val updatedBlue = repo.updateRemoteVaultComicCover(remoteVaultComic, makeJpeg(Color.BLUE)).getOrThrow()
        assertEquals('B', dominantChannel(updatedBlue))
        assertTrue(repo.coverRevision.value > revBefore)

        val pulledLocalComic = repo.pullRemoteVaultComicToLocalVault(
            remoteVaultComic.copy(hasThumbnail = true),
            vaultRepo
        ).getOrThrow()
        val pulledLocalComicCover = vaultRepo.loadDecryptedComicCover(pulledLocalComic)
        assertNotNull(pulledLocalComicCover)
        assertEquals('B', dominantChannel(pulledLocalComicCover!!))

        // 4. Reset remote private comic cover restores RED page 0
        val resetRed = repo.resetRemoteVaultComicCover(remoteVaultComic.copy(hasThumbnail = true)).getOrThrow()
        assertEquals('R', dominantChannel(resetRed))
    }
}
