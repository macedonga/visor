package com.macedonga.visor.login

import com.macedonga.visor.core.identity.token.AuthorizeRequest

/** One WebView, owned by the UI thread. Late callbacks cannot restart a closed attempt. */
internal class WebAttempt(val request: AuthorizeRequest) {
    enum class Stage { CLEARING, LOADING, VISIBLE, CLOSED }
    var stage = Stage.CLEARING
        private set

    fun cleared(pending: AuthorizeRequest?): String? {
        if (stage != Stage.CLEARING || pending !== request) return null
        stage = Stage.LOADING
        return request.url
    }

    fun committed(): Boolean {
        if (stage != Stage.LOADING) return false
        stage = Stage.VISIBLE
        return true
    }

    fun expire(): Stage? {
        val previous = stage
        if (previous != Stage.CLEARING && previous != Stage.LOADING) return null
        close()
        return previous
    }

    fun close(): Boolean {
        if (stage == Stage.CLOSED) return false
        stage = Stage.CLOSED
        return true
    }
}
