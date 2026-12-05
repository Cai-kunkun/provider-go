package dev.providergo.gateway

import kotlinx.serialization.Serializable

/** Payload returned by `GET /health`. */
@Serializable
public data class HealthResponse(
    public val status: String,
    public val service: String,
    public val version: String,
    public val uptimeSeconds: Long,
)

/**
 * Stable error payload used for failure responses.
 *
 * Only a machine-readable [error] code and a human-readable [message] are
 * exposed; internal exception details stay in the server log.
 */
@Serializable
public data class ErrorResponse(
    public val error: String,
    public val message: String? = null,
)
