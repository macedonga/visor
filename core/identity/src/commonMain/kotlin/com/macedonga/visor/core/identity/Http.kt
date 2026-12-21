package com.macedonga.visor.core.identity

/** A reply's status and body. */
class HttpReply(val status: Int, val body: ByteArray)

/** A POST; error statuses come back as replies, not exceptions. */
fun interface HttpPost {
    fun post(url: String, headers: Map<String, String>, body: ByteArray): HttpReply
}

/** 30 s connect and read timeouts. */
expect fun httpPost(url: String, headers: Map<String, String>, body: ByteArray): HttpReply

/** Python's `urllib.parse.urlencode(fields)` for a dict of strings, in insertion order. */
fun pyUrlencode(fields: Map<String, String>): String =
    fields.entries.joinToString("&") { (key, value) -> pyQuotePlus(key) + "=" + pyQuotePlus(value) }

/** Python's `urllib.parse.quote_plus`, which `urlencode` applies to every key and value. */
private fun pyQuotePlus(value: String): String {
    val out = StringBuilder()
    for (byte in value.encodeToByteArray()) {
        val b = byte.toInt() and 0xFF
        val c = b.toChar()
        when {
            c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c in "_.-~" -> out.append(c)
            c == ' ' -> out.append('+')
            else -> out.append('%').append(HEX[b shr 4]).append(HEX[b and 0x0F])
        }
    }
    return out.toString()
}

private const val HEX = "0123456789ABCDEF"
