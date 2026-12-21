package com.example.gswitchmoto;

interface IPrivilegedActions {
    String setHotspotEnabled(boolean enabled);
    boolean setLocationEnabled(boolean enabled);
    boolean launchCoordinateApp();
    boolean stopCoordinateApp();
    String[] getBondedBluetoothDevices();
    boolean getWifiEnabled();
    boolean setWifiEnabled(boolean enabled);
    String[] getTetheredClients();
}
