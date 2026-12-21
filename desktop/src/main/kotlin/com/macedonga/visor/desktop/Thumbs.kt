package com.macedonga.visor.desktop

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import com.macedonga.visor.core.link.BlobChannel
import com.macedonga.visor.core.link.Dialer
import com.macedonga.visor.core.link.LibraryItem
import com.macedonga.visor.core.link.LinkRefused
import com.macedonga.visor.core.link.LinkState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * The gallery's pictures. This computer makes what it can by itself: a picture kept in [dir] from an earlier time,
 * then one cut from the item's own file once it is imported. Only an item that is still on the phone alone is asked
 * of the phone, and what the phone sends is kept too, so it is asked once.
 *
 * Of those asked of the phone, the one asked for last is fetched first, and one nobody waits for any more is not
 * fetched at all, so a fast scroll does not queue up a screenful of pictures that already left.
 */
class Thumbs(
    private val phone: Phone, private val dialer: Dialer, private val ledger: Ledger, private val dir: File, private val scope: CoroutineScope,
    private val log: Log.Area,
) {
    private class Ask(val key: String, val px: Int, val file: File?, val answer: CompletableDeferred<ImageBitmap?>, var waiting: Int, var tries: Int = 0)

    private val kept = object : LinkedHashMap<String, ImageBitmap>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>?) = size > KEPT
    }
    private val asked = LinkedHashMap<String, Ask>()
    private val uncut = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val wake = Channel<Unit>(Channel.CONFLATED)

    // A whole photo is decoded to cut a small one from it: a few at a time.
    private val cutting = Semaphore(CUTTING)

    fun start() {
        repeat(LANES) { scope.launch { lane() } }
    }

    /** The picture already in memory, if it is. */
    fun held(item: LibraryItem, px: Int = SMALL): ImageBitmap? = synchronized(kept) { kept["${item.key}@$px"] }

    /** The picture of [item], or null when there is none to be had. It waits for the phone only for what is not here. */
    suspend fun get(item: LibraryItem, px: Int = SMALL): ImageBitmap? {
        held(item, px)?.let { return it }
        val file = if (px == SMALL) File(dir, name(item)) else null
        here(item, px, file)?.let { picture ->
            if (px == SMALL) synchronized(kept) { kept["${item.key}@$px"] = picture }
            return picture
        }
        // The whole photo is on this computer and is what the viewer shows: no larger preview is fetched for it.
        if (px != SMALL && item.type != LibraryItem.VIDEO && ledger.fileOf(item)?.isFile == true) return null
        val name = "${item.key}@$px"
        val ask = synchronized(asked) { asked.getOrPut(name) { Ask(item.key, px, file, CompletableDeferred(), 0) }.also { it.waiting++ } }
        wake.trySend(Unit)
        try {
            return ask.answer.await()
        } finally {
            synchronized(asked) { if (--ask.waiting == 0 && asked[name] === ask) asked.remove(name) }
        }
    }

    /** What this computer has of [item] without the phone: the picture kept in [file], or one cut from the imported file. */
    private suspend fun here(item: LibraryItem, px: Int, file: File?): ImageBitmap? {
        if (file != null) {
            withContext(Dispatchers.IO) { file.takeIf { it.isFile }?.let { runCatching { Image.makeFromEncoded(it.readBytes()).toComposeImageBitmap() }.getOrNull() } }?.let {
                log.d { "${item.key.take(8)}@$px from the kept picture" }
                return it
            }
        }
        val source = ledger.fileOf(item)?.takeIf { it.isFile } ?: return null
        return cutting.withPermit {
            withContext(Dispatchers.IO) {
                val began = System.currentTimeMillis()
                val made = Frames.of(source, video = item.type == LibraryItem.VIDEO, px)
                // Once an item: a grid asks again every time the tile comes back on screen.
                if (made == null && uncut.add(item.key)) log.w("${item.key.take(8)}@$px: no picture could be cut from the ${item.type} .${source.extension.lowercase()}, ${source.length()} bytes")
                else log.d { "${item.key.take(8)}@$px cut from the file in ${System.currentTimeMillis() - began} ms" }
                made?.use {
                    if (file != null) made.encodeToData(EncodedImageFormat.JPEG, QUALITY)?.use { keep(file, it.bytes) }
                    made.toComposeImageBitmap()
                }
            }
        }
    }

    private fun keep(file: File, bytes: ByteArray) {
        runCatching {
            file.parentFile.mkdirs()
            val part = File(file.parentFile, file.name + ".part")
            part.writeBytes(bytes)
            if (!part.renameTo(file)) part.delete()
        }
    }

    // The same item under a new key from the phone is still the same picture.
    private fun name(item: LibraryItem): String =
        MessageDigest.getInstance("SHA-1").digest("${item.name}|${item.size}|${item.time}".toByteArray()).joinToString("") { "%02x".format(it) } + ".jpg"

    private suspend fun lane() {
        var channel: BlobChannel? = null
        try {
            while (true) {
                val ask = synchronized(asked) { asked.values.lastOrNull()?.also { asked.remove("${it.key}@${it.px}") } }
                if (ask == null) {
                    wake.receive()
                    continue
                }
                val connected = phone.state.first { it is LinkState.Connected } as LinkState.Connected
                val picture = try {
                    val open = channel?.takeIf { !it.closed } ?: dialer.blob(connected.session.address, connected.phone).also { channel = it }
                    open.thumb(ask.key, ask.px)?.let { bytes ->
                        withContext(Dispatchers.Default) { Image.makeFromEncoded(bytes).toComposeImageBitmap() }.also { ask.file?.let { keep(it, bytes) } }
                    }
                } catch (e: LinkRefused) {
                    log.w("${ask.key.take(8)}@${ask.px}: the phone said ${e.code}")
                    null
                } catch (e: IOException) {
                    log.w("${ask.key.take(8)}@${ask.px}: ${e.javaClass.simpleName}: ${e.message}, try ${ask.tries + 1} of $TRIES")
                    channel?.close()
                    channel = null
                    // The link dropped under it: asked again once the phone is back, while someone still waits for it.
                    val again = synchronized(asked) {
                        val name = "${ask.key}@${ask.px}"
                        (ask.waiting > 0 && ++ask.tries < TRIES && name !in asked).also { if (it) asked[name] = ask }
                    }
                    if (again) {
                        delay(RETRY_MS)
                        continue
                    }
                    null
                } catch (e: IllegalArgumentException) {
                    // Bytes that are no picture.
                    log.w("${ask.key.take(8)}@${ask.px}: what the phone sent is no picture")
                    null
                }
                if (picture != null && ask.px == SMALL) synchronized(kept) { kept["${ask.key}@${ask.px}"] = picture }
                ask.answer.complete(picture)
                // Another lane may sleep while more is asked.
                wake.trySend(Unit)
            }
        } finally {
            channel?.close()
        }
    }

    companion object {
        const val SMALL = 320
        const val LARGE = 1600
        // A picture is up to 0.4 MB in memory.
        private const val KEPT = 200
        private const val LANES = 2
        private const val CUTTING = 3
        private const val QUALITY = 88
        private const val TRIES = 3
        private const val RETRY_MS = 600L
    }
}
