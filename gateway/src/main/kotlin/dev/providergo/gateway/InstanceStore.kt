package dev.providergo.gateway

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.security.SecureRandom
import java.util.Base64
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Descriptor of a running gateway instance, written to disk so a GUI can
 * reconnect to an already-running gateway.
 *
 * @param host bound address
 * @param port bound port
 * @param token bearer token required by the management API
 * @param pid process id of the gateway
 */
@Serializable
public data class InstanceInfo(
    public val host: String,
    public val port: Int,
    public val token: String,
    public val pid: Long,
    public val version: String,
) {
    /** Base URL of the gateway API (proxy endpoints). */
    public val baseUrl: String get() = "http://$host:$port"

    /** Base URL of the management API. */
    public val managementUrl: String get() = "http://$host:$port/_admin"
}

/**
 * Reads/writes the instance file and generates management tokens.
 *
 * The file is created with owner-only permissions (0600) and removed on a clean
 * shutdown, so a stale file reliably indicates a crashed gateway.
 */
public class InstanceStore(private val file: Path) {
    private val json = Json { prettyPrint = true }

    public fun write(info: InstanceInfo) {
        Files.createDirectories(file.toAbsolutePath().parent)
        val tmp = file.resolveSibling("${file.fileName}.tmp")
        Files.write(tmp, json.encodeToString(InstanceInfo.serializer(), info).toByteArray())
        restrict(tmp)
        Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        restrict(file)
    }

    /** Returns the instance info, or `null` when the file is absent or unreadable. */
    public fun read(): InstanceInfo? {
        if (!Files.exists(file)) return null
        return runCatching {
            json.decodeFromString(InstanceInfo.serializer(), Files.readString(file))
        }.getOrNull()
    }

    public fun delete() {
        runCatching { Files.deleteIfExists(file) }
    }

    public companion object {
        private val random = SecureRandom()

        /** Generates a fresh management token. */
        public fun newToken(): String {
            val bytes = ByteArray(32).also(random::nextBytes)
            return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        }

        private fun restrict(path: Path) {
            runCatching {
                Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"))
            }
        }
    }
}
