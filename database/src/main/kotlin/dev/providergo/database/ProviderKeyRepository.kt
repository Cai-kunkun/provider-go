package dev.providergo.database

import dev.providergo.core.domain.ProviderKey

/** Persistence for API key *metadata* (never the secret). */
public class ProviderKeyRepository internal constructor(
    private val store: ProviderGoStore,
) {
    private fun toDomain(row: dev.providergo.database.generated.Provider_key): ProviderKey = ProviderKey(
        id = row.id,
        providerId = row.provider_id,
        label = row.label,
        hint = row.hint,
        enabled = row.enabled != 0L,
        preferred = row.preferred != 0L,
        createdAt = row.created_at,
        updatedAt = row.updated_at,
    )

    /** Keys for [providerId], preferred first then creation order. */
    public fun byProvider(providerId: String): List<ProviderKey> =
        store.providerQueries.selectKeysByProvider(providerId).executeAsList().map(::toDomain)

    public fun byId(id: String): ProviderKey? =
        store.providerQueries.selectKeyById(id).executeAsOneOrNull()?.let(::toDomain)

    /**
     * Inserts or updates key metadata. When [ProviderKey.preferred] is true, the
     * other keys of the same provider are unset atomically so at most one key is
     * preferred.
     */
    public fun upsert(key: ProviderKey, now: Long = System.currentTimeMillis()) {
        val problems = key.validate()
        require(problems.isEmpty()) { problems.joinToString("; ") }
        store.transaction {
            if (key.preferred) {
                store.providerQueries.clearPreferredKeys(key.providerId)
            }
            store.providerQueries.upsertKey(
                id = key.id,
                provider_id = key.providerId,
                label = key.label.trim(),
                hint = key.hint,
                enabled = if (key.enabled) 1L else 0L,
                preferred = if (key.preferred) 1L else 0L,
                created_at = if (key.createdAt == 0L) now else key.createdAt,
                updated_at = now,
            )
        }
    }

    /** Marks [keyId] as the sole preferred key for its provider. */
    public fun setPreferred(providerId: String, keyId: String) {
        store.transaction {
            store.providerQueries.clearPreferredKeys(providerId)
            store.providerQueries.setPreferredKey(keyId)
        }
    }

    public fun delete(id: String) {
        store.providerQueries.deleteKey(id)
    }

    /**
     * Enabled keys in selection order: preferred first, then oldest first.
     * Used by the gateway for key failover.
     */
    public fun enabledFor(providerId: String): List<ProviderKey> =
        byProvider(providerId).filter { it.enabled }
}
