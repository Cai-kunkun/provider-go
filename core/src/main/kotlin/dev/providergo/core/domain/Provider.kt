package dev.providergo.core.domain

import java.net.URI

/**
 * A configured upstream AI API provider (OpenAI-compatible endpoint).
 */
public data class Provider(
    public val id: String,
    public val name: String,
    public val baseUrl: String,
    public val defaultModel: String? = null,
    public val headers: Map<String, String> = emptyMap(),
    public val authHeader: String = DEFAULT_AUTH_HEADER,
    public val authPrefix: String = DEFAULT_AUTH_PREFIX,
    public val enabled: Boolean = true,
    public val createdAt: Long = 0L,
    public val updatedAt: Long = 0L,
) {
    /** Full URL used for chat completions against this provider. */
    public val chatCompletionsUrl: String
        get() = baseUrl.trimEnd('/') + CHAT_COMPLETIONS_PATH

    /**
     * Returns human-readable validation problems; empty when the provider is valid.
     */
    public fun validate(): List<String> = buildList {
        if (name.isBlank()) add("Name must not be blank")
        if (baseUrl.isBlank()) {
            add("Base URL must not be blank")
        } else {
            val uri = runCatching { URI(baseUrl) }.getOrNull()
            if (uri == null || uri.host.isNullOrBlank()) {
                add("Base URL must be an absolute http(s) URL")
            } else if (uri.scheme !in setOf("http", "https")) {
                add("Base URL must use http or https")
            }
        }
        if (authHeader.isBlank()) add("Authentication header name must not be blank")
        headers.keys.forEach { key ->
            if (key.equals(DEFAULT_AUTH_HEADER, ignoreCase = true) && authHeader.equals(DEFAULT_AUTH_HEADER, ignoreCase = true)) {
                add("Do not set $DEFAULT_AUTH_HEADER as a custom header; provider-go injects API keys itself")
            }
            if (key.isBlank()) add("Custom header names must not be blank")
        }
        if (authPrefix.isBlank() && authHeader.equals(DEFAULT_AUTH_HEADER, ignoreCase = true)) {
            add("Authentication prefix must not be blank when using the Authorization header")
        }
    }

    public companion object {
        public const val DEFAULT_AUTH_HEADER: String = "Authorization"
        public const val DEFAULT_AUTH_PREFIX: String = "Bearer"
        public const val CHAT_COMPLETIONS_PATH: String = "/chat/completions"
    }
}
