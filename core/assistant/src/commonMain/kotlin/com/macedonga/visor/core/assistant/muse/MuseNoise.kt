package com.macedonga.visor.core.assistant.muse

import com.macedonga.visor.core.protocol.Wire
import com.macedonga.visor.core.protocol.X25519
import com.macedonga.visor.core.protocol.aesGcmOpen
import com.macedonga.visor.core.protocol.aesGcmSeal
import com.macedonga.visor.core.protocol.hmacSha256
import com.macedonga.visor.core.protocol.secureRandomBytes
import com.macedonga.visor.core.protocol.sha256

// How a gadget talks to a Muse's machine, from Meta's Muse Gadget SDK: Noise XX over a WebSocket, and HTTP requests in
// protobuf inside it.

/** One direction of a Noise session: AES-256-GCM, the nonce a counter. */
internal class NoiseCipher(private val key: ByteArray) {
    private var count = 0L

    private fun nonce() = ByteArray(12) { i -> if (i < 4) 0 else (count ushr (8 * (11 - i))).toByte() }

    fun seal(plain: ByteArray, ad: ByteArray = NOTHING): ByteArray = aesGcmSeal(key, nonce(), ad, plain).also { count++ }

    fun open(sealed: ByteArray, ad: ByteArray = NOTHING): ByteArray {
        require(sealed.size >= 16) { "a sealed message of ${sealed.size} bytes" }
        return requireNotNull(aesGcmOpen(key, nonce(), ad, sealed)) { "a message from Muse did not decrypt" }.also { count++ }
    }
}

/** Noise_XX_25519_AESGCM_SHA256 from the initiator's side, with no prologue and empty payloads. */
internal class NoiseHandshake {
    private var h = "Noise_XX_25519_AESGCM_SHA256".encodeToByteArray().copyOf(32)
    private var ck = h
    private var cipher: NoiseCipher? = null
    private val ephemeral = X25519.generate()

    init {
        mix(NOTHING)
    }

    private fun mix(data: ByteArray) {
        h = sha256(h, data)
    }

    private fun mixKey(secret: ByteArray) {
        val (next, key) = expand(secret)
        ck = next
        cipher = NoiseCipher(key)
    }

    private fun expand(secret: ByteArray): Pair<ByteArray, ByteArray> {
        val prk = hmacSha256(ck, secret)
        val first = hmacSha256(prk, byteArrayOf(1))
        return first to hmacSha256(prk, first + 2)
    }

    private fun seal(plain: ByteArray): ByteArray = (cipher?.seal(plain, h) ?: plain).also(::mix)

    private fun open(sealed: ByteArray): ByteArray = checkNotNull(cipher).open(sealed, h).also { mix(sealed) }

    fun first(): ByteArray {
        mix(ephemeral.second)
        return ephemeral.second + seal(NOTHING)
    }

    /** The answer to Muse's message, and the ciphers to send and to receive with. */
    fun finish(second: ByteArray): Triple<ByteArray, NoiseCipher, NoiseCipher> {
        require(second.size >= 96) { "Muse's handshake is ${second.size} bytes" }
        val theirs = second.copyOf(32)
        mix(theirs)
        mixKey(X25519.shared(ephemeral.first, theirs))
        val theirStatic = open(second.copyOfRange(32, 80))
        mixKey(X25519.shared(ephemeral.first, theirStatic))
        open(second.copyOfRange(80, second.size))
        // The token at the upgrade already says who this is, so the static key is a new one each time.
        val static = X25519.generate()
        val sealed = seal(static.second)
        mixKey(X25519.shared(static.first, theirs))
        val third = sealed + seal(NOTHING)
        val (send, receive) = expand(NOTHING)
        return Triple(third, NoiseCipher(send), NoiseCipher(receive))
    }
}

/** What came back on one request's stream. [status] is 0 except in the frame with the answer's head. */
internal class MuseFrame(val stream: Long, val status: Int, val data: ByteArray, val ends: Boolean, val reset: String? = null)

/** The frames of the requests, sealed on the way out and put together on the way in. */
internal class MuseTransport(private val sending: NoiseCipher, private val receiving: NoiseCipher) {
    private var last = 0L

    private class Parts(val total: Int) {
        val chunks = HashMap<Int, ByteArray>()
    }

    private val parts = HashMap<Long, Parts>()

    /** A request's first frames, and the number of its stream. */
    fun request(verb: String, path: String, headers: Map<String, String>, body: ByteArray, ends: Boolean, gadget: Boolean): Pair<Long, List<ByteArray>> {
        val stream = ++last
        var request = Wire.fieldString(1, verb) + Wire.fieldString(2, path)
        for ((name, value) in headers) request += Wire.fieldBytes(3, Wire.fieldString(1, name) + Wire.fieldString(2, value))
        if (body.isNotEmpty()) request += Wire.fieldBytes(4, body)
        if (ends) request += Wire.fieldVarint(5, 1)
        return stream to seal(stream, 2, request, gadget)
    }

    fun more(stream: Long, data: ByteArray, ends: Boolean, gadget: Boolean): List<ByteArray> =
        seal(stream, 4, Wire.fieldBytes(1, data) + if (ends) Wire.fieldVarint(2, 1) else NOTHING, gadget)

    fun cancel(stream: Long): List<ByteArray> = seal(stream, 5, Wire.fieldVarint(1, CANCELLED) + Wire.fieldString(2, "consumer closed"), false)

    private fun seal(stream: Long, field: Int, message: ByteArray, gadget: Boolean): List<ByteArray> {
        val envelope = (if (gadget) Wire.fieldVarint(1, GADGET_SERVICE) else NOTHING) +
            Wire.fieldBytes(2, Wire.fieldVarint(1, stream) + Wire.fieldBytes(field, message))
        val id = secureRandomBytes(8).fold(0L) { all, b -> (all shl 8) or (b.toLong() and 0xFF) }
        val total = (envelope.size + MAX_CHUNK - 1) / MAX_CHUNK
        return (0 until total).map { i ->
            val chunk = envelope.copyOfRange(i * MAX_CHUNK, minOf(envelope.size, (i + 1) * MAX_CHUNK))
            sending.seal(Wire.fieldVarintNonZero(1, id) + Wire.fieldVarintNonZero(2, i.toLong()) + Wire.fieldVarint(3, total.toLong()) + Wire.fieldBytes(4, chunk))
        }
    }

    /** The frame that [sealed] completes; null while there is more of it to come. */
    fun open(sealed: ByteArray): MuseFrame? {
        val chunk = Wire.parse(receiving.open(sealed))
        val whole = join(chunk.varint(1), chunk.varint(2).toInt(), chunk.varint(3, 1).toInt(), chunk.bytes(4)) ?: return null
        val frame = Wire.parse(Wire.parse(whole).bytes(1))
        val stream = frame.varint(1)
        return when {
            frame.has(3) -> Wire.parse(frame.bytes(3)).let { MuseFrame(stream, it.varint(1).toInt(), it.bytes(3), it.varint(4) != 0L) }
            frame.has(4) -> Wire.parse(frame.bytes(4)).let { MuseFrame(stream, 0, it.bytes(1), it.varint(2) != 0L) }
            frame.has(5) -> Wire.parse(frame.bytes(5)).let { MuseFrame(stream, 0, NOTHING, true, it.bytes(2).decodeToString().ifEmpty { "code ${it.varint(1)}" }) }
            else -> null
        }
    }

    private fun join(id: Long, index: Int, total: Int, data: ByteArray): ByteArray? {
        if (total == 1) return data
        require(total in 2..MAX_CHUNKS && index in 0 until total) { "chunk $index of $total" }
        val message = parts.getOrPut(id) {
            require(parts.size < MAX_PARTS) { "too many messages in parts" }
            Parts(total)
        }
        require(message.total == total) { "a message changed its size" }
        message.chunks[index] = data
        if (message.chunks.size < total) return null
        parts.remove(id)
        val out = ByteArray(message.chunks.values.sumOf { it.size })
        var at = 0
        for (i in 0 until total) message.chunks.getValue(i).let { it.copyInto(out, at); at += it.size }
        return out
    }

    private companion object {
        const val GADGET_SERVICE = 6L
        const val CANCELLED = 1L
        const val MAX_CHUNK = 65_489
        const val MAX_CHUNKS = 256
        const val MAX_PARTS = 16
    }
}

internal val NOTHING = ByteArray(0)
