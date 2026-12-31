package com.example

import android.app.Application
import android.content.Context
import com.example.data.db.AppDatabase
import com.example.data.engine.DeviceGuardMonitor
import com.example.data.engine.HybridExtractionEngine
import com.example.data.preferences.SettingsRepository
import com.example.data.repository.DownloadRepository
import com.example.data.security.CookieVault
import com.example.data.storage.MediaMuxerProcessor
import com.example.data.storage.StoragePreflight
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

class AppContainer(context: Context) {
    private val appContext = context.applicationContext
    val database = AppDatabase.getInstance(appContext)
    val settingsRepository = SettingsRepository(appContext)
    val storagePreflight = StoragePreflight(appContext)
    val cookieVault = CookieVault(appContext)
    val extractionEngine = HybridExtractionEngine(appContext = appContext)
    val mediaMuxerProcessor = MediaMuxerProcessor()
    val deviceGuardMonitor = DeviceGuardMonitor(appContext)
    val downloadRepository = DownloadRepository(
        context = appContext,
        dao = database.downloadDao(),
        settingsRepository = settingsRepository,
        storagePreflight = storagePreflight,
        cookieVault = cookieVault,
        engine = extractionEngine,
        guardMonitor = deviceGuardMonitor,
        mediaMuxerProcessor = mediaMuxerProcessor
    )
}

class FluxFetchApp : Application(), ImageLoaderFactory {
    lateinit var container: AppContainer
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        appScope.launch {
            container.downloadRepository.performStartupRecovery()
            container.downloadRepository.refreshEngineStatus()
        }
    }

    override fun newImageLoader(): ImageLoader {
        val cdnHeaderInterceptor = Interceptor { chain ->
            val original = chain.request()
            val urlStr = original.url.toString().replace("&amp;", "&")
            val ua = HybridExtractionEngine.resolveCdnUserAgent(urlStr)
            val referer = original.header("Referer") ?: HybridExtractionEngine.inferCdnReferer(urlStr)

            val firstReq = original.newBuilder()
                .url(urlStr)
                .header("User-Agent", ua)
                .header("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
                .header("Accept-Language", "en-US,en;q=0.9")
                .apply {
                    if (!referer.isNullOrBlank()) header("Referer", referer)
                }
                .build()

            val resp = chain.proceed(firstReq)
            // Retry without Referer on HTTP 400/403 (fixes strict fbcdn/instagram/tiktok preview edges)
            if ((resp.code == 400 || resp.code == 403) && !referer.isNullOrBlank()) {
                resp.close()
                val retryReq = original.newBuilder()
                    .url(urlStr)
                    .removeHeader("Referer")
                    .header("User-Agent", ua)
                    .header("Accept", "*/*")
                    .build()
                return@Interceptor chain.proceed(retryReq)
            }
            resp
        }

        val okHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .addInterceptor(cdnHeaderInterceptor)
            .build()

        return ImageLoader.Builder(this)
            .okHttpClient(okHttpClient)
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizePercent(0.20)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("image_cache"))
                    .maxSizeBytes(64L * 1024L * 1024L)
                    .build()
            }
            .crossfade(true)
            .respectCacheHeaders(false)
            .build()
    }
}
