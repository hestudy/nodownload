package com.nodownload.app.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import com.nodownload.app.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest

class AppUpdateManager(
    private val context: Context,
    private val okHttpClient: OkHttpClient,
    private val defaultApiUrl: String = GITHUB_LATEST_RELEASE_API,
    private val currentVersionProvider: () -> String = { BuildConfig.VERSION_NAME }
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }

    private val _state = MutableStateFlow<UpdateUiState>(UpdateUiState.Idle)
    val state: StateFlow<UpdateUiState> = _state.asStateFlow()

    private val _availableRelease = MutableStateFlow<ReleaseInfo?>(null)
    val availableRelease: StateFlow<ReleaseInfo?> = _availableRelease.asStateFlow()

    private val _dialogVisible = MutableStateFlow(false)
    val dialogVisible: StateFlow<Boolean> = _dialogVisible.asStateFlow()

    private var checkJob: Job? = null
    private var downloadJob: Job? = null

    val currentVersionName: String
        get() = currentVersionProvider()

    fun openDialog() {
        _dialogVisible.value = true
        if (_state.value is UpdateUiState.Idle) {
            checkForUpdates(silent = false)
        }
    }

    fun dismissDialog() {
        _dialogVisible.value = false
    }

    fun skipVersion(tagName: String) {
        prefs.edit().putString(KEY_SKIPPED_TAG, tagName).apply()
        _dialogVisible.value = false
    }

    fun checkOnStartupIfDue() {
        val now = System.currentTimeMillis()
        val lastCheck = prefs.getLong(KEY_LAST_CHECK_MS, 0L)
        if (now - lastCheck < AUTO_CHECK_INTERVAL_MS) return
        checkForUpdates(silent = true)
    }

    fun checkForUpdates(
        silent: Boolean = false,
        overrideApiUrl: String? = null
    ) {
        val currentState = _state.value
        if (currentState is UpdateUiState.Downloading || currentState is UpdateUiState.Verifying) {
            if (!silent) _dialogVisible.value = true
            return
        }
        if (currentState is UpdateUiState.ReadyToInstall && currentState.apkFile.exists()) {
            if (!silent) _dialogVisible.value = true
            return
        }

        checkJob?.cancel()
        if (!silent) {
            _dialogVisible.value = true
        }
        _state.value = UpdateUiState.Checking(silent = silent)

        checkJob = scope.launch {
            val apiUrl = overrideApiUrl?.takeIf { it.isNotBlank() } ?: defaultApiUrl
            val result = runCatching { fetchLatestRelease(apiUrl) }
            val currentVer = currentVersionProvider()
            val now = System.currentTimeMillis()

            result.onSuccess { release ->
                prefs.edit().putLong(KEY_LAST_CHECK_MS, now).apply()
                if (release == null) {
                    _availableRelease.value = null
                    _state.value = if (silent) {
                        UpdateUiState.Idle
                    } else {
                        UpdateUiState.UpToDate(currentVer, currentVer, now)
                    }
                    return@onSuccess
                }

                val isNewer = AppVersionComparator.isRemoteNewer(currentVer, release.tagName)
                if (isNewer) {
                    _availableRelease.value = release
                    // Reuse already downloaded and verified APK if present
                    val existingApk = File(updatesDir, sanitizeFileName(release.apkName))
                    if (existingApk.exists() && release.apkSizeBytes > 0L && existingApk.length() == release.apkSizeBytes) {
                        val expectedHash = resolveExpectedSha256(release)
                        val verified = expectedHash == null || computeSha256(existingApk).equals(expectedHash, ignoreCase = true)
                        if (verified) {
                            _state.value = UpdateUiState.ReadyToInstall(
                                release = release.copy(expectedSha256 = expectedHash ?: release.expectedSha256),
                                apkFile = existingApk,
                                sha256Verified = expectedHash != null
                            )
                            val skipped = prefs.getString(KEY_SKIPPED_TAG, null)
                            if (!silent || skipped != release.tagName) {
                                _dialogVisible.value = true
                            }
                            return@onSuccess
                        } else {
                            existingApk.delete()
                        }
                    }

                    _state.value = UpdateUiState.UpdateAvailable(
                        release = release,
                        currentVersion = currentVer
                    )
                    val skipped = prefs.getString(KEY_SKIPPED_TAG, null)
                    if (!silent || skipped != release.tagName) {
                        _dialogVisible.value = true
                    }
                } else {
                    _availableRelease.value = null
                    _state.value = if (silent) {
                        UpdateUiState.Idle
                    } else {
                        UpdateUiState.UpToDate(
                            currentVersion = currentVer,
                            latestVersion = release.versionName,
                            checkedAtMs = now
                        )
                    }
                }
            }.onFailure { err ->
                if (err is CancellationException) throw err
                Log.w(TAG, "Check update failed: ${err.message}", err)
                _state.value = if (silent) {
                    UpdateUiState.Idle
                } else {
                    UpdateUiState.Error(
                        message = friendlyErrorMessage(err),
                        release = _availableRelease.value
                    )
                }
            }
        }
    }

    fun startDownload(release: ReleaseInfo) {
        downloadJob?.cancel()
        _dialogVisible.value = true

        downloadJob = scope.launch {
            try {
                updatesDir.mkdirs()
                val safeName = sanitizeFileName(release.apkName)
                val finalApk = File(updatesDir, safeName)
                val partFile = File(updatesDir, "$safeName.part")

                // Remove stale APKs from previous versions
                updatesDir.listFiles()?.forEach { f ->
                    if (f.name != finalApk.name && f.name != partFile.name) {
                        f.delete()
                    }
                }

                // Fast path if final APK already exists and matches size
                if (finalApk.exists() && release.apkSizeBytes > 0L && finalApk.length() == release.apkSizeBytes) {
                    _state.value = UpdateUiState.Verifying(release)
                    val expectedHash = resolveExpectedSha256(release)
                    if (expectedHash == null || computeSha256(finalApk).equals(expectedHash, ignoreCase = true)) {
                        _state.value = UpdateUiState.ReadyToInstall(
                            release = release.copy(expectedSha256 = expectedHash ?: release.expectedSha256),
                            apkFile = finalApk,
                            sha256Verified = expectedHash != null
                        )
                        return@launch
                    } else {
                        finalApk.delete()
                    }
                }

                val existingPartBytes = if (partFile.exists()) partFile.length() else 0L
                val totalExpected = release.apkSizeBytes.coerceAtLeast(0L)
                val remainingBytes = (totalExpected - existingPartBytes).coerceAtLeast(0L)
                val requiredSpace = (remainingBytes + 50L * 1024L * 1024L).coerceAtLeast(120L * 1024L * 1024L)
                val usableSpace = updatesDir.usableSpace
                if (usableSpace > 0L && usableSpace < requiredSpace) {
                    throw IllegalStateException("存储空间不足，无法下载更新包（剩余不足 ${requiredSpace / (1024 * 1024)} MB）")
                }

                _state.value = UpdateUiState.Downloading(
                    release = release,
                    downloadedBytes = existingPartBytes,
                    totalBytes = totalExpected,
                    speedBytesPerSec = 0L
                )

                val reqBuilder = Request.Builder()
                    .url(release.apkDownloadUrl)
                    .header("User-Agent", "noDownload/${currentVersionProvider()} (Android)")
                if (existingPartBytes > 0L) {
                    reqBuilder.header("Range", "bytes=$existingPartBytes-")
                }

                okHttpClient.newCall(reqBuilder.build()).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        // If Range wasn't satisfiable (416), wipe partial and retry cleanly once
                        if (resp.code == 416 && partFile.exists()) {
                            partFile.delete()
                            throw IllegalStateException("断点文件已过期，请点击重试")
                        }
                        throw IllegalStateException("下载安装包失败（HTTP ${resp.code}）")
                    }

                    val body = resp.body ?: throw IllegalStateException("下载响应体为空")
                    val appendMode = resp.code == 206 && existingPartBytes > 0L
                    var downloaded = if (appendMode) existingPartBytes else 0L
                    val bodyLen = body.contentLength()
                    val totalBytes = when {
                        appendMode && bodyLen > 0L -> existingPartBytes + bodyLen
                        bodyLen > 0L -> bodyLen
                        else -> totalExpected
                    }

                    if (!appendMode && partFile.exists()) {
                        partFile.delete()
                    }

                    var lastReportTime = System.currentTimeMillis()
                    var lastReportBytes = downloaded
                    val buffer = ByteArray(64 * 1024)

                    FileOutputStream(partFile, appendMode).use { fos ->
                        body.byteStream().use { input ->
                            while (true) {
                                if (!isActive) throw CancellationException("User cancelled update download")
                                val read = input.read(buffer)
                                if (read == -1) break
                                fos.write(buffer, 0, read)
                                downloaded += read

                                val now = System.currentTimeMillis()
                                val deltaMs = now - lastReportTime
                                if (deltaMs >= 200L) {
                                    val deltaBytes = (downloaded - lastReportBytes).coerceAtLeast(0L)
                                    val speed = (deltaBytes * 1000L) / deltaMs.coerceAtLeast(1L)
                                    lastReportTime = now
                                    lastReportBytes = downloaded
                                    _state.value = UpdateUiState.Downloading(
                                        release = release,
                                        downloadedBytes = downloaded,
                                        totalBytes = totalBytes,
                                        speedBytesPerSec = speed
                                    )
                                }
                            }
                            fos.flush()
                        }
                    }
                }

                // Verify SHA-256 before moving into place
                _state.value = UpdateUiState.Verifying(release)
                val expectedHash = resolveExpectedSha256(release)
                val verified = if (expectedHash != null) {
                    val actualHash = computeSha256(partFile)
                    if (!actualHash.equals(expectedHash, ignoreCase = true)) {
                        partFile.delete()
                        throw IllegalStateException("安装包 SHA-256 校验失败，文件可能已损坏，请重试")
                    }
                    true
                } else {
                    false
                }

                if (finalApk.exists()) finalApk.delete()
                if (!partFile.renameTo(finalApk)) {
                    partFile.copyTo(finalApk, overwrite = true)
                    partFile.delete()
                }

                _state.value = UpdateUiState.ReadyToInstall(
                    release = release.copy(expectedSha256 = expectedHash ?: release.expectedSha256),
                    apkFile = finalApk,
                    sha256Verified = verified
                )
            } catch (ce: CancellationException) {
                val rel = _availableRelease.value ?: release
                _state.value = UpdateUiState.UpdateAvailable(
                    release = rel,
                    currentVersion = currentVersionProvider()
                )
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "Download update failed: ${e.message}", e)
                _state.value = UpdateUiState.Error(
                    message = friendlyErrorMessage(e),
                    release = release
                )
            }
        }
    }

    fun cancelDownload() {
        downloadJob?.cancel()
        downloadJob = null
    }

    fun canInstallPackages(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    fun openUnknownSourcesSettings(activityContext: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        return runCatching {
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${activityContext.packageName}")
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            activityContext.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    fun installApk(activityContext: Context, apkFile: File): InstallLaunchResult {
        if (!apkFile.exists()) return InstallLaunchResult.FAILED
        if (!canInstallPackages()) {
            return InstallLaunchResult.NEED_UNKNOWN_SOURCES_PERMISSION
        }
        return runCatching {
            val uri = FileProvider.getUriForFile(
                activityContext,
                "${activityContext.packageName}.fileprovider",
                apkFile
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            activityContext.startActivity(intent)
            InstallLaunchResult.LAUNCHED
        }.onFailure {
            Log.e(TAG, "Failed to launch APK installer", it)
        }.getOrDefault(InstallLaunchResult.FAILED)
    }

    private fun fetchLatestRelease(apiUrl: String): ReleaseInfo? {
        val req = Request.Builder()
            .url(apiUrl)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "noDownload/${currentVersionProvider()} (Android)")
            .build()

        okHttpClient.newCall(req).execute().use { resp ->
            if (resp.code == 404) return null
            if (resp.code == 403) {
                throw IllegalStateException("GitHub API 请求频率受限，请稍后再试或直接打开发布页")
            }
            if (!resp.isSuccessful) {
                throw IllegalStateException("检查更新失败（HTTP ${resp.code}）")
            }
            val bodyStr = resp.body?.string().orEmpty()
            return parseReleaseJson(bodyStr)
        }
    }

    private fun resolveExpectedSha256(release: ReleaseInfo): String? {
        release.expectedSha256?.let { return it }
        val shaUrl = release.sha256Url ?: return null
        return runCatching {
            val req = Request.Builder()
                .url(shaUrl)
                .header("User-Agent", "noDownload/${currentVersionProvider()} (Android)")
                .build()
            okHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                AppVersionComparator.parseSha256(resp.body?.string())
            }
        }.getOrNull()
    }

    private fun computeSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        FileInputStream(file).use { fis ->
            while (true) {
                val read = fis.read(buf)
                if (read == -1) break
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun sanitizeFileName(name: String): String {
        return name.replace(Regex("""[^A-Za-z0-9._-]"""), "_")
            .takeIf { it.isNotBlank() } ?: "noDownload-update.apk"
    }

    private fun friendlyErrorMessage(err: Throwable): String {
        val msg = err.message.orEmpty()
        return when {
            msg.isNotBlank() && (msg.contains("HTTP") || msg.contains("校验") || msg.contains("频率") || msg.contains("断点")) -> msg
            err is java.net.UnknownHostException -> "无法连接更新服务器，请检查网络连接"
            err is java.net.SocketTimeoutException -> "连接更新服务器超时，请稍后重试"
            msg.isNotBlank() -> "更新检查失败：$msg"
            else -> "更新检查失败，请稍后重试"
        }
    }

    companion object {
        private const val TAG = "AppUpdateManager"
        private const val PREFS_NAME = "app_update_prefs"
        private const val KEY_LAST_CHECK_MS = "last_check_ms"
        private const val KEY_SKIPPED_TAG = "skipped_tag"
        private const val AUTO_CHECK_INTERVAL_MS = 6L * 60L * 60L * 1000L

        const val GITHUB_RELEASES_PAGE = "https://github.com/hestudy/nodownload/releases"
        const val GITHUB_LATEST_RELEASE_API =
            "https://api.github.com/repos/hestudy/nodownload/releases/latest"

        fun parseReleaseJson(jsonText: String): ReleaseInfo? {
            if (jsonText.isBlank()) return null
            val root = JSONObject(jsonText)
            val tagName = root.optString("tag_name").trim()
            if (tagName.isBlank()) return null

            val assetsArray = root.optJSONArray("assets") ?: JSONArray()
            val assets = buildList {
                for (i in 0 until assetsArray.length()) {
                    val obj = assetsArray.optJSONObject(i) ?: continue
                    val name = obj.optString("name").trim()
                    val url = obj.optString("browser_download_url").trim()
                    if (name.isBlank() || url.isBlank()) continue
                    add(
                        ReleaseAssetInfo(
                            name = name,
                            downloadUrl = url,
                            sizeBytes = obj.optLong("size", 0L),
                            digest = obj.optString("digest").takeIf { it.isNotBlank() }
                        )
                    )
                }
            }

            val preferredAbi = Build.SUPPORTED_ABIS?.firstOrNull()?.takeIf { it.isNotBlank() } ?: "arm64-v8a"
            val selected = AppVersionComparator.selectReleaseAssets(assets, preferredAbi) ?: return null

            return ReleaseInfo(
                tagName = tagName,
                versionName = AppVersionComparator.normalizeVersion(tagName),
                title = root.optString("name").trim().ifBlank { tagName },
                releaseNotes = root.optString("body").trim().ifBlank { "包含性能优化与问题修复。" },
                htmlUrl = root.optString("html_url").trim().ifBlank { GITHUB_RELEASES_PAGE },
                publishedAt = root.optString("published_at").trim(),
                apkName = selected.apk.name,
                apkDownloadUrl = selected.apk.downloadUrl,
                apkSizeBytes = selected.apk.sizeBytes,
                sha256Url = selected.sha256Asset?.downloadUrl,
                expectedSha256 = selected.inlineSha256
            )
        }
    }
}
