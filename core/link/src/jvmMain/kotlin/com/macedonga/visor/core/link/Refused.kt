package com.macedonga.visor.core.link

import java.io.IOException

/** The phone turned the computer away. */
class LinkRefused(val refusal: Refusal) : IOException(refusal.message) {
    val code: String get() = refusal.code
}

/** The other end did not prove it read the code: not the phone that scanned it. */
class NotThePhone : IOException("The phone that answered is not the one that read the code.")
