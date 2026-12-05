package dev.providergo.desktop.state

import dev.providergo.core.credentials.CredentialStore
import dev.providergo.core.credentials.CredentialStoreFactory
import dev.providergo.core.domain.ModelMapping
import dev.providergo.core.domain.Provider
import dev.providergo.core.domain.ProviderKey
import dev.providergo.core.domain.RouteEntry
import dev.providergo.core.freemodel.FreeAuth
import dev.providergo.core.freemodel.FreeChannel
import dev.providergo.core.freemodel.FreeChannels
import dev.providergo.core.freemodel.FreeCredential
import dev.providergo.core.freemodel.encodeFreeCredential
import dev.providergo.core.freemodel.parseFreeCredential
import dev.providergo.core.platform.AppPaths
import dev.providergo.core.settings.AppSettings
import dev.providergo.database.DatabaseFactory
import dev.providergo.database.ProviderGoStore
import dev.providergo.gateway.CREDENTIAL_SERVICE
import dev.providergo.gateway.credentialAccount
import dev.providergo.gateway.supervisor.GatewayState
import java.nio.file.Path
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/**
 * Single source of truth for the desktop UI.
 *
 * The UI never touches the database driver directly; all reads and writes go
 * through this class so they stay serialised on the IO dispatcher and the UI can
 * observe plain immutable snapshots.
 */
public class AppState(
    public val paths: AppPaths,
    public val store: ProviderGoStore,
    public val credentials: CredentialStore,
    public val instanceFile: Path,
) : AutoCloseable {
    private val _settings = MutableStateFlow(store.settings.load())
    public val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private val _providers = MutableStateFlow<List<ProviderUi>>(emptyList())
    public val providers: StateFlow<List<ProviderUi>> = _providers.asStateFlow()

    private val _routes = MutableStateFlow<List<RouteEntry>>(emptyList())
    public val routes: StateFlow<List<RouteEntry>> = _routes.asStateFlow()

    private val _mappings = MutableStateFlow<List<ModelMapping>>(emptyList())
    public val mappings: StateFlow<List<ModelMapping>> = _mappings.asStateFlow()

    private val _gateway = MutableStateFlow<GatewayState>(GatewayState.Stopped)
    public val gateway: StateFlow<GatewayState> = _gateway.asStateFlow()

    private val _freeChannels = MutableStateFlow<List<FreeChannelUi>>(emptyList())
    public val freeChannels: StateFlow<List<FreeChannelUi>> = _freeChannels.asStateFlow()

    /**
     * A free channel plus its live enable/sign-in state.
     *
     * @param accountLabel display name of the signed-in account, when known.
     */
    public data class FreeChannelUi(
        val channel: FreeChannel,
        val enabled: Boolean,
        val signedIn: Boolean,
        val accountLabel: String? = null,
    ) {
        /** Whether the gateway will currently route to this channel. */
        val active: Boolean
            get() = enabled && (channel.auth != FreeAuth.DEVICE_CODE || signedIn)

        /**
         * Whether a request would work right now with no further action.
         *
         * Stricter than [active]: a channel whose catalog is public is listed
         * and routable while signed out, but inference still fails, so counting
         * it as "usable" would be a promise the app cannot keep.
         */
        val usableNow: Boolean
            get() = enabled && when (channel.auth) {
                FreeAuth.NONE, FreeAuth.STATIC_TOKEN -> true
                FreeAuth.DEVICE_CODE -> signedIn
            }

        /** Whether the user has to do something before this channel works. */
        val needsLogin: Boolean
            get() = channel.auth == FreeAuth.DEVICE_CODE && !signedIn
    }

    private val _message = MutableStateFlow<UiMessage?>(null)
    public val message: StateFlow<UiMessage?> = _message.asStateFlow()

    /** Provider plus its keys, for list rendering. */
    public data class ProviderUi(
        val provider: Provider,
        val keys: List<ProviderKey>,
        val keyCount: Int,
        val enabledKeyCount: Int,
    )

    public suspend fun refresh() = withContext(Dispatchers.IO) {
        val all = store.providers.all()
        _providers.value = all.map { provider ->
            val keys = store.keys.byProvider(provider.id)
            ProviderUi(provider, keys, keys.size, keys.count { it.enabled })
        }
        _routes.value = store.routing.routes()
        _mappings.value = store.routing.mappings()
        _settings.value = store.settings.load()
        _freeChannels.value = loadFreeChannels()
    }

    /** Builds the free-channel list from compiled channels, stored flags and credentials. */
    private fun loadFreeChannels(): List<FreeChannelUi> {
        val flags = store.freeChannels.flags()
        return FreeChannels.ALL.map { channel ->
            val stored = runCatching {
                credentials.get(CREDENTIAL_SERVICE, FreeChannel.credentialAccount(channel.id))
            }.getOrNull()?.takeIf { it.isNotBlank() }
            val credential = stored?.let { parseFreeCredential(it) }
            FreeChannelUi(
                channel = channel,
                enabled = flags[channel.id] ?: true,
                signedIn = stored != null,
                accountLabel = credential?.accountLabel,
            )
        }
    }

    public fun publishGatewayState(state: GatewayState) {
        _gateway.value = state
    }

    public fun notify(message: UiMessage) {
        _message.value = message
    }

    public fun clearMessage() {
        _message.value = null
    }

    // ---- Provider writes ----

    public suspend fun saveProvider(provider: Provider) = io {
        val now = System.currentTimeMillis()
        val existing = store.providers.byId(provider.id)
        val toSave = provider.copy(
            createdAt = existing?.createdAt ?: now,
            updatedAt = now,
        )
        store.providers.upsert(toSave)
        if (existing == null) {
            store.routing.ensureRoute(provider.id)
        }
        refresh()
    }

    public suspend fun deleteProvider(id: String) = io {
        // Remove secrets first: credential deletion is best-effort and must not leave
        // orphaned secrets if the DB delete fails.
        store.keys.byProvider(id).forEach { key ->
            runCatching { credentials.delete(CREDENTIAL_SERVICE, credentialAccount(id, key.id)) }
        }
        store.providers.delete(id)
        refresh()
    }

    public suspend fun setProviderEnabled(id: String, enabled: Boolean) = io {
        val existing = store.providers.byId(id) ?: return@io
        store.providers.upsert(existing.copy(enabled = enabled))
        refresh()
    }

    // ---- Key writes ----

    /**
     * Adds a key. When [secret] is non-blank it is written to the credential
     * store; only a short hint is persisted in SQLite.
     */
    public suspend fun addKey(providerId: String, label: String, secret: String, preferred: Boolean) = io {
        require(secret.isNotBlank()) { "API key must not be blank" }
        val id = UUID.randomUUID().toString()
        credentials.put(CREDENTIAL_SERVICE, credentialAccount(providerId, id), secret)
        store.keys.upsert(
            ProviderKey(
                id = id,
                providerId = providerId,
                label = label.ifBlank { "Key" },
                hint = hintOf(secret),
                enabled = true,
                preferred = preferred,
                createdAt = System.currentTimeMillis(),
            ),
        )
        refresh()
    }

    /** Updates key metadata and, when [newSecret] is set, replaces the stored secret. */
    public suspend fun updateKey(
        keyId: String,
        label: String,
        enabled: Boolean,
        preferred: Boolean,
        newSecret: String?,
    ) = io {
        val existing = store.keys.byId(keyId) ?: error("Unknown key $keyId")
        if (!newSecret.isNullOrBlank()) {
            credentials.put(CREDENTIAL_SERVICE, credentialAccount(existing.providerId, keyId), newSecret)
        }
        store.keys.upsert(
            existing.copy(
                label = label.ifBlank { existing.label },
                enabled = enabled,
                preferred = preferred,
                hint = if (!newSecret.isNullOrBlank()) hintOf(newSecret) else existing.hint,
                updatedAt = System.currentTimeMillis(),
            ),
        )
        refresh()
    }

    public suspend fun setPreferredKey(providerId: String, keyId: String) = io {
        store.keys.setPreferred(providerId, keyId)
        refresh()
    }

    public suspend fun deleteKey(keyId: String) = io {
        val existing = store.keys.byId(keyId) ?: return@io
        runCatching { credentials.delete(CREDENTIAL_SERVICE, credentialAccount(existing.providerId, keyId)) }
        store.keys.delete(keyId)
        refresh()
    }

    /** Reveals a stored secret. Returns `null` when the backend has no value. */
    public suspend fun revealSecret(key: ProviderKey): String? = withContext(Dispatchers.IO) {
        runCatching { credentials.get(CREDENTIAL_SERVICE, credentialAccount(key.providerId, key.id)) }.getOrNull()
    }

    // ---- Routing writes ----

    public suspend fun reorderRoutes(orderedProviderIds: List<String>) = io {
        store.routing.replaceOrder(orderedProviderIds)
        refresh()
    }

    public suspend fun saveMapping(mapping: ModelMapping) = io {
        store.routing.upsertMapping(mapping)
        refresh()
    }

    public suspend fun deleteMapping(sourceModel: String) = io {
        store.routing.deleteMapping(sourceModel)
        refresh()
    }

    // ---- Free channels ----

    /** Enables or disables a free channel; the gateway re-reads this per request. */
    public suspend fun setFreeChannelEnabled(channelId: String, enabled: Boolean) = io {
        store.freeChannels.setEnabled(channelId, enabled)
        refresh()
    }

    /**
     * Stores a login credential for a free channel.
     *
     * The credential goes to the OS credential store under the channel's
     * `free:` account; nothing secret is written to SQLite.
     */
    public suspend fun saveFreeCredential(channel: FreeChannel, credential: FreeCredential) = io {
        credentials.put(
            CREDENTIAL_SERVICE,
            FreeChannel.credentialAccount(channel.id),
            encodeFreeCredential(credential),
        )
        refresh()
    }

    /** Removes a channel's credential, signing it out. */
    public suspend fun signOutFreeChannel(channel: FreeChannel) = io {
        runCatching {
            credentials.delete(CREDENTIAL_SERVICE, FreeChannel.credentialAccount(channel.id))
        }
        refresh()
    }

    // ---- Settings ----

    public suspend fun saveSettings(settings: AppSettings) = io {
        store.settings.save(settings)
        _settings.value = store.settings.load()
    }

    override fun close() {
        store.close()
    }

    private suspend fun io(block: suspend () -> Unit) {
        withContext(Dispatchers.IO) { block() }
    }

    /** Last four characters of a secret, safe to show in the UI. */
    private fun hintOf(secret: String): String =
        secret.takeLast(4).filter { it.isLetterOrDigit() }.ifBlank { "****" }

    public companion object {
        public fun open(paths: AppPaths = AppPaths.resolve().ensureDirectories()): AppState {
            val store = DatabaseFactory.openDefault(paths)
            val credentials = CredentialStoreFactory.create(paths.dataDir.resolve("secrets"))
            return AppState(
                paths = paths,
                store = store,
                credentials = credentials,
                instanceFile = paths.dataDir.resolve("gateway-instance.json"),
            )
        }
    }
}

/** Transient UI notification (info, warning, error). */
public data class UiMessage(
    val kind: Kind,
    val text: String,
) {
    public enum class Kind { INFO, WARNING, ERROR }
}
