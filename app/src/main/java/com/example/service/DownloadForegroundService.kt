package com.example.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.FluxFetchApp
import com.example.MainActivity
import com.example.R
import com.example.data.model.formatEta
import com.example.data.model.formatSpeed
import com.example.data.repository.ActiveServiceSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class DownloadForegroundService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observerJob: Job? = null
    private var lastNotifyMs: Long = 0L

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val repo = (application as FluxFetchApp).container.downloadRepository

        when (intent?.action) {
            ACTION_PAUSE_ALL -> {
                scope.launch { repo.pauseAllActive() }
                return START_NOT_STICKY
            }
            ACTION_RESUME_ALL -> {
                scope.launch { repo.resumeAllPaused() }
                return START_NOT_STICKY
            }
            ACTION_CANCEL_ALL -> {
                scope.launch { repo.cancelAllActive() }
                stopForegroundCompat()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_STOP -> {
                stopForegroundCompat()
                stopSelf()
                return START_NOT_STICKY
            }
            else -> {
                val snapshot = repo.serviceSnapshot.value
                val notification = buildNotification(snapshot)
                runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        ServiceCompat.startForeground(
                            this,
                            NOTIFICATION_ID,
                            notification,
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                            } else {
                                0
                            }
                        )
                    } else {
                        startForeground(NOTIFICATION_ID, notification)
                    }
                }
                startObservingProgress()
            }
        }
        return START_NOT_STICKY
    }

    private fun startObservingProgress() {
        if (observerJob?.isActive == true) return
        val repo = (application as FluxFetchApp).container.downloadRepository
        val nm = getSystemService(NotificationManager::class.java)

        observerJob = scope.launch {
            repo.serviceSnapshot.collectLatest { snapshot ->
                if (snapshot.activeCount <= 0) {
                    stopForegroundCompat()
                    stopSelf()
                    return@collectLatest
                }
                val now = System.currentTimeMillis()
                if (now - lastNotifyMs >= NOTIFY_THROTTLE_MS && canPostNotifications()) {
                    lastNotifyMs = now
                    runCatching {
                        nm?.notify(NOTIFICATION_ID, buildNotification(snapshot))
                    }
                }
            }
        }
    }

    private fun canPostNotifications(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        observerJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    private fun stopForegroundCompat() {
        observerJob?.cancel()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(
                getString(R.string.notif_channel_id),
                getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notif_channel_desc)
                setShowBadge(false)
            }
            manager?.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(snapshot: ActiveServiceSnapshot): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val pauseIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, DownloadForegroundService::class.java).apply { action = ACTION_PAUSE_ALL },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val cancelIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, DownloadForegroundService::class.java).apply { action = ACTION_CANCEL_ALL },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val pct = (snapshot.progress * 100f).toInt().coerceIn(0, 100)
        val statusText = buildString {
            append("${snapshot.activeCount} active")
            if (snapshot.speedBytesPerSec > 1.0) append(" • ${formatSpeed(snapshot.speedBytesPerSec)}")
            if (snapshot.etaSeconds >= 0) append(" • ETA ${formatEta(snapshot.etaSeconds)}")
        }

        return NotificationCompat.Builder(this, getString(R.string.notif_channel_id))
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(snapshot.title.ifBlank { getString(R.string.app_name) })
            .setContentText(statusText)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, pct, snapshot.progress <= 0f)
            .addAction(0, getString(R.string.action_pause), pauseIntent)
            .addAction(0, getString(R.string.action_cancel), cancelIntent)
            .build()
    }

    companion object {
        const val NOTIFICATION_ID = 1042
        private const val NOTIFY_THROTTLE_MS = 350L
        const val ACTION_UPDATE = "com.example.fluxfetch.ACTION_UPDATE"
        const val ACTION_STOP = "com.example.fluxfetch.ACTION_STOP"
        const val ACTION_PAUSE_ALL = "com.example.fluxfetch.ACTION_PAUSE_ALL"
        const val ACTION_RESUME_ALL = "com.example.fluxfetch.ACTION_RESUME_ALL"
        const val ACTION_CANCEL_ALL = "com.example.fluxfetch.ACTION_CANCEL_ALL"
    }
}
