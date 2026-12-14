package com.servet.mcbot

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager

class BotService : Service() {
    companion object {
        const val ACTION_START = "com.servet.mcbot.START"
        const val ACTION_STOP = "com.servet.mcbot.STOP"
        @Volatile var client: BotClient? = null
    }

    private var wake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            shutdown()
            return START_NOT_STICKY
        }
        startFg()
        if (client != null) return START_NOT_STICKY

        val sp = getSharedPreferences("bot", MODE_PRIVATE)
        val cfg = BotConfig(
            host = sp.getString("host", "") ?: "",
            port = (sp.getString("port", "25565") ?: "25565").toIntOrNull() ?: 25565,
            name = sp.getString("name", "SBot") ?: "SBot",
            password = sp.getString("pass", "") ?: ""
        )
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mcbot:wl").apply { acquire(12 * 60 * 60 * 1000L) }

        val c = BotClient(cfg, Knowledge.get(this), sp)
        client = c
        c.start()
        return START_NOT_STICKY
    }

    private fun startFg() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("bot", "Minecraft Bot", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val n = Notification.Builder(this, "bot")
            .setContentTitle("Minecraft botu çalışıyor")
            .setContentText("Paneli açmak için dokun")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentIntent(open)
            .build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(1, n)
    }

    private fun shutdown() {
        client?.stop()
        client = null
        try { wake?.release() } catch (e: Throwable) { }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        client?.stop()
        client = null
        try { wake?.release() } catch (e: Throwable) { }
        super.onDestroy()
    }
}
