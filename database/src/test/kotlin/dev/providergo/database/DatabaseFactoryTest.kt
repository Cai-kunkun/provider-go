package dev.providergo.database

import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class DatabaseFactoryTest {
    @Test
    fun `schema version is two`() {
        assertEquals(2L, dev.providergo.database.generated.ProviderGoDatabase.Schema.version)
    }

    @Test
    fun `settings round trip through repository`() = DatabaseFactory.inMemory().use { store ->
        store.appSettingsQueries.upsertSetting("theme", "DARK")
        assertEquals("DARK", store.appSettingsQueries.selectSetting("theme").executeAsOne())
        store.appSettingsQueries.deleteSetting("theme")
        assertEquals(0, store.appSettingsQueries.selectSetting("theme").executeAsList().size)
    }

    @Test
    fun `opens and reopens a file-backed database`() {
        val dir = kotlin.io.path.createTempDirectory("provider-go-db")
        try {
            val file = dir.resolve("provider-go.db")
            DatabaseFactory.open(file).use { store ->
                store.providers.upsert(
                    dev.providergo.core.domain.Provider(
                        id = "p1",
                        name = "Persisted",
                        baseUrl = "https://example.test/v1",
                    ),
                )
            }
            DatabaseFactory.open(file).use { store ->
                assertEquals("Persisted", store.providers.byId("p1")?.name)
            }
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `foreign keys are enforced`() = DatabaseFactory.inMemory().use { store ->
        // Inserting a key for a non-existent provider must fail.
        val error = runCatching {
            store.keys.upsert(
                dev.providergo.core.domain.ProviderKey(
                    id = "orphan",
                    providerId = "missing",
                    label = "x",
                    hint = "y",
                ),
            )
        }.exceptionOrNull()
        assertTrue(error != null, "expected a foreign key violation")
    }
}
