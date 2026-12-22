package com.macedonga.visor.shared

import com.macedonga.visor.connection.RequestBook
import com.macedonga.visor.core.protocol.Wire
import com.macedonga.visor.core.session.DataXConnection
import com.macedonga.visor.core.session.DataXMessage
import com.macedonga.visor.core.session.Responder
import kotlin.coroutines.resume
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.Rect
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Surface
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSURL
import platform.Foundation.NSURLSession
import platform.Foundation.dataTaskWithRequest
import platform.Foundation.setValue

/**
 * svc9000 on an iPhone: the Display asks for an app's icon with an `itunessiconlookup` link (note 232). Its bundle id
 * is looked up at Apple, and the artwork goes back as the Android app sends what it fetches: a ResponseData {1 data,
 * 2 compressed, 3 total} per chunk, then an OK status. RequestQuery: 1 url, 2 compress, 3 transformations (1 image
 * scale {1 w, 2 h, 3 format, 5 keep aspect, 6 quality}), 4 chunk size, 6 who asked. Other links are answered unknown.
 */
internal class AppIcons(private val scope: CoroutineScope, private val requests: RequestBook, private val log: (String) -> Unit) : Responder {

    override suspend fun respond(message: DataXMessage, connection: DataXConnection) {
        if (message.info.flags.isClosed || message.info.messageType != MT_REQUEST) return
        val query = runCatching { Wire.parse(message.payload) }.getOrNull() ?: return
        val url = query.bytes(1).decodeToString()
        val reply = DataXConnection.mirror(message.info.channelId)
        val scheme = url.substringBefore(':').lowercase()
        if (scheme != SCHEME) {
            requests.finish(requests.start(url, query.varint(6).toInt()), "turned down", failed = false)
            runCatching { connection.sendStatus(reply, UNKNOWN_TYPE) }
            return
        }
        // Off the reader: two downloads must not hold up everything else on the link.
        scope.launch { serve(url, query, reply, connection) }
    }

    private suspend fun serve(url: String, q: Wire.Fields, reply: Int, mux: DataXConnection) {
        val id = requests.start(url, q.varint(6).toInt(), scaleOf(q)?.let { "${it.width}x${it.height}" }.orEmpty())
        suspend fun refuse(why: String) {
            requests.finish(id, why, failed = true)
            runCatching { mux.sendStatus(reply, INTERNAL_ERROR) }
        }
        try {
            val bundle = bundleIdIn(url) ?: return refuse("no bundle id in the link")
            val scale = scaleOf(q)
            val found = get("$LOOKUP?bundleId=$bundle") ?: return refuse("Apple did not answer")
            val app = Json.parseToJsonElement(found.decodeToString()).jsonObject["results"]?.jsonArray?.firstOrNull()?.jsonObject
                ?: return refuse("not in the App Store")
            // The smallest of Apple's three that is still as big as the one asked for.
            val side = scale?.let { max(it.width, it.height) } ?: 512
            val sizes = listOf(60 to "artworkUrl60", 100 to "artworkUrl100", 512 to "artworkUrl512")
            val art = (sizes.filter { it.first >= side } + sizes.reversed()).firstNotNullOfOrNull { (_, key) ->
                app[key]?.jsonPrimitive?.content?.takeIf(::isApples)
            } ?: return refuse("no icon in Apple's answer")
            val icon = get(art) ?: return refuse("the icon did not download")
            val body = scale?.let { scaled(icon, it) } ?: icon
            val chunk = (q.varint(4).toInt().takeIf { it > 0 } ?: DEFAULT_CHUNK).coerceAtMost(MAX_CHUNK)
            for (at in body.indices step chunk) {
                val piece = body.copyOfRange(at, minOf(body.size, at + chunk))
                mux.send(reply, Wire.fieldBytes(1, piece) + Wire.fieldVarint(2, 0) + Wire.fieldVarint(3, body.size.toLong()), messageType = MT_REQUEST)
            }
            mux.sendStatus(reply, OK)
            requests.finish(id, "App Store icon" + if (body !== icon) ", scaled" else "", failed = false, bytes = body.size.toLong())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            log("Icons: ${bundleIdIn(url)} failed: ${error.message}")
            refuse("failed: ${error.message}")
        }
    }

    private class Scale(val width: Int, val height: Int, val format: Int, val keepAspect: Boolean, val quality: Int)

    private fun scaleOf(q: Wire.Fields): Scale? = q.repeatedBytes(3).firstNotNullOfOrNull { t ->
        Wire.parse(t).takeIf { it.has(1) }?.let { Wire.parse(it.bytes(1)) }?.let {
            Scale(it.varint(1).toInt(), it.varint(2).toInt(), it.varint(3).toInt(), it.varint(5) != 0L, it.varint(6).toInt())
        }
    }?.takeIf { it.width > 0 && it.height > 0 }

    /** The icon fitted to the asked size and format, as the Android app fits images; null to send it as it came. */
    private fun scaled(image: ByteArray, s: Scale): ByteArray? {
        val decoded = runCatching { Image.makeFromEncoded(image) }.getOrNull() ?: return null
        val (w, h) = if (s.keepAspect) {
            val k = minOf(s.width.toFloat() / decoded.width, s.height.toFloat() / decoded.height, 1f)
            max(1, (decoded.width * k).roundToInt()) to max(1, (decoded.height * k).roundToInt())
        } else s.width to s.height
        val surface = Surface.makeRasterN32Premul(w, h)
        surface.canvas.drawImageRect(
            decoded, Rect.makeWH(decoded.width.toFloat(), decoded.height.toFloat()), Rect.makeWH(w.toFloat(), h.toFloat()),
            SamplingMode.LINEAR, null, true,
        )
        val format = when (s.format) {
            FORMAT_PNG -> EncodedImageFormat.PNG
            FORMAT_WEBP -> EncodedImageFormat.WEBP
            else -> EncodedImageFormat.JPEG
        }
        val out = surface.makeImageSnapshot().encodeToData(format, if (s.quality in 1..100) s.quality else DEFAULT_QUALITY)?.bytes
        return out?.takeIf { it.size < image.size }
    }

    private companion object {
        const val SCHEME = "itunessiconlookup"
        const val LOOKUP = "https://itunes.apple.com/lookup"
        const val MT_REQUEST = 0
        const val OK = 0
        const val INTERNAL_ERROR = 0xC004
        const val UNKNOWN_TYPE = 0xD001
        const val DEFAULT_CHUNK = 1024
        // A DataX message holds at most 16383 bytes, header included.
        const val MAX_CHUNK = 16_000
        const val FORMAT_PNG = 1
        const val FORMAT_WEBP = 2
        const val DEFAULT_QUALITY = 85
    }
}

/** The bundle id in an `itunessiconlookup` link: a bundleId parameter, or what follows the scheme. Its exact form is not yet seen. */
internal fun bundleIdIn(link: String): String? {
    val rest = link.substringAfter(':').trimStart('/')
    val named = rest.substringAfter('?', "").split('&').firstNotNullOfOrNull { pair ->
        pair.split('=', limit = 2).takeIf { it.size == 2 && it[0].lowercase() in BUNDLE_KEYS }?.get(1)
    }
    return (named ?: rest.substringBefore('?').substringBefore('/')).takeIf(BUNDLE::matches)
}

private val BUNDLE_KEYS = setOf("bundleid", "bundle_id", "id")
private val BUNDLE = Regex("[A-Za-z0-9-]+(\\.[A-Za-z0-9-]+)+")

// Only Apple's own hosts, over https: the artwork address comes from Apple's answer.
private fun isApples(url: String): Boolean {
    val host = NSURL.URLWithString(url)?.takeIf { it.scheme == "https" }?.host ?: return false
    return host.endsWith(".mzstatic.com") || host.endsWith(".apple.com")
}

/** The body at [url] when it answers 200, else null. [accept] is the type asked for, when it matters. */
internal suspend fun get(url: String, accept: String? = null): ByteArray? {
    val address = NSURL.URLWithString(url) ?: return null
    val request = NSMutableURLRequest(uRL = address).apply {
        setTimeoutInterval(15.0)
        accept?.let { setValue(it, forHTTPHeaderField = "Accept") }
    }
    return suspendCancellableCoroutine { done ->
        val task = NSURLSession.sharedSession.dataTaskWithRequest(request) { data, response, error ->
            val ok = error == null && (response as? NSHTTPURLResponse)?.statusCode == 200L
            done.resume(if (ok) data?.toByteArray() else null)
        }
        done.invokeOnCancellation { task.cancel() }
        task.resume()
    }
}
