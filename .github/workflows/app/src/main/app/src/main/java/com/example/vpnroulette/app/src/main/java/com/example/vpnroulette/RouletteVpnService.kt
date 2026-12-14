package com.example.vpnroulette

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationCompat

class RouletteVpnService : VpnService() {

    private var vpnInterface: ParcelFileDescriptor? = null
    private var activeServerLabel: String = "Server"

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopTunnel()
                return START_NOT_STICKY
            }
            ACTION_START, null -> {
                val label = intent?.getStringExtra(EXTRA_SERVER_LABEL) ?: "Selected Node"
                val uri = intent?.getStringExtra(EXTRA_SERVER_URI) ?: ""
                startTunnel(label, uri)
                return START_STICKY
            }
        }
        return START_NOT_STICKY
    }

    private fun startTunnel(label: String, uri: String) {
        activeServerLabel = label
        createNotificationChannelIfNeeded()
        val notification = buildNotification("Подключено: $label")
        startForeground(NOTIFICATION_ID, notification)

        // Закрываем старый интерфейс, если был открыт
        closeInterfaceOnly()

        // Базовый системный TUN-интерфейс Android VpnService.
        // Для реального проксирования трафика по vless/vmess/trojan сюда подключается
        // нативное ядро (например, libsingbox / libxray .aar) и передаётся fd (vpnInterface.fd).
        val builder = Builder()
            .setSession("VPN Roulette")
            .addAddress("10.66.0.2", 32)
            .addRoute("0.0.0.0", 0)
            .addDnsServer("1.1.1.1")
            .setMtu(1400)

        try {
            builder.addDisallowedApplication(packageName)
        } catch (_: Exception) {
        }

        vpnInterface = builder.establish()
        if (vpnInterface == null && uri.isBlank()) {
            stopTunnel()
        }
    }

    private fun closeInterfaceOnly() {
        try {
            vpnInterface?.close()
        } catch (_: Exception) {
        } finally {
            vpnInterface = null
        }
    }

    private fun stopTunnel() {
        closeInterfaceOnly()
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (_: Exception) {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        stopSelf()
    }

    private fun buildNotification(text: String): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("VPN Roulette")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
            .setOngoing(true)
            .build()
    }

    private fun createNotificationChannelIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "VPN Roulette Service",
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }
    }

    override fun onRevoke() {
        stopTunnel()
        super.onRevoke()
    }

    override fun onDestroy() {
        closeInterfaceOnly()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.example.vpnroulette.action.START"
        const val ACTION_STOP = "com.example.vpnroulette.action.STOP"
        const val EXTRA_SERVER_LABEL = "extra_server_label"
        const val EXTRA_SERVER_URI = "extra_server_uri"
        private const val CHANNEL_ID = "vpn_roulette_channel"
        private const val NOTIFICATION_ID = 1042
    }
}
