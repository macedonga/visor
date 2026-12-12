package com.macedonga.visor.core.media

import java.io.File

/**
 * Retiring a correction's stale mark and the cache it guarded, without ever leaving the mark gone while an old table
 * could still be written or resent: the writable cache goes first, each deletion verified, and the marker last.
 */
object StaleRetirement {
    /** What the check saw when it started: the stale mark, the pair, and the folder the mark guarded. */
    class Snapshot(val stale: Boolean, val staleSince: Long, val pair: String?, val folder: String, val session: Any?)

    /**
     * Whether this check may retire now: the same live generation, pair, cache folder, session and stale mark it
     * started with. Anything else means the cache changed under it, and another check has to look again.
     */
    fun same(
        check: Snapshot,
        stale: Boolean,
        staleSince: Long,
        pair: String?,
        folder: String,
        session: Any?,
        live: Boolean,
    ): Boolean = live && check.stale && stale && check.staleSince == staleSince &&
        check.pair == pair && check.folder == folder && check.session === session

    /**
     * Deletes [obsolete] and then [marker] last, each verified gone. False, with the marker still in place, when
     * anything could not be deleted: a mark gone over a cache that is still there would let an old table out.
     */
    fun retire(folder: File, obsolete: List<String>, marker: String): Boolean {
        for (name in obsolete) {
            val file = File(folder, name)
            if (!file.exists()) continue
            if (!file.delete() || file.exists()) return false
        }
        val mark = File(folder, marker)
        if (mark.exists() && (!mark.delete() || mark.exists())) return false
        return true
    }
}
