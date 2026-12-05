package dev.providergo.database

import dev.providergo.core.domain.ModelMapping
import dev.providergo.core.domain.Provider
import dev.providergo.core.domain.ProviderKey
import dev.providergo.core.settings.ThemeMode
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class ProviderRepositoryTest {
    private fun provider(id: String = "p1", name: String = "Example") = Provider(
        id = id,
        name = name,
        baseUrl = "https://api.example.test/v1",
        defaultModel = "gpt-4o-mini",
        headers = mapOf("X-Custom" to "value"),
    )

    @Test
    fun `creates and reads providers`() = withStore { store ->
        store.providers.upsert(provider())
        val loaded = store.providers.byId("p1")
        assertEquals("Example", loaded?.name)
        assertEquals("https://api.example.test/v1", loaded?.baseUrl)
        assertEquals(mapOf("X-Custom" to "value"), loaded?.headers)
        assertEquals("gpt-4o-mini", loaded?.defaultModel)
    }

    @Test
    fun `update replaces fields`() = withStore { store ->
        store.providers.upsert(provider())
        store.providers.upsert(provider(name = "Renamed").copy(defaultModel = null))
        val loaded = store.providers.byId("p1")
        assertEquals("Renamed", loaded?.name)
        assertNull(loaded?.defaultModel)
        assertEquals(1, store.providers.all().size)
    }

    @Test
    fun `rejects invalid provider`() = withStore { store ->
        val error = runCatching { store.providers.upsert(provider().copy(baseUrl = "not a url")) }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
        assertTrue(store.providers.all().isEmpty())
    }

    @Test
    fun `deleting a provider removes its keys and route`() = withStore { store ->
        store.providers.upsert(provider())
        store.keys.upsert(ProviderKey(id = "k1", providerId = "p1", label = "main", hint = "abcd"))
        store.routing.ensureRoute("p1")

        store.providers.delete("p1")

        assertTrue(store.providers.all().isEmpty())
        assertTrue(store.keys.byProvider("p1").isEmpty())
        assertTrue(store.routing.routes().isEmpty())
    }

    @Test
    fun `keys keep at most one preferred`() = withStore { store ->
        store.providers.upsert(provider())
        store.keys.upsert(ProviderKey(id = "k1", providerId = "p1", label = "one", hint = "1", preferred = true))
        store.keys.upsert(ProviderKey(id = "k2", providerId = "p1", label = "two", hint = "2", preferred = true))

        val keys = store.keys.byProvider("p1")
        assertEquals(listOf("k2"), keys.filter { it.preferred }.map { it.id })
    }

    @Test
    fun `enabled keys exclude disabled and prefer preferred`() = withStore { store ->
        store.providers.upsert(provider())
        store.keys.upsert(ProviderKey(id = "a", providerId = "p1", label = "a", hint = "a"))
        store.keys.upsert(ProviderKey(id = "b", providerId = "p1", label = "b", hint = "b", preferred = true))
        store.keys.upsert(ProviderKey(id = "c", providerId = "p1", label = "c", hint = "c", enabled = false))

        val order = store.keys.enabledFor("p1").map { it.id }
        assertEquals(listOf("b", "a"), order)
    }

    @Test
    fun `masked display never shows full secret hint`() = withStore { store ->
        store.providers.upsert(provider())
        store.keys.upsert(ProviderKey(id = "k1", providerId = "p1", label = "main", hint = "wxyz"))
        assertEquals("••••••wxyz", store.keys.byId("k1")?.masked)
    }

    @Test
    fun `routing order is preserved and reorderable`() = withStore { store ->
        listOf("p1", "p2", "p3").forEach { store.providers.upsert(provider(it, "P$it")) }
        listOf("p1", "p2", "p3").forEach { store.routing.ensureRoute(it) }
        assertEquals(listOf("p1", "p2", "p3"), store.routing.enabledRoutes().map { it.providerId })

        store.routing.replaceOrder(listOf("p3", "p1", "p2"))
        assertEquals(listOf("p3", "p1", "p2"), store.routing.enabledRoutes().map { it.providerId })
    }

    @Test
    fun `disabled providers drop out of the chain`() = withStore { store ->
        listOf("p1", "p2").forEach { store.providers.upsert(provider(it, "P$it")) }
        listOf("p1", "p2").forEach { store.routing.ensureRoute(it) }
        store.providers.upsert(provider("p1", "P1").copy(enabled = false))
        assertEquals(listOf("p2"), store.routing.enabledRoutes().map { it.providerId })
    }

    @Test
    fun `model mappings round trip`() = withStore { store ->
        store.routing.upsertMapping(ModelMapping("fast", "gpt-4o-mini"))
        store.routing.upsertMapping(ModelMapping("smart", "gpt-4o"))
        assertEquals(
            listOf("fast", "smart"),
            store.routing.mappings().filter { it.enabled }.map { it.sourceModel },
        )
        store.routing.deleteMapping("fast")
        assertEquals(listOf("smart"), store.routing.mappings().map { it.sourceModel })
    }

    @Test
    fun `settings persist`() = withStore { store ->
        val settings = store.settings.load()
        assertEquals(ThemeMode.SYSTEM, settings.theme)
        store.settings.save(
            settings.copy(
                theme = ThemeMode.DARK,
                gatewayPort = 9999,
                language = dev.providergo.core.settings.Language.CHINESE_TRADITIONAL,
            ),
        )
        val reloaded = store.settings.load()
        assertEquals(ThemeMode.DARK, reloaded.theme)
        assertEquals(9999, reloaded.gatewayPort)
        assertEquals(dev.providergo.core.settings.Language.CHINESE_TRADITIONAL, reloaded.language)
    }

    private fun withStore(block: (ProviderGoStore) -> Unit) {
        DatabaseFactory.inMemory().use(block)
    }
}
