package com.macedonga.visor.core.media

import android.annotation.SuppressLint
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Whether a call, or another app, listens through a Bluetooth headset now. It does not say which headset: the glasses can
 * go by two addresses and any name.
 */
@SuppressLint("MissingPermission")
internal suspend fun headsetMicTaken(context: Context): Boolean {
    val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: return false
    val ready = CompletableDeferred<BluetoothProfile>()
    val held = AtomicReference<BluetoothProfile>()
    val listener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            held.set(proxy)
            if (!ready.complete(proxy)) adapter.closeProfileProxy(profile, proxy)
        }

        override fun onServiceDisconnected(profile: Int) = Unit
    }
    return try {
        if (!adapter.getProfileProxy(context, listener, BluetoothProfile.HEADSET)) return false
        val headset = withTimeoutOrNull(1_000) { ready.await() } as? BluetoothHeadset ?: return false
        headset.connectedDevices.any(headset::isAudioConnected)
    } catch (_: SecurityException) {
        false
    } finally {
        // One that comes only now finds this cancelled, and is closed above.
        ready.cancel()
        held.get()?.let { adapter.closeProfileProxy(BluetoothProfile.HEADSET, it) }
    }
}
