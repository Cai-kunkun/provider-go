package dev.providergo.core.freemodel

import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

/** Unit checks for the login-flow helpers the multi-channel flows share. */
class LoginFlowHelpersTest {
    @Test
    fun `a query string is decoded into a map`() {
        val parsed = parseQuery("code=abc123&state=xyz&empty=")
        assertEquals("abc123", parsed["code"])
        assertEquals("xyz", parsed["state"])
        assertEquals("", parsed["empty"])
    }

    @Test
    fun `percent-encoded values survive a round trip`() {
        val raw = "http://127.0.0.1:8080/auth/callback"
        val encoded = urlEncode(raw)
        assertTrue(!encoded.contains("://"), "the scheme must be escaped")
        assertEquals(raw, java.net.URLDecoder.decode(encoded, Charsets.UTF_8))
    }

    @Test
    fun `a query parser ignores a malformed segment instead of throwing`() {
        val parsed = parseQuery("good=1&broken&&also=2")
        assertEquals("1", parsed["good"])
        assertEquals("2", parsed["also"])
    }

    @Test
    fun `a jwt expiry is read from the payload`() {
        // {"exp":1800000000} base64url.
        val payload = java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString("""{"exp":1800000000}""".toByteArray())
        assertEquals(1_800_000_000_000L, jwtExpiryMillis("header.$payload.sig"))
    }

    @Test
    fun `an opaque token reports no expiry`() {
        assertEquals(0L, jwtExpiryMillis("not-a-jwt"))
        assertEquals(0L, jwtExpiryMillis("a.%%%.b"))
    }

    @Test
    fun `every login channel declares the flow it uses`() {
        FreeChannels.ALL
            .filter { it.auth == FreeAuth.DEVICE_CODE }
            .forEach { channel ->
                assertTrue(
                    channel.loginStyle != null,
                    "${channel.id} requires a login but names no flow",
                )
            }
    }

    @Test
    fun `the channel set covers keyless, public-token and login kinds`() {
        val kinds = FreeChannels.ALL.map { it.auth }.toSet()
        assertTrue(FreeAuth.NONE in kinds)
        assertTrue(FreeAuth.STATIC_TOKEN in kinds)
        assertTrue(FreeAuth.DEVICE_CODE in kinds)
        // Seven account channels: Cline, LobsterAI, Loomy, Raccoon, ZCode,
        // MiniMax and TRAE.
        assertEquals(7, FreeChannels.ALL.count { it.auth == FreeAuth.DEVICE_CODE })
    }

    @Test
    fun `login styles are assigned to the matching channels`() {
        assertEquals(LoginStyle.DEVICE_CODE, FreeChannels.CLINE.loginStyle)
        assertEquals(LoginStyle.LOOPBACK_REDIRECT, FreeChannels.LOBSTERAI.loginStyle)
        assertEquals(LoginStyle.SMS_CODE, FreeChannels.LOOMY.loginStyle)
        assertEquals(LoginStyle.QR_CODE, FreeChannels.RACCOON.loginStyle)
        assertEquals(LoginStyle.DEVICE_CODE, FreeChannels.ZCODE.loginStyle)
        assertEquals(LoginStyle.DEVICE_CODE, FreeChannels.MINIMAX.loginStyle)
        assertEquals(LoginStyle.LOOPBACK_REDIRECT, FreeChannels.TRAE.loginStyle)
    }
}
