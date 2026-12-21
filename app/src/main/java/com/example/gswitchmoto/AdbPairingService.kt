package com.example.gswitchmoto

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import java.util.concurrent.Future
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class AdbPairingService : Service() {
    private val worker = Executors.newCachedThreadPool { task ->
        Thread(task, "GSwitch-AdbPair").apply { isDaemon = true }
    }
    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var nsd: NsdManager
    private var discovery: NsdManager.DiscoveryListener? = null
    @Volatile private var pairingHost = "127.0.0.1"
    @Volatile private var pairingPort = 0
    @Volatile private var resolving = false
    @Volatile private var discoveryAttempts = 0

    override fun onCreate() {
        super.onCreate()
        nsd = getSystemService(NsdManager::class.java)
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_PAIR) {
            val code = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(KEY_CODE)?.toString()
                ?: intent.getStringExtra(EXTRA_CODE).orEmpty()
            getSystemService(NotificationManager::class.java).cancel(PAIRING_PROMPT_NOTIFICATION_ID)
            startForeground(NOTIFICATION_ID, notification("Получаю адрес сопряжения Android…"))
            startDiscovery()
            pair(code, startId)
            return START_NOT_STICKY
        }
        startForeground(
            NOTIFICATION_ID,
            notification("Открой сопряжение по коду Android — поле ввода уже доступно в этом уведомлении.")
        )
        // Make the inline reply available immediately. mDNS discovery can take
        // a moment on some Motorola builds, but that should not hide the input.
        showPairingPromptNotification("Открой в Android «Сопряжение по коду», затем введи код здесь.")
        startDiscovery()
        return START_NOT_STICKY
    }

    private fun startDiscovery() {
        if (discovery != null) return
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {
                discoveryAttempts = 0
            }
            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (!serviceInfo.serviceType.startsWith(PAIRING_SERVICE_TYPE) || resolving) return
                resolving = true
                try {
                    nsd.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                            resolving = false
                            Log.w(TAG, "Could not resolve ADB pairing service: $errorCode")
                        }

                        override fun onServiceResolved(resolved: NsdServiceInfo) {
                            resolving = false
                            pairingHost = resolved.host?.hostAddress ?: "127.0.0.1"
                            pairingPort = resolved.port
                            Log.i(TAG, "Resolved ADB pairing endpoint ${pairingHost}:${pairingPort}")
                            updateNotification("Порт сопряжения найден. Введи код из окна Android в верхнее уведомление GSwitch Moto.")
                            showPairingPromptNotification()
                        }
                    })
                } catch (e: Exception) {
                    resolving = false
                    Log.w(TAG, "ADB mDNS resolve failed", e)
                }
            }
            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                if (pairingPort == serviceInfo.port) {
                    pairingPort = 0
                    pairingHost = "127.0.0.1"
                    updateNotification("Ищу локальную службу сопряжения…")
                }
            }
            override fun onDiscoveryStopped(serviceType: String) { discovery = null }
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.e(TAG, "ADB pairing discovery failed: $errorCode")
                discovery = null
                if (discoveryAttempts++ < MAX_DISCOVERY_RETRIES) {
                    updateNotification("Поиск адреса сопряжения повторяется…")
                    mainHandler.postDelayed({ startDiscovery() }, DISCOVERY_RETRY_DELAY_MS)
                } else {
                    showPairingPromptNotification("Не удалось автоматически найти адрес. Оставь экран кода открытым и нажми «Ввести код» ещё раз.")
                }
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.w(TAG, "ADB pairing discovery could not stop: $errorCode")
            }
        }
        discovery = listener
        nsd.discoverServices(PAIRING_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
    }

    private fun pair(code: String, startId: Int) {
        if (code.length != 6 || code.any { !it.isDigit() }) {
            val message = "Нужен шестизначный код из окна Android. Попробуй ещё раз."
            showPairingPromptNotification(message)
            postPairingResult(false, "Код не принят. Проверь его и введи ещё раз.")
            return
        }
        updateNotification("Получаю адрес сопряжения Android…")
        val completed = AtomicBoolean(false)
        val codeAccepted = AtomicBoolean(false)
        val futureRef = AtomicReference<Future<*>?>()
        val timeout = Runnable {
            if (completed.compareAndSet(false, true)) {
                futureRef.get()?.cancel(true)
                Log.e(TAG, "Local ADB pairing timed out")
                val message = if (codeAccepted.get()) {
                    "Код принят Android, но ADB не успел подключиться. Оставь беспроводную отладку включённой и попробуй снова."
                } else {
                    "Android не ответил на запрос сопряжения. Открой новое окно с кодом и повтори попытку."
                }
                finishPairing(false, message, startId)
            }
        }
        mainHandler.postDelayed(timeout, PAIRING_TIMEOUT_MS)
        val future = worker.submit {
            val result = runCatching {
                val endpointDeadline = System.currentTimeMillis() + ENDPOINT_WAIT_MS
                var port = pairingPort
                while (port == 0 && System.currentTimeMillis() < endpointDeadline) {
                    if (Thread.currentThread().isInterrupted) throw InterruptedException("Поиск адреса сопряжения отменён")
                    Thread.sleep(250)
                    port = pairingPort
                }
                check(port != 0) { "Порт сопряжения Android не найден. Открой новое окно кода и повтори." }
                val host = pairingHost
                mainHandler.post { updateNotification("Сопрягаю встроенный ADB…") }
                val adb = LocalAdbManager.get(this)
                // Use the address advertised by Android's pairing service. On
                // Motorola, the pairing socket is bound to the Wi-Fi address,
                // so loopback returns ECONNREFUSED even though the code is valid.
                adb.pairWithCode(host, port, code)
                codeAccepted.set(true)
                mainHandler.post { updateNotification("Код принят. Подключаю встроенный ADB…") }
                val connectionDeadline = System.currentTimeMillis() + CONNECTION_RETRY_WINDOW_MS
                var connected = false
                while (!connected && System.currentTimeMillis() < connectionDeadline) {
                    if (Thread.currentThread().isInterrupted) throw InterruptedException("Проверка сопряжения отменена")
                    connected = runCatching { adb.connectToLocalAdb() }
                        .onFailure { Log.d(TAG, "ADB connect retry failed: ${it.message}") }
                        .getOrDefault(false)
                    if (!connected) Thread.sleep(CONNECTION_RETRY_INTERVAL_MS)
                }
                check(connected) { "Код принят Android, но ADB пока не подключился" }
                true
            }
            mainHandler.post {
                if (!completed.compareAndSet(false, true)) return@post
                mainHandler.removeCallbacks(timeout)
                if (result.isSuccess && result.getOrDefault(false)) {
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY_PAIRED, true).apply()
                    finishPairing(true, "Встроенная отладка подключена и готова к работе.", startId)
                } else {
                    val error = result.exceptionOrNull()?.message.orEmpty()
                    val message = when {
                        codeAccepted.get() -> "Код принят Android, но ADB не успел подключиться. Оставь беспроводную отладку включённой и попробуй снова."
                        error.contains("ECONNREFUSED", ignoreCase = true) || error.contains("connect failed", ignoreCase = true) ->
                            "Не удалось связаться со службой сопряжения Android. Проверь Wi-Fi и открой новое окно с кодом."
                        else -> "Android не подтвердил код сопряжения. Возможно, он истёк: открой новое окно и введи свежий код."
                    }
                    Log.e(TAG, "Local ADB pairing failed: $message", result.exceptionOrNull())
                    finishPairing(false, message, startId)
                }
            }
        }
        futureRef.set(future)
    }

    private fun finishPairing(success: Boolean, message: String, startId: Int) {
        stopDiscovery()
        stopForeground(STOP_FOREGROUND_REMOVE)
        getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
        getSystemService(NotificationManager::class.java).cancel(PAIRING_PROMPT_NOTIFICATION_ID)
        postPairingResult(success, message)
        returnToApp()
        stopSelf(startId)
    }

    private fun returnToApp() {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        runCatching { startActivity(intent) }
            .onFailure { Log.w(TAG, "Could not return to GSwitch Moto automatically", it) }
    }

    private fun postPairingResult(success: Boolean, message: String) {
        val notification = NotificationCompat.Builder(this, RESULT_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_status)
            .setContentTitle(if (success) "Отладка подключена" else "Подключение не удалось")
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setTimeoutAfter(RESULT_NOTIFICATION_TIMEOUT_MS)
            .setContentIntent(appPendingIntent())
            .build()
        getSystemService(NotificationManager::class.java).notify(RESULT_NOTIFICATION_ID, notification)
    }

    private fun appPendingIntent(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        return PendingIntent.getActivity(
            this,
            RESULT_NOTIFICATION_ID,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun notification(text: String) = NotificationCompat.Builder(this, CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_notification_status)
        .setContentTitle("GSwitch Moto · встроенная отладка")
        .setContentText(text)
        .setStyle(NotificationCompat.BigTextStyle().bigText(text))
        .setOngoing(true)
        .setOnlyAlertOnce(false)
        .build()

    private fun showPairingPromptNotification(message: String = "Код показан в окне «Сопряжение по коду» Android. Нажми «Ввести код» сверху, чтобы открыть поле.") {
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_status)
            .setContentTitle("GSwitch Moto · код сопряжения")
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setAutoCancel(false)
            .setOnlyAlertOnce(false)
            .addAction(pairingAction())
            .build()
        getSystemService(NotificationManager::class.java).notify(PAIRING_PROMPT_NOTIFICATION_ID, notification)
    }

    private fun pairingAction() = NotificationCompat.Action.Builder(
        android.R.drawable.ic_menu_send, "Ввести код", pairPendingIntent()
    )
        .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
        .addRemoteInput(RemoteInput.Builder(KEY_CODE).setLabel("Введите 6-значный код").build())
        .build()

    private fun pairPendingIntent(): PendingIntent {
        val intent = Intent(this, AdbPairingService::class.java).setAction(ACTION_PAIR)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        return PendingIntent.getService(this, 7, intent, flags)
    }

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(text))
    }

    private fun createChannel() {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Встроенная отладка", NotificationManager.IMPORTANCE_HIGH)
                .apply {
                    description = "Сопряжение со встроенной беспроводной отладкой"
                    setSound(null, null)
                    setShowBadge(false)
                }
        )
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(RESULT_CHANNEL_ID, "Результат сопряжения", NotificationManager.IMPORTANCE_HIGH)
                .apply {
                    description = "Короткие сообщения об успешном или неудачном сопряжении"
                    setShowBadge(false)
                }
        )
    }

    private fun stopDiscovery() {
        discovery?.let { listener -> runCatching { nsd.stopServiceDiscovery(listener) } }
        discovery = null
    }

    override fun onDestroy() {
        stopDiscovery()
        worker.shutdownNow()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_START = "com.example.gswitchmoto.action.START_LOCAL_ADB_PAIRING"
        const val ACTION_PAIR = "com.example.gswitchmoto.action.PAIR_LOCAL_ADB"
        const val ACTION_SUBMIT_CODE = "com.example.gswitchmoto.action.SUBMIT_ADB_PAIRING_CODE"
        const val EXTRA_CODE = "adb_pairing_code_extra"
        const val KEY_CODE = "adb_pairing_code"
        private const val CHANNEL_ID = "local_adb_pairing_v2"
        private const val NOTIFICATION_ID = 3107
        private const val PAIRING_PROMPT_NOTIFICATION_ID = 3109
        private const val RESULT_CHANNEL_ID = "local_adb_result_v1"
        private const val RESULT_NOTIFICATION_ID = 3108
        private const val RESULT_NOTIFICATION_TIMEOUT_MS = 7_000L
        private const val PAIRING_TIMEOUT_MS = 90_000L
        private const val ENDPOINT_WAIT_MS = 20_000L
        private const val CONNECTION_RETRY_WINDOW_MS = 60_000L
        private const val CONNECTION_RETRY_INTERVAL_MS = 1_000L
        private const val DISCOVERY_RETRY_DELAY_MS = 1_500L
        private const val MAX_DISCOVERY_RETRIES = 12
        private const val PAIRING_SERVICE_TYPE = "_adb-tls-pairing._tcp."
        const val PREFS = "local_adb"
        const val KEY_PAIRED = "paired"
        private const val TAG = "GSwitchLocalAdb"
    }
}
