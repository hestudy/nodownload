package com.nodownload.app.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppVersionComparatorTest {

    @Test
    fun comparesSemanticVersionsCorrectly() {
        assertTrue(AppVersionComparator.isRemoteNewer("1.0.0", "v1.1.0"))
        assertTrue(AppVersionComparator.isRemoteNewer("1.2.0", "v1.10.0"))
        assertTrue(AppVersionComparator.isRemoteNewer("1.1.0-abc1234", "v1.1.0"))
        assertFalse(AppVersionComparator.isRemoteNewer("1.1.0", "v1.1.0"))
        assertFalse(AppVersionComparator.isRemoteNewer("1.2.0", "v1.1.9"))
        assertFalse(AppVersionComparator.isRemoteNewer("1.1.0", "v1.1.0-rc1"))
    }

    @Test
    fun parsesSha256FromBothChecksumFileAndGitHubDigest() {
        val hash = "f560eab226c7ee40b11b97cbdfaf2882eea55dd5fe92f2b68f32005de0ebdcb6"
        assertEquals(
            hash,
            AppVersionComparator.parseSha256("$hash  noDownload-v1.1.0-arm64-v8a-release.apk\n")
        )
        assertEquals(
            hash,
            AppVersionComparator.parseSha256("sha256:${hash.uppercase()}")
        )
        assertNull(AppVersionComparator.parseSha256("not-a-valid-hash"))
        assertNull(AppVersionComparator.parseSha256(null))
    }

    @Test
    fun selectsMatchingAbiApkAndCompanionSha256() {
        val hash = "f560eab226c7ee40b11b97cbdfaf2882eea55dd5fe92f2b68f32005de0ebdcb6"
        val assets = listOf(
            ReleaseAssetInfo(
                name = "noDownload-v1.2.0-armeabi-v7a-release.apk",
                downloadUrl = "https://example.com/v7a.apk",
                sizeBytes = 60_000_000L
            ),
            ReleaseAssetInfo(
                name = "noDownload-v1.2.0-arm64-v8a-release.apk",
                downloadUrl = "https://example.com/arm64.apk",
                sizeBytes = 81_000_000L,
                digest = "sha256:$hash"
            ),
            ReleaseAssetInfo(
                name = "noDownload-v1.2.0-arm64-v8a-release.apk.sha256",
                downloadUrl = "https://example.com/arm64.apk.sha256",
                sizeBytes = 106L
            )
        )

        val selected = AppVersionComparator.selectReleaseAssets(assets, preferredAbi = "arm64-v8a")
        assertNotNull(selected)
        assertEquals("noDownload-v1.2.0-arm64-v8a-release.apk", selected!!.apk.name)
        assertEquals("https://example.com/arm64.apk.sha256", selected.sha256Asset?.downloadUrl)
        assertEquals(hash, selected.inlineSha256)

        assertNull(AppVersionComparator.selectReleaseAssets(emptyList()))
    }
}
