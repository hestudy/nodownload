package com.nodownload.app

import android.Manifest
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.fragment.app.FragmentActivity
import com.nodownload.app.browser.BrowserController
import com.nodownload.app.ui.NoDownloadApp
import com.nodownload.app.ui.theme.NoDownloadTheme

class MainActivity : FragmentActivity() {

    private lateinit var browserController: BrowserController

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* Notification is optional; downloads continue regardless */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )

        requestNotificationPermissionIfNeeded()

        val app = application as NoDownloadApplication
        browserController = BrowserController(this, app.mediaRepository, app.comicBridge)
        intent?.getStringExtra("open_url")?.takeIf { it.isNotBlank() }?.let { url ->
            browserController.loadInput(url)
        }
        val testUpdateApiUrl = if (BuildConfig.DEBUG) {
            intent?.getStringExtra("test_update_api_url")?.takeIf { it.isNotBlank() }
        } else {
            null
        }
        if (testUpdateApiUrl != null) {
            app.appUpdateManager.checkForUpdates(silent = false, overrideApiUrl = testUpdateApiUrl)
        } else {
            app.appUpdateManager.checkOnStartupIfDue()
        }

        setContent {
            NoDownloadTheme {
                NoDownloadApp(
                    browserController = browserController,
                    mediaRepository = app.mediaRepository,
                    downloadManager = app.downloadManager,
                    settingsStore = app.settingsStore,
                    thumbnailCache = app.thumbnailCache,
                    comicCoverStore = app.comicCoverStore,
                    previewEngine = app.previewEngine,
                    vaultRepository = app.vaultRepository,
                    appUpdateManager = app.appUpdateManager,
                    remoteWorkerRepository = app.remoteWorkerRepository,
                    okHttpClient = app.okHttpClient,
                    onSecureScreenChanged = { secure ->
                        if (secure) {
                            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                        } else {
                            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                        }
                    },
                    onKeepScreenOnChanged = { keepOn ->
                        if (keepOn) {
                            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        } else {
                            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        }
                    },
                    onImmersiveLandscapeChanged = { immersive ->
                        val insetsController = WindowCompat.getInsetsController(window, window.decorView)
                        if (immersive) {
                            insetsController.systemBarsBehavior =
                                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                            insetsController.hide(WindowInsetsCompat.Type.systemBars())
                            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                        } else {
                            insetsController.show(WindowInsetsCompat.Type.systemBars())
                            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                        }
                    }
                )
            }
        }
    }

    override fun onDestroy() {
        if (::browserController.isInitialized) {
            browserController.closeAll()
        }
        super.onDestroy()
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
}
