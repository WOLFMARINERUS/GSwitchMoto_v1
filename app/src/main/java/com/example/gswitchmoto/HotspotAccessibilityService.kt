package com.example.gswitchmoto

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class HotspotAccessibilityService : AccessibilityService() {

    companion object {
        private const val TAG = "GSwitchMoto"

        var instance: HotspotAccessibilityService? = null
            private set

        private const val ACTION_ENABLE = "enable"
        private const val ACTION_DISABLE = "disable"
    }

    private val handler = Handler(Looper.getMainLooper())

    @Volatile
    var lastActionSuccess: Boolean = false
        private set

    @Volatile
    private var isActionRunning: Boolean = false

    @Volatile
    private var targetEnable: Boolean = false

    private var attempts = 0
    private val maxAttempts = 25

    override fun onServiceConnected() {
        super.onServiceConnected()

        instance = this

        serviceInfo = AccessibilityServiceInfo().apply {
            eventTypes =
                AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
                        AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or
                        AccessibilityEvent.TYPE_VIEW_CLICKED or
                        AccessibilityEvent.TYPE_WINDOWS_CHANGED

            feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC

            notificationTimeout = 100

            flags =
                AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
                        AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }

        Log.d(TAG, "✅ HotspotAccessibilityService подключён")
    }

    override fun onDestroy() {
        super.onDestroy()

        if (instance == this) {
            instance = null
        }

        isActionRunning = false
        lastActionSuccess = false

        Log.d(TAG, "❌ HotspotAccessibilityService уничтожен")
    }

    override fun onInterrupt() {
        Log.w(TAG, "⚠️ HotspotAccessibilityService interrupted")
        isActionRunning = false
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!isActionRunning) return

        event?.let {
            Log.d(
                TAG,
                "📱 Accessibility event=${it.eventType}, package=${it.packageName}, class=${it.className}"
            )
        }

        /*
         * Не пытаемся обработать мгновенно.
         * Даём настройкам дорисоваться.
         */
        handler.removeCallbacks(actionRunnable)
        handler.postDelayed(actionRunnable, 500)
    }

    fun isAccessibilityServiceEnabled(): Boolean {
        return instance != null
    }

    /**
     * Главная функция, которую вызывает MainActivity.
     */
    fun performHotspotAction(action: String) {
        targetEnable = action == ACTION_ENABLE

        lastActionSuccess = false
        isActionRunning = true
        attempts = 0

        Log.d(
            TAG,
            "🔄 Accessibility action requested: ${if (targetEnable) "ENABLE" else "DISABLE"}"
        )

        openHotspotSettings()

        handler.removeCallbacks(actionRunnable)
        handler.postDelayed(actionRunnable, 1700)
    }

    /**
     * Открываем настройки hotspot несколькими способами.
     */
    private fun openHotspotSettings() {
        val intents = listOf(
            /*
             * Часто работает на AOSP/Pixel/Motorola.
             */
            Intent("android.settings.WIFI_TETHER_SETTINGS"),

            /*
             * Общий экран модема/раздачи.
             */
            Intent("android.settings.TETHER_SETTINGS"),

            /*
             * Некоторые прошивки.
             */
            Intent().setClassName(
                "com.android.settings",
                "com.android.settings.Settings\$TetherSettingsActivity"
            ),

            Intent().setClassName(
                "com.android.settings",
                "com.android.settings.TetherSettings"
            ),

            Intent().setClassName(
                "com.android.settings",
                "com.android.settings.Settings\$WifiTetherSettingsActivity"
            ),

            /*
             * Fallback.
             */
            Intent(Settings.ACTION_WIRELESS_SETTINGS),
            Intent(Settings.ACTION_SETTINGS)
        )

        var opened = false

        for (intent in intents) {
            try {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(intent)

                Log.d(TAG, "✅ Открыт экран настроек: action=${intent.action}, component=${intent.component}")

                opened = true
                break

            } catch (e: Exception) {
                Log.w(TAG, "Не удалось открыть настройки: action=${intent.action}, component=${intent.component}")
            }
        }

        if (!opened) {
            Log.e(TAG, "❌ Не удалось открыть настройки hotspot ни одним способом")
        }
    }

    /**
     * Повторная попытка найти и нажать нужный элемент.
     */
    private val actionRunnable = object : Runnable {
        override fun run() {
            if (!isActionRunning) return

            attempts++

            Log.d(
                TAG,
                "🔎 Accessibility попытка $attempts/$maxAttempts, targetEnable=$targetEnable"
            )

            val root = rootInActiveWindow

            if (root == null) {
                Log.w(TAG, "⚠️ rootInActiveWindow == null")

                retryOrFail()
                return
            }

            val screenText = collectText(root).lowercase()

            Log.d(TAG, "📄 Текст экрана: ${screenText.take(500)}")

            /*
             * Шаг 1.
             * Если мы на списке настроек, сначала нажимаем строку "Точка доступа Wi-Fi",
             * чтобы попасть внутрь экрана с реальным переключателем.
             */
            val clickedHotspotRow = clickHotspotRowIfNeeded(root, screenText)

            if (clickedHotspotRow) {
                Log.d(TAG, "➡️ Нажали строку hotspot, ждём экран с переключателем")
                handler.postDelayed(this, 1500)
                return
            }

            /*
             * Шаг 2.
             * Ищем и нажимаем реальный Switch/Checkable.
             */
            val switchHandled = trySetHotspotSwitch(root, targetEnable)

            if (switchHandled) {
                Log.d(TAG, "✅ Accessibility: переключатель обработан")

                lastActionSuccess = true
                isActionRunning = false

                closeSettingsLater()
                return
            }

            retryOrFail()
        }
    }

    private fun retryOrFail() {
        if (attempts >= maxAttempts) {
            Log.e(TAG, "❌ Accessibility не смог найти/нажать переключатель hotspot")

            lastActionSuccess = false
            isActionRunning = false
            return
        }

        handler.postDelayed(actionRunnable, 800)
    }

    /**
     * Если открыт общий экран "Точка доступа и модем",
     * нужно нажать строку "Точка доступа Wi-Fi", чтобы перейти к переключателю.
     */
    private fun clickHotspotRowIfNeeded(
        root: AccessibilityNodeInfo,
        screenText: String
    ): Boolean {
        /*
         * Если на экране уже есть явные признаки переключателя использования hotspot,
         * не кликаем по строке, а сразу ищем switch.
         */
        val alreadyOnHotspotDetailScreen = listOf(
            "использовать точку доступа",
            "use wi-fi hotspot",
            "use wifi hotspot",
            "wi-fi hotspot",
            "wifi hotspot",
            "точка доступа wi-fi",
            "точка доступа wifi"
        ).any { screenText.contains(it) }

        val switches = mutableListOf<AccessibilityNodeInfo>()
        collectSwitches(root, switches)

        if (alreadyOnHotspotDetailScreen && switches.isNotEmpty()) {
            Log.d(TAG, "ℹ️ Похоже, мы уже на экране hotspot с переключателем")
            return false
        }

        val rowTexts = listOf(
            "Точка доступа Wi-Fi",
            "Точка доступа WIFI",
            "Точка доступа",
            "Wi-Fi hotspot",
            "Wifi hotspot",
            "Hotspot",
            "Персональная точка доступа",
            "Режим модема",
            "Модем",
            "Hotspot & tethering",
            "Точка доступа и модем"
        )

        for (text in rowTexts) {
            val nodes = root.findAccessibilityNodeInfosByText(text)

            if (!nodes.isNullOrEmpty()) {
                Log.d(TAG, "🔎 Найдена строка '$text': ${nodes.size}")

                for (node in nodes) {
                    /*
                     * Не кликаем по заголовку экрана, если он не кликабельный.
                     * Ищем кликабельного родителя.
                     */
                    if (clickNodeOrParent(node)) {
                        Log.d(TAG, "✅ Кликнули по строке hotspot: $text")
                        return true
                    }
                }
            }
        }

        return false
    }

    /**
     * Ищем Switch/Checkable и приводим его к нужному состоянию.
     */
    private fun trySetHotspotSwitch(
        root: AccessibilityNodeInfo,
        enable: Boolean
    ): Boolean {
        val switches = mutableListOf<AccessibilityNodeInfo>()
        collectSwitches(root, switches)

        Log.d(TAG, "🔎 Найдено switch/checkable элементов: ${switches.size}")

        if (switches.isEmpty()) {
            return false
        }

        /*
         * Сначала ищем switch, который находится рядом с текстом hotspot.
         */
        val scored = switches.map { node ->
            node to getHotspotScore(node)
        }.sortedByDescending { it.second }

        for ((node, score) in scored) {
            try {
                val className = node.className?.toString() ?: ""
                val text = node.text?.toString() ?: ""
                val desc = node.contentDescription?.toString() ?: ""
                val context = collectContextText(node).take(300)

                Log.d(
                    TAG,
                    "Switch candidate: score=$score class=$className text=$text desc=$desc checked=${node.isChecked} enabled=${node.isEnabled} context=$context"
                )

            } catch (_: Exception) {
            }
        }

        /*
         * Берём сначала кандидатов с хорошим score.
         * Если таких нет — берём первый включённый switch.
         */
        val candidates = scored
            .filter { it.first.isEnabled }
            .let { list ->
                val withScore = list.filter { it.second > 0 }
                if (withScore.isNotEmpty()) withScore else list
            }

        for ((node, score) in candidates) {
            try {
                if (!node.isEnabled) continue

                /*
                 * Если состояние уже нужное — считаем успехом.
                 */
                if (node.isChecked == enable) {
                    Log.d(
                        TAG,
                        "✅ Переключатель уже в нужном состоянии. enable=$enable, score=$score"
                    )
                    return true
                }

                /*
                 * Если состояние не нужное — кликаем.
                 */
                if (clickNodeOrParent(node)) {
                    Log.d(
                        TAG,
                        "✅ Кликнули по переключателю hotspot. enable=$enable, oldChecked=${node.isChecked}, score=$score"
                    )

                    /*
                     * Небольшая задержка для применения.
                     */
                    handler.postDelayed({
                        Log.d(TAG, "ℹ️ После клика ждём применение состояния")
                    }, 500)

                    return true
                }

            } catch (e: Exception) {
                Log.w(TAG, "Ошибка обработки switch candidate", e)
            }
        }

        return false
    }

    /**
     * Собираем все Switch/CheckBox/checkable элементы.
     */
    private fun collectSwitches(
        node: AccessibilityNodeInfo?,
        result: MutableList<AccessibilityNodeInfo>
    ) {
        if (node == null) return

        try {
            val className = node.className?.toString() ?: ""

            val looksLikeSwitch =
                className.contains("Switch", ignoreCase = true) ||
                        className.contains("CheckBox", ignoreCase = true) ||
                        className.contains("CheckedTextView", ignoreCase = true)

            if (node.isCheckable || looksLikeSwitch) {
                result.add(node)
            }

            for (i in 0 until node.childCount) {
                collectSwitches(node.getChild(i), result)
            }

        } catch (e: Exception) {
            Log.w(TAG, "Ошибка обхода дерева Accessibility", e)
        }
    }

    /**
     * Оцениваем, насколько Switch похож на переключатель hotspot.
     */
    private fun getHotspotScore(node: AccessibilityNodeInfo): Int {
        val context = collectContextText(node).lowercase()

        var score = 0

        val strongKeywords = listOf(
            "использовать точку доступа",
            "точка доступа wi-fi",
            "точка доступа wifi",
            "wi-fi hotspot",
            "wifi hotspot",
            "use wi-fi hotspot",
            "use wifi hotspot"
        )

        val weakKeywords = listOf(
            "точка доступа",
            "hotspot",
            "модем",
            "tether"
        )

        for (keyword in strongKeywords) {
            if (context.contains(keyword)) {
                score += 10
            }
        }

        for (keyword in weakKeywords) {
            if (context.contains(keyword)) {
                score += 3
            }
        }

        return score
    }

    /**
     * Собираем текст вокруг node: сам node, родители и их дети.
     */
    private fun collectContextText(node: AccessibilityNodeInfo?): String {
        if (node == null) return ""

        val builder = StringBuilder()

        var current: AccessibilityNodeInfo? = node
        var depth = 0

        while (current != null && depth < 5) {
            builder.append(" ")
            builder.append(collectText(current))

            current = current.parent
            depth++
        }

        return builder.toString()
    }

    /**
     * Собираем весь текст под node.
     */
    private fun collectText(node: AccessibilityNodeInfo?): String {
        if (node == null) return ""

        val builder = StringBuilder()

        try {
            val text = node.text?.toString()
            val desc = node.contentDescription?.toString()

            if (!text.isNullOrBlank()) {
                builder.append(text).append(" ")
            }

            if (!desc.isNullOrBlank()) {
                builder.append(desc).append(" ")
            }

            for (i in 0 until node.childCount) {
                builder.append(collectText(node.getChild(i))).append(" ")
            }

        } catch (_: Exception) {
        }

        return builder.toString()
    }

    /**
     * Кликаем по node или по его кликабельному родителю.
     */
    private fun clickNodeOrParent(node: AccessibilityNodeInfo?): Boolean {
        if (node == null) return false

        var current: AccessibilityNodeInfo? = node
        var depth = 0

        while (current != null && depth < 8) {
            try {
                val className = current.className?.toString() ?: ""
                val text = current.text?.toString() ?: ""
                val desc = current.contentDescription?.toString() ?: ""

                Log.d(
                    TAG,
                    "CLICK candidate depth=$depth class=$className text=$text desc=$desc clickable=${current.isClickable} enabled=${current.isEnabled}"
                )

                if (current.isEnabled && current.isClickable) {
                    val clicked = current.performAction(AccessibilityNodeInfo.ACTION_CLICK)

                    Log.d(
                        TAG,
                        "CLICK result=$clicked class=$className text=$text desc=$desc"
                    )

                    if (clicked) {
                        return true
                    }
                }

            } catch (e: Exception) {
                Log.w(TAG, "Ошибка клика по node", e)
            }

            current = current.parent
            depth++
        }

        return false
    }

    /**
     * Закрываем настройки не сразу, а после небольшой паузы.
     */
    private fun closeSettingsLater() {
        handler.postDelayed({
            try {
                performGlobalAction(GLOBAL_ACTION_BACK)
                Log.d(TAG, "⬅️ Back 1")
            } catch (e: Exception) {
                Log.w(TAG, "Не удалось нажать Back 1", e)
            }
        }, 1800)

        handler.postDelayed({
            try {
                performGlobalAction(GLOBAL_ACTION_BACK)
                Log.d(TAG, "⬅️ Back 2")
            } catch (e: Exception) {
                Log.w(TAG, "Не удалось нажать Back 2", e)
            }
        }, 2300)
    }
}
