package com.macedonga.visor.core.assistant

import com.macedonga.visor.core.assistant.mcp.ToolAction
import com.macedonga.visor.core.assistant.mcp.ToolResult
import com.macedonga.visor.core.protocol.currentTimeMillis
import kotlin.math.abs

/**
 * The phone's own things the model may use for the wearer. Each answer is in words for the model: [HandsetDone.failed]
 * when it did not work, with why.
 */
interface Handset {
    /**
     * Calls [who]: a contact's name, with [kind] (mobile, home, work) when the wearer said it, or a number; on WhatsApp
     * when [whatsApp].
     */
    suspend fun call(who: String, kind: String, whatsApp: Boolean): HandsetDone

    /** Texts [message] to [who], named as for [call]. */
    suspend fun text(who: String, kind: String, message: String): HandsetDone

    /** The last [count] calls in the phone's call log, newest first; only missed ones when [missed]; by number alone without [names]. */
    suspend fun recentCalls(count: Int, missed: Boolean, names: Boolean): HandsetDone

    /**
     * The newest conversations in the phone's own texts, read or not, of those [wanted] takes by their name and app;
     * null when Visor may not read them. People go by their number without [names].
     */
    suspend fun texts(names: Boolean, wanted: (name: String, app: String) -> Boolean): List<PhoneChat>? = null

    /** Rings the phone so the wearer can find it, or stops it when [stop]. */
    suspend fun findPhone(stop: Boolean): HandsetDone

    /** Where the phone is: its address and coordinates. */
    suspend fun location(): HandsetDone

    /** The phone's battery, connection and sound: ringing, vibrate or silent, and Do not disturb. */
    fun status(): HandsetDone

    /** The events on the phone's calendars for [days] days from [from] days after today (0 today, 1 tomorrow). */
    suspend fun calendar(from: Int, days: Int): HandsetDone

    /** The weather now and for [days] days from today, in [place], or where the phone is when [place] is empty. */
    suspend fun weather(place: String, days: Int): HandsetDone

    /** The wearer's reminders; null on a phone that keeps none. */
    val reminders: Reminders? get() = null

    /** Where new events go; null on a phone without calendars. */
    val datebook: Datebook? get() = null

    /** Whether this phone does [tool], one of [HandsetTools]' names: all of them unless it says. */
    fun offers(tool: String): Boolean = true
}

/**
 * What a phone action did: the words the model reads, whether it failed, and whom it was for, for the diary. [asked]:
 * nothing was done, the wearer has to choose first.
 */
data class HandsetDone(val text: String, val failed: Boolean = false, val subject: String = "", val asked: Boolean = false)

/** What the wearer can keep from the model on the phone, as the model calls it, with the [tools] that read it. */
enum class PhoneData(val words: String, vararg val tools: String) {
    /** Names for numbers: without them the model calls and texts only numbers. */
    CONTACTS("contacts"),
    CALLS("call history", "recent_calls"),
    MESSAGES("messages and notifications", "messages", "reply_message", "notifications"),
    CALENDAR("calendar", "calendar", "add_event"),
    LOCATION("location", "location"),
}

/** [Handset] and the phone's notifications ([messaging]) as tools for the model, without what the wearer has [withheld]. */
internal class HandsetTools(private val handset: Handset, private val withheld: () -> Set<PhoneData>, private val messaging: () -> Messaging?) {

    private val plans = PlanTools(handset.reminders, handset.datebook)

    private val own: List<Triple<String, String, JSONObject>> = listOf(
        Triple(
            "call",
            "Call a contact or a number from the wearer's phone. When several contacts or numbers match, the result lists them: " +
                "ask the wearer which, then call again. Never say a call started unless this tool says so.",
            schema(
                "who" to text("The contact's name as the wearer said it, or a number the wearer said or a search gave."),
                "kind" to text("The number's kind, only when the wearer said it.", "mobile", "home", "work", "other"),
                "app" to text("whatsapp only when the wearer asked for a WhatsApp call.", "phone", "whatsapp"),
                required = listOf("who"),
            ),
        ),
        Triple(
            "send_text",
            "Send a text message (SMS) from the wearer's phone to a contact or a number. Send the wearer's own words. When " +
                "the recipient or the words are unclear, ask first. Never say it was sent unless this tool says so.",
            schema(
                "to" to text("The contact's name as the wearer said it, or the number."),
                "text" to text("The message, as the wearer dictated it."),
                "kind" to text("The number's kind, only when the wearer said it.", "mobile", "home", "work", "other"),
                required = listOf("to", "text"),
            ),
        ),
        Triple(
            "messages",
            "Read the messages waiting in the phone's notifications (texts, WhatsApp, Telegram and other chats), newest first, " +
                "and, where Visor may read texts, the ones already seen.",
            schema("from" to text("A person, group or app to keep only their conversations; empty for all.")),
        ),
        Triple(
            "notifications",
            "Read the notifications on the phone from every app, newest first: mail, deliveries, reminders, news. For chats use messages.",
            schema("from" to text("An app, or a word in it, to keep only those; empty for all.")),
        ),
        Triple(
            "reply_message",
            "Reply in a conversation from the phone's notifications, through its own app. Send the wearer's own words; ask " +
                "first when they are unclear. Never say it was sent unless this tool says so.",
            schema(
                "to" to text("The conversation's name, as messages lists it or the wearer says it."),
                "app" to text("The app, only when the wearer named it."),
                "text" to text("The reply, as the wearer dictated it."),
                required = listOf("to", "text"),
            ),
        ),
        Triple(
            "recent_calls",
            "The calls in the phone's call log, newest first: who called the wearer, whom they called, and the missed ones.",
            schema(
                "count" to prop("integer", "How many, 1 to 20; 5 when the wearer did not say."),
                "missed" to prop("boolean", "True for missed calls only."),
            ),
        ),
        Triple(
            "find_phone",
            "Ring the wearer's phone loudly, even on silent, so they can find it. It stops by itself when the phone's screen turns on.",
            schema("stop" to prop("boolean", "True to stop the ringing.")),
        ),
        Triple(
            "location",
            "Where the wearer is now, from the phone: the street address and coordinates. Use it for questions about " +
                "here, such as where am I or what is near.",
            schema(),
        ),
        Triple(
            "phone_status",
            "The phone's own battery and charging, its internet connection, and whether it rings, vibrates or is silent, with Do not disturb.",
            schema(),
        ),
        Triple(
            "calendar",
            "The events on the wearer's calendars, in time order, for today or the days they ask about.",
            schema(
                "from" to prop("integer", "The first day, in days from today: 0 today, 1 tomorrow. 0 when the wearer did not say."),
                "days" to prop("integer", "How many days, 1 to 14. 1 when the wearer did not say."),
            ),
        ),
        Triple(
            "weather",
            "The weather now, the next hours and the coming days, where the wearer is or in a place they name. Use it for " +
                "any question about the weather, rain or temperature, rather than a web search.",
            schema(
                "place" to text("A town or city the wearer named; empty for where the wearer is."),
                "days" to prop("integer", "How many days from today, 1 to 7: 1 for today, 2 to include tomorrow. 1 when the wearer did not say."),
            ),
        ),
    ).filter { handset.offers(it.first) }

    private val all = own + plans.tools

    val tools: List<Triple<String, String, JSONObject>> get() = withheld().let { off -> all.filter { (name) -> off.none { name in it.tools } } }

    val prompt: String get() {
        val off = withheld().filter { data -> data.tools.isEmpty() || all.any { it.first in data.tools } }
        return " On the phone you can also " + tools.joinToString(", ") { CLAUSES.getValue(it.first) } + "." +
            (if (off.isEmpty()) "" else " The wearer keeps their ${off.joinToString(" and ") { it.words }} from you, in Visor, Settings > " +
                "Phone access. Say so when they ask for something that needs it, and never guess it.") +
            if (PhoneData.CONTACTS in off) " Call and text only a number the wearer says." else ""
    }

    /**
     * Runs [name] when it is one of these tools: what the model is told, and the diary's line for it. Null for another
     * tool. A live session keeps the tools it opened with, so what is withheld is refused here too.
     */
    suspend fun run(name: String, input: JSONObject): Pair<ToolResult, ToolAction?>? = when {
        !handset.offers(name) -> null
        else -> refusal(name, input)?.let { ToolResult(it, true) to null } ?: perform(name, input)
    }

    /** What the model is told when [name] needs something the wearer has withheld; null when it may go. */
    private fun refusal(name: String, input: JSONObject): String? {
        val off = withheld()
        val who = input.optString(if (name == "call") "who" else "to").trim()
        val (kept, then) = off.firstOrNull { name in it.tools }?.let { it to "Tell them so." }
            ?: (PhoneData.CONTACTS to "Ask them for the number.").takeIf { (name == "call" || name == "send_text") && who.isNotEmpty() && !isPhoneNumber(who) }
            ?: (PhoneData.LOCATION to "Ask them which town they mean.").takeIf { name == "weather" && input.optString("place").isBlank() }
            ?: return null
        return if (kept in off) "The wearer keeps their ${kept.words} from you, in Visor, Settings > Phone access. $then" else null
    }

    private suspend fun perform(name: String, input: JSONObject): Pair<ToolResult, ToolAction?>? = when (name) {
        "call" -> {
            val who = input.optString("who").trim()
            if (who.isEmpty()) ToolResult("no one to call", true) to null
            else acted(handset.call(who, input.optString("kind").trim(), input.optString("app").trim().equals("whatsapp", true)), "Call", "call", who)
        }
        "send_text" -> {
            val to = input.optString("to").trim()
            val message = input.optString("text").trim()
            when {
                to.isEmpty() -> ToolResult("no one to text", true) to null
                message.isEmpty() -> ToolResult("no message; ask the wearer what to say", true) to null
                else -> acted(handset.text(to, input.optString("kind").trim(), message), "Text", "send_text", to)
            }
        }
        "messages" -> messages(input.optString("from").trim()) to null
        "notifications" -> notifications(input.optString("from").trim()) to null
        "location" -> handset.location().let { ToolResult(it.text, it.failed) to null }
        "phone_status" -> handset.status().let { ToolResult(it.text, it.failed) to null }
        "calendar" -> handset.calendar(input.optInt("from", 0).coerceIn(-7, 365), input.optInt("days", 1).coerceIn(1, 14)).let {
            ToolResult(it.text, it.failed) to null
        }
        "weather" -> handset.weather(input.optString("place").trim(), input.optInt("days", 1).coerceIn(1, 7)).let {
            ToolResult(it.text, it.failed) to null
        }
        "find_phone" -> {
            val stop = input.optBoolean("stop")
            val done = handset.findPhone(stop)
            ToolResult(done.text, done.failed) to if (stop) null else ToolAction("", "Ring the phone", !done.failed, kind = "find_phone")
        }
        "recent_calls" -> handset.recentCalls(input.optInt("count", 5).coerceIn(1, 20), input.optBoolean("missed"), withNames()).let {
            ToolResult(it.text, it.failed) to null
        }
        "reply_message" -> {
            val to = input.optString("to").trim()
            val message = input.optString("text").trim()
            when {
                to.isEmpty() -> ToolResult("no conversation named", true) to null
                message.isEmpty() -> ToolResult("no reply; ask the wearer what to say", true) to null
                else -> reply(to, input.optString("app").trim(), message)
            }
        }
        else -> plans.run(name, input)
    }

    private fun withNames() = PhoneData.CONTACTS !in withheld()

    private suspend fun messages(from: String): ToolResult {
        val phone = messaging()
        val all = phone?.chats().orEmpty()
        val waiting = all.filter { from.isEmpty() || matches(it, from) }
        // Texts already seen are for a person or an app the wearer names, or for when nothing waits.
        val texts = if (from.isEmpty() && waiting.isNotEmpty()) null else {
            handset.texts(withNames()) { name, app -> from.isEmpty() || named(name, from) || plain(app).contains(plain(from)) }
        }
        if (phone == null && texts == null) return ToolResult(NO_LISTENER, true)
        val shown = waiting.flatMap { it.lines }
        val seen = texts.orEmpty().map { chat -> chat.copy(lines = chat.lines.filterNot { l -> shown.any { it.text == l.text && abs(it.time - l.time) < MINUTE_MS } }) }
            .filter { it.lines.isNotEmpty() }
        val told = listOfNotNull(
            waiting.joinToString("\n") { told(it, if (it.canReply) "" else " (no reply from here)") }.ifEmpty {
                (if (from.isEmpty()) "No messages in the phone's notifications." else "No messages from $from in the phone's notifications.") +
                    all.takeIf { seen.isEmpty() && it.isNotEmpty() }?.let { others -> " There are some from ${others.joinToString("; ") { it.conversation.sender }}." }.orEmpty()
            }.takeIf { phone != null },
            seen.takeIf { it.isNotEmpty() }?.let { "Texts stored on the phone, answered with send_text:\n" + it.joinToString("\n") { chat -> told(chat, "") } },
            NO_LISTENER.takeIf { phone == null },
        )
        return ToolResult(told.joinToString("\n"), false)
    }

    private fun told(chat: PhoneChat, note: String): String {
        val c = chat.conversation
        return "[${c.app}] ${c.sender}${if (chat.group) " (group)" else ""}$note: " +
            chat.lines.joinToString(" / ") { "${clock(it.time)} ${it.sender.ifEmpty { "the wearer" }}: ${it.text}" }
    }

    private fun notifications(from: String): ToolResult {
        val phone = messaging() ?: return ToolResult(NO_LISTENER, true)
        val all = phone.notices()
        val shown = all.filter { n -> listOf(n.app, n.title, n.text).any { plain(it).contains(plain(from)) } }
        if (shown.isEmpty()) {
            return ToolResult(if (all.isEmpty()) "No notifications on the phone." else "No notifications from $from. There are some from ${all.map { it.app }.distinct().joinToString("; ")}.", false)
        }
        val more = shown.size - MAX_NOTICES
        return ToolResult(
            shown.take(MAX_NOTICES).joinToString("\n") { "[${it.app}] ${clock(it.time)} ${listOf(it.title, it.text.take(MAX_NOTICE)).filter(String::isNotEmpty).joinToString(": ")}" } +
                if (more > 0) "\nAnd $more older." else "",
            false,
        )
    }

    private fun reply(to: String, app: String, message: String): Pair<ToolResult, ToolAction?> {
        val phone = messaging() ?: return ToolResult(NO_LISTENER, true) to null
        val found = phone.chats().filter { matches(it, to) && (app.isEmpty() || plain(it.conversation.app).contains(plain(app))) }
        val chat = found.singleOrNull() ?: found.singleOrNull { plain(it.conversation.sender) == plain(to) }
            ?: return if (found.isEmpty()) {
                ToolResult("No conversation with $to in the phone's notifications. For a text message, use send_text.", false) to null
            } else {
                ToolResult("Several conversations match: ${found.joinToString("; ") { "${it.conversation.sender} on ${it.conversation.app}" }}. Ask the wearer which one.", false) to null
            }
        val c = chat.conversation
        if (!chat.canReply) return ToolResult("${c.app} takes no reply from its notification.", true) to null
        val why = phone.reply(c, message)
        val ok = why == null
        return ToolResult(if (ok) "Sent to ${c.sender} on ${c.app}: \"$message\"." else "The reply to ${c.sender} did not go: $why.", !ok) to
            ToolAction("", "Reply · ${c.sender}", ok, kind = "reply_message", subject = c.sender)
    }

    /** A conversation named [what]: by its name, a sender in it, or its app. */
    private fun matches(chat: PhoneChat, what: String): Boolean {
        val w = plain(what)
        return named(chat.conversation.sender, what) || plain(chat.conversation.app).contains(w) || chat.lines.any { named(it.sender, what) }
    }

    /** Whether [name] is [what]'s: it holds it, or is the same name in another alphabet. */
    private fun named(name: String, what: String) = plain(name).contains(plain(what)) || isNamed(what, name)

    /** The result, and the diary's line "[what] · whom" for an action that went or failed; none when the wearer has to choose. */
    private fun acted(done: HandsetDone, what: String, kind: String, asked: String): Pair<ToolResult, ToolAction?> {
        if (done.asked) return ToolResult(done.text, false) to null
        val whom = done.subject.ifEmpty { asked }
        return ToolResult(done.text, done.failed) to ToolAction("", "$what · $whom", !done.failed, kind = kind, subject = whom)
    }

    companion object {
        private const val MINUTE_MS = 60_000L
        private const val MAX_NOTICES = 20
        private const val MAX_NOTICE = 400

        // What each tool does, in the prompt's words.
        val CLAUSES = mapOf(
            "call" to "call a contact or a number with call, at once when the wearer asks",
            "send_text" to "send a text message with send_text",
            "set_reminder" to "set or change a reminder with set_reminder",
            "reminders" to "read the wearer's reminders with reminders",
            "delete_reminder" to "delete one with delete_reminder",
            "add_event" to "put an event on the wearer's calendar with add_event",
            "messages" to "read the chats in the phone's notifications and the texts already seen with messages",
            "notifications" to "read any other app's notifications with notifications",
            "reply_message" to "answer a chat with reply_message",
            "recent_calls" to "say who called with recent_calls",
            "find_phone" to "ring the phone with find_phone",
            "location" to "say where the wearer is with location",
            "phone_status" to "give the phone's battery and connection with phone_status",
            "calendar" to "read the wearer's events with calendar",
            "weather" to "give the weather here or in a place the wearer names with weather",
        )

        const val NO_LISTENER = "Visor cannot see the phone's notifications. Tell the wearer to allow Notification access in Visor, " +
            "Settings > Phone access."

        fun plain(s: String) = s.trim().nfd().replace(Regex("\\p{M}+"), "").lowercase()

        /** "14:02" today, else "Mon 9 Nov 14:02". */
        fun clock(time: Long): String {
            val pattern = if (dayOf(time) == dayOf(currentTimeMillis())) "HH:mm" else "EEE d MMM HH:mm"
            return formatTime(time, pattern)
        }

        fun prop(type: String, help: String): JSONObject = JSONObject().put("type", type).put("description", help)

        fun text(help: String, vararg options: String): JSONObject = JSONObject().put("type", "string").put("description", help)
            .apply { if (options.isNotEmpty()) put("enum", JSONArray(options.toList())) }

        fun schema(vararg fields: Pair<String, JSONObject>, required: List<String> = emptyList()): JSONObject = JSONObject().put("type", "object")
            .put("properties", JSONObject().apply { fields.forEach { (k, v) -> put(k, v) } })
            .put("required", JSONArray(required))
    }
}
