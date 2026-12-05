package dev.providergo.gateway.proxy

import dev.providergo.core.domain.ModelMapping
import dev.providergo.core.domain.Provider
import dev.providergo.core.freemodel.FreeAuth
import dev.providergo.core.freemodel.FreeChannel
import dev.providergo.core.freemodel.FreeChannels
import dev.providergo.database.ProviderGoStore

/**
 * Database-backed [SnapshotProvider].
 *
 * Each call reads the current configuration. The reads are cheap (SQLite, small
 * tables) and avoid stale-routing bugs when the user edits settings while the
 * gateway runs.
 *
 * @param signedIn reports whether a device-code channel has a stored login
 *   credential. Injected so this class does not need the credential store and
 *   tests can supply a plain lambda.
 */
public class StoreSnapshotProvider(
    private val store: ProviderGoStore,
    private val signedIn: (FreeChannel) -> Boolean = { false },
) : SnapshotProvider {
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
            freeChannels = activeFreeChannels(store.freeChannels.flags(), signedIn),
        )
    }

    private companion object {
        /**
         * Channels that are enabled and usable right now.
         *
         * A channel is enabled unless a stored row says otherwise, so a fresh
         * install has the keyless channels working with no setup. A device-code
         * channel is included only once it has a credential — except when its
         * catalog is public, because then its models are worth showing before
         * login. Using such a channel to chat still fails at the engine with a
         * clear "no stored credential" message rather than silently pretending
         * to work.
         */
        fun activeFreeChannels(
            flags: Map<String, Boolean>,
            signedIn: (FreeChannel) -> Boolean,
        ): List<FreeChannel> = FreeChannels.ALL.filter { channel ->
            if (flags[channel.id] == false) return@filter false
            when (channel.auth) {
                FreeAuth.NONE, FreeAuth.STATIC_TOKEN -> true
                FreeAuth.DEVICE_CODE -> signedIn(channel) || channel.publicModels
            }
        }
    }
}
