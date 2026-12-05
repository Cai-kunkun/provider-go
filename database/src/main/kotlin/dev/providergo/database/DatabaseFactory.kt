package dev.providergo.database

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import dev.providergo.core.platform.AppPaths
import dev.providergo.database.generated.ProviderGoDatabase
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties

/**
 * Opens SQLite databases through SQLDelight.
 *
 * The driver is created with [ProviderGoDatabase.Schema], which creates the
 * baseline schema on first launch and applies pending migrations afterwards.
 * Foreign keys are enabled explicitly (SQLite defaults them off) so provider
 * deletion cascades to keys and route entries.
 */
public object DatabaseFactory {
    /** Opens (creating when necessary) the database stored at [databasePath]. */
    public fun open(databasePath: Path): ProviderGoStore {
        val absolute = databasePath.toAbsolutePath()
        absolute.parent?.let(Files::createDirectories)
        return openStore("jdbc:sqlite:$absolute")
    }

    /** Opens the database at the conventional application path. */
    public fun openDefault(paths: AppPaths): ProviderGoStore = open(paths.databaseFile)

    /** Creates an in-memory database, primarily for tests. */
    public fun inMemory(): ProviderGoStore = openStore(JdbcSqliteDriver.IN_MEMORY)

    private fun openStore(url: String): ProviderGoStore {
        val driver = JdbcSqliteDriver(
            url = url,
            properties = Properties().apply {
                // Wait for locks instead of failing immediately under contention.
                put("busy_timeout", "5000")
            },
            schema = ProviderGoDatabase.Schema,
        )
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        driver.execute(null, "PRAGMA journal_mode = WAL", 0)
        return ProviderGoStore(driver, ProviderGoDatabase(driver))
    }
}
