package com.macedonga.visor.connection

import android.Manifest
import android.app.Activity
import android.app.AppOpsManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Process
import android.provider.ContactsContract.PhoneLookup
import android.provider.Telephony
import android.telephony.PhoneNumberUtils
import android.telephony.SmsManager
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import com.macedonga.visor.R
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.connection.isDisplayBuild
import com.macedonga.visor.core.protocol.Wire
import com.macedonga.visor.core.session.DataXConnection
import com.macedonga.visor.core.session.DataXMessage
import com.macedonga.visor.core.session.Responder
import com.macedonga.visor.log.EventLog
import com.macedonga.visor.log.responderScope
import com.macedonga.visor.notify.GlassesNotification
import com.macedonga.visor.notify.RecentChats
import com.macedonga.visor.notify.TextReplies
import com.macedonga.visor.ui.allows
import dagger.hilt.android.qualifiers.ApplicationContext
import java.nio.ByteBuffer
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import kotlin.math.abs
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * svc70, smartglasses_messaging, for the phone's own texts (provider 3, native), as the Meta app serves them from
 * Android's SMS store: the glasses load the threads (type 1) and one thread's messages (2), SMS and MMS together, and
 * send a text (8). A conversation whose notification is up answers through the Messages app's reply, as RCS when it
 * is one; any other goes as SMS, or to a group as one MMS, answered once the radio has sent it. Each request comes on a channel of its own and
 * is answered with its own type; a reply over 1000 bytes goes as type-32 chunks when the request allows them. Texts
 * that arrive reach the glasses as native notifications, from the SMS app's own notifications (see MirrorListener).
 * The Phone app's recent calls (type 11) come on this service too; [PhoneCalls] answers them, and the call control
 * (placing, answering) is [PhoneCallControl]'s.
 *
 * Google Messages files RCS chats as MMS marked restricted, which Android shows only to the default SMS app. Those chats
 * come from what the SMS app's notifications showed ([RecentChats]), listed and answered alongside.
 * The Display's WhatsApp sends its own requests as an RPC envelope; they get the answers of a phone without WhatsApp.
 */
@Singleton
class PhoneMessages @Inject constructor(
    @ApplicationContext private val context: Context,
    private val requests: RequestLog,
    private val log: EventLog,
    private val replies: TextReplies,
    private val calls: PhoneCalls,
    private val control: PhoneCallControl,
    private val recent: RecentChats,
    private val linkPrompt: LinkPrompt,
    private val glasses: Provider<GlassesConnection>,
) : Responder {
    private val scope = responderScope(log, "Messages")

    override suspend fun respond(message: DataXMessage, connection: DataXConnection) {
        // Call control has types with empty payloads, so it is checked before the text's.
        if (message.info.messageType in PhoneCallControl.TYPES) return control.respond(message, connection)
        if (message.payload.isEmpty()) return
        val request = runCatching { Wire.parse(message.payload) }.getOrNull() ?: return
        val type = message.info.messageType
        val reply = DataXConnection.mirror(message.info.channelId)
        // The Phone app's recent calls, asked once per provider, each waiting for its answer.
        if (type == MT_LOAD_CALL_LOG) return calls.loadCallLog(request, reply, connection)
        if (type == LinkPrompt.MT_TRIGGER) return linkPrompt.trigger(request, reply, connection)
        // The RPC envelope's field 1 is a request id string; the texts' requests carry a provider number there.
        if (type in RPC_TYPES && request.bytes(1).isNotEmpty() && isDisplayBuild(glasses.get().state.value.info?.build)) {
            return nativeRpc(request, type, reply, connection)
        }
        if (type !in SERVED) return log.add("Messages: type $type not served")
        // The phone's texts, and replies to a chat notification (Messenger, WhatsApp, Instagram) through its reply action.
        val provider = request.varint(1).toInt()
        val chat = type == MT_OUTGOING && provider in CHAT
        if (provider != GlassesNotification.PROVIDER_NATIVE && !chat) return log.add("Messages: provider $provider not served")
        scope.launch {
            when (type) {
                MT_LOAD_THREADS -> threads(request, reply, connection)
                MT_LOAD_MESSAGES -> messages(request, reply, connection)
                MT_OUTGOING -> send(request, reply, connection, chat)
            }
        }
    }

    /** RPCRequest {1 id, 2 kind, 3 payload}: kind 28 gets a no-preference migration answer, any other API_ERRORED_OUT. */
    private suspend fun nativeRpc(request: Wire.Fields, type: Int, reply: Int, mux: DataXConnection) {
        val id = request.bytes(1)
        val kind = request.varint(2)
        if (type != MT_LOAD_THREADS || kind != RPC_MIGRATION_INTENT) {
            mux.send(reply, Wire.fieldBytes(1, id) + Wire.fieldVarint(3, ERROR_API_ERRORED_OUT), messageType = type)
            return log.add("Messages: WhatsApp request $kind refused")
        }
        // TetheredMigrationIntentRequest {1 id, 2 serial, 3 protocol, 4 capabilities}.
        val intent = Wire.parse(request.bytes(3))
        val answer = Wire.fieldBytes(1, intent.bytes(1)) + Wire.fieldBytes(2, intent.bytes(2)) + Wire.fieldBytes(3, epoch) +
            Wire.fieldVarint(6, MIGRATION_PROTOCOL) + Wire.fieldVarint(7, intent.varint(4) and CAPABILITIES)
        mux.send(reply, Wire.fieldBytes(1, id) + Wire.fieldVarint(2, 1) + Wire.fieldBytes(4, answer), messageType = type)
        log.add("Messages: WhatsApp transport query answered (no preference)")
    }

    // The controller epoch: any non-empty id; with transport 0 the Display does not keep it.
    private val epoch: ByteArray by lazy { UUID.randomUUID().toString().encodeToByteArray() }

    /** LoadThreadsRequest {2 request id, 3 count, 5 chunked}: the newest conversations, SMS, MMS and RCS alike. */
    private suspend fun threads(request: Wire.Fields, reply: Int, mux: DataXConnection) {
        val id = requests.start("sms://threads", RequestSource.SMS)
        try {
            val requestId = request.bytes(2)
            if (!context.allows(Manifest.permission.READ_SMS)) {
                answer(mux, reply, MT_LOAD_THREADS, Wire.fieldBytes(1, requestId) + refused(), request.varint(5) != 0L)
                return requests.finish(id, "SMS not allowed", failed = true)
            }
            val count = request.varint(3).toInt().takeIf { it > 0 } ?: DEFAULT_THREADS
            val stored = conversations(count, null)
            val remembered = recent.chats()
            val matches = stored.associate { it.id to rememberedFor(it.id.toString(), it.addresses, remembered) }
            val held = matches.values.filterNotNull().map { it.id }.toSet()
            // The remembered chats the store does not hold, by thread id or by who is in them. One it holds shows its newest
            // message, which may be an RCS one the store hides.
            val listed = stored.map { t ->
                val newest = matches[t.id]?.messages?.firstOrNull()?.takeIf { it.time > t.date }
                val snippet = newest?.text ?: t.snippet.ifBlank { messagesOf(t.id, 1).firstOrNull()?.text.orEmpty() }
                Listed(t.id.toString(), t.addresses, newest?.time ?: t.date, snippet, "", t.addresses.size > 1)
            } + remembered.filter { it.id !in held }.map { c ->
                Listed(c.id, c.numbers, c.messages.firstOrNull()?.time ?: 0L, c.messages.firstOrNull()?.text.orEmpty(), c.title, c.group)
            }
            val threads = listed.sortedByDescending { it.date }.take(count)
            val people = HashMap<String, Person>()
            fun person(number: String) = people.getOrPut(number) { personOf(number) }
            var body = Wire.fieldBytes(1, requestId)
            for (t in threads) {
                val name = if (t.group && t.title.isNotBlank()) t.title else (t.numbers.joinToString(", ") { a -> person(a).name }.ifEmpty { t.title })
                // SgThread: 1 id, 2 name, 3 type (1 group), 4 latest message, 5 its time, 6 Participant {1 id}.
                body += Wire.fieldBytes(
                    2,
                    Wire.fieldString(1, t.id) + Wire.fieldString(2, name) +
                        (if (t.group) Wire.fieldVarint(3, THREAD_GROUP) else ByteArray(0)) +
                        Wire.fieldString(4, t.snippet) + Wire.fieldVarint(5, t.date) +
                        t.numbers.fold(ByteArray(0)) { acc, a -> acc + Wire.fieldBytes(6, Wire.fieldString(1, person(a).number)) },
                )
            }
            body += Wire.fieldVarint(3, threads.maxOfOrNull { it.date } ?: 0)
            answer(mux, reply, MT_LOAD_THREADS, body, request.varint(5) != 0L)
            requests.finish(id, "${threads.size} threads", failed = false, bytes = body.size.toLong())
            log.add("Messages: sent ${threads.size} of $count chats asked for; ${stored.size} in the phone's texts, ${remembered.size} remembered from notifications, ${held.size} of them the same; encrypted RCS ${restrictedAccess()}; ${people.values.count { it.contact }} of ${people.size} people in the contacts, ${people.values.count { it.picture != null }} with a picture${pictured(threads.map { t -> t.numbers.map(::person) })}, ${people.count { it.key != it.value.number }} numbers rewritten; not in the contacts: ${kinds(people.filterValues { !it.contact }.keys)}")
        } catch (e: Exception) {
            requests.finish(id, "failed: ${e.message}", failed = true)
            log.add("Messages: could not answer the Display: $e")
        }
    }

    /** LoadMessagesRequest {2 request id, 3 count, 4 thread id, 8 chunked, 9 phone numbers}: oldest first. */
    private suspend fun messages(request: Wire.Fields, reply: Int, mux: DataXConnection) {
        val requestId = request.bytes(2)
        val numbers = request.repeatedBytes(9).map { it.decodeToString() }.filter { it.isNotBlank() }
        val chunked = request.varint(8) != 0L
        val key = request.bytes(4).decodeToString()
        val id = requests.start("sms://thread/$key", RequestSource.SMS)
        try {
            if (!context.allows(Manifest.permission.READ_SMS)) {
                answer(mux, reply, MT_LOAD_MESSAGES, Wire.fieldBytes(1, requestId) + refused(), chunked)
                return requests.finish(id, "SMS not allowed", failed = true)
            }
            val thread = key.toLongOrNull()
                ?: numbers.takeIf { it.isNotEmpty() }?.let { runCatching { Telephony.Threads.getOrCreateThreadId(context, it.toSet()) }.getOrNull() }
            val count = request.varint(3).toInt().takeIf { it > 0 }?.coerceAtMost(MAX_MESSAGES) ?: DEFAULT_MESSAGES
            // The store hides RCS messages, so what the notifications showed goes in between its own.
            val stored = thread?.let { messagesOf(it, count) }.orEmpty()
            val shown = recentMessages(key, thread, numbers, count).filter { r -> stored.none { it.isSame(r) } }
            val rows = (stored + shown).sortedByDescending { it.date }.take(count)
            // An RCS row can lack its sender, or write the number another way than the thread does.
            val others = addressesOf(thread?.toString() ?: key).ifEmpty { numbers }
            val senders = HashMap<String, String>()
            fun sender(address: String) = senders.getOrPut(address) {
                (others.singleOrNull() ?: others.firstOrNull { RecentChats.sameNumber(it, address) } ?: address).let { if (it.isBlank()) it else personOf(it).number }
            }
            var body = Wire.fieldBytes(1, requestId)
            for (m in rows.asReversed()) {
                // SgMessage: 1 id, 2 text, 3 time, 4 the address (the other side's, in or out), 7 attachment, 9 SgMsgAttachment, 19 box, 20 service.
                body += Wire.fieldBytes(
                    2,
                    Wire.fieldString(1, m.id) + Wire.fieldString(2, if (m.wordOnly && m.media.isNotEmpty()) "" else m.text) +
                        Wire.fieldVarint(3, m.date) + Wire.fieldString(4, sender(m.address)) +
                        (if (m.attachment) Wire.fieldVarint(7, 1) else ByteArray(0)) +
                        // SgMsgAttachment: 1 id, 3 type, 4 url, 6 mime type. The Display asks svc9000 for the url as sgmessaging://phone.
                        m.media.fold(ByteArray(0)) { acc, a ->
                            acc + Wire.fieldBytes(9, Wire.fieldString(1, a.uri) + Wire.fieldVarint(3, a.type) + Wire.fieldString(4, a.uri) + Wire.fieldString(6, a.mime))
                        } +
                        Wire.fieldString(19, folder(m.box)) + Wire.fieldVarint(20, m.service),
                )
            }
            body += Wire.fieldVarint(5, RESPONSE_FILE_BUS) + Wire.fieldString(7, thread?.toString() ?: key.ifEmpty { "0" })
            answer(mux, reply, MT_LOAD_MESSAGES, body, chunked)
            requests.finish(id, "${rows.size} messages, ${shown.size} from notifications", failed = false, bytes = body.size.toLong())
            log.add("Messages: sent ${rows.size} of $count messages asked for; ${stored.size} in the phone's texts (${stored.count { it.service == SERVICE_MMS }} MMS), ${rows.sumOf { it.media.size }} photos and videos, ${shown.size} more from notifications" + (if (thread == null) ", no thread in the phone's texts" else ""))
        } catch (e: Exception) {
            requests.finish(id, "failed: ${e.message}", failed = true)
            log.add("Messages: could not answer the Display: $e")
        }
    }

    /**
     * The remembered chat that is thread [id] with [addresses]: by id, by number, or by the contact's name, since a
     * notification can name a contact with several numbers. Of a group only those who wrote are known.
     */
    private fun rememberedFor(id: String, addresses: List<String>, among: List<RecentChats.Chat>): RecentChats.Chat? {
        among.firstOrNull { it.id == id }?.let { return it }
        fun inThread(number: String) = addresses.any { RecentChats.sameNumber(it, number) }
        val only = addresses.singleOrNull()
            ?: return among.filter { it.group && it.numbers.isNotEmpty() && it.numbers.all(::inThread) }.maxByOrNull { it.numbers.size }
        val direct = among.filter { !it.group }
        return direct.firstOrNull { it.numbers.any(::inThread) } ?: nameOf(only).let { name -> direct.firstOrNull { it.title == name } }
    }

    /** A chat from the notifications, newest first, in the same shape as the store's messages. */
    private fun recentMessages(key: String, thread: Long?, numbers: List<String>, count: Int): List<Message> {
        val chat = recent.find(key) ?: rememberedFor(thread?.toString().orEmpty(), numbers.ifEmpty { addressesOf(key) }, recent.chats()) ?: return emptyList()
        return chat.messages.take(count).map { m ->
            val other = if (m.outgoing) chat.numbers.firstOrNull().orEmpty() else m.number
            val box = if (m.outgoing) Telephony.Sms.MESSAGE_TYPE_SENT else Telephony.Sms.MESSAGE_TYPE_INBOX
            Message("recent://${chat.id}/${m.time}", m.text, m.time, other, box, SERVICE_SMS, false)
        }
    }

    /** OutgoingMessageRequest {2 request id, 3 thread id, 4 text, 7 participants}: OutgoingMessageResponse {1, 2 status, 3 error}. */
    private suspend fun send(request: Wire.Fields, reply: Int, mux: DataXConnection, chat: Boolean) {
        val requestId = request.bytes(2)
        val text = request.bytes(4).decodeToString()
        val thread = request.bytes(3).decodeToString()
        val to = request.repeatedBytes(7).map { it.decodeToString() }.filter { it.isNotBlank() }.ifEmpty { addressesOf(thread) }
        // A conversation with its notification up answers through the Messages app, as RCS when it is one. A chat only does that.
        val viaApp = text.isNotBlank() && (chat || replies.has(thread))
        val id = requests.start("${if (viaApp) "messages" else "sms"}://send/${to.joinToString(",").ifEmpty { thread }}", RequestSource.SMS)
        val error = when {
            viaApp -> replies.reply(context, thread, text)
            text.isBlank() -> "Empty message"
            !context.allows(Manifest.permission.SEND_SMS) -> "SMS not allowed in Visor"
            to.isEmpty() -> "No recipient"
            to.size > 1 -> Mms.send(context, to, null, text)
            else -> deliver(to.single(), text)
        }
        val body = Wire.fieldBytes(1, requestId) + Wire.fieldVarint(2, if (error == null) OUT_SUCCESS else OUT_FAILURE) +
            (error?.let { Wire.fieldString(3, it) } ?: ByteArray(0))
        // The glasses may have closed the channel by now; the status is then theirs to miss.
        runCatching { mux.send(reply, body, messageType = MT_OUTGOING) }
        requests.finish(id, error ?: "sent", failed = error != null, bytes = text.encodeToByteArray().size.toLong())
        log.add(if (error == null) "Messages: the Display's text went ${if (viaApp) "to the Messages app" else "as SMS"}" else "Messages: the Display's text did not go: $error")
        if (viaApp && error == null) watch(thread)
    }

    /**
     * A text to [number] that the assistant sends: through the Messages app when that conversation's notification is
     * up, as RCS when it is one, else as SMS. Null when it went, else why not.
     */
    suspend fun text(number: String, text: String): String? {
        val thread = runCatching { Telephony.Threads.getOrCreateThreadId(context, number).toString() }.getOrNull()
        val viaApp = thread != null && replies.has(thread)
        val id = requests.start("${if (viaApp) "messages" else "sms"}://send/$number", RequestSource.SMS)
        val error = when {
            viaApp -> replies.reply(context, thread, text)
            !context.allows(Manifest.permission.SEND_SMS) -> "SMS not allowed in Visor"
            else -> deliver(number, text)
        }
        requests.finish(id, error ?: "sent", failed = error != null, bytes = text.encodeToByteArray().size.toLong())
        if (error == null) log.add("Messages: the text went ${if (viaApp) "to the Messages app" else "as SMS"}")
        if (viaApp && error == null) watch(thread!!)
        return error
    }

    /** Notes a text handed to the Messages app that it never shows taking: the likely way one goes missing (#105). */
    private fun watch(thread: String) = scope.launch {
        if (!replies.taken(thread, TAKEN_MS)) log.add("Messages: the Messages app did not show taking the text, it may not have gone")
    }

    /** Sends one text and waits for the radio's word on every part: null when all went, else why not. */
    private suspend fun deliver(to: String, text: String): String? {
        val sms = context.getSystemService(SmsManager::class.java)
        val parts = sms.divideMessage(text)
        val action = "${context.packageName}.SMS_SENT.${UUID.randomUUID()}"
        val results = Channel<Int>(parts.size)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                results.trySend(resultCode)
            }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
        try {
            val sent = ArrayList(
                parts.indices.map {
                    PendingIntent.getBroadcast(context, it, Intent(action).setPackage(context.packageName), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT)
                },
            )
            val since = System.currentTimeMillis() - CLOCK_SLACK_MS
            // Android files a text a non-default app sends in the SMS store itself.
            if (parts.size == 1) sms.sendTextMessage(to, null, text, sent[0], null) else sms.sendMultipartTextMessage(to, null, parts, sent, null)
            val why = withTimeoutOrNull(SEND_TIMEOUT_MS) { outcome(results, parts.size, text, since) } ?: return "No answer from the phone's radio"
            return why.ifEmpty { null }
        } catch (e: Exception) {
            return e.message ?: e.toString()
        } finally {
            context.unregisterReceiver(receiver)
        }
    }

    /**
     * "" when every part went, else why not: the radio's word on each part, or the SMS store's record of the text as
     * sent or failed. On an Android 16 emulator the radio's word never reached Visor although the text went.
     */
    private suspend fun outcome(results: Channel<Int>, parts: Int, text: String, since: Long): String {
        val codes = ArrayList<Int>()
        while (true) {
            results.tryReceive().getOrNull()?.let {
                codes += it
                continue
            }
            if (codes.size >= parts) {
                return when (val code = codes.firstOrNull { it != Activity.RESULT_OK }) {
                    null -> ""
                    SmsManager.RESULT_ERROR_RADIO_OFF -> "The phone's radio is off"
                    SmsManager.RESULT_ERROR_NO_SERVICE -> "No service"
                    else -> "Not sent (error $code)"
                }
            }
            when (recorded(text, since)) {
                Telephony.Sms.MESSAGE_TYPE_SENT -> return ""
                Telephony.Sms.MESSAGE_TYPE_FAILED -> return "Not sent"
            }
            delay(POLL_MS)
        }
    }

    /** The SMS store's type for [text] sent since [since]: sent, failed, still going, or null without it or READ_SMS. */
    private fun recorded(text: String, since: Long): Int? = runCatching {
        context.contentResolver.query(
            Telephony.Sms.CONTENT_URI, arrayOf(Telephony.Sms.TYPE), "${Telephony.Sms.BODY} = ? AND ${Telephony.Sms.DATE} >= ?",
            arrayOf(text, since.toString()), "${Telephony.Sms.DATE} DESC",
        )?.use { if (it.moveToFirst()) it.getInt(0) else null }
    }.getOrNull()

    private suspend fun answer(mux: DataXConnection, reply: Int, type: Int, body: ByteArray, chunked: Boolean) {
        if (!chunked || body.size <= CHUNK) return mux.send(reply, body, messageType = type)
        // The Meta app's chunk: the reply's type, 36 zero bytes, the index, 1000, the count, then up to 1000 bytes.
        val total = (body.size + CHUNK - 1) / CHUNK
        for (i in 0 until total) {
            val head = ByteBuffer.allocate(CHUNK_HEAD).putInt(type).put(ByteArray(36)).putInt(i).putInt(CHUNK).putInt(total).array()
            mux.send(reply, head + body.copyOfRange(i * CHUNK, minOf((i + 1) * CHUNK, body.size)), messageType = MT_CHUNK)
        }
    }

    /**
     * Whether Android 17 lets Visor read the texts it marks restricted, the end-to-end encrypted RCS ones, without being the
     * default SMS app: `adb shell appops set com.macedonga.visor READ_RESTRICTED_MESSAGES allow`. There is no public name for it.
     */
    private fun restrictedAccess(): String = try {
        val mode = context.getSystemService(AppOpsManager::class.java)
            .unsafeCheckOpNoThrow("android:read_restricted_messages", Process.myUid(), context.packageName)
        if (mode == AppOpsManager.MODE_ALLOWED) "readable" else "hidden by Android"
    } catch (_: IllegalArgumentException) {
        "not restricted on this Android"
    }

    /** The numbers of a thread's other side. */
    fun addressesOf(thread: String): List<String> {
        val stored = thread.toLongOrNull()?.takeIf { context.allows(Manifest.permission.READ_SMS) }?.let { conversations(1, it).firstOrNull()?.addresses }
        return stored ?: recent.find(thread)?.numbers.orEmpty()
    }

    private class Conversation(val id: Long, val date: Long, val addresses: List<String>, val snippet: String)

    /** A thread for the list: from the store, or a remembered chat (its id is the notification's thread). */
    private class Listed(val id: String, val numbers: List<String>, val date: Long, val snippet: String, val title: String, val group: Boolean)

    /** Recipient ids to addresses, from Android's canonical-addresses table. */
    private fun canonical(): Map<Long, String> {
        val canonical = HashMap<Long, String>()
        context.contentResolver.query(CANONICAL_ADDRESSES, arrayOf("_id", "address"), null, null, null)?.use { c ->
            while (c.moveToNext()) canonical[c.getLong(0)] = c.getString(1).orEmpty()
        }
        return canonical
    }

    /** For the debug receiver: the newest rows of the thread list as Visor reads them, ids and counts only. */
    fun describeThreads(count: Int): String {
        val canonical = canonical()
        fun rows(uri: Uri) = context.contentResolver.query(uri, arrayOf("_id"), null, null, null)?.use { it.count } ?: -1
        val lines = mutableListOf(
            "canonical addresses: ${canonical.size}, sms ${rows(Telephony.Sms.CONTENT_URI)}, mms ${rows(Telephony.Mms.CONTENT_URI)}",
        )
        context.contentResolver.query(CONVERSATIONS, THREAD_COLUMNS, null, null, "${Telephony.Threads.DATE} DESC")?.use { c ->
            lines += "rows: ${c.count}"
            while (c.moveToNext() && lines.size < count + 2) {
                val ids = c.getString(2).orEmpty()
                val known = ids.split(' ').count { canonical[it.toLongOrNull()]?.isNotBlank() == true }
                lines += "${c.getLong(0)} date=${c.getLong(1)} messages=${c.getInt(4)} recipients=[$ids] resolved=$known"
            }
        } ?: lines.add("no cursor")
        return lines.joinToString("\n")
    }

    /** Conversations newest first, from Android's thread list, which holds SMS, MMS and the RCS chats Messages files as MMS. */
    private fun conversations(count: Int, only: Long?): List<Conversation> {
        val canonical = canonical()
        val out = mutableListOf<Conversation>()
        val where = only?.let { "${Telephony.Threads._ID} = $it" }
        context.contentResolver.query(CONVERSATIONS, THREAD_COLUMNS, where, null, "${Telephony.Threads.DATE} DESC")?.use { c ->
            while (c.moveToNext() && out.size < count) {
                if (c.getInt(4) == 0) continue
                val addresses = c.getString(2).orEmpty().split(' ').mapNotNull { canonical[it.toLongOrNull()]?.takeIf(String::isNotBlank) }
                if (addresses.isEmpty()) continue
                out += Conversation(c.getLong(0), c.getLong(1), addresses, c.getString(3).orEmpty())
            }
        }
        return out
    }

    /** A photo or video of an MMS: where the phone keeps it, and SgMsgAttachment's type for it. */
    private class Media(val uri: String, val type: Long, val mime: String)

    private class Message(
        val id: String, val text: String, val date: Long, val address: String, val box: Int, val service: Long, val attachment: Boolean,
        val media: List<Media> = emptyList(),
        // [text] only says what is attached.
        val wordOnly: Boolean = false,
    ) {
        /** One text seen twice: the store and the notification give it slightly different times. */
        fun isSame(other: Message): Boolean = text == other.text && (box == Telephony.Sms.MESSAGE_TYPE_INBOX) == (other.box == Telephony.Sms.MESSAGE_TYPE_INBOX) &&
            abs(date - other.date) < SAME_TEXT_MS
    }

    /** A thread's newest messages, SMS and MMS together, newest first. */
    private fun messagesOf(thread: Long, count: Int): List<Message> {
        val out = mutableListOf<Message>()
        read("${Telephony.Sms.THREAD_ID} = ?", arrayOf(thread.toString())) {
            out += Message("content://sms/${it.id}", it.body, it.date, it.address, it.box, SERVICE_SMS, false)
            out.size < count
        }
        val mms = mutableListOf<Message>()
        val columns = arrayOf(Telephony.Mms._ID, Telephony.Mms.DATE, Telephony.Mms.MESSAGE_BOX)
        context.contentResolver.query(Telephony.Mms.CONTENT_URI, columns, "${Telephony.Mms.THREAD_ID} = ?", arrayOf(thread.toString()), "${Telephony.Mms.DATE} DESC")?.use { c ->
            while (c.moveToNext() && mms.size < count) {
                val id = c.getLong(0)
                val box = c.getInt(2)
                val (text, kind, media) = mmsText(id)
                // An MMS keeps its date in seconds.
                mms += Message("content://mms/$id", text.ifBlank { kind.orEmpty() }, c.getLong(1) * 1000, mmsAddress(id, box), box, SERVICE_MMS, kind != null, media, text.isBlank())
            }
        }
        return (out + mms).sortedByDescending { it.date }.take(count)
    }

    /** An MMS's text parts, a word for its picture or video when it has one, and its pictures and videos. */
    private fun mmsText(id: Long): Triple<String, String?, List<Media>> {
        val media = mutableListOf<Media>()
        val text = StringBuilder()
        var kind: String? = null
        context.contentResolver.query(MMS_PARTS, arrayOf(Telephony.Mms.Part.CONTENT_TYPE, Telephony.Mms.Part.TEXT, Telephony.Mms.Part._ID), "${Telephony.Mms.Part.MSG_ID} = ?", arrayOf(id.toString()), null)?.use { c ->
            while (c.moveToNext()) {
                val type = c.getString(0).orEmpty()
                val sort = if (type == "image/gif") ATTACHED_GIF else if (type.startsWith("image/")) ATTACHED_PHOTO else if (type.startsWith("video/")) ATTACHED_VIDEO else 0
                if (sort != 0L) media += Media("$MMS_PARTS/${c.getLong(2)}", sort, type)
                when {
                    type == "text/plain" -> c.getString(1)?.let { if (text.isNotEmpty()) text.append('\n'); text.append(it) }
                    type.startsWith("image/") -> kind = kind ?: context.getString(R.string.texts_photo)
                    type.startsWith("video/") -> kind = kind ?: context.getString(R.string.texts_video)
                    type != "application/smil" -> kind = kind ?: context.getString(R.string.texts_attachment)
                }
            }
        }
        return Triple(text.toString(), kind, media)
    }

    /** The other side of an MMS: who sent one that came in, who one sent went to. */
    private fun mmsAddress(id: Long, box: Int): String {
        val wanted = if (box == Telephony.Mms.MESSAGE_BOX_INBOX) PDU_FROM else PDU_TO
        context.contentResolver.query(Uri.parse("content://mms/$id/addr"), arrayOf(Telephony.Mms.Addr.ADDRESS, Telephony.Mms.Addr.TYPE), null, null, null)?.use { c ->
            while (c.moveToNext()) if (c.getInt(1) == wanted) c.getString(0)?.takeIf { it.isNotBlank() && it != INSERT_ADDRESS }?.let { return it }
        }
        return ""
    }

    private class Sms(val id: Long, val address: String, val body: String, val date: Long, val box: Int)

    /** SMS rows newest first, handed to [more] until it says stop. */
    private fun read(selection: String, args: Array<String>, more: (Sms) -> Boolean) {
        val columns = arrayOf(Telephony.Sms._ID, Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE, Telephony.Sms.TYPE)
        context.contentResolver.query(Telephony.Sms.CONTENT_URI, columns, selection, args, "${Telephony.Sms.DATE} DESC")?.use { c ->
            while (c.moveToNext()) {
                val address = c.getString(1).orEmpty()
                // A draft with no number yet is not a conversation.
                if (address.isBlank()) continue
                if (!more(Sms(c.getLong(0), address, c.getString(2).orEmpty(), c.getLong(3), c.getInt(4)))) break
            }
        }
    }

    /** Which chats should show a picture, by place in the list, and whether the phone can give it: for the event log. */
    private fun pictured(chats: List<List<Person>>): String = chats.withIndex().mapNotNull { (i, people) ->
        val uri = people.singleOrNull()?.picture ?: return@mapNotNull null
        val bytes = runCatching { context.contentResolver.openInputStream(Uri.parse(uri))?.use { it.readBytes().size } }.getOrNull()
        val state = bytes?.let { "$it bytes" } ?: "cannot be read"
        "chat ${i + 1} from the top: $state"
    }.joinToString(", ").let { if (it.isEmpty()) "" else " ($it)" }

    /** What sort of addresses these are, for the event log: never the addresses. */
    private fun kinds(addresses: Collection<String>): String = addresses.groupingBy { a ->
        when {
            '@' in a -> "business or group ids"
            a.any(Char::isLetter) -> "names"
            a.count(Char::isDigit) <= 6 -> "short codes"
            else -> "phone numbers"
        }
    }.eachCount().entries.joinToString(", ") { "${it.value} ${it.key}" }.ifEmpty { "none" }

    private class Person(val name: String, val number: String, val contact: Boolean, val picture: String?)

    /** The contact's name for a number, else the number as the phone writes it. */
    private fun nameOf(number: String): String = personOf(number).name

    /**
     * Who a number is. The number comes back as PhoneContacts gives it to the glasses (+ and the calling code), since the
     * SMS store often keeps it as it was dialled and the Display finds a chat's picture by it.
     */
    private fun personOf(number: String): Person {
        val country = context.getSystemService(TelephonyManager::class.java)?.simCountryIso?.uppercase(Locale.ROOT)?.ifEmpty { null } ?: Locale.getDefault().country
        // An email address, or a short code, stays as it is.
        val full = if (number.any(Char::isLetter)) null else PhoneNumberUtils.formatNumberToE164(number, country)
        if (context.allows(Manifest.permission.READ_CONTACTS)) {
            val uri = Uri.withAppendedPath(PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
            val columns = arrayOf(PhoneLookup.DISPLAY_NAME, PhoneLookup.NORMALIZED_NUMBER, PhoneLookup.PHOTO_THUMBNAIL_URI)
            runCatching {
                context.contentResolver.query(uri, columns, null, null, null)?.use { c ->
                    if (!c.moveToFirst() || c.getString(0).isNullOrBlank()) return@use null
                    val held = c.getString(1)?.takeIf { it.isNotBlank() && RecentChats.sameNumber(it, number) }
                    Person(c.getString(0), held ?: full ?: number, true, c.getString(2)?.takeIf { it.isNotBlank() })
                }
            }.getOrNull()?.let { return it }
        }
        return Person(PhoneNumberUtils.formatNumber(number, country) ?: number, full ?: number, false, null)
    }

    /** SgError {1 title, 2 message} in a reply's field 6. */
    private fun refused(): ByteArray =
        Wire.fieldBytes(
            6,
            Wire.fieldString(1, context.getString(R.string.texts_refused_title)) +
                Wire.fieldString(2, context.getString(R.string.texts_refused)),
        )

    companion object {
        const val SVC = 70
        private const val MT_LOAD_THREADS = 1
        private const val MT_LOAD_MESSAGES = 2
        private const val MT_OUTGOING = 8
        private const val MT_LOAD_CALL_LOG = 11
        private const val MT_CHUNK = 32
        private val SERVED = setOf(MT_LOAD_THREADS, MT_LOAD_MESSAGES, MT_OUTGOING)
        // The types the Meta app reads WhatsApp's RPC envelope on.
        private val RPC_TYPES = setOf(1, 2, 8, 16, 44, 50, 52)
        private const val RPC_MIGRATION_INTENT = 28L
        private const val ERROR_API_ERRORED_OUT = 12L
        private const val MIGRATION_PROTOCOL = 1L
        private const val CAPABILITIES = 15L
        private val CHAT = setOf(GlassesNotification.PROVIDER_MESSENGER, GlassesNotification.PROVIDER_WHATSAPP, GlassesNotification.PROVIDER_INSTAGRAM)
        private const val DEFAULT_THREADS = 10
        private const val DEFAULT_MESSAGES = 25
        private const val MAX_MESSAGES = 100
        private const val SAME_TEXT_MS = 2 * 60_000L
        private const val ATTACHED_PHOTO = 2L
        private const val ATTACHED_VIDEO = 3L
        private const val ATTACHED_GIF = 5L
        private const val SERVICE_SMS = 1L
        private const val SERVICE_MMS = 2L
        private const val THREAD_GROUP = 1L
        private const val PDU_FROM = 137
        private const val PDU_TO = 151
        private const val INSERT_ADDRESS = "insert-address-token"
        private val CONVERSATIONS: Uri = Telephony.Threads.CONTENT_URI.buildUpon().appendQueryParameter("simple", "true").build()
        private val THREAD_COLUMNS = arrayOf(
            Telephony.Threads._ID, Telephony.Threads.DATE, Telephony.Threads.RECIPIENT_IDS, Telephony.Threads.SNIPPET, Telephony.Threads.MESSAGE_COUNT,
        )
        private val CANONICAL_ADDRESSES: Uri = Uri.parse("content://mms-sms/canonical-addresses")
        private val MMS_PARTS: Uri = Uri.parse("content://mms/part")
        private const val RESPONSE_FILE_BUS = 2L
        private const val OUT_SUCCESS = 2L
        private const val OUT_FAILURE = 3L
        private const val SEND_TIMEOUT_MS = 30_000L
        private const val TAKEN_MS = 15_000L
        private const val POLL_MS = 500L
        // The SMS store dates a text by the phone clock, read on another thread: a second either way.
        private const val CLOCK_SLACK_MS = 2_000L
        private const val CHUNK = 1000
        private const val CHUNK_HEAD = 52

        // Telephony's box numbers as the Meta app names them. Lowercase: the glasses mark a message as sent only for
        // "sent", and any other one of ours shows as still sending.
        private fun folder(box: Int) = when (box) {
            Telephony.Sms.MESSAGE_TYPE_INBOX -> "inbox"
            Telephony.Sms.MESSAGE_TYPE_SENT -> "sent"
            Telephony.Sms.MESSAGE_TYPE_DRAFT -> "draft"
            Telephony.Sms.MESSAGE_TYPE_OUTBOX -> "outbox"
            Telephony.Sms.MESSAGE_TYPE_FAILED -> "failed"
            Telephony.Sms.MESSAGE_TYPE_QUEUED -> "queued"
            else -> "inbox"
        }
    }
}
