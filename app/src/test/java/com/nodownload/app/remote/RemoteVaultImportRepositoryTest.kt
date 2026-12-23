package com.nodownload.app.remote

import android.util.Base64
import com.nodownload.app.download.LibraryVideo
import com.nodownload.app.download.MediaStoreExporter
import com.nodownload.app.download.VideoThumbnailCache
import com.nodownload.app.vault.CryptoOperationType
import com.nodownload.app.vault.PinVerifyResult
import com.nodownload.app.vault.VaultCipher
import com.nodownload.app.vault.VaultCryptoTaskProgress
import com.nodownload.app.vault.VaultMode
import com.nodownload.app.vault.VaultRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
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
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RemoteVaultImportRepositoryTest {

    private val jsonType = "application/json; charset=utf-8".toMediaType()
    private val saltB64 = Base64.encodeToString("0123456789abcdef".toByteArray(), Base64.NO_WRAP)

    private fun setupVaultRepository(): VaultRepository {
        val ctx = RuntimeEnvironment.getApplication()
        val exporter = MediaStoreExporter(ctx)
        val thumbCache = VideoThumbnailCache(ctx)
        val testKey = ByteArray(32) { (it + 1).toByte() }
        return VaultRepository(ctx, exporter, thumbCache, customKeyProvider = { testKey }).apply {
            setupPins(realPin = "246810", decoyPin = "000000", enableBiometric = false)
        }
    }

    private fun setupConfiguredRemoteRepo(
        okHttpClient: OkHttpClient,
        pollIntervalMs: Long = 20L
    ): RemoteWorkerRepository {
        val ctx = RuntimeEnvironment.getApplication()
        val store = RemoteSettingsStore(ctx)
        store.save(
            enabled = true,
            baseUrl = "http://127.0.0.1:9830",
            token = "tok-test",
            defaultTargetRemote = false
        )
        return RemoteWorkerRepository(store, okHttpClient, importPollIntervalMs = pollIntervalMs)
    }

    @Test
    fun remoteImportPollsDeterminateProgressRejectsEarlyToctouDuplicatesAndValidatesWirePayload() = runBlocking {
        val vaultInfoEntered = CountDownLatch(1)
        val releaseVaultInfo = CountDownLatch(1)
        val importStarted = CountDownLatch(1)
        val releaseImport = CountDownLatch(1)
        val observedSnapshots = mutableListOf<VaultCryptoTaskProgress>()
        val expectedDerivedKey = VaultCipher.hashPin("246810", "0123456789abcdef".toByteArray())
        var receivedKeyBytes: ByteArray? = null
        var receivedAuth: String? = null
        val filesRefreshedCount = AtomicInteger(0)

        val mockClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                receivedAuth = req.header("Authorization")
                val (code, body) = when {
                    path == "/api/v1/vault/info" -> {
                        vaultInfoEntered.countDown()
                        releaseVaultInfo.await(5, TimeUnit.SECONDS)
                        200 to """{"saltBase64":"$saltB64","fileCount":0,"activeTaskCount":0,"totalEncBytes":0,"freeSpaceBytes":1000000}"""
                    }
                    path == "/api/v1/vault/import/f-100" && req.method == "POST" -> {
                        val buf = Buffer()
                        req.body?.writeTo(buf)
                        val sentKeyB64 = JSONObject(buf.readUtf8()).getString("vaultKeyB64")
                        receivedKeyBytes = Base64.decode(sentKeyB64, Base64.NO_WRAP)
                        importStarted.countDown()
                        releaseImport.await(5, TimeUnit.SECONDS)
                        200 to """{"id":"v-new","encSizeBytes":1000032,"metaEncB64":"YWJj","addedAt":1700000000000}"""
                    }
                    path == "/api/v1/vault/import/f-100/progress" && req.method == "GET" -> {
                        200 to """{"fileId":"f-100","bytesProcessed":600000,"totalBytes":1000000,"speedBytesPerSec":50000000,"done":false}"""
                    }
                    path == "/api/v1/files" && req.method == "GET" -> {
                        filesRefreshedCount.incrementAndGet()
                        200 to """{"files":[]}"""
                    }
                    else -> 404 to """{"error":"not found"}"""
                }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message("OK")
                    .body(body.toResponseBody(jsonType))
                    .build()
            }
            .build()

        val vaultRepo = setupVaultRepository()
        val remoteRepo = setupConfiguredRemoteRepo(mockClient, pollIntervalMs = 20L)
        val file = RemoteFile("f-100", "大视频测试", "f-100.mp4", 1_000_000L, 60_000L)

        val job1 = async(Dispatchers.IO) { remoteRepo.hidePublicRemoteFileToRemoteVault(file, vaultRepo) }
        assertTrue(vaultInfoEntered.await(3, TimeUnit.SECONDS))

        // Duplicate concurrent import fired DURING /vault/info (pre-POST TOCTOU window) MUST be rejected!
        val earlyDupRes = remoteRepo.hidePublicRemoteFileToRemoteVault(file, vaultRepo)
        assertTrue("Expected early TOCTOU duplicate import to be rejected", earlyDupRes.isFailure)

        releaseVaultInfo.countDown()
        assertTrue(importStarted.await(3, TimeUnit.SECONDS))

        // Wait for determinate progress poll
        val deadline = System.currentTimeMillis() + 2500L
        while (System.currentTimeMillis() < deadline) {
            val snap = remoteRepo.vaultImportTasks.value["f-100"]
            if (snap != null) {
                observedSnapshots += snap
                if (!snap.isIndeterminate && snap.bytesProcessed == 600_000L) break
            }
            delay(20L)
        }
        releaseImport.countDown()

        val res = job1.await()
        assertTrue("Expected import success, got ${res.exceptionOrNull()}", res.isSuccess)
        assertEquals("Bearer tok-test", receivedAuth)
        assertArrayEquals("POST vaultKeyB64 must match PBKDF2-derived key", expectedDerivedKey, receivedKeyBytes)
        assertTrue("Expected public files refresh after import", filesRefreshedCount.get() >= 1)
        assertTrue(
            "Expected determinate 60% progress from /progress endpoint, snapshots=$observedSnapshots",
            observedSnapshots.any { !it.isIndeterminate && it.bytesProcessed == 600_000L && it.operation == CryptoOperationType.ENCRYPT_TO_REMOTE_VAULT }
        )
        assertTrue(remoteRepo.vaultImportTasks.value.isEmpty())
    }

    @Test
    fun remoteImportExercisesLegacy404StopPollingBranchAndCleansUpOnError() = runBlocking {
        var shouldFailImport = false
        val progress404Hits = AtomicInteger(0)
        val reachedFive404s = CountDownLatch(5)
        val releaseLegacyImport = CountDownLatch(1)

        val mockClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                val (code, body) = when {
                    path == "/api/v1/vault/info" -> 200 to """{"saltBase64":"$saltB64","fileCount":0,"activeTaskCount":0,"totalEncBytes":0,"freeSpaceBytes":1000000}"""
                    path == "/api/v1/vault/import/f-legacy/progress" && req.method == "GET" -> {
                        progress404Hits.incrementAndGet()
                        reachedFive404s.countDown()
                        404 to """{"error":"not found"}"""
                    }
                    path == "/api/v1/vault/import/f-legacy" && req.method == "POST" -> {
                        if (shouldFailImport) {
                            500 to """{"error":"disk io error"}"""
                        } else {
                            releaseLegacyImport.await(5, TimeUnit.SECONDS)
                            200 to """{"id":"v-old","encSizeBytes":500032,"metaEncB64":"YWJj","addedAt":1700000000000}"""
                        }
                    }
                    path == "/api/v1/files" -> 200 to """{"files":[]}"""
                    else -> 404 to """{"error":"not found"}"""
                }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message("OK")
                    .body(body.toResponseBody(jsonType))
                    .build()
            }
            .build()

        val vaultRepo = setupVaultRepository()
        val remoteRepo = setupConfiguredRemoteRepo(mockClient, pollIntervalMs = 15L)
        val file = RemoteFile("f-legacy", "旧软路由视频", "legacy.mp4", 500_000L, 30_000L)

        // 1. Hold POST until poll loop hits 5 consecutive 404s and self-terminates while staying indeterminate
        val legacyJob = async(Dispatchers.IO) { remoteRepo.hidePublicRemoteFileToRemoteVault(file, vaultRepo) }
        assertTrue("Expected poll loop to hit 5 404s on legacy router", reachedFive404s.await(3, TimeUnit.SECONDS))
        delay(60L) // Verify poll loop stopped after 5th 404 rather than hammering indefinitely
        assertEquals("Poll loop should stop cleanly after 5 404s", 5, progress404Hits.get())
        assertTrue(remoteRepo.vaultImportTasks.value["f-legacy"]?.isIndeterminate == true)
        releaseLegacyImport.countDown()

        val okRes = legacyJob.await()
        assertTrue(okRes.isSuccess)
        assertTrue(remoteRepo.vaultImportTasks.value.isEmpty())

        // 2. On server 500 error, returns failure AND never leaks stuck progress task
        shouldFailImport = true
        val failRes = remoteRepo.hidePublicRemoteFileToRemoteVault(file, vaultRepo)
        assertFalse(failRes.isSuccess)
        assertTrue(remoteRepo.vaultImportTasks.value.isEmpty())
    }

    @Test
    fun localVaultHideUnhideAndDecoyIsolationPreserveByteIntegrityAndCleanUpProgress(): Unit = runBlocking {
        val ctx = RuntimeEnvironment.getApplication()
        val vaultRepo = setupVaultRepository()

        // Create a real local file on disk
        val srcFile = File(ctx.cacheDir, "vault_roundtrip_test.mp4")
        val payload = Random(2026).nextBytes(320_000)
        srcFile.writeBytes(payload)

        val libVideo = LibraryVideo(
            id = "loc-rt-1",
            title = "本机加密闭环测试",
            filePath = srcFile.absolutePath,
            mediaStoreUri = null,
            sizeBytes = payload.size.toLong(),
            durationMs = 15_000L,
            resolutionLabel = "1080P",
            syncedToGallery = false,
            addedAt = System.currentTimeMillis()
        )

        // 1. Hide to vault -> encrypts file, deletes plaintext source, cleans up cryptoTasks
        val vaultEntry = vaultRepo.hideExistingLibraryVideo(libVideo)
        assertFalse("Original plaintext file must be deleted after hide", srcFile.exists())
        assertTrue("Encrypted vault file must exist", File(vaultEntry.encryptedFilePath).exists())
        assertTrue("cryptoTasks must be empty after hide completes", vaultRepo.cryptoTasks.value.isEmpty())
        assertEquals(1, vaultRepo.videos.value.size)

        // 2. Lock -> clears in-memory videos; Decoy PIN -> shows 0 real videos and cannot derive real remote key
        vaultRepo.lock()
        assertEquals(VaultMode.LOCKED, vaultRepo.mode.value)
        assertTrue(vaultRepo.videos.value.isEmpty())

        assertEquals(PinVerifyResult.DECOY, vaultRepo.verifyPinAndUnlock("000000"))
        assertEquals(VaultMode.DECOY, vaultRepo.mode.value)
        assertTrue("Decoy mode must NEVER expose real vault videos", vaultRepo.videos.value.isEmpty())
        val routerSalt = "0123456789abcdef".toByteArray()
        assertEquals(null, vaultRepo.deriveRemoteVaultKey(routerSalt, requireRealUnlocked = true))

        // 3. Re-unlock REAL PIN -> sees encrypted video again, unhide restores exact plaintext bytes and deletes ciphertext
        assertEquals(PinVerifyResult.REAL, vaultRepo.verifyPinAndUnlock("246810"))
        assertEquals(1, vaultRepo.videos.value.size)
        val restoredBefore = MediaStoreExporter(ctx).localVideosDir.listFiles()?.map { it.absolutePath }?.toSet().orEmpty()
        vaultRepo.unhideToGallery(vaultEntry)
        assertFalse("Encrypted file must be removed after unhide", File(vaultEntry.encryptedFilePath).exists())
        assertTrue("cryptoTasks must be empty after unhide completes", vaultRepo.cryptoTasks.value.isEmpty())
        assertTrue(vaultRepo.videos.value.isEmpty())

        val exportedFile = MediaStoreExporter(ctx).localVideosDir.listFiles()
            ?.firstOrNull { it.absolutePath !in restoredBefore }
        try {
            assertTrue("Unhide must export restored MP4 to localVideosDir", exportedFile != null && exportedFile.exists())
            assertTrue("Restored plaintext bytes must match original byte-for-byte", payload.contentEquals(exportedFile!!.readBytes()))
        } finally {
            exportedFile?.delete()
        }
    }
}
