package com.macedonga.visor.core.assistant

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow

/**
 * A model that answers on the phone itself. [bytes] is its download, 0 for one that is part of the phone. [sees]: it takes
 * pictures; [acts]: it uses tools.
 */
class PhoneModel(
    val id: String, val title: String, val bytes: Long = 0, val url: String = "", val sha256: String = "", val sees: Boolean = true, val acts: Boolean = true,
)

/** How a [PhoneModel] is on this phone. */
sealed interface ModelState {
    data object Absent : ModelState

    /** [done] bytes are here; [forWifi]: the rest waits for Wi-Fi, [stalled]: for any network. */
    data class Coming(val done: Long, val forWifi: Boolean = false, val stalled: Boolean = false) : ModelState
    data object Checking : ModelState
    data class Failed(val noSpace: Boolean = false) : ModelState
    data object Ready : ModelState

    /** It is here and the phone could not run it. */
    data object Broken : ModelState

    /** The phone's own model, which the person has turned off, or which the phone still prepares. */
    data object TurnedOff : ModelState
    data object Preparing : ModelState
}

/** The models that answer on this phone, for a wearer without internet or one who wants nothing to leave it. */
interface OnPhone {
    /** Those this phone can run; empty on one that can run none. */
    val models: List<PhoneModel>
    val state: StateFlow<Map<String, ModelState>>

    /** The phone has a network that leads to the internet. */
    val online: StateFlow<Boolean>

    /** The network in use counts its data. */
    val metered: Boolean

    /** How many bytes must be freed before [model] fits; 0 when it does. */
    fun lacks(model: PhoneModel): Long

    /** Downloads [model], over Wi-Fi alone unless [anyNetwork]. */
    fun get(model: PhoneModel, anyNetwork: Boolean)

    /** Stops [model]'s download, or deletes it. */
    fun remove(model: PhoneModel)

    /** Reads anew how the models are: the phone's settings change one of its own. */
    fun look() = Unit

    /** What the models do, for the event log. */
    val notes: Flow<String> get() = emptyFlow()

    /** Starts [id] ahead of a question: that takes seconds. */
    fun warm(id: String)

    /** A Chat Completions request answered by [id], in the same form. [heard] gets the answer so far while it is written. */
    suspend fun respond(id: String, body: JSONObject, heard: (JSONObject) -> Unit): JSONObject
}

/** On a phone that can run no model. */
object NoPhoneModels : OnPhone {
    override val models = emptyList<PhoneModel>()
    override val state = MutableStateFlow(emptyMap<String, ModelState>())
    override val online = MutableStateFlow(true)
    override val metered = false
    override fun lacks(model: PhoneModel) = 0L
    override fun get(model: PhoneModel, anyNetwork: Boolean) = Unit
    override fun remove(model: PhoneModel) = Unit
    override fun warm(id: String) = Unit
    override suspend fun respond(id: String, body: JSONObject, heard: (JSONObject) -> Unit): JSONObject = error("no model on this phone")
}

/** An answer as Chat Completions gives it: [text], and [calls] as each tool's name and its input. */
fun chatAnswer(text: String, calls: List<Pair<String, JSONObject>> = emptyList(), first: Int = 0): JSONObject {
    val message = JSONObject().put("role", "assistant").put("content", text)
    if (calls.isNotEmpty()) {
        message.put("tool_calls", JSONArray(calls.mapIndexed { i, (name, input) ->
            JSONObject().put("id", "call_${first + i}").put("type", "function").put("function", JSONObject().put("name", name).put("arguments", input.toString()))
        }))
    }
    return JSONObject().put("choices", JSONArray().put(JSONObject().put("message", message).put("finish_reason", if (calls.isEmpty()) "stop" else "tool_calls")))
}
