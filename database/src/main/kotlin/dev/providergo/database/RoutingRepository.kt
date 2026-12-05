package dev.providergo.database

import dev.providergo.core.domain.ModelMapping
import dev.providergo.core.domain.RouteEntry

/** Persistence for model mappings and the provider failover chain. */
public class RoutingRepository internal constructor(
    private val store: ProviderGoStore,
) {
    public fun mappings(): List<ModelMapping> = store.providerQueries.selectMappings().executeAsList().map {
        ModelMapping(
            sourceModel = it.source_model,
            targetModel = it.target_model,
            enabled = it.enabled != 0L,
        )
    }

    public fun upsertMapping(mapping: ModelMapping) {
        require(mapping.sourceModel.isNotBlank()) { "Source model must not be blank" }
        require(mapping.targetModel.isNotBlank()) { "Target model must not be blank" }
        store.providerQueries.upsertMapping(
            source_model = mapping.sourceModel.trim(),
            target_model = mapping.targetModel.trim(),
            enabled = if (mapping.enabled) 1L else 0L,
        )
    }

    public fun deleteMapping(sourceModel: String) {
        store.providerQueries.deleteMapping(sourceModel)
    }

    /** All route entries in failover order. */
    public fun routes(): List<RouteEntry> = store.providerQueries.selectRouteEntries().executeAsList().map {
        RouteEntry(
            providerId = it.provider_id,
            position = it.position.toInt(),
            enabled = it.enabled != 0L,
        )
    }

    /** Route entries whose provider exists and is enabled, in order. */
    public fun enabledRoutes(): List<RouteEntry> {
        val enabledProviders = store.providers.all().filter { it.enabled }.map { it.id }.toSet()
        return routes().filter { it.enabled && it.providerId in enabledProviders }.sortedBy { it.position }
    }

    /**
     * Adds [providerId] to the end of the failover chain if absent.
     * Returns the resulting ordered provider ids.
     */
    public fun ensureRoute(providerId: String): List<String> {
        val existing = routes()
        if (existing.none { it.providerId == providerId }) {
            val nextPosition = (existing.maxOfOrNull { it.position } ?: -1) + 1
            store.providerQueries.upsertRouteEntry(providerId, nextPosition.toLong(), 1L)
        }
        return routes().sortedBy { it.position }.map { it.providerId }
    }

    /** Replaces the whole chain with [orderedProviderIds]. */
    public fun replaceOrder(orderedProviderIds: List<String>) {
        store.transaction {
            store.providerQueries.selectRouteEntries().executeAsList().forEach {
                store.providerQueries.deleteRouteEntry(it.provider_id)
            }
            orderedProviderIds.distinct().forEachIndexed { index, id ->
                store.providerQueries.upsertRouteEntry(id, index.toLong(), 1L)
            }
        }
    }

    public fun setRouteEnabled(providerId: String, enabled: Boolean) {
        val position = routes().firstOrNull { it.providerId == providerId }?.position ?: return
        store.providerQueries.upsertRouteEntry(providerId, position.toLong(), if (enabled) 1L else 0L)
    }

    public fun removeRoute(providerId: String) {
        store.providerQueries.deleteRouteEntry(providerId)
    }
}
