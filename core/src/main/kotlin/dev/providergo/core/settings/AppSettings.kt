package dev.providergo.core.settings

/** UI theme preference. */
public enum class ThemeMode {
    SYSTEM,
    LIGHT,
    DARK,
}

/**
 * Persistent application settings.
 *
 * @param gatewayHost listen address; loopback by default.
 * @param gatewayPort listen port.
 * @param autoStartGateway start the gateway when the desktop app launches.
 * @param upstreamConnectTimeoutMillis connect timeout for upstream requests.
 * @param upstreamRequestTimeoutMillis overall upstream request timeout.
 * @param maxKeyAttemptsPerProvider key-failover budget per provider.
 * @param maxProviderAttempts provider-failover budget per request.
 */
public data class AppSettings(
    public val theme: ThemeMode = ThemeMode.SYSTEM,
    public val language: Language = Language.SYSTEM,
    public val gatewayHost: String = DEFAULT_HOST,
    public val gatewayPort: Int = DEFAULT_PORT,
    public val autoStartGateway: Boolean = true,
    public val upstreamConnectTimeoutMillis: Long = 10_000,
    public val upstreamRequestTimeoutMillis: Long = 120_000,
    public val maxKeyAttemptsPerProvider: Int = 3,
    public val maxProviderAttempts: Int = 3,
    /**
     * Seed colour the whole UI is derived from, as `0xAARRGGBB`.
     *
     * `null` keeps the built-in indigo. Any other value runs through the
     * Material tonal-palette rules, so the chrome, containers and accents all
     * follow one colour — Compose Desktop has no system accent to read.
     */
    public val seedColor: Int? = null,
) {
    /** Clamped, validated copy. Invalid values are replaced by safe defaults. */
    public fun sanitized(): AppSettings = copy(
        gatewayHost = gatewayHost.trim().ifBlank { DEFAULT_HOST },
        gatewayPort = gatewayPort.takeIf { it in 1..65535 } ?: DEFAULT_PORT,
        upstreamConnectTimeoutMillis = upstreamConnectTimeoutMillis.coerceIn(1_000, 120_000),
        upstreamRequestTimeoutMillis = upstreamRequestTimeoutMillis.coerceIn(1_000, 900_000),
        maxKeyAttemptsPerProvider = maxKeyAttemptsPerProvider.coerceIn(1, 10),
        maxProviderAttempts = maxProviderAttempts.coerceIn(1, 10),
        // Force full opacity: a translucent seed would make derived surfaces
        // composite over whatever is behind them instead of a real colour.
        seedColor = seedColor?.let { it or (0xFF shl 24) },
    )

    public companion object {
        public const val DEFAULT_HOST: String = "127.0.0.1"
        public const val DEFAULT_PORT: Int = 8787

        /**
         * Builds settings from optional host/port overrides (arguments or
         * environment variables). Invalid values fall back to defaults.
         */
        public fun from(host: String?, port: String?): AppSettings {
            val resolvedHost = host?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_HOST
            val resolvedPort = port?.trim()?.toIntOrNull()?.takeIf { it in 1..65535 } ?: DEFAULT_PORT
            return AppSettings(gatewayHost = resolvedHost, gatewayPort = resolvedPort).sanitized()
        }
    }
}
