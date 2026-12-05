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
 * [OPENAI_CHAT] is relayed untouched. [ANTHROPIC_MESSAGES] is translated: the
 * engine converts an OpenAI body into Messages on the way out and converts the
 * answer back, so the channel is reachable from both `/v1` and `/anthropic`.
 */
public enum class FreeWireProtocol {
    /** `POST {base}/chat/completions` with an OpenAI-shaped body. */
    OPENAI_CHAT,

    /** Anthropic Messages (`content` blocks, `system`, `max_tokens`). */
    ANTHROPIC_MESSAGES,

    /** A vendor-specific agent endpoint that takes a custom request shape. */
    VENDOR_SPECIFIC,
}

/**
 * A vendor client identity a channel requires in the request body.
 *
 * This is separate from [FreeWireProtocol] on purpose. Protocol translation is
 * legitimate shape conversion; an identity block exists to satisfy the vendor's
 * own client check, and tripping that check has account consequences. Keeping it
 * a named, opt-in value makes the choice visible instead of smuggling it into
 * every channel.
 */
public enum class FreeIdentity {
    /** No identity block; the caller's system prompt is sent as-is. */
    NONE,

    /** ZCode's official identity block, without which inference returns code 3012. */
    ZCODE,
}

/**
 * How a channel authenticates beyond the plain bearer header.
 *
 * Some vendors send the same token under several header names and add device
 * identity headers; others accept a single `Authorization`. Naming the shape
 * keeps that knowledge on the channel rather than in a vendor branch inside the
 * engine.
 */
public enum class FreeHeaderStyle {
    /** `Authorization: <prefix> <token>`, plus the channel's static headers. */
    STANDARD,

    /** TRAE: the token under three names, plus `X-Uid` and device identity. */
    TRAE,
}

/**
 * How a channel publishes its model catalog.
 *
 * Every upstream invents its own listing shape, and guessing a generic rule
 * silently produces an empty or wrong list. Naming the shape per channel keeps
 * the parser honest: a channel cannot advertise a style the gateway cannot read.
 */
public enum class FreeModelsStyle {
    /** `{"data":[{"id":...}]}` — the conventional OpenAI listing. */
    OPENAI_DATA,

    /** `{"free":[...]}` — Cline's allowance array. */
    CLINE_FREE,

    /** `{"data":{"categories":[{"type":"chat","models":[...]}]}}` — Raccoon. */
    RACCOON_CATEGORIES,

    /** `{"data":{"builtinModels":{...}}}` — ZCode's client configs. */
    ZCODE_CONFIGS,

    /** `{"models":{"<long-name>":{...}}}` — MiniMax Code. */
    MINIMAX_MODELS,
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
    /** How [modelsUrl]'s response should be read. */
    public val modelsStyle: FreeModelsStyle = FreeModelsStyle.OPENAI_DATA,
    /**
     * Header the gateway must send the raw stored credential in, when the
     * upstream does not take a plain `Bearer` token.
     *
     * The value carries the token verbatim: some vendors mint a JWT and expect
     * `Authorization: Bearer <jwt>` (the default), while others expect their own
     * scheme. `null` means the ordinary `[authPrefix] <token>` form.
     */
    public val credentialHeader: String? = null,
    /**
     * Extra credential fields this channel needs beyond the access token.
     *
     * ZCode, for example, rejects requests without a stable `X-Device-Mid`, so
     * the device id has to travel inside the stored credential rather than in
     * the compiled channel definition (it is per-install, not per-vendor).
     */
    public val requiresDeviceId: Boolean = false,
    /**
     * Whether the model listing is available without a login.
     *
     * ZCode publishes its catalog on an unauthenticated endpoint, so hiding the
     * channel's models until the user signs in would make a working channel look
     * empty. Inference still needs the credential.
     */
    public val publicModels: Boolean = false,
    /** A vendor client identity the upstream requires in the body, if any. */
    public val identity: FreeIdentity = FreeIdentity.NONE,
    /** The vendor routing channel, for [FreeWireProtocol.VENDOR_SPECIFIC]. */
    public val vendorFunction: String = "",
    /** How auth and identity headers are shaped. */
    public val headerStyle: FreeHeaderStyle = FreeHeaderStyle.STANDARD,
    /**
     * A fixed catalog, for a channel whose listing needs an endpoint the gateway
     * does not call.
     *
     * TRAE's catalog lives behind a batch RPC that returns one catalog per agent
     * channel; until that is implemented, the known callable models are compiled
     * in rather than leaving the channel with no models at all.
     */
    public val fixedModels: List<String> = emptyList(),
) {
    /**
     * Whether the gateway can carry this channel's traffic.
     *
     * All three wire shapes are routable: Messages and vendor formats are
     * translated by the engine, so they do not need separate code paths.
     */
    public val routable: Boolean
        get() = protocol == FreeWireProtocol.OPENAI_CHAT ||
            protocol == FreeWireProtocol.ANTHROPIC_MESSAGES ||
            protocol == FreeWireProtocol.VENDOR_SPECIFIC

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
 * @param deviceId a stable per-install identifier some channels must send
 *   (`X-Device-Mid`); generated once at login and then reused, because changing
 *   it makes the vendor see the account as a different machine.
 */
public data class FreeCredential(
    public val accessToken: String,
    public val refreshToken: String? = null,
    public val tokenType: String = "Bearer",
    public val expiresAtMillis: Long = 0L,
    public val accountLabel: String? = null,
    public val deviceId: String? = null,
    /**
     * Channel-specific fields that must travel with the credential.
     *
     * TRAE, for example, needs a `uid` and two distinct machine identifiers
     * (`machine_id` and `device_id`), all minted at login and required on every
     * request. A typed field per vendor would keep growing, so they live here.
     */
    public val extra: Map<String, String> = emptyMap(),
) {
    /** `true` when [expiresAtMillis] says the token is past its lifetime. */
    public fun isExpired(nowMillis: Long = System.currentTimeMillis()): Boolean =
        expiresAtMillis > 0 && nowMillis >= expiresAtMillis
}
