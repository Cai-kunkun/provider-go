package dev.providergo.database

import dev.providergo.core.domain.Provider
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/** Persistence for [Provider] rows. Headers are stored as JSON. */
public class ProviderRepository internal constructor(
    private val store: ProviderGoStore,
) {
    private val headersSerializer = MapSerializer(String.serializer(), String.serializer())

    private fun parseHeaders(json: String): Map<String, String> =
        runCatching { Json.decodeFromString(headersSerializer, json) }.getOrDefault(emptyMap())

    private fun toDomain(row: dev.providergo.database.generated.Provider): Provider = Provider(
        id = row.id,
        name = row.name,
        baseUrl = row.base_url,
        defaultModel = row.default_model,
        headers = parseHeaders(row.headers_json),
        authHeader = row.auth_header,
        authPrefix = row.auth_prefix,
        enabled = row.enabled != 0L,
        createdAt = row.created_at,
        updatedAt = row.updated_at,
    )

    public fun all(): List<Provider> = store.providerQueries.selectProviders().executeAsList().map(::toDomain)

    public fun byId(id: String): Provider? =
        store.providerQueries.selectProviderById(id).executeAsOneOrNull()?.let(::toDomain)

    /**
     * Creates or updates [provider].
     *
     * @throws IllegalArgumentException when validation fails.
     */
    public fun upsert(provider: Provider, now: Long = System.currentTimeMillis()) {
        val problems = provider.validate()
        require(problems.isEmpty()) { problems.joinToString("; ") }
        val headersJson = Json.encodeToString(headersSerializer, provider.headers)
        store.providerQueries.upsertProvider(
            id = provider.id,
            name = provider.name.trim(),
            base_url = provider.baseUrl.trim(),
            default_model = provider.defaultModel?.trim()?.takeIf { it.isNotEmpty() },
            auth_header = provider.authHeader.trim(),
            auth_prefix = provider.authPrefix,
            headers_json = headersJson,
            enabled = if (provider.enabled) 1L else 0L,
            created_at = if (provider.createdAt == 0L) now else provider.createdAt,
            updated_at = now,
        )
    }

    /** Deletes a provider, its keys (FK cascade) and its route entry. */
    public fun delete(id: String) {
        store.transaction {
            store.providerQueries.deleteRouteEntry(id)
            store.providerQueries.deleteProvider(id)
        }
    }
}
