package dev.providergo.core.credentials

/**
 * Secure storage for provider API key secrets.
 *
 * Implementations must never persist secrets in SQLite or plaintext files.
 * [isSecure] reports whether the backing store provides OS-level protection, so
 * the UI can warn the user when it cannot.
 */
public interface CredentialStore {
    /** Short identifier of the backend, e.g. `macos-keychain`. */
    public val backendName: String

    /**
     * `true` when the backend is protected by the OS credential service.
     * `false` means provider-go fell back to an application-encrypted store.
     */
    public val isSecure: Boolean

    /** Stores or replaces the secret for [account]. */
    public fun put(service: String, account: String, secret: String)

    /** Returns the secret for [account], or `null` if absent. */
    public fun get(service: String, account: String): String?

    /** Deletes the secret for [account]; missing entries are not an error. */
    public fun delete(service: String, account: String)

    /**
     * Lists accounts known to this store for [service].
     *
     * Backends that cannot enumerate (e.g. Windows Credential Manager) return an
     * empty list; callers must not rely on enumeration for correctness.
     */
    public fun listAccounts(service: String): List<String> = emptyList()
}
