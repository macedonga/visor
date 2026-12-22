package com.macedonga.visor.core.media

import com.macedonga.visor.core.protocol.Monitor
import kotlin.concurrent.Volatile
import kotlin.random.Random
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** Where an rtmp:// or rtmps:// address points, read the way the phone reads an address. */
class RtmpServer(val secure: Boolean, val host: String?, val port: Int, val app: String, val tcUrl: String)

/** [url] read as an RTMP server's address; throws on one that does not read. */
internal expect fun rtmpServer(url: String): RtmpServer

/** One connection to an RTMP server, TLS for rtmps, read and written as blocking streams. */
internal expect class RtmpLink(server: RtmpServer) {
    /** TCP, then TLS for rtmps; reads time out until [handshaken]. */
    fun connect()

    /** The handshakes are over: from now on a read waits as long as it must. */
    fun handshaken()

    /** One byte, 0 to 255; throws at the end of the stream. */
    fun read(): Int
    fun readFully(into: ByteArray)
    fun write(b: Int)
    fun write(bytes: ByteArray, from: Int, count: Int)
    fun flush()
    fun close()

    /** Closes the connection from any thread, under a blocked read or write. */
    fun abort()
}

/** A lock that can be tried for a while, as a ReentrantLock can. */
internal expect class TimedLock() {
    fun <T> withLock(block: () -> T): T
    fun tryLock(ms: Long): Boolean
    fun unlock()
}

/** What went wrong on an RTMP connection. */
class RtmpException(message: String) : Exception(message)

/**
 * A publishing RTMP client, rtmp:// or rtmps://: the simple handshake, connect, createStream and publish, then
 * FLV tags. HEVC goes out as enhanced RTMP (FourCC hvc1), H.264 and AAC the classic way. One instance is one
 * connection; it throws on the first failure and is not reused.
 */
class RtmpPublisher(private val url: String, private val key: String) {
    private lateinit var io: RtmpLink
    @Volatile private var link: RtmpLink? = null
    private val writeLock = TimedLock()
    private var outChunk = 128
    private var inChunk = 128
    private var streamId = 0
    private var txn = 1.0
    private val calls = Monitor()
    private val waiting = HashMap<Double, CompletableDeferred<List<Any?>>>()
    private val published = CompletableDeferred<String>()
    private var reader: Job? = null
    private var received = 0L
    private var acked = 0L
    private var window = 2_500_000L

    /** Why the server ended it, once it has. */
    @Volatile
    var failure: String? = null
        private set

    suspend fun connect(scope: CoroutineScope) = withContext(Dispatchers.IO) {
        val server = rtmpServer(url.trim().trimEnd('/'))
        io = RtmpLink(server).also { link = it }
        io.connect()
        handshake()
        io.handshaken()
        reader = scope.launch(Dispatchers.IO) { readLoop() }
        send(2, 0, MSG_SET_CHUNK_SIZE, 0, int32(OUT_CHUNK))
        outChunk = OUT_CHUNK

        val app = server.app.ifEmpty { error("the server address has no application, like /live2") }
        withTimeout(10_000) {
            call(
                "connect",
                linkedMapOf(
                    "app" to app, "type" to "nonprivate", "flashVer" to "FMLE/3.0 (compatible; Visor)", "tcUrl" to server.tcUrl,
                    "fourCcList" to listOf("hvc1"),
                ),
            )
        }
        notify("releaseStream", null, key)
        notify("FCPublish", null, key)
        val created = withTimeout(10_000) { call("createStream", null) }
        streamId = (created.getOrNull(1) as? Double)?.toInt() ?: 1
        sendCommand(streamId, "publish", 0.0, null, key, "live")
        val status = withTimeout(10_000) { published.await() }
        if (status != "NetStream.Publish.Start") error("the server answered $status")
    }

    /** The stream's description, sent once before the first media. */
    fun metadata(width: Int, height: Int, frameRate: Int, codec: BroadcastCodec, audio: AacFormat?) {
        val meta = linkedMapOf<String, Any?>(
            "width" to width.toDouble(), "height" to height.toDouble(), "framerate" to frameRate.toDouble(),
            "videocodecid" to if (codec == BroadcastCodec.HEVC) fourCc("hvc1").toDouble() else 7.0,
            "encoder" to "Visor",
        )
        if (audio != null) {
            meta["audiocodecid"] = 10.0
            meta["audiosamplerate"] = audio.sampleRate.toDouble()
            meta["stereo"] = audio.channels > 1
        }
        val body = ByteRun().apply {
            amf(this, "@setDataFrame")
            amf(this, "onMetaData")
            amfEcmaArray(this, meta)
        }.toByteArray()
        send(4, 0, MSG_DATA_AMF0, streamId, body)
    }

    /** The decoder configuration: an hvcC record for HEVC, an avcC one for H.264. */
    fun videoHeader(codec: BroadcastCodec, record: ByteArray) {
        val body = if (codec == BroadcastCodec.HEVC) {
            byteArrayOf((EX_HEADER or (FRAME_KEY shl 4) or PACKET_SEQUENCE_START).toByte()) + fourCcBytes("hvc1") + record
        } else {
            byteArrayOf(0x17, 0, 0, 0, 0) + record
        }
        send(6, 0, MSG_VIDEO, streamId, body)
    }

    /** One frame, length-prefixed NAL units, at [ms] from the start. */
    fun video(codec: BroadcastCodec, ms: Long, keyFrame: Boolean, units: ByteArray) {
        val body = if (codec == BroadcastCodec.HEVC) {
            val frame = if (keyFrame) FRAME_KEY else FRAME_INTER
            byteArrayOf((EX_HEADER or (frame shl 4) or PACKET_CODED_FRAMES_X).toByte()) + fourCcBytes("hvc1") + units
        } else {
            byteArrayOf(if (keyFrame) 0x17 else 0x27, 1, 0, 0, 0) + units
        }
        send(6, ms, MSG_VIDEO, streamId, body)
    }

    fun audioHeader(format: AacFormat) = send(4, 0, MSG_AUDIO, streamId, byteArrayOf(0xAF.toByte(), 0) + format.asc)

    fun audio(ms: Long, frame: ByteArray) = send(4, ms, MSG_AUDIO, streamId, byteArrayOf(0xAF.toByte(), 1) + frame)

    fun close() {
        // A writer stuck on a stalled server holds the lock; then the goodbye is skipped.
        runCatching {
            if (streamId != 0 && failure == null && writeLock.tryLock(500)) {
                try {
                    notify("FCUnpublish", null, key)
                    sendCommand(0, "deleteStream", 0.0, null, streamId.toDouble())
                } finally {
                    writeLock.unlock()
                }
            }
        }
        reader?.cancel()
        runCatching { io.close() }
        abort()
    }

    /** Closes the connection from any thread, under a blocked read or write. */
    fun abort() {
        runCatching { link?.abort() }
    }

    private fun handshake() {
        val c1 = ByteArray(1536).also { Random.nextBytes(it) }
        for (i in 0 until 8) c1[i] = 0
        io.write(3)
        io.write(c1, 0, c1.size)
        io.flush()
        val version = io.read()
        if (version != 3) throw RtmpException("not an RTMP server (version $version)")
        val s1 = ByteArray(1536).also(io::readFully)
        io.write(s1, 0, s1.size)
        io.flush()
        io.readFully(ByteArray(1536))
    }

    private suspend fun call(name: String, vararg args: Any?): List<Any?> {
        val id = txn++
        val answer = CompletableDeferred<List<Any?>>().also { calls.locked { waiting[id] = it } }
        sendCommand(0, name, id, *args)
        return answer.await()
    }

    private fun notify(name: String, vararg args: Any?) = sendCommand(0, name, txn++, *args)

    private fun sendCommand(stream: Int, name: String, id: Double, vararg args: Any?) {
        val body = ByteRun().apply {
            amf(this, name)
            amf(this, id)
            for (a in args) amf(this, a)
        }.toByteArray()
        send(if (stream == 0) 3 else 5, 0, MSG_COMMAND_AMF0, stream, body)
    }

    /** One message in chunks: a type-0 header first, type-3 headers after. */
    private fun send(csid: Int, ms: Long, type: Int, stream: Int, body: ByteArray) = writeLock.withLock {
        val extended = ms >= 0xFFFFFF
        val ts = if (extended) 0xFFFFFF else ms.toInt()
        io.write(csid and 0x3F)
        io.write(ts ushr 16); io.write(ts ushr 8); io.write(ts)
        io.write(body.size ushr 16); io.write(body.size ushr 8); io.write(body.size)
        io.write(type)
        io.write(stream); io.write(stream ushr 8); io.write(stream ushr 16); io.write(stream ushr 24)
        if (extended) io.write(int32(ms.toInt()), 0, 4)
        var off = 0
        while (off < body.size) {
            if (off > 0) {
                io.write(0xC0 or (csid and 0x3F))
                if (extended) io.write(int32(ms.toInt()), 0, 4)
            }
            val n = minOf(outChunk, body.size - off)
            io.write(body, off, n)
            off += n
        }
        io.flush()
    }

    private class Partial(var type: Int = 0, var length: Int = 0) {
        var body = ByteRun()
        var extended = false
    }

    private fun readLoop() {
        val partial = HashMap<Int, Partial>()
        try {
            while (true) {
                val b0 = io.read()
                val fmt = b0 ushr 6
                val csid = when (b0 and 0x3F) {
                    0 -> 64 + io.read()
                    1 -> 64 + io.read() + io.read() * 256
                    else -> b0 and 0x3F
                }
                val p = partial.getOrPut(csid) { Partial() }
                // Server timestamps are read past; type 3 repeats the extended one whenever the last header had it.
                if (fmt <= 2) p.extended = read24() == 0xFFFFFFL
                if (fmt <= 1) {
                    p.length = read24().toInt()
                    p.type = io.read()
                }
                if (fmt == 0) readInt32()
                if (p.extended) readInt32()
                val n = minOf(inChunk, p.length - p.body.size)
                val chunk = ByteArray(n).also(io::readFully)
                p.body.write(chunk)
                countIn(n + 12)
                if (p.body.size >= p.length) {
                    val body = p.body.toByteArray()
                    p.body = ByteRun()
                    onMessage(p.type, body)
                }
            }
        } catch (e: Exception) {
            failure = failure ?: (e.message ?: "the connection closed")
            calls.locked { waiting.values.toList() }.forEach { it.completeExceptionally(RtmpException(failure!!)) }
            published.completeExceptionally(RtmpException(failure!!))
        }
    }

    private fun countIn(n: Int) {
        received += n
        if (received - acked >= window / 2) {
            acked = received
            send(2, 0, MSG_ACK, 0, int32(received.toInt()))
        }
    }

    private fun onMessage(type: Int, body: ByteArray) {
        when (type) {
            MSG_SET_CHUNK_SIZE -> inChunk = readInt(body, 0) and 0x7FFFFFFF
            MSG_WINDOW_ACK -> window = readInt(body, 0).toLong()
            MSG_USER_CONTROL -> if (body.size >= 6 && body[1].toInt() == 6) {
                // Ping: answered with a pong carrying the same time.
                send(2, 0, MSG_USER_CONTROL, 0, byteArrayOf(0, 7) + body.copyOfRange(2, 6))
            }
            MSG_COMMAND_AMF0 -> {
                val values = readAmf(body)
                val name = values.getOrNull(0) as? String
                val id = values.getOrNull(1) as? Double ?: 0.0
                when (name) {
                    "_result" -> calls.locked { waiting.remove(id) }?.complete(values.drop(2))
                    "_error" -> {
                        val info = values.getOrNull(3) as? Map<*, *>
                        val why = (info?.get("description") ?: info?.get("code") ?: "refused").toString()
                        failure = why
                        calls.locked { waiting.remove(id) }?.completeExceptionally(RtmpException(why))
                    }
                    "onStatus" -> {
                        val info = values.getOrNull(3) as? Map<*, *>
                        val code = info?.get("code")?.toString().orEmpty()
                        if (code.startsWith("NetStream.Publish")) {
                            if (code != "NetStream.Publish.Start") failure = (info?.get("description") ?: code).toString()
                            published.complete(code)
                        }
                    }
                }
            }
        }
    }

    private fun read24(): Long = ((io.read() shl 16) or (io.read() shl 8) or io.read()).toLong()

    private fun readInt32(): Int = (io.read() shl 24) or (io.read() shl 16) or (io.read() shl 8) or io.read()

    private companion object {
        const val MSG_SET_CHUNK_SIZE = 1
        const val MSG_ACK = 3
        const val MSG_USER_CONTROL = 4
        const val MSG_WINDOW_ACK = 5
        const val MSG_AUDIO = 8
        const val MSG_VIDEO = 9
        const val MSG_DATA_AMF0 = 18
        const val MSG_COMMAND_AMF0 = 20
        const val OUT_CHUNK = 4096

        // Enhanced RTMP video header: IsExHeader, frame type, packet type.
        const val EX_HEADER = 0x80
        const val FRAME_KEY = 1
        const val FRAME_INTER = 2
        const val PACKET_SEQUENCE_START = 0
        const val PACKET_CODED_FRAMES_X = 3
    }
}

private fun fourCc(s: String): Int = s.fold(0) { acc, c -> (acc shl 8) or c.code }

private fun fourCcBytes(s: String) = s.encodeToByteArray()

private fun int32(v: Int) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())

private fun readInt(b: ByteArray, at: Int) =
    ((b[at].toInt() and 0xFF) shl 24) or ((b[at + 1].toInt() and 0xFF) shl 16) or ((b[at + 2].toInt() and 0xFF) shl 8) or (b[at + 3].toInt() and 0xFF)

private fun amf(out: ByteRun, value: Any?) {
    when (value) {
        null -> out.write(5)
        is Double -> {
            out.write(0)
            val bits = value.toBits()
            for (i in 7 downTo 0) out.write((bits ushr (i * 8)).toInt())
        }
        is Boolean -> {
            out.write(1)
            out.write(if (value) 1 else 0)
        }
        is String -> {
            out.write(2)
            amfKey(out, value)
        }
        is Map<*, *> -> {
            out.write(3)
            for ((k, v) in value) {
                amfKey(out, k.toString())
                amf(out, v)
            }
            out.write(0); out.write(0); out.write(9)
        }
        is List<*> -> {
            out.write(10)
            out.write(int32(value.size))
            for (v in value) amf(out, v)
        }
        is Number -> amf(out, value.toDouble())
        else -> amf(out, value.toString())
    }
}

private fun amfEcmaArray(out: ByteRun, values: Map<String, Any?>) {
    out.write(8)
    out.write(int32(values.size))
    for ((k, v) in values) {
        amfKey(out, k)
        amf(out, v)
    }
    out.write(0); out.write(0); out.write(9)
}

private fun amfKey(out: ByteRun, key: String) {
    val bytes = key.encodeToByteArray()
    out.write(bytes.size ushr 8); out.write(bytes.size)
    out.write(bytes)
}

/** A command body read from the start, as a DataInputStream reads it. */
private class AmfInput(private val bytes: ByteArray) {
    private var at = 0

    fun available(): Int = bytes.size - at

    fun byte(): Int {
        if (at >= bytes.size) throw RtmpException("the command ends early")
        return bytes[at++].toInt() and 0xFF
    }

    fun short(): Int = (byte() shl 8) or byte()

    fun int(): Int = (byte() shl 24) or (byte() shl 16) or (byte() shl 8) or byte()

    fun long(): Long = (int().toLong() shl 32) or (int().toLong() and 0xFFFFFFFFL)

    fun bytes(count: Int): ByteArray {
        if (count < 0 || count > available()) throw RtmpException("the command ends early")
        return bytes.copyOfRange(at, at + count).also { at += count }
    }
}

/** The AMF0 values in a command body; objects and ECMA arrays come back as maps. */
private fun readAmf(body: ByteArray): List<Any?> {
    val input = AmfInput(body)
    val out = ArrayList<Any?>()
    while (input.available() > 0) out += runCatching { readValue(input) }.getOrElse { return out }
    return out
}

private fun readValue(input: AmfInput): Any? = when (val marker = input.byte()) {
    0 -> Double.fromBits(input.long())
    1 -> input.byte() != 0
    2 -> readKey(input)
    3 -> readObject(input)
    5, 6 -> null
    8 -> {
        input.int()
        readObject(input)
    }
    10 -> List(input.int()) { readValue(input) }
    12 -> input.bytes(input.int()).decodeToString()
    else -> throw RtmpException("AMF0 marker $marker")
}

private fun readObject(input: AmfInput): Map<String, Any?> {
    val map = LinkedHashMap<String, Any?>()
    while (true) {
        val key = readKey(input)
        if (key.isEmpty()) {
            input.byte()
            return map
        }
        map[key] = readValue(input)
    }
}

private fun readKey(input: AmfInput): String = input.bytes(input.short()).decodeToString()
