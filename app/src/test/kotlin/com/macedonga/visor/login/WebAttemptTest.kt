package com.macedonga.visor.login

import com.macedonga.visor.core.identity.token.AuthorizeRequest
import org.junit.Assert.*
import org.junit.Test

class WebAttemptTest {
    private val request = AuthorizeRequest("https://accounts.meta.com/oidc/")

    @Test fun delayedClearCannotStartOldPageAfterRetry() {
        val old = WebAttempt(request)
        assertEquals(WebAttempt.Stage.CLEARING, old.expire())
        val fresh = AuthorizeRequest(request.url)
        val retry = WebAttempt(fresh)
        assertNull(old.cleared(request))
        assertEquals(fresh.url, retry.cleared(fresh))
        assertNull(retry.cleared(fresh))
        assertFalse(old.close())
    }

    @Test fun clearedOnlyLoadsTheCurrentRequest() {
        val attempt = WebAttempt(request)
        assertNull(attempt.cleared(AuthorizeRequest(request.url)))
        assertNull(attempt.cleared(null))
        assertTrue(attempt.close())
        assertNull(attempt.cleared(request))
        assertFalse(attempt.close())
    }

    @Test fun timeoutStopsBeforeTheUserStartsSigningIn() {
        val stalled = WebAttempt(request)
        stalled.cleared(request)
        assertEquals(WebAttempt.Stage.LOADING, stalled.expire())
        assertFalse(stalled.committed())
        val visible = WebAttempt(request)
        visible.cleared(request)
        assertTrue(visible.committed())
        assertNull(visible.expire())
        assertTrue(visible.close())
        assertFalse(visible.close())
    }
}
