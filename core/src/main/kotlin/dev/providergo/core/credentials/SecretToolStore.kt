package dev.providergo.core.credentials

/**
 * Linux Secret Service backend using the `secret-tool` CLI.
 *
 * The secret is written to stdin, so it never appears in the process argument
 * list. Construction does not verify that a Secret Service daemon is running;
 * call [isAvailable] before using it.
 */
public class SecretToolStore : CredentialStore {
    override val backendName: String = "linux-secret-service"
    override val isSecure: Boolean = true

    override fun put(service: String, account: String, secret: String) {
        val result = ProcessCredentialSupport.run(
            command = listOf("secret-tool", "store", "--label", "$service:$account", "service", service, "account", account),
            stdin = secret,
        )
        if (result.isFailure) {
            val cause = result.exceptionOrNull()
            throw cause as? CredentialStoreException
                ?: CredentialStoreException("secret-tool store failed", cause)
        }
    }

    override fun get(service: String, account: String): String? {
        val result = ProcessCredentialSupport.run(
            listOf("secret-tool", "lookup", "service", service, "account", account),
        )
        return result.getOrNull()?.trimEnd('\n', '\r')?.takeIf { it.isNotEmpty() }
    }

    override fun delete(service: String, account: String) {
        ProcessCredentialSupport.run(
            listOf("secret-tool", "clear", "service", service, "account", account),
        )
    }

    /**
     * Probes the Secret Service by writing, reading and deleting a throwaway
     * entry. Returns `false` when no daemon is reachable (common on headless or
     * minimal Wayland sessions).
     */
    public fun isAvailable(): Boolean {
        val service = "provider-go-probe"
        val account = "probe-${ProcessHandle.current().pid()}"
        return try {
            put(service, account, "probe")
            val readBack = get(service, account) == "probe"
            runCatching { delete(service, account) }
            readBack
        } catch (_: CredentialStoreException) {
            false
        }
    }
}
