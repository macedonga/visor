package com.macedonga.visor.core.link

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.IOException

/**
 * The link between Visor on a phone and Visor on a computer. The phone keeps the glasses and opens a door on the
 * local network; the computer dials it, and speaks the kit's methods plus the few below.
 */
object Link {
    /** The phone's door. The kit's own network door is 7333. */
    const val PORT = 7334

    /** The door's DNS-SD type. Its TXT record carries `id`, the phone's id. */
    const val SERVICE = "_visor._tcp"

    /** Raised by one with each release that changes the link. A released number keeps its meaning. */
    const val VERSION = 1

    /** The oldest link this build still speaks. */
    const val OLDEST = 1

    /** A connection's purpose, said in its [Greeting]: JSON-RPC lines, or files. */
    const val RPC = "rpc"
    const val BLOB = "blob"

    /** Methods the door answers itself, next to the kit's. */
    const val PING = "link.ping"
    const val FORGET = "link.forget"
    const val LIBRARY_LIST = "library.list"
    const val LIBRARY_FETCH = "library.fetch"
    const val SETTINGS_TOPICS = "settings.topics"
    const val HOME = "home.state"

    /** What the files channel serves. */
    const val LIBRARY_THUMB = "library.thumb"
    const val LIBRARY_OPEN = "library.open"

    /** A notification from the phone: something changed, its params are a [Changed]. */
    const val CHANGED = "link.changed"

    /** Every link method this build has, with its version. A change that breaks one adds a version. */
    val METHODS: Map<String, Int> = mapOf(
        PING to 1, FORGET to 1, LIBRARY_LIST to 1, LIBRARY_FETCH to 1, SETTINGS_TOPICS to 1, HOME to 1, LIBRARY_THUMB to 1, LIBRARY_OPEN to 1,
    )

    /** How long the phone waits for the computer whose code it read. */
    const val PAIR_WINDOW_MS = 120_000L

    const val PING_MS = 5_000L

    /** Silence for this long and the other side is gone. */
    const val DEAD_MS = 15_000L

    const val CONNECT_MS = 3_000
    const val GREETING_MS = 6_000

    internal const val MAX_GREETING = 4 * 1024
    internal const val MAX_LINE = 8 * 1024 * 1024
}

internal val LinkJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    encodeDefaults = true
}

/** The first line on every connection, from the computer. [proof] is there only while the two pair. */
@Serializable
data class Greeting(
    val link: Int,
    val oldest: Int,
    val app: String,
    val channel: String,
    val id: String,
    val name: String,
    val os: String = "",
    val proof: String? = null,
)

/** The phone's reply to a [Greeting]: who it is and what it serves, or a [refusal]. */
@Serializable
data class Answer(
    val link: Int,
    val oldest: Int,
    val app: String,
    val id: String = "",
    val name: String = "",
    val methods: Map<String, Int> = emptyMap(),
    val proof: String? = null,
    val refusal: Refusal? = null,
)

@Serializable
data class Refusal(val code: String, val message: String) {
    companion object {
        /** The phone does not know this computer: it was never linked, or was unlinked on the phone. */
        const val NOT_LINKED = "not_linked"

        /** The phone waits for no computer, or for another one. */
        const val NOT_EXPECTED = "not_expected"

        const val BAD_PROOF = "bad_proof"
        const val DESKTOP_TOO_OLD = "desktop_too_old"
        const val PHONE_TOO_OLD = "phone_too_old"
        const val NOT_FOUND = "not_found"
        const val CHANGED = "changed"
        const val FAILED = "failed"
    }
}

/** The params of [Link.CHANGED]. */
@Serializable
data class Changed(val what: String) {
    companion object {
        const val LIBRARY = "library"
        const val SETTINGS = "settings"
        const val HOME = "home"
    }
}

/**
 * The answer to [Link.HOME]: what the phone's Home says of the glasses now, so a computer says the same. The kit's
 * status is what the glasses report; this is how the phone reads it, through an import that stops Bluetooth or a pair
 * that went quiet in its case.
 */
@Serializable
data class HomeState(
    /** absent, far, searching, connected, charging, recording, low_battery, importing, asleep or in_case. */
    val mood: String,
    /** The pair shows folded. */
    val closed: Boolean = true,
    /** The batteries the Home shows, from 0 to 100: [live] now, else as last read. */
    val battery: Int? = null,
    val case: Int? = null,
    val live: Boolean = false,
    val charging: Boolean = false,
    val caseCharging: Boolean = false,
    /** The Home's numbers for the pair in use, as last read: megabytes free, volume from 0 to 100, degrees Celsius. */
    val freeMb: Long? = null,
    val volume: Int? = null,
    val temperature: Double? = null,
    /** How every pair sat when the phone last heard from it. */
    val pairs: List<SeenPair> = emptyList(),
)

/** One pair as the phone last heard from it: what the kit's list of pairs does not say. */
@Serializable
data class SeenPair(
    val serial: String,
    val folded: Boolean = false,
    val inCase: Boolean = false,
    val freeMb: Long? = null,
    val volume: Int? = null,
    val temperature: Double? = null,
)

/** The phone turned the computer away. */
class LinkRefused(val refusal: Refusal) : IOException(refusal.message) {
    val code: String get() = refusal.code
}

/** The other end did not prove it read the code: not the phone that scanned it. */
class NotThePhone : IOException("The phone that answered is not the one that read the code.")
