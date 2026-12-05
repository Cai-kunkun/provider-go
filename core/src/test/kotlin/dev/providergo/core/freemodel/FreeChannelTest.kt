package dev.providergo.core.freemodel

import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class FreeChannelTest {
    @Test
    fun `every channel id is unique and provider ids are prefixed`() {
        val ids = FreeChannels.ALL.map { it.id }
        assertEquals(ids.size, ids.toSet().size, "channel ids must be unique")
        FreeChannels.ALL.forEach { channel ->
            assertEquals("free:${channel.id}", channel.providerId)
            assertTrue(channel.routable, "${channel.id} should use OpenAI chat")
        }
    }

    @Test
    fun `base urls are absolute and produce well-formed urls`() {
        FreeChannels.ALL.forEach { channel ->
            assertTrue(channel.baseUrl.startsWith("https://"), "${channel.id} baseUrl")
            assertEquals(channel.baseUrl + channel.chatPath, channel.chatCompletionsUrl, channel.id)
            // modelsPath may be absolute when the listing lives elsewhere.
            val expected = if (channel.modelsPath.startsWith("http")) {
                channel.modelsPath
            } else {
                channel.baseUrl + channel.modelsPath
            }
            assertEquals(expected, channel.modelsUrl, channel.id)
        }
        // The channels whose listing is not the conventional `/models` path.
        assertEquals("https://lobsterai-server.youdao.com/api/models/available", FreeChannels.LOBSTERAI.modelsUrl)
        assertEquals("https://xiaohuanxiong.com/api/web/llm/v2/model_catalog", FreeChannels.RACCOON.modelsUrl)
    }

    @Test
    fun `a keyless channel carries no token and a static one does`() {
        assertEquals(FreeAuth.NONE, FreeChannels.KILO.auth)
        assertEquals(null, FreeChannels.KILO.staticToken)
        assertEquals(FreeAuth.STATIC_TOKEN, FreeChannels.OPENCODE.auth)
        assertEquals("public", FreeChannels.OPENCODE.staticToken)
    }

    @Test
    fun `byId resolves known channels and rejects unknown ones`() {
        assertNotNull(FreeChannels.byId("kilo"))
        assertEquals(null, FreeChannels.byId("does-not-exist"))
    }

    @Test
    fun `credential account is stable for a channel`() {
        assertEquals("free:kilo", FreeChannel.credentialAccount("kilo"))
    }

    @Test
    fun `expiry only reports for a known deadline`() {
        assertFalse(FreeCredential(accessToken = "t").isExpired())
        assertTrue(FreeCredential(accessToken = "t", expiresAtMillis = 1_000).isExpired(nowMillis = 2_000))
        assertFalse(FreeCredential(accessToken = "t", expiresAtMillis = 5_000).isExpired(nowMillis = 2_000))
    }

    @Test
    fun `a channel with no login flow reports a clear error`() = kotlinx.coroutines.runBlocking {
        val client = FreeLoginClient()
        try {
            val error = assertFailsWith<FreeLoginException> {
                client.start(FreeChannels.KILO)
            }
            assertTrue(error.message!!.contains("Kilo"), error.message)
        } finally {
            // The default client is owned by the instance; nothing to close when
            // it was not created here.
        }
    }
}
