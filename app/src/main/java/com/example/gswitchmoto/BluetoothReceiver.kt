package com.example.gswitchmoto

import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build

class BluetoothReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != BluetoothDevice.ACTION_ACL_CONNECTED && intent.action != BluetoothDevice.ACTION_ACL_DISCONNECTED) return
        val device = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java) else @Suppress("DEPRECATION") intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        val address = try { device?.address } catch (_: SecurityException) { null } ?: return
        val prefs = context.getSharedPreferences("automation", Context.MODE_PRIVATE)
        if (prefs.getString("selected", "") != address) return
        if (!prefs.getBoolean("bluetooth_auto", true)) return
        val enable = intent.action == BluetoothDevice.ACTION_ACL_CONNECTED
        val serviceIntent = Intent(context, BluetoothAutomationService::class.java).putExtra("enable", enable)
        if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(serviceIntent) else context.startService(serviceIntent)
    }
}
