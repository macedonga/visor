package com.macedonga.visor.core.transport

import android.annotation.SuppressLint
import android.bluetooth.BluetoothSocket
import java.io.IOException
import java.util.Timer
import java.util.TimerTask
import java.util.concurrent.atomic.AtomicBoolean

/** Connects, or closes the socket after [millis], which ends the wait. */
@SuppressLint("MissingPermission")
internal fun BluetoothSocket.connectWithin(millis: Long) {
    // Whoever flips [settled] first wins: the timer closes the socket only if it gets there before the connect ends.
    val settled = AtomicBoolean(false)
    val timedOut = AtomicBoolean(false)
    val watchdog = Timer(true).apply {
        schedule(object : TimerTask() {
            override fun run() {
                if (!settled.compareAndSet(false, true)) return
                timedOut.set(true)
                runCatching { close() }
            }
        }, millis)
    }
    try {
        connect()
        if (!settled.compareAndSet(false, true)) throw IOException("the watchdog closed the socket")
    } catch (error: IOException) {
        runCatching { close() }
        throw if (timedOut.get()) IOException("no answer in ${millis / 1000} s", error) else error
    } finally {
        watchdog.cancel()
    }
}
