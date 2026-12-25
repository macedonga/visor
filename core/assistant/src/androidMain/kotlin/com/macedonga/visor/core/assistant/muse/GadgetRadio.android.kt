package com.macedonga.visor.core.assistant.muse

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import com.macedonga.visor.core.assistant.AssistantConfigStore
import com.macedonga.visor.core.transport.IOException
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

fun MuseAccount(context: Context, store: AssistantConfigStore, login: MetaAiLogin): MuseAccount =
    MuseAccount(context.getSharedPreferences("muse", Context.MODE_PRIVATE), store, AndroidGadgetRadio(context), login)

/**
 * A GATT server and an advertisement, up only while the person pairs. Android advertises no name but the phone's own,
 * so the phone carries the gadget's meanwhile. Its own is kept in [prefs], and put back at the next start should the
 * app end first.
 */
@SuppressLint("MissingPermission")
internal class AndroidGadgetRadio(private val context: Context) : GadgetRadio {
    private val prefs = context.getSharedPreferences("muse_radio", Context.MODE_PRIVATE)
    private val manager: BluetoothManager? = context.getSystemService(BluetoothManager::class.java)

    init {
        nameBack()
    }

    private fun nameBack() {
        val name = prefs.getString(NAME, null) ?: return
        val adapter = manager?.adapter?.takeIf { it.isEnabled } ?: return
        if (runCatching { adapter.setName(name) }.getOrDefault(false)) prefs.edit().remove(NAME).apply()
    }

    override suspend fun open(name: String): GadgetLink {
        for (permission in listOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_ADVERTISE)) {
            if (context.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) throw IOException("Nearby devices is not allowed", null)
        }
        val bluetooth = manager ?: throw IOException("no Bluetooth here", null)
        val adapter = bluetooth.adapter?.takeIf { it.isEnabled } ?: throw IOException("Bluetooth is off", null)
        val link = Link(bluetooth, adapter)
        try {
            if (prefs.getString(NAME, null) == null) prefs.edit().putString(NAME, adapter.name).commit()
            adapter.setName(name)
            withTimeoutOrNull(NAME_MS) { while (adapter.name != name) delay(50) }
            link.start()
            return link
        } catch (e: Throwable) {
            link.close()
            throw e
        }
    }

    private inner class Link(private val bluetooth: BluetoothManager, private val adapter: BluetoothAdapter) : BluetoothGattServerCallback(), GadgetLink {
        override val packets = Channel<ByteArray>(Channel.UNLIMITED)

        @Volatile
        override var room = 20
        private var server: BluetoothGattServer? = null
        private val tx = BluetoothGattCharacteristic(
            UUID.fromString(TX), BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_NOTIFY, BluetoothGattCharacteristic.PERMISSION_READ,
        )
        private val added = CompletableDeferred<Int>()
        private val advertised = CompletableDeferred<Int>()
        private val sent = Channel<Int>(Channel.CONFLATED)

        // The glasses' own link shows in these callbacks too: the app is the one that writes.
        @Volatile
        private var app: BluetoothDevice? = null

        private val advert = object : AdvertiseCallback() {
            override fun onStartSuccess(settings: AdvertiseSettings) {
                advertised.complete(0)
            }

            override fun onStartFailure(error: Int) {
                advertised.complete(error)
            }
        }

        suspend fun start() {
            val opened = bluetooth.openGattServer(context, this) ?: throw IOException("Bluetooth did not start", null)
            server = opened
            tx.addDescriptor(BluetoothGattDescriptor(CCCD, BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE))
            val service = BluetoothGattService(UUID.fromString(SETUP_SERVICE), BluetoothGattService.SERVICE_TYPE_PRIMARY)
            service.addCharacteristic(
                BluetoothGattCharacteristic(
                    UUID.fromString(RX), BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
                    BluetoothGattCharacteristic.PERMISSION_WRITE,
                ),
            )
            service.addCharacteristic(tx)
            opened.addService(service)
            withTimeout(START_MS) { added.await() }.let { if (it != BluetoothGatt.GATT_SUCCESS) throw IOException("Bluetooth error $it", null) }
            val advertiser = adapter.bluetoothLeAdvertiser ?: throw IOException("this phone cannot be found over Bluetooth", null)
            advertiser.startAdvertising(
                AdvertiseSettings.Builder().setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY).setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
                    .setConnectable(true).build(),
                // The setup flag of the SDK: 0, not set up.
                AdvertiseData.Builder().addServiceUuid(ParcelUuid.fromString(SETUP_SERVICE)).addManufacturerData(0xFFFF, byteArrayOf(0)).build(),
                AdvertiseData.Builder().setIncludeDeviceName(true).build(),
                advert,
            )
            withTimeout(START_MS) { advertised.await() }.let { if (it != 0) throw IOException("Bluetooth advertising error $it", null) }
        }

        override fun onServiceAdded(status: Int, service: BluetoothGattService) {
            added.complete(status)
        }

        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, state: Int) {
            if (state == BluetoothProfile.STATE_DISCONNECTED && device == app) {
                app = null
                room = 20
                sent.trySend(BluetoothGatt.GATT_FAILURE)
                packets.trySend(ByteArray(0))
            }
        }

        override fun onMtuChanged(device: BluetoothDevice, mtu: Int) {
            if (app == null || device == app) room = mtu - 3
        }

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice, id: Int, characteristic: BluetoothGattCharacteristic, prepared: Boolean, answer: Boolean, offset: Int, value: ByteArray,
        ) {
            val taken = !prepared && offset == 0 && characteristic.uuid == UUID.fromString(RX)
            if (answer) server?.sendResponse(device, id, if (taken) BluetoothGatt.GATT_SUCCESS else BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED, offset, null)
            if (!taken || value.isEmpty()) return
            app = device
            packets.trySend(value)
        }

        override fun onCharacteristicReadRequest(device: BluetoothDevice, id: Int, offset: Int, characteristic: BluetoothGattCharacteristic) {
            server?.sendResponse(device, id, BluetoothGatt.GATT_SUCCESS, offset, ByteArray(0))
        }

        override fun onDescriptorReadRequest(device: BluetoothDevice, id: Int, offset: Int, descriptor: BluetoothGattDescriptor) {
            server?.sendResponse(device, id, BluetoothGatt.GATT_SUCCESS, offset, BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE)
        }

        override fun onDescriptorWriteRequest(
            device: BluetoothDevice, id: Int, descriptor: BluetoothGattDescriptor, prepared: Boolean, answer: Boolean, offset: Int, value: ByteArray,
        ) {
            if (answer) server?.sendResponse(device, id, BluetoothGatt.GATT_SUCCESS, offset, null)
        }

        override fun onNotificationSent(device: BluetoothDevice, status: Int) {
            if (device == app) sent.trySend(status)
        }

        override suspend fun send(packet: ByteArray) {
            val to = app ?: throw IOException("the Muse app went away", null)
            val on = server ?: throw IOException("Bluetooth stopped", null)
            sent.tryReceive()
            val went = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                on.notifyCharacteristicChanged(to, tx, false, packet) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                tx.setValue(packet)
                @Suppress("DEPRECATION")
                on.notifyCharacteristicChanged(to, tx, false)
            }
            if (!went || withTimeoutOrNull(START_MS) { sent.receive() } != BluetoothGatt.GATT_SUCCESS) throw IOException("the Muse app went away", null)
        }

        override fun drop() {
            app?.let { server?.cancelConnection(it) }
        }

        override fun close() {
            runCatching { adapter.bluetoothLeAdvertiser?.stopAdvertising(advert) }
            runCatching { drop() }
            runCatching { server?.close() }
            server = null
            packets.close()
            nameBack()
        }
    }

    private companion object {
        const val NAME = "phone_name"
        const val NAME_MS = 2_000L
        const val START_MS = 5_000L
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }
}
