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

    // ==================== HOTSPOT ====================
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
                /*
                 * На большинстве новых SDK Builder создаётся так:
                 * TetheringRequest.Builder(TETHERING_WIFI)
                 */
                builderClass
                    .getConstructor(Integer.TYPE)
                    .newInstance(wifiType)
            } catch (e: Exception) {
                /*
                 * На некоторых старых/изменённых SDK может быть пустой конструктор.
                 */
                Log.w("GSwitchMoto", "Builder(Int) не найден, пробуем пустой Builder()", e)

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

            /*
             * В некоторых SDK этого метода нет, поэтому вызываем только через reflection.
             * Если метода нет — просто пропускаем.
             */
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
            Log.e("GSwitchMoto", "❌ Не удалось создать TetheringRequest через reflection", e)
            null
        }
    }

    private fun startHotspotViaTetheringManagerOfficial(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            Log.w("GSwitchMoto", "⚠️ TetheringManager доступен только с Android 11")
            return false
        }

        return try {
            Log.d("GSwitchMoto", "🔄 [1] TetheringManager start через reflection")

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
                    "⚠️ StartTetheringCallback не interface в этом SDK, пропускаем TetheringManager"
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
                        Log.d("GSwitchMoto", "✅ [1] Хотспот включён через TetheringManager")
                        result.set(1)
                        latch.countDown()
                        null
                    }

                    "onTetheringFailed" -> {
                        val error = args?.getOrNull(0)
                        Log.e("GSwitchMoto", "❌ [1] Ошибка TetheringManager: $error")
                        result.set(2)
                        latch.countDown()
                        null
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
                "❌ [1] Нет системных прав на TetheringManager. Для обычного APK это нормально.",
                e
            )
            false
        } catch (e: Exception) {
            Log.e("GSwitchMoto", "❌ [1] Ошибка TetheringManager start", e)
            false
        }
    }

    private fun stopHotspotViaTetheringManager(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            Log.w("GSwitchMoto", "⚠️ TetheringManager stop доступен только с Android 11")
            return false
        }

        return try {
            Log.d("GSwitchMoto", "🔄 [1] TetheringManager stop через reflection")

            val tetheringManager = getSystemService(Context.TETHERING_SERVICE)

            if (tetheringManager == null) {
                Log.e("GSwitchMoto", "❌ TetheringManager service не найден")
                return false
            }

            /*
             * Сначала пробуем новый вариант:
             * stopTethering(TetheringRequest, Executor, StopTetheringCallback)
             */
            try {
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
                    Log.w(
                        "GSwitchMoto",
                        "⚠️ StopTetheringCallback не interface, пробуем старый stopTethering(int)"
                    )
                    throw NoSuchMethodException("StopTetheringCallback is not interface")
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
                        "onTetheringStopped" -> {
                            Log.d("GSwitchMoto", "✅ [1] Хотспот выключен через TetheringManager")
                            result.set(1)
                            latch.countDown()
                            null
                        }

                        "onStopTetheringFailed",
                        "onTetheringFailed" -> {
                            val error = args?.getOrNull(0)
                            Log.e("GSwitchMoto", "❌ [1] Ошибка остановки TetheringManager: $error")
                            result.set(2)
                            latch.countDown()
                            null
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

                val completed = latch.await(8, TimeUnit.SECONDS)

                if (!completed) {
                    Log.w("GSwitchMoto", "⚠️ [1] Таймаут TetheringManager stop")
                    return false
                }

                if (result.get() == 1) {
                    isHotspotActive = false
                    return true
                }

                return false

            } catch (e: NoSuchMethodException) {
                Log.w("GSwitchMoto", "Новый stopTethering не найден, пробуем stopTethering(int)", e)
            } catch (e: ClassNotFoundException) {
                Log.w("GSwitchMoto", "StopTetheringCallback не найден, пробуем stopTethering(int)", e)
            }

            /*
             * Старый/системный вариант:
             * stopTethering(int type)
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

                isHotspotActive = false

                Log.d("GSwitchMoto", "✅ [1] Хотспот выключен через старый stopTethering(int)")

                true

            } catch (e: Exception) {
                Log.e("GSwitchMoto", "❌ Старый stopTethering(int) тоже не сработал", e)
                false
            }

        } catch (e: SecurityException) {
            Log.e(
                "GSwitchMoto",
                "❌ Нет системных прав на stopTethering через TetheringManager",
                e
            )
            false
        } catch (e: Exception) {
            Log.e("GSwitchMoto", "❌ Ошибка TetheringManager stop", e)
            false
        }
    }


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

    private fun toggleHotspotViaAccessibility(enable: Boolean): Boolean {
        val service = HotspotAccessibilityService.instance

        if (service == null || !service.isAccessibilityServiceEnabled()) {
            Log.e("GSwitchMoto", "❌ [4] Accessibility Service недоступен")
            ensureAccessibilityService()
            return false
        }

        return try {
            Log.d("GSwitchMoto", "🔄 [4] Accessibility, enable=$enable")

            val action = if (enable) "enable" else "disable"

            service.performHotspotAction(action)

            Thread.sleep(4000)

            isHotspotActive = enable

            Log.d("GSwitchMoto", "✅ [4] Команда Accessibility отправлена")
            true

        } catch (e: Exception) {
            Log.e("GSwitchMoto", "❌ [4] Ошибка Accessibility", e)
            false
        }
    }

    private fun enableHotspotSync(): Boolean {
        Log.d("GSwitchMoto", "🔄 Включение точки доступа...")

        if (startHotspotViaTetheringManagerOfficial()) {
            return true
        }

        if (toggleHotspotViaTethering(true)) {
            return true
        }

        if (toggleHotspotViaServiceCall(true)) {
            return true
        }

        if (toggleHotspotViaAccessibility(true)) {
            return true
        }

        Log.e("GSwitchMoto", "❌ Все способы включения точки доступа не сработали")
        return false
    }

    private fun disableHotspotSync(): Boolean {
        Log.d("GSwitchMoto", "🔄 Выключение точки доступа...")

        if (stopHotspotViaTetheringManager()) {
            return true
        }

        if (toggleHotspotViaTethering(false)) {
            return true
        }

        if (toggleHotspotViaServiceCall(false)) {
            return true
        }

        if (toggleHotspotViaAccessibility(false)) {
            return true
        }

        Log.e("GSwitchMoto", "❌ Все способы выключения точки доступа не сработали")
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
        showOverlay("Выключение режима", "Выключаем GPS и точку доступа...")

        Thread {
            try {
                var success = true
                var statusMessage = ""

                Log.d("GSwitchMoto", "🔄 Выключение режима")

                if (isGnssShareInstalled()) {
                    stopGnssShareService()
                }

                stopSelectedApp()

                if (isWifiControlEnabled) {
                    val wifiEnabled = runShellCommand("svc wifi enable")

                    if (!wifiEnabled) {
                        success = false
                        statusMessage += "Wi-Fi, "
                        Log.e("GSwitchMoto", "❌ Wi-Fi не включился")
                    }
                }

                val gpsDisabled = runShellCommand("settings put secure location_mode 0")

                if (!gpsDisabled) {
                    success = false
                    statusMessage += "GPS, "
                    Log.e("GSwitchMoto", "❌ GPS не выключился")
                }

                val hotspotDisabled = disableHotspotSync()

                if (!hotspotDisabled) {
                    success = false
                    statusMessage += "точка доступа, "
                    Log.e("GSwitchMoto", "❌ Точка доступа не выключилась")
                }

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
