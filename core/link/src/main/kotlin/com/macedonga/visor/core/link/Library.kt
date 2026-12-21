package com.macedonga.visor.core.link

import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable
import java.io.InputStream

/** The phone's gallery, as the door serves it. The phone answers from its own library; a fake from memory. */
interface Library {
    /** Every item, newest first. */
    suspend fun items(): List<LibraryItem>

    /** A JPEG of [key] no longer than [px] on its long side, made in memory. Null when there is none. */
    suspend fun thumb(key: String, px: Int): ByteArray?

    /** One part of [key], or null when it is gone. */
    fun open(key: String, part: String): LibraryFile?

    /**
     * Brings [captures], still on the glasses, to the phone in one import: the glasses send over Wi-Fi of their own
     * and the phone's Bluetooth link to them stops meanwhile, so a run is asked for whole, not capture by capture.
     * Returns at once, with those the glasses no longer list. The rest show in [items] as they land.
     */
    suspend fun fetch(captures: List<String>): List<String>

    /** Emits when [items] would answer differently. */
    val changes: Flow<Unit>

    companion object {
        /** The photo or the video itself. A live photo's clip is inside it. */
        const val MAIN = "main"

        /** What the glasses sent, kept next to the phone's copy: the full HEIC, the motion log, the frame log, the clip. */
        const val STILL = "still"
        const val IMU = "imu"
        const val FRAMES = "frames"
        const val MOTION = "motion"
    }
}

class LibraryFile(val name: String, val mime: String, val size: Long, val modified: Long, val stream: () -> InputStream)

/** The params of [Link.LIBRARY_LIST]: the page after [after], a [LibraryPage.next]. */
@Serializable
data class LibraryQuery(val after: String? = null, val limit: Int = 200)

@Serializable
data class LibraryPage(val items: List<LibraryItem>, val next: String? = null, val total: Int = 0)

@Serializable
data class LibraryItem(
    val key: String,
    /** photo, live or video. */
    val type: String,
    /** When it was taken, epoch milliseconds. */
    val time: Long,
    val name: String,
    val mime: String,
    val size: Long = 0,
    val width: Int = 0,
    val height: Int = 0,
    val durationMs: Long = 0,
    /** The glasses' handle of the capture, for [Link.LIBRARY_FETCH]. */
    val capture: String? = null,
    /** False while it is only on the glasses: [Link.LIBRARY_FETCH] brings it to the phone first. */
    val onPhone: Boolean = true,
    val favorite: Boolean = false,
    val parts: List<LibraryPart> = emptyList(),
) {
    companion object {
        const val PHOTO = "photo"
        const val LIVE = "live"
        const val VIDEO = "video"
    }
}

/** The params of [Link.LIBRARY_FETCH]: captures by their handle on the glasses, a [LibraryItem.capture]. */
@Serializable
data class LibraryFetch(val captures: List<String>)

/** Its answer. [gone] are not coming: the glasses no longer list them. */
@Serializable
data class LibraryFetching(val gone: List<String> = emptyList())

/** One file of an item: [name] is a [Library] part, [file] the name to save it under. */
@Serializable
data class LibraryPart(val name: String, val file: String, val size: Long)

/** One page of [all], which is newest first. */
fun page(all: List<LibraryItem>, query: LibraryQuery): LibraryPage {
    val limit = query.limit.coerceIn(1, 500)
    val start = query.after?.let { after -> all.indexOfFirst { it.key == after } + 1 } ?: 0
    val items = all.drop(start).take(limit)
    val next = items.lastOrNull()?.key?.takeIf { start + items.size < all.size }
    return LibraryPage(items, next, all.size)
}

/**
 * The answer to [Link.REPORT]: what the phone says of itself by name ([facts]: its Visor, its system), and the last
 * [lines] of its event log about the glasses' link, their media and settings, and its door. What was said to the
 * assistant, a call or a message never leaves the phone this way.
 */
@Serializable
data class PhoneReport(val facts: Map<String, String> = emptyMap(), val lines: List<String> = emptyList())

/** The answer to [Link.SETTINGS_TOPICS]: how the phone lays the glasses' settings out, in its own language. */
@Serializable
data class SettingsTopics(
    /** The glasses' product id, when the phone knows it. */
    val product: Int? = null,
    val topics: List<SettingsTopic> = emptyList(),
    /** Keys pinned as tiles on the phone. */
    val pins: List<String> = emptyList(),
    /** What the kit's settings leave out, by key. */
    val notes: Map<String, SettingNote> = emptyMap(),
)

@Serializable
data class SettingsTopic(val id: String, val title: String, val sections: List<SettingsSection> = emptyList())

@Serializable
data class SettingsSection(val title: String? = null, val keys: List<String> = emptyList())

/** [invert]: the switch shows the opposite of the stored value. */
@Serializable
data class SettingNote(val label: String? = null, val note: String? = null, val invert: Boolean = false)
