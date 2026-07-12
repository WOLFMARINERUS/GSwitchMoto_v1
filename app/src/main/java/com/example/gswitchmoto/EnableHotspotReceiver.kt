package com.example.gswitchmoto

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
import android.widget.Toast

class EnableHotspotReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "EnableHotspotReceiver"
        private const val HELPER_PACKAGE = "com.arlosoft.macrodroid.connectivityhelper"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action

        when (action) {
            "com.example.gswitchmoto.ENABLE_HOTSPOT" -> {
                Log.d(TAG, "📡 Получен сигнал на включение точки доступа")
                enableHotspotViaHelper(context)
            }
            "com.example.gswitchmoto.DISABLE_HOTSPOT" -> {
                Log.d(TAG, "📡 Получен сигнал на выключение точки доступа")
                disableHotspotViaHelper(context)
            }
        }
    }

    private fun enableHotspotViaHelper(context: Context) {
        try {
            val pm = context.packageManager

            val isInstalled = try {
                pm.getPackageInfo(HELPER_PACKAGE, 0)
                true
            } catch (e: PackageManager.NameNotFoundException) {
                false
            }

            if (!isInstalled) {
                Log.e(TAG, "❌ Helper НЕ установлен")
                Toast.makeText(context, "MacroDroid Connectivity Helper не установлен", Toast.LENGTH_LONG).show()
                return
            }

            Log.d(TAG, "✅ Helper установлен")

            // Открываем Helper
            val intent = Intent(Intent.ACTION_MAIN)
            intent.setPackage(HELPER_PACKAGE)
            intent.addCategory(Intent.CATEGORY_LAUNCHER)
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

            if (intent.resolveActivity(pm) != null) {
                context.startActivity(intent)
                Log.d(TAG, "✅ Запущен Helper")
                Toast.makeText(context, "Включите точку доступа вручную в Helper", Toast.LENGTH_LONG).show()
            } else {
                Log.e(TAG, "❌ Не удалось запустить Helper")
                Toast.makeText(context, "Не удалось запустить Helper", Toast.LENGTH_LONG).show()
            }

        } catch (e: Exception) {
            Log.e(TAG, "❌ Ошибка", e)
        }
    }

    private fun disableHotspotViaHelper(context: Context) {
        try {
            val pm = context.packageManager

            val isInstalled = try {
                pm.getPackageInfo(HELPER_PACKAGE, 0)
                true
            } catch (e: PackageManager.NameNotFoundException) {
                false
            }

            if (!isInstalled) {
                Log.e(TAG, "❌ Helper НЕ установлен")
                return
            }

            // Открываем Helper
            val intent = Intent(Intent.ACTION_MAIN)
            intent.setPackage(HELPER_PACKAGE)
            intent.addCategory(Intent.CATEGORY_LAUNCHER)
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

            if (intent.resolveActivity(pm) != null) {
                context.startActivity(intent)
                Log.d(TAG, "✅ Запущен Helper для выключения")
                Toast.makeText(context, "Выключите точку доступа вручную в Helper", Toast.LENGTH_LONG).show()
            }

        } catch (e: Exception) {
            Log.e(TAG, "❌ Ошибка", e)
        }
    }
}