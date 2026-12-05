package dev.providergo.core.routing

import dev.providergo.core.domain.ModelMapping

/**
 * Applies global model mappings and provider default-model fallback.
 *
 * Precedence:
 * 1. explicit mapping for the request model (enabled) → mapped model
 * 2. otherwise the request model unchanged (passthrough)
 * 3. if the request model is absent → the provider's default model
 * 4. if neither exists → `null` (the request cannot be routed)
 */
public object ModelResolver {
    public fun resolve(
        requestedModel: String?,
        mappings: Collection<ModelMapping>,
        providerDefaultModel: String?,
    ): String? {
        val requested = requestedModel?.takeIf { it.isNotBlank() }
        if (requested != null) {
            val mapped = mappings.firstOrNull { it.enabled && it.sourceModel == requested }?.targetModel
            return mapped?.takeIf { it.isNotBlank() } ?: requested
        }
        return providerDefaultModel?.takeIf { it.isNotBlank() }
    }
}
