package dev.providergo.core.freemodel

/**
 * How a free channel authenticates.
 *
 * The distinction matters to the gateway: a [NONE] channel must be sent without
 * any `Authorization` header at all, while a [STATIC_TOKEN] channel carries a
 * public, non-user token that the upstream publishes in its own client.
 * [DEVICE_CODE] channels need a credential the user obtains once through a
 * browser login flow.
 */
public enum class FreeAuth {
    /** No credential of any kind; the upstream accepts anonymous requests. */
    NONE,

    /** A public token shipped by the upstream's own client, not a user secret. */
    STATIC_TOKEN,

    /** A user credential obtained through a browser login flow. */
    DEVICE_CODE,
}

/**
 * How a login is carried out.
 *
 * Each value names a flow [FreeLoginClient] can actually execute, so a channel
 * cannot advertise a login the app does not implement.
 */
public enum class LoginStyle {
    /** RFC 8628 device authorization: `user_code` + `verification_uri`. */
    DEVICE_CODE,

    /** A server-side flow started by a POST; the browser only visits a URL. */
    POLLING_FLOW,

    /** The vendor page redirects to a loopback server provider-go runs. */
    LOOPBACK_REDIRECT,

    /** The user scans a QR code; provider-go polls for completion. */
    QR_CODE,

    /** The upstream texts a code that the user types back. */
    SMS_CODE,
}

/**
 * The wire protocol an upstream speaks.
 *
 * Only [OPENAI_CHAT] can be routed by the transparent proxy today. The other
 * values are recorded so a channel that has a working login but an
 * incompatible wire shape is labelled honestly instead of appearing usable.
 */
public enum class FreeWireProtocol {
    /** `POST {base}/chat/completions` with an OpenAI-shaped body. */
    OPENAI_CHAT,

    /** Anthropic Messages (`content` blocks, `system`, `max_tokens`). Not routable yet. */
    ANTHROPIC_MESSAGES,

    /** A vendor-specific agent endpoint that takes a custom request shape. */
    VENDOR_SPECIFIC,
}

/**
 * A free-model channel baked into the application.
 *
 * Channels are compiled in rather than stored in SQLite because their endpoints
 * and client identity are code, not user configuration. Only the *enablement*
 * flag and the user credential live in the profile.
 *
 * @param id stable identifier, also used as the provider-id suffix.
 * @param name display name; it is the prefix of every advertised model id.
 * @param baseUrl OpenAI-compatible base, already ending in `/v1` where the
 *   upstream wants it.
 * @param auth how requests are authenticated.
 * @param loginStyle the login flow this channel uses, when [auth] is
 *   [FreeAuth.DEVICE_CODE].
 * @param staticToken the public token for [FreeAuth.STATIC_TOKEN].
 * @param headers client-identity headers the upstream expects. Omitting these
 *   can produce an opaque rejection even when the request is otherwise valid.
 * @param protocol the wire shape [baseUrl] speaks.
 * @param quotaNote short, user-facing caveat about fair-use limits, or `null`.
 */
public data class FreeChannel(
    public val id: String,
    public val name: String,
    public val baseUrl: String,
    public val auth: FreeAuth,
    public val protocol: FreeWireProtocol = FreeWireProtocol.OPENAI_CHAT,
    public val loginStyle: LoginStyle? = null,
    public val staticToken: String? = null,
    public val authPrefix: String = "Bearer",
    public val headers: Map<String, String> = emptyMap(),
    public val modelsPath: String = "/models",
    public val chatPath: String = "/chat/completions",
    public val website: String = "",
    public val quotaNote: String? = null,
) {
    /** Whether the transparent proxy can carry this channel's traffic. */
    public val routable: Boolean
        get() = protocol == FreeWireProtocol.OPENAI_CHAT

    /** Full URL used for chat completions. */
    public val chatCompletionsUrl: String
        get() = baseUrl.trimEnd('/') + chatPath

    /**
     * Full URL used for the model listing.
     *
     * [modelsPath] may be an absolute URL when the listing lives on a different
     * path root than the chat endpoint, which is the case for channels whose
     * chat traffic is routed through a proxy prefix.
     */
    public val modelsUrl: String
        get() = if (modelsPath.startsWith("http")) modelsPath else baseUrl.trimEnd('/') + modelsPath

    /**
     * Provider id the gateway uses for this channel.
     *
     * The `free:`, prefix keeps a channel's synthetic provider from ever
     * colliding with a user-configured provider id (a UUID).
     */
    public val providerId: String
        get() = PROVIDER_ID_PREFIX + id

    public companion object {
        /** Prefix of every synthetic provider id derived from a channel. */
        public const val PROVIDER_ID_PREFIX: String = "free:"

        /** Credential-store account holding a channel's login credential. */
        public fun credentialAccount(channelId: String): String = PROVIDER_ID_PREFIX + channelId
    }
}

/** Where a login sends the user, and what it needs from them. */
public data class LoginPrompt(
    /** URL to open, or the QR page for [LoginStyle.QR_CODE]. */
    public val url: String,
    /** Text the user must type, when the flow asks for one. */
    public val userCode: String? = null,
    /** `true` when [url] is an image to display as a QR code. */
    public val isQrImage: Boolean = false,
)

/** A model advertised by a free channel, with the extra fields upstream sent. */
public data class FreeModel(
    public val id: String,
    public val displayName: String? = null,
    public val extra: Map<String, String> = emptyMap(),
)

/**
 * A channel's live state in the profile: whether it is enabled and whether a
 * usable login credential is present.
 */
public data class FreeChannelState(
    public val channel: FreeChannel,
    public val enabled: Boolean,
    public val signedIn: Boolean,
    public val accountLabel: String? = null,
) {
    /** `true` when the gateway will include this channel in its model list. */
    public val active: Boolean
        get() = enabled && (channel.auth != FreeAuth.DEVICE_CODE || signedIn)
}

/**
 * A login credential for a device-code channel.
 *
 * Serialised as JSON into the OS credential store; the access token never
 * reaches SQLite or a log line.
 *
 * @param expiresAtMillis absolute expiry, or `0` when the upstream did not say.
 */
public data class FreeCredential(
    public val accessToken: String,
    public val refreshToken: String? = null,
    public val tokenType: String = "Bearer",
    public val expiresAtMillis: Long = 0L,
    public val accountLabel: String? = null,
) {
    /** `true` when [expiresAtMillis] says the token is past its lifetime. */
    public fun isExpired(nowMillis: Long = System.currentTimeMillis()): Boolean =
        expiresAtMillis > 0 && nowMillis >= expiresAtMillis
}
