package com.nethesab.app

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.provider.Settings
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.net.DatagramPacket
import java.net.DatagramSocket

class NetHesaBService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var udpSocket: DatagramSocket? = null
    @Volatile
    private var isRunning = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val prefs = getSharedPreferences("NetHesaBPrefs", Context.MODE_PRIVATE)
        val isAdminServer = prefs.getBoolean("is_admin_server", false)

        startForegroundNotification(isAdminServer)

        if (isAdminServer) {
            LocalServer.start(applicationContext)
        }
        // حتی در حالت مدیریت هم به پورت 8889 گوش می‌دهد تا گزارش خود گوشی هم ارسال شود
        if (!isRunning) {
            isRunning = true
            startUdpListener()
        }
        return START_STICKY
    }

    private fun startForegroundNotification(isAdminServer: Boolean) {
        val channelId = "nethesab_sync_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "Net HesaB Service",
                NotificationManager.IMPORTANCE_MIN
            )
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
        val text = if (isAdminServer) "سرور مدیریت Net HesaB فعال است" else "همگام‌سازی خودکار حجم فعال است"
        val notification: Notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("Net HesaB")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setOngoing(true)
            .build()
        startForeground(101, notification)
    }

    @SuppressLint("HardwareIds")
    private fun startUdpListener() {
        serviceScope.launch {
            try {
                udpSocket = DatagramSocket(8889).apply { reuseAddress = true }
                val buf = ByteArray(512)
                while (isRunning) {
                    val packet = DatagramPacket(buf, buf.size)
                    udpSocket?.receive(packet)
                    val msg = String(packet.data, 0, packet.length).trim()
                    if (msg == "NET_HESAB_PULL") {
                        val serverIp = packet.address.hostAddress ?: continue
                        sendImmediateReport(serverIp)
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    @SuppressLint("HardwareIds")
    private suspend fun sendImmediateReport(serverIp: String) {
        val prefs = getSharedPreferences("NetHesaBPrefs", Context.MODE_PRIVATE)
        val isAuth = prefs.getBoolean("is_authenticated", false)
        val pin = prefs.getString("pin", "") ?: ""
        if (!isAuth || pin.isEmpty()) return

        if (serverIp != "127.0.0.1") {
            prefs.edit().putString("server_ip", serverIp).apply()
        }

        val deviceId = Settings.Secure.getString(contentResolver, Settings.Secure.ANDROID_ID) ?: "unknown"
        val apps = UsageTracker.getMonthlyWifiUsage(this)
        if (apps.isNotEmpty()) {
            val res = ApiClient.reportUsage(serverIp, deviceId, pin, apps)
            if (res.success) {
                prefs.edit()
                    .putFloat("limit_mb", res.limitMb.toFloat())
                    .putBoolean("is_blocked", res.blocked)
                    .apply()
            }
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val restartIntent = Intent(applicationContext, NetHesaBService::class.java)
        val pendingIntent = PendingIntent.getService(
            applicationContext,
            1,
            restartIntent,
            PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE
        )
        val alarmManager = getSystemService(Context.ALARM_SERVICE) as AlarmManager
        alarmManager.set(
            AlarmManager.ELAPSED_REALTIME,
            SystemClock.elapsedRealtime() + 1000,
            pendingIntent
        )
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        isRunning = false
        udpSocket?.close()
        LocalServer.stop()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}