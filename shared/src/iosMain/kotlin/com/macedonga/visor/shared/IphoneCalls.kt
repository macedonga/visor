package com.macedonga.visor.shared

import com.macedonga.visor.connection.RequestBook
import com.macedonga.visor.connection.RequestSource
import com.macedonga.visor.core.identity.token.LinkedAccountType
import com.macedonga.visor.core.protocol.PhoneOs
import com.macedonga.visor.core.protocol.Wire
import com.macedonga.visor.core.session.DataXConnection
import com.macedonga.visor.core.session.DataXMessage
import com.macedonga.visor.core.session.Responder
import com.macedonga.visor.res.Res
import com.macedonga.visor.res.link_reconnect_title
import com.macedonga.visor.res.link_title
import com.macedonga.visor.ui.getString
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * svc11006, phone_book_sync: the Display asks for the phone's recent calls (type 1 {1 request id}). An iPhone answers
 * PhoneBookSyncResponse {1 request id, 4 iOS} with no call log, and the glasses read the calls over PBAP instead.
 */
internal class PhoneBookSync(private val requests: RequestBook) : Responder {
    override suspend fun respond(message: DataXMessage, connection: DataXConnection) {
        if (message.info.messageType != MT_SYNC_REQUEST || message.info.flags.isClosed) return
        val requestId = runCatching { Wire.parse(message.payload).bytes(1) }.getOrDefault(ByteArray(0))
        val id = requests.start("calls://sync", RequestSource.CALLS)
        val body = Wire.fieldBytes(1, requestId) + Wire.fieldVarint(4, PhoneOs.IOS.phoneBookOs.toLong())
        runCatching { connection.send(DataXConnection.mirror(message.info.channelId), body, messageType = MT_SYNC_RESPONSE) }
            .onSuccess { requests.finish(id, "over PBAP", failed = false, bytes = body.size.toLong()) }
            .onFailure { requests.finish(id, "failed: ${it.message}", failed = true) }
    }

    private companion object {
        const val MT_SYNC_REQUEST = 1
        const val MT_SYNC_RESPONSE = 2
    }
}

/**
 * svc70, the Phone app's recent calls: LoadCallLogRequest {1 provider, 2 request id, 3 count, 4 request type} (type 11),
 * once per provider, answered with LoadCallLogResponse {1 request id} (type 12) and the list empty: the glasses have
 * the iPhone's calls over PBAP. A Display app's "Open on phone" (type 28) goes to [links]. The other svc70 messages get
 * no answer here.
 */
internal class MessagingCalls(private val requests: RequestBook, private val links: LinkAsk) : Responder {
    override suspend fun respond(message: DataXMessage, connection: DataXConnection) {
        if (message.info.flags.isClosed) return
        if (message.info.messageType == LinkAsk.MT_TRIGGER) {
            val request = runCatching { Wire.parse(message.payload) }.getOrNull() ?: return
            return links.trigger(request, DataXConnection.mirror(message.info.channelId), connection)
        }
        if (message.info.messageType != MT_LOAD_CALL_LOG_REQUEST) return
        val request = runCatching { Wire.parse(message.payload) }.getOrNull() ?: return
        val id = requests.start("calls://recent/${request.varint(1)}", RequestSource.CALLS)
        val body = Wire.fieldBytes(1, request.bytes(2))
        runCatching { connection.send(DataXConnection.mirror(message.info.channelId), body, messageType = MT_LOAD_CALL_LOG_RESPONSE) }
            .onSuccess { requests.finish(id, "over PBAP", failed = false, bytes = body.size.toLong()) }
            .onFailure { requests.finish(id, "failed: ${it.message}", failed = true) }
    }

    private companion object {
        const val MT_LOAD_CALL_LOG_REQUEST = 11
        const val MT_LOAD_CALL_LOG_RESPONSE = 12
    }
}

/**
 * svc70 type 28, TriggerProviderLinking {1 provider, 2 requestId, 3 source, 4 scenario (0 connect, 1 reconnect)}, as
 * Android's LinkPrompt answers it: a notice that opens Accounts with the asked account first, and type 29 {1 requestId,
 * 2 success}.
 */
internal class LinkAsk(private val log: (String) -> Unit) {
    /** The account the glasses last asked for, for the Accounts page to put first; Messenger rides on Facebook. */
    private val _asked = MutableStateFlow<LinkedAccountType?>(null)
    val asked: StateFlow<LinkedAccountType?> = _asked.asStateFlow()

    fun answered() {
        _asked.value = null
    }

    suspend fun trigger(request: Wire.Fields, reply: Int, connection: DataXConnection) {
        val provider = request.varint(1)
        val name = PROVIDERS[provider]
        val account = ACCOUNTS[provider]
        val reconnect = request.varint(4) == SCENARIO_RECONNECT
        val shown = name != null && account != null && notices.allowed()
        if (shown) {
            val title = getString(if (reconnect) Res.string.link_reconnect_title else Res.string.link_title, name)
            notices.post(NOTICE_ID, title, "", link = null, place = PLACE_ACCOUNTS)
            _asked.value = account
        }
        log("Accounts: the glasses asked to link ${name ?: "provider $provider"} on the phone" + if (shown) "" else "; not shown")
        val answer = Wire.fieldBytes(1, request.bytes(2)) + Wire.fieldVarint(2, if (shown) 1L else 0L)
        connection.send(reply, answer, messageType = MT_RESPONSE)
    }

    companion object {
        const val MT_TRIGGER = 28
        private const val MT_RESPONSE = 29
        private const val SCENARIO_RECONNECT = 1L
        private const val NOTICE_ID = "link"

        // CommunicateProvider, as the Meta app numbers it.
        private val PROVIDERS = mapOf(1L to "Messenger", 2L to "WhatsApp", 4L to "Instagram", 6L to "Facebook", 7L to "Threads")

        // The svc89 account each is linked as; WhatsApp has none.
        private val ACCOUNTS = mapOf(
            1L to LinkedAccountType.FACEBOOK, 4L to LinkedAccountType.INSTAGRAM,
            6L to LinkedAccountType.FACEBOOK, 7L to LinkedAccountType.THREADS,
        )
    }
}
