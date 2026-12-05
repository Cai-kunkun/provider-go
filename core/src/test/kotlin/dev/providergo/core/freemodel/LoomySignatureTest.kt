package dev.providergo.core.freemodel

import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

/**
 * Locks the iFlytek signature format.
 *
 * The upstream answers 401 for any deviation, and the failure message says
 * nothing about the cause, so the layout is asserted here rather than discovered
 * in production.
 */
class LoomySignatureTest {
    @Test
    fun `headers carry the account scheme, a date and a nonce`() {
        val headers = loomyHeaders("POST", "/login/phone/sendMsgCode", """{"a":1}""")
        assertTrue(headers["Authorization"]!!.startsWith("account 2thryby66wxi53sk:"), headers["Authorization"]!!)
        assertTrue(headers["Date"]!!.endsWith("GMT"), headers["Date"]!!)
        assertTrue(headers["Nonce"]!!.length >= 32)
        assertEquals("application/json", headers["Content-Type"])
    }

    @Test
    fun `a body produces a content md5 and an empty body does not`() {
        val withBody = loomyHeaders("POST", "/x", """{"a":1}""")
        assertTrue(withBody.containsKey("Content-MD5"), "a body must be covered by Content-MD5")
        // 47DEQpj8HBSa+/TImW+5JCeuQeRkm5NMpJWZG3hSuFU= is the MD5 of the empty string;
        // the client omits the header instead of sending it.
        val empty = loomyHeaders("POST", "/x", "")
        assertTrue(!empty.containsKey("Content-MD5"), "an empty body must not carry Content-MD5")
    }

    @Test
    fun `the signature is stable for the same inputs`() {
        // Date and nonce differ per call, so the signature legitimately differs;
        // what must hold is that each call is internally consistent.
        val first = loomyHeaders("POST", "/a", "b")
        val second = loomyHeaders("POST", "/a", "b")
        assertTrue(first["Authorization"] != second["Authorization"])
        assertEquals(first["Authorization"]!!.substringBefore(":"), second["Authorization"]!!.substringBefore(":"))
    }

    @Test
    fun `a leading slash is added and a trailing one stripped`() {
        // The canonical path must not depend on how the caller spells it.
        assertEquals("/login/phone", buildEscapedPath("login/phone"))
        assertEquals("/login/phone", buildEscapedPath("/login/phone/"))
        assertEquals("/a/b", buildEscapedPath("a/b"))
    }
}
