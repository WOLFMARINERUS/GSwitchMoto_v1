package com.example.gswitchmoto

import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

class BluetoothReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "BluetoothReceiver"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action

        when (action) {
            BluetoothDevice.ACTION_ACL_CONNECTED -> {
                Log.d(TAG, "🔵 Bluetooth подключен")
                val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                device?.let {
                    Log.d(TAG, "Устройство: ${it.name} (${it.address})")
                    enableHotspot(context)
                } ?: run {
                    Log.e(TAG, "Не удалось получить устройство")
                }
            }

            BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                Log.d(TAG, "🔴 Bluetooth отключен")
            }
        }
    }

    private fun enableHotspot(context: Context) {
        try {
            val intent = Intent("com.example.gswitchmoto.ENABLE_HOTSPOT")
            intent.setPackage(context.packageName)
            context.sendBroadcast(intent)
            Log.d(TAG, "✅ Отправлен сигнал на включение точки доступа")
        } catch (e: Exception) {
            Log.e(TAG, "❌ Ошибка", e)
        }
    }
}