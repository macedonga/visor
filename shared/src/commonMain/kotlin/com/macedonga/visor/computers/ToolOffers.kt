@file:OptIn(KitInternal::class, ExperimentalUuidApi::class)

package com.macedonga.visor.computers

import com.macedonga.visor.core.assistant.AppTool
import com.macedonga.visor.core.assistant.AppTools
import com.macedonga.visor.core.assistant.JSONObject
import com.macedonga.visor.core.assistant.mcp.ToolResult
import com.macedonga.visor.core.protocol.Monitor
import com.macedonga.visor.kit.KitException
import com.macedonga.visor.kit.protocol.ErrorCode
import com.macedonga.visor.kit.protocol.KitInternal
import com.macedonga.visor.kit.protocol.KitJson
import com.macedonga.visor.kit.protocol.ToolAnswer
import com.macedonga.visor.kit.protocol.ToolCall
import com.macedonga.visor.kit.protocol.ToolSpec
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/** The tools VDK apps and linked computers offer the assistant's model while they collect the calls. [labelOf] names an app. */
open class ToolOffers(private val labelOf: (String) -> String) : AppTools {
    private class Offer(val app: String, val label: String, val tools: List<ToolSpec>, val calls: SendChannel<ToolCall>, val computer: Boolean)

    private class Waiting(val app: String, val answer: CompletableDeferred<ToolAnswer>)

    private val monitor = Monitor()
    private var offers: List<Offer> = emptyList()
    private val waiting = HashMap<String, Waiting>()

    /** [app]'s [tools] for as long as it collects their calls. A linked [computer] is named as the person named it. */
    fun offer(app: String, tools: List<ToolSpec>, computer: Boolean = false): Flow<ToolCall> = channelFlow {
        for (tool in tools) {
            if (!NAME.matches(tool.name)) throw KitException(ErrorCode.INVALID_PARAMS, "The tool name \"${tool.name}\" does not fit $NAME.")
            if ((tool.schema as? JsonObject)?.get("type")?.jsonPrimitive?.contentOrNull != "object") {
                throw KitException(ErrorCode.INVALID_PARAMS, "The schema of ${tool.name} is not an object schema.")
            }
        }
        if (tools.map { it.name }.toSet().size != tools.size) throw KitException(ErrorCode.INVALID_PARAMS, "Two tools share a name.")
        val offer = Offer(app, if (computer) app else labelOf(app), tools, channel, computer)
        monitor.locked { offers = offers + offer }
        awaitClose { monitor.locked { offers = offers - offer } }
    }

    /** The names of the linked computers that offer tools now. */
    fun computers(): Set<String> = offered().filter { it.computer && it.tools.isNotEmpty() }.mapTo(HashSet()) { it.app }

    fun answer(app: String, answer: ToolAnswer) {
        val call = monitor.locked { waiting[answer.call] }?.takeIf { it.app == app } ?: throw expired(answer.call)
        call.answer.complete(answer)
    }

    // A name two apps both use is the first one's; the second's model name gets a number.
    override fun tools(): List<AppTool> {
        val used = HashSet<String>()
        return offered().flatMap { offer ->
            offer.tools.map { spec ->
                val name = generateSequence(spec.name) { it + "_" }.first(used::add)
                AppTool(name, offer.label, "[${offer.label}] ${spec.description}", JSONObject(spec.schema.toString())) { input ->
                    call(offer, spec.name, input)
                }
            }
        }
    }

    private fun offered(): List<Offer> = monitor.locked { offers }

    private suspend fun call(offer: Offer, tool: String, input: JSONObject): ToolResult {
        val id = Uuid.random().toString()
        val answer = CompletableDeferred<ToolAnswer>()
        monitor.locked { waiting[id] = Waiting(offer.app, answer) }
        try {
            val arguments = KitJson.parseToJsonElement(input.toString())
            if (offer.calls.trySend(ToolCall(id, tool, arguments)).isFailure) return ToolResult("${offer.label} stopped offering $tool", true)
            val done = withTimeoutOrNull(TOOL_MS) { answer.await() } ?: return ToolResult(
                "${offer.label} did not answer in time. It may still have done it: say that it is not confirmed, and do not run it again.", true, unsure = true,
            )
            return ToolResult(done.text, done.error)
        } finally {
            monitor.locked { waiting.remove(id) }
        }
    }

    private fun expired(id: String) =
        KitException(ErrorCode.INVALID_PARAMS, "No call $id is waiting: it was answered, or the glasses gave up on it.", reason = "expired")

    private companion object {
        // What Claude and OpenAI-compatible APIs take as a tool name, with room for a number.
        val NAME = Regex("[A-Za-z][A-Za-z0-9_-]{0,39}")
        const val TOOL_MS = 15_000L
    }
}
