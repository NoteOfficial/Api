package com.example.data.engine

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import com.example.data.model.AppSettings
import com.example.data.model.DeviceGuardStatus

class DeviceGuardMonitor(private val context: Context) {

    fun evaluate(settings: AppSettings, freeBytes: Long): DeviceGuardStatus {
        val (isConnected, isWifi) = checkNetwork()
        val (batteryPercent, isCharging) = checkBattery()
        val thermalThrottled = checkThermal()

        val lowStorage = freeBytes in 1L until LOW_STORAGE_HOLD_BYTES
        val lowBattery = !isCharging && batteryPercent <= LOW_BATTERY_THROTTLE_PERCENT

        val pauseReason = when {
            !isConnected -> "Waiting for network connection"
            settings.wifiOnly && !isWifi -> "Paused by Wi-Fi only mode"
            lowStorage -> "Low storage (< 150 MB free)"
            else -> null
        }

        val effectiveConcurrency = when {
            pauseReason != null -> 0
            thermalThrottled || lowBattery -> 1
            else -> settings.maxConcurrency.coerceIn(1, 4)
        }

        return DeviceGuardStatus(
            isWifiConnected = isWifi,
            isNetworkConnected = isConnected,
            batteryPercent = batteryPercent,
            isCharging = isCharging,
            thermalThrottled = thermalThrottled,
            effectiveMaxConcurrency = effectiveConcurrency,
            pauseReason = pauseReason
        )
    }

    private fun checkNetwork(): Pair<Boolean, Boolean> {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false to false
        val network = cm.activeNetwork ?: return false to false
        val caps = cm.getNetworkCapabilities(network) ?: return false to false
        val hasInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        val isWifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        return hasInternet to isWifi
    }

    private fun checkBattery(): Pair<Int, Boolean> {
        val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        val intent = context.registerReceiver(null, filter) ?: return 100 to true
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val pct = if (level >= 0 && scale > 0) (level * 100) / scale else 100
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        return pct to charging
    }

    private fun checkThermal(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        val pm = context.getSystemService(PowerManager::class.java) ?: return false
        return pm.currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE
    }

    companion object {
        private const val LOW_STORAGE_HOLD_BYTES = 150L * 1024L * 1024L
        private const val LOW_BATTERY_THROTTLE_PERCENT = 15
    }
}
