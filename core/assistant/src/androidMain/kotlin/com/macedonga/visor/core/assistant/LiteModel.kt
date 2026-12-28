package com.macedonga.visor.core.assistant

import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.MessageCallback
import com.google.ai.edge.litertlm.OpenApiTool
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import com.google.ai.edge.litertlm.ToolCall
import com.google.ai.edge.litertlm.tool
import kotlin.io.encoding.Base64
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A model file run on this phone, on its graphics chip or its processor. It is asked in the form of Chat Completions.
 * Making one takes seconds. Nothing here is Android's own.
 */
internal class LiteModel(path: String, cache: String, gpu: Boolean) : AutoCloseable {
    private fun backend(gpu: Boolean) = if (gpu) Backend.GPU() else Backend.CPU()

    private val engine = Engine(
        EngineConfig(path, backend(gpu), visionBackend = backend(gpu), maxNumTokens = MAX_TOKENS, maxNumImages = MAX_PICTURES, cacheDir = cache),
    ).apply {
        try {
            initialize()
        } catch (e: Throwable) {
            runCatching { close() }
            throw e
        }
    }

    // A conversation that goes on after a tool, with the messages it has read: the model reads only what is new.
    private class Open(val conversation: Conversation, val rules: String, val read: List<String>)

    private var open: Open? = null
    private val turn = Mutex()

    suspend fun respond(body: JSONObject, heard: (JSONObject) -> Unit): JSONObject = turn.withLock {
        val messages = body.getJSONArray("messages").objects()
        val tools = if (body.optString("tool_choice") == "none") emptyList() else body.optJSONArray("tools")?.objects().orEmpty()
        val system = messages.filter { it.optString("role") == "system" }.joinToString(" ") { it.optString("content") }
        val rules = system + tools.joinToString("")
        val said = messages.filter { it.optString("role") != "system" }
        val texts = said.map { it.toString() }
        val names = said.flatMap { it.optJSONArray("tool_calls")?.objects().orEmpty() }.associate { it.optString("id") to it.getJSONObject("function").getString("name") }

        val last = open
        open = null
        val goesOn = last != null && last.rules == rules && texts.size > last.read.size && texts.take(last.read.size) == last.read
        val next = if (goesOn) turns(said.drop(last.read.size), names) else emptyList()
        val conversation: Conversation
        val message: Message
        if (goesOn && next.size == 1) {
            conversation = last.conversation
            message = next.single()
        } else {
            last?.conversation?.close()
            val all = turns(said, names)
            message = all.last()
            conversation = engine.createConversation(
                ConversationConfig(
                    systemInstruction = Contents.of(system),
                    initialMessages = all.dropLast(1),
                    tools = tools.map { tool(Declared(declared(it.getJSONObject("function")).toString())) },
                    samplerConfig = SamplerConfig(topK = 40, topP = 0.95, temperature = 0.2),
                    automaticToolCalling = false,
                    extraContext = mapOf("enable_thinking" to false),
                    maxOutputToken = body.optInt("max_tokens", 400),
                    thinkingConfig = ThinkingConfig(false),
                ),
            )
        }
        val answer = try {
            write(conversation, message, names.size, heard)
        } catch (e: Throwable) {
            // One cut off half way takes no more questions.
            conversation.close()
            throw e
        }
        val given = answer.getJSONArray("choices").getJSONObject(0).getJSONObject("message")
        if (given.has("tool_calls")) open = Open(conversation, rules, texts + given.toString()) else conversation.close()
        answer
    }

    private suspend fun write(conversation: Conversation, message: Message, first: Int, heard: (JSONObject) -> Unit): JSONObject {
        val text = StringBuilder()
        val calls = ArrayList<ToolCall>()
        val end = CompletableDeferred<Throwable?>()
        conversation.sendMessageAsync(message, object : MessageCallback {
            override fun onMessage(message: Message) {
                message.contents.contents.forEach { if (it is Content.Text) text.append(it.text) }
                calls += message.toolCalls
                heard(answer(text.toString(), calls, first))
            }

            override fun onDone() {
                end.complete(null)
            }

            override fun onError(throwable: Throwable) {
                end.complete(throwable)
            }
        })
        try {
            end.await()?.let {
                val why = it.message.orEmpty()
                throw IllegalStateException(if ("parse" in why && "tool call" in why) "the model wrote a tool call that makes no sense" else why.lineSequence().firstOrNull(String::isNotBlank) ?: "the model stopped", it)
            }
        } finally {
            if (!end.isCompleted) {
                conversation.cancelProcess()
                // It must have let go of the conversation before that is closed.
                withContext(NonCancellable) { withTimeoutOrNull(STOP_MS) { end.await() } }
            }
        }
        return answer(text.toString(), calls, first)
    }

    private fun answer(text: String, calls: List<ToolCall>, first: Int) = chatAnswer(text, calls.map { (if (it.name == CALL_THERE) CALL else it.name) to input(it.arguments) }, first)

    /** [messages] as the engine takes them: the results of one round of tools are one message. */
    private fun turns(messages: List<JSONObject>, names: Map<String, String>): List<Message> {
        val out = ArrayList<Message>()
        val results = ArrayList<Content>()
        fun settle() {
            if (results.isNotEmpty()) out += Message.tool(Contents.of(results.toList()))
            results.clear()
        }
        for (m in messages) {
            if (m.optString("role") == "tool") {
                results += Content.ToolResponse(there(names[m.optString("tool_call_id")].orEmpty()), m.optString("content"))
                continue
            }
            settle()
            if (m.optString("role") == "user") out += Message.user(Contents.of(parts(m.get("content"))))
            else out += Message.model(
                Contents.of(if (m.isNull("content")) "" else m.optString("content")),
                m.optJSONArray("tool_calls")?.objects().orEmpty().map { call ->
                    val function = call.getJSONObject("function")
                    ToolCall(there(function.getString("name")), plain(JSONObject(function.getString("arguments"))))
                },
            )
        }
        settle()
        return out
    }

    private fun there(name: String) = if (name == CALL) CALL_THERE else name

    private fun declared(function: JSONObject) = JSONObject(function.toString()).put("name", there(function.getString("name")))

    private fun parts(content: Any): List<Content> = if (content !is JSONArray) listOf(Content.Text(content.toString())) else content.objects().map {
        if (it.optString("type") == "text") Content.Text(it.getString("text"))
        else Content.ImageBytes(Base64.decode(it.getJSONObject("image_url").getString("url").substringAfter("base64,")))
    }

    // The engine's numbers are of its JSON reader's own kind, which would be written as empty objects.
    private fun input(arguments: Map<String, Any?>): JSONObject = JSONObject().apply { arguments.forEach { (key, value) -> put(key, written(value)) } }

    private fun written(value: Any?): Any = when (value) {
        null -> JSONObject.NULL
        is String, is Boolean -> value
        is Number -> value.toString().let { it.toLongOrNull() ?: it.toDouble().let { d -> if (d % 1.0 == 0.0) d.toLong() else d } }
        is Map<*, *> -> JSONObject().apply { value.forEach { (key, inner) -> put(key.toString(), written(inner)) } }
        is Iterable<*> -> JSONArray().apply { value.forEach { put(written(it)) } }
        else -> value.toString()
    }

    private fun plain(o: JSONObject): Map<String, Any?> = o.keys().asSequence().associateWith { key ->
        when (val v = o.get(key)) {
            is JSONObject -> plain(v)
            is JSONArray -> (0 until v.length()).map { i -> v.get(i).let { if (it is JSONObject) plain(it) else it } }
            JSONObject.NULL -> null
            else -> v
        }
    }

    override fun close() {
        open?.conversation?.close()
        open = null
        engine.close()
    }

    /** Waits for an answer still being written. */
    suspend fun closeAfter() = turn.withLock { close() }

    // Visor runs the tools itself.
    private class Declared(private val json: String) : OpenApiTool {
        override fun getToolDescriptionJsonString(): String = json
        override fun execute(paramsJsonString: String): String = ""
    }

    private companion object {
        // The instructions, the tools, the talk so far, two photos and the answer.
        const val MAX_TOKENS = 6_144
        const val MAX_PICTURES = 4

        // The engine's own word before each tool the model calls: it cannot read a tool of that name.
        const val CALL = "call"
        const val CALL_THERE = "phone_call"
        const val STOP_MS = 5_000L
    }
}
