package com.macedonga.visor.core.assistant

import com.macedonga.visor.core.session.DataXConnection

/**
 * A phone's own start on svc15, on the assistant's message channel. Meta's iPhone app sends it as soon as the glasses
 * answer that channel's registration, the paired-device message first, and registers for it with the assistant off too.
 */
interface PhoneStart {
    /** The messages, in order; the first names the paired phone. */
    fun messages(): List<Pair<Int, ByteArray>>

    /** [messages] went out on [channel] of [mux]; the phone's own requests go on the same channel. */
    suspend fun started(mux: DataXConnection, channel: Int)

    /** The channel went with its link. */
    fun stopped()

    /** A message on the channel, bare or from an envelope: true when it is the phone's, not the assistant's. */
    fun heard(type: Int, payload: ByteArray): Boolean
}
