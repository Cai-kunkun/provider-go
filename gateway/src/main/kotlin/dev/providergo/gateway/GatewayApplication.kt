package dev.providergo.gateway

import dev.providergo.core.AppInfo
import dev.providergo.core.credentials.CredentialStore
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
        credentials = { providerId, keyId ->
            runCatching {
                deps.credentials.get(deps.credentialService, credentialAccount(providerId, keyId))
            }.getOrNull()
        },
        json = json,
    )
    val responder = ProxyResponder(engine)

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
            handleChatCompletions(call, deps, responder, json, log)
        }

        get("/v1/models") {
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

private suspend fun handleChatCompletions(
    call: io.ktor.server.application.ApplicationCall,
    deps: GatewayDependencies,
    responder: ProxyResponder,
    json: Json,
    log: org.slf4j.Logger,
) {
    val rawBody = call.receiveText()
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
