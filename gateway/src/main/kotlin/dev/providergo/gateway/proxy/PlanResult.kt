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
    /** Separator between the provider name and the model id in a pinned name. */
    public const val PROVIDER_SEPARATOR: String = "/"

    /**
     * Builds the ordered attempt list.
     *
     * Model rules:
     * - `Provider/model` pins the request to that provider, sending `model`
     *   upstream. This is what `/v1/models` advertises for every provider, so a
     *   client that picks a listed id always reaches the right upstream.
     * - an unpinned model uses the global mapping if present, else passes through;
     * - no model falls back to each provider's default model;
     * - providers without a usable model are skipped.
     */
    public fun plan(snapshot: RoutingSnapshot, requestedModel: String?): PlanResult {
        val allProviders = snapshot.orderedProviders()
        if (allProviders.isEmpty()) return PlanResult.Unroutable("No enabled providers are configured")

        val requested = requestedModel?.takeIf { it.isNotBlank() }
        val pinned = requested?.let { pinToProvider(it, snapshot.providers) }

        // A pinned request is restricted to its provider: failing over to a
        // different upstream would silently answer with the wrong model.
        val providers = pinned?.let { listOf(it.first) } ?: allProviders
        val model = pinned?.second ?: requested

        val attempts = buildList {
            for (provider in providers.take(snapshot.settings.maxProviderAttempts)) {
                val resolved = resolveModel(model, snapshot.mappings, provider.defaultModel) ?: continue
                val keys = snapshot.keysFor(provider.id).take(snapshot.settings.maxKeyAttemptsPerProvider)
                keys.forEach { key -> add(Attempt(provider, key, resolved)) }
            }
        }

        if (attempts.isEmpty()) {
            val reason = if (pinned != null) {
                "Provider '${pinned.first.name}' has no enabled API key"
            } else {
                "No enabled provider has both an API key and a usable model"
            }
            return PlanResult.Unroutable(reason)
        }
        return PlanResult.Ok(attempts)
    }

    /**
     * Splits `Provider/model` when the prefix names a known provider.
     *
     * Matching is case-insensitive and ignores surrounding whitespace. Returns
     * `null` for unpinned names, including ordinary model ids that happen to
     * contain a slash (e.g. `meta-llama/Llama-3`), because the prefix must match
     * a configured provider name exactly.
     */
    public fun pinToProvider(requested: String, providers: List<Provider>): Pair<Provider, String>? {
        val index = requested.indexOf(PROVIDER_SEPARATOR)
        if (index <= 0 || index == requested.lastIndex) return null
        val prefix = requested.substring(0, index).trim()
        val rest = requested.substring(index + 1).trim()
        if (prefix.isEmpty() || rest.isEmpty()) return null
        val provider = providers.firstOrNull { it.enabled && it.name.equals(prefix, ignoreCase = true) }
            ?: return null
        return provider to rest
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
