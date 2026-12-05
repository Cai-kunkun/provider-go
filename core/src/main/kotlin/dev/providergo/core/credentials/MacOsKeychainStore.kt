package dev.providergo.core.credentials

/**
 * macOS Keychain backend using the `security` CLI.
 *
 * The secret is passed as a command-line argument, which is visible only to the
 * same user on macOS (other users cannot read another process's arguments), so
 * this matches the platform norm for CLI-based keychain access.
 */
public class MacOsKeychainStore : CredentialStore {
    override val backendName: String = "macos-keychain"
    override val isSecure: Boolean = true

    override fun put(service: String, account: String, secret: String) {
        // -U updates an existing entry in place.
        val result = ProcessCredentialSupport.run(
            listOf(
                "security", "add-generic-password",
                "-U",
                "-s", service,
                "-a", account,
                "-l", "$service:$account",
                "-w", secret,
            ),
        )
        if (result.isFailure) {
            val cause = result.exceptionOrNull()
            throw cause as? CredentialStoreException
                ?: CredentialStoreException("keychain store failed", cause)
        }
    }

    override fun get(service: String, account: String): String? {
        val result = ProcessCredentialSupport.run(
            listOf("security", "find-generic-password", "-s", service, "-a", account, "-w"),
        )
        return result.getOrNull()?.trimEnd('\n', '\r')
    }

    override fun delete(service: String, account: String) {
        ProcessCredentialSupport.run(
            listOf("security", "delete-generic-password", "-s", service, "-a", account),
        )
    }

    override fun listAccounts(service: String): List<String> = emptyList()
}
