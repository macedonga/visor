package com.macedonga.visor.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/**
 * Whether [permission] is granted. On Android 11 and below the API 31 Bluetooth permissions do not
 * exist: connecting is covered by the legacy install-time BLUETOOTH permission, and a BLE scan
 * needs fine location instead of BLUETOOTH_SCAN.
 */
fun Context.allows(permission: String): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
        when (permission) {
            Manifest.permission.BLUETOOTH_CONNECT -> return true
            Manifest.permission.BLUETOOTH_SCAN ->
                return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        }
    }
    return checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
}
