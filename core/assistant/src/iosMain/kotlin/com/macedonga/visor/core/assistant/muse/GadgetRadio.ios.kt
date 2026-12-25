@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package com.macedonga.visor.core.assistant.muse

import com.macedonga.visor.core.assistant.toByteArray
import com.macedonga.visor.core.assistant.toNSData
import com.macedonga.visor.core.transport.IOException
import kotlin.concurrent.Volatile
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCSignatureOverride
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import platform.CoreBluetooth.CBATTErrorSuccess
import platform.CoreBluetooth.CBATTRequest
import platform.CoreBluetooth.CBAdvertisementDataLocalNameKey
import platform.CoreBluetooth.CBAdvertisementDataServiceUUIDsKey
import platform.CoreBluetooth.CBAttributePermissionsReadable
import platform.CoreBluetooth.CBAttributePermissionsWriteable
import platform.CoreBluetooth.CBCentral
import platform.CoreBluetooth.CBCharacteristic
import platform.CoreBluetooth.CBCharacteristicPropertyNotify
import platform.CoreBluetooth.CBCharacteristicPropertyRead
import platform.CoreBluetooth.CBCharacteristicPropertyWrite
import platform.CoreBluetooth.CBCharacteristicPropertyWriteWithoutResponse
import platform.CoreBluetooth.CBManagerStatePoweredOn
import platform.CoreBluetooth.CBManagerStateResetting
import platform.CoreBluetooth.CBManagerStateUnknown
import platform.CoreBluetooth.CBMutableCharacteristic
import platform.CoreBluetooth.CBMutableService
import platform.CoreBluetooth.CBPeripheralManager
import platform.CoreBluetooth.CBPeripheralManagerDelegateProtocol
import platform.CoreBluetooth.CBService
import platform.CoreBluetooth.CBUUID
import platform.Foundation.NSError
import platform.darwin.NSObject

/** A CBPeripheralManager, up only while the person pairs. iOS shows the name and the service only with Visor in front. */
class IosGadgetRadio : GadgetRadio {
    override suspend fun open(name: String): GadgetLink = withContext(Dispatchers.Main) {
        val link = Link()
        try {
            link.start(name)
            link
        } catch (e: Throwable) {
            link.close()
            throw e
        }
    }

    // CoreBluetooth calls and callbacks are all on the main queue.
    private class Link : GadgetLink {
        override val packets = Channel<ByteArray>(Channel.UNLIMITED)

        @Volatile
        override var room = 20
        private val state = MutableStateFlow(CBManagerStateUnknown)
        private val added = CompletableDeferred<NSError?>()
        private val advertised = CompletableDeferred<NSError?>()
        private val free = Channel<Unit>(Channel.CONFLATED)
        private var app: CBCentral? = null
        private val tx = CBMutableCharacteristic(
            CBUUID.UUIDWithString(TX), CBCharacteristicPropertyRead or CBCharacteristicPropertyNotify, null, CBAttributePermissionsReadable,
        )
        private val rx = CBMutableCharacteristic(
            CBUUID.UUIDWithString(RX), CBCharacteristicPropertyWrite or CBCharacteristicPropertyWriteWithoutResponse, null, CBAttributePermissionsWriteable,
        )
        private val delegate = Delegate()
        private val manager = CBPeripheralManager(delegate, null)

        suspend fun start(name: String) {
            // iOS may still be asking the person about Bluetooth.
            if (state.first { it != CBManagerStateUnknown && it != CBManagerStateResetting } != CBManagerStatePoweredOn) throw IOException("Bluetooth is off or not allowed", null)
            val service = CBMutableService(CBUUID.UUIDWithString(SETUP_SERVICE), true)
            service.setCharacteristics(listOf(rx, tx))
            manager.addService(service)
            withTimeout(START_MS) { added.await() }?.let { throw IOException(it.localizedDescription, null) }
            manager.startAdvertising(
                mapOf<Any?, Any?>(CBAdvertisementDataLocalNameKey to name, CBAdvertisementDataServiceUUIDsKey to listOf(CBUUID.UUIDWithString(SETUP_SERVICE))),
            )
            withTimeout(START_MS) { advertised.await() }?.let { throw IOException(it.localizedDescription, null) }
        }

        override suspend fun send(packet: ByteArray) = withContext(Dispatchers.Main) {
            val to = app ?: throw IOException("the Muse app went away", null)
            // Its queue is full when it says no, and it says when there is room again.
            while (!manager.updateValue(packet.toNSData(), forCharacteristic = tx, onSubscribedCentrals = listOf(to))) {
                withTimeoutOrNull(START_MS) { free.receive() } ?: throw IOException("the Muse app went away", null)
            }
        }

        // iOS gives a peripheral no way to hang up; the app does.
        override fun drop() = Unit

        override fun close() {
            manager.stopAdvertising()
            manager.removeAllServices()
            manager.delegate = null
            packets.close()
        }

        private inner class Delegate : NSObject(), CBPeripheralManagerDelegateProtocol {
            override fun peripheralManagerDidUpdateState(peripheral: CBPeripheralManager) {
                state.value = peripheral.state
            }

            override fun peripheralManager(peripheral: CBPeripheralManager, didAddService: CBService, error: NSError?) {
                added.complete(error)
            }

            override fun peripheralManagerDidStartAdvertising(peripheral: CBPeripheralManager, error: NSError?) {
                advertised.complete(error)
            }

            @ObjCSignatureOverride
            override fun peripheralManager(peripheral: CBPeripheralManager, central: CBCentral, didSubscribeToCharacteristic: CBCharacteristic) {
                app = central
                room = central.maximumUpdateValueLength.toInt()
            }

            @ObjCSignatureOverride
            override fun peripheralManager(peripheral: CBPeripheralManager, central: CBCentral, didUnsubscribeFromCharacteristic: CBCharacteristic) {
                app = null
                packets.trySend(ByteArray(0))
            }

            override fun peripheralManagerIsReadyToUpdateSubscribers(peripheral: CBPeripheralManager) {
                free.trySend(Unit)
            }

            override fun peripheralManager(peripheral: CBPeripheralManager, didReceiveReadRequest: CBATTRequest) =
                peripheral.respondToRequest(didReceiveReadRequest, withResult = CBATTErrorSuccess)

            override fun peripheralManager(peripheral: CBPeripheralManager, didReceiveWriteRequests: List<*>) {
                val requests = didReceiveWriteRequests.filterIsInstance<CBATTRequest>()
                for (request in requests) request.value?.toByteArray()?.takeIf { it.isNotEmpty() }?.let { packets.trySend(it) }
                requests.firstOrNull()?.let { peripheral.respondToRequest(it, withResult = CBATTErrorSuccess) }
            }
        }
    }

    private companion object {
        const val START_MS = 5_000L
    }
}
