package com.example.gswitchmoto

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import java.util.concurrent.Executors

class BluetoothAutomationService : Service() {
    private val worker = Executors.newSingleThreadExecutor()
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val enable = intent?.getBooleanExtra("enable", false) ?: false
        val label = if (enable) "Подключение к выбранному Bluetooth" else "Bluetooth отключён"
        startForeground(81, notification(label, true))
        worker.execute {
            val adb = LocalAdbManager.get(this)
            if (runCatching { adb.connectToLocalAdb() }.getOrDefault(false)) {
                runAutomation(LocalAdbActions(adb), enable)
            } else {
                finish("Нет встроенной ADB-связи. Сопряги GSwitch Moto через «Беспроводную отладку».")
            }
        }
        return START_NOT_STICKY
    }

    private fun runAutomation(api: IPrivilegedActions, enable: Boolean) {
        val prefs = getSharedPreferences("automation", MODE_PRIVATE)
        val manageWifi = prefs.getBoolean("restore_wifi", false)
        var wifiResult = ""
        if (manageWifi && enable) {
            val wasEnabled = api.getWifiEnabled()
            prefs.edit().putBoolean("wifi_was_enabled", wasEnabled).apply()
            if (wasEnabled) wifiResult = if (api.setWifiEnabled(false)) "; Wi-Fi выключен" else "; Wi-Fi не выключился"
        }
        val result = if (enable) {
            val loc = api.setLocationEnabled(true)
            val hotspot = api.setHotspotEnabled(true)
            val gnss = hotspot == "Hotspot started" && api.launchCoordinateApp()
            if (loc && hotspot == "Hotspot started" && gnss) "Режим поездки запущен: точка доступа, геолокация и трансляция координат включены" else "Ошибка запуска: $hotspot; геолокация ${if (loc) "включена" else "не включена"}; GNSS Share ${if (gnss) "запущен" else "не запущен"}"
        } else {
            val gnss = api.stopCoordinateApp()
            api.setHotspotEnabled(false)
            val loc = api.setLocationEnabled(false)
            val restoreWifi = manageWifi && prefs.getBoolean("wifi_was_enabled", false)
            if (restoreWifi) wifiResult = if (api.setWifiEnabled(true)) "; Wi-Fi восстановлен" else "; Wi-Fi не восстановился"
            prefs.edit().remove("wifi_was_enabled").apply()
            "Режим поездки остановлен: точка доступа выключена; геолокация ${if (loc) "выключена" else "не переключилась"}; GNSS Share ${if (gnss) "остановлен" else "не подтвердил остановку"}"
        }
        finish(result + wifiResult)
    }

    private fun notification(text: String, ongoing: Boolean): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("gswitch_auto", "Автоматизация Bluetooth", NotificationManager.IMPORTANCE_LOW))
        return NotificationCompat.Builder(this, "gswitch_auto").setSmallIcon(android.R.drawable.stat_sys_data_bluetooth).setContentTitle("GSwitch Moto").setContentText(text).setOngoing(ongoing).setAutoCancel(!ongoing).apply { if (!ongoing) setTimeoutAfter(7000) }.build()
    }
    private fun finish(text: String) {
        if (text.startsWith("Режим поездки запущен:")) {
            getSharedPreferences(RideModeTileService.PREFS, MODE_PRIVATE).edit()
                .putBoolean(RideModeTileService.KEY_ACTIVE, true).apply()
            RideModeTileService.refresh(this)
            val rideIntent = Intent(this, RideSessionNotificationService::class.java)
                .putExtra(RideSessionNotificationService.EXTRA_TEXT, "Запущено по Bluetooth · нажми, чтобы остановить")
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) startForegroundService(rideIntent) else startService(rideIntent)
        } else if (text.startsWith("Режим поездки остановлен:")) {
            getSharedPreferences(RideModeTileService.PREFS, MODE_PRIVATE).edit()
                .putBoolean(RideModeTileService.KEY_ACTIVE, false).apply()
            RideModeTileService.refresh(this)
            stopService(Intent(this, RideSessionNotificationService::class.java))
        }
        getSystemService(NotificationManager::class.java).notify(82, notification(text, false))
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }
    override fun onDestroy() { worker.shutdownNow(); super.onDestroy() }
}
