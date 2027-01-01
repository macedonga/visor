package com.macedonga.visor.connection

import android.Manifest
import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.provider.ContactsContract.PhoneLookup
import android.provider.Telephony
import android.telephony.PhoneNumberUtils
import android.telephony.SmsManager
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import com.macedonga.visor.R
import com.macedonga.visor.core.assistant.ChatLine
import com.macedonga.visor.core.assistant.Conversation as ChatName
import com.macedonga.visor.core.assistant.PhoneChat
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
import com.macedonga.visor.ui.phoneLocale
import dagger.hilt.android.qualifiers.ApplicationContext
import java.nio.ByteBuffer
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * svc70, smartglasses_messaging, for the phone's own texts (provider 3, native), as the Meta app serves them from
 * Android's SMS store: the glasses load the threads (type 1) and one thread's messages (2), SMS and MMS together, and
 * send a text (8). A conversation whose notification is up answers through the Messages app's reply, as RCS when it
 * is one; any other goes as SMS, answered once the radio has sent it. Each request comes on a channel of its own and
 * is answered with its own type; a reply over 1000 bytes goes as type-32 chunks when the request allows them. Texts
 * that arrive reach the glasses as native notifications, from the SMS app's own notifications (see MirrorListener).
 * The Phone app's recent calls (type 11) come on this service too; [PhoneCalls] answers them, and the call control
 * (placing, answering) is [PhoneCallControl]'s.
 *
 * Google Messages files RCS chats as MMS marked restricted, which Android shows only to the default SMS app. Those chats
 * come from what the SMS app's notifications showed ([RecentChats], this process only), listed and answered alongside.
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
            val threads = listed(count)
            val names = HashMap<String, String>()
            var body = Wire.fieldBytes(1, requestId)
            for (t in threads) {
                val name = t.name { a -> names.getOrPut(a) { nameOf(a) } }
                val snippet = t.snippet.ifBlank { t.id.toLongOrNull()?.let { messagesOf(it, 1).firstOrNull()?.text }.orEmpty() }
                // SgThread: 1 id, 2 name, 3 type (1 group), 4 latest message, 5 its time, 6 Participant {1 id}.
                body += Wire.fieldBytes(
                    2,
                    Wire.fieldString(1, t.id) + Wire.fieldString(2, name) +
                        (if (t.group) Wire.fieldVarint(3, THREAD_GROUP) else ByteArray(0)) +
                        Wire.fieldString(4, snippet) + Wire.fieldVarint(5, t.date) +
                        t.numbers.fold(ByteArray(0)) { acc, a -> acc + Wire.fieldBytes(6, Wire.fieldString(1, a)) },
                )
            }
            body += Wire.fieldVarint(3, threads.maxOfOrNull { it.date } ?: 0)
            answer(mux, reply, MT_LOAD_THREADS, body, request.varint(5) != 0L)
            requests.finish(id, "${threads.size} threads", failed = false, bytes = body.size.toLong())
        } catch (e: Exception) {
            requests.finish(id, "failed: ${e.message}", failed = true)
        }
    }

    /** The newest conversations: the SMS store's, and the remembered chats it does not hold, by thread id or by a number it has. */
    private fun listed(count: Int): List<Listed> {
        val stored = conversations(count, null)
        val listed = stored.map { t -> Listed(t.id.toString(), t.addresses, t.date, t.snippet, "", t.addresses.size > 1) } +
            recent.chats().filter { c ->
                stored.none { s -> s.id.toString() == c.id || s.addresses.any { a -> c.numbers.any { RecentChats.sameNumber(a, it) } } }
            }.map { c ->
                Listed(c.id, c.numbers, c.messages.firstOrNull()?.time ?: 0L, c.messages.firstOrNull()?.text.orEmpty(), c.title, c.group)
            }
        return listed.sortedByDescending { it.date }.take(count)
    }

    /**
     * For the assistant: the newest conversations [wanted] takes by their name, each with its last messages, oldest
     * first, as [app]'s. People go by their number without [names]. Needs READ_SMS.
     */
    fun lately(app: String, names: Boolean, wanted: (name: String, app: String) -> Boolean): List<PhoneChat> {
        val known = HashMap<String, String>()
        fun called(number: String) = known.getOrPut(number) { if (names) nameOf(number) else written(number) }
        return listed(MAX_SEARCHED).asSequence().map { it to it.name(::called) }.filter { (_, name) -> wanted(name, app) }.mapNotNull { (t, name) ->
            val thread = t.id.toLongOrNull()
            val lines = thread?.let { messagesOf(it, MAX_LINES) }.orEmpty().ifEmpty { recentMessages(t.id, thread, t.numbers, MAX_LINES) }
                .filter { it.text.isNotBlank() && it.box != Telephony.Sms.MESSAGE_TYPE_DRAFT && it.box != Telephony.Sms.MESSAGE_TYPE_FAILED }
                .map { m -> ChatLine(if (m.box != Telephony.Sms.MESSAGE_TYPE_INBOX) "" else m.address.ifBlank { null }?.let(::called) ?: name, m.text.take(MAX_LINE), m.date) }
            lines.takeIf { it.isNotEmpty() }?.let { PhoneChat(ChatName(t.id, name, app), t.group, it.asReversed(), canReply = false) }
        }.take(MAX_CHATS).toList()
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
            // A store thread that came back empty, or a chat the store does not hold, is answered from what its notifications showed.
            val rows = (thread?.let { messagesOf(it, count) }.orEmpty()).ifEmpty { recentMessages(key, thread, numbers, count) }
            var body = Wire.fieldBytes(1, requestId)
            for (m in rows.asReversed()) {
                // SgMessage: 1 id, 2 text, 3 time, 4 the address (the other side's, in or out), 7 attachment, 19 box, 20 service.
                body += Wire.fieldBytes(
                    2,
                    Wire.fieldString(1, m.id) + Wire.fieldString(2, m.text) +
                        Wire.fieldVarint(3, m.date) + Wire.fieldString(4, m.address) +
                        (if (m.attachment) Wire.fieldVarint(7, 1) else ByteArray(0)) +
                        Wire.fieldString(19, folder(m.box)) + Wire.fieldVarint(20, m.service),
                )
            }
            body += Wire.fieldVarint(5, RESPONSE_FILE_BUS) + Wire.fieldString(7, thread?.toString() ?: key.ifEmpty { "0" })
            answer(mux, reply, MT_LOAD_MESSAGES, body, chunked)
            requests.finish(id, "${rows.size} messages", failed = false, bytes = body.size.toLong())
        } catch (e: Exception) {
            requests.finish(id, "failed: ${e.message}", failed = true)
        }
    }

    /** A chat from the notifications, newest first, in the same shape as the store's messages. */
    private fun recentMessages(key: String, thread: Long?, numbers: List<String>, count: Int): List<Message> {
        val chat = recent.find(key) ?: thread?.let { recent.find(it.toString()) } ?: recent.withNumber(numbers) ?: return emptyList()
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
        val viaApp = text.isNotBlank() && (chat || replies.has(thread) || replies.isChat(thread))
        val id = requests.start("${if (viaApp) "messages" else "sms"}://send/${to.joinToString(",").ifEmpty { thread }}", RequestSource.SMS)
        val error = when {
            viaApp -> replies.reply(context, thread, text)
            text.isBlank() -> "Empty message"
            !context.allows(Manifest.permission.SEND_SMS) -> "SMS not allowed in Visor"
            to.isEmpty() -> "No recipient"
            to.size > 1 -> "Group texts are not supported"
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

    /** The numbers of a thread's other side. */
    fun addressesOf(thread: String): List<String> {
        val stored = thread.toLongOrNull()?.takeIf { context.allows(Manifest.permission.READ_SMS) }?.let { conversations(1, it).firstOrNull()?.addresses }
        return stored ?: recent.find(thread)?.numbers.orEmpty()
    }

    private class Conversation(val id: Long, val date: Long, val addresses: List<String>, val snippet: String)

    /** A thread for the list: from the store, or a remembered chat (its id is the notification's thread). */
    private class Listed(val id: String, val numbers: List<String>, val date: Long, val snippet: String, val title: String, val group: Boolean) {
        /** The group's own name, else its people's, each as [called] gives a number. */
        fun name(called: (String) -> String): String = if (group && title.isNotBlank()) title else numbers.joinToString(", ") { called(it) }.ifEmpty { title }
    }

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

    private class Message(val id: String, val text: String, val date: Long, val address: String, val box: Int, val service: Long, val attachment: Boolean)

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
                val (text, kind) = mmsText(id)
                // An MMS keeps its date in seconds.
                mms += Message("content://mms/$id", text.ifBlank { kind.orEmpty() }, c.getLong(1) * 1000, mmsAddress(id, box), box, SERVICE_MMS, kind != null)
            }
        }
        return (out + mms).sortedByDescending { it.date }.take(count)
    }

    /** An MMS's text parts, and a word for its picture or video when it has one. */
    private fun mmsText(id: Long): Pair<String, String?> {
        val text = StringBuilder()
        var kind: String? = null
        context.contentResolver.query(MMS_PARTS, arrayOf(Telephony.Mms.Part.CONTENT_TYPE, Telephony.Mms.Part.TEXT), "${Telephony.Mms.Part.MSG_ID} = ?", arrayOf(id.toString()), null)?.use { c ->
            while (c.moveToNext()) {
                val type = c.getString(0).orEmpty()
                when {
                    type == "text/plain" -> c.getString(1)?.let { if (text.isNotEmpty()) text.append('\n'); text.append(it) }
                    type.startsWith("image/") -> kind = kind ?: context.getString(R.string.texts_photo)
                    type.startsWith("video/") -> kind = kind ?: context.getString(R.string.texts_video)
                    type != "application/smil" -> kind = kind ?: context.getString(R.string.texts_attachment)
                }
            }
        }
        return text.toString() to kind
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

    /** The contact's name for a number, else the number as the phone writes it. */
    private fun nameOf(number: String): String = context.contactName(number) ?: written(number)

    private fun written(number: String): String {
        val country = context.getSystemService(TelephonyManager::class.java)?.simCountryIso?.uppercase(Locale.ROOT)?.ifEmpty { null } ?: phoneLocale().country
        return PhoneNumberUtils.formatNumber(number, country) ?: number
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
        // For the assistant: the conversations looked through, the ones it gets, and how much of each.
        private const val MAX_SEARCHED = 100
        private const val MAX_CHATS = 5
        private const val MAX_LINES = 5
        private const val MAX_LINE = 500
        private const val DEFAULT_MESSAGES = 25
        private const val MAX_MESSAGES = 100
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

/** The contact's name for a number, or null: none has it, or Visor may not read them. */
internal fun Context.contactName(number: String): String? {
    if (number.none(Char::isDigit) || !allows(Manifest.permission.READ_CONTACTS)) return null
    val uri = Uri.withAppendedPath(PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
    return runCatching {
        contentResolver.query(uri, arrayOf(PhoneLookup.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull()?.takeIf { it.isNotBlank() }
}
