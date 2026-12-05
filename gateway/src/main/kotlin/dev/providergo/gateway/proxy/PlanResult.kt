package dev.providergo.gateway.proxy

import dev.providergo.core.domain.ModelMapping
import dev.providergo.core.domain.Provider
import dev.providergo.core.freemodel.FreeAuth
import dev.providergo.core.freemodel.FreeChannel
import dev.providergo.core.freemodel.FreeWireProtocol
import dev.providergo.core.routing.ModelResolver

/**
 * How an attempt authenticates.
 *
 * Modelled as a value rather than a nullable secret so "send no auth header at
 * all" is representable. That distinction is real: Kilo's gateway answers 401
 * to any `Authorization` header whatsoever, so an empty-string secret would
 * still break it.
 */
public sealed interface AttemptAuth {
    /** Send no authentication header. */
    public data object None : AttemptAuth

    /** Send this public token; it belongs to the upstream's own client. */
    public data class Static(val token: String) : AttemptAuth

    /** Resolve the secret from the credential store at [account]. */
    public data class Stored(val account: String) : AttemptAuth
}

/** One provider+key attempt with the model to send upstream. */
public data class Attempt(
    /** The upstream endpoint and its header shape. */
    val endpoint: AttemptEndpoint,
    /** Short identifier for logs, never a secret. */
    val credentialLabel: String,
    /** The model id to send upstream. */
    val upstreamModel: String,
    /** How to authenticate this attempt. */
    val auth: AttemptAuth,
)

/**
 * Where an attempt is sent and what headers it carries.
 *
 * A regular provider and a free channel differ only in these fields, so both
 * reduce to the same shape and [ProxyEngine] needs no knowledge of which is
 * which.
 */
public data class AttemptEndpoint(
    val baseUrl: String,
    val chatPath: String,
    val authHeader: String,
    val authPrefix: String,
    val headers: Map<String, String>,
    /**
     * The wire shape this endpoint speaks.
     *
     * [ProxyEngine] always accepts and returns OpenAI-shaped JSON. When this is
     * [FreeWireProtocol.ANTHROPIC_MESSAGES] the engine converts the body on the
     * way out and the answer on the way back, so a channel that only speaks
     * Messages is still reachable through the same OpenAI front door.
     */
    val protocol: FreeWireProtocol = FreeWireProtocol.OPENAI_CHAT,
    /** A vendor client identity the upstream requires in the request body. */
    val identity: dev.providergo.core.freemodel.FreeIdentity =
        dev.providergo.core.freemodel.FreeIdentity.NONE,
    /**
     * The vendor routing channel for [FreeWireProtocol.VENDOR_SPECIFIC].
     *
     * A vendor endpoint often multiplexes several agents; the model is only
     * callable on a channel that lists it, so the planner carries the choice.
     */
    val vendorFunction: String = "",
    /** How auth and identity headers are shaped beyond the plain bearer form. */
    val headerStyle: dev.providergo.core.freemodel.FreeHeaderStyle =
        dev.providergo.core.freemodel.FreeHeaderStyle.STANDARD,
) {
    /** Full chat-completions URL. */
    val chatCompletionsUrl: String
        get() = baseUrl.trimEnd('/') + chatPath
}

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
     * - `FreeChannel/model` does the same for a free channel.
     * - an unpinned model uses the global mapping if present, else passes through;
     * - no model falls back to each provider's default model;
     * - providers without a usable model are skipped.
     *
     * Free channels are **only** reachable when pinned. Their pools are public
     * and may log prompts, so silently including one in an ordinary failover
     * chain would send a user's data somewhere they did not choose.
     */
    public fun plan(snapshot: RoutingSnapshot, requestedModel: String?): PlanResult {
        val allProviders = snapshot.orderedProviders()
        val requested = requestedModel?.takeIf { it.isNotBlank() }

        // A configured provider wins a name collision with a free channel: the
        // user's own credential and endpoint are the more specific choice.
        val providerPin = requested?.let { pinToProvider(it, snapshot.providers) }
        if (providerPin == null) {
            val freePin = requested?.let { pinToFreeChannel(it, snapshot.freeChannels) }
            if (freePin != null) {
                val (channel, model) = freePin
                val resolved = resolveModel(model, snapshot.mappings, null)
                    ?: return PlanResult.Unroutable("Request has no model")
                val auth = when (channel.auth) {
                    FreeAuth.NONE -> AttemptAuth.None
                    FreeAuth.STATIC_TOKEN -> AttemptAuth.Static(channel.staticToken.orEmpty())
                    FreeAuth.DEVICE_CODE -> AttemptAuth.Stored(
                        dev.providergo.core.freemodel.FreeChannel.credentialAccount(channel.id),
                    )
                }
                return PlanResult.Ok(
                    listOf(
                        Attempt(
                            endpoint = AttemptEndpoint(
                                baseUrl = channel.baseUrl,
                                chatPath = channel.chatPath,
                                authHeader = "Authorization",
                                authPrefix = channel.authPrefix,
                                headers = channel.headers,
                                protocol = channel.protocol,
                                identity = channel.identity,
                                vendorFunction = channel.vendorFunction,
                                headerStyle = channel.headerStyle,
                            ),
                            credentialLabel = "free:${channel.id}",
                            upstreamModel = resolved,
                            auth = auth,
                        ),
                    ),
                )
            }
        }

        if (allProviders.isEmpty()) return PlanResult.Unroutable("No enabled providers are configured")

        // A pinned request is restricted to its provider: failing over to a
        // different upstream would silently answer with the wrong model.
        val providers = providerPin?.let { listOf(it.first) } ?: allProviders
        val model = providerPin?.second ?: requested

        val attempts = buildList {
            for (provider in providers.take(snapshot.settings.maxProviderAttempts)) {
                val resolved = resolveModel(model, snapshot.mappings, provider.defaultModel) ?: continue
                val keys = snapshot.keysFor(provider.id).take(snapshot.maxKeyAttemptsPerProvider)
                keys.forEach { key ->
                    add(
                        Attempt(
                            endpoint = provider.endpoint(),
                            credentialLabel = key.id,
                            upstreamModel = resolved,
                            auth = AttemptAuth.Stored("${provider.id}/${key.id}"),
                        ),
                    )
                }
            }
        }

        if (attempts.isEmpty()) {
            val reason = if (providerPin != null) {
                "Provider '${providerPin.first.name}' has no enabled API key"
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
        val (prefix, rest) = splitPin(requested) ?: return null
        val provider = providers.firstOrNull { it.enabled && it.name.equals(prefix, ignoreCase = true) }
            ?: return null
        return provider to rest
    }

    /**
     * Splits `Channel/model` when the prefix names an enabled free channel.
     *
     * Regular providers win a name collision: [plan] checks them first.
     */
    public fun pinToFreeChannel(requested: String, channels: List<FreeChannel>): Pair<FreeChannel, String>? {
        val (prefix, rest) = splitPin(requested) ?: return null
        val channel = channels.firstOrNull { it.name.equals(prefix, ignoreCase = true) } ?: return null
        return channel to rest
    }

    private fun splitPin(requested: String): Pair<String, String>? {
        val index = requested.indexOf(PROVIDER_SEPARATOR)
        if (index <= 0 || index == requested.lastIndex) return null
        val prefix = requested.substring(0, index).trim()
        val rest = requested.substring(index + 1).trim()
        if (prefix.isEmpty() || rest.isEmpty()) return null
        return prefix to rest
    }

    private fun resolveModel(
        requested: String?,
        mappings: List<ModelMapping>,
        providerDefault: String?,
    ): String? = ModelResolver.resolve(requested, mappings, providerDefault)
}

/** Reduces a [Provider] to the endpoint shape the engine needs. */
private fun Provider.endpoint(): AttemptEndpoint = AttemptEndpoint(
    baseUrl = baseUrl,
    chatPath = Provider.CHAT_COMPLETIONS_PATH,
    authHeader = authHeader,
    authPrefix = authPrefix,
    headers = headers,
)
