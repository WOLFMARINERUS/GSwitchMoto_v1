package com.example.gswitchmoto

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.view.View
import android.os.Bundle
import android.os.IBinder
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
import rikka.shizuku.Shizuku
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {
    private lateinit var status: TextView
    private lateinit var start: Button
    private lateinit var stop: Button
    private val worker = Executors.newSingleThreadExecutor()
    private var actions: IPrivilegedActions? = null
    private var pendingMode: Boolean? = null
    private var serviceBinding = false
    private var runtimePermissionRequestInFlight = false
    private var shizukuPermissionRequestInFlight = false

    private val serviceArgs by lazy {
        Shizuku.UserServiceArgs(ComponentName(packageName, PrivilegedUserService::class.java.name))
            .daemon(false)
            .processNameSuffix("gswitch_actions")
            .tag("gswitch-privileged-actions")
            .version(15)
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            serviceBinding = false
            Log.i(TAG, "Shizuku UserService connected; binder=$binder")
            actions = IPrivilegedActions.Stub.asInterface(binder)
            val requestedMode = pendingMode
            pendingMode = null
            setupBluetoothPicker()
            setupHotspotClients()
            if (requestedMode != null) runMode(requestedMode)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            serviceBinding = false
            Log.w(TAG, "Shizuku UserService disconnected")
            actions = null
            updateStatus("Shizuku отключён")
        }
    }

    private val permissionListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        if (requestCode != SHIZUKU_REQUEST) return@OnRequestPermissionResultListener
        shizukuPermissionRequestInFlight = false
        if (grantResult == PackageManager.PERMISSION_GRANTED) {
            bindPrivilegedService()
        } else {
            pendingMode = null
            updateStatus("Доступ Shizuku не выдан. Нажми «ПОЕХАЛИ», чтобы запросить его снова.")
        }
    }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        runOnUiThread { handleShizukuBinderReceived() }
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        runOnUiThread {
            actions = null
            serviceBinding = false
            updateStatus("Связь с Shizuku потеряна. Открой Shizuku и повтори запуск.")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        status = findViewById(R.id.tv_status)
        start = findViewById(R.id.btn_start)
        stop = findViewById(R.id.btn_stop)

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
        Shizuku.addRequestPermissionResultListener(permissionListener)
        Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
        Shizuku.addBinderDeadListener(binderDeadListener)
        updateStatus("Готово к поездке\nНажми «ПОЕХАЛИ»: включатся геолокация, точка доступа и трансляция координат.\nНажми «ПРИЕХАЛИ»: всё остановится.")
        requestRequiredRuntimePermissions()
        handleNotificationStopIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleNotificationStopIntent(intent)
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
            } else if (Shizuku.pingBinder()) {
                handleShizukuBinderReceived()
            }
        } else {
            updateStatus("Для автоматизации нужны разрешения Bluetooth, геолокации и уведомлений. Нажми «ПОЕХАЛИ», чтобы продолжить настройку.")
        }
    }

    override fun onResume() {
        super.onResume()
        if (::status.isInitialized) {
            setupBluetoothPicker()
            try {
                if (Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED && actions == null) {
                    bindPrivilegedService()
                }
            } catch (_: Exception) { }
        }
    }

    private fun missingRuntimePermissions(): Array<String> {
        val required = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            required += Manifest.permission.ACCESS_FINE_LOCATION
            required += Manifest.permission.ACCESS_COARSE_LOCATION
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) required += Manifest.permission.BLUETOOTH_CONNECT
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

    private fun handleShizukuBinderReceived() {
        if (!::status.isInitialized) return
        if (missingRuntimePermissions().isNotEmpty()) {
            updateStatus("Служба Shizuku найдена. Сначала разреши Bluetooth, геолокацию и уведомления.")
            return
        }
        try {
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                shizukuPermissionRequestInFlight = false
                updateStatus("Shizuku подключён. Доступ приложению выдан.")
                bindPrivilegedService()
            } else {
                requestShizukuPermission()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Could not check Shizuku permission", e)
            updateStatus("Shizuku найден, но не удалось проверить доступ. Нажми «ПОЕХАЛИ» и повтори запрос.")
        }
    }

    private fun requestShizukuPermission() {
        if (shizukuPermissionRequestInFlight) return
        if (!Shizuku.pingBinder()) {
            openShizukuManager()
            return
        }
        if (Shizuku.shouldShowRequestPermissionRationale()) {
            AlertDialog.Builder(this)
                .setTitle("Разреши доступ Shizuku")
                .setMessage("GSwitch Moto нужен доступ Shizuku, чтобы включать и выключать точку доступа и геолокацию. Разрешение выдаётся в диалоге Shizuku.")
                .setPositiveButton("Запросить доступ") { _, _ -> sendShizukuPermissionRequest() }
                .setNegativeButton("Позже", null)
                .show()
        } else {
            sendShizukuPermissionRequest()
        }
    }

    private fun sendShizukuPermissionRequest() {
        if (shizukuPermissionRequestInFlight) return
        shizukuPermissionRequestInFlight = true
        updateStatus("Запрашиваю доступ GSwitch Moto в Shizuku… Подтверди его в окне Shizuku.")
        try {
            Shizuku.requestPermission(SHIZUKU_REQUEST)
        } catch (e: Exception) {
            shizukuPermissionRequestInFlight = false
            Log.e(TAG, "Could not request Shizuku permission", e)
            updateStatus("Не удалось запросить доступ Shizuku. Открой Shizuku и проверь его службу.")
        }
    }

    private fun openShizukuManager() {
        val launchIntent = packageManager.getLaunchIntentForPackage(SHIZUKU_MANAGER_PACKAGE)
        if (launchIntent != null) {
            updateStatus("Открываю Shizuku. Запусти его службу, вернись сюда и нажми «ПОЕХАЛИ» ещё раз.")
            startActivity(launchIntent)
        } else {
            updateStatus("Shizuku не подключён. Открой Shizuku, запусти службу, затем вернись и нажми «ПОЕХАЛИ».")
        }
    }

    private fun requestMode(enable: Boolean) {
        try {
            pendingMode = enable
            if (!requestRequiredRuntimePermissions()) return
            if (!Shizuku.pingBinder()) {
                pendingMode = null
                openShizukuManager()
                return
            }
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                requestShizukuPermission()
                return
            }
            if (actions == null) {
                bindPrivilegedService()
                updateStatus("Подключаю системный сервис…")
                return
            }
            pendingMode = null
            runMode(enable)
        } catch (e: Exception) {
            Log.e(TAG, "Could not request mode", e)
            updateStatus("Shizuku: " + (e.message ?: "ошибка"))
        }
    }

    private fun bindPrivilegedService() {
        if (serviceBinding || actions != null) return
        try {
            serviceBinding = true
            Shizuku.bindUserService(serviceArgs, serviceConnection)
        } catch (e: Exception) {
            serviceBinding = false
            pendingMode = null
            Log.e(TAG, "Could not bind privileged service", e)
            updateStatus("Не удалось подключить привилегированный сервис Shizuku")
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
            val hotspotResult = service?.setHotspotEnabled(enable) ?: "Сервис Shizuku недоступен"
            val locationOk = service?.setLocationEnabled(enable) == true
            val coordinateApp = enable && hotspotResult == "Hotspot started" && service?.launchCoordinateApp() == true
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
        Shizuku.removeRequestPermissionResultListener(permissionListener)
        Shizuku.removeBinderReceivedListener(binderReceivedListener)
        Shizuku.removeBinderDeadListener(binderDeadListener)
        try { Shizuku.unbindUserService(serviceArgs, serviceConnection, false) } catch (_: Exception) {}
        worker.shutdownNow()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "GSwitchMoto"
        private const val SHIZUKU_REQUEST = 123
        private const val RUNTIME_PERMISSION_REQUEST = 413
        private const val SHIZUKU_MANAGER_PACKAGE = "moe.shizuku.privileged.api"
        const val ACTION_STOP_FROM_NOTIFICATION = "com.example.gswitchmoto.action.STOP_FROM_NOTIFICATION"
    }
}
