package com.example.gswitchmoto

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import rikka.shizuku.Shizuku
import java.util.concurrent.Executors

class BluetoothAutomationService : Service() {
    private val worker = Executors.newSingleThreadExecutor()
    private var bound = false
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val enable = intent?.getBooleanExtra("enable", false) ?: false
        val label = if (enable) "Подключение к выбранному Bluetooth" else "Bluetooth отключён"
        startForeground(81, notification(label, true))
        if (!Shizuku.pingBinder() || Shizuku.checkSelfPermission() != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            finish("Нет доступа Shizuku — открой GSwitch Moto и выдай разрешение")
            return START_NOT_STICKY
        }
        val args = Shizuku.UserServiceArgs(ComponentName(packageName, PrivilegedUserService::class.java.name))
            .daemon(false).processNameSuffix("gswitch_actions").tag("gswitch-privileged-actions").version(15)
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                val api = IPrivilegedActions.Stub.asInterface(binder)
                worker.execute {
                    val prefs = getSharedPreferences("automation", MODE_PRIVATE)
                    val manageWifi = prefs.getBoolean("restore_wifi", false)
                    var wifiResult = ""
                    if (manageWifi && enable) { val wasEnabled = api.getWifiEnabled(); prefs.edit().putBoolean("wifi_was_enabled", wasEnabled).apply(); if (wasEnabled) wifiResult = if (api.setWifiEnabled(false)) "; Wi-Fi выключен" else "; Wi-Fi не выключился" }
                    val result = if (enable) {
                        val loc = api.setLocationEnabled(true)
                        val hotspot = api.setHotspotEnabled(true)
                        val gnss = hotspot == "Hotspot started" && api.launchCoordinateApp()
                        if (loc && hotspot == "Hotspot started" && gnss) "Режим поездки запущен: точка доступа, геолокация и трансляция координат включены" else "Ошибка запуска: $hotspot; геолокация ${if (loc) "включена" else "не включена"}; GNSS Share ${if (gnss) "запущен" else "не запущен"}"
                    } else {
                        val gnss = api.stopCoordinateApp()
                        val hotspot = api.setHotspotEnabled(false)
                        val loc = api.setLocationEnabled(false)
                        val restoreWifi = manageWifi && prefs.getBoolean("wifi_was_enabled", false)
                        if (restoreWifi) wifiResult = if (api.setWifiEnabled(true)) "; Wi-Fi восстановлен" else "; Wi-Fi не восстановился"
                        prefs.edit().remove("wifi_was_enabled").apply()
                        "Режим поездки остановлен: точка доступа выключена; геолокация ${if (loc) "выключена" else "не переключилась"}; GNSS Share ${if (gnss) "остановлен" else "не подтвердил остановку"}"
                    }
                    finish(result + wifiResult)
                }
            }
            override fun onServiceDisconnected(name: ComponentName?) { finish("Shizuku отключён") }
        }
        try { Shizuku.bindUserService(args, connection); bound = true } catch (e: Exception) { Log.e("GSwitchBT", "bind failed", e); finish("Не удалось подключить Shizuku") }
        return START_NOT_STICKY
    }

    private fun notification(text: String, ongoing: Boolean): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("gswitch_auto", "Автоматизация Bluetooth", NotificationManager.IMPORTANCE_LOW))
        return NotificationCompat.Builder(this, "gswitch_auto").setSmallIcon(android.R.drawable.stat_sys_data_bluetooth).setContentTitle("GSwitch Moto").setContentText(text).setOngoing(ongoing).setAutoCancel(!ongoing).apply { if (!ongoing) setTimeoutAfter(7000) }.build()
    }
    private fun finish(text: String) {
        if (text.startsWith("Режим поездки запущен:")) {
            val rideIntent = Intent(this, RideSessionNotificationService::class.java)
                .putExtra(RideSessionNotificationService.EXTRA_TEXT, "Запущено по Bluetooth · нажми, чтобы остановить")
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) startForegroundService(rideIntent) else startService(rideIntent)
        } else if (text.startsWith("Режим поездки остановлен:")) {
            stopService(Intent(this, RideSessionNotificationService::class.java))
        }
        getSystemService(NotificationManager::class.java).notify(82, notification(text, false))
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }
    override fun onDestroy() { worker.shutdownNow(); super.onDestroy() }
}
