package com.macedonga.visor.core.assistant

import com.macedonga.visor.core.assistant.mcp.ToolAction
import com.macedonga.visor.core.assistant.mcp.ToolResult

/**
 * What the phone does for the wearer, as the Meta app does for the glasses: directions in the map app, and the music
 * that plays on the phone.
 */
interface Phone {
    /**
     * Directions to [destination], by [mode] (driving, walking, bicycling, transit, or empty), in the map app named
     * [app], one of [mapApps], or in the one the wearer uses when [app] is empty.
     */
    suspend fun directions(destination: String, mode: String, app: String = ""): PhoneDone

    /** The map apps the wearer can name for a route. Empty where the phone itself picks the app. */
    val mapApps: List<String> get() = emptyList()

    /** [query] in the music app named [app], or in the one the wearer uses when [app] is empty; an empty query plays anything. */
    suspend fun play(query: String, app: String): PhoneDone

    /** The app called [name], in the phone's language or its own; [PhoneDone.choices] when no single one is called exactly that. */
    suspend fun openApp(name: String): PhoneDone

    suspend fun control(control: MediaControl): PhoneDone

    fun nowPlaying(): NowPlaying

    /** Whether this phone does [tool], one of [PhoneTools]' names: all of them unless it says. */
    fun offers(tool: String): Boolean = true
}

/**
 * The app an action used, and why it did not work if it did not. [opened]: the app is open on the phone for it;
 * [tapToOpen]: it waits in a notification. [playing]: what plays now, when known. [gaveUp]: the step that did not work
 * before the app was opened instead, as a clause. [choices]: nothing was opened, and these apps may be the one meant.
 * [note]: a sentence more for the wearer.
 */
data class PhoneDone(
    val app: String,
    val failure: String? = null,
    val opened: Boolean = false,
    val tapToOpen: Boolean = false,
    val playing: String = "",
    val gaveUp: String = "",
    val choices: List<String> = emptyList(),
    val note: String = "",
)

/** What plays on the phone, or [unknown] with the reason nothing is known. */
data class NowPlaying(val app: String = "", val title: String = "", val artist: String = "", val playing: Boolean = false, val unknown: String? = null)

enum class MediaControl(val what: String, val done: String) {
    PAUSE("Pause", "the music is paused"),
    RESUME("Resume", "the music plays again"),
    NEXT("Next track", "the next track plays"),
    PREVIOUS("Previous track", "the previous track plays"),
    STOP("Stop", "the music has stopped"),
    RESTART("Start over", "the track starts over"),
}

/** The line in the diary for [control] done in [done]'s app. */
internal fun MediaControl.action(done: PhoneDone) = ToolAction(done.app, what, done.failure == null, kind = name.lowercase())

/** [Phone] as tools for the model. */
internal class PhoneTools(private val phone: Phone) {

    /** Name, description and input schema of each tool the phone offers. */
    val tools: List<Triple<String, String, JSONObject>> = listOf(
        Triple(
            "directions", "Open the route to a place in the phone's map app, ready for the wearer to start.",
            schema(
                *listOfNotNull(
                    "destination" to text("The place as precisely as known: a name with its town, or an address."),
                    "mode" to text("Only when the wearer says how they travel.", "driving", "walking", "bicycling", "transit"),
                    phone.mapApps.takeIf { it.isNotEmpty() }?.let { "app" to text("Only when the wearer names the map app.", *it.toTypedArray()) },
                ).toTypedArray(),
                required = "destination",
            ),
        ),
        Triple(
            "play_media", "Play music, a podcast or radio in a phone app. A request to play or turn on music with no title is media_control resume when something is paused, else play_media with an empty query. Never say it plays without calling this tool; say only what its result says.",
            schema(
                "query" to text("What to play as the wearer asked for it: a song, artist, album, playlist, genre, podcast or station. Empty for anything."),
                "app" to text("The app the wearer named; empty for the one they use."),
                required = "query",
            ),
        ),
        Triple(
            "open_app", "Open an app on the wearer's phone. For a route use directions, for music play_media.",
            schema("name" to text("The app's name as the wearer said it."), required = "name"),
        ),
        Triple(
            "media_control", "Pause, resume, skip or stop what plays on the phone. A request to play or turn on music with no title is resume, when music is paused. Never say it is done without calling this tool; say only what its result says.",
            schema("action" to text("What to do.", *MediaControl.entries.map { it.name.lowercase() }.toTypedArray()), required = "action"),
        ),
        Triple("now_playing", "What plays on the phone now.", schema()),
    ).filter { phone.offers(it.first) }

    val prompt = " You can also act on the wearer's phone: " + tools.joinToString(", ") { CLAUSES.getValue(it.first) } +
        ". Use them whenever the wearer asks for these, without asking first; say it was done only when the tool says so."

    /** Runs [name] when it is one of these tools: what the model is told, and the diary's line for it. Null for another tool. */
    suspend fun run(name: String, input: JSONObject): Pair<ToolResult, ToolAction?>? = if (!phone.offers(name)) null else when (name) {
        "directions" -> {
            val to = input.optString("destination").trim()
            if (to.isEmpty()) ToolResult("no destination", true) to null
            else phone.directions(to, input.optString("mode").trim(), input.optString("app").trim()).let { done ->
                told(done) {
                    if (it.tapToOpen) "The route to $to waits in a notification on the phone; tapping it opens ${it.app.ifEmpty { "the map app" }}."
                    else "The route to $to is open in ${it.app.ifEmpty { "the map app" }} on the phone; the wearer starts it there."
                } to ToolAction(done.app, "Directions · $to", done.failure == null && !done.tapToOpen, kind = "directions", subject = to)
            }
        }
        "play_media" -> {
            val query = input.optString("query").trim()
            phone.play(query, input.optString("app").trim()).let { done ->
                // Which step gave up, for the answer to say.
                val why = done.gaveUp.takeIf { it.isNotEmpty() }?.let { ": $it" }.orEmpty()
                told(done) {
                    when {
                        // The negative first: a small model reads "open on the search" as "playing".
                        it.tapToOpen -> "Nothing is playing yet$why. ${it.app} needs a tap: a notification on the phone opens it on the search."
                        it.opened -> "Nothing is playing yet$why. ${it.app} is open on the phone on the search; the wearer picks the song there."
                        it.playing.isNotEmpty() -> "Playing in ${it.app}: ${it.playing}."
                        it.app.isEmpty() -> "What the phone played last goes on."
                        else -> "Playing in ${it.app}."
                    }
                } to ToolAction(
                    done.app, if (query.isEmpty()) "Play" else "Play · $query", done.failure == null && !done.opened && !done.tapToOpen,
                    kind = "play_media", subject = query,
                )
            }
        }
        "open_app" -> {
            val name = input.optString("name").trim()
            if (name.isEmpty()) ToolResult("no app was named", true) to null
            else phone.openApp(name).let { done ->
                if (done.choices.isNotEmpty()) ToolResult(
                    "Nothing is open yet: no single app is called \"$name\". Close ones: ${done.choices.joinToString("; ")}. If one is the same name in " +
                        "another language or spelling, call open_app again with it exactly as written here; otherwise ask the wearer which one.",
                    false,
                ) to null
                else told(done) {
                    if (it.tapToOpen) "${it.app} is not open yet: it waits in a notification on the phone; tapping it opens it." else "${it.app} is open on the phone."
                } to ToolAction("", "Open · ${done.app.ifEmpty { name }}", done.failure == null && !done.tapToOpen, kind = "open_app", subject = done.app.ifEmpty { name })
            }
        }
        "media_control" -> {
            val control = MediaControl.entries.firstOrNull { it.name.equals(input.optString("action").trim(), ignoreCase = true) }
            if (control == null) ToolResult("unknown action", true) to null
            else phone.control(control).let { done -> told(done) { "Done: ${control.done}." } to control.action(done) }
        }
        "now_playing" -> phone.nowPlaying().let { now ->
            val text = now.unknown ?: (if (now.playing) "Playing" else "Paused") + " in ${now.app}: " +
                now.title.ifEmpty { "an untitled item" } + if (now.artist.isNotEmpty()) " by ${now.artist}" else ""
            ToolResult(text, false) to null
        }
        else -> null
    }

    private fun told(done: PhoneDone, ok: (PhoneDone) -> String) =
        if (done.failure != null) ToolResult("It did not work: ${listOf(done.gaveUp, done.failure).filter { it.isNotEmpty() }.joinToString("; ")}.", true)
        else ToolResult(listOf(ok(done), done.note).filter { it.isNotEmpty() }.joinToString(" "), false)

    private companion object {
        // What each tool does, in the prompt's words.
        val CLAUSES = mapOf(
            "directions" to "directions opens the route to a place in the map app",
            "play_media" to "play_media plays music, podcasts or radio in a phone app",
            "open_app" to "open_app opens an app",
            "media_control" to "media_control pauses, resumes or skips what plays",
            "now_playing" to "now_playing says what plays",
        )

        fun text(help: String, vararg options: String): JSONObject = JSONObject().put("type", "string").put("description", help)
            .apply { if (options.isNotEmpty()) put("enum", JSONArray(options.toList())) }

        fun schema(vararg fields: Pair<String, JSONObject>, required: String? = null): JSONObject = JSONObject().put("type", "object")
            .put("properties", JSONObject().apply { fields.forEach { (k, v) -> put(k, v) } })
            .apply { required?.let { put("required", JSONArray().put(it)) } }
    }
}
