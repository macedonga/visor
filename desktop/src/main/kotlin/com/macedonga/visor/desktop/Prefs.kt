package com.macedonga.visor.desktop

import com.macedonga.visor.core.link.LibraryItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

@Serializable
data class Choices(
    /** Where imports go; null is Pictures/Visor. */
    val folder: String? = null,
    /** New photos and videos on the phone come over on their own. */
    val autoImport: Boolean = false,
    /** Also keep what the glasses sent: the full photo, the motion log, the clip. */
    val originals: Boolean = false,
    /** Closing the window leaves Visor running: it keeps the link, the imports, the camera and the local server. */
    val stays: Boolean = true,
    /** The person was told once that a closed Visor is still running. */
    val told: Boolean = false,
    /** The viewer shows the details beside the picture. */
    val details: Boolean = false,
    /** How wide a picture is in the gallery, in dp. */
    val tile: Int = 176,
    val width: Int = 1120,
    val height: Int = 760,
    val maximized: Boolean = false,
    /** Other programs on this computer may ask for the glasses, with [token], on [port]. */
    val api: Boolean = false,
    val port: Int = Local.DEFAULT_PORT,
    val token: String = "",
    /** How the camera live is asked for: `low`, `medium`, `high` or `full_hd`, and frames a second. */
    val liveQuality: String = "high",
    val liveRate: Int = 30,
    val liveAudio: Boolean = false,
    /** The glasses' live picture is listed among this computer's cameras. */
    val camera: Boolean = false,
    /** The language of the app's words; null is the system's. */
    val language: String? = null,
    /** Visor asks by itself whether there is a newer one. */
    val autoCheck: Boolean = true,
    /** The log holds the details until then: a day from when the person asked for them. */
    val detailedUntil: Long = 0,
    /** The glasses' assistant may use this computer, but for the kinds of things in [assistantOff]. */
    val assistant: Boolean = true,
    val assistantOff: Set<String> = setOf(Assist.READ),
)

internal val Files_ = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    prettyPrint = true
}

/** A whole file or the old one. */
internal fun save(file: File, text: String) {
    file.parentFile?.mkdirs()
    val fresh = File(file.path + ".new")
    fresh.writeText(text)
    try {
        Files.move(fresh.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    } catch (e: Exception) {
        Files.move(fresh.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }
}

/** The person's choices, in [file]. Imports go to [pictures] until they choose a folder. */
class Prefs(private val file: File, private val pictures: File = File(Platform.pictures, "Visor")) {
    private val _value = MutableStateFlow(
        file.takeIf { it.isFile }?.let { runCatching { Files_.decodeFromString(Choices.serializer(), it.readText()) }.getOrNull() } ?: Choices(),
    )
    val value: StateFlow<Choices> = _value.asStateFlow()

    val folder: File get() = _value.value.folder?.let(::File) ?: pictures

    @Synchronized
    fun change(edit: (Choices) -> Choices) {
        val next = edit(_value.value)
        if (next == _value.value) return
        _value.value = next
        runCatching { save(file, Files_.encodeToString(Choices.serializer(), next)) }
    }
}

/**
 * What was imported, so nothing comes over twice: by the item's key, and by its name, size and time for a phone that
 * hands out a new key for the same file.
 */
class Ledger(private val file: File) {
    @Serializable
    private data class Kept(val entries: Map<String, String> = emptyMap())

    private val _marks = MutableStateFlow(
        file.takeIf { it.isFile }?.let { runCatching { Files_.decodeFromString(Kept.serializer(), it.readText()) }.getOrNull() }?.entries.orEmpty(),
    )

    /** Every mark of an imported item, with where its file went. */
    val marks: StateFlow<Map<String, String>> = _marks.asStateFlow()

    fun has(item: LibraryItem, marks: Map<String, String> = _marks.value): Boolean = item.key in marks || print(item) in marks

    fun fileOf(item: LibraryItem): File? = (_marks.value[item.key] ?: _marks.value[print(item)])?.let(::File)

    @Synchronized
    fun add(item: LibraryItem, saved: File) {
        _marks.update { it + (item.key to saved.path) + (print(item) to saved.path) }
        runCatching { save(file, Files_.encodeToString(Kept.serializer(), Kept(_marks.value))) }
    }

    /** A file that was imported went from [from] to [to]: its marks follow it. */
    @Synchronized
    fun moved(from: File, to: File) {
        if (_marks.value.none { it.value == from.path }) return
        _marks.update { marks -> marks.mapValues { if (it.value == from.path) to.path else it.value } }
        runCatching { save(file, Files_.encodeToString(Kept.serializer(), Kept(_marks.value))) }
    }

    /**
     * What this computer holds, as the items they were, newest first: a gallery for before the phone has said
     * anything. A mark says a file's name, size and time, and no more: a live photo comes back as a photo.
     */
    fun local(): List<LibraryItem> {
        val keys = HashMap<String, String>()
        val prints = HashMap<String, MatchResult>()
        for ((mark, path) in _marks.value) PRINT.matchEntire(mark)?.let { prints[path] = it } ?: run { keys[path] = mark }
        return prints.map { (path, print) ->
            val (name, size, time) = print.destructured
            val kind = name.substringAfterLast('.', "").lowercase()
            LibraryItem(
                keys[path] ?: print.value, if (kind in VIDEOS) LibraryItem.VIDEO else LibraryItem.PHOTO, time.toLong(), name,
                if (kind in VIDEOS) "video/mp4" else if (kind == "heic") "image/heic" else "image/jpeg", size.toLong(),
            )
        }.sortedByDescending { it.time }
    }

    private fun print(item: LibraryItem) = "${item.name}|${item.size}|${item.time}"

    private companion object {
        val PRINT = Regex("""(.*)\|(\d+)\|(-?\d+)""")
        val VIDEOS = setOf("mp4", "mov", "m4v")
    }
}
