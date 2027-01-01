package com.macedonga.visor.core.transport
import android.os.Build

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/** The service class UUID the glasses publish in SDP, SDP attribute 0x0001. SDP maps it to RFCOMM channel 7. */
val META_RFCOMM_SERVICE_UUID: UUID = UUID.fromString("8b0d2687-42a4-44cb-9436-fba3b9b96de2")

/** The byte pipe under AirShield, over Bluetooth Classic RFCOMM. */
class BluetoothRfcommTransport(
    private val context: Context,
    private val address: String,
    private val wireLog: WireLog? = null,
) : Transport {

    @Volatile
    private var socket: BluetoothSocket? = null

    // The socket of a connect under way: closing it is what ends the wait.
    @Volatile
    private var opening: BluetoothSocket? = null

    @Volatile
    private var stream: SduStream? = null

    /** Counts closes, so a connect that was in flight when one happened does not undo it. */
    private val closes = AtomicInteger(0)

    // Every radio call below catches SecurityException.
    @SuppressLint("MissingPermission")
    override suspend fun connect() {
        val before = closes.get()
        withContext(Dispatchers.IO) {
            // Never leave the last socket open.
            shutSocket()
            val device = resolve()
            val made = try {
                device.createRfcommSocketToServiceRecord(META_RFCOMM_SERVICE_UUID)
            } catch (error: SecurityException) {
                throw permissionRefused(error)
            }
            // Discovery and a connect attempt compete for the radio, and discovery wins.
            runCatching { adapter().cancelDiscovery() }
            opening = made
            try {
                // A close before this line found no socket to end; one after it does.
                if (closes.get() == before) made.connectWithin(CONNECT_MS)
            } catch (error: SecurityException) {
                runCatching { made.close() }
                throw permissionRefused(error)
            } catch (error: IOException) {
                if (closes.get() == before) throw TransportConnectException(ConnectFailure.NO_ANSWER, "the glasses did not answer", error)
            } finally {
                opening = null
            }
            if (closes.get() != before) {
                runCatching { made.close() }
                throw TransportClosedException("the link was closed while it was opening")
            }
            socket = made
            stream = SduStream(made.inputStream, made.outputStream, wireLog)
        }
    }

    override suspend fun send(frame: ByteArray) {
        withContext(Dispatchers.IO) { open().send(frame) }
    }

    override suspend fun receive(): ByteArray = withContext(Dispatchers.IO) { open().receive() }

    override fun handshakeDone(framing: SduFraming) {
        stream?.framing = framing
    }

    override fun close() {
        closes.incrementAndGet()
        opening?.let { runCatching { it.close() } }
        shutSocket()
    }

    private fun shutSocket() {
        stream = null
        socket?.let { runCatching { it.close() } }
        socket = null
    }

    private fun open(): SduStream = stream ?: throw TransportClosedException("not connected")

    private fun adapter(): BluetoothAdapter =
        context.getSystemService(BluetoothManager::class.java)?.adapter
            ?: throw TransportConnectException(
                ConnectFailure.BLUETOOTH_UNSUPPORTED,
                "this phone has no Bluetooth",
            )

    /** Address, permission, radio and bond, checked before any radio call. */
    @SuppressLint("MissingPermission")
    private fun resolve(): BluetoothDevice {
        if (!BluetoothAdapter.checkBluetoothAddress(address)) {
            throw TransportConnectException(
                ConnectFailure.BAD_ADDRESS,
                "$address is not a Bluetooth address",
            )
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) {
            throw permissionRefused(null)
        }
        val adapter = adapter()
        if (!adapter.isEnabled) {
            throw TransportConnectException(ConnectFailure.BLUETOOTH_OFF, "Bluetooth is off")
        }
        val device = try {
            adapter.getRemoteDevice(address)
        } catch (error: IllegalArgumentException) {
            throw TransportConnectException(
                ConnectFailure.BAD_ADDRESS,
                "$address is not a Bluetooth address",
                error,
            )
        }
        val bonded = try {
            device.bondState == BluetoothDevice.BOND_BONDED
        } catch (error: SecurityException) {
            throw permissionRefused(error)
        }
        if (!bonded) {
            throw TransportConnectException(
                ConnectFailure.NOT_PAIRED,
                "these glasses are not paired with this phone yet",
            )
        }
        return device
    }

    private fun permissionRefused(cause: Throwable?) = TransportConnectException(
        ConnectFailure.PERMISSION_REFUSED,
        "Visor is not allowed to use Bluetooth yet",
        cause,
    )

    private companion object {
        // Glasses out of reach fail on their own after the 5 s page; this ends a connect that hangs further on.
        const val CONNECT_MS = 15_000L
    }
}
