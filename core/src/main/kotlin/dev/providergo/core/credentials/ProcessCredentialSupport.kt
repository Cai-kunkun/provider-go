package dev.providergo.core.credentials

import java.util.concurrent.TimeUnit

/** Shared helper for credential backends implemented via a CLI binary. */
internal object ProcessCredentialSupport {
    /**
     * Runs [command], feeding [stdin] (when non-null), returning stdout.
     *
     * @throws CredentialStoreException with a redacted message on failure.
     */
    fun run(
        command: List<String>,
        stdin: String? = null,
        timeoutSeconds: Long = 10,
    ): Result<String> {
        return runCatching {
            val process = ProcessBuilder(command)
                .redirectErrorStream(false)
                .start()
            if (stdin != null) {
                process.outputStream.use { it.write(stdin.toByteArray(Charsets.UTF_8)) }
            } else {
                process.outputStream.close()
            }
            val stdout = process.inputStream.bufferedReader().use { it.readText() }
            val stderr = process.errorStream.bufferedReader().use { it.readText() }
            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                throw CredentialStoreException("credential command timed out")
            }
            if (process.exitValue() != 0) {
                throw CredentialStoreException(
                    "credential command failed (exit ${process.exitValue()}): " +
                        stderr.trim().take(200),
                )
            }
            stdout
        }
    }
}

/** Raised when a credential backend cannot complete an operation. */
public class CredentialStoreException(message: String, cause: Throwable? = null) :
    RuntimeException(message, cause)
