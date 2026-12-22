package com.macedonga.visor.shared

import com.macedonga.visor.connection.RequestBook
import com.macedonga.visor.core.assistant.PhoneStart
import com.macedonga.visor.core.protocol.AssistantPhone
import com.macedonga.visor.core.session.DataXConnection
import com.macedonga.visor.core.session.Responder
import kotlin.concurrent.Volatile
import kotlin.uuid.Uuid
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import platform.Foundation.NSBundle
import platform.Foundation.NSDate
import platform.Foundation.timeIntervalSince1970

/** The services the glasses ask of the phone, answered as Meta's iPhone app answers them. */
internal fun iphoneServices(scope: CoroutineScope, requests: RequestBook, links: LinkAsk, log: (String) -> Unit): Map<Int, Responder> = mapOf(
    SVC_PHONE_BOOK to PhoneBookSync(requests),
    SVC_MESSAGING to MessagingCalls(requests, links),
    SVC_TIME_SYNC to PhoneTime(log),
    SVC_LOCATION to PhoneLocation(scope, requests),
    SVC_DATA_FETCHER to AppIcons(scope, requests, log),
)

/**
 * svc15 as Meta's iPhone app starts it on each link (note 232): on the assistant's message channel, once the glasses
 * answer it, the six messages that say this phone is an iPhone.
 */
internal class IphoneStart(private val log: (String) -> Unit) : PhoneStart {

    private class Link(val mux: DataXConnection, val channel: Int)

    @Volatile private var link: Link? = null

    // Calls and texts asked for before the six went out: sent right after them.
    @Volatile private var profilesWanted = false

    override fun messages(): List<Pair<Int, ByteArray>> =
        AssistantPhone.iphoneStart(nowMillis(), Uuid.random().toString(), NSBundle.mainBundle.bundleIdentifier)

    override suspend fun started(mux: DataXConnection, channel: Int) {
        link = Link(mux, channel)
        log("svc15: told the glasses this phone is an iPhone")
        if (profilesWanted) connectCallsAndTexts()
    }

    override fun stopped() {
        link = null
    }

    /** Ask the glasses to connect phone book access, then message access, to this iPhone, as Meta's app does in its setup. */
    suspend fun connectCallsAndTexts() {
        val l = link
        if (l == null) {
            profilesWanted = true
            return
        }
        profilesWanted = false
        for (profile in listOf(AssistantPhone.PROFILE_PBAP, AssistantPhone.PROFILE_MAP)) {
            runCatching { l.mux.send(l.channel, AssistantPhone.profileConnect(profile), messageType = AssistantPhone.BLUETOOTH_PROFILE_CONNECT_REQUEST) }
            delay(GAP_MS)
        }
    }

    // What the glasses send here for the phone, for the log; the bodies still to be read are shown in full.
    override fun heard(type: Int, payload: ByteArray): Boolean {
        when (type) {
            AssistantPhone.APP_LAUNCH_RESPONSE -> log("svc15: Visor's launch " + (AssistantPhone.appLaunchError(payload)?.let { "failed: $it" } ?: "went through"))
            AssistantPhone.ANCS_NOTIFICATION -> log("svc15: the glasses relayed a notification, ${payload.size} bytes")
            AssistantPhone.BLUETOOTH_PROFILE_CONNECT_RESPONSE, AssistantPhone.PHONE_STATE_SUBSCRIBE, AssistantPhone.MAP_SEND_MESSAGE_RESPONSE ->
                log("svc15: type $type " + payload.take(SHOWN).joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') })
            else -> return false
        }
        return true
    }

    private companion object {
        const val GAP_MS = 30L
        const val SHOWN = 64
    }
}

internal fun nowMillis(): Long = (NSDate().timeIntervalSince1970 * 1000).toLong()

internal const val SVC_PHONE_BOOK = 11006
internal const val SVC_MESSAGING = 70
internal const val SVC_TIME_SYNC = 15000
internal const val SVC_LOCATION = 51
internal const val SVC_DATA_FETCHER = 9000
