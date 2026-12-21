package com.example.gswitchmoto

import android.content.Context
import android.os.Build
import android.util.Log
import androidx.annotation.Keep
import java.lang.reflect.Proxy as ReflectProxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@Keep
class PrivilegedUserService @Keep constructor(private val context: Context) : IPrivilegedActions.Stub() {
    init {
        Log.i(TAG, "Privileged service created uid=" + android.os.Process.myUid())
    }

    override fun setLocationEnabled(enabled: Boolean): Boolean {
        return try {
            val process = Runtime.getRuntime().exec(
                arrayOf("cmd", "location", "set-location-enabled", enabled.toString(), "--user", "current")
            )
            process.waitFor() == 0
        } catch (e: Exception) {
            Log.e(TAG, "Could not change location switch", e)
            false
        }
    }

    override fun launchCoordinateApp(): Boolean {
        return try {
            // GNSS Share exposes a START receiver that starts its foreground
            // server without leaving its configuration activity on screen.
            val process = Runtime.getRuntime().exec(arrayOf(
                "am", "broadcast", "-a", "dezz.gnssshare.server.START",
                "-n", "dezz.gnssshare.server/.BroadcastsReceiver"
            ))
            val exitCode = process.waitFor()
            if (exitCode == 0) {
                Runtime.getRuntime().exec(arrayOf("am", "start", "-a", "android.intent.action.MAIN", "-c", "android.intent.category.HOME")).waitFor()
            }
            exitCode == 0
        } catch (e: Exception) {
            Log.e(TAG, "Could not launch GNSS Share", e)
            false
        }
    }

    override fun stopCoordinateApp(): Boolean {
        return try {
            val process = Runtime.getRuntime().exec(arrayOf(
                "am", "broadcast", "-a", "dezz.gnssshare.server.STOP",
                "-n", "dezz.gnssshare.server/.BroadcastsReceiver"
            ))
            process.waitFor() == 0
        } catch (e: Exception) {
            Log.e(TAG, "Could not stop GNSS Share", e)
            false
        }
    }

    override fun getTetheredClients(): Array<String> {
        return try {
            val process = Runtime.getRuntime().exec(arrayOf("dumpsys", "tethering"))
            val output = process.inputStream.bufferedReader().use { it.readText() }
            process.waitFor()
            val section = output.substringAfter("Client Information:", "").substringBefore("IPv4 Upstream Indices:")
            val clients = Regex("(?i)client:\\s*/([^\\s]+)\\s+\\(([0-9a-f]{2}(?::[0-9a-f]{2}){5})\\)").findAll(section)
            clients.mapNotNull { match ->
                val ip = match.groupValues[1]
                val mac = match.groupValues[2].uppercase()
                val ping = Runtime.getRuntime().exec(arrayOf("ping", "-c", "1", "-W", "1", ip))
                val reachable = ping.waitFor() == 0
                if (reachable) mac else null
            }.distinct().toList().toTypedArray()
        } catch (e: Exception) { Log.e(TAG, "Could not read live tether clients", e); emptyArray() }
    }

    override fun getWifiEnabled(): Boolean {
        return try {
            val shell = context.createPackageContext("com.android.shell", Context.CONTEXT_INCLUDE_CODE or Context.CONTEXT_IGNORE_SECURITY)
            (shell.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager).isWifiEnabled
        } catch (e: Exception) { Log.e(TAG, "Could not read Wi-Fi state", e); false }
    }

    override fun setWifiEnabled(enabled: Boolean): Boolean {
        return try {
            val process = Runtime.getRuntime().exec(arrayOf("svc", "wifi", if (enabled) "enable" else "disable"))
            if (process.waitFor() != 0) return false
            val deadline = System.currentTimeMillis() + 8000
            while (System.currentTimeMillis() < deadline) {
                if (getWifiEnabled() == enabled) return true
                Thread.sleep(250)
            }
            false
        } catch (e: Exception) {
            Log.e(TAG, "Could not change Wi-Fi state", e)
            false
        }
    }

    override fun getBondedBluetoothDevices(): Array<String> {
        return try {
            val adapter = android.bluetooth.BluetoothAdapter.getDefaultAdapter()
            adapter?.bondedDevices?.map { "${it.name ?: "Bluetooth"}|${it.address}" }?.toTypedArray() ?: emptyArray()
        } catch (e: Exception) {
            Log.e(TAG, "Could not read paired Bluetooth devices", e)
            emptyArray()
        }
    }

    override fun setHotspotEnabled(enabled: Boolean): String {
        if (Build.VERSION.SDK_INT < 36) return "Android API 36 or newer is required"
        return try {
            val managerClass = Class.forName("android.net.TetheringManager")
            val requestClass = Class.forName("android.net.TetheringManager\$TetheringRequest")
            val builderClass = Class.forName("android.net.TetheringManager\$TetheringRequest\$Builder")
            val callbackName = if (enabled) "StartTetheringCallback" else "StopTetheringCallback"
            val callbackClass = Class.forName("android.net.TetheringManager\$" + callbackName)
            val type = managerClass.getField("TETHERING_WIFI").getInt(null)
            val builder = builderClass.getConstructor(Int::class.javaPrimitiveType).newInstance(type)
            val request = builderClass.getMethod("build").invoke(builder)
            // Tethering validates callerPkg against the Binder UID. The UserService
            // has shell UID, so use the matching Shell package context.
            val shellContext = context.createPackageContext(
                "com.android.shell",
                Context.CONTEXT_INCLUDE_CODE or Context.CONTEXT_IGNORE_SECURITY
            )
            val opPackageField = shellContext.javaClass.getDeclaredField("mOpPackageName")
            opPackageField.isAccessible = true
            opPackageField.set(shellContext, "com.android.shell")
            val attributionBuilderClass = Class.forName("android.content.AttributionSource\$Builder")
            val attributionBuilder = attributionBuilderClass
                .getConstructor(Int::class.javaPrimitiveType)
                .newInstance(android.os.Process.myUid())
            attributionBuilderClass.getMethod("setPackageName", String::class.java)
                .invoke(attributionBuilder, "com.android.shell")
            val attributionSource = attributionBuilderClass.getMethod("build").invoke(attributionBuilder)
            val attributionField = shellContext.javaClass.getDeclaredField("mAttributionSource")
            attributionField.isAccessible = true
            attributionField.set(shellContext, attributionSource)
            val opPackage = shellContext.javaClass.getMethod("getOpPackageName").invoke(shellContext)
            Log.i(TAG, "Tethering context package=" + shellContext.packageName + " opPackage=" + opPackage)
            val manager = shellContext.getSystemService("tethering")
                ?: return "Android tethering service is unavailable"

            val result = AtomicReference(if (enabled) "Не дождался подтверждения запуска точки доступа" else "Точка доступа выключена.")
            val latch = CountDownLatch(1)
            val callback = ReflectProxy.newProxyInstance(callbackClass.classLoader, arrayOf(callbackClass)) { _, method, args ->
                when (method.name) {
                    "onTetheringStarted" -> result.set("Hotspot started")
                    "onTetheringStopped" -> result.set("Hotspot stopped")
                    "onTetheringFailed" -> {
                        val code = args?.firstOrNull()?.toString() ?: "?"
                        result.set(if (!enabled) "Hotspot stopped" else "Android отклонил запуск точки доступа, код $code")
                    }
                }
                latch.countDown()
                null
            }
            val methodName = if (enabled) "startTethering" else "stopTethering"
            managerClass.getMethod(methodName, requestClass, Executor::class.java, callbackClass)
                .invoke(manager, request, Executor { it.run() }, callback)
            if (!latch.await(12, TimeUnit.SECONDS)) {
                // Android 17 can complete stopTethering without delivering the
                // stop callback. The API call was accepted; report the desired
                // off state instead of exposing an internal callback timeout.
                if (!enabled) "Hotspot stopped" else "Не дождался подтверждения запуска точки доступа"
            } else result.get()
        } catch (e: Exception) {
            Log.e(TAG, "Could not change Wi-Fi tethering", e)
            "Tethering failed: " + (e.cause?.message ?: e.message)
        }
    }

    companion object {
        private const val TAG = "GSwitchMotoPrivileged"
    }
}
