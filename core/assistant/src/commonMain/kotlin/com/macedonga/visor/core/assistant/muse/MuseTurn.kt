package com.macedonga.visor.core.assistant.muse

import com.macedonga.visor.core.assistant.JSONArray
import com.macedonga.visor.core.assistant.JSONObject

/**
 * One question to Muse, followed through the events of its chat: the SDK's MuseTurn. [ack] is Muse's answer to the
 * send, which names the question. [fresh]: the question made the chat, so all that comes is about it. Times are in
 * milliseconds on a clock that only runs forward.
 */
internal class MuseTurn(ack: JSONObject, private val chat: String, fresh: Boolean, now: Long) {
    private class Reply {
        var text = ""
        var done = false
    }

    private val asked: Set<String> = (ack.optJSONObject("result") ?: ack).let { r -> listOf("message_id", "reply_to_message_id").mapNotNull { r.words(it) } }.toSet()
        .also { check(it.isNotEmpty()) { "Muse did not take the question" } }
    private val replies = LinkedHashMap<String, Reply>()
    private val others = HashSet<String>()

    // The answer follows the question's own row, until another question's.
    private var ours = fresh
    private var busy = false
    private var finished = false
    private var changed = now
    private var lastRow = Long.MIN_VALUE
    private var lastLive = Long.MIN_VALUE

    val text: String get() = replies.values.map { it.text.trim() }.filter { it.isNotEmpty() }.joinToString("\n\n")

    /** Muse is done: it said so, or every reply is whole and it has been quiet for a while. */
    fun answered(now: Long): Boolean {
        if (busy || replies.values.any { !it.done }) return false
        val quiet = now - changed
        return if (text.isNotEmpty()) finished || quiet >= QUIET_MS
        else finished && quiet >= if (replies.isEmpty()) QUIET_MS else LATE_TEXT_MS
    }

    fun hear(event: JSONObject, now: Long) {
        val payload = event.optJSONObject("payload") ?: return
        val name = event.words("event") ?: return
        if (repeated(event, name)) return
        val where = payload.words("session_id") ?: event.words("session_id")
        if (where != null && where != chat) return
        val id = payload.words("message_id") ?: event.words("message_id") ?: payload.words("id")
        if (name == "message.user") {
            ours = id in asked
            return
        }
        val parent = payload.words("reply_to_message_id") ?: payload.words("parent_message_id")
        if (!ours && parent !in asked && bare(id) !in replies && bare(parent) !in replies) return
        when (name) {
            "agent.status", "task.status" -> status(name, payload, parent, now)
            "delta.message_start", "delta.text_append", "delta.message_done", "message.assistant" -> message(name, payload, bare(id), parent, now)
        }
    }

    // The chat's rows and its live events are numbered apart.
    private fun repeated(event: JSONObject, name: String): Boolean {
        val seq = (event.opt("seq") as? Number)?.toLong() ?: return false
        if (name == "message.user" || name == "message.assistant") {
            if (seq <= lastRow) return true
            lastRow = seq
        } else {
            if (seq <= lastLive) return true
            lastLive = seq
        }
        return false
    }

    private fun status(name: String, payload: JSONObject, parent: String?, now: Long) {
        if (parent != null && parent !in asked && bare(parent) !in replies) return
        val status = payload.opt("status") as? String
        val activity = payload.opt("activity_code") as? String
        if (name == "task.status" && status != null) finished = status in ENDED
        if (activity != null) busy = activity !in IDLE && activity !in ENDED
        else if (status != null) busy = status !in IDLE && status !in ENDED
        if (name == "task.status" && finished) busy = false
        changed = now
    }

    private fun message(name: String, payload: JSONObject, id: String?, parent: String?, now: Long) {
        if (id == null || payload.opt("role") == "user") return
        val from = parent?.takeIf { bare(it) != id }
        if (parent != null && from == null && id !in replies) return
        if (from != null && from !in asked && bare(from) !in replies) {
            if (id !in replies) others += id
            return
        }
        if (id in others) return
        val reply = replies.getOrPut(id) { Reply() }
        changed = now
        if (name == "delta.text_append" && !reply.done) reply.text += payload.opt("text") as? String ?: ""
        // Once a reply is whole only its row changes it: a late live event is an old copy. A row that is not ready yet
        // may show a draft, and never empties one.
        if (name == "message.assistant" || name == "delta.message_done" && !reply.done) {
            val ready = name == "delta.message_done" || payload.opt("display_text_ready") != false
            val whole = wholeText(payload, id)
            if (whole != null && (ready || whole.isNotEmpty() && !reply.done)) reply.text = whole
            if (ready) reply.done = true
        }
    }

    private fun wholeText(payload: JSONObject, id: String): String? =
        payload.opt("display_text") as? String ?: ownRow(payload.opt("transcript"), id) ?: payload.words("content")

    private fun ownRow(transcript: Any?, id: String): String? {
        if (transcript is String) return transcript
        val rows = (transcript as? JSONObject)?.optJSONArray("messages") ?: return null
        val row = rows.each().lastOrNull { it.opt("role") == "assistant" && bare(it.words("id")) == id } ?: return null
        val content = row.optJSONArray("content") ?: return null
        return content.each().filter { it.opt("type") == "text" && (it.opt("recipient") as? String)?.trim()?.lowercase() != "commentary" }
            .mapNotNull { it.words("text") }.joinToString("\n")
    }

    private companion object {
        const val QUIET_MS = 3_000L
        const val LATE_TEXT_MS = 1_000L
        val IDLE = setOf("", "idle", "online")
        val ENDED = setOf("completed", "failed", "errored", "cancelled", "canceled")

        /** A message is one whether its row or a live event names it. */
        fun bare(id: String?): String? = id?.removePrefix("assistant-msg-")?.ifEmpty { null }

        fun JSONArray.each(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }
    }
}

/** The text at [name]; null when there is none. */
internal fun JSONObject.words(name: String): String? = (opt(name) as? String)?.ifEmpty { null }
