package com.macedonga.visor.core.assistant.muse

import kotlinx.coroutines.channels.ReceiveChannel

/** The phone as a Bluetooth peripheral, which the Muse app finds and sets up like any gadget. */
interface GadgetRadio {
    /** Shows this phone as [name] with the setup service until [GadgetLink.close]. Throws when Bluetooth cannot. */
    suspend fun open(name: String): GadgetLink
}

interface GadgetLink {
    /** What the Muse app writes, a packet at a time; an empty one when it goes away. */
    val packets: ReceiveChannel<ByteArray>

    /** The most bytes a notification holds. */
    val room: Int
    suspend fun send(packet: ByteArray)

    /** Hangs up on the Muse app, where the phone's system lets a peripheral do that. */
    fun drop()
    fun close()
}

/** The SDK's setup service: the app writes to [RX] and is notified on [TX]. */
internal const val SETUP_SERVICE = "7fdd3d1c-38ea-46cf-8b46-314ecf5f240c"
internal const val RX = "4d593029-28a2-4a6e-a1f0-3c2d5e8f9b01"
internal const val TX = "d75dc4ca-7b2b-4e9c-8f0a-1d2e3f4a5b6c"
