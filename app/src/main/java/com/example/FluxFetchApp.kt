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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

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

class FluxFetchApp : Application() {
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
}
