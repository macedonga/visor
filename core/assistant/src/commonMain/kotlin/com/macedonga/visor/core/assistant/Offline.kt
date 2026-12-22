package com.macedonga.visor.core.assistant

import com.macedonga.visor.core.transport.IOException

/** While on, no request here goes out: the assistant of the phone made of nothing has no one to ask. */
var offline = false

/** Throws where [offline] keeps a request in. */
internal fun checkOnline() {
    if (offline) throw IOException("offline", null)
}
