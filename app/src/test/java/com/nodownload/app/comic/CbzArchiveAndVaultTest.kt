package com.nodownload.app.comic

import android.graphics.Bitmap
import android.graphics.Color
import com.nodownload.app.download.MediaStoreExporter
import com.nodownload.app.download.VideoThumbnailCache
import com.nodownload.app.vault.VaultCipher
import com.nodownload.app.vault.VaultMode
import com.nodownload.app.vault.VaultRepository
import kotlinx.coroutines.test.runTest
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
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class CbzArchiveAndVaultTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun createTestJpeg(width: Int, height: Int, color: Int): ByteArray {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(color)
        val baos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 90, baos)
        bmp.recycle()
        return baos.toByteArray()
    }

    @Test
    fun naturalSortOrdersPageNumbersCorrectly() {
        val unsorted = listOf("page_10.jpg", "page_2.jpg", "page_1.jpg", "page_003.png", "page_11.webp")
        val sorted = unsorted.sortedWith(CbzArchive.naturalSortComparator())
        assertEquals(
            listOf("page_1.jpg", "page_2.jpg", "page_003.png", "page_10.jpg", "page_11.webp"),
            sorted
        )
    }

    @Test
    fun detectImageExtensionRecognizesMagicBytes() {
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0)
        val jpg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0, 0, 0, 0, 0, 0, 0, 0)
        val gif = "GIF89a000000".toByteArray()
        val webp = "RIFF0000WEBP".toByteArray()

        assertEquals("png", CbzArchive.detectImageExtension(png, "bin"))
        assertEquals("jpg", CbzArchive.detectImageExtension(jpg, "bin"))
        assertEquals("gif", CbzArchive.detectImageExtension(gif, "bin"))
        assertEquals("webp", CbzArchive.detectImageExtension(webp, "bin"))
    }

    @Test
    fun packAndReadPlainAndEncryptedCbzByteForByte() {
        val img0 = createTestJpeg(120, 180, Color.RED)
        val img1 = createTestJpeg(120, 180, Color.GREEN)
        val img2 = createTestJpeg(120, 180, Color.BLUE)
        val files = listOf(img0, img1, img2).mapIndexed { i, bytes ->
            tempFolder.newFile("src_$i.bin").apply { writeBytes(bytes) }
        }

        val cbz = File(tempFolder.root, "sample.cbz")
        CbzArchive.packToCbz(files, cbz, title = "测试漫画 <Vol.1>")

        val summary = CbzArchive.inspectCbz(cbz, readCover = true)
        assertEquals(3, summary.pageCount)
        assertEquals(listOf("0001.jpg", "0002.jpg", "0003.jpg"), summary.imageEntries)
        assertArrayEquals(img0, summary.coverBytes)

        CbzArchive.openPlain(cbz).use { plain ->
            assertEquals(3, plain.pageCount)
            assertArrayEquals(img0, plain.readPageBytes(0))
            assertArrayEquals(img1, plain.readPageBytes(1))
            assertArrayEquals(img2, plain.readPageBytes(2))
        }

        // Encrypt into AES-256-CTR vault blob and verify random-order zero-plaintext reading
        val key = VaultCipher.generateRandomKeyBytes()
        val encFile = File(tempFolder.root, "sample.cenc")
        cbz.inputStream().use { input ->
            encFile.outputStream().use { output ->
                VaultCipher.encryptStreamToFile(input, cbz.length(), output, key)
            }
        }

        // Ciphertext must not start with ZIP magic PK\x03\x04
        val rawEncHead = encFile.readBytes().copyOfRange(0, 8)
        assertArrayEquals(VaultCipher.MAGIC, rawEncHead)

        CbzArchive.openEncrypted(encFile, key).use { encrypted ->
            assertEquals(3, encrypted.pageCount)
            // Read in reverse / random order to prove CTR random-seek offset math is exact
            assertArrayEquals(img2, encrypted.readPageBytes(2))
            assertArrayEquals(img0, encrypted.readPageBytes(0))
            assertArrayEquals(img1, encrypted.readPageBytes(1))
        }
    }

    @Test
    fun encryptedCbzReaderSupportsDeflatedEntries() {
        val pageA = createTestJpeg(100, 100, Color.CYAN)
        val pageB = createTestJpeg(100, 100, Color.MAGENTA)
        val deflatedCbz = File(tempFolder.root, "deflated.cbz")
        ZipOutputStream(deflatedCbz.outputStream()).use { zos ->
            zos.putNextEntry(ZipEntry("0001.jpg").apply { method = ZipEntry.DEFLATED })
            zos.write(pageA)
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("0002.jpg").apply { method = ZipEntry.DEFLATED })
            zos.write(pageB)
            zos.closeEntry()
        }

        val key = VaultCipher.generateRandomKeyBytes()
        val encFile = File(tempFolder.root, "deflated.cenc")
        deflatedCbz.inputStream().use { input ->
            encFile.outputStream().use { output ->
                VaultCipher.encryptStreamToFile(input, deflatedCbz.length(), output, key)
            }
        }

        CbzArchive.openEncrypted(encFile, key).use { src ->
            assertEquals(2, src.pageCount)
            assertArrayEquals(pageB, src.readPageBytes(1))
            assertArrayEquals(pageA, src.readPageBytes(0))
        }
    }

    @Test
    fun vaultRepositoryIngestsReadsAndUnhidesComicSecurely() = runTest {
        val context = RuntimeEnvironment.getApplication()
        val exporter = MediaStoreExporter(context)
        val thumbCache = VideoThumbnailCache(context)
        val fixedKey = VaultCipher.generateRandomKeyBytes()
        val vault = VaultRepository(context, exporter, thumbCache, customKeyProvider = { fixedKey })

        vault.setupPins(realPin = "123456", decoyPin = "654321", enableBiometric = false)
        assertEquals(VaultMode.REAL, vault.mode.value)

        val img0 = createTestJpeg(240, 360, Color.YELLOW)
        val img1 = createTestJpeg(240, 360, Color.DKGRAY)
        val files = listOf(img0, img1).mapIndexed { i, b ->
            tempFolder.newFile("v_$i.jpg").apply { writeBytes(b) }
        }
        val srcCbz = File(tempFolder.root, "secret.cbz")
        CbzArchive.packToCbz(files, srcCbz, title = "私密漫画测试")

        val ingested = vault.ingestCbzDirectly(srcCbz, "私密漫画测试", pageCountHint = 2)
        assertEquals(2, ingested.pageCount)
        assertTrue(File(ingested.encryptedFilePath).exists())
        assertEquals(1, vault.comics.value.size)

        // Cover thumbnail decrypts in memory
        val coverBmp = vault.loadDecryptedComicCover(ingested)
        assertNotNull(coverBmp)

        // Direct encrypted reading works
        CbzArchive.openEncrypted(File(ingested.encryptedFilePath), vault.dataKey()).use { src ->
            assertEquals(2, src.pageCount)
            assertArrayEquals(img0, src.readPageBytes(0))
            assertArrayEquals(img1, src.readPageBytes(1))
        }

        // Decoy PIN hides real comics
        vault.lock()
        assertTrue(vault.comics.value.isEmpty())
        vault.verifyPinAndUnlock("654321")
        assertEquals(VaultMode.DECOY, vault.mode.value)
        assertTrue(vault.comics.value.isEmpty())

        // Real PIN restores list and unhide moves CBZ back to localComicsDir
        vault.verifyPinAndUnlock("123456")
        assertEquals(1, vault.comics.value.size)
        vault.unhideComicToDownloads(ingested)
        assertTrue(vault.comics.value.isEmpty())
        assertFalse(File(ingested.encryptedFilePath).exists())
        val restored = exporter.localComicsDir.listFiles { f -> f.extension == "cbz" }.orEmpty()
        assertTrue(restored.isNotEmpty())
        assertEquals(2, CbzArchive.inspectCbz(restored.first()).pageCount)
    }
}
