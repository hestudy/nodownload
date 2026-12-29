package com.nodownload.app.ui

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.nodownload.app.comic.CbzArchive
import com.nodownload.app.comic.LibraryComic
import com.nodownload.app.comic.VaultComic
import com.nodownload.app.download.MediaStoreExporter
import com.nodownload.app.download.VideoFramePreviewEngine
import com.nodownload.app.download.VideoThumbnailCache
import com.nodownload.app.remote.RemoteFile
import com.nodownload.app.remote.RemoteVaultVideo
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
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w412dp-h915dp-xxhdpi")
class ComicCoverAndRemoteVideoUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun makeBitmap(colorInt: Int, w: Int = 240, h: Int = 150): Bitmap =
        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(colorInt) }

    private fun makeSampleCbz(name: String, pages: Int = 3): File {
        val colors = listOf(Color.RED, Color.GREEN, Color.BLUE, Color.CYAN)
        val imgs = (0 until pages).map { idx ->
            val bmp = makeBitmap(colors[idx % colors.size], 160, 240)
            val baos = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 90, baos)
            bmp.recycle()
            tempFolder.newFile("${name}_$idx.jpg").apply { writeBytes(baos.toByteArray()) }
        }
        return File(tempFolder.root, "$name.cbz").also {
            CbzArchive.packToCbz(imgs, it, title = name)
        }
    }

    @Test
    fun libraryScreenRendersRemoteVideoCoverAndComicChangeCoverMenus() {
        val context = RuntimeEnvironment.getApplication()
        val localCbz = makeSampleCbz("local_ui_comic", pages = 2)
        val localComic = LibraryComic(
            id = "lc-1",
            title = "本机封面测试漫画",
            filePath = localCbz.absolutePath,
            sizeBytes = localCbz.length(),
            pageCount = 2,
            addedAt = System.currentTimeMillis()
        )
        val remoteVideo = RemoteFile(
            id = "rv-1",
            title = "软路由高清视频",
            fileName = "rv1.mp4",
            sizeBytes = 50_000_000L,
            durationMs = 120_000L,
            resolutionLabel = "1080P",
            hasThumbnail = true,
            mediaKind = "video"
        )
        val remoteComic = RemoteFile(
            id = "rc-1",
            title = "软路由彩页漫画",
            fileName = "rc1.cbz",
            sizeBytes = 12_000_000L,
            durationMs = 0L,
            hasThumbnail = true,
            mediaKind = "comic",
            pageCount = 18
        )

        var changedLocalComic: LibraryComic? = null
        var changedRemoteComic: RemoteFile? = null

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
                    comicCoverLoader = { makeBitmap(Color.MAGENTA, 180, 240) },
                    onChangeComicCover = { changedLocalComic = it },
                    remoteConfigured = true,
                    remoteFiles = listOf(remoteVideo, remoteComic),
                    remoteCoverLoader = { rf ->
                        if (rf.isComic) makeBitmap(Color.CYAN, 180, 240) else makeBitmap(Color.YELLOW, 320, 180)
                    },
                    onChangeRemoteComicCover = { changedRemoteComic = it }
                )
            }
        }

        // 1. Switch to 离线漫画 tab and trigger 更换封面
        composeRule.onNodeWithText("离线漫画 (1)").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithContentDescription("本机封面测试漫画").assertIsDisplayed()
                true
            }.getOrDefault(false)
        }
        composeRule.onNodeWithContentDescription("漫画选项").performClick()
        composeRule.onNodeWithText("更换封面").assertIsDisplayed().performClick()
        assertEquals(localComic.id, changedLocalComic?.id)

        // 2. Switch to 软路由库 tab -> verify BOTH remote video cover & remote comic cover render
        composeRule.onNodeWithText("软路由库 (2)").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithContentDescription("软路由高清视频").assertIsDisplayed()
                composeRule.onNodeWithContentDescription("软路由彩页漫画").assertIsDisplayed()
                true
            }.getOrDefault(false)
        }
        // Trigger 更换封面 on remote comic (2nd card in remote grid)
        composeRule.onAllNodesWithContentDescription("远端视频操作")[1].performClick()
        composeRule.onNodeWithText("更换封面").assertIsDisplayed().performClick()
        assertEquals(remoteComic.id, changedRemoteComic?.id)
    }

    @Test
    fun vaultScreenRendersRemotePrivateVideoCoverAndPrivateComicCoverMenus() {
        val context = RuntimeEnvironment.getApplication()
        val key = VaultCipher.generateRandomKeyBytes()
        val vaultRepo = VaultRepository(
            context = context,
            exporter = MediaStoreExporter(context),
            publicThumbCache = VideoThumbnailCache(context),
            customKeyProvider = { key }
        )
        vaultRepo.setupPins("123456", null, enableBiometric = false)

        val localVaultComic = VaultComic(
            id = "lvc-1",
            title = "本机私密漫画",
            encryptedFilePath = tempFolder.newFile("lvc.cenc").absolutePath,
            encryptedThumbPath = null,
            sizeBytes = 4096L,
            pageCount = 12,
            addedAt = System.currentTimeMillis()
        )
        val remoteVaultVideo = RemoteVaultVideo(
            id = "rvv-1",
            title = "软路由密文视频",
            sizeBytes = 64_000_000L,
            durationMs = 95_000L,
            resolutionLabel = "4K",
            mediaKind = "video",
            hasThumbnail = false
        )
        val remoteVaultComic = RemoteVaultVideo(
            id = "rvc-1",
            title = "软路由密文漫画",
            sizeBytes = 15_000_000L,
            durationMs = 0L,
            mediaKind = "comic",
            pageCount = 24,
            hasThumbnail = false
        )

        var changedLocalVault: VaultComic? = null
        var changedRemoteVault: RemoteVaultVideo? = null

        composeRule.setContent {
            NoDownloadTheme {
                VaultScreen(
                    videos = emptyList(),
                    vaultRepository = vaultRepo,
                    previewEngine = VideoFramePreviewEngine(context),
                    onPlay = {},
                    onUnhideToGallery = {},
                    onDelete = {},
                    onLock = {},
                    comics = listOf(localVaultComic),
                    onChangeVaultComicCover = { changedLocalVault = it },
                    remoteConfigured = true,
                    remoteVaultVideos = listOf(remoteVaultVideo, remoteVaultComic),
                    onChangeRemoteVaultComicCover = { changedRemoteVault = it },
                    remoteVaultCoverLoader = { item ->
                        if (item.isComic) makeBitmap(Color.BLUE, 180, 240) else makeBitmap(Color.GREEN, 320, 180)
                    }
                )
            }
        }

        // 1. Local private comic menu -> 更换封面
        composeRule.onNodeWithText("加密漫画 (1)").performClick()
        composeRule.onNodeWithContentDescription("加密漫画选项").performClick()
        composeRule.onNodeWithText("更换封面").assertIsDisplayed().performClick()
        assertEquals(localVaultComic.id, changedLocalVault?.id)

        // 2. Remote private vault -> video cover renders even when hasThumbnail=false (fallback loader)
        composeRule.onNodeWithText("软路由私密库 (2)").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithContentDescription("软路由密文视频").assertIsDisplayed()
                true
            }.getOrDefault(false)
        }

        // 3. Remote private comic -> cover renders even when hasThumbnail=false & 更换封面 menu triggers
        composeRule.onNodeWithText("加密漫画 (1)").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithContentDescription("软路由密文漫画").assertIsDisplayed()
                true
            }.getOrDefault(false)
        }
        composeRule.onNodeWithContentDescription("远端密文漫画选项").performClick()
        composeRule.onNodeWithText("更换封面").assertIsDisplayed().performClick()
        assertEquals(remoteVaultComic.id, changedRemoteVault?.id)
    }

    @Test
    fun comicReaderSetCurrentPageAsCoverAndCoverPickerSheetSelectPage() {
        val cbz = makeSampleCbz("reader_cover_test", pages = 3)
        val capturedPageIdx = AtomicInteger(-1)
        val capturedBytes = AtomicReference<ByteArray?>(null)

        composeRule.setContent {
            NoDownloadTheme {
                ComicReaderContent(
                    title = "阅读器设封面测试",
                    filePath = cbz.absolutePath,
                    isEncryptedVault = false,
                    onSetPageAsCover = { idx, bytes ->
                        capturedPageIdx.set(idx)
                        capturedBytes.set(bytes)
                    },
                    onDismiss = {}
                )
            }
        }

        composeRule.waitUntil(timeoutMillis = 15_000L) {
            runCatching {
                composeRule.onNodeWithText("1 / 3 页").assertIsDisplayed()
                composeRule.onNodeWithText("设为封面").assertIsDisplayed()
                true
            }.getOrDefault(false)
        }
        composeRule.onNodeWithContentDescription("下一页").performClick()
        composeRule.waitUntil(timeoutMillis = 15_000L) {
            runCatching {
                composeRule.onNodeWithText("2 / 3 页").assertIsDisplayed()
                true
            }.getOrDefault(false)
        }
        composeRule.onNodeWithText("设为封面").performClick()

        composeRule.waitUntil(timeoutMillis = 15_000L) {
            capturedPageIdx.get() == 1 && capturedBytes.get()?.isNotEmpty() == true
        }
        assertEquals(1, capturedPageIdx.get())
        assertNotNull(capturedBytes.get())
        assertTrue(capturedBytes.get()!!.isNotEmpty())
    }

    @Test
    fun coverPickerSheetDisplaysGalleryResetAndSelectsComicPage() {
        val cbz = makeSampleCbz("picker_sheet_test", pages = 3)
        var galleryClicked = false
        var resetClicked = false
        var selectedPageIdx = -1

        composeRule.setContent {
            NoDownloadTheme {
                ComicCoverPickerSheetContent(
                    title = "封面选择器测试漫画",
                    isEncryptedVault = true,
                    pageSourceFactory = { CbzArchive.openPlain(cbz) },
                    onPickFromGallery = { galleryClicked = true },
                    onSelectPage = { _, idx -> selectedPageIdx = idx },
                    onResetDefault = { resetClicked = true },
                    onDismiss = {}
                )
            }
        }

        composeRule.waitUntil(timeoutMillis = 15_000L) {
            runCatching {
                composeRule.onNodeWithText("AES-256 加密").assertIsDisplayed()
                composeRule.onNodeWithText("从相册选图").assertIsDisplayed()
                composeRule.onNodeWithText("恢复第 1 页").assertIsDisplayed()
                composeRule.onNodeWithContentDescription("选第 2 页作封面").assertIsDisplayed()
                true
            }.getOrDefault(false)
        }

        composeRule.onNodeWithText("从相册选图").performClick()
        assertTrue(galleryClicked)

        composeRule.onNodeWithText("恢复第 1 页").performClick()
        assertTrue(resetClicked)

        composeRule.onNodeWithContentDescription("选第 2 页作封面").performClick()
        assertEquals(1, selectedPageIdx)
    }
}
