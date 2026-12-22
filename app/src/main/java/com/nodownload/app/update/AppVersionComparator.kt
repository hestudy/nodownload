package com.nodownload.app.update

data class SemVer(
    val numbers: List<Int>,
    val preRelease: String? = null
) : Comparable<SemVer> {

    override fun compareTo(other: SemVer): Int {
        val maxLen = maxOf(numbers.size, other.numbers.size)
        for (i in 0 until maxLen) {
            val a = numbers.getOrElse(i) { 0 }
            val b = other.numbers.getOrElse(i) { 0 }
            if (a != b) return a.compareTo(b)
        }
        // Release (no pre-release suffix) is newer than pre-release/snapshot of the same version
        val thisHasPre = !preRelease.isNullOrBlank()
        val otherHasPre = !other.preRelease.isNullOrBlank()
        return when {
            !thisHasPre && otherHasPre -> 1
            thisHasPre && !otherHasPre -> -1
            thisHasPre && otherHasPre -> preRelease!!.compareTo(other.preRelease!!)
            else -> 0
        }
    }
}

data class ReleaseAssetInfo(
    val name: String,
    val downloadUrl: String,
    val sizeBytes: Long,
    val digest: String? = null
)

data class SelectedReleaseAssets(
    val apk: ReleaseAssetInfo,
    val sha256Asset: ReleaseAssetInfo?,
    val inlineSha256: String?
)

object AppVersionComparator {

    private val sha256Regex = Regex("""(?i)(?:sha256:)?\b([0-9a-f]{64})\b""")

    fun normalizeVersion(raw: String): String {
        return raw.trim().removePrefix("v").removePrefix("V")
    }

    fun parse(raw: String): SemVer {
        val cleaned = normalizeVersion(raw)
        val dashIdx = cleaned.indexOf('-')
        val corePart = if (dashIdx >= 0) cleaned.substring(0, dashIdx) else cleaned
        val prePart = if (dashIdx >= 0) cleaned.substring(dashIdx + 1).takeIf { it.isNotBlank() } else null
        val nums = corePart.split('.')
            .mapNotNull { seg -> seg.takeWhile { it.isDigit() }.toIntOrNull() }
            .ifEmpty { listOf(0) }
        return SemVer(nums, prePart)
    }

    fun isRemoteNewer(currentVersion: String, remoteTagOrVersion: String): Boolean {
        return parse(remoteTagOrVersion) > parse(currentVersion)
    }

    fun parseSha256(text: String?): String? {
        if (text.isNullOrBlank()) return null
        return sha256Regex.find(text)?.groupValues?.getOrNull(1)?.lowercase()
    }

    fun selectReleaseAssets(
        assets: List<ReleaseAssetInfo>,
        preferredAbi: String = "arm64-v8a"
    ): SelectedReleaseAssets? {
        val apkAssets = assets.filter { it.name.endsWith(".apk", ignoreCase = true) }
        if (apkAssets.isEmpty()) return null

        val chosenApk = apkAssets.firstOrNull {
            it.name.contains(preferredAbi, ignoreCase = true) && it.name.contains("release", ignoreCase = true)
        } ?: apkAssets.firstOrNull {
            it.name.contains(preferredAbi, ignoreCase = true)
        } ?: apkAssets.first()

        val exactSha = assets.firstOrNull {
            it.name.equals("${chosenApk.name}.sha256", ignoreCase = true)
        } ?: assets.firstOrNull {
            it.name.endsWith(".sha256", ignoreCase = true) &&
                it.name.contains(preferredAbi, ignoreCase = true)
        } ?: assets.firstOrNull {
            it.name.endsWith(".sha256", ignoreCase = true)
        }

        val inlineDigest = parseSha256(chosenApk.digest)
        return SelectedReleaseAssets(
            apk = chosenApk,
            sha256Asset = exactSha,
            inlineSha256 = inlineDigest
        )
    }
}
