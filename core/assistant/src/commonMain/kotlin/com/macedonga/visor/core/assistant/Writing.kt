package com.macedonga.visor.core.assistant

import com.macedonga.visor.core.protocol.currentTimeMillis
import kotlin.concurrent.Volatile

// An answer while the model still writes it: what of it can be said already, and the providers' streams put together
// into the form an answer has when it comes whole.

/**
 * What is said of an answer while it is written: [say] gets it piece by piece and answers false when no more is wanted.
 * Words that a tool call may still turn into an announcement ("let me check") wait until they are too long for one.
 */
internal class Draft(private val say: (String) -> Boolean, private val strictSure: Boolean = false) {
    // The start of the text being written that was said, and that of the text before it.
    private var given = ""
    private var before = ""
    private var over = false
    private val all = StringBuilder()

    var begun = false
        private set

    /** Some of the text now being written is out: asked again, the model would say it twice. */
    @Volatile
    var saying = false
        private set

    /** When the model last sent anything. */
    @Volatile
    var heardAt = 0L

    /** All that was said so far. */
    val said: String get() = all.toString().trim()

    /** The model is asked, for the first time or again. */
    fun ask() {
        another()
        saying = false
        heardAt = currentTimeMillis()
    }

    private fun another() {
        if (given.isNotEmpty()) before = given
        given = ""
    }

    /** [text] is what the model has written so far; [sure] when it can only be the answer. */
    fun hear(text: String, sure: Boolean) {
        if (over || !follow(text) || (given.isEmpty() && !sure && (strictSure || pieceEnd(text, 0, SURE_LENGTH, ended = false) < 0))) return
        while (!over) {
            val end = pieceEnd(text, given.length, if (begun) NEXT_PIECE else FIRST_PIECE, ended = false)
            if (end < 0) return
            give(text, end)
        }
    }

    /** [text] is the whole answer: what is left of it is said, if any of it was. */
    fun finish(text: String) {
        if (!begun || !follow(text)) return
        for (piece in piecesOf(text.substring(given.length))) if (!over) give(text, given.length + piece.length)
    }

    // Finds in [text] what was said of it; false while it may yet turn out to be what was said before a tool.
    private fun follow(text: String): Boolean {
        if (given.isNotEmpty() && !text.startsWith(given)) {
            if (text.commonPrefixWith(given).length >= given.length / 2) given = text.take(given.length) else another()
        }
        if (given.isEmpty() && before.isNotEmpty()) {
            if (text.startsWith(before)) given = before else if (before.startsWith(text)) return false
        }
        return true
    }

    private fun give(text: String, end: Int) {
        val piece = text.substring(given.length, end)
        val apart = given.isEmpty() && begun
        if (sounds(piece)) {
            if (!say(if (apart) " $piece" else piece)) {
                over = true
                return
            }
            all.append(if (apart) " " else "").append(piece)
            begun = true
            saying = true
        }
        given = text.substring(0, end)
    }

    private companion object {
        // Longer than a model takes to announce a tool.
        const val SURE_LENGTH = 100
    }
}

/** The server answered a request for a stream with something that is none, or with one that ends in the middle. */
internal class NoStream(message: String) : IllegalStateException(message)

/** An answer put together from the events of its stream. */
internal interface Pieces {
    /** The answer so far, as it is when it comes whole. */
    val answer: JSONObject

    /** Nothing of it is missing. */
    val whole: Boolean

    /** The last event has come. */
    val ended: Boolean get() = false

    fun take(event: JSONObject)
}

/** Reads a stream by [line] into [pieces], with [heard] told of the answer after each event. A server that answers in one piece is read so. */
internal suspend fun readPieces(pieces: Pieces, line: suspend () -> String?, heard: (JSONObject) -> Unit): JSONObject {
    var any = false
    while (!pieces.ended) {
        val text = line() ?: break
        if (!any && text.trimStart().startsWith("{")) return JSONObject(text + "\n" + readRest(line))
        if (!text.startsWith("data:")) continue
        val data = text.removePrefix("data:").trim()
        if (data == "[DONE]") break
        val event = runCatching { JSONObject(data) }.getOrNull() ?: continue
        any = true
        pieces.take(event)
        heard(pieces.answer)
    }
    if (!any) throw NoStream("the server sent no answer")
    if (!pieces.whole) throw NoStream("the answer stopped before it was complete")
    return pieces.answer
}

/** The lines still to come, as one text. */
internal suspend fun readRest(line: suspend () -> String?): String = buildString { while (true) append(line() ?: break).append('\n') }

/** The error a stream tells of, where there is no status left to say it: the one it stands for, or the server's own fault. */
internal fun failedMidway(error: JSONObject?): Nothing {
    val kinds = listOfNotNull(error?.opt("type"), error?.opt("code"), error?.opt("status")).map { it.toString().lowercase() }
    val code = (error?.opt("code") as? Number)?.toInt()?.takeIf { it in 400..599 } ?: when {
        kinds.any { "overloaded" in it } -> 529
        kinds.any { "rate_limit" in it || "quota" in it } -> 429
        kinds.any { "authentication" in it } -> 401
        kinds.any { "invalid_request" in it } -> 400
        else -> 502
    }
    val words = error?.optString("message").orEmpty().ifEmpty { "no reason given" }
    throw ModelRefused(code, words, refusalOf(code, "${kinds.joinToString(" ")} $words"))
}

private fun JSONObject.textAt(name: String): String = if (isNull(name)) "" else optString(name)

private fun JSONObject.append(name: String, more: String) = put(name, textAt(name) + more)

/** Claude's Messages API: blocks, each opened, added to and closed. */
internal class ClaudePieces : Pieces {
    private var message = JSONObject()
    private val blocks = ArrayList<JSONObject>()
    private val inputs = HashMap<Int, StringBuilder>()
    override var ended = false
        private set
    override val whole get() = ended

    // An empty block is refused when it goes back.
    override val answer: JSONObject
        get() = message.put("content", JSONArray(blocks.filterNot { it.optString("type") == "text" && it.textAt("text").isEmpty() }))

    override fun take(event: JSONObject) {
        val at = event.optInt("index", -1)
        when (event.optString("type")) {
            "message_start" -> message = event.getJSONObject("message")
            "content_block_start" -> blocks += event.getJSONObject("content_block")
            "content_block_delta" -> {
                val block = blocks.getOrNull(at) ?: return
                val delta = event.getJSONObject("delta")
                when (delta.optString("type")) {
                    "text_delta" -> block.append("text", delta.optString("text"))
                    "thinking_delta" -> block.append("thinking", delta.optString("thinking"))
                    "signature_delta" -> block.append("signature", delta.optString("signature"))
                    "input_json_delta" -> inputs.getOrPut(at) { StringBuilder() }.append(delta.optString("partial_json"))
                    "citations_delta" -> (block.optJSONArray("citations") ?: JSONArray().also { block.put("citations", it) }).put(delta.opt("citation"))
                }
            }
            "content_block_stop" -> inputs[at]?.takeIf { it.isNotBlank() }?.let { input ->
                blocks.getOrNull(at)?.put("input", runCatching { JSONObject(input.toString()) }.getOrDefault(JSONObject()))
            }
            "message_delta" -> event.optJSONObject("delta")?.let { d -> d.keys().forEach { message.put(it, d.opt(it)) } }
            "message_stop" -> ended = true
            "error" -> failedMidway(event.optJSONObject("error"))
        }
    }
}

/** Chat Completions: the message in deltas. What a server adds of its own (a signature, its reasoning) is kept, to go back with it. */
internal class ChatPieces : Pieces {
    private val message = JSONObject("""{"role":"assistant","content":null}""")
    private val calls = ArrayList<Pair<Int, JSONObject>>()
    private var reason = ""

    // Some servers never say why they ended. Without it a tool's input may be cut.
    override val whole get() = reason.isNotEmpty() || calls.isEmpty()

    override val answer: JSONObject
        get() {
            if (calls.isNotEmpty()) message.put("tool_calls", JSONArray(calls.map { it.second }))
            return JSONObject().put("choices", JSONArray().put(JSONObject().put("message", message).put("finish_reason", reason)))
        }

    override fun take(event: JSONObject) {
        event.optJSONObject("error")?.let(::failedMidway)
        val choice = event.optJSONArray("choices")?.optJSONObject(0) ?: return
        choice.textAt("finish_reason").ifEmpty { null }?.let { reason = it }
        val delta = choice.optJSONObject("delta") ?: choice.optJSONObject("message") ?: return
        for (key in delta.keys()) {
            if (delta.isNull(key)) continue
            val value = delta.get(key)
            when {
                key == "tool_calls" -> (value as? JSONArray)?.objects()?.forEach(::call)
                key in WRITTEN && value is String -> message.append(key, value)
                value is JSONArray -> (message.optJSONArray(key) ?: JSONArray().also { message.put(key, it) }).let { all -> value.objects().forEach(all::put) }
                else -> message.put(key, value)
            }
        }
    }

    private fun call(piece: JSONObject) {
        val at = if (piece.has("index")) piece.optInt("index") else calls.lastOrNull()?.first ?: 0
        val id = piece.textAt("id")
        // Some servers give every call the same index: another id is another call.
        val call = calls.lastOrNull { it.first == at }?.second?.takeIf { id.isEmpty() || it.textAt("id").isEmpty() || it.textAt("id") == id }
            ?: JSONObject().put("type", "function").put("function", JSONObject().put("arguments", "")).also { calls += at to it }
        for (key in piece.keys()) if (key != "index" && key != "function" && piece.textAt(key).isNotEmpty()) call.put(key, piece.get(key))
        val function = piece.optJSONObject("function") ?: return
        val into = call.getJSONObject("function")
        for (key in function.keys()) {
            if (key == "arguments") into.append(key, function.textAt(key)) else if (function.textAt(key).isNotEmpty()) into.put(key, function.get(key))
        }
    }

    private companion object {
        val WRITTEN = setOf("content", "reasoning", "reasoning_content", "refusal")
    }
}

/** The Responses API: output items, their text in deltas, then the response. [failed] words an error the way the caller does. */
internal class ResponsePieces(private val failed: (JSONObject?) -> Nothing = { failedMidway(it?.optJSONObject("error") ?: it) }) : Pieces {
    private var response: JSONObject? = null
    private val items = LinkedHashMap<Int, JSONObject>()
    private val texts = HashMap<Int, String>()
    private val done = HashSet<Int>()

    /** How many of each event came, for the log. */
    val seen = LinkedHashMap<String, Int>()
    override val ended get() = response != null
    override val whole get() = ended
    override val answer: JSONObject get() = response ?: JSONObject().put("output", JSONArray(items.values))

    override fun take(event: JSONObject) {
        val type = event.optString("type")
        seen[type] = (seen[type] ?: 0) + 1
        val at = event.optInt("output_index")
        when (type) {
            "response.output_item.added" -> event.optJSONObject("item")?.let { items[at] = it }
            "response.output_item.done" -> event.optJSONObject("item")?.let {
                items[at] = it
                done += at
            }
            "response.output_text.delta" -> {
                val text = texts[at].orEmpty() + event.optString("delta")
                texts[at] = text
                items.getOrPut(at) { JSONObject().put("type", "message").put("role", "assistant") }
                    .put("content", JSONArray().put(JSONObject().put("type", "output_text").put("text", text)))
            }
            // The items count, not the last event, which may come without them. A tool's call cut half way is none.
            "response.completed", "response.incomplete" -> response = event.getJSONObject("response").apply {
                val whole = items.filterKeys { it in done || it in texts }.values
                if ((optJSONArray("output")?.length() ?: 0) == 0 && whole.isNotEmpty()) put("output", JSONArray(whole))
            }
            // Mid-stream there is no status: a failure counts as the server's, unless [failed] knows better.
            "response.failed" -> failed(event.optJSONObject("response"))
            "error" -> failed(event)
        }
    }
}

/** Gemini's own API: each event a response with the parts since the last one, which go back exactly as they came. */
internal class GeminiPieces : Pieces {
    private val parts = ArrayList<JSONObject>()
    private var candidate: JSONObject? = null
    private var reason = ""
    private var feedback: JSONObject? = null
    override val whole get() = reason.isNotEmpty() || feedback != null

    override val answer: JSONObject
        get() = JSONObject().apply {
            feedback?.let { put("promptFeedback", it) }
            candidate?.let {
                val content = JSONObject().put("role", "model").put("parts", JSONArray(parts))
                put("candidates", JSONArray().put(JSONObject().put("content", content).put("finishReason", reason)))
            }
        }

    override fun take(event: JSONObject) {
        event.optJSONObject("error")?.let(::failedMidway)
        event.optJSONObject("promptFeedback")?.let { feedback = it }
        val next = event.optJSONArray("candidates")?.optJSONObject(0) ?: return
        candidate = next
        next.textAt("finishReason").ifEmpty { null }?.let { reason = it }
        next.optJSONObject("content")?.optJSONArray("parts")?.objects()
            ?.filterTo(parts) { !(it.length() == 1 && it.has("text") && it.textAt("text").isEmpty()) }
    }
}
