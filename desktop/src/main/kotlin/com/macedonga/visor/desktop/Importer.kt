package com.macedonga.visor.desktop

import com.macedonga.visor.core.link.BlobChannel
import com.macedonga.visor.core.link.BlobDamaged
import com.macedonga.visor.core.link.Dialer
import com.macedonga.visor.core.link.Library
import com.macedonga.visor.core.link.LibraryItem
import com.macedonga.visor.core.link.LinkRefused
import com.macedonga.visor.core.link.LinkState
import com.macedonga.visor.kit.protocol.CaptureProgress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** What the importer is doing now. */
data class Importing(
    /** How many this run holds, and how many of them are done. */
    val total: Int,
    val done: Int,
    val name: String,
    val received: Long = 0,
    val size: Long = 0,
    val step: Step = Step.COPYING,
) {
    enum class Step {
        /** The phone is away: the run goes on when it is back. */
        WAITING,

        /** Still on the glasses: the phone fetches it first. */
        FROM_GLASSES,
        COPYING,
    }
}

/** An item that did not come over, and why. */
data class Missed(val item: LibraryItem, val why: Why) {
    enum class Why { GONE, GLASSES, DISK, LINK }
}

/**
 * Brings photos and videos from the phone to this computer, one at a time, on a connection of its own. A file is
 * written beside its place and moved in only when its hash matches; a copy that was cut short goes on from where it
 * stopped; what arrived is noted, so it never comes twice. What is still on the glasses is asked for in one request,
 * so the phone brings it in one go, and is copied as it lands.
 */
class Importer(
    private val phone: Phone,
    private val dialer: Dialer,
    private val prefs: Prefs,
    private val ledger: Ledger,
    private val scope: CoroutineScope,
    private val log: Log.Area,
) {
    private val queue = MutableStateFlow<List<LibraryItem>>(emptyList())
    private var total = 0
    private var done = 0
    private var blob: BlobChannel? = null
    private var worker: Job? = null

    // Captures of this run the phone was asked to bring from the glasses.
    private val asked = HashSet<String>()

    private val _now = MutableStateFlow<Importing?>(null)
    val now: StateFlow<Importing?> = _now.asStateFlow()

    private val _missed = MutableStateFlow<List<Missed>>(emptyList())
    val missed: StateFlow<List<Missed>> = _missed.asStateFlow()

    private val _brought = MutableStateFlow<Int?>(null)

    /** How many the run that just ended saved, until the next run or [seen]. */
    val brought: StateFlow<Int?> = _brought.asStateFlow()
    private var kept = 0

    fun seen() {
        _brought.value = null
    }

    private val _saved = MutableSharedFlow<Pair<LibraryItem, File>>(extraBufferCapacity = 256)

    /** Each file as it lands on this computer. */
    val saved: SharedFlow<Pair<LibraryItem, File>> = _saved

    /** What the phone has and this computer does not, newest first. */
    val fresh: StateFlow<List<LibraryItem>> = combine(phone.library, ledger.marks) { items, marks ->
        items.orEmpty().filter { !ledger.has(it, marks) }
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    fun start() {
        // New on the phone, and the person asked for it to come on its own. What is still on the glasses waits to be asked for.
        scope.launch {
            combine(fresh, prefs.value, phone.state) { fresh, choices, state ->
                if (choices.autoImport && state is LinkState.Connected) fresh.filter { it.onPhone } else emptyList()
            }.collect { new ->
                // What already failed waits for "Try again": it would only fail again on its own.
                val failed = _missed.value.mapTo(HashSet()) { it.item.key }
                add(new.filter { it.key !in failed })
            }
        }
    }

    @Synchronized
    fun add(items: List<LibraryItem>) {
        val waiting = queue.value.mapTo(HashSet()) { it.key }
        val more = items.filter { it.key !in waiting && !ledger.has(it) }
        if (more.isEmpty()) return
        _missed.update { old -> old.filter { miss -> more.none { it.key == miss.item.key } } }
        _brought.value = null
        total += more.size
        queue.update { it + more }
        log.i("queued ${more.size}, ${more.count { !it.onPhone }} of them still on the glasses; the run holds $total")
        if (worker?.isActive != true) worker = scope.launch { work() }
    }

    @Synchronized
    fun cancel() {
        if (worker != null) log.i("stopped with ${queue.value.size} still to come")
        worker?.cancel()
        worker = null
        queue.value = emptyList()
        asked.clear()
        total = 0
        done = 0
        kept = 0
        _now.value = null
        blob?.close()
        blob = null
    }

    fun clearMissed() {
        _missed.value = emptyList()
    }

    private suspend fun work() {
        val wait = Wait()
        while (true) {
            currentCoroutineContext().ensureActive()
            // The end of the run and a new item asked for at that moment never cross: both hold the lock.
            val head = synchronized(this) {
                queue.value.firstOrNull() ?: run {
                    log.i("run ended: $kept saved of $total, ${_missed.value.size} missed")
                    _brought.value = kept.takeIf { it > 0 }
                    kept = 0
                    total = 0
                    done = 0
                    _now.value = null
                    blob?.close()
                    blob = null
                    worker = null
                    asked.clear()
                    null
                }
            } ?: return
            // What the phone has goes first: the glasses send in their own order, and nothing waits behind one of theirs.
            val listed = phone.library.value.orEmpty()
            val ready = queue.value.firstNotNullOfOrNull { waiting -> (onPhone(waiting, listed) ?: waiting.takeIf { it.onPhone })?.let { waiting to it } }
            val (item, why) = if (ready != null) {
                wait.reset()
                val why = try {
                    one(ready.second)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log.e("${told(ready.second)} gave up", e)
                    Missed.Why.LINK
                }
                ready.first to why
            } else {
                // Still coming: look again.
                head to (fromGlasses(head, wait) ?: continue)
            }
            if (why != null) {
                log.w("${told(item)} missed: ${why.name.lowercase()}")
                _missed.update { it + Missed(item, why) }
            }
            synchronized(this) {
                // "Try again" asks the phone for it once more.
                if (why != null) item.capture?.let { asked -= it }
                // Stopped meanwhile: the counts are no longer this run's.
                if (queue.value.any { it.key == item.key }) {
                    done++
                    if (why == null) kept++
                    queue.update { all -> all.filter { it.key != item.key } }
                }
            }
        }
    }

    /** [item] as the phone lists it now, once the phone has it. */
    private fun onPhone(item: LibraryItem, listed: List<LibraryItem>): LibraryItem? =
        listed.firstOrNull { (it.key == item.key || (item.capture != null && it.capture == item.capture)) && it.onPhone }

    /** Copies [item], which the phone has, to this computer. Null when it is here; else why not. */
    private suspend fun one(item: LibraryItem): Missed.Why? {
        var tries = 0
        var part: File? = null
        var had = 0L
        val began = System.currentTimeMillis()
        var last = 0L
        // Each second of a copy, for a log that is asked for the details.
        fun moving(received: Long, size: Long) {
            say(item, Importing.Step.COPYING, received, size)
            val now = System.currentTimeMillis()
            if (now - last >= 1_000) {
                last = now
                log.d { "${told(item)} at ${mb(received)} of ${mb(size)}" }
            }
        }
        while (true) {
            say(item, Importing.Step.WAITING)
            if (phone.state.value !is LinkState.Connected) log.i("${told(item)} waits for the phone")
            val connected = phone.state.first { it is LinkState.Connected } as LinkState.Connected
            try {
                val main = item.parts.firstOrNull { it.name == Library.MAIN } ?: return Missed.Why.GONE
                val day = DAY.format(Instant.ofEpochMilli(item.time).atZone(ZoneId.systemDefault()))
                val folder = File(prefs.folder, day)
                if (!folder.isDirectory && !folder.mkdirs()) {
                    log.w("${told(item)}: the folder $folder cannot be made")
                    return Missed.Why.DISK
                }
                val channel = blob?.takeIf { !it.closed } ?: dialer.blob(connected.session.address, connected.phone).also { fresh ->
                    val stopped = synchronized(this) { if (worker == null) true else { blob = fresh; false } }
                    if (stopped) fresh.close()
                }
                val target = free(File(folder, safe(main.file)), main.size)
                part = File(target.path + BlobChannel.PART)
                if (!target.isFile) {
                    log.i("${told(item)} ${mb(main.size)} from ${connected.session.address.hostString} to $target, ${mb(folder.usableSpace)} free" + if (part.length() > 0) ", going on from ${mb(part.length())}" else "")
                    channel.file(item.key, Library.MAIN, target, ::moving)
                    target.setLastModified(item.time)
                }
                if (prefs.value.value.originals) {
                    val kept = File(File(prefs.folder, ORIGINALS), day)
                    for (part in item.parts) {
                        if (part.name == Library.MAIN) continue
                        kept.mkdirs()
                        val file = free(File(kept, safe(part.file)), part.size)
                        if (!file.isFile) channel.file(item.key, part.name, file, ::moving)
                    }
                }
                ledger.add(item, target)
                _saved.tryEmit(item to target)
                val took = (System.currentTimeMillis() - began).coerceAtLeast(1)
                log.i("${told(item)} saved in ${took / 1000.0} s, ${mb(main.size * 1000 / took)}/s")
                return null
            } catch (e: LinkRefused) {
                // The phone no longer has it: deleted there since the list was read.
                log.w("${told(item)}: the phone said ${e.refusal.code}")
                return Missed.Why.GONE
            } catch (e: BlobDamaged) {
                // The part was thrown away; once more from the start.
                log.w("${told(item)}: arrived damaged, try ${tries + 1} of $TRIES")
                if (++tries >= TRIES) return Missed.Why.LINK
            } catch (e: IOException) {
                log.w("${told(item)}: ${e.javaClass.simpleName}: ${e.message} at ${mb(part?.length() ?: 0)}, try ${tries + 1} of $TRIES")
                // Whatever broke, this connection is in the middle of a file: the next one starts clean.
                synchronized(this) {
                    blob?.close()
                    blob = null
                }
                if (!prefs.folder.canWrite() || prefs.folder.usableSpace < (item.size + SPARE)) return Missed.Why.DISK
                // The link dropped under the file. What arrived is kept, and the copy goes on from there; a link that
                // keeps dropping but lets the file grow each time still gets it across.
                val has = part?.length() ?: 0L
                if (has > had) tries = 0
                had = has
                if (++tries >= TRIES) return Missed.Why.LINK
                delay(RETRY_MS)
            }
        }
    }

    /** How a wait for the glasses is going: what was last on its way, and for how long nothing moved. */
    private class Wait {
        var seen: Map<String, CaptureProgress>? = null
        var quiet = 0L
        var refused = 0

        fun reset() {
            seen = null
            quiet = 0
            refused = 0
        }
    }

    /**
     * One look at [item], which only the glasses have. Null while it may still come; else why it will not. The phone is
     * asked once for everything the run still needs from the glasses: asked capture by capture, it would start a Wi-Fi
     * session and stop its Bluetooth link for each.
     */
    private suspend fun fromGlasses(item: LibraryItem, wait: Wait): Missed.Why? {
        val capture = item.capture ?: return Missed.Why.GONE
        if (phone.state.value !is LinkState.Connected) {
            // The phone goes on bringing them while it is away; this only waits to hear of it.
            say(item, Importing.Step.WAITING)
            phone.state.first { it is LinkState.Connected }
            wait.reset()
            return null
        }
        val want = synchronized(this) { queue.value.filter { !it.onPhone }.mapNotNull { it.capture }.filter { it !in asked } }
        if (want.isNotEmpty()) {
            log.i("asking the phone to bring ${want.size} from the glasses")
            if (!phone.fetch(want)) {
                log.w("the phone did not take the request, try ${wait.refused + 1} of $TRIES")
                if (++wait.refused >= TRIES) return Missed.Why.LINK
                delay(RETRY_MS)
                return null
            }
            synchronized(this) { asked += want }
            wait.reset()
        }
        if (capture in phone.failed.value) return Missed.Why.GLASSES
        // The one on its way now is the one to name, whichever the glasses chose to send first.
        val arriving = phone.arriving.value
        val coming = queue.value.firstOrNull { it.capture in arriving } ?: item
        val progress = arriving[coming.capture]
        say(coming, Importing.Step.FROM_GLASSES, progress?.received ?: 0, progress?.size ?: 0)
        // Anything that moves is life: a long video ahead of this one takes minutes, and so does steadying it.
        if (arriving != wait.seen) {
            wait.seen = arriving
            wait.quiet = 0
        }
        if (wait.quiet >= GLASSES_MS) {
            log.w("${told(item)}: nothing moved from the glasses for ${GLASSES_MS / 60_000} min")
            return Missed.Why.GLASSES
        }
        // The phone says when its gallery changes. This is for a change that was not heard.
        if (wait.quiet > 0 && wait.quiet % LOOK_MS < GLASSES_PAUSE_MS) phone.refresh()
        delay(GLASSES_PAUSE_MS)
        wait.quiet += GLASSES_PAUSE_MS
        return null
    }

    @Synchronized
    private fun say(item: LibraryItem, step: Importing.Step, received: Long = 0, size: Long = 0) {
        // A run that was stopped says nothing more, even from a copy that has not noticed yet.
        if (worker == null) return
        _now.value = Importing(total, done, item.name, received, size, step)
    }

    /** [wanted], or the same name with a number when another file already has it. The same file is left where it is. */
    private fun free(wanted: File, size: Long): File {
        var file = wanted
        var n = 2
        while (file.isFile && file.length() != size) {
            file = File(wanted.parentFile, "${wanted.nameWithoutExtension} ($n)" + wanted.extension.let { if (it.isEmpty()) "" else ".$it" })
            n++
        }
        return file
    }

    // An item as the log names it: enough of its key to follow it, and what it is.
    private fun told(item: LibraryItem) = "item ${item.key.take(8)} ${item.type}"

    private fun mb(bytes: Long) = when {
        bytes >= 1L shl 30 -> "%.1f GB".format(java.util.Locale.ROOT, bytes / 1073741824.0)
        bytes >= 1L shl 20 -> "%.1f MB".format(java.util.Locale.ROOT, bytes / 1048576.0)
        else -> "${bytes / 1024} KB"
    }

    // A name from the phone goes into a path here: nothing in it may leave the folder.
    private fun safe(name: String): String = name.replace(Regex("""[\\/:*?"<>|\u0000-\u001f]"""), "_").trim('.', ' ').ifEmpty { "file" }

    private companion object {
        val DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")
        const val ORIGINALS = "Originals"
        const val TRIES = 4
        const val RETRY_MS = 1_500L
        const val SPARE = 64L * 1024 * 1024

        // How long nothing may move before what the glasses hold is given up.
        const val GLASSES_MS = 15 * 60_000L
        const val GLASSES_PAUSE_MS = 500L
        const val LOOK_MS = 5_000L
    }
}
