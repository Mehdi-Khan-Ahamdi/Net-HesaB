package com.nethesab.app

import android.annotation.SuppressLint
import android.content.Context
import android.provider.Settings
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters

class SyncWorker(appContext: Context, workerParams: WorkerParameters) :
    CoroutineWorker(appContext, workerParams) {

    @SuppressLint("HardwareIds")
    override suspend fun doWork(): Result {
        val prefs = applicationContext.getSharedPreferences("NetHesaBPrefs", Context.MODE_PRIVATE)
        val pin = prefs.getString("pin", "") ?: ""
        val remember = prefs.getBoolean("remember", false)

        if (!remember || pin.isEmpty()) return Result.success()

        val discoveredIp = ApiClient.discoverServerIp()
        val serverIp = discoveredIp ?: prefs.getString("server_ip", "") ?: ""
        if (serverIp.isEmpty()) return Result.success()

        if (discoveredIp != null) {
            prefs.edit().putString("server_ip", discoveredIp).apply()
        }

        val deviceId = Settings.Secure.getString(
            applicationContext.contentResolver,
            Settings.Secure.ANDROID_ID
        ) ?: "unknown_device"

        val apps = UsageTracker.getMonthlyWifiUsage(applicationContext)
        if (apps.isNotEmpty()) {
            val res = ApiClient.reportUsage(serverIp, deviceId, pin, apps)
            if (res.success) {
                prefs.edit()
                    .putFloat("limit_mb", res.limitMb.toFloat())
                    .putBoolean("is_blocked", res.blocked)
                    .apply()
            }
        }
        return Result.success()
    }
}