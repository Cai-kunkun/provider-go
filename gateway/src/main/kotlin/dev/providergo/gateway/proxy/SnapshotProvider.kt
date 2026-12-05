package dev.providergo.gateway.proxy

import dev.providergo.core.domain.ModelMapping
import dev.providergo.core.domain.Provider
import dev.providergo.core.domain.ProviderKey
import dev.providergo.core.settings.AppSettings

/**
 * Supplies a fresh [RoutingSnapshot] per request.
 *
 * Implemented by the database-backed configuration source; an in-memory
 * implementation is used by tests.
 */
public fun interface SnapshotProvider {
    public fun snapshot(): RoutingSnapshot
}

/** In-memory snapshot provider used by tests and simple setups. */
public class StaticSnapshotProvider(snapshot: RoutingSnapshot) : SnapshotProvider {
    @Volatile
    private var current: RoutingSnapshot = snapshot

    override fun snapshot(): RoutingSnapshot = current

    public fun replace(next: RoutingSnapshot) {
        current = next
    }

    public companion object {
        public fun of(
            providers: List<Provider>,
            keys: Map<String, List<ProviderKey>> = emptyMap(),
            mappings: List<ModelMapping> = emptyList(),
            order: List<String> = providers.map { it.id },
            settings: AppSettings = AppSettings(),
        ): StaticSnapshotProvider = StaticSnapshotProvider(
            RoutingSnapshot(
                providers = providers,
                keysByProvider = keys,
                mappings = mappings,
                orderedProviderIds = order,
                settings = settings,
            ),
        )
    }
}
