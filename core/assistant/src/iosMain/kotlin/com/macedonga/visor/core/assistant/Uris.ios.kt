package com.macedonga.visor.core.assistant

// Android's Uri rules, written out: a query is what follows the first ?, up to a #.

actual fun queryParameter(url: String, name: String): String? = encodedQuery(url)?.split('&')?.firstNotNullOfOrNull { pair ->
    if (formDecode(pair.substringBefore('=')) == name) formDecode(pair.substringAfter('=', "")) else null
}

internal actual fun encodedQuery(url: String): String? =
    url.substringBefore('#').takeIf { '?' in it }?.substringAfter('?')

internal actual fun uriDecode(text: String): String {
    if ('%' !in text) return text
    val out = ByteArray(text.length * 3)
    var size = 0
    var i = 0
    while (i < text.length) {
        val c = text[i]
        val escaped = if (c == '%' && i + 2 < text.length) text.substring(i + 1, i + 3).toIntOrNull(16) else null
        if (escaped != null) {
            out[size++] = escaped.toByte()
            i += 3
        } else {
            for (b in c.toString().encodeToByteArray()) out[size++] = b
            i++
        }
    }
    return out.copyOf(size).decodeToString()
}

// As Android decodes a query parameter: a + is a space.
private fun formDecode(text: String): String = uriDecode(text.replace('+', ' '))

internal actual fun uriEncode(text: String): String = buildString {
    for (byte in text.encodeToByteArray()) {
        val b = byte.toInt() and 0xFF
        val c = b.toChar()
        if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in "_-!.~'()*") append(c)
        else append('%').append(HEX[b shr 4]).append(HEX[b and 0x0F])
    }
}

private const val HEX = "0123456789ABCDEF"
