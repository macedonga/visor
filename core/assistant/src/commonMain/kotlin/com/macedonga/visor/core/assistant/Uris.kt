package com.macedonga.visor.core.assistant

// Addresses as Android's Uri reads and writes them, so a sign-in's page and its answer are what they were.

/** The first value of [name] in [url]'s query, decoded; null when it has none. */
expect fun queryParameter(url: String, name: String): String?

/** [url]'s query as written, escapes and all; null when it has none. */
internal expect fun encodedQuery(url: String): String?

/** %-escapes decoded as UTF-8, and nothing else. */
internal expect fun uriDecode(text: String): String

/** Every character but letters, digits and _-!.~'()* %-escaped as UTF-8. */
internal expect fun uriEncode(text: String): String
