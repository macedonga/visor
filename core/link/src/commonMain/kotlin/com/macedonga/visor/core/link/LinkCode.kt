package com.macedonga.visor.core.link

import com.macedonga.visor.core.protocol.hmacSha256
import com.macedonga.visor.core.protocol.secureRandomBytes
import kotlin.io.encoding.Base64

/**
 * What the computer's QR code says: `https://visor.macedonga.com/link/#<computer id>.<secret>.<key hash>`. The part
 * after `#` never reaches the site. The secret lives for one pairing; the key hash is the start of [keyHash] of the
 * computer's certificate, so the phone knows the computer that dials it is the one on the screen.
 */
class LinkCode(val computer: String, val secret: ByteArray, val keyHash: ByteArray) {
    fun url(): String = "$PAGE#$computer.${secret.base64()}.${keyHash.base64()}"

    companion object {
        const val PAGE = "https://visor.macedonga.com/link/"
        private const val HOST = "visor.macedonga.com"
        private const val SECRET_BYTES = 16
        private const val HASH_BYTES = 16
        private const val QUERY = "?c="
        private const val APP_LINK = "visor://link"
        private val ID = Regex("[A-Za-z0-9_-]{6,16}")

        fun fresh(identity: LinkIdentity): LinkCode =
            LinkCode(identity.id, random(SECRET_BYTES), identity.keyHash.copyOf(HASH_BYTES))

        /**
         * Reads a scanned code or an opened link. Null for anything else. The site's own page hands the code to the
         * app as `?c=`, because an Android intent address has no room for a `#`; on an iPhone it opens
         * `visor://link/?c=`.
         */
        fun parse(text: String): LinkCode? {
            val at = text.indexOf('#').takeIf { it >= 0 } ?: text.indexOf(QUERY).takeIf { it >= 0 } ?: return null
            val address = text.substring(0, at)
            if (address.removePrefix("https://").trimEnd('/') != "$HOST/link" && address.trimEnd('/') != APP_LINK) return null
            val code = if (text[at] == '#') text.substring(at + 1) else text.substring(at + QUERY.length).substringBefore('#')
            val parts = code.split('.')
            if (parts.size != 3 || !ID.matches(parts[0])) return null
            val secret = parts[1].unbase64()?.takeIf { it.size == SECRET_BYTES } ?: return null
            val hash = parts[2].unbase64()?.takeIf { it.size == HASH_BYTES } ?: return null
            return LinkCode(parts[0], secret, hash)
        }
    }
}

/**
 * Each end proves it holds the code's secret, over both certificates as it sees them. A computer that talks to the
 * wrong phone, or through someone in the middle, gets a proof it cannot use.
 */
internal object Pairing {
    fun computer(secret: ByteArray, computerKey: ByteArray, phoneKey: ByteArray): String =
        mac(secret, "visor-link computer", computerKey, phoneKey)

    fun phone(secret: ByteArray, computerKey: ByteArray, phoneKey: ByteArray): String =
        mac(secret, "visor-link phone", computerKey, phoneKey)

    fun same(a: String, b: String): Boolean = sameBytes(a.encodeToByteArray(), b.encodeToByteArray())

    private fun mac(secret: ByteArray, label: String, computerKey: ByteArray, phoneKey: ByteArray): String =
        hmacSha256(secret, label.encodeToByteArray() + byteArrayOf(0) + computerKey + phoneKey).base64()
}

internal fun random(bytes: Int): ByteArray = secureRandomBytes(bytes)

internal fun sha256(bytes: ByteArray): ByteArray = com.macedonga.visor.core.protocol.sha256(bytes)

/** Equal bytes, in a time that does not say where they differ. */
internal fun sameBytes(a: ByteArray, b: ByteArray): Boolean {
    if (a.size != b.size) return false
    var diff = 0
    for (i in a.indices) diff = diff or (a[i].toInt() xor b[i].toInt())
    return diff == 0
}

private val URL_SAFE = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)

// What java.util.Base64's URL decoder takes: padded or not, nothing else.
private val URL_SAFE_READ = Base64.UrlSafe.withPadding(Base64.PaddingOption.PRESENT_OPTIONAL)

fun ByteArray.base64(): String = URL_SAFE.encode(this)

fun String.unbase64(): ByteArray? = try {
    URL_SAFE_READ.decode(this)
} catch (e: IllegalArgumentException) {
    null
}

fun ByteArray.hex(): String = joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
