package dev.providergo.database

import dev.providergo.core.settings.AppSettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Seed-colour persistence.
 *
 * The value is stored as an unsigned hex string because an ARGB colour is
 * negative as a signed Int, and a plain `toString()` round trip through SQLite
 * is the kind of thing that silently produces a different colour rather than an
 * error. These tests pin both directions.
 */
class SeedColorPersistenceTest {
    @Test
    fun `a seed survives a save and load`() {
        val store = DatabaseFactory.inMemory()
        val seed = 0xFF2E7D32.toInt()
        store.settings.save(AppSettings(seedColor = seed))
        assertEquals(seed, store.settings.load().seedColor)
    }

    @Test
    fun `no seed stays null`() {
        val store = DatabaseFactory.inMemory()
        store.settings.save(AppSettings())
        assertNull(store.settings.load().seedColor)
    }

    @Test
    fun `a seed with a high bit set is not mangled`() {
        // Every opaque ARGB colour has the top bit set, so this is the normal
        // case, not an edge case — a signed round trip would flip it.
        val store = DatabaseFactory.inMemory()
        listOf(0xFF4956A3.toInt(), 0xFFB3261E.toInt(), 0xFF00695C.toInt(), 0xFFFFFFFF.toInt())
            .forEach { raw ->
                store.settings.save(AppSettings(seedColor = raw))
                assertEquals(raw, store.settings.load().seedColor, "seed $raw")
            }
    }

    @Test
    fun `a seed gains full opacity`() {
        val store = DatabaseFactory.inMemory()
        store.settings.save(AppSettings(seedColor = 0x004956A3))
        // A translucent seed would composite derived surfaces over whatever is
        // behind them, so sanitising forces the alpha byte to FF.
        assertEquals(0xFF4956A3.toInt(), store.settings.load().seedColor)
    }

    @Test
    fun `the seed does not disturb the other settings`() {
        val store = DatabaseFactory.inMemory()
        val original = AppSettings(
            seedColor = 0xFF2E7D32.toInt(),
            gatewayHost = "0.0.0.0",
            gatewayPort = 9999,
            maxProviderAttempts = 7,
        )
        store.settings.save(original)
        val loaded = store.settings.load()
        assertEquals("0.0.0.0", loaded.gatewayHost)
        assertEquals(9999, loaded.gatewayPort)
        assertEquals(7, loaded.maxProviderAttempts)
        assertEquals(original.seedColor, loaded.seedColor)
    }
}
