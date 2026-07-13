package com.example.gswitchmoto

import android.Manifest
import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.content.res.Configuration
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.FrameLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.google.android.material.progressindicator.CircularProgressIndicator
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuRemoteProcess
import java.io.BufferedReader
import java.io.InputStreamReader
import java.lang.reflect.Method

class MainActivity : AppCompatActivity() {

    private lateinit var btnStart: Button
    private lateinit var btnStop: Button
    private lateinit var btnStartShizukuWifi: Button
    private lateinit var tvStatus: TextView
    private lateinit var tvThemeIcon: TextView
    private lateinit var spinnerBluetoothDevices: Spinner
    private lateinit var spinnerApps: Spinner

    // Элементы заглушки внутри приложения
    private lateinit var overlayContainer: FrameLayout
    private lateinit var overlayTitle: TextView
    private lateinit var overlaySubtitle: TextView

    private var shizukuAvailable = false
    private val SHIZUKU_REQUEST_CODE = 123
    private val PERMISSION_REQUEST_CODE = 100
    private val ACCESSIBILITY_REQUEST_CODE = 101
    private val OVERLAY_PERMISSION_REQUEST = 105

    private lateinit var wifiManager: WifiManager
    private var newProcessMethod: Method? = null

    private val handler = Handler(Looper.getMainLooper())
    private val backgroundHandler = Handler(Looper.getMainLooper())

    // Список приложений для Spinner
    private lateinit var appList: MutableList<AppInfo>
    private var selectedApp: AppInfo? = null

    // Список Bluetooth устройств
    private lateinit var bluetoothDeviceList: MutableList<BluetoothDeviceInfo>
    private var selectedBluetoothDevice: BluetoothDeviceInfo? = null

    // SharedPreferences
    private val PREFS_NAME = "GSwitchMotoPrefs"
    private val THEME_PREFS_NAME = "GSwitchMotoThemePrefs"
    private val KEY_SELECTED_APP = "selected_app_package"
    private val KEY_SELECTED_APP_LABEL = "selected_app_label"
    private val KEY_SELECTED_BLUETOOTH_ADDRESS = "selected_bluetooth_address"
    private val KEY_SELECTED_BLUETOOTH_NAME = "selected_bluetooth_name"
    private val KEY_THEME_DARK = "is_dark_theme"

    // Bluetooth
    private var bluetoothAdapter: BluetoothAdapter? = null

    // Для управления запуском и сворачиванием приложения
    private var appLaunchRunnable: Runnable? = null
    private var appMinimizeRunnable: Runnable? = null
    private var appMinimizeSelfRunnable: Runnable? = null
    private var isDarkTheme = false
    private var isAppMinimized = false

    // Для глобальной заглушки
    private var overlayView: FrameLayout? = null
    private var windowManager: WindowManager? = null

    // BroadcastReceiver для Bluetooth
    private val bluetoothReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val action = intent.action

            when (action) {
                BluetoothDevice.ACTION_ACL_CONNECTED -> {
                    val device = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                    }
                    device?.let {
                        if (selectedBluetoothDevice?.address == it.address) {
                            Log.d("GSwitchMoto", "🔵 Выбранное устройство подключено: ${it.name}")
                            if (shizukuAvailable) {
                                showGlobalOverlay("Включение режима", "Bluetooth подключен, включаем GPS и точку доступа...")
                                enableMode()
                            }
                        }
                    }
                }

                BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                    val device = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                    }
                    device?.let {
                        if (selectedBluetoothDevice?.address == it.address) {
                            Log.d("GSwitchMoto", "🔴 Выбранное устройство отключено: ${it.name}")
                            if (shizukuAvailable) {
                                showGlobalOverlay("Выключение режима", "Bluetooth отключен, выключаем GPS и точку доступа...")
                                disableMode()
                            }
                        }
                    }
                }

                BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                    when (state) {
                        BluetoothAdapter.STATE_ON -> {
                            Log.d("GSwitchMoto", "✅ Bluetooth включен")
                            loadBluetoothDevices()
                        }
                        BluetoothAdapter.STATE_OFF -> {
                            Log.d("GSwitchMoto", "❌ Bluetooth выключен")
                        }
                    }
                }

                BluetoothDevice.ACTION_FOUND -> {
                    val device = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                    }
                    device?.let {
                        if (it.name != null && !bluetoothDeviceList.any { dev -> dev.address == it.address }) {
                            bluetoothDeviceList.add(BluetoothDeviceInfo(it.name, it.address))
                            updateBluetoothSpinner()
                        }
                    }
                }
            }
        }
    }

    data class BluetoothDeviceInfo(val name: String, val address: String)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        btnStart = findViewById(R.id.btn_start)
        btnStop = findViewById(R.id.btn_stop)
        btnStartShizukuWifi = findViewById(R.id.btn_start_shizuku_wifi)
        tvStatus = findViewById(R.id.tv_status)
        tvThemeIcon = findViewById(R.id.tv_theme_icon)
        spinnerBluetoothDevices = findViewById(R.id.spinner_bluetooth_devices)
        spinnerApps = findViewById(R.id.spinner_apps)

        // Инициализация элементов заглушки внутри приложения
        overlayContainer = findViewById(R.id.overlay_container)
        overlayTitle = findViewById(R.id.overlay_title)
        overlaySubtitle = findViewById(R.id.overlay_subtitle)

        wifiManager = applicationContext.getSystemService(WifiManager::class.java)
        bluetoothAdapter = BluetoothAdapter.getDefaultAdapter()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager

        // Загружаем сохранённое состояние темы
        loadThemeState()
        if (isDarkTheme) {
            AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)
        } else {
            AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO)
        }
        updateThemeIcon()

        initReflection()
        requestAllPermissions()
        checkShizukuPermission()
        checkAccessibilityService()
        startHotspotService()

        // Регистрируем Bluetooth BroadcastReceiver
        registerBluetoothReceiver()

        // Загружаем список приложений
        loadAppList()
        loadSavedApp()

        // Загружаем Bluetooth устройства
        loadBluetoothDevices()
        loadSavedBluetoothDevice()

        btnStart.setOnClickListener {
            if (shizukuAvailable) {
                showGlobalOverlay("Включение режима", "Включаем GPS и точку доступа...")
                enableMode()
            } else {
                Toast.makeText(this, "❌ Shizuku не доступен", Toast.LENGTH_SHORT).show()
            }
        }

        btnStop.setOnClickListener {
            if (shizukuAvailable) {
                showGlobalOverlay("Выключение режима", "Выключаем GPS и точку доступа...")
                disableMode()
            } else {
                Toast.makeText(this, "❌ Shizuku не доступен", Toast.LENGTH_SHORT).show()
            }
        }

        // Обработчик кнопки запуска Shizuku (иконка Play)
        btnStartShizukuWifi.setOnClickListener {
            startShizukuApp()
        }

        // Обработчик нажатия на иконку темы
        tvThemeIcon.setOnClickListener {
            toggleTheme()
        }

        spinnerBluetoothDevices.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (position > 0 && position < bluetoothDeviceList.size) {
                    selectedBluetoothDevice = bluetoothDeviceList[position]
                    saveSelectedBluetoothDevice(
                        selectedBluetoothDevice!!.address,
                        selectedBluetoothDevice!!.name
                    )
                    Log.d("GSwitchMoto", "Выбрано Bluetooth устройство: ${selectedBluetoothDevice!!.name}")

                    if (isDeviceConnected(selectedBluetoothDevice!!.address)) {
                        Toast.makeText(this@MainActivity, "✅ Устройство уже подключено", Toast.LENGTH_SHORT).show()
                        if (shizukuAvailable) {
                            showGlobalOverlay("Включение режима", "Bluetooth подключен, включаем GPS и точку доступа...")
                            enableMode()
                        }
                    }
                } else {
                    selectedBluetoothDevice = null
                    saveSelectedBluetoothDevice("", "")
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        spinnerApps.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (position > 0 && position < appList.size) {
                    selectedApp = appList[position]
                    saveSelectedApp(selectedApp!!.packageName, selectedApp!!.label)
                    Log.d("GSwitchMoto", "Выбрано приложение: ${selectedApp!!.label}")
                } else {
                    selectedApp = null
                    saveSelectedApp("", "")
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        cancelAppTasks()
        hideGlobalOverlay()
        try {
            unregisterReceiver(bluetoothReceiver)
        } catch (e: Exception) {
            Log.w("GSwitchMoto", "Ошибка отмены регистрации Bluetooth Receiver", e)
        }
    }

    // ==================== Глобальная заглушка (поверх всех приложений) ====================

    private fun createOverlayView(): FrameLayout {
        val inflater = getSystemService(Context.LAYOUT_INFLATER_SERVICE) as android.view.LayoutInflater
        val view = inflater.inflate(R.layout.overlay_global, null) as FrameLayout

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                WindowManager.LayoutParams.TYPE_PHONE
            },
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            android.graphics.PixelFormat.TRANSLUCENT
        )

        view.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN

        view.layoutParams = params

        return view
    }

    private fun checkOverlayPermission(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            if (!Settings.canDrawOverlays(this)) {
                Log.d("GSwitchMoto", "⚠️ Нет разрешения на показ поверх других приложений")
                requestOverlayPermission()
                return false
            } else {
                Log.d("GSwitchMoto", "✅ Разрешение на показ поверх других приложений есть")
                return true
            }
        }
        return true
    }

    private fun requestOverlayPermission() {
        try {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                android.net.Uri.parse("package:$packageName")
            )
            startActivityForResult(intent, OVERLAY_PERMISSION_REQUEST)
            Toast.makeText(
                this,
                "Разрешите показ поверх других приложений для работы заглушки",
                Toast.LENGTH_LONG
            ).show()
        } catch (e: Exception) {
            Log.e("GSwitchMoto", "Ошибка открытия настроек overlay", e)
            showOverlay("Выполняется...", "Пожалуйста, подождите")
        }
    }

    private fun showGlobalOverlay(title: String, subtitle: String) {
        try {
            if (!checkOverlayPermission()) {
                showOverlay(title, subtitle)
                return
            }

            if (overlayView != null) {
                val titleView = overlayView?.findViewById<TextView>(R.id.overlay_title_global)
                val subtitleView = overlayView?.findViewById<TextView>(R.id.overlay_subtitle_global)
                titleView?.text = title
                subtitleView?.text = subtitle
                overlayView?.visibility = View.VISIBLE
                return
            }

            overlayView = createOverlayView()
            val titleView = overlayView?.findViewById<TextView>(R.id.overlay_title_global)
            val subtitleView = overlayView?.findViewById<TextView>(R.id.overlay_subtitle_global)
            val progressView = overlayView?.findViewById<CircularProgressIndicator>(R.id.progress_indicator_global)

            titleView?.text = title
            subtitleView?.text = subtitle
            progressView?.isIndeterminate = true

            windowManager?.addView(overlayView, overlayView?.layoutParams)
            Log.d("GSwitchMoto", "✅ Глобальная заглушка показана")

        } catch (e: Exception) {
            Log.e("GSwitchMoto", "❌ Ошибка показа глобальной заглушки", e)
            showOverlay(title, subtitle)
        }
    }

    private fun hideGlobalOverlay() {
        try {
            if (overlayView != null) {
                windowManager?.removeView(overlayView)
                overlayView = null
                Log.d("GSwitchMoto", "✅ Глобальная заглушка скрыта")
            }
        } catch (e: Exception) {
            Log.e("GSwitchMoto", "Ошибка скрытия глобальной заглушки", e)
        }
        hideOverlay()
    }

    private fun showOverlay(title: String, subtitle: String) {
        overlayTitle.text = title
        overlaySubtitle.text = subtitle
        overlayContainer.visibility = View.VISIBLE
        overlayContainer.bringToFront()
    }

    private fun hideOverlay() {
        overlayContainer.visibility = View.GONE
    }

    // ==================== Управление темой ====================

    private fun toggleTheme() {
        isDarkTheme = !isDarkTheme
        saveThemeState()

        if (isDarkTheme) {
            AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)
            Toast.makeText(this, "🌙 Тёмная тема", Toast.LENGTH_SHORT).show()
        } else {
            AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO)
            Toast.makeText(this, "☀️ Светлая тема", Toast.LENGTH_SHORT).show()
        }
        updateThemeIcon()
    }

    private fun updateThemeIcon() {
        if (isDarkTheme) {
            tvThemeIcon.text = "●"
            tvThemeIcon.setTextColor(ContextCompat.getColor(this, android.R.color.white))
            tvThemeIcon.textSize = 32f
        } else {
            tvThemeIcon.text = "○"
            tvThemeIcon.setTextColor(ContextCompat.getColor(this, android.R.color.black))
            tvThemeIcon.textSize = 32f
        }
    }

    private fun saveThemeState() {
        val prefs = getSharedPreferences(THEME_PREFS_NAME, MODE_PRIVATE)
        prefs.edit().putBoolean(KEY_THEME_DARK, isDarkTheme).apply()
    }

    private fun loadThemeState() {
        val prefs = getSharedPreferences(THEME_PREFS_NAME, MODE_PRIVATE)
        isDarkTheme = prefs.getBoolean(KEY_THEME_DARK, false)
    }

    // ==================== Запуск Shizuku ====================

    private fun startShizukuApp() {
        try {
            try {
                val intent = packageManager.getLaunchIntentForPackage("moe.shizuku.manager")
                if (intent != null) {
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivity(intent)
                    Toast.makeText(this, "📱 Открыт Shizuku Manager", Toast.LENGTH_SHORT).show()
                    Log.d("GSwitchMoto", "✅ Открыт Shizuku Manager")
                    return
                }
            } catch (e: Exception) {
                Log.w("GSwitchMoto", "Не удалось открыть Shizuku Manager", e)
            }

            try {
                val intent = Intent("moe.shizuku.manager.action.START_SERVER")
                intent.setPackage("moe.shizuku.manager")
                startActivity(intent)
                Toast.makeText(this, "🔄 Запуск Shizuku...", Toast.LENGTH_SHORT).show()
                Log.d("GSwitchMoto", "✅ Запущен Intent START_SERVER")
                return
            } catch (e: Exception) {
                Log.w("GSwitchMoto", "Intent START_SERVER не сработал", e)
            }

            try {
                val intent = Intent(Intent.ACTION_VIEW)
                intent.data = android.net.Uri.parse("market://details?id=moe.shizuku.manager")
                startActivity(intent)
                Toast.makeText(
                    this,
                    "Установите Shizuku из Play Market",
                    Toast.LENGTH_LONG
                ).show()
            } catch (e: Exception) {
                Log.w("GSwitchMoto", "Не удалось открыть Play Market", e)
            }

        } catch (e: Exception) {
            Log.e("GSwitchMoto", "❌ Ошибка запуска Shizuku", e)
            Toast.makeText(this, "Ошибка: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    // ==================== Bluetooth ====================

    private fun registerBluetoothReceiver() {
        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_FOUND)
        }
        registerReceiver(bluetoothReceiver, filter)
    }

    private fun loadBluetoothDevices() {
        bluetoothDeviceList = mutableListOf()
        bluetoothDeviceList.add(BluetoothDeviceInfo("-- Не выбрано --", ""))

        if (bluetoothAdapter != null && bluetoothAdapter!!.isEnabled) {
            val pairedDevices = bluetoothAdapter!!.bondedDevices
            for (device in pairedDevices) {
                if (device.name != null) {
                    bluetoothDeviceList.add(BluetoothDeviceInfo(device.name, device.address))
                }
            }
        }

        updateBluetoothSpinner()
    }

    private fun updateBluetoothSpinner() {
        val adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_item,
            bluetoothDeviceList.map { it.name }
        )
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spinnerBluetoothDevices.adapter = adapter
    }

    private fun saveSelectedBluetoothDevice(address: String, name: String) {
        val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        prefs.edit().apply {
            putString(KEY_SELECTED_BLUETOOTH_ADDRESS, address)
            putString(KEY_SELECTED_BLUETOOTH_NAME, name)
            apply()
        }
        Log.d("GSwitchMoto", "💾 Сохранено Bluetooth устройство: $name ($address)")
    }

    private fun loadSavedBluetoothDevice() {
        val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        val savedAddress = prefs.getString(KEY_SELECTED_BLUETOOTH_ADDRESS, "")
        val savedName = prefs.getString(KEY_SELECTED_BLUETOOTH_NAME, "")

        if (!savedAddress.isNullOrEmpty()) {
            for ((index, device) in bluetoothDeviceList.withIndex()) {
                if (device.address == savedAddress) {
                    spinnerBluetoothDevices.setSelection(index)
                    selectedBluetoothDevice = device
                    Log.d("GSwitchMoto", "📂 Загружено сохранённое Bluetooth устройство: ${device.name}")

                    if (isDeviceConnected(device.address)) {
                        Toast.makeText(this, "📂 Загружено: ${device.name} (подключено)", Toast.LENGTH_SHORT).show()
                        if (shizukuAvailable) {
                            showGlobalOverlay("Включение режима", "Bluetooth подключен, включаем GPS и точку доступа...")
                            enableMode()
                        }
                    } else {
                        Toast.makeText(this, "📂 Загружено: ${device.name}", Toast.LENGTH_SHORT).show()
                    }
                    return
                }
            }
            Log.w("GSwitchMoto", "⚠️ Сохранённое Bluetooth устройство не найдено: $savedName")
        }
    }

    private fun isDeviceConnected(address: String): Boolean {
        if (bluetoothAdapter == null || !bluetoothAdapter!!.isEnabled) return false

        try {
            val connectedDevices = bluetoothAdapter!!.bondedDevices
            for (device in connectedDevices) {
                if (device.address == address) {
                    try {
                        val method = device.javaClass.getMethod("getConnectionState")
                        val state = method.invoke(device) as Int
                        return state == 2
                    } catch (e: Exception) {
                        return true
                    }
                }
            }
        } catch (e: Exception) {
            Log.w("GSwitchMoto", "Ошибка проверки подключения Bluetooth", e)
        }
        return false
    }

    // ==================== Список приложений ====================

    data class AppInfo(val label: String, val packageName: String)

    private fun loadAppList() {
        appList = mutableListOf()
        appList.add(AppInfo("-- Не запускать --", ""))

        val pm = packageManager
        val launchIntents = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }

        val resolveInfoList: List<ResolveInfo> = pm.queryIntentActivities(launchIntents, 0)

        val keywords = listOf("gps", "gnss")

        for (resolveInfo in resolveInfoList) {
            val activityInfo = resolveInfo.activityInfo
            val packageName = activityInfo.packageName
            val label = pm.getApplicationLabel(activityInfo.applicationInfo).toString().lowercase()

            val containsKeyword = keywords.any { keyword ->
                label.contains(keyword) || packageName.lowercase().contains(keyword)
            }

            if (containsKeyword) {
                val displayLabel = pm.getApplicationLabel(activityInfo.applicationInfo).toString()
                appList.add(AppInfo(displayLabel, packageName))
            }
        }

        appList.sortBy { it.label }

        if (appList.size == 1) {
            appList.add(AppInfo("-- Приложения GPS/GNSS не найдены --", ""))
        }

        val adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_item,
            appList.map { it.label }
        )
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spinnerApps.adapter = adapter
    }

    private fun saveSelectedApp(packageName: String, label: String) {
        val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        prefs.edit().apply {
            putString(KEY_SELECTED_APP, packageName)
            putString(KEY_SELECTED_APP_LABEL, label)
            apply()
        }
        Log.d("GSwitchMoto", "💾 Сохранено приложение: $label ($packageName)")
    }

    private fun loadSavedApp() {
        val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        val savedPackage = prefs.getString(KEY_SELECTED_APP, "")
        val savedLabel = prefs.getString(KEY_SELECTED_APP_LABEL, "")

        if (!savedPackage.isNullOrEmpty()) {
            for ((index, app) in appList.withIndex()) {
                if (app.packageName == savedPackage) {
                    spinnerApps.setSelection(index)
                    selectedApp = app
                    Log.d("GSwitchMoto", "📂 Загружено сохранённое приложение: ${app.label}")
                    Toast.makeText(this, "📂 Загружено: ${app.label}", Toast.LENGTH_SHORT).show()
                    return
                }
            }
            Log.w("GSwitchMoto", "⚠️ Сохранённое приложение не найдено: $savedLabel")
        } else {
            Log.d("GSwitchMoto", "ℹ️ Нет сохранённого приложения")
        }
    }

    // ==================== Управление приложением ====================

    private fun launchAndMinimizeApp() {
        selectedApp?.let { app ->
            if (app.packageName.isNotEmpty()) {
                try {
                    cancelAppTasks()

                    val intent = packageManager.getLaunchIntentForPackage(app.packageName)
                    if (intent != null) {
                        intent.addFlags(
                            Intent.FLAG_ACTIVITY_NEW_TASK or
                                    Intent.FLAG_ACTIVITY_NO_USER_ACTION or
                                    Intent.FLAG_ACTIVITY_SINGLE_TOP
                        )
                        startActivity(intent)
                        Log.d("GSwitchMoto", "✅ Запущено приложение: ${app.label}")

                        appMinimizeRunnable = Runnable {
                            minimizeApp(app.packageName)
                        }
                        backgroundHandler.postDelayed(appMinimizeRunnable!!, 2000)
                    } else {
                        Log.e("GSwitchMoto", "❌ Не удалось запустить приложение: ${app.label}")
                        hideGlobalOverlay()
                    }
                } catch (e: Exception) {
                    Log.e("GSwitchMoto", "❌ Ошибка запуска приложения", e)
                    hideGlobalOverlay()
                }
            } else {
                hideGlobalOverlay()
            }
        }
    }

    private fun minimizeApp(packageName: String) {
        try {
            val minimizeCommand = "input keyevent KEYCODE_HOME"
            runShellCommand(minimizeCommand)
            Log.d("GSwitchMoto", "✅ Приложение свёрнуто через Home: $packageName")

            try {
                val backgroundCommand = "am start -a android.intent.action.MAIN -c android.intent.category.HOME"
                runShellCommand(backgroundCommand)
                Log.d("GSwitchMoto", "✅ Приложение отправлено в фон: $packageName")
            } catch (e: Exception) {
                Log.w("GSwitchMoto", "Не удалось отправить приложение в фон", e)
            }

            try {
                val activityManager = getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager
                activityManager.moveTaskToFront(activityManager.getRunningTasks(1).first().id, 0)
            } catch (e: Exception) {
                Log.w("GSwitchMoto", "Не удалось свернуть через ActivityManager", e)
            }

            isAppMinimized = true

            hideGlobalOverlay()
            Toast.makeText(this, "✅ Приложение запущено в фоне", Toast.LENGTH_SHORT).show()

            appMinimizeSelfRunnable = Runnable {
                minimizeSelf()
            }
            handler.postDelayed(appMinimizeSelfRunnable!!, 1000)

        } catch (e: Exception) {
            Log.e("GSwitchMoto", "❌ Ошибка сворачивания приложения", e)
            hideGlobalOverlay()
        }
    }

    private fun minimizeSelf() {
        try {
            val minimizeCommand = "input keyevent KEYCODE_HOME"
            runShellCommand(minimizeCommand)
            Log.d("GSwitchMoto", "✅ Наше приложение свёрнуто")
        } catch (e: Exception) {
            Log.e("GSwitchMoto", "❌ Ошибка сворачивания нашего приложения", e)
        }
    }

    private fun cancelAppTasks() {
        appLaunchRunnable?.let {
            handler.removeCallbacks(it)
            appLaunchRunnable = null
        }
        appMinimizeRunnable?.let {
            backgroundHandler.removeCallbacks(it)
            appMinimizeRunnable = null
        }
        appMinimizeSelfRunnable?.let {
            handler.removeCallbacks(it)
            appMinimizeSelfRunnable = null
        }
        isAppMinimized = false
        Log.d("GSwitchMoto", "🔄 Отменены задачи приложения")
    }

    private fun killSelectedApp() {
        cancelAppTasks()

        selectedApp?.let { app ->
            if (app.packageName.isNotEmpty()) {
                try {
                    val killCommand = "am force-stop ${app.packageName}"
                    if (runShellCommand(killCommand)) {
                        Log.d("GSwitchMoto", "✅ Приложение завершено через Shizuku: ${app.label}")
                        return
                    }

                    try {
                        val activityManager = getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager
                        activityManager.killBackgroundProcesses(app.packageName)
                        Log.d("GSwitchMoto", "✅ Приложение завершено через ActivityManager: ${app.label}")
                    } catch (e: Exception) {
                        Log.e("GSwitchMoto", "❌ Ошибка завершения через ActivityManager", e)
                    }

                    try {
                        val altCommand = "pkill -f ${app.packageName}"
                        runShellCommand(altCommand)
                    } catch (e: Exception) {
                        // Игнорируем
                    }
                } catch (e: Exception) {
                    Log.e("GSwitchMoto", "❌ Ошибка завершения приложения", e)
                }
            }
        }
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
                Toast.LENGTH_LONG            ).show()
        } catch (e: Exception) {
            Log.e("GSwitchMoto", "Ошибка открытия настроек", e)
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            ACCESSIBILITY_REQUEST_CODE -> {
                checkAccessibilityService()
            }
            OVERLAY_PERMISSION_REQUEST -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    if (Settings.canDrawOverlays(this)) {
                        Log.d("GSwitchMoto", "✅ Разрешение на overlay получено")
                        Toast.makeText(this, "✅ Разрешение получено", Toast.LENGTH_SHORT).show()
                    } else {
                        Log.w("GSwitchMoto", "❌ Разрешение на overlay не получено")
                        Toast.makeText(this, "❌ Разрешение не получено", Toast.LENGTH_SHORT).show()
                    }
                }
            }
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
            permissions.add(Manifest.permission.BLUETOOTH_CONNECT)
            permissions.add(Manifest.permission.BLUETOOTH_SCAN)
        } else {
            permissions.add(Manifest.permission.BLUETOOTH)
            permissions.add(Manifest.permission.BLUETOOTH_ADMIN)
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

            if (toggleHotspotViaAccessibility(enable)) {
                Log.d("GSwitchMoto", "✅ Accessibility сработал")
                return true
            }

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
        Thread {
            try {
                var success = true
                var statusMessage = ""

                val gpsEnabled = runShellCommand("settings put secure location_mode 3")
                if (!gpsEnabled) {
                    success = false
                    statusMessage += "❌ GPS, "
                    Log.e("GSwitchMoto", "❌ Не удалось включить GPS")
                }

                val hotspotEnabled = toggleHotspot(true)
                if (!hotspotEnabled) {
                    success = false
                    statusMessage += "❌ Точка доступа"
                    Log.e("GSwitchMoto", "❌ Не удалось включить точку доступа")
                }

                if (hotspotEnabled && selectedApp != null && selectedApp!!.packageName.isNotEmpty()) {
                    cancelAppTasks()

                    appLaunchRunnable = Runnable {
                        launchAndMinimizeApp()
                    }
                    handler.postDelayed(appLaunchRunnable!!, 3000)
                    Log.d("GSwitchMoto", "⏳ Запланирован запуск приложения через 3 секунды")
                } else {
                    handler.postDelayed({
                        hideGlobalOverlay()
                        minimizeSelf()
                    }, 1000)

                    handler.post {
                        if (success) {
                            tvStatus.text = "Статус: ✅ Активен"
                            Toast.makeText(this, "✅ Режим включен", Toast.LENGTH_SHORT).show()
                        } else {
                            tvStatus.text = "Статус: ⚠️ Частично"
                            Toast.makeText(this, "⚠️ $statusMessage", Toast.LENGTH_SHORT).show()
                        }
                    }
                }

            } catch (e: Exception) {
                Log.e("GSwitchMoto", "Ошибка включения", e)
                handler.post {
                    hideGlobalOverlay()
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

                cancelAppTasks()

                if (selectedApp != null && selectedApp!!.packageName.isNotEmpty()) {
                    runOnUiThread {
                        killSelectedApp()
                        Toast.makeText(this, "🛑 Приложение завершено", Toast.LENGTH_SHORT).show()
                    }
                    Thread.sleep(500)
                }

                val gpsDisabled = runShellCommand("settings put secure location_mode 0")
                if (!gpsDisabled) {
                    success = false
                    statusMessage += "❌ GPS, "
                    Log.e("GSwitchMoto", "❌ Не удалось выключить GPS")
                }

                val hotspotDisabled = toggleHotspot(false)
                if (!hotspotDisabled) {
                    success = false
                    statusMessage += "❌ Точка доступа"
                    Log.e("GSwitchMoto", "❌ Не удалось выключить точку доступа")
                }

                handler.post {
                    hideGlobalOverlay()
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
                    hideGlobalOverlay()
                    Toast.makeText(this, "Ошибка: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }
}