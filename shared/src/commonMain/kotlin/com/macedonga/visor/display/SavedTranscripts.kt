package com.macedonga.visor.display

import com.macedonga.visor.core.connection.CaptionLine
import com.macedonga.visor.core.connection.Captions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put

/** One captions session's turns, named by when it began. */
data class SavedCaptions(val session: Long, val lines: List<CaptionLine>)

/** A text the phone keeps in a file of its own. */
interface KeptFile {
    /** Throws, or gives null, when there is none. */
    fun read(): String?
    fun write(text: String)
}

/** The last sessions' turns, kept in the app's files so a transcript can still be shared after the app restarts. */
open class SavedTranscripts(captions: Captions, private val file: KeptFile) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _saved = MutableStateFlow<List<SavedCaptions>>(emptyList())
    val saved: StateFlow<List<SavedCaptions>> = _saved.asStateFlow()

    init {
        scope.launch {
            _saved.value = read()
            captions.state.map { it.session to it.lines }.distinctUntilChanged().conflate().collect { (session, lines) ->
                if (lines.isEmpty()) return@collect
                val kept = (_saved.value.filter { it.session != session } + SavedCaptions(session, lines)).sortedBy { it.session }.takeLast(SESSIONS)
                _saved.value = kept
                write(kept)
                // Turns change word by word: the newest is written once this pause is over.
                delay(WRITE_EVERY_MS)
            }
        }
    }

    private fun read(): List<SavedCaptions> = runCatching {
        Json.parseToJsonElement(file.read()!!).jsonArray.map { it.jsonObject }.map { s ->
            SavedCaptions(
                s.getValue("session").jsonPrimitive.long,
                s.getValue("lines").jsonArray.map { it.jsonObject }.map { t ->
                    CaptionLine(t.text("id"), t.text("text"), if ("source" in t) t.text("source") else null, true, t.getValue("time").jsonPrimitive.long)
                },
            )
        }
    }.getOrDefault(emptyList())

    private fun JsonObject.text(key: String): String = getValue(key).jsonPrimitive.content

    private fun write(sessions: List<SavedCaptions>) {
        val all = buildJsonArray {
            sessions.forEach { s ->
                add(buildJsonObject {
                    put("session", s.session)
                    put("lines", buildJsonArray {
                        s.lines.forEach { l ->
                            add(buildJsonObject {
                                put("id", l.id)
                                put("text", l.text)
                                put("time", l.time)
                                l.source?.let { put("source", it) }
                            })
                        }
                    })
                })
            }
        }
        runCatching { file.write(all.toString()) }
    }

    private companion object {
        const val SESSIONS = 2
        const val WRITE_EVERY_MS = 3_000L
    }
}
