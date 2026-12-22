package com.nodownload.app.remote

import com.nodownload.app.download.DownloadStatus
import com.nodownload.app.sniffer.DetectedMedia
import com.nodownload.app.sniffer.MediaType
import kotlinx.coroutines.runBlocking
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RemoteWorkerClientTest {
    private val baseUrl = "http://100.127.244.12:9830"
    private val expectedToken = "mesh-secret-123"
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    private lateinit var client: RemoteWorkerClient
    private var lastPostBody: String? = null
    private var lastAuthHeader: String? = null

    @Before
    fun setUp() {
        val mockOkHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val path = req.url.encodedPath
                lastAuthHeader = req.header("Authorization")

                if (lastAuthHeader != "Bearer $expectedToken") {
                    return@addInterceptor Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(401)
                        .message("Unauthorized")
                        .body("""{"error":"unauthorized"}""".toResponseBody(jsonType))
                        .build()
                }

                val (code, body) = when {
                    path == "/api/v1/health" -> 200 to """
                        {
                          "status":"ok",
                          "version":"1.0.0",
                          "arch":"linux/arm64",
                          "outputDir":"/tmp/mountd/disk1_part1/noDownload",
                          "mountHealthy":true,
                          "freeSpaceBytes":88000000000,
                          "totalSpaceBytes":1000000000000,
                          "ffmpegAvailable":false,
                          "pureGoRemuxEnabled":true,
                          "activeTasks":1,
                          "libraryCount":3
                        }
                    """.trimIndent()

                    path == "/api/v1/tasks" && req.method == "POST" -> {
                        val buf = Buffer()
                        req.body?.writeTo(buf)
                        lastPostBody = buf.readUtf8()
                        201 to """
                            {
                              "alreadyActive":false,
                              "task":{
                                "id":"t-1",
                                "title":"Sample Video",
                                "url":"https://cdn.test/index.m3u8",
                                "audioUrl":"https://cdn.test/audio.m3u8",
                                "type":"M3U8",
                                "qualityLabel":"1080P",
                                "status":"QUEUED",
                                "progress":0.0,
                                "statusDetail":"已加入远端队列"
                              }
                            }
                        """.trimIndent()
                    }

                    path == "/api/v1/tasks" && req.method == "GET" -> 200 to """
                        {
                          "tasks":[
                            {
                              "id":"t-403",
                              "title":"Blocked Clip",
                              "url":"https://cdn.test/blocked.m3u8",
                              "type":"M3U8",
                              "status":"FAILED",
                              "errorKind":"auth_or_ip_blocked",
                              "errorMessage":"HTTP 403"
                            }
                          ]
                        }
                    """.trimIndent()

                    path == "/api/v1/tasks/t-403" && req.method == "GET" -> 200 to """
                        {
                          "id":"t-403",
                          "title":"Blocked Clip",
                          "url":"https://cdn.test/blocked.m3u8",
                          "type":"M3U8",
                          "headers":{"Cookie":"sid=xyz","Referer":"https://origin.test/"},
                          "status":"FAILED",
                          "errorKind":"auth_or_ip_blocked",
                          "errorMessage":"HTTP 403"
                        }
                    """.trimIndent()

                    path == "/api/v1/files" && req.method == "GET" -> 200 to """
                        {
                          "files":[
                            {
                              "id":"f-1",
                              "title":"Demo 720p",
                              "fileName":"Demo 720p.mp4",
                              "sizeBytes":12345678,
                              "durationMs":30000,
                              "width":1280,
                              "height":720,
                              "resolutionLabel":"720p",
                              "hasThumbnail":false,
                              "addedAt":1700000000000
                            }
                          ]
                        }
                    """.trimIndent()

                    path == "/api/v1/tasks/t-priv/resume" && req.method == "POST" -> {
                        val buf = Buffer()
                        req.body?.writeTo(buf)
                        lastPostBody = buf.readUtf8()
                        200 to """
                            {
                              "id":"t-priv",
                              "title":"私密任务",
                              "url":"https://cdn.test/priv.m3u8",
                              "type":"M3U8",
                              "isPrivate":true,
                              "status":"QUEUED",
                              "statusDetail":"等待恢复私密断点续传"
                            }
                        """.trimIndent()
                    }

                    path == "/api/v1/vault/info" && req.method == "GET" -> 200 to """
                        {
                          "saltBase64":"MDEyMzQ1Njc4OWFiY2RlZg==",
                          "fileCount":1,
                          "activeTaskCount":0,
                          "totalEncBytes":123456,
                          "freeSpaceBytes":88000000000
                        }
                    """.trimIndent()

                    path == "/api/v1/vault/files" && req.method == "GET" -> 200 to """
                        {
                          "files":[
                            {
                              "id":"v-1",
                              "encSizeBytes":123456,
                              "metaEncB64":"YWJj",
                              "addedAt":1700000000000
                            }
                          ]
                        }
                    """.trimIndent()

                    else -> 404 to """{"error":"not found"}"""
                }

                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message(if (code < 300) "OK" else "Error")
                    .body(body.toResponseBody(jsonType))
                    .build()
            }
            .build()

        client = RemoteWorkerClient(mockOkHttp)
    }

    @Test
    fun checkHealthValidatesBearerTokenAndParsesRouterTelemetry() = runBlocking {
        val unauth = client.checkHealth(baseUrl, "wrong-token")
        assertTrue(unauth.isFailure)
        assertTrue(unauth.exceptionOrNull()?.message.orEmpty().contains("401"))

        val ok = client.checkHealth(baseUrl, expectedToken).getOrThrow()
        assertEquals("ok", ok.status)
        assertEquals("linux/arm64", ok.arch)
        assertTrue(ok.mountHealthy)
        assertTrue(ok.pureGoRemuxEnabled)
        assertEquals(88000000000L, ok.freeSpaceBytes)
        assertEquals(3, ok.libraryCount)
    }

    @Test
    fun submitTaskSerializesFullHeadersAndRawM3u8Text() = runBlocking {
        val media = DetectedMedia(
            url = "https://cdn.test/index.m3u8",
            type = MediaType.M3U8,
            pageUrl = "https://site.test/watch/1",
            pageTitle = "Sample Video",
            headers = mapOf(
                "Cookie" to "auth=123",
                "Referer" to "https://site.test/",
                "User-Agent" to "Gecko/Test"
            ),
            rawM3u8Text = "#EXTM3U\n#EXTINF:4.0,\nseg0.ts\n#EXT-X-ENDLIST\n"
        )

        val res = client.submitTask(
            baseUrl = baseUrl,
            token = expectedToken,
            media = media,
            audioUrl = "https://cdn.test/audio.m3u8",
            qualityLabel = "1080P"
        )
        assertNull(res.errorMessage)
        assertNotNull(res.task)
        assertEquals("t-1", res.task?.id)
        assertEquals("Bearer $expectedToken", lastAuthHeader)

        val sent = JSONObject(requireNotNull(lastPostBody))
        assertEquals("Sample Video", sent.getString("title"))
        assertEquals("https://cdn.test/audio.m3u8", sent.getString("audioUrl"))
        assertEquals("1080P", sent.getString("qualityLabel"))
        assertTrue(sent.getString("rawM3u8Text").startsWith("#EXTM3U"))
        assertEquals("auth=123", sent.getJSONObject("headers").getString("Cookie"))
        assertEquals("https://site.test/", sent.getJSONObject("headers").getString("Referer"))
    }

    @Test
    fun listAndGetTaskPreserveAuthOrIpBlockedClassificationAndHeaders() = runBlocking {
        val list = client.listTasks(baseUrl, expectedToken).getOrThrow()
        assertEquals(1, list.size)
        assertEquals(DownloadStatus.FAILED, list[0].status)
        assertTrue(list[0].isAuthOrIpBlocked)

        val detail = client.getTask(baseUrl, expectedToken, "t-403").getOrThrow()
        assertEquals("sid=xyz", detail.headers["Cookie"])
        assertEquals("https://origin.test/", detail.headers["Referer"])
    }

    @Test
    fun listFilesAndBuildPullToLocalMediaPreserveBearerAuth() = runBlocking {
        val files = client.listFiles(baseUrl, expectedToken).getOrThrow()
        assertEquals(1, files.size)
        assertEquals("720p", files[0].resolutionLabel)

        val settings = RemoteWorkerSettings(
            enabled = true,
            baseUrl = "100.127.244.12:9830/",
            token = expectedToken,
            defaultTargetRemote = true
        )
        assertEquals("http://100.127.244.12:9830", settings.normalizedBaseUrl())

        val pullMedia = RemoteDownloadPolicy.buildPullToLocalMedia(settings, files[0])
        assertEquals(MediaType.MP4, pullMedia.type)
        assertEquals("http://100.127.244.12:9830/api/v1/files/f-1/stream", pullMedia.url)
        assertEquals("Bearer $expectedToken", pullMedia.headers["Authorization"])
        assertEquals(12345678L, pullMedia.contentLength)
    }

    @Test
    fun incognitoTabsNeverDefaultToRemoteRouter() {
        val settings = RemoteWorkerSettings(
            enabled = true,
            baseUrl = "http://100.127.244.12:9830",
            token = expectedToken,
            defaultTargetRemote = true
        )
        assertTrue(RemoteDownloadPolicy.shouldDefaultToRemote(settings, isPrivateTab = false))
        assertFalse(RemoteDownloadPolicy.shouldDefaultToRemote(settings, isPrivateTab = true))
        assertFalse(
            RemoteDownloadPolicy.shouldDefaultToRemote(
                settings.copy(defaultTargetRemote = false),
                isPrivateTab = false
            )
        )
    }

    @Test
    fun remoteSettingsStorePersistsAcrossInstances() {
        val ctx = RuntimeEnvironment.getApplication()
        val store1 = RemoteSettingsStore(ctx)
        store1.save(
            enabled = true,
            baseUrl = "http://100.127.244.12:9830",
            token = "tok-abc",
            defaultTargetRemote = true
        )

        val store2 = RemoteSettingsStore(ctx)
        val loaded = store2.settings.value
        assertTrue(loaded.enabled)
        assertTrue(loaded.isConfigured)
        assertEquals("http://100.127.244.12:9830", loaded.normalizedBaseUrl())
        assertEquals("tok-abc", loaded.token)
        assertTrue(loaded.defaultTargetRemote)
    }

    @Test
    fun vaultInfoFilesAndPrivateSubmitWireContract() = runBlocking {
        val info = client.getVaultInfo(baseUrl, expectedToken).getOrThrow()
        assertEquals("MDEyMzQ1Njc4OWFiY2RlZg==", info.saltBase64)
        assertEquals(1, info.fileCount)

        val encFiles = client.listVaultFiles(baseUrl, expectedToken).getOrThrow()
        assertEquals(1, encFiles.size)
        assertEquals("v-1", encFiles[0].id)

        val media = DetectedMedia(
            url = "https://cdn.test/priv.m3u8",
            type = MediaType.M3U8,
            pageUrl = "https://site.test/watch",
            pageTitle = "Private Clip",
            headers = emptyMap()
        )
        val res = client.submitTask(
            baseUrl = baseUrl,
            token = expectedToken,
            media = media,
            isPrivate = true,
            vaultKeyB64 = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
        )
        assertNull(res.errorMessage)
        val sent = JSONObject(requireNotNull(lastPostBody))
        assertTrue(sent.getBoolean("isPrivate"))
        assertEquals("AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=", sent.getString("vaultKeyB64"))

        val resumed = client.resumeTask(
            baseUrl = baseUrl,
            token = expectedToken,
            taskId = "t-priv",
            vaultKeyB64 = "BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB="
        ).getOrThrow()
        assertEquals(DownloadStatus.QUEUED, resumed.status)
        val resumeSent = JSONObject(requireNotNull(lastPostBody))
        assertEquals("BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB=", resumeSent.getString("vaultKeyB64"))
    }
}
