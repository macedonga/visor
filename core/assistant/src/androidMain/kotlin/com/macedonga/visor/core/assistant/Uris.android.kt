package com.macedonga.visor.core.assistant

import android.net.Uri

actual fun queryParameter(url: String, name: String): String? = Uri.parse(url).getQueryParameter(name)

internal actual fun encodedQuery(url: String): String? = Uri.parse(url).encodedQuery

internal actual fun uriDecode(text: String): String = Uri.decode(text)

internal actual fun uriEncode(text: String): String = Uri.encode(text)
