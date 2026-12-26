package com.macedonga.visor.login

import com.macedonga.visor.core.identity.token.META_REDIRECT_URI
import com.macedonga.visor.core.identity.token.TokenCache
import com.macedonga.visor.core.identity.token.WebLoginSource
import com.macedonga.visor.login.WebResult.Failure.*
import org.junit.Assert.*
import org.junit.Test

class WebReturnTest {
    private val source = WebLoginSource(object : TokenCache {
        override fun read(): String? = null
        override fun write(frla: String) = error("No token storage in a redirect test")
        override fun clear() = Unit
    })
    private val request = source.begin()
    private val check = WebReturn(request)
    private val state = request.url.substringAfter("state=").substringBefore('&')
    private val target = "$META_REDIRECT_URI?state=$state&code=sample%2Btest"

    @Test fun followsMetaPages() {
        assertNull(check.check(request.url))
        assertNull(check.check("https://auth.meta.com/login?params={a|b}"))
        assertNull(check.check("https://www.meta.com/"))
    }

    @Test fun bindsCodeToRequest() {
        val result = check.check(target) as WebResult.Authorized
        assertEquals("sample+test", result.code)
        assertFalse(result.toString().contains(result.code))
        assertEquals(STATE_MISMATCH, WebReturn(source.begin()).check(target))
        assertEquals(STATE_MISMATCH, check.check("$target&state=$state"))
        assertEquals(STATE_MISMATCH, check.check("$META_REDIRECT_URI?code=sample"))
    }

    @Test fun refusesIncompleteOrAmbiguousResponses() {
        assertEquals(REFUSED, check.check("$target&error=access_denied"))
        assertEquals(INVALID_RETURN, check.check("$target&code=second"))
        assertEquals(INVALID_RETURN, check.check("$META_REDIRECT_URI?state=$state&code="))
        assertEquals(INVALID_RETURN, check.check("$target#fragment"))
        assertEquals(INVALID_RETURN, check.check("$target%"))
        assertEquals(INVALID_RETURN, check.check(target.replace("metaai?", "meta%61i?")))
        assertNull(check.check(target.replace("metaai?", "metaai-other?")))
    }

    @Test fun restrictsNavigation() {
        for (origin in listOf("http://accounts.meta.com", "https://accounts.meta.com.invalid",
            "https://accounts.meta.com@invalid.com", "https://accounts.meta.com:8443", "file:///data", "intent://x", "invalid")) {
            assertEquals(BLOCKED, check.check(origin))
        }
    }
}
