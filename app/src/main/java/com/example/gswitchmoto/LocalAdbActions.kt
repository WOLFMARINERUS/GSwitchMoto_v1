package com.example.gswitchmoto

/** The existing privileged action contract, backed by the local Wireless ADB session. */
class LocalAdbActions(private val adb: LocalAdbManager) : IPrivilegedActions.Stub() {
    override fun setHotspotEnabled(enabled: Boolean): String = adb.runPrivilegedAction("hotspot", if (enabled) "on" else "off")
    override fun setLocationEnabled(enabled: Boolean): Boolean = adb.runPrivilegedAction("location", if (enabled) "on" else "off").trim() == "true"
    override fun launchCoordinateApp(): Boolean = adb.runPrivilegedAction("gnss-start").trim() == "true"
    override fun stopCoordinateApp(): Boolean = adb.runPrivilegedAction("gnss-stop").trim() == "true"
    override fun getBondedBluetoothDevices(): Array<String> = lines("bluetooth")
    override fun getWifiEnabled(): Boolean = adb.runPrivilegedAction("wifi-get").trim() == "true"
    override fun setWifiEnabled(enabled: Boolean): Boolean = adb.runPrivilegedAction("wifi-set", if (enabled) "on" else "off").trim() == "true"
    override fun getTetheredClients(): Array<String> = lines("clients")

    private fun lines(action: String): Array<String> = adb.runPrivilegedAction(action)
        .lineSequence().map(String::trim).filter(String::isNotEmpty).toList().toTypedArray()
}
