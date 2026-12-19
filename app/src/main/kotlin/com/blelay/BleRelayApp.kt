package com.blelay

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build

class BleRelayApp : Application() {
    val settings by lazy { Settings(this) }

    companion object {
        lateinit var instance: BleRelayApp
            private set

        const val CHANNEL_SCAN = "ble_scan"
        const val CHANNEL_SIM = "ble_sim"
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        com.blelay.diagnostics.RelayLog.initialize(this)
        com.blelay.diagnostics.RelayState.last.value = com.blelay.diagnostics.SessionHistory(this).restore()
        createNotificationChannels()
    }

    private fun createNotificationChannels() {
        val manager = getSystemService(NotificationManager::class.java)

        val scanChannel = NotificationChannel(
            CHANNEL_SCAN,
            "监听端",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            setSound(null, null)
            enableVibration(false)
            description = "静默等待远程连接，可随时停止监听"
        }

        val simChannel = NotificationChannel(
            CHANNEL_SIM,
            "模拟端",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "显示远程扫描和中继状态，可随时断开"
        }

        manager.createNotificationChannel(scanChannel)
        manager.createNotificationChannel(simChannel)
    }
}
