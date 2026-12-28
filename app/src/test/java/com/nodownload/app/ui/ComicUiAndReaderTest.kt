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
import com.nodownload.app.comic.ComicCandidateImage
import com.nodownload.app.comic.ComicDownloadSpec
import com.nodownload.app.comic.ComicExtractionMode
import com.nodownload.app.comic.ComicScanResult
import com.nodownload.app.comic.GalleryIndexInfo
import com.nodownload.app.comic.LibraryComic
import com.nodownload.app.comic.VaultComic
import com.nodownload.app.download.MediaStoreExporter
import com.nodownload.app.download.VideoFramePreviewEngine
import com.nodownload.app.download.VideoThumbnailCache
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
@Config(sdk = [33])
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
}
