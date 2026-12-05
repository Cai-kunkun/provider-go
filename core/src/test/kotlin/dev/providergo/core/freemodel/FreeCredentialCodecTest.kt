package dev.providergo.core.freemodel

import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.jupiter.api.Test

class FreeCredentialCodecTest {
    @Test
    fun `a full credential round trips`() {
        val original = FreeCredential(
            accessToken = "workos:jwt",
            refreshToken = "refresh-1",
            expiresAtMillis = 1_800_000_000_000L,
            accountLabel = "user@example.test",
        )
        val decoded = parseFreeCredential(encodeFreeCredential(original))
        assertEquals(original, decoded)
    }

    @Test
    fun `a bare token is accepted as-is`() {
        // Users can paste a raw token instead of completing a login flow.
        assertEquals(FreeCredential(accessToken = "plain-token"), parseFreeCredential("  plain-token  "))
    }

    @Test
    fun `blank and malformed input yields null`() {
        assertNull(parseFreeCredential(""))
        assertNull(parseFreeCredential("   "))
        assertNull(parseFreeCredential("{}"))
        assertNull(parseFreeCredential("{ not json"))
    }

    @Test
    fun `snake case keys from an older payload still parse`() {
        val decoded = parseFreeCredential(
            """{"access_token":"t","refresh_token":"r","account_label":"x"}""",
        )
        assertEquals("t", decoded?.accessToken)
        assertEquals("r", decoded?.refreshToken)
        assertEquals("x", decoded?.accountLabel)
    }

    @Test
    fun `a credential with no expiry is not reported expired`() {
        val decoded = parseFreeCredential("""{"accessToken":"t"}""")!!
        assertEquals(0L, decoded.expiresAtMillis)
        assertEquals(false, decoded.isExpired())
    }
}
