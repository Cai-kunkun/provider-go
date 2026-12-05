package dev.providergo.database

import dev.providergo.core.settings.AppSettings
import dev.providergo.core.settings.Language
import dev.providergo.core.settings.ThemeMode

/**
 * Key/value settings persistence.
 *
 * Each field is stored under its own key so future fields do not require a
 * migration. Unknown or malformed values fall back to defaults.
 */
public class SettingsRepository internal constructor(
    private val store: ProviderGoStore,
) {
    public fun load(): AppSettings {
        val values = store.appSettingsQueries.selectAllSettings()
            .executeAsList()
            .associate { it.setting_key to it.setting_value }
        val defaults = AppSettings()
        return AppSettings(
            theme = values["theme"]?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() } ?: defaults.theme,
            language = Language.fromTag(values["language"]),
            gatewayHost = values["gatewayHost"] ?: defaults.gatewayHost,
            gatewayPort = values["gatewayPort"]?.toIntOrNull() ?: defaults.gatewayPort,
            autoStartGateway = values["autoStartGateway"]?.toBooleanStrictOrNull() ?: defaults.autoStartGateway,
            upstreamConnectTimeoutMillis = values["upstreamConnectTimeoutMillis"]?.toLongOrNull()
                ?: defaults.upstreamConnectTimeoutMillis,
            upstreamRequestTimeoutMillis = values["upstreamRequestTimeoutMillis"]?.toLongOrNull()
                ?: defaults.upstreamRequestTimeoutMillis,
            maxKeyAttemptsPerProvider = values["maxKeyAttemptsPerProvider"]?.toIntOrNull()
                ?: defaults.maxKeyAttemptsPerProvider,
            maxProviderAttempts = values["maxProviderAttempts"]?.toIntOrNull()
                ?: defaults.maxProviderAttempts,
            // Stored as an unsigned hex string so the ARGB value survives the
            // round trip without sign confusion.
            seedColor = values["seedColor"]?.toLongOrNull(16)?.toInt()
                ?: defaults.seedColor,
        ).sanitized()
    }

    /** Persists [settings] atomically. */
    public fun save(settings: AppSettings) {
        val sanitized = settings.sanitized()
        store.transaction {
            put("theme", sanitized.theme.name)
            put("language", sanitized.language.tag)
            put("gatewayHost", sanitized.gatewayHost)
            put("gatewayPort", sanitized.gatewayPort.toString())
            put("autoStartGateway", sanitized.autoStartGateway.toString())
            put("upstreamConnectTimeoutMillis", sanitized.upstreamConnectTimeoutMillis.toString())
            put("upstreamRequestTimeoutMillis", sanitized.upstreamRequestTimeoutMillis.toString())
            put("maxKeyAttemptsPerProvider", sanitized.maxKeyAttemptsPerProvider.toString())
            put("maxProviderAttempts", sanitized.maxProviderAttempts.toString())
            sanitized.seedColor?.let { put("seedColor", it.toUInt().toString(16)) }
        }
    }

    private fun put(key: String, value: String) {
        store.appSettingsQueries.upsertSetting(key, value)
    }
}
