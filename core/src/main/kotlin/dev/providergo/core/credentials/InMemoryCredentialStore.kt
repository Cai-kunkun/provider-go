package dev.providergo.core.credentials

/**
 * In-memory credential store for tests.
 *
 * Never use this in production: it keeps secrets in the heap only, with no OS
 * protection. It is intentionally not wired into [CredentialStoreFactory].
 */
public class InMemoryCredentialStore(
    private val data: MutableMap<String, String> = mutableMapOf(),
) : CredentialStore {
    override val backendName: String = "in-memory"
    override val isSecure: Boolean = false

    override fun put(service: String, account: String, secret: String) {
        data["$service:$account"] = secret
    }

    override fun get(service: String, account: String): String? = data["$service:$account"]

    override fun delete(service: String, account: String) {
        data.remove("$service:$account")
    }

    override fun listAccounts(service: String): List<String> =
        data.keys.filter { it.startsWith("$service:") }.map { it.substringAfter(':') }
}
