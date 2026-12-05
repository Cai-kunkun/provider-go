package dev.providergo.gateway.proxy

import dev.providergo.core.domain.ModelMapping
import dev.providergo.core.domain.Provider
import dev.providergo.core.domain.ProviderKey
import dev.providergo.core.settings.AppSettings

/**
 * Immutable snapshot of everything the proxy needs to serve one request.
 *
 * Taken per request so configuration changes apply to later requests without
 * locking the gateway.
 */
public data class RoutingSnapshot(
    public val providers: List<Provider>,
    public val keysByProvider: Map<String, List<ProviderKey>>,
    public val mappings: List<ModelMapping>,
    public val orderedProviderIds: List<String>,
    public val settings: AppSettings,
) {
    /** Providers eligible for attempts, in failover order. */
    public fun orderedProviders(): List<Provider> {
        val byId = providers.associateBy { it.id }
        return orderedProviderIds.mapNotNull { byId[it] }.filter { it.enabled }
    }

    /** Enabled keys for [providerId] in selection order. */
    public fun keysFor(providerId: String): List<ProviderKey> =
        keysByProvider[providerId].orEmpty().filter { it.enabled }
}
