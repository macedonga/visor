package com.macedonga.visor.core.link

import com.macedonga.visor.core.protocol.currentTimeMillis

// A self-signed X.509 certificate for a P-256 key, written in DER as the JVM side writes it with BouncyCastle: CN=Visor,
// a random serial, a day before now to a hundred years on, ecdsa-with-SHA256. Nobody reads more than its key.

/** The SubjectPublicKeyInfo of a P-256 key whose point is [public64], `x ‖ y`: what [keyHash] is taken over. */
internal fun spki(public64: ByteArray): ByteArray =
    sequence(sequence(EC_PUBLIC_KEY, P256_CURVE), bitString(byteArrayOf(4) + public64))

/** The certificate's body for [public64], to be signed. */
internal fun certificateBody(public64: ByteArray, serial: ByteArray, now: Long = currentTimeMillis()): ByteArray {
    val name = sequence(set(sequence(COMMON_NAME, tlv(UTF8_STRING, "Visor".encodeToByteArray()))))
    return sequence(
        tlv(0xA0, integer(byteArrayOf(2))),
        integer(serial),
        sequence(ECDSA_SHA256),
        name,
        sequence(time(now - DAY_MS), time(now + 36_500 * DAY_MS)),
        name,
        spki(public64),
    )
}

/** The certificate: [body] and its DER ECDSA [signature]. */
internal fun certificate(body: ByteArray, signature: ByteArray): ByteArray =
    sequence(body, sequence(ECDSA_SHA256), bitString(signature))

/** The SubjectPublicKeyInfo of a DER certificate, as its bytes stand. */
internal fun spkiOf(certificate: ByteArray): ByteArray {
    val body = Der(certificate).children(Der(certificate).first()).first()
    val fields = Der(certificate).children(body)
    // version [0] is there in v3; then serial, signature, issuer, validity, subject, the key.
    val start = if ((certificate[fields[0].first].toInt() and 0xFF) == 0xA0) 1 else 0
    val key = fields[start + 5]
    return certificate.copyOfRange(key.first, key.last + 1)
}

/** A random positive serial of 63 bits at most, never zero. */
internal fun serial(random: ByteArray): ByteArray = random.copyOf(8).also {
    it[0] = (it[0].toInt() and 0x7F).toByte()
    it[7] = (it[7].toInt() or 1).toByte()
}

private const val DAY_MS = 86_400_000L
private const val UTF8_STRING = 0x0C

private val EC_PUBLIC_KEY = oid(byteArrayOf(0x2A, 0x86.toByte(), 0x48, 0xCE.toByte(), 0x3D, 0x02, 0x01))
private val P256_CURVE = oid(byteArrayOf(0x2A, 0x86.toByte(), 0x48, 0xCE.toByte(), 0x3D, 0x03, 0x01, 0x07))
private val ECDSA_SHA256 = oid(byteArrayOf(0x2A, 0x86.toByte(), 0x48, 0xCE.toByte(), 0x3D, 0x04, 0x03, 0x02))
private val COMMON_NAME = oid(byteArrayOf(0x55, 0x04, 0x03))

private fun tlv(tag: Int, value: ByteArray): ByteArray = byteArrayOf(tag.toByte()) + length(value.size) + value

private fun length(n: Int): ByteArray = when {
    n < 0x80 -> byteArrayOf(n.toByte())
    n < 0x100 -> byteArrayOf(0x81.toByte(), n.toByte())
    else -> byteArrayOf(0x82.toByte(), (n shr 8).toByte(), n.toByte())
}

private fun sequence(vararg parts: ByteArray) = tlv(0x30, parts.fold(ByteArray(0)) { all, part -> all + part })

private fun set(vararg parts: ByteArray) = tlv(0x31, parts.fold(ByteArray(0)) { all, part -> all + part })

private fun oid(body: ByteArray) = tlv(0x06, body)

private fun bitString(bytes: ByteArray) = tlv(0x03, byteArrayOf(0) + bytes)

// Big-endian, the fewest bytes, a zero in front when the top bit would make it negative.
private fun integer(bytes: ByteArray): ByteArray {
    var at = 0
    while (at < bytes.size - 1 && bytes[at] == 0.toByte() && bytes[at + 1] >= 0) at++
    val trimmed = bytes.copyOfRange(at, bytes.size)
    return tlv(0x02, if (trimmed[0] < 0) byteArrayOf(0) + trimmed else trimmed)
}

// UTCTime up to 2049, GeneralizedTime after, as X.509 says and BouncyCastle writes.
private fun time(millis: Long): ByteArray {
    val seconds = millis.floorDiv(1000)
    val days = seconds.floorDiv(86_400)
    val (year, month, day) = civil(days)
    val inDay = seconds - days * 86_400
    fun two(n: Long) = n.toString().padStart(2, '0')
    val clock = two(month.toLong()) + two(day.toLong()) + two(inDay / 3600) + two(inDay % 3600 / 60) + two(inDay % 60) + "Z"
    return if (year < 2050) {
        tlv(0x17, (two(year % 100L) + clock).encodeToByteArray())
    } else {
        tlv(0x18, (year.toString().padStart(4, '0') + clock).encodeToByteArray())
    }
}

/** The year, month and day of [days] since 1970-01-01, in the Gregorian calendar. */
private fun civil(days: Long): Triple<Long, Int, Int> {
    val z = days + 719_468
    val era = z.floorDiv(146_097)
    val doe = z - era * 146_097
    val yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365
    val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
    val mp = (5 * doy + 2) / 153
    val day = (doy - (153 * mp + 2) / 5 + 1).toInt()
    val month = (if (mp < 10) mp + 3 else mp - 9).toInt()
    val year = yoe + era * 400 + if (month <= 2) 1 else 0
    return Triple(year, month, day)
}

/** A reader of DER that finds elements by their place: each as the range of its bytes, tag to last value byte. */
private class Der(private val bytes: ByteArray) {
    /** The element that starts at 0. */
    fun first(): IntRange = at(0)

    /** The elements inside the constructed element [range]. */
    fun children(range: IntRange): List<IntRange> {
        val out = ArrayList<IntRange>()
        var at = valueStart(range.first)
        while (at <= range.last) {
            val child = at(at)
            out += child
            at = child.last + 1
        }
        return out
    }

    private fun at(start: Int): IntRange {
        val value = valueStart(start)
        return start until value + valueLength(start)
    }

    private fun valueStart(start: Int): Int {
        val first = bytes[start + 1].toInt() and 0xFF
        return start + 2 + if (first < 0x80) 0 else first and 0x7F
    }

    private fun valueLength(start: Int): Int {
        val first = bytes[start + 1].toInt() and 0xFF
        if (first < 0x80) return first
        var n = 0
        for (i in 0 until (first and 0x7F)) n = (n shl 8) or (bytes[start + 2 + i].toInt() and 0xFF)
        return n
    }
}
