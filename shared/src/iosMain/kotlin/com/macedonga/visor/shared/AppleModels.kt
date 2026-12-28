package com.macedonga.visor.shared

import com.macedonga.visor.core.assistant.JSONArray
import com.macedonga.visor.core.assistant.JSONObject
import com.macedonga.visor.core.assistant.ModelState
import com.macedonga.visor.core.assistant.OnPhone
import com.macedonga.visor.core.assistant.PhoneModel
import com.macedonga.visor.core.assistant.chatAnswer
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.suspendCancellableCoroutine

/** Apple's own model on the iPhone, which only Swift can reach. */
interface AppleModel {
    /** [READY], [OFF], [PREPARING], or anything else where this iPhone has none. */
    fun availability(): String

    fun warm()

    /** Answers [question] by [rules]; [reply] gets the answer. */
    fun ask(rules: String, question: String, reply: AppleReply)

    companion object {
        const val READY = "ready"
        const val OFF = "off"
        const val PREPARING = "preparing"
    }
}

/** Where an answer of [AppleModel] goes, from any thread. */
class AppleReply internal constructor(private val soFar: (String) -> Unit, private val end: (Result<String>) -> Unit) {
    /** Stops the answer; Swift sets it. */
    var stop: (() -> Unit)? = null

    fun wrote(text: String) = soFar(text)
    fun done(text: String) = end(Result.success(text))
    fun failed(why: String) = end(Result.failure(IllegalStateException(why)))
}

private var appleModel: AppleModel? = null

/** Before launch, where this iPhone's system has the model. */
fun useAppleModel(model: AppleModel) {
    appleModel = model
}

/** The model of Apple Intelligence as one on the phone: it only talks, without photos or tools. */
internal class AppleModels : OnPhone {
    override val models = listOf(PhoneModel(ID, "Apple Intelligence", sees = false, acts = false)).filter { now() != null }
    override val state = MutableStateFlow(models.associate { it.id to (now() ?: ModelState.Absent) })
    override val online = MutableStateFlow(true)
    override val metered = false

    private fun now(): ModelState? = when (appleModel?.availability()) {
        AppleModel.READY -> ModelState.Ready
        AppleModel.OFF -> ModelState.TurnedOff
        AppleModel.PREPARING -> ModelState.Preparing
        else -> null
    }

    override fun look() {
        state.value = models.associate { it.id to (now() ?: ModelState.Absent) }
    }

    override fun lacks(model: PhoneModel) = 0L
    override fun get(model: PhoneModel, anyNetwork: Boolean) = Unit
    override fun remove(model: PhoneModel) = Unit

    override fun warm(id: String) {
        appleModel?.warm()
    }

    override suspend fun respond(id: String, body: JSONObject, heard: (JSONObject) -> Unit): JSONObject {
        val messages = body.getJSONArray("messages").each()
        val rules = messages.filter { it.optString("role") == "system" }.joinToString(" ") { it.optString("content") }
        val said = messages.filter { it.optString("role") != "system" }.map { (it.optString("role") == "user") to words(it.get("content")) }
        val before = said.dropLast(1).joinToString("\n") { (wearer, words) -> (if (wearer) "Wearer: " else "You: ") + words }
        val asked = said.last().second
        val question = if (before.isEmpty()) asked else "The conversation so far:\n$before\n\nAnswer this now: $asked"
        val model = checkNotNull(appleModel)
        val text = suspendCancellableCoroutine { waiting ->
            val reply = AppleReply({ if (waiting.isActive) heard(chatAnswer(it)) }) { end ->
                if (waiting.isActive) end.fold({ waiting.resume(it) }, { waiting.resumeWithException(it) })
            }
            waiting.invokeOnCancellation { reply.stop?.invoke() }
            model.ask(rules, question, reply)
        }
        return chatAnswer(text)
    }

    private fun words(content: Any): String =
        (content as? JSONArray)?.each()?.joinToString(" ") { it.optString("text") } ?: content.toString()

    private fun JSONArray.each() = (0 until length()).map { getJSONObject(it) }

    private companion object {
        const val ID = "apple"
    }
}
