package dev.providergo.gateway

import dev.providergo.core.settings.AppSettings
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.application.Application
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.response.respond
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.routing
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Management DTO exposing the effective settings and gateway information. */
@Serializable
public data class GatewayInfo(
    public val version: String,
    public val host: String,
    public val port: Int,
    public val pid: Long,
    public val uptimeSeconds: Long,
    public val settings: SettingsDto,
)

@Serializable
public data class SettingsDto(
    public val theme: String,
    public val gatewayHost: String,
    public val gatewayPort: Int,
    public val autoStartGateway: Boolean,
    public val upstreamConnectTimeoutMillis: Long,
    public val upstreamRequestTimeoutMillis: Long,
    public val maxKeyAttemptsPerProvider: Int,
    public val maxProviderAttempts: Int,
) {
    public fun toSettings(): AppSettings = AppSettings(
        upstreamConnectTimeoutMillis = upstreamConnectTimeoutMillis,
        upstreamRequestTimeoutMillis = upstreamRequestTimeoutMillis,
        maxKeyAttemptsPerProvider = maxKeyAttemptsPerProvider,
        maxProviderAttempts = maxProviderAttempts,
    )

    public companion object {
        public fun from(settings: AppSettings): SettingsDto = SettingsDto(
            theme = settings.theme.name,
            gatewayHost = settings.gatewayHost,
            gatewayPort = settings.gatewayPort,
            autoStartGateway = settings.autoStartGateway,
            upstreamConnectTimeoutMillis = settings.upstreamConnectTimeoutMillis,
            upstreamRequestTimeoutMillis = settings.upstreamRequestTimeoutMillis,
            maxKeyAttemptsPerProvider = settings.maxKeyAttemptsPerProvider,
            maxProviderAttempts = settings.maxProviderAttempts,
        )
    }
}

/**
 * Management API server-side surface.
 *
 * Every endpoint requires `Authorization: Bearer <token>` matching the token in
 * the instance file. The token is regenerated on each gateway start, so a
 * long-lived GUI must re-read the instance file after reconnecting.
 */
public class ManagementApi(
    private val token: String,
    private val info: () -> GatewayInfo,
    private val configJson: Json = Json { ignoreUnknownKeys = true; prettyPrint = false },
) {
    /** True when the request carries a valid bearer token. */
    public fun isAuthorized(call: ApplicationCall): Boolean {
        val header = call.request.headers["Authorization"] ?: return false
        val presented = header.removePrefix("Bearer ").trim()
        return constantTimeEquals(presented, token)
    }

    /** Installs the management routes into the current routing scope. */
    public fun Route.installAdminRoutes() {
        get("/_admin/health") {
            if (!isAuthorized(call)) {
                call.respond(HttpStatusCode.Unauthorized)
                return@get
            }
            call.respond(info())
        }
    }

    private fun constantTimeEquals(a: String, b: String): Boolean =
        MessageDigest.isEqual(a.toByteArray(), b.toByteArray())
}
