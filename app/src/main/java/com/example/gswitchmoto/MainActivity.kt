package com.example.gswitchmoto

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.android.material.switchmaterial.SwitchMaterial
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuRemoteProcess
import java.io.BufferedReader
import java.io.InputStreamReader
import java.lang.reflect.Method

class MainActivity : AppCompatActivity() {

    private lateinit var btnStart: Button
    private lateinit var btnStop: Button
    private lateinit var tvStatus: TextView
    private lateinit var switchTheme: SwitchMaterial

    // Элементы заглушки
    private lateinit var overlayContainer: FrameLayout
    private lateinit var overlayTitle: TextView
    private lateinit var overlaySubtitle: TextView

    private var shizukuAvailable = false
    private val SHIZUKU_REQUEST_CODE = 123
    private val PERMISSION_REQUEST_CODE = 100
    private val ACCESSIBILITY_REQUEST_CODE = 101

    private lateinit var wifiManager: WifiManager
    private var newProcessMethod: Method? = null

    private val handler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        btnStart = findViewById(R.id.btn_start)
        btnStop = findViewById(R.id.btn_stop)
        tvStatus = findViewById(R.id.tv_status)
        switchTheme = findViewById(R.id.switch_theme)

        // Инициализация элементов заглушки
        overlayContainer = findViewById(R.id.overlay_container)
        overlayTitle = findViewById(R.id.overlay_title)
        overlaySubtitle = findViewById(R.id.overlay_subtitle)

        wifiManager = applicationContext.getSystemService(WifiManager::class.java)

        val currentNightMode = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        switchTheme.isChecked = currentNightMode == Configuration.UI_MODE_NIGHT_YES

        initReflection()
        requestAllPermissions()
        checkShizukuPermission()
        checkAccessibilityService()
        startHotspotService()

        btnStart.setOnClickListener {
            if (shizukuAvailable) {
                showOverlay("Включение режима", "Выключаем Wi-Fi, включаем GPS и точку доступа...")
                enableMode()
            } else {
                Toast.makeText(this, "❌ Shizuku не доступен", Toast.LENGTH_SHORT).show()
            }
        }

        btnStop.setOnClickListener {
            if (shizukuAvailable) {
                showOverlay("Выключение режима", "Включаем Wi-Fi, выключаем GPS и точку доступа...")
                disableMode()
            } else {
                Toast.makeText(this, "❌ Shizuku не доступен", Toast.LENGTH_SHORT).show()
            }
        }

        switchTheme.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked) {
                AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)
                Toast.makeText(this, "🌙 Тёмная тема", Toast.LENGTH_SHORT).show()
            } else {
                AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO)
                Toast.makeText(this, "☀️ Светлая тема", Toast.LENGTH_SHORT).show()
            }
        }
    }

    // ==================== Управление заглушкой ====================

    private fun showOverlay(title: String, subtitle: String) {
        overlayTitle.text = title
        overlaySubtitle.text = subtitle
        overlayContainer.visibility = View.VISIBLE
        overlayContainer.bringToFront()
    }

    private fun hideOverlay() {
        overlayContainer.visibility = View.GONE
    }

    // ==================== Shizuku ====================

    private fun initReflection() {
        try {
            val clazz = Class.forName("rikka.shizuku.Shizuku")
            newProcessMethod = clazz.getDeclaredMethod(
                "newProcess",
                Array<String>::class.java,
                Array<String>::class.java,
                String::class.java
            )
            newProcessMethod?.isAccessible = true
            Log.d("GSwitchMoto", "✅ Shizuku.newProcess найден")
        } catch (e: Exception) {
            Log.e("GSwitchMoto", "❌ Ошибка Shizuku.newProcess", e)
        }
    }

    private fun runShellCommand(command: String): Boolean {
        val method = newProcessMethod ?: return false
        return try {
            Log.d("GSwitchMoto", "▶️ $command")
            val args = if (command.contains(" ")) {
                command.split(" ").toTypedArray()
            } else {
                arrayOf(command)
            }
            val process = method.invoke(null, args, null, null) as ShizukuRemoteProcess
            val exitCode = process.waitFor()
            process.destroy()
            Log.d("GSwitchMoto", "✅ Код: $exitCode")
            exitCode == 0
        } catch (e: Exception) {
            Log.e("GSwitchMoto", "❌ Ошибка: $command", e)
            false
        }
    }

    private fun checkShizukuPermission() {
        try {
            if (Shizuku.pingBinder()) {
                if (Shizuku.isPreV11() || Shizuku.getVersion() < 11) {
                    tvStatus.text = "Shizuku: ❌ Обновите"
                    return
                }
                val shizukuUid = Shizuku.getUid()
                val myUid = android.os.Process.myUid()
                if (shizukuUid != myUid && shizukuUid != 2000) {
                    tvStatus.text = "Shizuku: ❌ Запустите через ADB"
                    return
                }
                if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                    shizukuAvailable = true
                    tvStatus.text = "Shizuku: ✅ Готов"
                    Toast.makeText(this, "Shizuku готов", Toast.LENGTH_SHORT).show()
                } else {
                    tvStatus.text = "Shizuku: ⏳ Запрос..."
                    Shizuku.requestPermission(SHIZUKU_REQUEST_CODE)
                }
            } else {
                tvStatus.text = "Shizuku: ❌ Не запущен"
            }
        } catch (e: Exception) {
            tvStatus.text = "Shizuku: ⚠️ Ошибка"
            Log.e("Shizuku", "Ошибка", e)
        }
    }

    // ==================== Accessibility Service ====================

    private fun checkAccessibilityService() {
        val service = HotspotAccessibilityService.instance
        if (service != null && service.isAccessibilityServiceEnabled()) {
            tvStatus.text = "Accessibility: ✅ Активен"
            Log.d("GSwitchMoto", "✅ Accessibility Service активен")
        } else {
            tvStatus.text = "Accessibility: ❌ Не активен"
            Log.d("GSwitchMoto", "❌ Accessibility Service не активен")
        }
    }

    private fun requestAccessibilityService() {
        try {
            val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            startActivityForResult(intent, ACCESSIBILITY_REQUEST_CODE)
            Toast.makeText(
                this,
                "Включите 'GSwitchMoto' в разделе 'Специальные возможности'",
                Toast.LENGTH_LONG
            ).show()
        } catch (e: Exception) {
            Log.e("GSwitchMoto", "Ошибка открытия настроек", e)
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == ACCESSIBILITY_REQUEST_CODE) {
            checkAccessibilityService()
        }
    }

    private fun startHotspotService() {
        try {
            val intent = Intent(this, HotspotService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
            tvStatus.text = "Service: ✅ Запущен"
        } catch (e: Exception) {
            Log.e("GSwitchMoto", "❌ Ошибка запуска сервиса", e)
            tvStatus.text = "Service: ❌ Ошибка"
        }
    }

    // ==================== Разрешения ====================

    private fun requestAllPermissions() {
        val permissions = mutableListOf<String>()

        permissions.add(Manifest.permission.CHANGE_WIFI_STATE)
        permissions.add(Manifest.permission.ACCESS_WIFI_STATE)
        permissions.add(Manifest.permission.ACCESS_FINE_LOCATION)
        permissions.add(Manifest.permission.ACCESS_COARSE_LOCATION)
        permissions.add(Manifest.permission.ACCESS_NETWORK_STATE)
        permissions.add(Manifest.permission.POST_NOTIFICATIONS)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            permissions.add("android.permission.WIFI_MANAGE")
            permissions.add(Manifest.permission.NEARBY_WIFI_DEVICES)
        }

        val pendingPermissions = permissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (pendingPermissions.isNotEmpty()) {
            ActivityCompat.requestPermissions(
                this,
                pendingPermissions.toTypedArray(),
                PERMISSION_REQUEST_CODE
            )
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.System.canWrite(this)) {
            val intent = Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS)
            intent.data = android.net.Uri.parse("package:$packageName")
            startActivity(intent)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        when (requestCode) {
            PERMISSION_REQUEST_CODE -> {
                for ((index, permission) in permissions.withIndex()) {
                    if (grantResults.getOrNull(index) == PackageManager.PERMISSION_GRANTED) {
                        Log.d("GSwitchMoto", "✅ $permission")
                    } else {
                        Log.w("GSwitchMoto", "❌ $permission")
                    }
                }
            }
            SHIZUKU_REQUEST_CODE -> {
                if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                    shizukuAvailable = true
                    tvStatus.text = "Shizuku: ✅ Готов"
                    Toast.makeText(this, "Shizuku OK", Toast.LENGTH_SHORT).show()
                } else {
                    tvStatus.text = "Shizuku: ❌ Отклонено"
                }
            }
        }
    }

    // ==================== Управление через Accessibility ====================

    private fun toggleHotspotViaAccessibility(enable: Boolean): Boolean {
        val service = HotspotAccessibilityService.instance
        if (service == null || !service.isAccessibilityServiceEnabled()) {
            Log.e("GSwitchMoto", "❌ Accessibility Service не доступен")
            Toast.makeText(this, "Включите Accessibility Service", Toast.LENGTH_LONG).show()
            requestAccessibilityService()
            return false
        }

        try {
            val action = if (enable) "enable" else "disable"
            service.performHotspotAction(action)
            Log.d("GSwitchMoto", "📡 Запрошено ${if (enable) "включение" else "выключение"} через Accessibility")

            // Даём время на выполнение (3-5 секунд)
            Thread.sleep(5000)
            return true
        } catch (e: Exception) {
            Log.e("GSwitchMoto", "❌ Ошибка через Accessibility", e)
            return false
        }
    }

    // ==================== Управление точкой доступа ====================

    private fun toggleHotspot(enable: Boolean): Boolean {
        try {
            Log.d("GSwitchMoto", "🔄 Управление точкой доступа, enable=$enable")

            // Метод 1: Через Accessibility (самый надёжный)
            if (toggleHotspotViaAccessibility(enable)) {
                Log.d("GSwitchMoto", "✅ Accessibility сработал")
                return true
            }

            // Метод 2: service call (из логов)
            if (enable) {
                val commands = listOf(
                    "service call wifi 47 i32 0 s16 \"GSwitchMoto\"",
                    "service call wifi 48 i32 0 s16 \"GSwitchMoto\"",
                    "settings put global wifi_ap_mode 1",
                    "svc wifi-hotspot enable"
                )
                for (cmd in commands) {
                    if (runShellCommand(cmd)) {
                        Log.d("GSwitchMoto", "✅ Включено через: $cmd")
                        Thread.sleep(1000)
                        return true
                    }
                }
            } else {
                val commands = listOf(
                    "service call wifi 46",
                    "service call wifi 74",
                    "settings put global wifi_ap_mode 0",
                    "svc wifi-hotspot disable"
                )
                for (cmd in commands) {
                    if (runShellCommand(cmd)) {
                        Log.d("GSwitchMoto", "✅ Выключено через: $cmd")
                        Thread.sleep(500)
                        return true
                    }
                }
            }

            Log.e("GSwitchMoto", "❌ Не удалось ${if (enable) "включить" else "выключить"} точку доступа")
            return false
        } catch (e: Exception) {
            Log.e("GSwitchMoto", "Ошибка toggleHotspot", e)
            return false
        }
    }

    // ==================== Основные режимы ====================

    private fun enableMode() {
        // Выполняем в фоновом потоке
        Thread {
            try {
                var success = true
                var statusMessage = ""

                // 1. Выключаем Wi-Fi
                val wifiDisabled = runShellCommand("svc wifi disable")
                if (!wifiDisabled) {
                    success = false
                    statusMessage += "❌ Wi-Fi, "
                    Log.e("GSwitchMoto", "❌ Не удалось выключить Wi-Fi")
                }

                // 2. Включаем GPS
                val gpsEnabled = runShellCommand("settings put secure location_mode 3")
                if (!gpsEnabled) {
                    success = false
                    statusMessage += "❌ GPS, "
                    Log.e("GSwitchMoto", "❌ Не удалось включить GPS")
                }

                // 3. Включаем точку доступа
                val hotspotEnabled = toggleHotspot(true)
                if (!hotspotEnabled) {
                    success = false
                    statusMessage += "❌ Точка доступа"
                    Log.e("GSwitchMoto", "❌ Не удалось включить точку доступа")
                }

                // Обновляем UI в основном потоке
                handler.post {
                    hideOverlay()
                    if (success) {
                        tvStatus.text = "Статус: ✅ Активен"
                        Toast.makeText(this, "✅ Режим включен", Toast.LENGTH_SHORT).show()
                    } else {
                        tvStatus.text = "Статус: ⚠️ Частично"
                        Toast.makeText(this, "⚠️ $statusMessage", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Exception) {
                Log.e("GSwitchMoto", "Ошибка включения", e)
                handler.post {
                    hideOverlay()
                    Toast.makeText(this, "Ошибка: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun disableMode() {
        Thread {
            try {
                var success = true
                var statusMessage = ""

                // 1. Включаем Wi-Fi
                val wifiEnabled = runShellCommand("svc wifi enable")
                if (!wifiEnabled) {
                    success = false
                    statusMessage += "❌ Wi-Fi, "
                    Log.e("GSwitchMoto", "❌ Не удалось включить Wi-Fi")
                }

                // 2. Выключаем GPS
                val gpsDisabled = runShellCommand("settings put secure location_mode 0")
                if (!gpsDisabled) {
                    success = false
                    statusMessage += "❌ GPS, "
                    Log.e("GSwitchMoto", "❌ Не удалось выключить GPS")
                }

                // 3. Выключаем точку доступа
                val hotspotDisabled = toggleHotspot(false)
                if (!hotspotDisabled) {
                    success = false
                    statusMessage += "❌ Точка доступа"
                    Log.e("GSwitchMoto", "❌ Не удалось выключить точку доступа")
                }

                handler.post {
                    hideOverlay()
                    if (success) {
                        tvStatus.text = "Статус: ✅ Деактивирован"
                        Toast.makeText(this, "✅ Режим выключен", Toast.LENGTH_SHORT).show()
                    } else {
                        tvStatus.text = "Статус: ⚠️ Частично"
                        Toast.makeText(this, "⚠️ $statusMessage", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Exception) {
                Log.e("GSwitchMoto", "Ошибка выключения", e)
                handler.post {
                    hideOverlay()
                    Toast.makeText(this, "Ошибка: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }
}