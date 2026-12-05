package dev.providergo.gateway.proxy

import dev.providergo.core.domain.ModelMapping
import dev.providergo.core.domain.Provider
import dev.providergo.core.domain.ProviderKey
import dev.providergo.core.routing.ModelResolver

/** One provider+key attempt with the model to send upstream. */
public data class Attempt(
    val provider: Provider,
    val key: ProviderKey,
    val upstreamModel: String,
)

/** Result of planning a request into attempts. */
public sealed interface PlanResult {
    public data class Ok(val attempts: List<Attempt>) : PlanResult
    public data class Unroutable(val reason: String) : PlanResult
}

/** Pure routing logic: model resolution, provider order and key order. */
public object RoutePlanner {
    /**
     * Builds the ordered attempt list.
     *
     * Model rules (per spec):
     * - explicit request model → global mapping if present, else unchanged;
     * - no request model → each provider's own default model;
     * - providers without a usable model are skipped.
     */
    public fun plan(snapshot: RoutingSnapshot, requestedModel: String?): PlanResult {
        val providers = snapshot.orderedProviders()
        if (providers.isEmpty()) return PlanResult.Unroutable("No enabled providers are configured")

        val requested = requestedModel?.takeIf { it.isNotBlank() }
        val attempts = buildList {
            for (provider in providers.take(snapshot.settings.maxProviderAttempts)) {
                val model = resolveModel(requested, snapshot.mappings, provider.defaultModel) ?: continue
                val keys = snapshot.keysFor(provider.id).take(snapshot.settings.maxKeyAttemptsPerProvider)
                keys.forEach { key -> add(Attempt(provider, key, model)) }
            }
        }

        return if (attempts.isEmpty()) {
            PlanResult.Unroutable("No enabled provider has both an API key and a usable model")
        } else {
            PlanResult.Ok(attempts)
        }
    }

    private fun resolveModel(
        requested: String?,
        mappings: List<ModelMapping>,
        providerDefault: String?,
    ): String? {
        if (requested == null) return providerDefault?.takeIf { it.isNotBlank() }
        val mapped = mappings.firstOrNull { it.enabled && it.sourceModel == requested }?.targetModel
        return (mapped ?: requested).takeIf { it.isNotBlank() }
    }
}
