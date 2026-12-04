package com.nethesab.app

import android.app.AppOpsManager
import android.app.usage.NetworkStats
import android.app.usage.NetworkStatsManager
import android.content.Context
import android.net.NetworkCapabilities
import android.os.Process
import java.util.Calendar

data class AppUsageItem(val name: String, val bytes: Long)

object UsageTracker {

    fun hasUsagePermission(context: Context): Boolean {
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = appOps.unsafeCheckOpNoThrow(
            AppOpsManager.OPSTR_GET_USAGE_STATS,
            Process.myUid(),
            context.packageName
        )
        return mode == AppOpsManager.MODE_ALLOWED
    }

    fun getMonthlyWifiUsage(context: Context): List<AppUsageItem> {
        if (!hasUsagePermission(context)) return emptyList()

        val networkStatsManager =
            context.getSystemService(Context.NETWORK_STATS_SERVICE) as NetworkStatsManager
        val pm = context.packageManager

        val cal = Calendar.getInstance().apply {
            set(Calendar.DAY_OF_MONTH, 1)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val startTime = cal.timeInMillis
        val endTime = System.currentTimeMillis()

        val usageMap = mutableMapOf<String, Long>()

        try {
            val stats = networkStatsManager.querySummary(
                NetworkCapabilities.TRANSPORT_WIFI,
                null,
                startTime,
                endTime
            )
            val bucket = NetworkStats.Bucket()
            while (stats.hasNextBucket()) {
                stats.getNextBucket(bucket)
                val total = bucket.rxBytes + bucket.txBytes
                if (total <= 0) continue

                val uid = bucket.uid
                val packages = pm.getPackagesForUid(uid)

                // حذف ترافیک داخلی خود برنامه Net HesaB از آمار مصرف
                if (packages != null && packages.contains(context.packageName)) continue

                val appLabel = try {
                    if (!packages.isNullOrEmpty()) {
                        val appInfo = pm.getApplicationInfo(packages[0], 0)
                        pm.getApplicationLabel(appInfo).toString()
                    } else {
                        "سیستم و سرویس‌ها"
                    }
                } catch (e: Exception) {
                    "سایر برنامه‌ها"
                }

                usageMap[appLabel] = (usageMap[appLabel] ?: 0L) + total
            }
            stats.close()
        } catch (e: Exception) {
            e.printStackTrace()
        }

        return usageMap.map { AppUsageItem(it.key, it.value) }
            .sortedByDescending { it.bytes }
    }
}