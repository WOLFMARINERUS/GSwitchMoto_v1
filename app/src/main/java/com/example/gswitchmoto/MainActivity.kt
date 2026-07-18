package com.example.gswitchmoto

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.net.TetheringManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.FrameLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class MainActivity : AppCompatActivity() {

    // ==================== UI ====================

    private lateinit var btnStart: Button
    private lateinit var btnStop: Button
    private lateinit var btnStartShizukuWifi: Button

    private lateinit var tvStatus: TextView
    private lateinit var tvThemeIcon: TextView

    private lateinit var spinnerBluetoothDevices: Spinner
    private lateinit var spinnerApps: Spinner

    private lateinit var overlayContainer: FrameLayout
    private lateinit var overlayTitle: TextView
    private lateinit var overlaySubtitle: TextView

    private lateinit var switchWifiControl: SwitchMaterial

    // ==================== SYSTEM ====================

    private lateinit var wifiManager: WifiManager
    private var bluetoothAdapter: BluetoothAdapter? = null

    private val handler = Handler(Looper.getMainLooper())

    // ==================== SHIZUKU ====================

    private var shizukuAvailable = false
    private var newProcessMethod: Method? = null

    private val SHIZUKU_REQUEST_CODE = 123
    private val PERMISSION_REQUEST_CODE = 100
    private val ACCESSIBILITY_REQUEST_CODE = 101

    private var shizukuCheckRunnable: Runnable? = null
    private var shizukuCheckAttempts = 0
    private val MAX_SHIZUKU_ATTEMPTS = 30

    // ==================== PREFS ====================

    private val PREFS_NAME = "GSwitchMotoPrefs"
    private val THEME_PREFS_NAME = "GSwitchMotoThemePrefs"

    private val KEY_SELECTED_APP = "selected_app_package"
    private val KEY_SELECTED_APP_LABEL = "selected_app_label"

    private val KEY_SELECTED_BLUETOOTH_ADDRESS = "selected_bluetooth_address"
    private val KEY_SELECTED_BLUETOOTH_NAME = "selected_bluetooth_name"

    private val KEY_THEME_DARK = "is_dark_theme"
    private val KEY_WIFI_CONTROL = "wifi_control_enabled"
    private val KEY_ACCESSIBILITY_DIALOG_SHOWN = "accessibility_dialog_shown"

    // ==================== STATE ====================

    private var isDarkTheme = false
    private var isWifiControlEnabled = true
    private var isHotspotActive = false

    private lateinit var appList: MutableList<AppInfo>
    private var selectedApp: AppInfo? = null

    private lateinit var bluetoothDeviceList: MutableList<BluetoothDeviceInfo>
    private var selectedBluetoothDevice: BluetoothDeviceInfo? = null

    // ==================== GNSS SHARE ====================

    private val GNSS_SHARE_PACKAGE = "dezz.gnssshare.server"
    private val GNSS_SHARE_RECEIVER = "dezz.gnssshare.server.BroadcastsReceiver"
    private val GNSS_SHARE_START = "dezz.gnssshare.server.START"
    private val GNSS_SHARE_STOP = "dezz.gnssshare.server.STOP"
    private val GNSS_SHARE_APP_NAME = "GPS Сервер"

    // ==================== DATA ====================

    data class AppInfo(
        val label: String,
        val packageName: String
    )

    data class BluetoothDeviceInfo(
        val name: String,
        val address: String
    )

    private data class ShellResult(
        val success: Boolean,
        val exitCode: Int,
        val stdout: String,
        val stderr: String
    )

    // ==================== SHIZUKU LISTENER ====================

    private val shizukuPermissionListener =
        Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            if (requestCode == SHIZUKU_REQUEST_CODE) {
                if (grantResult == PackageManager.PERMISSION_GRANTED) {
                    shizukuAvailable = true
                    tvStatus.text = "Shizuku: ✅ Готов"
                    Toast.makeText(this, "Shizuku OK", Toast.LENGTH_SHORT).show()
                    Log.d("GSwitchMoto", "✅ Разрешение Shizuku получено")
                } else {
                    shizukuAvailable = false
                    tvStatus.text = "Shizuku: ❌ Отклонено"
                    Toast.makeText(this, "Shizuku отклонён", Toast.LENGTH_SHORT).show()
                    Log.w("GSwitchMoto", "❌ Разрешение Shizuku отклонено")
                }
            }
        }

    // ==================== BLUETOOTH RECEIVER ====================

    private val bluetoothReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {

                BluetoothDevice.ACTION_ACL_CONNECTED -> {
                    val device = getBluetoothDeviceFromIntent(intent)
                    device?.let {
                        val address = it.address

                        if (selectedBluetoothDevice?.address == address) {
                            Log.d("GSwitchMoto", "🔵 Выбранное Bluetooth-устройство подключено: $address")

                            if (shizukuAvailable) {
                                enableMode()
                            } else {
                                Log.w("GSwitchMoto", "❌ Shizuku недоступен, режим не включён")
                            }
                        }
                    }
                }

                BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                    val device = getBluetoothDeviceFromIntent(intent)
                    device?.let {
                        val address = it.address

                        if (selectedBluetoothDevice?.address == address) {
                            Log.d("GSwitchMoto", "🔴 Выбранное Bluetooth-устройство отключено: $address")

                            if (shizukuAvailable) {
                                disableMode()
                            } else {
                                Log.w("GSwitchMoto", "❌ Shizuku недоступен, режим не выключен")
                            }
                        }
                    }
                }

                BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    val state = intent.getIntExtra(
                        BluetoothAdapter.EXTRA_STATE,
                        BluetoothAdapter.ERROR
                    )

                    if (state == BluetoothAdapter.STATE_ON) {
                        Log.d("GSwitchMoto", "✅ Bluetooth включён")
                        loadBluetoothDevices()
                        loadSavedBluetoothDevice()
                    }

                    if (state == BluetoothAdapter.STATE_OFF) {
                        Log.d("GSwitchMoto", "❌ Bluetooth выключен")
                    }
                }
            }
        }
    }

    // ==================== LIFECYCLE ====================

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        loadThemeState()
        applyTheme()

        setContentView(R.layout.activity_main)

        bindViews()

        wifiManager = applicationContext.getSystemService(WifiManager::class.java)
        bluetoothAdapter = BluetoothAdapter.getDefaultAdapter()

        initReflection()

        try {
            Shizuku.addRequestPermissionResultListener(shizukuPermissionListener)
        } catch (e: Exception) {
            Log.e("GSwitchMoto", "Ошибка добавления Shizuku listener", e)
        }

        requestAllPermissions()
        setupUi()
        checkShizukuPermission()
        ensureAccessibilityService()
        startHotspotService()

        registerBluetoothReceiver()

        loadAppList()
        loadSavedApp()

        loadBluetoothDevices()
        loadSavedBluetoothDevice()
    }

    override fun onDestroy() {
        super.onDestroy()

        stopShizukuCheck()
        hideOverlay()

        try {
            Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener)
        } catch (e: Exception) {
            Log.w("GSwitchMoto", "Ошибка удаления Shizuku listener", e)
        }

        try {
            unregisterReceiver(bluetoothReceiver)
        } catch (e: Exception) {
            Log.w("GSwitchMoto", "Ошибка unregisterReceiver", e)
        }
    }

    // ==================== UI INIT ====================

    private fun bindViews() {
        btnStart = findViewById(R.id.btn_start)
        btnStop = findViewById(R.id.btn_stop)
        btnStartShizukuWifi = findViewById(R.id.btn_start_shizuku_wifi)

        tvStatus = findViewById(R.id.tv_status)
        tvThemeIcon = findViewById(R.id.tv_theme_icon)

        spinnerBluetoothDevices = findViewById(R.id.spinner_bluetooth_devices)
        spinnerApps = findViewById(R.id.spinner_apps)

        overlayContainer = findViewById(R.id.overlay_container)
        overlayTitle = findViewById(R.id.overlay_title)
        overlaySubtitle = findViewById(R.id.overlay_subtitle)

        switchWifiControl = findViewById(R.id.switch_wifi_control)
    }

    private fun setupUi() {
        isWifiControlEnabled = loadWifiControlState()
        switchWifiControl.isChecked = isWifiControlEnabled

        switchWifiControl.setOnCheckedChangeListener { _, isChecked ->
            isWifiControlEnabled = isChecked
            saveWifiControlState(isChecked)
            Log.d(
                "GSwitchMoto",
                "🔧 Управление Wi-Fi: ${if (isChecked) "включено" else "выключено"}"
            )
        }

        updateThemeIcon()

        tvThemeIcon.setOnClickListener {
            toggleTheme()
        }

        btnStart.setOnClickListener {
            if (shizukuAvailable) {
                enableMode()
            } else {
                Toast.makeText(this, "❌ Shizuku не доступен", Toast.LENGTH_SHORT).show()
                startShizukuApp()
            }
        }

        btnStop.setOnClickListener {
            if (shizukuAvailable) {
                disableMode()
            } else {
                Toast.makeText(this, "❌ Shizuku не доступен", Toast.LENGTH_SHORT).show()
                startShizukuApp()
            }
        }

        btnStartShizukuWifi.setOnClickListener {
            startShizukuApp()
        }

        spinnerBluetoothDevices.onItemSelectedListener =
            object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(
                    parent: AdapterView<*>?,
                    view: View?,
                    position: Int,
                    id: Long
                ) {
                    if (position > 0 && position < bluetoothDeviceList.size) {
                        selectedBluetoothDevice = bluetoothDeviceList[position]

                        saveSelectedBluetoothDevice(
                            selectedBluetoothDevice!!.address,
                            selectedBluetoothDevice!!.name
                        )

                        Toast.makeText(
                            this@MainActivity,
                            "Выбрано: ${selectedBluetoothDevice!!.name}",
                            Toast.LENGTH_SHORT
                        ).show()

                        Log.d(
                            "GSwitchMoto",
                            "Выбрано Bluetooth: ${selectedBluetoothDevice!!.name}"
                        )
                    } else {
                        selectedBluetoothDevice = null
                        saveSelectedBluetoothDevice("", "")
                    }
                }

                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }

        spinnerApps.onItemSelectedListener =
            object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(
                    parent: AdapterView<*>?,
                    view: View?,
                    position: Int,
                    id: Long
                ) {
                    if (position > 0 && position < appList.size) {
                        selectedApp = appList[position]

                        saveSelectedApp(
                            selectedApp!!.packageName,
                            selectedApp!!.label
                        )

                        Log.d("GSwitchMoto", "Выбрано приложение: ${selectedApp!!.label}")
                    } else {
                        selectedApp = null
                        saveSelectedApp("", "")
                    }
                }

                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
    }

    // ==================== OVERLAY INSIDE APP ====================

    private fun showOverlay(title: String, subtitle: String) {
        runOnUiThread {
            overlayTitle.text = title
            overlaySubtitle.text = subtitle
            overlayContainer.visibility = View.VISIBLE
            overlayContainer.bringToFront()
        }
    }

    private fun hideOverlay() {
        runOnUiThread {
            overlayContainer.visibility = View.GONE
        }
    }

    // ==================== THEME ====================

    private fun toggleTheme() {
        isDarkTheme = !isDarkTheme
        saveThemeState()
        applyTheme()
        updateThemeIcon()
    }

    private fun applyTheme() {
        if (isDarkTheme) {
            AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)
        } else {
            AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO)
        }
    }

    private fun updateThemeIcon() {
        if (!::tvThemeIcon.isInitialized) return

        if (isDarkTheme) {
            tvThemeIcon.text = "●"
            tvThemeIcon.setTextColor(ContextCompat.getColor(this, android.R.color.white))
        } else {
            tvThemeIcon.text = "○"
            tvThemeIcon.setTextColor(ContextCompat.getColor(this, android.R.color.black))
        }
    }

    private fun saveThemeState() {
        getSharedPreferences(THEME_PREFS_NAME, MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_THEME_DARK, isDarkTheme)
            .apply()
    }

    private fun loadThemeState() {
        isDarkTheme = getSharedPreferences(THEME_PREFS_NAME, MODE_PRIVATE)
            .getBoolean(KEY_THEME_DARK, false)
    }

    // ==================== WIFI CONTROL PREF ====================

    private fun saveWifiControlState(enabled: Boolean) {
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_WIFI_CONTROL, enabled)
            .apply()
    }

    private fun loadWifiControlState(): Boolean {
        return getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
            .getBoolean(KEY_WIFI_CONTROL, true)
    }

    // ==================== PERMISSIONS ====================

    private fun requestAllPermissions() {
        val permissions = mutableListOf<String>()

        permissions.add(Manifest.permission.CHANGE_WIFI_STATE)
        permissions.add(Manifest.permission.ACCESS_WIFI_STATE)
        permissions.add(Manifest.permission.ACCESS_FINE_LOCATION)
        permissions.add(Manifest.permission.ACCESS_COARSE_LOCATION)
        permissions.add(Manifest.permission.ACCESS_NETWORK_STATE)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissions.add(Manifest.permission.POST_NOTIFICATIONS)
            permissions.add(Manifest.permission.NEARBY_WIFI_DEVICES)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            permissions.add(Manifest.permission.BLUETOOTH_CONNECT)
            permissions.add(Manifest.permission.BLUETOOTH_SCAN)
        } else {
            permissions.add(Manifest.permission.BLUETOOTH)
            permissions.add(Manifest.permission.BLUETOOTH_ADMIN)
        }

        val pending = permissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }

        if (pending.isNotEmpty()) {
            ActivityCompat.requestPermissions(
                this,
                pending.toTypedArray(),
                PERMISSION_REQUEST_CODE
            )
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.System.canWrite(this)) {
            val intent = Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS)
            intent.data = android.net.Uri.parse("package:$packageName")
            startActivity(intent)

            Toast.makeText(
                this,
                "Разрешите изменение системных настроек",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)

        if (requestCode == PERMISSION_REQUEST_CODE) {
            for ((index, permission) in permissions.withIndex()) {
                if (grantResults.getOrNull(index) == PackageManager.PERMISSION_GRANTED) {
                    Log.d("GSwitchMoto", "✅ Разрешение получено: $permission")
                } else {
                    Log.w("GSwitchMoto", "❌ Разрешение не получено: $permission")
                }
            }

            loadBluetoothDevices()
            loadSavedBluetoothDevice()
        }
    }

    // ==================== SHIZUKU ====================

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

    private fun checkShizukuPermission() {
        try {
            Log.d("GSwitchMoto", "🔄 Проверка Shizuku...")

            if (!Shizuku.pingBinder()) {
                shizukuAvailable = false
                tvStatus.text = "Shizuku: ❌ Не запущен"
                Log.w("GSwitchMoto", "❌ Shizuku binder не отвечает")
                return
            }

            if (Shizuku.isPreV11() || Shizuku.getVersion() < 11) {
                shizukuAvailable = false
                tvStatus.text = "Shizuku: ❌ Обновите"
                Log.w("GSwitchMoto", "❌ Старая версия Shizuku")
                return
            }

            val shizukuUid = Shizuku.getUid()
            val myUid = android.os.Process.myUid()

            Log.d("GSwitchMoto", "Shizuku UID: $shizukuUid, App UID: $myUid")

            if (shizukuUid != myUid && shizukuUid != 2000 && shizukuUid != 0) {
                shizukuAvailable = false
                tvStatus.text = "Shizuku: ❌ Неверный UID"
                Log.w("GSwitchMoto", "❌ Неподходящий UID Shizuku: $shizukuUid")
                return
            }

            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                shizukuAvailable = true
                tvStatus.text = "Shizuku: ✅ Готов"
                Log.d("GSwitchMoto", "✅ Shizuku готов")
            } else {
                shizukuAvailable = false
                tvStatus.text = "Shizuku: ⏳ Запрос..."
                Shizuku.requestPermission(SHIZUKU_REQUEST_CODE)
            }

        } catch (e: Exception) {
            shizukuAvailable = false
            tvStatus.text = "Shizuku: ⚠️ Ошибка"
            Log.e("GSwitchMoto", "❌ Ошибка проверки Shizuku", e)
        }
    }

    private fun startShizukuApp() {
        try {
            if (Shizuku.pingBinder()) {
                checkShizukuPermission()
                return
            }
        } catch (_: Exception) {
        }

        try {
            val packages = listOf(
                "moe.shizuku.manager",
                "moe.shizuku.privileged.api"
            )

            var opened = false

            for (pkg in packages) {
                val intent = packageManager.getLaunchIntentForPackage(pkg)
                if (intent != null) {
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivity(intent)
                    opened = true
                    Toast.makeText(this, "Запустите Shizuku сервер", Toast.LENGTH_LONG).show()
                    break
                }
            }

            if (!opened) {
                Toast.makeText(this, "Shizuku не найден. Установите Shizuku.", Toast.LENGTH_LONG)
                    .show()
                return
            }

            checkShizukuUntilRunning()

        } catch (e: Exception) {
            Log.e("GSwitchMoto", "Ошибка запуска Shizuku", e)
        }
    }

    private fun checkShizukuUntilRunning() {
        shizukuCheckAttempts = 0

        shizukuCheckRunnable?.let {
            handler.removeCallbacks(it)
        }

        shizukuCheckRunnable = object : Runnable {
            override fun run() {
                shizukuCheckAttempts++

                try {
                    if (Shizuku.pingBinder()) {
                        Log.d("GSwitchMoto", "✅ Shizuku запущен")
                        checkShizukuPermission()
                        shizukuCheckRunnable = null
                        return
                    }
                } catch (_: Exception) {
                }

                if (shizukuCheckAttempts >= MAX_SHIZUKU_ATTEMPTS) {
                    Log.w("GSwitchMoto", "❌ Shizuku не запустился")
                    Toast.makeText(
                        this@MainActivity,
                        "Запустите Shizuku вручную",
                        Toast.LENGTH_LONG
                    ).show()
                    shizukuCheckRunnable = null
                    return
                }

                handler.postDelayed(this, 1000)
            }
        }

        handler.post(shizukuCheckRunnable!!)
    }

    private fun stopShizukuCheck() {
        shizukuCheckRunnable?.let {
            handler.removeCallbacks(it)
        }
        shizukuCheckRunnable = null
        shizukuCheckAttempts = 0
    }

    // ==================== SHELL ====================

    private fun runShellCommandResult(command: String): ShellResult {
        val method = newProcessMethod

        if (method == null) {
            Log.e("GSwitchMoto", "❌ Shizuku.newProcess недоступен")
            return ShellResult(
                success = false,
                exitCode = -1,
                stdout = "",
                stderr = "Shizuku.newProcess недоступен"
            )
        }

        return try {
            Log.d("GSwitchMoto", "▶️ shell: $command")

            val process = method.invoke(
                null,
                arrayOf("sh", "-c", command),
                null,
                null
            ) as ShizukuRemoteProcess

            val stdoutBuilder = StringBuilder()
            val stderrBuilder = StringBuilder()

            val stdoutThread = Thread {
                try {
                    BufferedReader(InputStreamReader(process.inputStream)).use { reader ->
                        var line: String?
                        while (reader.readLine().also { line = it } != null) {
                            stdoutBuilder.append(line).append('\n')
                        }
                    }
                } catch (e: Exception) {
                    Log.w("GSwitchMoto", "Ошибка чтения stdout", e)
                }
            }

            val stderrThread = Thread {
                try {
                    BufferedReader(InputStreamReader(process.errorStream)).use { reader ->
                        var line: String?
                        while (reader.readLine().also { line = it } != null) {
                            stderrBuilder.append(line).append('\n')
                        }
                    }
                } catch (e: Exception) {
                    Log.w("GSwitchMoto", "Ошибка чтения stderr", e)
                }
            }

            stdoutThread.start()
            stderrThread.start()

            val exitCode = process.waitFor()

            stdoutThread.join(1000)
            stderrThread.join(1000)

            process.destroy()

            val stdout = stdoutBuilder.toString().trim()
            val stderr = stderrBuilder.toString().trim()

            Log.d("GSwitchMoto", "exitCode: $exitCode")

            if (stdout.isNotEmpty()) {
                Log.d("GSwitchMoto", "stdout:\n$stdout")
            }

            if (stderr.isNotEmpty()) {
                Log.e("GSwitchMoto", "stderr:\n$stderr")
            }

            ShellResult(
                success = exitCode == 0,
                exitCode = exitCode,
                stdout = stdout,
                stderr = stderr
            )

        } catch (e: Exception) {
            Log.e("GSwitchMoto", "❌ Ошибка команды: $command", e)

            ShellResult(
                success = false,
                exitCode = -1,
                stdout = "",
                stderr = e.message ?: "Unknown error"
            )
        }
    }

    private fun runShellCommand(command: String): Boolean {
        return runShellCommandResult(command).success
    }

    // ==================== ACCESSIBILITY ====================

    private fun ensureAccessibilityService(): Boolean {
        val service = HotspotAccessibilityService.instance
        val enabled = service != null && service.isAccessibilityServiceEnabled()

        if (!enabled) {
            val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
            val dialogShown = prefs.getBoolean(KEY_ACCESSIBILITY_DIALOG_SHOWN, false)

            if (!dialogShown) {
                AlertDialog.Builder(this)
                    .setTitle("Требуются специальные возможности")
                    .setMessage(
                        "Для резервного включения точки доступа нужно включить сервис GSwitchMoto.\n\n" +
                                "Настройки → Специальные возможности → GSwitchMoto → Включить"
                    )
                    .setPositiveButton("Открыть настройки") { _, _ ->
                        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                        startActivityForResult(intent, ACCESSIBILITY_REQUEST_CODE)
                    }
                    .setNegativeButton("Больше не показывать") { _, _ ->
                        prefs.edit()
                            .putBoolean(KEY_ACCESSIBILITY_DIALOG_SHOWN, true)
                            .apply()
                    }
                    .setNeutralButton("Отмена", null)
                    .show()
            }
        }

        return enabled
    }

// ==================== УПРАВЛЕНИЕ ТОЧКОЙ ДОСТУПА ====================

    private fun buildWifiTetheringRequestReflect(): Any? {
        return try {
            val tetheringManagerClass = Class.forName("android.net.TetheringManager")
            val builderClass = Class.forName(
                "android.net.TetheringManager\$TetheringRequest\$Builder"
            )

            val wifiType = try {
                tetheringManagerClass.getField("TETHERING_WIFI").getInt(null)
            } catch (e: Exception) {
                Log.w("GSwitchMoto", "Не удалось получить TETHERING_WIFI, используем 0", e)
                0
            }

            val builder = try {
                builderClass
                    .getConstructor(Integer.TYPE)
                    .newInstance(wifiType)
            } catch (e: Exception) {
                Log.w("GSwitchMoto", "Builder(Int) не найден, пробуем Builder()", e)

                val emptyBuilder = builderClass
                    .getDeclaredConstructor()
                    .newInstance()

                try {
                    val setTypeMethod = builderClass.getMethod(
                        "setTetheringType",
                        Integer.TYPE
                    )
                    setTypeMethod.invoke(emptyBuilder, wifiType)
                } catch (e2: Exception) {
                    Log.w("GSwitchMoto", "setTetheringType недоступен", e2)
                }

                emptyBuilder
            }

            try {
                val setShowUiMethod = builderClass.getMethod(
                    "setShouldShowEntitlementUi",
                    java.lang.Boolean.TYPE
                )
                setShowUiMethod.invoke(builder, true)
            } catch (e: Exception) {
                Log.w("GSwitchMoto", "setShouldShowEntitlementUi недоступен, пропускаем")
            }

            val buildMethod = builderClass.getMethod("build")
            buildMethod.invoke(builder)

        } catch (e: Exception) {
            Log.e("GSwitchMoto", "❌ Не удалось создать TetheringRequest", e)
            null
        }
    }

    /**
     * Включение хотспота через TetheringManager.
     * Может не работать у обычного APK, поэтому это только один из способов.
     */
    private fun startHotspotViaTetheringManagerOfficial(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            Log.w("GSwitchMoto", "⚠️ TetheringManager доступен только с Android 11")
            return false
        }

        return try {
            Log.d("GSwitchMoto", "🔄 [1] Включение hotspot через TetheringManager")

            val tetheringManager = getSystemService(Context.TETHERING_SERVICE)

            if (tetheringManager == null) {
                Log.e("GSwitchMoto", "❌ TetheringManager service не найден")
                return false
            }

            val request = buildWifiTetheringRequestReflect()

            if (request == null) {
                Log.e("GSwitchMoto", "❌ TetheringRequest не создан")
                return false
            }

            val requestClass = Class.forName(
                "android.net.TetheringManager\$TetheringRequest"
            )

            val callbackClass = Class.forName(
                "android.net.TetheringManager\$StartTetheringCallback"
            )

            if (!callbackClass.isInterface) {
                Log.w(
                    "GSwitchMoto",
                    "⚠️ StartTetheringCallback не interface, пропускаем TetheringManager start"
                )
                return false
            }

            val latch = CountDownLatch(1)

            /*
             * 0 = ожидание
             * 1 = успех
             * 2 = ошибка
             */
            val result = AtomicInteger(0)

            val callback = java.lang.reflect.Proxy.newProxyInstance(
                callbackClass.classLoader,
                arrayOf(callbackClass)
            ) { _, method, args ->
                when (method.name) {
                    "onTetheringStarted" -> {
                        Log.d("GSwitchMoto", "✅ [1] Hotspot включён через TetheringManager")
                        result.set(1)
                        latch.countDown()
                        null
                    }

                    "onTetheringFailed" -> {
                        val error = args?.getOrNull(0)
                        Log.e("GSwitchMoto", "❌ [1] Ошибка TetheringManager start: $error")
                        result.set(2)
                        latch.countDown()
                        null
                    }

                    "toString" -> {
                        "GSwitchMotoStartTetheringCallback"
                    }

                    "hashCode" -> {
                        System.identityHashCode(this)
                    }

                    "equals" -> {
                        false
                    }

                    else -> null
                }
            }

            val executor = Executor { runnable ->
                runnable.run()
            }

            val startMethod = tetheringManager.javaClass.getMethod(
                "startTethering",
                requestClass,
                Executor::class.java,
                callbackClass
            )

            startMethod.invoke(
                tetheringManager,
                request,
                executor,
                callback
            )

            val completed = latch.await(8, TimeUnit.SECONDS)

            if (!completed) {
                Log.w("GSwitchMoto", "⚠️ [1] Таймаут TetheringManager start")
                return false
            }

            if (result.get() == 1) {
                isHotspotActive = true
                true
            } else {
                false
            }

        } catch (e: SecurityException) {
            Log.e(
                "GSwitchMoto",
                "❌ [1] Нет системных прав на TetheringManager start",
                e
            )
            false
        } catch (e: Exception) {
            Log.e("GSwitchMoto", "❌ [1] Ошибка TetheringManager start", e)
            false
        }
    }

    /**
     * Остановка через TetheringManager.
     * На твоём устройстве этот способ может зависать по callback,
     * поэтому ждём только 2 секунды и не считаем это основным способом.
     */
    private fun stopHotspotViaTetheringManager(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            Log.w("GSwitchMoto", "⚠️ TetheringManager stop доступен только с Android 11")
            return false
        }

        return try {
            Log.d("GSwitchMoto", "🔄 [1] Выключение hotspot через TetheringManager")

            val tetheringManager = getSystemService(Context.TETHERING_SERVICE)

            if (tetheringManager == null) {
                Log.e("GSwitchMoto", "❌ TetheringManager service не найден")
                return false
            }

            /*
             * Сначала пробуем старый вариант stopTethering(int).
             */
            try {
                val tetheringManagerClass = Class.forName("android.net.TetheringManager")

                val wifiType = try {
                    tetheringManagerClass.getField("TETHERING_WIFI").getInt(null)
                } catch (e: Exception) {
                    0
                }

                val oldStopMethod = tetheringManager.javaClass.getMethod(
                    "stopTethering",
                    Integer.TYPE
                )

                oldStopMethod.invoke(tetheringManager, wifiType)

                Thread.sleep(1500)

                Log.d("GSwitchMoto", "ℹ️ [1] stopTethering(int) вызван")

                return true

            } catch (e: Exception) {
                Log.w("GSwitchMoto", "stopTethering(int) не сработал, пробуем новый API", e)
            }

            /*
             * Потом пробуем новый вариант:
             * stopTethering(TetheringRequest, Executor, Callback)
             */
            val request = buildWifiTetheringRequestReflect()

            if (request == null) {
                Log.e("GSwitchMoto", "❌ TetheringRequest для stop не создан")
                return false
            }

            val requestClass = Class.forName(
                "android.net.TetheringManager\$TetheringRequest"
            )

            val callbackClass = Class.forName(
                "android.net.TetheringManager\$StopTetheringCallback"
            )

            if (!callbackClass.isInterface) {
                Log.w("GSwitchMoto", "⚠️ StopTetheringCallback не interface")
                return false
            }

            val latch = CountDownLatch(1)

            /*
             * 0 = ожидание
             * 1 = успех
             * 2 = ошибка
             */
            val result = AtomicInteger(0)

            val callback = java.lang.reflect.Proxy.newProxyInstance(
                callbackClass.classLoader,
                arrayOf(callbackClass)
            ) { _, method, args ->
                Log.d("GSwitchMoto", "📞 StopTetheringCallback method=${method.name}")

                when (method.name) {
                    "onStopTetheringSucceeded",
                    "onTetheringStopped",
                    "onStopped",
                    "onSuccess" -> {
                        Log.d("GSwitchMoto", "✅ [1] Callback: hotspot выключен")
                        result.set(1)
                        latch.countDown()
                        null
                    }

                    "onStopTetheringFailed",
                    "onTetheringFailed",
                    "onFailed",
                    "onError" -> {
                        val error = args?.getOrNull(0)
                        Log.e("GSwitchMoto", "❌ [1] Callback ошибка stop: $error")
                        result.set(2)
                        latch.countDown()
                        null
                    }

                    "toString" -> {
                        "GSwitchMotoStopTetheringCallback"
                    }

                    "hashCode" -> {
                        System.identityHashCode(this)
                    }

                    "equals" -> {
                        false
                    }

                    else -> null
                }
            }

            val executor = Executor { runnable ->
                runnable.run()
            }

            val stopMethod = tetheringManager.javaClass.getMethod(
                "stopTethering",
                requestClass,
                Executor::class.java,
                callbackClass
            )

            stopMethod.invoke(
                tetheringManager,
                request,
                executor,
                callback
            )

            /*
             * ВАЖНО:
             * Не ждём 8 секунд. У тебя этот callback может не приходить.
             */
            val completed = latch.await(2, TimeUnit.SECONDS)

            if (!completed) {
                Log.w("GSwitchMoto", "⚠️ [1] Таймаут TetheringManager stop")
                return false
            }

            result.get() == 1

        } catch (e: SecurityException) {
            Log.e("GSwitchMoto", "❌ Нет прав на TetheringManager stop", e)
            false
        } catch (e: Exception) {
            Log.e("GSwitchMoto", "❌ Ошибка TetheringManager stop", e)
            false
        }
    }

    /**
     * Включение/выключение через cmd tethering.
     * Для выключения эту функцию напрямую лучше не использовать как финальный успех,
     * потому что exitCode 0 не всегда значит, что hotspot реально выключился.
     */
    private fun toggleHotspotViaTethering(enable: Boolean): Boolean {
        return try {
            Log.d("GSwitchMoto", "🔄 [2] cmd tethering, enable=$enable")

            val commands = if (enable) {
                listOf(
                    "cmd tethering start wifi",
                    "cmd tethering start 0"
                )
            } else {
                listOf(
                    "cmd tethering stop wifi",
                    "cmd tethering stop 0"
                )
            }

            for (command in commands) {
                val result = runShellCommandResult(command)

                if (result.success) {
                    Log.d("GSwitchMoto", "✅ [2] Выполнено: $command")

                    Thread.sleep(2500)

                    isHotspotActive = enable

                    return true
                } else {
                    Log.w(
                        "GSwitchMoto",
                        "⚠️ [2] Не сработало: $command, code=${result.exitCode}, stderr=${result.stderr}"
                    )
                }
            }

            false

        } catch (e: Exception) {
            Log.e("GSwitchMoto", "❌ [2] Ошибка cmd tethering", e)
            false
        }
    }

    /**
     * Fallback через service call / svc.
     */
    private fun toggleHotspotViaServiceCall(enable: Boolean): Boolean {
        return try {
            Log.d("GSwitchMoto", "🔄 [3] service call, enable=$enable")

            val commands = if (enable) {
                listOf(
                    "service call wifi 47 i32 0 s16 \"GSwitchMoto\"",
                    "service call wifi 48 i32 0 s16 \"GSwitchMoto\"",
                    "settings put global wifi_ap_mode 1",
                    "svc wifi-hotspot enable"
                )
            } else {
                listOf(
                    "service call wifi 46",
                    "service call wifi 74",
                    "settings put global wifi_ap_mode 0",
                    "svc wifi-hotspot disable"
                )
            }

            for (command in commands) {
                val result = runShellCommandResult(command)

                if (result.success) {
                    Log.d("GSwitchMoto", "✅ [3] Выполнено: $command")

                    Thread.sleep(2500)

                    isHotspotActive = enable

                    return true
                } else {
                    Log.w(
                        "GSwitchMoto",
                        "⚠️ [3] Не сработало: $command, code=${result.exitCode}, stderr=${result.stderr}"
                    )
                }
            }

            false

        } catch (e: Exception) {
            Log.e("GSwitchMoto", "❌ [3] Ошибка service call", e)
            false
        }
    }

    /**
     * Управление через Accessibility.
     * Это последний способ выключения hotspot, если Shizuku/shell не помогли.
     */
    private fun toggleHotspotViaAccessibility(enable: Boolean): Boolean {
        val service = HotspotAccessibilityService.instance

        if (service == null || !service.isAccessibilityServiceEnabled()) {
            Log.e("GSwitchMoto", "❌ [Accessibility] Service недоступен")
            ensureAccessibilityService()
            return false
        }

        return try {
            Log.d("GSwitchMoto", "🔄 [Accessibility] Управление hotspot: enable=$enable")

            /*
             * Очень важно скрыть overlay перед Accessibility,
             * иначе сервис может видеть экран приложения, а не настройки.
             */
            runOnUiThread {
                try {
                    hideOverlay()
                } catch (e: Exception) {
                    Log.w("GSwitchMoto", "Не удалось скрыть overlay", e)
                }

                /*
                 * Если в твоей версии MainActivity есть hideGlobalOverlay(),
                 * можешь раскомментировать этот блок.
                 *
                 * try {
                 *     hideGlobalOverlay()
                 * } catch (e: Exception) {
                 *     Log.w("GSwitchMoto", "hideGlobalOverlay ошибка", e)
                 * }
                 */
            }

            Thread.sleep(700)

            val action = if (enable) "enable" else "disable"

            service.performHotspotAction(action)

            var attempts = 0

            while (attempts < 35) {
                Thread.sleep(700)

                if (service.lastActionSuccess) {
                    Log.d("GSwitchMoto", "✅ [Accessibility] Действие выполнено успешно")
                    isHotspotActive = enable
                    return true
                }

                attempts++
            }

            Log.w("GSwitchMoto", "⚠️ [Accessibility] Таймаут ожидания результата")
            false

        } catch (e: Exception) {
            Log.e("GSwitchMoto", "❌ [Accessibility] Ошибка", e)
            false
        }
    }

    /**
     * Жёсткая shell-попытка выключения.
     * ВАЖНО: эта функция НЕ гарантирует, что hotspot реально выключился.
     * Поэтому после неё обязательно вызываем waitUntilHotspotOffConfirmed().
     */
    private fun forceStopHotspotByShell(): Boolean {
        return try {
            Log.d("GSwitchMoto", "🔴 ЖЁСТКОЕ выключение hotspot через shell")

            val commands = listOf(
                "cmd tethering stop wifi",
                "cmd tethering stop 0",
                "cmd wifi stop-softap",
                "cmd wifi stop-lohs",
                "svc wifi-hotspot disable",
                "settings put global wifi_ap_mode 0",
                "service call wifi 46",
                "service call wifi 74"
            )

            var anySuccess = false

            for (command in commands) {
                Log.d("GSwitchMoto", "🔻 Stop command: $command")

                val result = runShellCommandResult(command)

                if (result.success) {
                    Log.d("GSwitchMoto", "✅ Команда выполнена: $command")
                    anySuccess = true
                } else {
                    Log.w(
                        "GSwitchMoto",
                        "⚠️ Команда не сработала: $command, code=${result.exitCode}, stderr=${result.stderr}"
                    )
                }

                Thread.sleep(1200)
            }

            if (anySuccess) {
                Log.d("GSwitchMoto", "✅ Хотя бы одна shell-команда выполнена")
            } else {
                Log.w("GSwitchMoto", "⚠️ Ни одна shell-команда не выполнилась успешно")
            }

            anySuccess

        } catch (e: Exception) {
            Log.e("GSwitchMoto", "❌ Ошибка forceStopHotspotByShell", e)
            false
        }
    }

    /**
     * Проверяет реальное состояние hotspot через dumpsys.
     */
    private fun isHotspotActuallyEnabledByShell(): Boolean? {
        /*
         * true  = hotspot точно включён
         * false = hotspot точно выключен
         * null  = состояние определить не удалось
         */

        if (!shizukuAvailable) {
            Log.w("GSwitchMoto", "⚠️ Shizuku недоступен, проверить hotspot через dumpsys нельзя")
            return null
        }

        return try {
            val result = runShellCommandResult(
                """
            dumpsys tethering 2>/dev/null
            echo "----- WIFI -----"
            dumpsys wifi 2>/dev/null
            """.trimIndent()
            )

            val text = (result.stdout + "\n" + result.stderr).lowercase()

            if (text.isBlank()) {
                Log.w("GSwitchMoto", "⚠️ dumpsys вернул пустой вывод")
                return null
            }

            /*
             * 1. Самый надёжный признак:
             * активные tethered interfaces.
             */
            val tetheredInterfacesRegex = Regex(
                pattern = "tethered interfaces:\\s*\\[([^\\]]*)\\]",
                option = RegexOption.IGNORE_CASE
            )

            val tetheredMatch = tetheredInterfacesRegex.find(text)

            if (tetheredMatch != null) {
                val interfaces = tetheredMatch.groupValues.getOrNull(1)?.trim().orEmpty()

                Log.d("GSwitchMoto", "🔍 Tethered interfaces: [$interfaces]")

                if (interfaces.isBlank()) {
                    Log.d("GSwitchMoto", "📴 Проверка: tethered interfaces пустой, hotspot выключен")
                    return false
                }

                /*
                 * Wi-Fi hotspot обычно wlan/ap/swlan.
                 */
                val looksLikeWifiAp =
                    interfaces.contains("wlan") ||
                            interfaces.contains("ap") ||
                            interfaces.contains("swlan")

                if (looksLikeWifiAp) {
                    Log.d("GSwitchMoto", "📡 Проверка: найден активный Wi-Fi tether interface")
                    return true
                }
            }

            /*
             * 2. Состояние Wi-Fi AP по числам.
             * Обычно:
             * 11 = disabled
             * 13 = enabled
             */
            val apEnabledPatterns = listOf(
                "wifiapstate=13",
                "wifi ap state: enabled",
                "softapstate=13",
                "soft ap state: enabled",
                "softap state: enabled",
                "softap state: started"
            )

            val apDisabledPatterns = listOf(
                "wifiapstate=11",
                "wifi ap state: disabled",
                "softapstate=11",
                "soft ap state: disabled",
                "softap state: disabled",
                "softap state: idle",
                "ap state: disabled"
            )

            val hasEnabled = apEnabledPatterns.any { text.contains(it) }
            val hasDisabled = apDisabledPatterns.any { text.contains(it) }

            Log.d(
                "GSwitchMoto",
                "🔍 Hotspot check precise: hasEnabled=$hasEnabled, hasDisabled=$hasDisabled"
            )

            return when {
                hasEnabled && !hasDisabled -> {
                    Log.d("GSwitchMoto", "📡 Проверка: hotspot точно включён")
                    true
                }

                hasDisabled && !hasEnabled -> {
                    Log.d("GSwitchMoto", "📴 Проверка: hotspot точно выключен")
                    false
                }

                hasEnabled && hasDisabled -> {
                    /*
                     * Если признаки смешанные, НЕ считаем hotspot включённым.
                     * Иначе будет ложный запуск Accessibility.
                     */
                    Log.w("GSwitchMoto", "⚠️ Состояние hotspot смешанное, считаем неизвестным")
                    null
                }

                else -> {
                    Log.w("GSwitchMoto", "⚠️ Не удалось точно определить состояние hotspot")
                    null
                }
            }

        } catch (e: Exception) {
            Log.e("GSwitchMoto", "❌ Ошибка проверки hotspot", e)
            null
        }
    }


    /**
     * Ждём, пока dumpsys подтвердит, что hotspot выключился.
     */
    private fun waitUntilHotspotOffConfirmed(
        source: String,
        timeoutMs: Long = 2000L
    ): Boolean {
        Log.d("GSwitchMoto", "⏳ Проверяем выключение hotspot после: $source")

        val startTime = System.currentTimeMillis()

        while (System.currentTimeMillis() - startTime < timeoutMs) {
            val state = isHotspotActuallyEnabledByShell()

            when (state) {
                false -> {
                    Log.d("GSwitchMoto", "✅ Hotspot подтверждённо выключен после: $source")
                    return true
                }

                true -> {
                    Log.w("GSwitchMoto", "⚠️ Hotspot всё ещё точно включён после: $source")
                }

                null -> {
                    /*
                     * ВАЖНО:
                     * Если команда выключения прошла успешно,
                     * но dumpsys не смог точно определить состояние,
                     * НЕ запускаем Accessibility.
                     *
                     * Иначе у тебя как раз и открывается экран точки доступа в конце.
                     */
                    Log.w(
                        "GSwitchMoto",
                        "⚠️ Состояние hotspot неизвестно после $source. " +
                                "Не запускаем Accessibility, считаем выключение успешным."
                    )
                    return true
                }
            }

            Thread.sleep(400)
        }

        /*
         * Если всё время проверка говорила true — значит hotspot действительно остался включён.
         */
        Log.w("GSwitchMoto", "⚠️ Hotspot не подтвердил выключение после: $source")
        return false
    }


    /**
     * Выполняет stop-команду и проверяет, реально ли hotspot выключился.
     */
    private fun runStopHotspotCommandAndConfirm(command: String): Boolean {
        Log.d("GSwitchMoto", "🔻 Пробуем выключить hotspot командой: $command")

        val result = runShellCommandResult(command)

        if (!result.success) {
            Log.w(
                "GSwitchMoto",
                "⚠️ Команда не сработала: $command, code=${result.exitCode}, stderr=${result.stderr}"
            )
            return false
        }

        Log.d("GSwitchMoto", "ℹ️ Команда вернула success: $command")

        /*
         * Даём системе время применить изменение.
         */
        Thread.sleep(1000)

        val state = isHotspotActuallyEnabledByShell()

        return when (state) {
            false -> {
                Log.d("GSwitchMoto", "✅ После команды $command hotspot точно выключен")
                true
            }

            null -> {
                /*
                 * ВАЖНО:
                 * Команда успешна, а состояние неизвестно.
                 * Не открываем Accessibility без необходимости.
                 */
                Log.w(
                    "GSwitchMoto",
                    "⚠️ После команды $command состояние неизвестно. " +
                            "Считаем успехом, чтобы не открывать Accessibility."
                )
                true
            }

            true -> {
                Log.w("GSwitchMoto", "⚠️ После команды $command hotspot всё ещё включён")

                /*
                 * Подождём ещё немного.
                 * Если останется true — тогда уже можно идти к следующему способу.
                 */
                waitUntilHotspotOffConfirmed(command)
            }
        }
    }


    /**
     * Включение hotspot.
     * Оставляем последовательность способов:
     * TetheringManager -> cmd tethering -> service call -> Accessibility.
     */
    private fun enableHotspotSync(): Boolean {
        Log.d("GSwitchMoto", "🔄 Включение точки доступа...")

        if (startHotspotViaTetheringManagerOfficial()) {
            Log.d("GSwitchMoto", "✅ Hotspot включён через TetheringManager")
            isHotspotActive = true
            return true
        }

        if (toggleHotspotViaTethering(true)) {
            Log.d("GSwitchMoto", "✅ Hotspot включён через cmd tethering")
            isHotspotActive = true
            return true
        }

        if (toggleHotspotViaServiceCall(true)) {
            Log.d("GSwitchMoto", "✅ Hotspot включён через service call/svc")
            isHotspotActive = true
            return true
        }

        if (toggleHotspotViaAccessibility(true)) {
            Log.d("GSwitchMoto", "✅ Hotspot включён через Accessibility")
            isHotspotActive = true
            return true
        }

        Log.e("GSwitchMoto", "❌ Все способы включения hotspot не сработали")
        return false
    }

    /**
     * Выключение hotspot.
     *
     * Главная логика:
     * - если Shizuku выключен — сразу Accessibility;
     * - если Shizuku включён:
     *   1. пробуем системные способы;
     *   2. НЕ верим exitCode 0;
     *   3. проверяем реальное состояние;
     *   4. если не подтвердилось — в самом конце Accessibility.
     */
    private fun disableHotspotSync(): Boolean {
        Log.d("GSwitchMoto", "🔄 Выключение точки доступа...")

        /*
         * Если Shizuku выключен — сразу используем Accessibility.
         * У тебя именно так hotspot выключается корректно.
         */
        if (!shizukuAvailable) {
            Log.w("GSwitchMoto", "⚠️ Shizuku недоступен, выключаем hotspot через Accessibility")

            if (toggleHotspotViaAccessibility(false)) {
                Log.d("GSwitchMoto", "✅ Hotspot выключен через Accessibility без Shizuku")
                isHotspotActive = false
                return true
            }

            Log.e("GSwitchMoto", "❌ Accessibility не смог выключить hotspot без Shizuku")
            return false
        }

        /*
         * Shizuku доступен.
         * Сначала пробуем системные/shell-способы.
         * Но success команды НЕ считается окончательным успехом.
         */

        // 1. TetheringManager
        try {
            if (stopHotspotViaTetheringManager()) {
                Log.d("GSwitchMoto", "ℹ️ stopHotspotViaTetheringManager вернул success")

                if (waitUntilHotspotOffConfirmed("TetheringManager")) {
                    isHotspotActive = false
                    return true
                } else {
                    Log.w(
                        "GSwitchMoto",
                        "⚠️ TetheringManager вернул success, но hotspot не подтвердил выключение"
                    )
                }
            }
        } catch (e: Exception) {
            Log.w("GSwitchMoto", "⚠️ Ошибка stopHotspotViaTetheringManager", e)
        }

        // 2. cmd tethering
        val tetheringCommands = listOf(
            "cmd tethering stop wifi",
            "cmd tethering stop 0"
        )

        for (command in tetheringCommands) {
            if (runStopHotspotCommandAndConfirm(command)) {
                isHotspotActive = false
                return true
            }
        }

        // 3. cmd wifi / svc fallback
        val wifiCommands = listOf(
            "cmd wifi stop-softap",
            "cmd wifi stop-lohs",
            "svc wifi-hotspot disable",
            "settings put global wifi_ap_mode 0"
        )

        for (command in wifiCommands) {
            if (runStopHotspotCommandAndConfirm(command)) {
                isHotspotActive = false
                return true
            }
        }

        // 4. service call fallback
        val serviceCallCommands = listOf(
            "service call wifi 46",
            "service call wifi 74"
        )

        for (command in serviceCallCommands) {
            if (runStopHotspotCommandAndConfirm(command)) {
                isHotspotActive = false
                return true
            }
        }

        // 5. Жёсткая shell-последовательность
        if (forceStopHotspotByShell()) {
            Log.d("GSwitchMoto", "ℹ️ forceStopHotspotByShell вернул success")

            if (waitUntilHotspotOffConfirmed("forceStopHotspotByShell")) {
                isHotspotActive = false
                return true
            } else {
                Log.w(
                    "GSwitchMoto",
                    "⚠️ forceStopHotspotByShell вернул success, но hotspot остался включён"
                )
            }
        }

        /*
         * 6. ПОСЛЕДНИЙ СПОСОБ — Accessibility.
         *
         * Сюда мы попадаем, если:
         * - shell-команды не сработали;
         * - или вернули exitCode 0, но проверка показала, что hotspot всё ещё включён;
         * - или состояние не удалось определить.
         */
        Log.w(
            "GSwitchMoto",
            "🟡 Системные способы не подтвердили выключение hotspot. Пробуем Accessibility последним."
        )

        if (toggleHotspotViaAccessibility(false)) {
            Log.d("GSwitchMoto", "✅ Hotspot выключен через Accessibility")

            /*
             * После Accessibility не будем слишком жёстко доверять dumpsys,
             * потому что на некоторых прошивках он может отдавать старое состояние.
             * Если Accessibility сказал успех — считаем успехом.
             */
            val stateAfterAccessibility = isHotspotActuallyEnabledByShell()

            when (stateAfterAccessibility) {
                false -> {
                    Log.d("GSwitchMoto", "✅ Проверка подтвердила выключение после Accessibility")
                }

                true -> {
                    Log.w(
                        "GSwitchMoto",
                        "⚠️ Accessibility отработал, но dumpsys всё ещё видит hotspot. Возможно, состояние обновится позже."
                    )
                }

                null -> {
                    Log.w(
                        "GSwitchMoto",
                        "⚠️ После Accessibility состояние неизвестно, но считаем успехом"
                    )
                }
            }

            isHotspotActive = false
            return true
        }

        Log.e("GSwitchMoto", "❌ Accessibility тоже не смог выключить hotspot")
        return false
    }


    // ==================== MAIN MODES ====================

    private fun enableMode() {
        showOverlay("Включение режима", "Включаем GPS и точку доступа...")

        Thread {
            try {
                var success = true
                var statusMessage = ""

                Log.d("GSwitchMoto", "🔄 Включение режима")

                if (isWifiControlEnabled) {
                    Log.d("GSwitchMoto", "📡 Выключение Wi-Fi перед hotspot...")

                    val wifiDisabled = runShellCommand("svc wifi disable")

                    if (wifiDisabled) {
                        Log.d("GSwitchMoto", "✅ Wi-Fi выключен")
                        Thread.sleep(1500)
                    } else {
                        Log.w("GSwitchMoto", "⚠️ Wi-Fi не выключился, продолжаем")
                    }
                } else {
                    Log.d("GSwitchMoto", "ℹ️ Управление Wi-Fi отключено")
                }

                val gpsEnabled = runShellCommand("settings put secure location_mode 3")

                if (!gpsEnabled) {
                    success = false
                    statusMessage += "GPS, "
                    Log.e("GSwitchMoto", "❌ GPS не включился")
                }

                val hotspotEnabled = enableHotspotSync()

                if (!hotspotEnabled) {
                    success = false
                    statusMessage += "точка доступа, "
                    Log.e("GSwitchMoto", "❌ Точка доступа не включилась")
                }

                if (hotspotEnabled) {
                    if (isGnssShareInstalled()) {
                        startGnssShareService()
                    } else {
                        launchSelectedApp()
                    }
                }

                handler.post {
                    hideOverlay()

                    if (success) {
                        tvStatus.text = "Статус: ✅ Активен"
                        Toast.makeText(this, "✅ Режим включён", Toast.LENGTH_SHORT).show()
                    } else {
                        tvStatus.text = "Статус: ⚠️ Частично"
                        Toast.makeText(
                            this,
                            "⚠️ Не сработало: $statusMessage",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }

            } catch (e: Exception) {
                Log.e("GSwitchMoto", "❌ Ошибка включения режима", e)

                handler.post {
                    hideOverlay()
                    Toast.makeText(this, "Ошибка: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun disableMode() {
        showOverlay("Выключение режима", "Выключаем GPS и завершаем режим...")

        Thread {
            try {
                var success = true
                var statusMessage = ""

                Log.d("GSwitchMoto", "🔄 Выключение режима")

                /*
                 * 1. Останавливаем GPS Сервер.
                 */
                if (isGnssShareInstalled()) {
                    Log.d("GSwitchMoto", "🛑 Остановка GPS Сервер...")
                    stopGnssShareService()
                }

                /*
                 * 2. Останавливаем выбранное приложение.
                 */
                stopSelectedApp()

                /*
                 * 3. Сразу выключаем местоположение.
                 */
                if (shizukuAvailable) {
                    Log.d("GSwitchMoto", "📍 Выключение местоположения...")

                    val gpsDisabled = runShellCommand("settings put secure location_mode 0")

                    if (!gpsDisabled) {
                        success = false
                        statusMessage += "GPS, "
                        Log.e("GSwitchMoto", "❌ Местоположение не выключилось")
                    } else {
                        Log.d("GSwitchMoto", "✅ Местоположение выключено")
                    }
                } else {
                    success = false
                    statusMessage += "GPS без Shizuku, "
                    Log.w("GSwitchMoto", "⚠️ Shizuku недоступен, GPS выключить нельзя")
                }

                /*
                 * 4. Скрываем overlay сразу после основных быстрых действий.
                 * Дальше hotspot/Wi-Fi будут выключаться в фоне.
                 */
                handler.post {
                    hideOverlay()
                    tvStatus.text = "Статус: ⏳ Завершение..."
                }

                Thread.sleep(300)

                /*
                 * 5. Выключаем точку доступа уже без долгого overlay.
                 */
                Log.d("GSwitchMoto", "📡 Выключение точки доступа...")

                val hotspotDisabled = disableHotspotSync()

                if (!hotspotDisabled) {
                    success = false
                    statusMessage += "точка доступа, "
                    Log.e("GSwitchMoto", "❌ Точка доступа не выключилась")
                } else {
                    Log.d("GSwitchMoto", "✅ Точка доступа выключена")
                }

                /*
                 * 6. Возвращаем Wi-Fi, если нужно.
                 */
                if (isWifiControlEnabled && shizukuAvailable) {
                    Thread.sleep(700)

                    Log.d("GSwitchMoto", "📡 Включение Wi-Fi после выключения hotspot...")

                    val wifiEnabled = runShellCommand("svc wifi enable")

                    if (!wifiEnabled) {
                        success = false
                        statusMessage += "Wi-Fi, "
                        Log.e("GSwitchMoto", "❌ Wi-Fi не включился")
                    } else {
                        Log.d("GSwitchMoto", "✅ Wi-Fi включен")
                    }
                } else {
                    Log.d("GSwitchMoto", "ℹ️ Управление Wi-Fi отключено или Shizuku недоступен")
                }

                /*
                 * 7. Финальный статус.
                 */
                handler.post {
                    hideOverlay()

                    if (success) {
                        tvStatus.text = "Статус: ✅ Деактивирован"
                        Toast.makeText(this, "✅ Режим выключен", Toast.LENGTH_SHORT).show()
                    } else {
                        tvStatus.text = "Статус: ⚠️ Частично"
                        Toast.makeText(
                            this,
                            "⚠️ Не сработало: $statusMessage",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }

            } catch (e: Exception) {
                Log.e("GSwitchMoto", "❌ Ошибка выключения режима", e)

                handler.post {
                    hideOverlay()
                    Toast.makeText(this, "Ошибка: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }




    // ==================== BLUETOOTH ====================

    private fun registerBluetoothReceiver() {
        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(bluetoothReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(bluetoothReceiver, filter)
        }
    }

    private fun getBluetoothDeviceFromIntent(intent: Intent): BluetoothDevice? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(
                    BluetoothDevice.EXTRA_DEVICE,
                    BluetoothDevice::class.java
                )
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
            }
        } catch (e: Exception) {
            Log.e("GSwitchMoto", "Ошибка получения BluetoothDevice", e)
            null
        }
    }

    private fun hasBluetoothConnectPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    private fun loadBluetoothDevices() {
        bluetoothDeviceList = mutableListOf()
        bluetoothDeviceList.add(BluetoothDeviceInfo("-- Не выбрано --", ""))

        try {
            if (!hasBluetoothConnectPermission()) {
                Log.w("GSwitchMoto", "❌ Нет BLUETOOTH_CONNECT")
                updateBluetoothSpinner()
                return
            }

            val adapter = bluetoothAdapter

            if (adapter != null && adapter.isEnabled) {
                val pairedDevices = adapter.bondedDevices

                for (device in pairedDevices) {
                    val name = device.name ?: "Без имени"
                    val address = device.address ?: continue

                    bluetoothDeviceList.add(
                        BluetoothDeviceInfo(
                            name = name,
                            address = address
                        )
                    )
                }
            }
        } catch (e: Exception) {
            Log.e("GSwitchMoto", "Ошибка загрузки Bluetooth устройств", e)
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
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
            .edit()
            .putString(KEY_SELECTED_BLUETOOTH_ADDRESS, address)
            .putString(KEY_SELECTED_BLUETOOTH_NAME, name)
            .apply()
    }

    private fun loadSavedBluetoothDevice() {
        val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)

        val savedAddress = prefs.getString(KEY_SELECTED_BLUETOOTH_ADDRESS, "") ?: ""

        if (savedAddress.isEmpty()) return

        for ((index, device) in bluetoothDeviceList.withIndex()) {
            if (device.address == savedAddress) {
                selectedBluetoothDevice = device
                spinnerBluetoothDevices.setSelection(index)
                Log.d("GSwitchMoto", "📂 Загружено Bluetooth: ${device.name}")
                return
            }
        }
    }

    // ==================== APP LIST ====================

    private fun loadAppList() {
        appList = mutableListOf()
        appList.add(AppInfo("-- Не запускать --", ""))

        try {
            val pm = packageManager

            val launchIntent = Intent(Intent.ACTION_MAIN, null).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }

            val resolveInfoList: List<ResolveInfo> =
                pm.queryIntentActivities(launchIntent, 0)

            val keywords = listOf("gps", "gnss")

            for (resolveInfo in resolveInfoList) {
                val activityInfo = resolveInfo.activityInfo
                val packageName = activityInfo.packageName
                val label = pm.getApplicationLabel(activityInfo.applicationInfo).toString()

                val lowerLabel = label.lowercase()
                val lowerPackage = packageName.lowercase()

                val suitable = keywords.any {
                    lowerLabel.contains(it) || lowerPackage.contains(it)
                }

                if (suitable) {
                    appList.add(AppInfo(label, packageName))
                }
            }

            if (appList.size == 1) {
                appList.add(AppInfo("-- Приложения GPS/GNSS не найдены --", ""))
            }

        } catch (e: Exception) {
            Log.e("GSwitchMoto", "Ошибка загрузки приложений", e)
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
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
            .edit()
            .putString(KEY_SELECTED_APP, packageName)
            .putString(KEY_SELECTED_APP_LABEL, label)
            .apply()
    }

    private fun loadSavedApp() {
        val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)

        val savedPackage = prefs.getString(KEY_SELECTED_APP, "") ?: ""

        if (savedPackage.isEmpty()) return

        for ((index, app) in appList.withIndex()) {
            if (app.packageName == savedPackage) {
                selectedApp = app
                spinnerApps.setSelection(index)
                Log.d("GSwitchMoto", "📂 Загружено приложение: ${app.label}")
                return
            }
        }
    }

    private fun launchSelectedApp() {
        val app = selectedApp ?: return

        if (app.packageName.isEmpty()) return

        try {
            val intent = packageManager.getLaunchIntentForPackage(app.packageName)

            if (intent != null) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(intent)
                Log.d("GSwitchMoto", "✅ Запущено приложение: ${app.label}")
            }
        } catch (e: Exception) {
            Log.e("GSwitchMoto", "Ошибка запуска приложения", e)
        }
    }

    private fun stopSelectedApp() {
        val app = selectedApp ?: return

        if (app.packageName.isEmpty()) return

        try {
            runShellCommand("am force-stop ${app.packageName}")
            Log.d("GSwitchMoto", "✅ Остановлено приложение: ${app.label}")
        } catch (e: Exception) {
            Log.e("GSwitchMoto", "Ошибка остановки приложения", e)
        }
    }

    // ==================== GNSS SHARE ====================

    private fun isGnssShareInstalled(): Boolean {
        return try {
            packageManager.getPackageInfo(GNSS_SHARE_PACKAGE, 0)
            true
        } catch (e: PackageManager.NameNotFoundException) {
            false
        }
    }

    private fun startGnssShareService(): Boolean {
        return try {
            Log.d("GSwitchMoto", "🔄 Запуск $GNSS_SHARE_APP_NAME")

            val shellCommand =
                "am broadcast -n $GNSS_SHARE_PACKAGE/.BroadcastsReceiver -a $GNSS_SHARE_START"

            if (runShellCommand(shellCommand)) {
                Log.d("GSwitchMoto", "✅ $GNSS_SHARE_APP_NAME запущен через shell")
                return true
            }

            val intent = Intent().apply {
                action = GNSS_SHARE_START
                component = ComponentName(GNSS_SHARE_PACKAGE, GNSS_SHARE_RECEIVER)
            }

            sendBroadcast(intent)

            Log.d("GSwitchMoto", "✅ Broadcast START отправлен")
            true

        } catch (e: Exception) {
            Log.e("GSwitchMoto", "Ошибка запуска $GNSS_SHARE_APP_NAME", e)
            false
        }
    }

    private fun stopGnssShareService(): Boolean {
        return try {
            Log.d("GSwitchMoto", "🔄 Остановка $GNSS_SHARE_APP_NAME")

            val shellCommand =
                "am broadcast -n $GNSS_SHARE_PACKAGE/.BroadcastsReceiver -a $GNSS_SHARE_STOP"

            if (runShellCommand(shellCommand)) {
                Log.d("GSwitchMoto", "✅ $GNSS_SHARE_APP_NAME остановлен через shell")
                return true
            }

            val intent = Intent().apply {
                action = GNSS_SHARE_STOP
                component = ComponentName(GNSS_SHARE_PACKAGE, GNSS_SHARE_RECEIVER)
            }

            sendBroadcast(intent)

            Log.d("GSwitchMoto", "✅ Broadcast STOP отправлен")
            true

        } catch (e: Exception) {
            Log.e("GSwitchMoto", "Ошибка остановки $GNSS_SHARE_APP_NAME", e)
            false
        }
    }

    // ==================== FOREGROUND SERVICE ====================

    private fun startHotspotService() {
        try {
            val intent = Intent(this, HotspotService::class.java)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }

            Log.d("GSwitchMoto", "✅ HotspotService запущен")

        } catch (e: Exception) {
            Log.e("GSwitchMoto", "❌ Ошибка запуска HotspotService", e)
        }
    }
}
