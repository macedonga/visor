package com.macedonga.visor.core.media

import com.macedonga.visor.core.session.DataXConnection
import com.macedonga.visor.core.session.SecureLink
import java.io.File
import kotlinx.coroutines.sync.Mutex

/**
 * The one bug-report request the glasses are working on, and who its answer belongs to.
 *
 * The glasses do not echo the id a request carries, so the only attribution that needs no guess is one request at
 * a time: a second request is refused while one is outstanding, a request its owner gave up on keeps its place
 * until the answer comes and is then discarded, and a report nobody asked for goes to the ordinary reader.
 */
class ReportRequests {
    class Pending(
        val owner: Any,
        val save: Boolean,
        val onReport: (File, Boolean) -> Unit,
        val onRefused: (String) -> Unit,
    ) {
        /** The link the request was registered on, set before it goes out: a report from another one is not its answer. */
        @Volatile
        var link: SecureLink? = null
    }

    sealed class Start {
        object Accepted : Start()
        class Busy(val owner: Any) : Start()
    }

    sealed class Answer {
        class Wanted(val pending: Pending) : Answer()
        object Discard : Answer()
        /** A report from a session other than the request's: it cannot answer it and is dropped. */
        object Foreign : Answer()
        object Spontaneous : Answer()
    }

    private var current: Pending? = null
    private var wanted = false

    @Synchronized
    fun start(pending: Pending): Start {
        current?.let { return Start.Busy(it.owner) }
        current = pending
        wanted = true
        return Start.Accepted
    }

    /** The owner stops waiting; the request keeps its place, so its late answer is not handed to somebody else. */
    @Synchronized
    fun cancel(owner: Any) {
        if (current?.owner === owner) wanted = false
    }

    /**
     * The request's answer, from a report received on [on]: to its owner if they still want it, discarded if they
     * gave up, foreign (and so dropped without touching the request) if it came on another session, or nobody asked.
     */
    @Synchronized
    fun answer(on: DataXConnection?): Answer {
        val pending = current ?: return Answer.Spontaneous
        val link = pending.link
        if (link == null || on == null || !on.isOn(link)) return Answer.Foreign
        current = null
        return if (wanted) Answer.Wanted(pending) else Answer.Discard
    }

    /** Whether [pending] may still go out, checked inside the session's own handoff: registered, current and wanted. */
    @Synchronized
    fun dispatch(pending: Pending): Boolean = current === pending && wanted

    /** Frees [pending]'s place when it never went out, and returns it so its owner can be told. */
    @Synchronized
    fun abandon(pending: Pending): Pending? =
        (current?.takeIf { it === pending })?.also {
            current = null
            wanted = false
        }

    /** The glasses refused the request on [on]: only a refusal from its own session frees its place. */
    @Synchronized
    fun refused(on: DataXConnection?): Pending? {
        val pending = current ?: return null
        val link = pending.link
        if (link == null || on == null || !on.isOn(link)) return null
        current = null
        wanted = false
        return pending
    }

    /** The session ended: nothing can answer now, so its place is freed and the owner is told. */
    @Synchronized
    fun end(): Pending? = current.also {
        current = null
        wanted = false
    }
}

/**
 * The one lock that keeps the glasses' configuration tables from being written twice at once: the ordinary writer
 * takes it around a table, and a correction takes it around its last checks and its transfer, so neither can slip
 * between the other's checks and its send.
 */
object ConfigWrites {
    val lock = Mutex()
}

/**
 * Whether a report may clear the stale mark a correction left: only a whole, verified answer to an ordinary read
 * requested after the mark, and made by the glasses after that request. Anything else leaves the mark in place, so
 * no write or lost-values resend can put pre-correction tables back.
 */
object StaleMark {
    private const val SKEW_MS = 5 * 60_000L

    fun clears(
        stale: Boolean,
        verified: Boolean,
        lost: Boolean,
        made: List<Long>?,
        requestedAt: Long?,
        staleSince: Long,
        now: Long,
    ): Boolean = stale && verified && !lost && requestedAt != null && staleSince > 0 && requestedAt >= staleSince &&
        // Both ends of the report's own clock: made after the read was asked for, and not from the future.
        made != null && made.any { it in (requestedAt - SKEW_MS)..(now + SKEW_MS) }
}
