package com.example.gswitchmoto

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.Manifest
import android.content.Intent
import android.content.ComponentName
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.drawable.Icon
import android.app.StatusBarManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.view.View
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.widget.Button
import android.widget.ArrayAdapter
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import com.google.android.material.switchmaterial.SwitchMaterial
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {
    private lateinit var status: TextView
    private lateinit var start: Button
    private lateinit var stop: Button
    private val worker = Executors.newSingleThreadExecutor()
    private var actions: IPrivilegedActions? = null
    private var pendingMode: Boolean? = null
    private var runtimePermissionRequestInFlight = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        status = findViewById(R.id.tv_status)
        start = findViewById(R.id.btn_start)
        stop = findViewById(R.id.btn_stop)

        findViewById<Button>(R.id.btn_local_adb_setup).setOnClickListener { startLocalAdbSetup() }

        val prefs = getSharedPreferences("automation", MODE_PRIVATE)
        setupBluetoothPicker()
        setupHotspotClients()

        val bluetoothSwitch = findViewById<SwitchMaterial>(R.id.switch_bluetooth_auto)
        bluetoothSwitch.isChecked = prefs.getBoolean("bluetooth_auto", true)
        bluetoothSwitch.setOnCheckedChangeListener { _, checked -> prefs.edit().putBoolean("bluetooth_auto", checked).apply() }
        val wifiSwitch = findViewById<SwitchMaterial>(R.id.switch_wifi_restore)
        wifiSwitch.isChecked = prefs.getBoolean("restore_wifi", false)
        wifiSwitch.setOnCheckedChangeListener { _, checked -> prefs.edit().putBoolean("restore_wifi", checked).apply() }
        val clientAuto = findViewById<SwitchMaterial>(R.id.switch_hotspot_clients_auto)
        clientAuto.isChecked = prefs.getBoolean("hotspot_clients_auto", false)
        clientAuto.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean("hotspot_clients_auto", checked).apply()
            if (checked && prefs.getString("hotspot_selected", "").orEmpty().isNotBlank()) startClientMonitor() else stopService(Intent(this, HotspotClientMonitorService::class.java))
        }

        val theme = findViewById<SwitchMaterial>(R.id.switch_theme)
        theme.isChecked = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        theme.setOnCheckedChangeListener { _, checked ->
            AppCompatDelegate.setDefaultNightMode(if (checked) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO)
        }

        start.setOnClickListener { requestMode(true) }
        stop.setOnClickListener { requestMode(false) }
        updateStatus("Готово к поездке\nНажми «ПОЕХАЛИ»: включатся геолокация, точка доступа и трансляция координат.\nНажми «ПРИЕХАЛИ»: всё остановится.")
        requestRequiredRuntimePermissions()
        handleNotificationStopIntent(intent)
        handleTileModeIntent(intent)
        requestQuickSettingsTile()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleNotificationStopIntent(intent)
        handleTileModeIntent(intent)
    }

    private fun handleTileModeIntent(intent: Intent?) {
        if (intent?.action != ACTION_TILE_MODE) return
        val enable = intent.getBooleanExtra(EXTRA_TILE_ENABLE, false)
        intent.action = null
        requestMode(enable)
    }

    private fun requestQuickSettingsTile() {
        if (Build.VERSION.SDK_INT < 33) return
        val prefs = getSharedPreferences("quick_settings", MODE_PRIVATE)
        if (prefs.getBoolean("tile_add_prompted", false)) return
        prefs.edit().putBoolean("tile_add_prompted", true).apply()
        runCatching {
            getSystemService(StatusBarManager::class.java).requestAddTileService(
                ComponentName(this, RideModeTileService::class.java),
                "GSwitch Moto",
                Icon.createWithResource(this, R.drawable.ic_notification_status),
                mainExecutor
            ) { result -> Log.i(TAG, "Quick Settings tile add result: $result") }
        }.onFailure { Log.w(TAG, "Could not request Quick Settings tile", it) }
    }

    private fun handleNotificationStopIntent(intent: Intent?) {
        if (intent?.action != ACTION_STOP_FROM_NOTIFICATION) return
        intent.action = null
        requestMode(false)
    }

    private fun startClientMonitor() {
        val intent = Intent(this, HotspotClientMonitorService::class.java)
        if (android.os.Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
    }

    private fun setupHotspotClients() {
        val spinner = findViewById<Spinner>(R.id.spinner_hotspot_client)
        val prefs = getSharedPreferences("automation", MODE_PRIVATE)
        val clients = prefs.getStringSet("hotspot_clients", emptySet()).orEmpty().toMutableSet()
        try { actions?.getTetheredClients()?.forEach { clients.add(it) } } catch (_: Exception) { }
        prefs.edit().putStringSet("hotspot_clients", clients).apply()
        val items = listOf("Выберите устройство") + clients.sorted()
        spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, items)
        spinner.setSelection((items.indexOf(prefs.getString("hotspot_selected", ""))).coerceAtLeast(0))
        spinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                prefs.edit().putString("hotspot_selected", items.getOrElse(position) { "" }.takeUnless { it == "Выберите устройство" } ?: "").apply()
                if (prefs.getBoolean("hotspot_clients_auto", false) && position > 0) startClientMonitor()
            }
        }
        findViewById<View>(R.id.tv_hotspot_clients_hint).visibility = if (clients.isEmpty()) View.VISIBLE else View.GONE
        findViewById<Button>(R.id.btn_refresh_hotspot_clients).setOnClickListener { setupHotspotClients() }
    }
    private fun setupBluetoothPicker() {
        val spinner = findViewById<Spinner>(R.id.spinner_bluetooth)
        val prefs = getSharedPreferences("automation", MODE_PRIVATE)
        val cached = prefs.getStringSet("devices", emptySet()).orEmpty().toMutableSet()
        val adapter = (getSystemService(BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) {
            try {
                adapter?.bondedDevices?.forEach { device -> cached.add("${device.name ?: "Bluetooth"}|${device.address}") }
                prefs.edit().putStringSet("devices", cached).apply()
            } catch (_: SecurityException) { }
        }
        try { actions?.getBondedBluetoothDevices()?.forEach { cached.add(it) } } catch (_: Exception) { }
        prefs.edit().putStringSet("devices", cached).apply()
        val entries = mutableListOf("Выберите устройство")
        val addresses = mutableListOf("")
        cached.sorted().forEach { item ->
            val parts = item.split("|", limit = 2)
            if (parts.size == 2) { entries.add("${parts[0]} (${parts[1]})"); addresses.add(parts[1]) }
        }
        spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, entries)
        val selected = prefs.getString("selected", "")
        spinner.setSelection(addresses.indexOf(selected).coerceAtLeast(0))
        spinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                prefs.edit().putString("selected", addresses.getOrElse(position) { "" }).apply()
            }
        }
    }
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != RUNTIME_PERMISSION_REQUEST) return
        runtimePermissionRequestInFlight = false
        setupBluetoothPicker()
        if (missingRuntimePermissions().isEmpty()) {
            val requestedMode = pendingMode
            if (requestedMode != null) {
                pendingMode = null
                requestMode(requestedMode)
            }
        } else {
            updateStatus("Для автоматизации нужны разрешения Bluetooth, геолокации и уведомлений. Нажми «ПОЕХАЛИ», чтобы продолжить настройку.")
        }
    }

    override fun onResume() {
        super.onResume()
        if (::status.isInitialized) {
            setupBluetoothPicker()
            worker.execute {
                val adb = LocalAdbManager.get(this)
                val connected = runCatching { adb.connectToLocalAdb() }.getOrDefault(false)
                if (connected) {
                    runOnUiThread {
                        if (actions == null) actions = LocalAdbActions(adb)
                        findViewById<Button>(R.id.btn_local_adb_setup).text = "Встроенная отладка подключена"
                        if (pendingMode != null) {
                            val mode = pendingMode!!
                            pendingMode = null
                            runMode(mode)
                        } else updateStatus("Встроенная отладка подключена. GSwitch Moto управляет режимом напрямую.")
                    }
                } else {
                    runOnUiThread {
                        if (pendingMode != null) {
                            updateStatus("Сопряжение ADB ещё не завершено. Закончи его в настройках беспроводной отладки.")
                        } else {
                            updateStatus("Встроенная ADB не подключена. Нажми «Подключить встроенную отладку».")
                        }
                    }
                }
            }
        }
    }

    private fun missingRuntimePermissions(): Array<String> {
        val required = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            required += Manifest.permission.ACCESS_FINE_LOCATION
            required += Manifest.permission.ACCESS_COARSE_LOCATION
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) required += Manifest.permission.BLUETOOTH_CONNECT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) required += Manifest.permission.NEARBY_WIFI_DEVICES
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) required += Manifest.permission.POST_NOTIFICATIONS
        return required.distinct().filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }.toTypedArray()
    }

    private fun requestRequiredRuntimePermissions(): Boolean {
        val missing = missingRuntimePermissions()
        if (missing.isEmpty()) return true
        if (runtimePermissionRequestInFlight) return false

        val permissionPrefs = getSharedPreferences("permission_state", MODE_PRIVATE)
        if (permissionPrefs.getBoolean("runtime_requested", false)) {
            val canRequestAgain = missing.any { shouldShowRequestPermissionRationale(it) }
            AlertDialog.Builder(this)
                .setTitle("Нужны разрешения Android")
                .setMessage("GSwitch Moto использует Bluetooth для автозапуска, геолокацию для режима поездки и уведомления для фоновой работы. Разреши доступ, чтобы включение и остановка работали полностью.")
                .setPositiveButton(if (canRequestAgain) "Запросить разрешения" else "Открыть настройки") { _, _ ->
                    if (canRequestAgain) {
                        runtimePermissionRequestInFlight = true
                        requestPermissions(missing, RUNTIME_PERMISSION_REQUEST)
                    } else {
                        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                    }
                }
                .setNegativeButton("Позже", null)
                .show()
            updateStatus("Не все разрешения Android выданы. Нажми «ПОЕХАЛИ» для настройки.")
            return false
        }

        permissionPrefs.edit().putBoolean("runtime_requested", true).apply()
        runtimePermissionRequestInFlight = true
        updateStatus("Запрашиваю необходимые разрешения Android…")
        requestPermissions(missing, RUNTIME_PERMISSION_REQUEST)
        return false
    }

    private fun startLocalAdbSetup() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            updateStatus("Встроенная беспроводная отладка доступна на Android 11 и новее.")
            return
        }
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED && Build.VERSION.SDK_INT >= 33) {
            updateStatus("Разреши уведомления Android, чтобы ввести код сопряжения из шторки.")
            requestRequiredRuntimePermissions()
            return
        }
        val serviceIntent = Intent(this, AdbPairingService::class.java).setAction(AdbPairingService.ACTION_START)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(serviceIntent) else startService(serviceIntent)
            updateStatus("Открой «Параметры разработчика» → «Беспроводная отладка» → «Сопряжение по коду». Введи код через уведомление GSwitch Moto.")
            startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
        } catch (e: Exception) {
            Log.e(TAG, "Could not open Android developer settings", e)
            updateStatus("Не удалось открыть настройки беспроводной отладки. Открой их вручную в Android.")
        }
    }

    private fun requestMode(enable: Boolean) {
        try {
            pendingMode = enable
            if (!requestRequiredRuntimePermissions()) return
            if (actions != null) {
                pendingMode = null
                runMode(enable)
                return
            }
            start.isEnabled = false
            stop.isEnabled = false
            updateStatus("Проверяю встроенную беспроводную отладку…")
            worker.execute {
                val adb = LocalAdbManager.get(this)
                val connected = runCatching { adb.connectToLocalAdb() }.getOrDefault(false)
                runOnUiThread {
                    if (connected) {
                        actions = LocalAdbActions(adb)
                        pendingMode = null
                        findViewById<Button>(R.id.btn_local_adb_setup).text = "Встроенная отладка подключена"
                        runMode(enable)
                    } else {
                        start.isEnabled = true
                        stop.isEnabled = true
                        updateStatus("Встроенная ADB не подключена. Открываю настройку сопряжения…")
                        startLocalAdbSetup()
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Could not request mode", e)
            updateStatus("ADB: " + (e.message ?: "ошибка"))
        }
    }

    private fun runMode(enable: Boolean) {
        start.isEnabled = false
        stop.isEnabled = false
        updateStatus(if (enable) "Запускаю режим поездки…\nВключаю геолокацию, точку доступа и трансляцию координат." else "Останавливаю режим поездки…\nВыключаю точку доступа и геолокацию, останавливаю трансляцию.")
        worker.execute {
            val service = actions
            val prefs = getSharedPreferences("automation", MODE_PRIVATE)
            val manageWifi = prefs.getBoolean("restore_wifi", false)
            var wifiMessage = ""
            if (manageWifi && service != null) {
                if (enable) {
                    val wasEnabled = service.getWifiEnabled()
                    prefs.edit().putBoolean("wifi_was_enabled", wasEnabled).apply()
                    if (wasEnabled) service.setWifiEnabled(false)
                    wifiMessage = if (wasEnabled) " Wi-Fi временно выключен." else " Wi-Fi оставлен выключенным."
                } else {
                    val restore = prefs.getBoolean("wifi_was_enabled", false)
                    if (restore) service.setWifiEnabled(true)
                    prefs.edit().remove("wifi_was_enabled").apply()
                    wifiMessage = if (restore) " Wi-Fi восстановлен." else " Wi-Fi не менялся."
                }
            }
            val coordinateStopped = enable || service?.stopCoordinateApp() == true
            val hotspotResult = service?.setHotspotEnabled(enable) ?: "Встроенная ADB не подключена"
            val locationOk = service?.setLocationEnabled(enable) == true
            val coordinateApp = enable && hotspotResult == "Hotspot started" && service?.launchCoordinateApp() == true
            val rideActive = enable && (hotspotResult == "Hotspot started" || locationOk || coordinateApp)
            prefs.edit().putBoolean(RideModeTileService.KEY_ACTIVE, rideActive).apply()
            RideModeTileService.refresh(this@MainActivity)
            runOnUiThread {
                start.isEnabled = true
                stop.isEnabled = true
                val appStatus = when {
                    coordinateApp -> "\nТрансляция координат работает в фоне."
                    !enable && coordinateStopped -> "\nТрансляция координат остановлена."
                    !enable -> "\nНе удалось подтвердить остановку трансляции координат."
                    else -> ""
                }
                val readableHotspot = when (hotspotResult) {
                    "Hotspot started" -> "Точка доступа включена."
                    "Hotspot stopped" -> "Точка доступа выключена."
                    else -> hotspotResult
                }
                val locationText = if (locationOk) {
                    if (enable) "Геолокация включена." else "Геолокация выключена."
                } else "Не удалось переключить геолокацию."
                updateStatus("${if (enable) "Режим поездки запущен." else "Режим поездки остановлен."}\n$readableHotspot\n$locationText$appStatus$wifiMessage")
                if (enable && (hotspotResult == "Hotspot started" || locationOk || coordinateApp)) {
                    val notificationIntent = Intent(this@MainActivity, RideSessionNotificationService::class.java)
                        .putExtra(RideSessionNotificationService.EXTRA_TEXT, "Точка доступа и геолокация активны · нажми, чтобы остановить")
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(notificationIntent) else startService(notificationIntent)
                } else if (!enable) {
                    stopService(Intent(this@MainActivity, RideSessionNotificationService::class.java))
                }
                Toast.makeText(this, if (enable) "Режим поездки запущен" else "Режим поездки остановлен", Toast.LENGTH_SHORT).show()
                moveTaskToBack(true)
            }
        }
    }

private fun updateStatus(message: String) {
        if (::status.isInitialized) {
            status.text = message
            val color = when {
                message.startsWith("Режим поездки запущен") -> Color.rgb(46, 160, 67)
                message.startsWith("Режим поездки остановлен") || message.startsWith("Готово к поездке") -> Color.rgb(220, 53, 69)
                else -> Color.rgb(255, 152, 0)
            }
            findViewById<View>(R.id.status_indicator).backgroundTintList = android.content.res.ColorStateList.valueOf(color)
        }
    }

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "GSwitchMoto"
        private const val RUNTIME_PERMISSION_REQUEST = 413
        const val ACTION_STOP_FROM_NOTIFICATION = "com.example.gswitchmoto.action.STOP_FROM_NOTIFICATION"
        const val ACTION_TILE_MODE = "com.example.gswitchmoto.action.TILE_MODE"
        const val EXTRA_TILE_ENABLE = "tile_enable_ride_mode"
    }
}
