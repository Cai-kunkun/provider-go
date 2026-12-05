package dev.providergo.gateway

import dev.providergo.core.AppInfo
import dev.providergo.core.credentials.CredentialStore
import dev.providergo.core.freemodel.parseFreeCredential
import dev.providergo.core.settings.AppSettings
import dev.providergo.database.ProviderGoStore
import dev.providergo.gateway.proxy.ProxyEngine
import dev.providergo.gateway.proxy.ProxyResponder
import dev.providergo.gateway.proxy.RoutePlanner
import dev.providergo.gateway.proxy.SnapshotProvider
import dev.providergo.gateway.proxy.PlanResult
import io.ktor.client.HttpClient
import io.ktor.client.statement.bodyAsText
import io.ktor.client.plugins.timeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.call
import io.ktor.server.application.install
import io.ktor.server.plugins.calllogging.CallLogging
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.receiveText
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.slf4j.LoggerFactory

/**
 * Dependencies injected into the gateway application module.
 *
 * Passing these explicitly keeps the HTTP layer testable: tests supply an
 * in-memory snapshot provider and a fake credential store.
 */
public class GatewayDependencies(
    public val snapshotProvider: SnapshotProvider,
    public val credentials: CredentialStore,
    public val credentialService: String,
    public val instance: InstanceInfo,
    public val settings: () -> AppSettings,
    public val startedAtMillis: Long = System.currentTimeMillis(),
)

/**
 * Installs all gateway plugins and routes.
 *
 * Routes:
 * - `GET /health` — unauthenticated liveness probe (no secrets, no config).
 * - `POST /v1/chat/completions` — the OpenAI-compatible transparent proxy.
 * - `/_admin/...` — bearer-protected management API.
 */
public fun Application.installGateway(deps: GatewayDependencies) {
    val log = LoggerFactory.getLogger("dev.providergo.gateway.GatewayModule")
    val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    val httpClient = HttpClient(CIO) {
        expectSuccess = false
        install(HttpTimeout) {
            connectTimeoutMillis = deps.settings().upstreamConnectTimeoutMillis
            requestTimeoutMillis = null // the server manages per-request timeout
        }
    }

    val engine = ProxyEngine(
        client = httpClient,
        credentials = { account ->
            runCatching {
                deps.credentials.get(deps.credentialService, account)
            }.getOrNull()
        },
        json = json,
    )
    val responder = ProxyResponder(engine)
    val anthropicRoutes = dev.providergo.gateway.anthropic.AnthropicRoutes(engine, json)

    install(ContentNegotiation) { json(json) }
    install(CallLogging) { filter { call -> call.request.local.uri.startsWith("/v1") } }

    install(StatusPages) {
        exception<Throwable> { call, cause ->
            log.error("Unhandled gateway error", cause)
            if (!call.response.isCommitted) {
                call.respond(
                    HttpStatusCode.InternalServerError,
                    mapOf("error" to "internal_error"),
                )
            }
        }
    }

    val management = ManagementApi(
        token = deps.instance.token,
        info = {
            val settings = deps.settings()
            GatewayInfo(
                version = AppInfo.VERSION,
                host = deps.instance.host,
                port = deps.instance.port,
                pid = deps.instance.pid,
                uptimeSeconds = (System.currentTimeMillis() - deps.startedAtMillis) / 1000,
                settings = SettingsDto.from(settings),
            )
        },
    )

    // Proxied requests spend the user's own provider keys and free-channel
    // accounts. On loopback that is fine (the only caller is the user's own
    // machine); bound to a LAN address it is not, so the instance token becomes
    // mandatory to keep an open gateway from being a free proxy for the network.
    val requireProxyAuth = !isLoopbackHost(deps.instance.host)
    if (requireProxyAuth) {
        log.warn(
            "Gateway bound to {}; proxy routes now require the instance bearer token",
            deps.instance.host,
        )
    }

    routing {
        get("/health") {
            call.respond(
                HealthResponse(
                    status = "ok",
                    service = AppInfo.NAME,
                    version = AppInfo.VERSION,
                    uptimeSeconds = (System.currentTimeMillis() - deps.startedAtMillis) / 1000,
                ),
            )
        }

        post("/v1/chat/completions") {
            if (!authorized(call, management, requireProxyAuth)) return@post
            handleChatCompletions(call, deps, responder, json, log)
        }

        get("/v1/models") {
            if (!authorized(call, management, requireProxyAuth)) return@get
            handleListModels(call, deps, httpClient, json, log)
        }

        // The Anthropic Messages front door. Two spellings are accepted because
        // Anthropic SDKs differ in how they join a base URL with `/v1/messages`:
        // a `base_url` ending in `/anthropic` produces `.../anthropic/v1/messages`,
        // while one already ending in `/v1` produces `.../anthropic/messages`.
        post("/anthropic/v1/messages") {
            if (!authorized(call, management, requireProxyAuth)) return@post
            anthropicRoutes.handle(call, deps.snapshotProvider.snapshot())
        }
        post("/anthropic/messages") {
            if (!authorized(call, management, requireProxyAuth)) return@post
            anthropicRoutes.handle(call, deps.snapshotProvider.snapshot())
        }
        // A few SDK versions probe this before the first call.
        get("/anthropic/v1/models") {
            if (!authorized(call, management, requireProxyAuth)) return@get
            handleListModels(call, deps, httpClient, json, log)
        }

        with(management) { installAdminRoutes() }
    }

    // Release the shared client when the application stops.
    monitor.subscribe(io.ktor.server.application.ApplicationStopped) {
        httpClient.close()
        log.info("Gateway HTTP client closed")
    }
}

/**
 * Whether [host] is reachable only from this machine.
 *
 * `0.0.0.0` and `::` bind every interface and are deliberately **not** loopback:
 * they are the cases where the proxy must demand a token.
 */
private fun isLoopbackHost(host: String): Boolean {
    val normalized = host.trim().lowercase()
    return normalized == "localhost" ||
        normalized == "::1" ||
        normalized == "0:0:0:0:0:0:0:1" ||
        normalized.startsWith("127.")
}

/** Answers 401 when the route needs a token and the caller did not present one. */
private suspend fun authorized(
    call: io.ktor.server.application.ApplicationCall,
    management: ManagementApi,
    required: Boolean,
): Boolean {
    if (!required || management.isAuthorized(call)) return true
    call.respond(HttpStatusCode.Unauthorized, mapOf("error" to "unauthorized"))
    return false
}

private suspend fun handleChatCompletions(
    call: io.ktor.server.application.ApplicationCall,
    deps: GatewayDependencies,
    responder: ProxyResponder,
    json: Json,
    log: org.slf4j.Logger,
) {
    val rawBody = call.receiveBodyText() ?: return
    val body = runCatching { json.parseToJsonElement(rawBody).jsonObject }.getOrNull()
    if (body == null) {
        call.respondText(
            """{"error":{"type":"invalid_request_error","message":"Request body must be a JSON object"}}""",
            ContentType.Application.Json,
            HttpStatusCode.BadRequest,
        )
        return
    }

    val requestedModel = (body["model"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull()
    val isStream = (body["stream"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull()?.toBooleanStrictOrNull() ?: false

    val snapshot = deps.snapshotProvider.snapshot()
    when (val plan = RoutePlanner.plan(snapshot, requestedModel)) {
        is PlanResult.Unroutable -> {
            call.respondText(
                """{"error":{"type":"no_provider_available","message":${quote(plan.reason)}}}""",
                ContentType.Application.Json,
                HttpStatusCode.ServiceUnavailable,
            )
        }
        is PlanResult.Ok -> responder.respond(call, body, plan.attempts, isStream)
    }
}

private fun kotlinx.serialization.json.JsonPrimitive.contentOrNull(): String? =
    if (this is kotlinx.serialization.json.JsonNull) null else content

private fun quote(value: String): String =
    "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""

/** Credential-store account identifier for a provider key. */
public fun credentialAccount(providerId: String, keyId: String): String = "$providerId/$keyId"

/** Credential-store service name. */
public const val CREDENTIAL_SERVICE: String = "provider-go"

/**
 * `GET /v1/models`.
 *
 * The authoritative model list lives upstream, so this endpoint asks the first
 * usable provider (same order and key selection as a chat request) and relays
 * its response. Providers commonly implement `GET {base}/models`; the base URL
 * already ends in `/v1`, giving `https://host/v1/models`.
 *
 * If every upstream attempt fails, a list is synthesised from configuration so
 * clients that probe during startup still get a usable answer.
 */
private suspend fun handleListModels(
    call: io.ktor.server.application.ApplicationCall,
    deps: GatewayDependencies,
    httpClient: HttpClient,
    json: Json,
    log: org.slf4j.Logger,
) {
    val snapshot = runCatching { deps.snapshotProvider.snapshot() }.getOrElse { error ->
        log.error("Could not build the model list", error)
        call.respondText(
            """{"error":{"type":"gateway_error","message":"Could not read configuration"}}""",
            ContentType.Application.Json,
            HttpStatusCode.InternalServerError,
        )
        return
    }

    // Aggregate every enabled provider. Each model id is prefixed with the
    // provider name so a client that picks an id is routed back to the same
    // upstream.
    val created = System.currentTimeMillis() / 1000
    val entries = mutableListOf<kotlinx.serialization.json.JsonObject>()

    for (provider in snapshot.orderedProviders()) {
        val secret = snapshot.keysFor(provider.id).firstNotNullOfOrNull { key ->
            runCatching {
                deps.credentials.get(deps.credentialService, credentialAccount(provider.id, key.id))
            }.getOrNull()?.takeIf { it.isNotEmpty() }
        }

        val models = if (secret != null) {
            fetchUpstreamModels(httpClient, provider, secret, json, log)
        } else {
            log.info("No stored key for provider={}; listing its configured model only", provider.id)
            emptyList()
        }.ifEmpty {
            provider.defaultModel?.takeIf { it.isNotBlank() }
                ?.let { listOf(ModelEntry(id = it, extra = emptyMap())) }
                ?: emptyList()
        }

        for (model in models) {
            val pinned = provider.name + RoutePlanner.PROVIDER_SEPARATOR + model.id
            val fields = linkedMapOf<String, kotlinx.serialization.json.JsonElement>(
                "id" to kotlinx.serialization.json.JsonPrimitive(pinned),
                "object" to kotlinx.serialization.json.JsonPrimitive("model"),
            )
            model.extra.forEach { (k, v) -> fields[k] = v }
            if (!fields.containsKey("created")) {
                fields["created"] = kotlinx.serialization.json.JsonPrimitive(created)
            }
            if (!fields.containsKey("owned_by")) {
                fields["owned_by"] = kotlinx.serialization.json.JsonPrimitive(provider.name)
            }
            entries += kotlinx.serialization.json.JsonObject(fields)
        }
    }

    // Free channels are listed under their own prefix. They are only reachable
    // by an explicit pin, which this listing supplies.
    for (channel in snapshot.freeChannels) {
        val models = fetchFreeChannelModels(httpClient, deps, snapshot, channel, json, log)
        for (model in models) {
            val pinned = channel.name + RoutePlanner.PROVIDER_SEPARATOR + model.id
            val fields = linkedMapOf<String, kotlinx.serialization.json.JsonElement>(
                "id" to kotlinx.serialization.json.JsonPrimitive(pinned),
                "object" to kotlinx.serialization.json.JsonPrimitive("model"),
                "created" to kotlinx.serialization.json.JsonPrimitive(created),
                "owned_by" to kotlinx.serialization.json.JsonPrimitive("free:${channel.id}"),
                "provider_go_free" to kotlinx.serialization.json.JsonPrimitive(true),
            )
            model.extra.forEach { (k, v) -> fields[k] = v }
            entries += kotlinx.serialization.json.JsonObject(fields)
        }
    }

    // Mappings are gateway-level aliases that work across providers.
    snapshot.mappings.filter { it.enabled }.forEach { mapping ->
        entries += kotlinx.serialization.json.JsonObject(
            linkedMapOf(
                "id" to kotlinx.serialization.json.JsonPrimitive(mapping.sourceModel),
                "object" to kotlinx.serialization.json.JsonPrimitive("model"),
                "created" to kotlinx.serialization.json.JsonPrimitive(created),
                "owned_by" to kotlinx.serialization.json.JsonPrimitive("provider-go"),
            ),
        )
    }

    val payload = kotlinx.serialization.json.JsonObject(
        linkedMapOf(
            "object" to kotlinx.serialization.json.JsonPrimitive("list"),
            "data" to kotlinx.serialization.json.JsonArray(entries),
        ),
    )
    call.respondText(json.encodeToString(kotlinx.serialization.json.JsonObject.serializer(), payload), ContentType.Application.Json, HttpStatusCode.OK)
}

/** A model id plus any extra fields reported upstream. */
private data class ModelEntry(
    val id: String,
    val extra: Map<String, kotlinx.serialization.json.JsonElement>,
)

/**
 * Lists one free channel's models.
 *
 * The credential is resolved the same way a chat request would resolve it, so a
 * channel that needs a login simply lists nothing until the user signs in.
 * Failures are logged and return an empty list; a single unreachable channel
 * never hides the rest of the listing.
 */
private suspend fun fetchFreeChannelModels(
    httpClient: HttpClient,
    deps: GatewayDependencies,
    snapshot: dev.providergo.gateway.proxy.RoutingSnapshot,
    channel: dev.providergo.core.freemodel.FreeChannel,
    json: Json,
    log: org.slf4j.Logger,
): List<ModelEntry> {
    // A channel whose catalog needs an endpoint the gateway does not call
    // (TRAE's per-agent batch RPC) still has known callable models; listing
    // those beats showing a channel with no models at all.
    if (channel.fixedModels.isNotEmpty()) {
        return channel.fixedModels.map { ModelEntry(id = it, extra = emptyMap()) }
    }
    val authHeaderValue: String? = when (channel.auth) {
        dev.providergo.core.freemodel.FreeAuth.NONE -> null
        dev.providergo.core.freemodel.FreeAuth.STATIC_TOKEN ->
            channel.authPrefix + " " + channel.staticToken.orEmpty()
        dev.providergo.core.freemodel.FreeAuth.DEVICE_CODE -> {
            val stored = runCatching {
                deps.credentials.get(
                    deps.credentialService,
                    dev.providergo.core.freemodel.FreeChannel.credentialAccount(channel.id),
                )
            }.getOrNull()
            val token = stored?.let { parseFreeCredential(it)?.accessToken }
            when {
                !token.isNullOrBlank() -> channel.authPrefix + " " + token
                // A channel whose catalog is public is still listed while signed
                // out; otherwise its models would look missing rather than
                // merely needing a login.
                channel.publicModels -> null
                else -> return emptyList()
            }
        }
    }

    val body = runCatching {
        val response = httpClient.get(channel.modelsUrl) {
            if (authHeaderValue != null) header("Authorization", authHeaderValue)
            channel.headers.forEach { (name, value) -> header(name, value) }
            timeout { requestTimeoutMillis = 15_000 }
        }
        if (response.status.value in 200..299) response.bodyAsText() else null
    }.getOrNull() ?: run {
        log.info("Free channel listing failed for channel={}", channel.id)
        return emptyList()
    }

    return runCatching {
        extractModels(json.parseToJsonElement(body).jsonObject, channel.modelsStyle)
    }.getOrElse {
        log.info("Could not parse the model list from free channel={}", channel.id)
        emptyList()
    }
}

/**
 * Turns a channel's listing into model entries.
 *
 * Each upstream publishes its own shape, so every style is handled explicitly
 * rather than by one guessed generic rule — a guessed rule silently yields an
 * empty or wrong catalog, which looks like a dead channel.
 */
private fun extractModels(
    root: kotlinx.serialization.json.JsonObject,
    style: dev.providergo.core.freemodel.FreeModelsStyle,
): List<ModelEntry> = when (style) {
    dev.providergo.core.freemodel.FreeModelsStyle.OPENAI_DATA -> openAiData(root)
    dev.providergo.core.freemodel.FreeModelsStyle.CLINE_FREE -> clineFree(root)
    dev.providergo.core.freemodel.FreeModelsStyle.RACCOON_CATEGORIES -> raccoonCategories(root)
    dev.providergo.core.freemodel.FreeModelsStyle.ZCODE_CONFIGS -> zcodeConfigs(root)
    dev.providergo.core.freemodel.FreeModelsStyle.MINIMAX_MODELS -> minimaxModels(root)
}

/** `{"data":[{"id":...}]}` — the conventional OpenAI listing. */
private fun openAiData(root: kotlinx.serialization.json.JsonObject): List<ModelEntry> =
    (root["data"] as? kotlinx.serialization.json.JsonArray)?.mapNotNull { element ->
        val obj = element.jsonObject
        val id = obj["id"]?.jsonPrimitive?.contentOrNull() ?: return@mapNotNull null
        ModelEntry(id = id, extra = obj - "id")
    }.orEmpty()

/** `{"free":[...]}` — Cline's allowance, absent from its full `/models` list. */
private fun clineFree(root: kotlinx.serialization.json.JsonObject): List<ModelEntry> =
    (root["free"] as? kotlinx.serialization.json.JsonArray)?.mapNotNull { element ->
        val obj = element.jsonObject
        val id = obj["id"]?.jsonPrimitive?.contentOrNull() ?: return@mapNotNull null
        ModelEntry(id = id, extra = obj - "id")
    }.orEmpty()

/** `{"data":{"categories":[{"type":"chat","models":[...]}]}}` — Raccoon's catalog. */
private fun raccoonCategories(root: kotlinx.serialization.json.JsonObject): List<ModelEntry> {
    val categories = root["data"]
        ?.let { runCatching { it.jsonObject["categories"] }.getOrNull() }
        ?.let { runCatching { it.jsonArray }.getOrNull() }
        ?: return emptyList()
    val chat = categories.firstOrNull { it.jsonObject["type"]?.jsonPrimitive?.contentOrNull() == "chat" }
        ?: return emptyList()
    val models = chat.jsonObject["models"]?.let { runCatching { it.jsonArray }.getOrNull() } ?: return emptyList()
    return models.mapNotNull { element ->
        val obj = element.jsonObject
        val id = obj["id"]?.jsonPrimitive?.contentOrNull() ?: return@mapNotNull null
        if (obj["visible"]?.jsonPrimitive?.contentOrNull() == "false") return@mapNotNull null
        ModelEntry(id = id, extra = obj - "id")
    }
}

/**
 * `{"data":{"builtinModels":{...}}}` — ZCode's client configs.
 *
 * `builtinModels` is an **object keyed by index**, not an array; treating it as
 * an array yields a false "zero models".
 */
private fun zcodeConfigs(root: kotlinx.serialization.json.JsonObject): List<ModelEntry> {
    val builtin = root["data"]
        ?.let { runCatching { it.jsonObject["builtinModels"] }.getOrNull() }
        ?: return emptyList()
    val entries = when (builtin) {
        is kotlinx.serialization.json.JsonArray -> builtin
        is kotlinx.serialization.json.JsonObject -> kotlinx.serialization.json.JsonArray(builtin.values.toList())
        else -> return emptyList()
    }
    return entries.mapNotNull { element ->
        val obj = runCatching { element.jsonObject }.getOrNull() ?: return@mapNotNull null
        val id = obj["modelId"]?.jsonPrimitive?.contentOrNull()
            ?: obj["id"]?.jsonPrimitive?.contentOrNull()
            ?: return@mapNotNull null
        ModelEntry(id = id, extra = obj - "modelId")
    }
}

/**
 * `{"providers":[{"providerId":"minimax","config":{"models":{...}}}]}` — MiniMax Code.
 *
 * The catalog is nested one level deeper than it looks: a `providers` array whose
 * `minimax` entry carries the model map. Reading `root.models` (the obvious
 * guess) yields an empty catalog, which is indistinguishable from a dead channel.
 *
 * The map key is the long model id and the entry's `name` is the short display
 * name, so they are read separately rather than merged. `model_order` fixes the
 * display order when present.
 */
private fun minimaxModels(root: kotlinx.serialization.json.JsonObject): List<ModelEntry> {
    val providers = root["providers"] as? kotlinx.serialization.json.JsonArray ?: return emptyList()
    val minimax = providers.firstOrNull {
        runCatching { it.jsonObject["providerId"]?.jsonPrimitive?.contentOrNull() }.getOrNull() == "minimax"
    }?.jsonObject ?: return emptyList()
    val config = minimax["config"] as? kotlinx.serialization.json.JsonObject ?: return emptyList()
    val models = config["models"] as? kotlinx.serialization.json.JsonObject ?: return emptyList()

    val order = (config["model_order"] as? kotlinx.serialization.json.JsonArray)
        ?.mapNotNull { it.jsonPrimitive.contentOrNull() }
        ?.withIndex()
        ?.associate { (position, id) -> id to position }

    return models.entries.mapNotNull { (key, value) ->
        val obj = runCatching { value.jsonObject }.getOrNull() ?: return@mapNotNull null
        // The key is the long id; `id` inside the entry is rarely present.
        val id = obj["id"]?.jsonPrimitive?.contentOrNull() ?: key
        val display = obj["name"]?.jsonPrimitive?.contentOrNull()
        val extra = buildMap<String, kotlinx.serialization.json.JsonElement> {
            obj.forEach { (k, v) -> if (k != "id") put(k, v) }
            if (display != null) put("display_name", kotlinx.serialization.json.JsonPrimitive(display))
        }
        ModelEntry(id = id, extra = extra)
    }.let { entries ->
        if (order == null) entries else entries.sortedBy {
            order[it.id] ?: Int.MAX_VALUE
        }
    }
}

/**
 * Fetches `GET {base}/models` for one provider.
 *
 * Returns an empty list when the provider is unreachable or the response is not
 * a model list. Failures are logged and never abort the aggregate listing.
 */
private suspend fun fetchUpstreamModels(
    httpClient: HttpClient,
    provider: dev.providergo.core.domain.Provider,
    secret: String,
    json: Json,
    log: org.slf4j.Logger,
): List<ModelEntry> {
    val url = provider.baseUrl.trimEnd('/') + "/models"
    val body = runCatching {
        val response = httpClient.get(url) {
            header(provider.authHeader, authValue(provider.authPrefix, secret))
            provider.headers.forEach { (name, value) -> header(name, value) }
            timeout { requestTimeoutMillis = 15_000 }
        }
        if (response.status.value in 200..299) response.bodyAsText() else null
    }.getOrNull() ?: run {
        log.info("Upstream model listing failed for provider={}", provider.id)
        return emptyList()
    }

    return runCatching {
        val root = json.parseToJsonElement(body).jsonObject
        val data = root["data"]?.jsonArray ?: return@runCatching emptyList()
        data.mapNotNull { element ->
            val obj = element.jsonObject
            val id = obj["id"]?.jsonPrimitive?.content ?: return@mapNotNull null
            ModelEntry(id = id, extra = obj - "id")
        }
    }.getOrElse {
        log.info("Could not parse the model list from provider={}", provider.id)
        emptyList()
    }
}

/** Builds the auth header value the same way the proxy engine does. */
private fun authValue(prefix: String, secret: String): String =
    if (prefix.isBlank()) secret else "$prefix $secret"
