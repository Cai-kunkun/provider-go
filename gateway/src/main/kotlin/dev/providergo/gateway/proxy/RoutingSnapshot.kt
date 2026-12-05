package dev.providergo.gateway.proxy

import dev.providergo.core.domain.ModelMapping
import dev.providergo.core.domain.Provider
import dev.providergo.core.domain.ProviderKey
import dev.providergo.core.freemodel.FreeChannel
import dev.providergo.core.settings.AppSettings

/**
 * Immutable snapshot of everything the proxy needs to serve one request.
 *
 * Taken per request so configuration changes apply to later requests without
 * locking the gateway.
 *
 * @param freeChannels enabled free channels, in display order. Empty when the
 *   user has disabled all of them or none apply.
 */
public data class RoutingSnapshot(
    public val providers: List<Provider>,
    public val keysByProvider: Map<String, List<ProviderKey>>,
    public val mappings: List<ModelMapping>,
    public val orderedProviderIds: List<String>,
    public val settings: AppSettings,
    public val freeChannels: List<FreeChannel> = emptyList(),
) {
    /** Providers eligible for attempts, in failover order. */
    public fun orderedProviders(): List<Provider> {
        val byId = providers.associateBy { it.id }
        return orderedProviderIds.mapNotNull { byId[it] }.filter { it.enabled }
    }

    /** Enabled keys for [providerId] in selection order. */
    public fun keysFor(providerId: String): List<ProviderKey> =
        keysByProvider[providerId].orEmpty().filter { it.enabled }

    /** Per-provider key budget, read from the current settings. */
    public val maxKeyAttemptsPerProvider: Int
        get() = settings.maxKeyAttemptsPerProvider
}
