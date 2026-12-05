package dev.providergo.gateway.proxy

import dev.providergo.core.domain.ModelMapping
import dev.providergo.core.domain.Provider
import dev.providergo.core.settings.AppSettings
import dev.providergo.database.ProviderGoStore

/**
 * Database-backed [SnapshotProvider].
 *
 * Each call reads the current configuration. The reads are cheap (SQLite, small
 * tables) and avoid stale-routing bugs when the user edits settings while the
 * gateway runs.
 */
public class StoreSnapshotProvider(private val store: ProviderGoStore) : SnapshotProvider {
    override fun snapshot(): RoutingSnapshot {
        val providers: List<Provider> = store.providers.all()
        val keys = providers.associate { provider ->
            provider.id to store.keys.byProvider(provider.id)
        }
        val mappings: List<ModelMapping> = store.routing.mappings()
        val enabledProviders = providers.filter { it.enabled }.map { it.id }.toSet()
        val order = store.routing.routes()
            .filter { it.enabled && it.providerId in enabledProviders }
            .sortedBy { it.position }
            .map { it.providerId }
        return RoutingSnapshot(
            providers = providers,
            keysByProvider = keys,
            mappings = mappings,
            orderedProviderIds = order,
            settings = store.settings.load(),
        )
    }
}
