package com.example.gswitchmoto

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class HotspotAccessibilityService : AccessibilityService() {

    companion object {
        private const val TAG = "HotspotAccessibility"
        var instance: HotspotAccessibilityService? = null
            private set
        var targetAction: String? = null
        private const val ACTION_ENABLE = "enable"
        private const val ACTION_DISABLE = "disable"
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event?.let {
            if (targetAction != null && it.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
                Log.d(TAG, "📱 Окно изменилось: ${it.packageName}")

                // Проверяем, что это окно настроек точки доступа
                if (it.packageName == "com.android.settings") {
                    val root = rootInActiveWindow
                    if (root != null) {
                        handleHotspotToggle(root)
                    }
                }
            }
        }
    }

    override fun onInterrupt() {
        Log.d(TAG, "Service interrupted")
        targetAction = null
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        Log.d(TAG, "✅ Accessibility Service подключен")

        serviceInfo = AccessibilityServiceInfo().apply {
            eventTypes = AccessibilityEvent.TYPES_ALL_MASK
            feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC
            notificationTimeout = 100
            flags = AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
                    AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
    }

    override fun onDestroy() {
        instance = null
        targetAction = null
        super.onDestroy()
    }

    private fun handleHotspotToggle(root: AccessibilityNodeInfo) {
        Log.d(TAG, "🔍 Поиск переключателя точки доступа...")

        // Ищем переключатель по тексту
        val searchTexts = listOf(
            "Точка доступа",
            "Точка доступа Wi-Fi",
            "Hotspot",
            "Wi-Fi hotspot",
            "Персональная точка доступа",
            "Модем",
            "Режим модема",
            "Персональный модем",
            "Wi-Fi точка доступа"
        )

        for (text in searchTexts) {
            val found = findAndToggleSwitch(root, text)
            if (found) {
                Log.d(TAG, "✅ Найден переключатель: $text")
                closeSettings()
                return
            }
        }

        // Если не нашли по тексту, ищем Switch по классу
        val found = findAndToggleSwitchByClass(root)
        if (found) {
            Log.d(TAG, "✅ Найден переключатель по классу")
            closeSettings()
            return
        }

        Log.e(TAG, "❌ Переключатель не найден")
        targetAction = null
    }

    private fun findAndToggleSwitch(node: AccessibilityNodeInfo, text: String): Boolean {
        val nodeText = node.text?.toString() ?: ""
        if (nodeText.contains(text, ignoreCase = true)) {
            // Ищем родительский Switch
            var parent = node.parent
            while (parent != null) {
                if (parent.className?.toString()?.contains("Switch", ignoreCase = true) == true) {
                    toggleSwitch(parent)
                    return true
                }
                parent = parent.parent
            }

            // Если это сам Switch
            if (node.className?.toString()?.contains("Switch", ignoreCase = true) == true) {
                toggleSwitch(node)
                return true
            }
        }

        // Рекурсивно проверяем дочерние узлы
        for (i in 0 until node.childCount) {
            val child = node.getChild(i)
            if (child != null) {
                if (findAndToggleSwitch(child, text)) {
                    return true
                }
            }
        }
        return false
    }

    private fun findAndToggleSwitchByClass(node: AccessibilityNodeInfo): Boolean {
        val className = node.className?.toString() ?: ""
        if (className.contains("Switch", ignoreCase = true)) {
            toggleSwitch(node)
            return true
        }

        for (i in 0 until node.childCount) {
            val child = node.getChild(i)
            if (child != null) {
                if (findAndToggleSwitchByClass(child)) {
                    return true
                }
            }
        }
        return false
    }

    private fun toggleSwitch(node: AccessibilityNodeInfo) {
        val isChecked = node.isChecked
        val targetChecked = targetAction == ACTION_ENABLE

        if (isChecked != targetChecked) {
            node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            Log.d(TAG, "✅ Переключатель ${if (targetChecked) "включен" else "выключен"}")
        } else {
            Log.d(TAG, "ℹ️ Переключатель уже в нужном состоянии")
        }

        targetAction = null
    }

    /**
     * Закрывает настройки после выполнения
     */
    private fun closeSettings() {
        try {
            // Эмулируем нажатие "Назад"
            performGlobalAction(GLOBAL_ACTION_BACK)
            Thread.sleep(500)
            performGlobalAction(GLOBAL_ACTION_BACK)
            Log.d(TAG, "✅ Настройки закрыты")
        } catch (e: Exception) {
            Log.e(TAG, "Ошибка закрытия настроек", e)
        }
    }

    fun isAccessibilityServiceEnabled(): Boolean {
        val enabledServices = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        )
        return enabledServices?.contains(packageName) == true
    }

    fun openAccessibilitySettings() {
        try {
            val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
        } catch (e: Exception) {
            Log.e(TAG, "Ошибка открытия настроек", e)
        }
    }

    /**
     * Открывает НАСТРОЙКИ ТОЧКИ ДОСТУПА (Hotspot)
     */
    fun openHotspotSettings() {
        try {
            // Правильный Intent для открытия настроек точки доступа
            val intent = Intent()
            intent.setClassName(
                "com.android.settings",
                "com.android.settings.TetherSettings"
            )
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
            Log.d(TAG, "✅ Открыты настройки точки доступа")
        } catch (e: Exception) {
            Log.e(TAG, "❌ Не удалось открыть TetherSettings", e)

            // Альтернативный способ
            try {
                val intent = Intent()
                intent.setClassName(
                    "com.android.settings",
                    "com.android.settings.Settings\$TetherSettingsActivity"
                )
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(intent)
                Log.d(TAG, "✅ Открыты настройки точки доступа (альтернативный)")
            } catch (e2: Exception) {
                Log.e(TAG, "❌ Альтернативный способ тоже не сработал", e2)

                // Ещё один способ через ACTION
                try {
                    val intent = Intent(Intent.ACTION_MAIN)
                    intent.setClassName("com.android.settings", "com.android.settings.wifi.WifiSettings")
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivity(intent)
                    Log.d(TAG, "✅ Открыты настройки Wi-Fi (будем искать Hotspot там)")
                } catch (e3: Exception) {
                    Log.e(TAG, "❌ Все способы открытия не сработали", e3)
                }
            }
        }
    }

    /**
     * Запускает действие через Accessibility
     */
    fun performHotspotAction(action: String) {
        targetAction = action
        openHotspotSettings()
        Log.d(TAG, "📡 Открыты настройки для ${if (action == ACTION_ENABLE) "включения" else "выключения"}")
    }
}