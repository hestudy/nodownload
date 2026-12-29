package com.nodownload.app.comic

import android.graphics.Bitmap
import android.graphics.Color
import android.util.Base64
import com.nodownload.app.download.DownloadManager
import com.nodownload.app.download.DownloadSettingsStore
import com.nodownload.app.download.DownloadStatus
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
import org.junit.Assert.assertArrayEquals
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
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ComicRemoteTransferAndFallbackTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun makeRealJpeg(colorInt: Int, width: Int = 180, height: Int = 240): ByteArray {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(colorInt)
        val baos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 92, baos)
        bmp.recycle()
        return baos.toByteArray()
    }

    private fun makeSampleCbz(name: String, pages: List<ByteArray>): File {
        val imgs = pages.mapIndexed { idx, bytes ->
            tempFolder.newFile("${name}_$idx.jpg").apply { writeBytes(bytes) }
        }
        return File(tempFolder.root, "$name.cbz").also {
            CbzArchive.packToCbz(imgs, it, title = name)
        }
    }

    @Test
    fun failedRemoteComicUploadCanSaveLocallyWithoutRedownloadForBothPublicAndPrivate() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val p0 = makeRealJpeg(Color.RED)
        val p1 = makeRealJpeg(Color.BLUE)
        val failNetworkAfterFirstFetch = AtomicBoolean(false)
        val imageFetches = AtomicInteger(0)

        val httpClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                if (failNetworkAfterFirstFetch.get()) {
                    throw IOException("Network should NOT be touched when saving already-packed CBZ locally")
                }
                imageFetches.incrementAndGet()
                val bodyBytes = if (req.url.encodedPath.endsWith("0.jpg")) p0 else p1
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(bodyBytes.toResponseBody("image/jpeg".toMediaType()))
                    .build()
            }
            .build()

        val localKey = VaultCipher.generateRandomKeyBytes()
        val exporter = MediaStoreExporter(context)
        val thumbCache = VideoThumbnailCache(context)
        val vaultRepo = VaultRepository(context, exporter, thumbCache, customKeyProvider = { localKey })
        vaultRepo.setupPins("123456", null, enableBiometric = false)

        val dm = DownloadManager(
            context = context,
            okHttpClient = httpClient,
            settingsStore = DownloadSettingsStore(context),
            thumbnailCache = thumbCache,
            vaultRepository = vaultRepo,
            remoteComicUploader = { _, _, _ -> Result.failure(IOException("软路由连接断开")) }
        )

        // 1. Public comic upload fails -> save locally without re-downloading
        val pubSpec = ComicDownloadSpec(
            mode = ComicExtractionMode.WEBTOON,
            pageUrl = "https://comic.test/pub/1",
            imageUrls = listOf("https://comic.test/0.jpg", "https://comic.test/1.jpg"),
            uploadToRemoteAfterPack = true
        )
        val pubEnq = dm.enqueueComic("公有失败兜底漫画", pubSpec, emptyMap(), isPrivate = false)
        val pubTaskId = pubEnq.taskId!!

        withTimeout(10_000L) {
            while (dm.tasks.value.firstOrNull { it.id == pubTaskId }?.status != DownloadStatus.FAILED) {
                delay(40L)
            }
        }
        val failedPubTask = dm.tasks.value.first { it.id == pubTaskId }
        assertTrue(failedPubTask.isRemoteComicUpload)
        assertEquals(2, imageFetches.get())

        // Cut network completely to prove zero re-download
        failNetworkAfterFirstFetch.set(true)
        var pubSaveResult: Result<Unit>? = null
        dm.saveFailedComicUploadToLocal(pubTaskId) { pubSaveResult = it }
        withTimeout(10_000L) {
            while (pubSaveResult == null) delay(40L)
        }
        assertTrue("Expected local save success: ${pubSaveResult?.exceptionOrNull()}", pubSaveResult!!.isSuccess)
        val completedPub = dm.tasks.value.first { it.id == pubTaskId }
        assertEquals(DownloadStatus.COMPLETED, completedPub.status)
        assertNotNull(completedPub.outputFilePath)
        val exportedFile = File(completedPub.outputFilePath!!)
        assertTrue(exportedFile.exists())
        CbzArchive.openPlain(exportedFile).use { src ->
            assertEquals(2, src.pageCount)
            assertArrayEquals(p0, src.readPageBytes(0))
            assertArrayEquals(p1, src.readPageBytes(1))
        }

        // 2. Private comic upload fails -> encrypt & save locally to Private Vault without re-downloading
        failNetworkAfterFirstFetch.set(false)
        val privSpec = ComicDownloadSpec(
            mode = ComicExtractionMode.WEBTOON,
            pageUrl = "https://comic.test/priv/2",
            imageUrls = listOf("https://comic.test/0.jpg", "https://comic.test/1.jpg"),
            uploadToRemoteAfterPack = true
        )
        val privEnq = dm.enqueueComic("私密失败兜底漫画", privSpec, emptyMap(), isPrivate = true)
        val privTaskId = privEnq.taskId!!

        withTimeout(10_000L) {
            while (dm.tasks.value.firstOrNull { it.id == privTaskId }?.status != DownloadStatus.FAILED) {
                delay(40L)
            }
        }
        assertTrue(dm.tasks.value.first { it.id == privTaskId }.isRemoteComicUpload)

        failNetworkAfterFirstFetch.set(true)
        var privSaveResult: Result<Unit>? = null
        dm.saveFailedComicUploadToLocal(privTaskId) { privSaveResult = it }
        withTimeout(10_000L) {
            while (privSaveResult == null) delay(40L)
        }
        assertTrue("Expected private local save success: ${privSaveResult?.exceptionOrNull()}", privSaveResult!!.isSuccess)
        // Private task must be removed from public task queue and stored strictly encrypted in vault
        assertTrue(dm.tasks.value.none { it.id == privTaskId })
        val savedVaultComic = vaultRepo.comics.value.firstOrNull { it.title == "私密失败兜底漫画" }
        assertNotNull(savedVaultComic)
        assertEquals(2, savedVaultComic!!.pageCount)
        CbzArchive.openEncrypted(File(savedVaultComic.encryptedFilePath), localKey).use { src ->
            assertEquals(2, src.pageCount)
            assertArrayEquals(p0, src.readPageBytes(0))
            assertArrayEquals(p1, src.readPageBytes(1))
        }
    }

    @Test
    fun localVaultComicUploadsZeroPlaintextAndFallsBackOn404() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val p0 = makeRealJpeg(Color.MAGENTA)
        val p1 = makeRealJpeg(Color.CYAN)
        val plainCbz = makeSampleCbz("vault_up", listOf(p0, p1))
        val plainBytes = plainCbz.readBytes()

        val localKey = VaultCipher.generateRandomKeyBytes()
        val exporter = MediaStoreExporter(context)
        val vaultRepo = VaultRepository(context, exporter, VideoThumbnailCache(context), customKeyProvider = { localKey })
        vaultRepo.setupPins("654321", null, enableBiometric = false)
        val localComic = vaultRepo.ingestCbzDirectly(plainCbz, "本机私密漫上传", pageCountHint = 2)

        val routerSalt = ByteArray(16) { (it + 3).toByte() }
        val expectedRemoteKey = VaultCipher.hashPin("654321", routerSalt)

        var capturedDirectBlob: ByteArray? = null
        var capturedDirectMetaB64: String? = null
        var capturedDirectThumbB64: String? = null
        var return404ForDirect = false
        var capturedFallbackPlainBytes: ByteArray? = null
        var capturedFallbackKeyB64: String? = null

        val mockClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                when {
                    req.method == "GET" && path == "/api/v1/vault/info" -> {
                        val json = JSONObject().apply {
                            put("saltBase64", Base64.encodeToString(routerSalt, Base64.NO_WRAP))
                            put("fileCount", 0)
                            put("activeTaskCount", 0)
                            put("totalEncBytes", 0)
                            put("freeSpaceBytes", 1024L * 1024L * 1024L)
                        }.toString()
                        Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                            .body(json.toResponseBody("application/json".toMediaType())).build()
                    }
                    req.method == "GET" && (path == "/api/v1/vault/files" || path == "/api/v1/vault/tasks") -> {
                        val keyName = if (path.endsWith("files")) "files" else "tasks"
                        Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                            .body("""{"$keyName":[]}""".toResponseBody("application/json".toMediaType())).build()
                    }
                    req.method == "POST" && path == "/api/v1/vault/upload" -> {
                        if (return404ForDirect) {
                            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(404).message("Not Found")
                                .body("""{"error":"not found"}""".toResponseBody("application/json".toMediaType())).build()
                        } else {
                            capturedDirectMetaB64 = req.header("X-Vault-Meta-Enc-B64")
                            capturedDirectThumbB64 = req.header("X-Vault-Thumb-Enc-B64")
                            val buf = Buffer()
                            req.body!!.writeTo(buf)
                            capturedDirectBlob = buf.readByteArray()
                            val respJson = """{"vaultFile":{"id":"abcdef123456","encSizeBytes":${capturedDirectBlob!!.size},"metaEncB64":"$capturedDirectMetaB64","hasThumbnail":true,"addedAt":1700000000000}}"""
                            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(201).message("Created")
                                .body(respJson.toResponseBody("application/json".toMediaType())).build()
                        }
                    }
                    req.method == "POST" && path == "/api/v1/comics/upload" -> {
                        capturedFallbackKeyB64 = req.header("X-Vault-Key-B64")
                        val buf = Buffer()
                        req.body!!.writeTo(buf)
                        capturedFallbackPlainBytes = buf.readByteArray()
                        Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(201).message("Created")
                            .body("""{"vaultFile":{"id":"legacy123456"}}""".toResponseBody("application/json".toMediaType())).build()
                    }
                    else -> Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(404).message("Not Found")
                        .body(ByteArray(0).toResponseBody(null)).build()
                }
            }
            .build()

        val settingsStore = RemoteSettingsStore(context)
        settingsStore.save(enabled = true, baseUrl = "http://router.local:9830", token = "tok", defaultTargetRemote = false)
        val repo = RemoteWorkerRepository(settingsStore, mockClient)

        // 1. Direct zero-plaintext encrypted upload
        val directRes = repo.uploadLocalVaultComicToRemoteVault(localComic, vaultRepo)
        assertTrue("Expected direct upload success: ${directRes.exceptionOrNull()}", directRes.isSuccess)
        assertNotNull(capturedDirectBlob)
        assertNotNull(capturedDirectMetaB64)
        assertNotNull(capturedDirectThumbB64)

        // Verify blob on wire is NDVLT001 encrypted under remoteKey and decrypts to exact original CBZ
        val decryptedOut = ByteArrayOutputStream()
        VaultCipher.decryptFileToStream(capturedDirectBlob!!.inputStream(), decryptedOut, expectedRemoteKey)
        assertArrayEquals(plainBytes, decryptedOut.toByteArray())

        // Verify metadata decrypts under remoteKey with mediaKind=comic
        val metaJson = JSONObject(
            VaultCipher.decryptGcm(Base64.decode(capturedDirectMetaB64!!, Base64.NO_WRAP), expectedRemoteKey)
                .toString(Charsets.UTF_8)
        )
        assertEquals("comic", metaJson.getString("mediaKind"))
        assertEquals("本机私密漫上传", metaJson.getString("title"))
        assertEquals(2, metaJson.getInt("pageCount"))

        // Verify thumbnail decrypts under remoteKey
        val thumbPlain = VaultCipher.decryptGcm(
            Base64.decode(capturedDirectThumbB64!!, Base64.NO_WRAP),
            expectedRemoteKey
        )
        assertTrue(thumbPlain.size > 100)

        // 2. Older router returning 404 on /api/v1/vault/upload -> seamless streaming fallback
        return404ForDirect = true
        val fallbackRes = repo.uploadLocalVaultComicToRemoteVault(localComic, vaultRepo)
        assertTrue("Expected 404 fallback success: ${fallbackRes.exceptionOrNull()}", fallbackRes.isSuccess)
        assertArrayEquals(plainBytes, capturedFallbackPlainBytes)
        assertEquals(Base64.encodeToString(expectedRemoteKey, Base64.NO_WRAP), capturedFallbackKeyB64)
    }

    @Test
    fun remoteVaultAndPublicComicsPullToLocalZeroPlaintextForPrivate() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val p0 = makeRealJpeg(Color.GREEN)
        val p1 = makeRealJpeg(Color.YELLOW)
        val plainCbz = makeSampleCbz("remote_pull_src", listOf(p0, p1))
        val plainBytes = plainCbz.readBytes()

        val localKey = VaultCipher.generateRandomKeyBytes()
        val exporter = MediaStoreExporter(context)
        val vaultRepo = VaultRepository(context, exporter, VideoThumbnailCache(context), customKeyProvider = { localKey })
        vaultRepo.setupPins("112233", null, enableBiometric = false)

        val routerSalt = ByteArray(16) { (it + 9).toByte() }
        val remoteKey = VaultCipher.hashPin("112233", routerSalt)
        val remoteEncOut = ByteArrayOutputStream()
        VaultCipher.encryptStreamToFile(plainBytes.inputStream(), plainBytes.size.toLong(), remoteEncOut, remoteKey)
        val remoteEncBytes = remoteEncOut.toByteArray()

        val mockClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                when (path) {
                    "/api/v1/vault/info" -> {
                        val json = JSONObject().apply {
                            put("saltBase64", Base64.encodeToString(routerSalt, Base64.NO_WRAP))
                            put("fileCount", 1)
                            put("activeTaskCount", 0)
                            put("totalEncBytes", remoteEncBytes.size.toLong())
                            put("freeSpaceBytes", 1024L * 1024L * 1024L)
                        }.toString()
                        Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                            .body(json.toResponseBody("application/json".toMediaType())).build()
                    }
                    "/api/v1/vault/files/rvcomic123456/stream" -> {
                        Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                            .body(remoteEncBytes.toResponseBody("application/octet-stream".toMediaType())).build()
                    }
                    "/api/v1/files/rfcomic1/stream" -> {
                        Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                            .header("Content-Length", plainBytes.size.toString())
                            .body(plainBytes.toResponseBody("application/vnd.comicbook+zip".toMediaType())).build()
                    }
                    else -> Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(404).message("Not Found")
                        .body(ByteArray(0).toResponseBody(null)).build()
                }
            }
            .build()

        val settingsStore = RemoteSettingsStore(context)
        settingsStore.save(enabled = true, baseUrl = "http://router.local:9830", token = "tok", defaultTargetRemote = false)
        val repo = RemoteWorkerRepository(settingsStore, mockClient)

        // 1. Pull remote private comic -> local private vault (zero plaintext temp files in cacheDir!)
        val rvComic = RemoteVaultVideo(
            id = "rvcomic123456",
            title = "远端私密漫画拉回",
            sizeBytes = plainBytes.size.toLong(),
            durationMs = 0L,
            mediaKind = "comic",
            pageCount = 2
        )
        val pullVaultRes = repo.pullRemoteVaultComicToLocalVault(rvComic, vaultRepo)
        assertTrue("Expected vault comic pull success: ${pullVaultRes.exceptionOrNull()}", pullVaultRes.isSuccess)
        val savedLocal = pullVaultRes.getOrThrow()
        assertEquals(2, savedLocal.pageCount)
        assertNotNull("Expected auto-extracted encrypted cover thumbnail", savedLocal.encryptedThumbPath)
        CbzArchive.openEncrypted(File(savedLocal.encryptedFilePath), localKey).use { src ->
            assertEquals(2, src.pageCount)
            assertArrayEquals(p0, src.readPageBytes(0))
            assertArrayEquals(p1, src.readPageBytes(1))
        }
        val leakedTmp = context.cacheDir.listFiles()?.filter { it.name.contains("pull_vcomic_") }.orEmpty()
        assertTrue("No plaintext temp comic files allowed in cacheDir", leakedTmp.isEmpty())

        // 2. Pull remote public comic -> local private vault (zero plaintext) & local public library
        val rfComic = RemoteFile(
            id = "rfcomic1",
            title = "远端普通漫画",
            fileName = "远端普通漫画.cbz",
            sizeBytes = plainBytes.size.toLong(),
            durationMs = 0L,
            mediaKind = "comic",
            pageCount = 2
        )
        val pullToPriv = repo.pullRemoteComicToLocal(rfComic, isPrivate = true, exporter = exporter, vaultRepository = vaultRepo)
        assertTrue("Expected public->private pull success: ${pullToPriv.exceptionOrNull()}", pullToPriv.isSuccess)
        val privCopy = vaultRepo.comics.value.firstOrNull { it.title == "远端普通漫画" }
        assertNotNull(privCopy)
        assertEquals(2, privCopy!!.pageCount)

        val pullToPub = repo.pullRemoteComicToLocal(rfComic, isPrivate = false, exporter = exporter, vaultRepository = vaultRepo)
        assertTrue("Expected public->public pull success: ${pullToPub.exceptionOrNull()}", pullToPub.isSuccess)
        val exportedCbz = exporter.localComicsDir.listFiles()?.firstOrNull { it.name.contains("远端普通漫画") && it.extension == "cbz" }
        assertNotNull(exportedCbz)
        assertFalse(repo.isTransferringComic(rfComic.id))
    }
}
