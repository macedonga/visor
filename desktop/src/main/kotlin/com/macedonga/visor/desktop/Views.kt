package com.macedonga.visor.desktop

import com.macedonga.visor.core.link.BlobChannel
import com.macedonga.visor.core.link.BlobDamaged
import com.macedonga.visor.core.link.Dialer
import com.macedonga.visor.core.link.Library
import com.macedonga.visor.core.link.LibraryItem
import com.macedonga.visor.core.link.LinkRefused
import com.macedonga.visor.core.link.LinkState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/** The whole photo or video of an item, for the viewer. */
sealed interface Full {
    /** On its way from the phone. */
    data class Loading(val received: Long = 0, val size: Long = 0) : Full
    data class Ready(val file: File) : Full

    /** The phone is away, and this computer has no copy. */
    data object Waiting : Full

    /** Only the glasses have it: there is the preview, and no more until it is imported. */
    data object OnGlasses : Full
    data object Gone : Full
}

/**
 * The files the viewer shows: this computer's own copy when the item was imported, else the phone's, fetched whole
 * into a folder the system may empty. One file at a time, on a connection of its own; a fetch that was left goes on
 * from where it stopped the next time.
 */
class Views(private val phone: Phone, private val dialer: Dialer, private val ledger: Ledger, private val dir: File) {
    private val turn = Mutex()
    private var blob: BlobChannel? = null

    /** The file of [item] as it comes: how far it is, then where it is. */
    fun open(item: LibraryItem): Flow<Full> = channelFlow {
        val main = item.parts.firstOrNull { it.name == Library.MAIN }
        val here = here(item)
        when {
            here != null -> send(Full.Ready(here))
            !item.onPhone || main == null -> send(Full.OnGlasses)
            else -> fetch(item, cached(item), main.size)
        }
    }.conflate()

    /** This computer's copy of [item]: the imported file, or one fetched before. */
    fun here(item: LibraryItem): File? {
        ledger.fileOf(item)?.takeIf { it.isFile }?.let { return it }
        val size = item.parts.firstOrNull { it.name == Library.MAIN }?.size ?: return null
        return cached(item).takeIf { it.isFile && it.length() == size }?.also { it.setLastModified(System.currentTimeMillis()) }
    }

    private suspend fun ProducerScope<Full>.fetch(item: LibraryItem, target: File, size: Long) {
        var tries = 0
        while (true) {
            if (phone.state.value !is LinkState.Connected) send(Full.Waiting)
            val connected = phone.state.first { it is LinkState.Connected } as LinkState.Connected
            send(Full.Loading(File(target.path + BlobChannel.PART).takeIf { it.isFile }?.length() ?: 0, size))
            try {
                turn.withLock {
                    withContext(Dispatchers.IO) { dir.mkdirs() }
                    val channel = blob?.takeIf { !it.closed } ?: dialer.blob(connected.session.address, connected.phone).also { blob = it }
                    try {
                        // Said from the channel's own thread; only the newest number is kept.
                        channel.file(item.key, Library.MAIN, target) { received, total -> trySend(Full.Loading(received, total)) }
                    } catch (e: CancellationException) {
                        // Left in the middle of a file: the next one starts on a clean connection.
                        channel.close()
                        blob = null
                        throw e
                    }
                }
                withContext(Dispatchers.IO) { trim(target) }
                send(Full.Ready(target))
                return
            } catch (e: LinkRefused) {
                send(Full.Gone)
                return
            } catch (e: BlobDamaged) {
                if (++tries >= TRIES) {
                    send(Full.Gone)
                    return
                }
            } catch (e: IOException) {
                blob?.close()
                blob = null
                // A link that keeps dropping: said, and tried again more slowly for as long as the picture is open.
                if (++tries >= TRIES) {
                    send(Full.Waiting)
                    delay(RETRY_MS * 4)
                    tries = 0
                }
                delay(RETRY_MS)
            }
        }
    }

    /**
     * The clip inside a live photo, cut out into a file of its own: the phone's Motion Photo keeps it as the last
     * bytes of the JPEG and says how many in its XMP. Null for a photo without one.
     */
    suspend fun clip(item: LibraryItem, photo: File): File? = withContext(Dispatchers.IO) {
        runCatching {
            val target = File(dir, name(item) + ".clip.mp4")
            if (target.isFile && target.length() > 0) return@runCatching target
            val length = clipLength(photo) ?: return@runCatching null
            if (length <= 0 || length >= photo.length()) return@runCatching null
            dir.mkdirs()
            val part = File(target.path + ".new")
            RandomAccessFile(photo, "r").use { input ->
                input.seek(photo.length() - length)
                part.outputStream().use { out ->
                    val buffer = ByteArray(64 * 1024)
                    var left = length
                    while (left > 0) {
                        val n = input.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                        if (n <= 0) break
                        out.write(buffer, 0, n)
                        left -= n
                    }
                }
            }
            if (!part.renameTo(target)) {
                part.delete()
                return@runCatching null
            }
            target
        }.getOrNull()
    }

    private fun clipLength(photo: File): Long? {
        val head = ByteArray(minOf(photo.length(), HEAD.toLong()).toInt())
        RandomAccessFile(photo, "r").use { it.readFully(head) }
        val text = String(head, Charsets.ISO_8859_1)
        // The container's list: the item that is the clip says its length. An older Motion Photo says an offset from the end.
        ITEM.findAll(text).firstOrNull { "MotionPhoto" in it.value }?.let { item -> LENGTH.find(item.value)?.groupValues?.get(1)?.toLongOrNull()?.let { return it } }
        return MICRO.find(text)?.groupValues?.get(1)?.toLongOrNull()
    }

    private fun cached(item: LibraryItem) = File(dir, name(item) + "." + item.name.substringAfterLast('.', "bin").filter { it.isLetterOrDigit() }.take(5))

    // A key from the phone goes into a path here.
    private fun name(item: LibraryItem) = item.key.replace(Regex("[^A-Za-z0-9_-]"), "_").take(80) + "-" + item.size

    /** Keeps the folder under [CAP]: the files looked at longest ago go first, never [keep]. */
    private fun trim(keep: File) {
        val files = dir.listFiles()?.filter { it.isFile }.orEmpty().sortedBy { it.lastModified() }
        var total = files.sumOf { it.length() }
        for (file in files) {
            if (total <= CAP) break
            if (file == keep) continue
            total -= file.length()
            file.delete()
        }
    }

    private companion object {
        const val TRIES = 3
        const val RETRY_MS = 1_200L
        const val CAP = 2L * 1024 * 1024 * 1024
        const val HEAD = 256 * 1024
        val ITEM = Regex("""<Container:Item\b[^>]*>""")
        val LENGTH = Regex("""Item:Length="(\d+)"""")
        val MICRO = Regex("""MicroVideoOffset="(\d+)"""")
    }
}
