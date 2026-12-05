package dev.providergo.database

import app.cash.sqldelight.db.SqlDriver

/**
 * Owns the SQLDelight driver and exposes typed repositories.
 *
 * All writes that touch multiple rows run inside a SQLDelight transaction so a
 * failed operation cannot leave half-written state.
 */
public class ProviderGoStore internal constructor(
    public val driver: SqlDriver,
    public val database: dev.providergo.database.generated.ProviderGoDatabase,
) : AutoCloseable {
    public val providers: ProviderRepository = ProviderRepository(this)
    public val keys: ProviderKeyRepository = ProviderKeyRepository(this)
    public val routing: RoutingRepository = RoutingRepository(this)
    public val settings: SettingsRepository = SettingsRepository(this)
    public val freeChannels: FreeChannelRepository = FreeChannelRepository(this)

    /** Runs [block] atomically. */
    public fun <T> transaction(block: () -> T): T =
        database.transactionWithResult(noEnclosing = false) { block() }

    override fun close() {
        driver.close()
    }

    internal val providerQueries get() = database.providerQueries
    internal val appSettingsQueries get() = database.appSettingsQueries
    internal val freeChannelQueries get() = database.freeChannelQueries
}
