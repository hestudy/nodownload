package com.nodownload.app

import android.app.Application
import com.nodownload.app.comic.ComicBridge
import com.nodownload.app.comic.ComicCoverStore
import com.nodownload.app.download.DownloadManager
import com.nodownload.app.download.DownloadSettingsStore
import com.nodownload.app.download.MediaStoreExporter
import com.nodownload.app.download.VideoFramePreviewEngine
import com.nodownload.app.download.VideoThumbnailCache
import com.nodownload.app.remote.RemoteSettingsStore
import com.nodownload.app.remote.RemoteWorkerRepository
import com.nodownload.app.sniffer.MediaRepository
import com.nodownload.app.update.AppUpdateManager
import com.nodownload.app.vault.VaultRepository
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

class NoDownloadApplication : Application() {

    lateinit var okHttpClient: OkHttpClient
        private set

    lateinit var mediaRepository: MediaRepository
        private set

    lateinit var comicBridge: ComicBridge
        private set

    lateinit var settingsStore: DownloadSettingsStore
        private set

    lateinit var thumbnailCache: VideoThumbnailCache
        private set

    lateinit var comicCoverStore: ComicCoverStore
        private set

    lateinit var previewEngine: VideoFramePreviewEngine
        private set

    lateinit var vaultRepository: VaultRepository
        private set

    lateinit var downloadManager: DownloadManager
        private set

    lateinit var appUpdateManager: AppUpdateManager
        private set

    lateinit var remoteSettingsStore: RemoteSettingsStore
        private set

    lateinit var remoteWorkerRepository: RemoteWorkerRepository
        private set

    override fun onCreate() {
        super.onCreate()
        val dispatcher = Dispatcher().apply {
            maxRequests = 64
            maxRequestsPerHost = 8
        }
        okHttpClient = OkHttpClient.Builder()
            .dispatcher(dispatcher)
            .connectionPool(ConnectionPool(8, 5, TimeUnit.MINUTES))
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()

        mediaRepository = MediaRepository()
        comicBridge = ComicBridge()
        settingsStore = DownloadSettingsStore(this)
        thumbnailCache = VideoThumbnailCache(this)
        comicCoverStore = ComicCoverStore(this)
        previewEngine = VideoFramePreviewEngine(this)
        val exporter = MediaStoreExporter(this)
        vaultRepository = VaultRepository(this, exporter, thumbnailCache)
        remoteSettingsStore = RemoteSettingsStore(this)
        remoteWorkerRepository = RemoteWorkerRepository(
            settingsStore = remoteSettingsStore,
            okHttpClient = okHttpClient,
            publicThumbCacheDir = File(cacheDir, "remote_public_thumbs")
        )
        downloadManager = DownloadManager(
            context = this,
            okHttpClient = okHttpClient,
            settingsStore = settingsStore,
            thumbnailCache = thumbnailCache,
            vaultRepository = vaultRepository,
            comicBridge = comicBridge,
            remoteComicUploader = { cbzFile, title, isPrivate ->
                remoteWorkerRepository.uploadComicCbz(cbzFile, title, isPrivate, vaultRepository)
            },
            comicCoverStore = comicCoverStore
        )
        appUpdateManager = AppUpdateManager(
            context = this,
            okHttpClient = okHttpClient
        )
    }
}
