package dev.providergo.core.domain

/**
 * Metadata for an API key belonging to a provider.
 *
 * The secret itself never lives in this object or in SQLite: it is stored in the
 * platform credential store and referenced by [providerId] + [id].
 */
public data class ProviderKey(
    public val id: String,
    public val providerId: String,
    public val label: String,
    /** Last few characters of the secret, safe to display. */
    public val hint: String,
    public val enabled: Boolean = true,
    public val preferred: Boolean = false,
    public val createdAt: Long = 0L,
    public val updatedAt: Long = 0L,
) {
    /** Masked representation for the UI, e.g. `••••••abcd`. */
    public val masked: String
        get() = if (hint.isBlank()) MASK else "••••••$hint"

    /**
     * Returns human-readable validation problems; empty when valid.
     */
    public fun validate(): List<String> = buildList {
        if (label.isBlank()) add("Key label must not be blank")
    }

    public companion object {
        public const val MASK: String = "••••••"
    }
}
