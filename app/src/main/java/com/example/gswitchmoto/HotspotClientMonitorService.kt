package com.example.gswitchmoto

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import androidx.core.app.NotificationCompat
import rikka.shizuku.Shizuku
import java.util.concurrent.Executors

class HotspotClientMonitorService : Service() {
    private val worker = Executors.newSingleThreadExecutor()
    @Volatile private var running = false
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(83, notification("Ожидаю выбранное устройство в хотспоте", true))
        if (running) return START_STICKY
        running = true
        if (!Shizuku.pingBinder() || Shizuku.checkSelfPermission() != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            stopSelf(); return START_NOT_STICKY
        }
        val args = Shizuku.UserServiceArgs(ComponentName(packageName, PrivilegedUserService::class.java.name))
            .daemon(false).processNameSuffix("gswitch_actions").tag("gswitch-privileged-actions").version(15)
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                val api = IPrivilegedActions.Stub.asInterface(binder)
                worker.execute {
                    var wasPresent = false
                    while (running) {
                        val prefs = getSharedPreferences("automation", MODE_PRIVATE)
                        if (!prefs.getBoolean("hotspot_clients_auto", false)) break
                        val selected = prefs.getString("hotspot_selected", "").orEmpty()
                        val clients = try { api.getTetheredClients().toSet() } catch (_: Exception) { emptySet() }
                        if (selected.isNotBlank()) {
                            val present = clients.contains(selected)
                            if (present && !wasPresent) {
                                api.setLocationEnabled(true)
                                api.launchCoordinateApp()
                                getSystemService(NotificationManager::class.java).notify(84, notification("Выбранное устройство подключилось — режим запущен", false))
                            } else if (!present && wasPresent) {
                                api.stopCoordinateApp()
                                api.setHotspotEnabled(false)
                                api.setLocationEnabled(false)
                                getSystemService(NotificationManager::class.java).notify(84, notification("Устройство отключилось — режим остановлен", false))
                            }
                            wasPresent = present
                        }
                        try { Thread.sleep(2500) } catch (_: InterruptedException) { break }
                    }
                    stopSelf()
                }
            }
            override fun onServiceDisconnected(name: ComponentName?) { stopSelf() }
        }
        try { Shizuku.bindUserService(args, conn) } catch (_: Exception) { stopSelf() }
        return START_STICKY
    }

    private fun notification(text: String, ongoing: Boolean): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("hotspot_clients", "Клиенты хотспота", NotificationManager.IMPORTANCE_LOW))
        return NotificationCompat.Builder(this, "hotspot_clients").setSmallIcon(android.R.drawable.stat_sys_data_bluetooth).setContentTitle("GSwitch Moto").setContentText(text).setOngoing(ongoing).setAutoCancel(!ongoing).apply { if (!ongoing) setTimeoutAfter(7000) }.build()
    }
    override fun onDestroy() { running = false; worker.shutdownNow(); getSystemService(NotificationManager::class.java).cancel(83); getSystemService(NotificationManager::class.java).cancel(84); super.onDestroy() }
}
