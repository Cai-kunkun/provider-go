package dev.providergo.core.domain

/**
 * A route rule placing a provider in the failover chain.
 *
 * Lower [position] is tried first. The lowest enabled position is the primary
 * provider; the rest are fallbacks in ascending order.
 */
public data class RouteEntry(
    public val providerId: String,
    public val position: Int,
    public val enabled: Boolean = true,
)

/** Maps an agent-supplied model name to an upstream model name. */
public data class ModelMapping(
    public val sourceModel: String,
    public val targetModel: String,
    public val enabled: Boolean = true,
)
