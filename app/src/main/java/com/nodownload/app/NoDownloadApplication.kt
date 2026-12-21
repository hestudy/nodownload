package com.nodownload.app

import android.app.Application
import com.nodownload.app.download.DownloadManager
import com.nodownload.app.download.DownloadSettingsStore
import com.nodownload.app.download.VideoThumbnailCache
import com.nodownload.app.sniffer.MediaRepository
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

class NoDownloadApplication : Application() {

    lateinit var okHttpClient: OkHttpClient
        private set

    lateinit var mediaRepository: MediaRepository
        private set

    lateinit var settingsStore: DownloadSettingsStore
        private set

    lateinit var thumbnailCache: VideoThumbnailCache
        private set

    lateinit var downloadManager: DownloadManager
        private set

    override fun onCreate() {
        super.onCreate()
        okHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()

        mediaRepository = MediaRepository()
        settingsStore = DownloadSettingsStore(this)
        thumbnailCache = VideoThumbnailCache(this)
        downloadManager = DownloadManager(
            context = this,
            okHttpClient = okHttpClient,
            settingsStore = settingsStore,
            thumbnailCache = thumbnailCache
        )
    }
}
