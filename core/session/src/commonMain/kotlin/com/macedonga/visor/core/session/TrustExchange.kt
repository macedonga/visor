package com.macedonga.visor.core.session

import com.macedonga.visor.core.protocol.HandshakeBinding

/** Which direction of the svc36 trust exchange succeeded. */
data class TrustResult(
    val txOk: Boolean,
    val rxOk: Boolean,
    /** The status the glasses answered our credential with, when it was not SUCCESS. Null when they said nothing. */
    val refusal: Int? = null,
) {

    val complete: Boolean get() = txOk && rxOk

    /** The glasses' credential came, but in time no word on ours: they were too slow, or refuse it without saying so. */
    val unanswered: Boolean get() = rxOk && !txOk && refusal == null
}

/** The svc36 exchange the session runs between the handshake and EndLinkSetup. */
fun interface TrustExchange {

    /**
     * Run the exchange on [connection], using [binding] for the channel binding material, and
     * report which directions completed.
     */
    suspend fun run(connection: DataXConnection, binding: HandshakeBinding): TrustResult
}
