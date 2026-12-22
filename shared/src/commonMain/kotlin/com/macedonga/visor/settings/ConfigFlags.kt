package com.macedonga.visor.settings

import com.macedonga.visor.core.media.ConfigBusy
import com.macedonga.visor.core.media.ConfigState
import com.macedonga.visor.core.media.GlassesConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** The Flags page over the glasses' configuration as read from their bug report, with Visor's notes ([notes] reads the file). */
class ConfigFlags(private val config: GlassesConfig, scope: CoroutineScope, notes: suspend () -> String?) : FlagsModel {
    override val view: StateFlow<FlagsView> = config.state.map(::flagsViewOf).stateIn(scope, SharingStarted.Eagerly, flagsViewOf(config.state.value))

    private val _notes = MutableStateFlow<Map<String, FlagNote>>(emptyMap())
    override val notes: StateFlow<Map<String, FlagNote>> = _notes.asStateFlow()

    init {
        scope.launch { _notes.value = runCatching { flagNotes(notes().orEmpty()) }.getOrDefault(emptyMap()) }
    }

    override fun read() = config.read(asked = true)
    override fun apply(changes: Map<String, Any>) = config.apply(changes)
    override fun restore() = config.restore()
}

fun flagsViewOf(state: ConfigState) = FlagsView(
    values = state.values,
    types = state.params.mapValues { it.value.type },
    readAt = state.readAt,
    busy = when (state.busy) {
        ConfigBusy.READING -> FlagsBusy.READING
        ConfigBusy.READING_FULL -> FlagsBusy.READING_FULL
        ConfigBusy.SENDING -> FlagsBusy.SENDING
        null -> null
    },
    note = state.note?.let { FlagsNote(FlagsNote.Kind.valueOf(it.kind.name), it.why) },
    restorable = state.baseline != null,
)

/** mobileconfig_notes.json: each checked param's product, what it does and what a change needs. */
fun flagNotes(json: String): Map<String, FlagNote> = Json.parseToJsonElement(json).jsonObject.mapValues { (_, v) ->
    val o = v.jsonObject
    FlagNote(o.getValue("product").jsonPrimitive.content, o.getValue("does").jsonPrimitive.content, (o["change"] as? JsonPrimitive)?.content?.ifEmpty { null })
}
