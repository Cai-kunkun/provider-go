package dev.providergo.gateway.supervisor

import dev.providergo.gateway.InstanceInfo
import dev.providergo.gateway.InstanceStore
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class InstanceStoreTest {
    @Test
    fun `instance info round trips and is readable`() {
        val dir = kotlin.io.path.createTempDirectory("provider-go-instance")
        try {
            val file = dir.resolve("gateway-instance.json")
            val store = InstanceStore(file)
            assertNull(store.read())

            val info = InstanceInfo(
                host = "127.0.0.1",
                port = 8787,
                token = InstanceStore.newToken(),
                pid = 1234,
                version = "0.3.10",
            )
            store.write(info)

            val loaded = assertNotNull(store.read())
            assertEquals("127.0.0.1", loaded.host)
            assertEquals(8787, loaded.port)
            assertEquals(info.token, loaded.token)
            assertEquals("http://127.0.0.1:8787", loaded.baseUrl)
            assertEquals("http://127.0.0.1:8787/_admin", loaded.managementUrl)

            store.delete()
            assertNull(store.read())
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `tokens are unique and sufficiently long`() {
        val tokens = (1..50).map { InstanceStore.newToken() }.toSet()
        assertEquals(50, tokens.size)
        assertTrue(tokens.all { it.length >= 40 })
    }
}
