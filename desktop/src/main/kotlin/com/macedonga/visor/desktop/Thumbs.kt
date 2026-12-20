package com.macedonga.visor.desktop

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import com.macedonga.visor.core.link.BlobChannel
import com.macedonga.visor.core.link.Dialer
import com.macedonga.visor.core.link.LinkRefused
import com.macedonga.visor.core.link.LinkState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Image
import java.io.IOException

/**
 * The gallery's pictures, asked of the phone as they come on screen and kept in memory only. The picture asked for
 * last is fetched first, and one nobody waits for any more is not fetched at all, so a fast scroll does not queue up
 * a screenful of pictures that already left.
 */
class Thumbs(private val phone: Phone, private val dialer: Dialer, private val scope: CoroutineScope) {
    private class Ask(val key: String, val px: Int, val answer: CompletableDeferred<ImageBitmap?>, var waiting: Int, var tries: Int = 0)

    private val kept = object : LinkedHashMap<String, ImageBitmap>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>?) = size > KEPT
    }
    private val asked = LinkedHashMap<String, Ask>()
    private val wake = Channel<Unit>(Channel.CONFLATED)

    fun start() {
        repeat(LANES) { scope.launch { lane() } }
    }

    /** The picture already in memory, if it is. */
    fun held(key: String, px: Int = SMALL): ImageBitmap? = synchronized(kept) { kept["$key@$px"] }

    /** The picture of [key], or null when the phone has none or is away. */
    suspend fun get(key: String, px: Int = SMALL): ImageBitmap? {
        held(key, px)?.let { return it }
        val name = "$key@$px"
        val ask = synchronized(asked) { asked.getOrPut(name) { Ask(key, px, CompletableDeferred(), 0) }.also { it.waiting++ } }
        wake.trySend(Unit)
        try {
            return ask.answer.await()
        } finally {
            synchronized(asked) { if (--ask.waiting == 0 && asked[name] === ask) asked.remove(name) }
        }
    }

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
                    open.thumb(ask.key, ask.px)?.let { bytes -> withContext(Dispatchers.Default) { Image.makeFromEncoded(bytes).toComposeImageBitmap() } }
                } catch (e: LinkRefused) {
                    null
                } catch (e: IOException) {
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
        private const val TRIES = 3
        private const val RETRY_MS = 600L
    }
}
