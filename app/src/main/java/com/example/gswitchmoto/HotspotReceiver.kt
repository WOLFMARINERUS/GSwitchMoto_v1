package com.example.gswitchmoto

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

class HotspotReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "HotspotReceiver"
    }

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            "com.example.gswitchmoto.TOGGLE_HOTSPOT",
            "com.example.gswitchmoto.HOTSPOT_ON" -> {
                Log.d(TAG, "📡 Получен сигнал на включение точки доступа")
                // Здесь можно вызвать метод включения
            }
            "com.example.gswitchmoto.HOTSPOT_OFF" -> {
                Log.d(TAG, "📡 Получен сигнал на выключение точки доступа")
            }
        }
    }
}