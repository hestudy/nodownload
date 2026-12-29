package com.nodownload.app.ui

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.nodownload.app.comic.CbzArchive
import com.nodownload.app.comic.CbzPageSource
import com.nodownload.app.comic.ComicCandidateImage
import com.nodownload.app.comic.ComicDownloadSpec
import com.nodownload.app.comic.ComicExtractionMode
import com.nodownload.app.comic.ComicScanResult
import com.nodownload.app.comic.GalleryIndexInfo
import com.nodownload.app.comic.LibraryComic
import com.nodownload.app.comic.VaultComic
import com.nodownload.app.download.DownloadStatus
import com.nodownload.app.download.DownloadTask
import com.nodownload.app.download.MediaStoreExporter
import com.nodownload.app.download.VideoFramePreviewEngine
import com.nodownload.app.download.VideoThumbnailCache
import com.nodownload.app.remote.RemoteFile
import com.nodownload.app.remote.RemoteVaultVideo
import com.nodownload.app.sniffer.MediaType
import com.nodownload.app.ui.theme.NoDownloadTheme
import com.nodownload.app.vault.VaultCipher
import com.nodownload.app.vault.VaultRepository
import org.junit.Assert.assertEquals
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w412dp-h915dp-xxhdpi")
class ComicUiAndReaderTest {

    @get:Rule
    val composeRule = createComposeRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun makeSampleCbz(name: String, pages: Int = 3): File {
        val colors = listOf(Color.RED, Color.GREEN, Color.BLUE, Color.CYAN)
        val imgs = (0 until pages).map { idx ->
            val bmp = Bitmap.createBitmap(160, 240, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(colors[idx % colors.size])
            val baos = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 90, baos)
            bmp.recycle()
            tempFolder.newFile("${name}_p$idx.jpg").apply { writeBytes(baos.toByteArray()) }
        }
        return File(tempFolder.root, "$name.cbz").also {
            CbzArchive.packToCbz(imgs, it, title = name)
        }
    }

    @Test
    fun extractorSheetRecommendsCanvasAndSubmitsGalleryRateLimitSpec() {
        var submittedSpec: ComicDownloadSpec? = null
        var submittedPrivate: Boolean? = null

        val scan = ComicScanResult(
            title = "测试漫画合集",
            pageUrl = "https://comic.example/g/888/",
            headers = mapOf("Cookie" to "k=v"),
            recommendedMode = ComicExtractionMode.CANVAS,
            webtoonImages = listOf(
                ComicCandidateImage(0, "https://cdn.example/1.jpg", 800, 1200),
                ComicCandidateImage(1, "https://cdn.example/2.jpg", 800, 1200)
            ),
            canvasCount = 8,
            mixedPanelCount = 8,
            galleryIndex = GalleryIndexInfo(
                viewerUrls = listOf("https://comic.example/s/a/1", "https://comic.example/s/b/2"),
                paginationUrls = listOf("https://comic.example/g/888/?p=1"),
                totalPagesHint = 24
            ),
            gallerySingle = null
        )

        composeRule.setContent {
            NoDownloadTheme {
                ComicExtractorSheetContent(
                    activeTabId = "tab-1",
                    isScanning = false,
                    scanResult = scan,
                    scanError = null,
                    defaultPrivateDownload = true,
                    onRescan = {},
                    onStartComicDownload = { _, spec, _, isPriv ->
                        submittedSpec = spec
                        submittedPrivate = isPriv
                    },
                    onDismiss = {}
                )
            }
        }

        composeRule.onNodeWithText("推荐：Canvas 捕获").assertIsDisplayed()
        composeRule.onNodeWithText("画廊逐页").performScrollTo().performClick()
        composeRule.onNodeWithText("2.5s 防封稳妥").performScrollTo().performClick()
        composeRule.onNodeWithText("私密加密下载并打包 CBZ").performScrollTo().performClick()

        assertNotNull(submittedSpec)
        assertEquals(ComicExtractionMode.GALLERY_INDEX, submittedSpec!!.mode)
        assertEquals(2500L, submittedSpec!!.requestDelayMs)
        assertEquals(true, submittedPrivate)
    }

    @Test
    fun comicReaderOpensEncryptedVaultCbzAndCyclesReadingModes() {
        val plainCbz = makeSampleCbz("vault_manga", pages = 3)
        val key = VaultCipher.generateRandomKeyBytes()
        val encFile = File(tempFolder.root, "vault_manga.cenc")
        plainCbz.inputStream().use { input ->
            encFile.outputStream().use { output ->
                VaultCipher.encryptStreamToFile(input, plainCbz.length(), output, key)
            }
        }

        composeRule.setContent {
            NoDownloadTheme {
                ComicReaderContent(
                    title = "加密漫画测试",
                    filePath = encFile.absolutePath,
                    isEncryptedVault = true,
                    vaultKeyBytes = key,
                    onDismiss = {}
                )
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithText("1 / 3 页").assertIsDisplayed()
                composeRule.onNodeWithContentDescription("第 1 页").assertIsDisplayed()
                true
            }.getOrDefault(false)
        }
        composeRule.onNodeWithText("零明文内存解密阅读 · 防截屏已开启").assertIsDisplayed()
        composeRule.onNodeWithText("条漫竖滑").performClick()
        composeRule.onNodeWithText("左→右翻页").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("下一页").performClick()
        composeRule.onNodeWithText("2 / 3 页").assertIsDisplayed()
    }

    @Test
    fun libraryAndVaultScreensDisplayComicsAndTriggerReader() {
        val context = RuntimeEnvironment.getApplication()
        val cbz = makeSampleCbz("public_comic", pages = 4)
        var openedLibraryComic: LibraryComic? = null

        val comic = LibraryComic(
            id = "c1",
            title = "星辰条漫第1话",
            filePath = cbz.absolutePath,
            sizeBytes = cbz.length(),
            pageCount = 4,
            addedAt = System.currentTimeMillis()
        )

        composeRule.setContent {
            NoDownloadTheme {
                LibraryScreen(
                    videos = emptyList(),
                    thumbnailCache = VideoThumbnailCache(context),
                    previewEngine = VideoFramePreviewEngine(context),
                    lastPlayedVideo = null,
                    onPlay = {},
                    onHideToVault = {},
                    onShare = {},
                    onDelete = {},
                    onOpenVaultStealth = {},
                    comics = listOf(comic),
                    onOpenComic = { openedLibraryComic = it }
                )
            }
        }

        composeRule.onNodeWithText("离线漫画 (1)").performClick()
        composeRule.onNodeWithText("星辰条漫第1话").assertIsDisplayed().performClick()
        assertNotNull(openedLibraryComic)
        assertEquals("c1", openedLibraryComic!!.id)
    }

    @Test
    fun vaultScreenDisplaysEncryptedComicSubTab() {
        val context = RuntimeEnvironment.getApplication()
        val vault = VaultRepository(
            context,
            MediaStoreExporter(context),
            VideoThumbnailCache(context),
            customKeyProvider = { VaultCipher.generateRandomKeyBytes() }
        )
        var openedVaultComic: VaultComic? = null
        val vc = VaultComic(
            id = "vc1",
            title = "密文漫画第2话",
            encryptedFilePath = File(tempFolder.root, "dummy.cenc").absolutePath,
            encryptedThumbPath = null,
            sizeBytes = 2048L,
            pageCount = 12,
            addedAt = System.currentTimeMillis()
        )

        composeRule.setContent {
            NoDownloadTheme {
                VaultScreen(
                    videos = emptyList(),
                    vaultRepository = vault,
                    previewEngine = VideoFramePreviewEngine(context),
                    onPlay = {},
                    onUnhideToGallery = {},
                    onDelete = {},
                    onLock = {},
                    comics = listOf(vc),
                    onOpenVaultComic = { openedVaultComic = it }
                )
            }
        }

        composeRule.onNodeWithText("加密漫画 (1)").performClick()
        composeRule.onNodeWithText("密文漫画第2话").assertIsDisplayed().performClick()
        assertTrue(openedVaultComic?.id == "vc1")
    }

    @Test
    fun extractorSheetRoutesGalleryToRemoteAndCanvasToUploadAfterPack() {
        var remoteSpec: ComicDownloadSpec? = null
        var remotePrivate: Boolean? = null
        var localCanvasSpec: ComicDownloadSpec? = null

        val scan = ComicScanResult(
            title = "远端测试漫画",
            pageUrl = "https://comic.example/g/999/",
            headers = mapOf("Cookie" to "nw=1"),
            recommendedMode = ComicExtractionMode.CANVAS,
            webtoonImages = listOf(
                ComicCandidateImage(0, "https://cdn.example/1.jpg", 800, 1200)
            ),
            canvasCount = 4,
            mixedPanelCount = 4,
            galleryIndex = GalleryIndexInfo(
                viewerUrls = listOf("https://comic.example/s/a/1"),
                paginationUrls = emptyList(),
                totalPagesHint = 10
            ),
            gallerySingle = null
        )

        composeRule.setContent {
            NoDownloadTheme {
                ComicExtractorSheetContent(
                    activeTabId = "tab-r",
                    isScanning = false,
                    scanResult = scan,
                    scanError = null,
                    defaultPrivateDownload = false,
                    onRescan = {},
                    onStartComicDownload = { _, spec, _, _ -> localCanvasSpec = spec },
                    onDismiss = {},
                    remoteConfigured = true,
                    defaultRemoteDownload = false,
                    onStartRemoteComicDownload = { _, spec, _, isPriv ->
                        remoteSpec = spec
                        remotePrivate = isPriv
                    }
                )
            }
        }

        // Switch destination to remote router while in Canvas mode -> triggers local capture + uploadToRemoteAfterPack
        composeRule.onNodeWithText("推给软路由").performScrollTo().performClick()
        composeRule.onNodeWithText("捕获还原并上传至软路由").performScrollTo().performClick()
        assertNotNull(localCanvasSpec)
        assertEquals(ComicExtractionMode.CANVAS, localCanvasSpec!!.mode)
        assertTrue(localCanvasSpec!!.uploadToRemoteAfterPack)

        // Switch mode to Gallery -> triggers onStartRemoteComicDownload directly
        composeRule.onNodeWithText("画廊逐页").performScrollTo().performClick()
        composeRule.onNodeWithText("推给软路由后台抓取 CBZ").performScrollTo().performClick()
        assertNotNull(remoteSpec)
        assertEquals(ComicExtractionMode.GALLERY_INDEX, remoteSpec!!.mode)
        assertEquals(false, remotePrivate)
    }

    @Test
    fun comicReaderSupportsCustomRemotePageSourceAndSubtitleHint() {
        val cbz = makeSampleCbz("remote_stream_comic", pages = 2)
        val localSource = com.nodownload.app.comic.PlainCbzPageSource(cbz)
        composeRule.setContent {
            NoDownloadTheme {
                ComicReaderContent(
                    title = "远端流式漫画",
                    filePath = "remote://f-1",
                    isEncryptedVault = false,
                    vaultKeyBytes = null,
                    onDismiss = {},
                    customPageSourceFactory = { localSource },
                    subtitleHint = "软路由按页远程阅读 · 不占手机空间"
                )
            }
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithText("1 / 2 页").assertIsDisplayed()
                composeRule.onNodeWithText("软路由按页远程阅读 · 不占手机空间").assertIsDisplayed()
                true
            }.getOrDefault(false)
        }
    }

    @Test
    fun decodeSampledBitmapPreservesHighResMangaWithoutPowerOfTwoCliff() {
        // 900x1200 manga page with maxWidth=1280, maxHeight=2048 must stay at full 900x1200 (never halved)
        val hdBmp = Bitmap.createBitmap(900, 1200, Bitmap.Config.ARGB_8888)
        hdBmp.eraseColor(Color.DKGRAY)
        val hdBytes = ByteArrayOutputStream().also {
            hdBmp.compress(Bitmap.CompressFormat.JPEG, 95, it)
            hdBmp.recycle()
        }.toByteArray()

        val decodedHd = decodeSampledBitmap(hdBytes, maxWidth = 1280, maxHeight = 2048)
        assertNotNull(decodedHd)
        assertEquals(900, decodedHd!!.width)
        assertEquals(1200, decodedHd.height)
        decodedHd.recycle()

        // 1400x1800 slightly exceeds maxWidth=1280: must scale smoothly to ~1280w instead of collapsing to 700w
        val uhdBmp = Bitmap.createBitmap(1400, 1800, Bitmap.Config.ARGB_8888)
        uhdBmp.eraseColor(Color.GRAY)
        val uhdBytes = ByteArrayOutputStream().also {
            uhdBmp.compress(Bitmap.CompressFormat.JPEG, 95, it)
            uhdBmp.recycle()
        }.toByteArray()

        val decodedUhd = decodeSampledBitmap(uhdBytes, maxWidth = 1280, maxHeight = 2048)
        assertNotNull(decodedUhd)
        assertTrue("Expected smooth downscale >= 1250w, got ${decodedUhd!!.width}", decodedUhd.width in 1250..1280)
        assertTrue("Expected height <= 2048, got ${decodedUhd.height}", decodedUhd.height <= 2048)
        decodedUhd.recycle()
    }

    @Test
    fun decodeComicPagePreservesFullWidthOnTallWebtoonStrip() {
        val tallBmp = Bitmap.createBitmap(500, 2600, Bitmap.Config.ARGB_8888)
        tallBmp.eraseColor(Color.LTGRAY)
        val tallBytes = ByteArrayOutputStream().also {
            tallBmp.compress(Bitmap.CompressFormat.JPEG, 95, it)
            tallBmp.recycle()
        }.toByteArray()

        val page = decodeComicPage(tallBytes, maxWidth = 1080, maxTileHeight = 1024, maxTextureHeight = 2048)
        assertNotNull(page)
        assertEquals(500, page!!.sourceWidth)
        assertEquals(2600, page.sourceHeight)
        // Width must stay sharp (>= 380px even in fallback; full 500px when BitmapRegionDecoder tiles)
        assertTrue("Expected tall strip width >= 380px, got ${page.decodedWidth}", page.decodedWidth >= 380)
        assertTrue("Expected non-empty tiles", page.tiles.isNotEmpty())
        assertTrue("Expected positive memory accounting", page.totalByteCount > 0)
        page.tiles.forEach { it.recycle() }
    }

    @Test
    fun extractorSheetSupportsLosslessPngCanvasAndPreferOriginalGallery() {
        var canvasSpec: ComicDownloadSpec? = null
        var gallerySpec: ComicDownloadSpec? = null

        val scan = ComicScanResult(
            title = "画质选项测试",
            pageUrl = "https://comic.example/g/101/",
            headers = emptyMap(),
            recommendedMode = ComicExtractionMode.CANVAS,
            webtoonImages = listOf(ComicCandidateImage(0, "https://cdn.example/1.jpg", 1200, 1800)),
            canvasCount = 5,
            mixedPanelCount = 5,
            galleryIndex = GalleryIndexInfo(
                viewerUrls = listOf("https://comic.example/s/a/1"),
                paginationUrls = emptyList(),
                totalPagesHint = 12
            ),
            gallerySingle = null
        )

        composeRule.setContent {
            NoDownloadTheme {
                ComicExtractorSheetContent(
                    activeTabId = "tab-q",
                    isScanning = false,
                    scanResult = scan,
                    scanError = null,
                    defaultPrivateDownload = false,
                    onRescan = {},
                    onStartComicDownload = { _, spec, _, _ ->
                        if (spec.mode == ComicExtractionMode.CANVAS) canvasSpec = spec
                        else gallerySpec = spec
                    },
                    onDismiss = {}
                )
            }
        }

        composeRule.onNodeWithText("无损 PNG").performScrollTo().performClick()
        composeRule.onNodeWithText("开始下载并打包 CBZ").performScrollTo().performClick()
        assertNotNull(canvasSpec)
        assertEquals("png", canvasSpec!!.canvasFormat)
        assertEquals(1.0, canvasSpec!!.canvasQuality, 0.001)

        composeRule.onNodeWithText("画廊逐页").performScrollTo().performClick()
        composeRule.onNodeWithText("原图优先（失败回退）").performScrollTo().performClick()
        composeRule.onNodeWithText("开始下载并打包 CBZ").performScrollTo().performClick()
        assertNotNull(gallerySpec)
        assertEquals(true, gallerySpec!!.preferOriginalImage)
    }

    @Test
    fun vaultScreenSplitsRemotePrivateComicsAndSupportsBidirectionalTransferAndFailedSave() {
        val context = RuntimeEnvironment.getApplication()
        val vault = VaultRepository(
            context,
            MediaStoreExporter(context),
            VideoThumbnailCache(context),
            customKeyProvider = { VaultCipher.generateRandomKeyBytes() }
        )

        var pushedLocalVaultComic: VaultComic? = null
        var openedRemoteComic: RemoteVaultVideo? = null
        var pulledRemoteComic: RemoteVaultVideo? = null
        var savedFailedPrivateTaskId: String? = null

        val localComic = VaultComic(
            id = "lvc-1",
            title = "本机加密漫画A",
            encryptedFilePath = File(tempFolder.root, "lvc1.cenc").absolutePath,
            encryptedThumbPath = null,
            sizeBytes = 4096L,
            pageCount = 10,
            addedAt = System.currentTimeMillis()
        )
        val remoteVideo = RemoteVaultVideo(
            id = "rvv-1",
            title = "远端私密视频V",
            sizeBytes = 8192L,
            durationMs = 60_000L,
            mediaKind = "video"
        )
        val remoteComic = RemoteVaultVideo(
            id = "rvc-1",
            title = "远端私密漫画C",
            sizeBytes = 6144L,
            durationMs = 0L,
            mediaKind = "comic",
            pageCount = 22
        )
        val failedPrivateUpload = DownloadTask(
            id = "fail-priv-1",
            title = "上传失败私密漫",
            url = "https://comic.example/p/1",
            type = MediaType.COMIC,
            comicSpecJson = ComicDownloadSpec(
                mode = ComicExtractionMode.CANVAS,
                pageUrl = "https://comic.example/p/1",
                uploadToRemoteAfterPack = true
            ).toJson(),
            status = DownloadStatus.FAILED,
            isPrivate = true,
            errorMessage = "软路由连接超时"
        )

        composeRule.setContent {
            NoDownloadTheme {
                VaultScreen(
                    videos = emptyList(),
                    vaultRepository = vault,
                    previewEngine = VideoFramePreviewEngine(context),
                    onPlay = {},
                    onUnhideToGallery = {},
                    onDelete = {},
                    onLock = {},
                    comics = listOf(localComic),
                    onPushVaultComicToRemote = { pushedLocalVaultComic = it },
                    remoteConfigured = true,
                    remoteVaultVideos = listOf(remoteVideo, remoteComic),
                    failedLocalPrivateComicUploads = listOf(failedPrivateUpload),
                    onSaveFailedLocalPrivateComicLocally = { savedFailedPrivateTaskId = it },
                    onPlayRemoteVault = { openedRemoteComic = it },
                    onPullRemoteVaultToLocal = { pulledRemoteComic = it }
                )
            }
        }

        // 1. Local vault comic -> upload to remote vault
        composeRule.onNodeWithText("加密漫画 (1)").performClick()
        composeRule.onNodeWithContentDescription("加密漫画选项").performClick()
        composeRule.onNodeWithText("加密上传至软路由").performClick()
        assertEquals("lvc-1", pushedLocalVaultComic?.id)

        // 2. Switch to Remote Private Vault -> verify sub-tabs & failed upload fallback
        composeRule.onNodeWithText("软路由私密库 (2)").performClick()
        composeRule.onNodeWithText("加密视频 (1)").assertIsDisplayed()
        composeRule.onNodeWithText("加密漫画 (1)").assertIsDisplayed()
        composeRule.onNodeWithText("  上传失败 · 加密保存到本机私密空间").assertIsDisplayed().performClick()
        assertEquals("fail-priv-1", savedFailedPrivateTaskId)

        // 3. Switch to Remote Private Comics sub-tab -> open & pull back to local vault
        composeRule.onNodeWithText("加密漫画 (1)").performClick()
        composeRule.onNodeWithText("远端私密漫画C").assertIsDisplayed().performClick()
        assertEquals("rvc-1", openedRemoteComic?.id)

        composeRule.onNodeWithContentDescription("远端密文漫画选项").performClick()
        composeRule.onNodeWithText("加密拉回本机私密空间").performClick()
        assertEquals("rvc-1", pulledRemoteComic?.id)
    }

    @Test
    fun downloadsScreenShowsSaveLocallyOptionForFailedRemoteComicUploads() {
        var savedTaskId: String? = null
        val failedPublicUpload = DownloadTask(
            id = "fail-pub-1",
            title = "上传失败条漫",
            url = "https://comic.example/pub",
            type = MediaType.COMIC,
            comicSpecJson = ComicDownloadSpec(
                mode = ComicExtractionMode.CANVAS,
                pageUrl = "https://comic.example/pub",
                uploadToRemoteAfterPack = true
            ).toJson(),
            status = DownloadStatus.FAILED,
            isPrivate = false,
            errorMessage = "上传超时"
        )

        composeRule.setContent {
            NoDownloadTheme {
                DownloadsScreen(
                    tasks = listOf(failedPublicUpload),
                    concurrencyLabel = "智能推荐",
                    onOpenConcurrencySettings = {},
                    onPause = {},
                    onResume = {},
                    onDelete = {},
                    onPlayCompleted = {},
                    onSaveFailedComicLocally = { savedTaskId = it }
                )
            }
        }

        composeRule.onNodeWithText("  上传失败 · 保存到本机漫画库").assertIsDisplayed().performClick()
        assertEquals("fail-pub-1", savedTaskId)
    }

    @Test
    fun libraryScreenShowsComicSpecificRemotePullAndPrivateUploadOptions() {
        val context = RuntimeEnvironment.getApplication()
        val cbz = makeSampleCbz("lib_push_comic", pages = 2)
        var pushedToRemoteVault: LibraryComic? = null
        var pulledRemoteComic: Pair<RemoteFile, Boolean>? = null

        val localComic = LibraryComic(
            id = "lc-up-1",
            title = "本地漫上传测试",
            filePath = cbz.absolutePath,
            sizeBytes = cbz.length(),
            pageCount = 2,
            addedAt = System.currentTimeMillis()
        )
        val remoteComic = RemoteFile(
            id = "rf-c-1",
            title = "软路由公有漫",
            fileName = "软路由公有漫.cbz",
            sizeBytes = 9999L,
            durationMs = 0L,
            mediaKind = "comic",
            pageCount = 15
        )

        composeRule.setContent {
            NoDownloadTheme {
                LibraryScreen(
                    videos = emptyList(),
                    thumbnailCache = VideoThumbnailCache(context),
                    previewEngine = VideoFramePreviewEngine(context),
                    lastPlayedVideo = null,
                    onPlay = {},
                    onHideToVault = {},
                    onShare = {},
                    onDelete = {},
                    onOpenVaultStealth = {},
                    comics = listOf(localComic),
                    onPushComicToRemote = {},
                    onPushComicToRemoteVault = { pushedToRemoteVault = it },
                    remoteConfigured = true,
                    remoteFiles = listOf(remoteComic),
                    onPullRemoteToLocal = { rf, priv -> pulledRemoteComic = rf to priv }
                )
            }
        }

        composeRule.onNodeWithText("离线漫画 (1)").performClick()
        composeRule.onNodeWithContentDescription("漫画选项").performClick()
        composeRule.onNodeWithText("加密上传至软路由私密空间").performClick()
        assertEquals("lc-up-1", pushedToRemoteVault?.id)

        composeRule.onNodeWithText("软路由库 (1)").performClick()
        composeRule.onNodeWithContentDescription("远端视频操作").performClick()
        composeRule.onNodeWithText("远程按页阅读").assertIsDisplayed()
        composeRule.onNodeWithText("拉回本机漫画库").performClick()
        assertEquals("rf-c-1", pulledRemoteComic?.first?.id)
        assertEquals(false, pulledRemoteComic?.second)
    }

    @Test
    fun comicReaderPrefetchesLookaheadPagesAndTogglesSmoothMode() {
        val cbz = makeSampleCbz("prefetch_comic", pages = 5)
        val delegate = com.nodownload.app.comic.PlainCbzPageSource(cbz)
        val prefetched = java.util.concurrent.CopyOnWriteArrayList<Int>()
        var toggledSmooth = false

        val trackingSource = object : CbzPageSource {
            override val pageCount: Int get() = delegate.pageCount
            override val pageNames: List<String> get() = delegate.pageNames
            override fun readPageBytes(index: Int): ByteArray = delegate.readPageBytes(index)
            override fun prefetchPages(indices: List<Int>) {
                prefetched.addAll(indices)
            }
            override fun close() = delegate.close()
        }

        composeRule.setContent {
            NoDownloadTheme {
                ComicReaderContent(
                    title = "预取加速测试",
                    filePath = "remote://prefetch-1",
                    isEncryptedVault = false,
                    customPageSourceFactory = { trackingSource },
                    smoothMode = false,
                    onToggleSmoothMode = { toggledSmooth = true },
                    onDismiss = {}
                )
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            prefetched.contains(1) && prefetched.contains(2)
        }
        composeRule.onNodeWithText("原图").assertIsDisplayed().performClick()
        assertTrue(toggledSmooth)
    }
}
