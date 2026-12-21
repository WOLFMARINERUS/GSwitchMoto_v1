package com.example.gswitchmoto

import android.content.Context
import android.os.Looper
import androidx.annotation.Keep

/** Entry point loaded by app_process under the ADB shell UID. */
@Keep
object ShellActionRunner {
    @JvmStatic
    @Keep
    fun main(args: Array<String>) {
        try {
            if (Looper.myLooper() == null) Looper.prepare()
            val activityThread = Class.forName("android.app.ActivityThread")
            val thread = activityThread.getDeclaredMethod("systemMain").invoke(null)
            val getContext = activityThread.getDeclaredMethod("getSystemContext").apply { isAccessible = true }
            val context = getContext.invoke(thread) as Context
            val actions = PrivilegedUserService(context)
            val result = when (args.firstOrNull()) {
                "hotspot" -> actions.setHotspotEnabled(args.getOrNull(1) == "on")
                "location" -> actions.setLocationEnabled(args.getOrNull(1) == "on").toString()
                "gnss-start" -> actions.launchCoordinateApp().toString()
                "gnss-stop" -> actions.stopCoordinateApp().toString()
                "wifi-get" -> actions.getWifiEnabled().toString()
                "wifi-set" -> actions.setWifiEnabled(args.getOrNull(1) == "on").toString()
                "clients" -> actions.getTetheredClients().joinToString("\n")
                "bluetooth" -> actions.getBondedBluetoothDevices().joinToString("\n")
                else -> "Unknown action"
            }
            println(result)
        } catch (e: Throwable) {
            System.err.println("GSwitch shell action failed: ${e.cause?.message ?: e.message}")
            e.printStackTrace(System.err)
        }
    }
}
