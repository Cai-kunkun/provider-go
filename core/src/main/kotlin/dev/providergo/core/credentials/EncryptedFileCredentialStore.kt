package dev.providergo.core.credentials

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Application-encrypted credential fallback, used only when no OS credential
 * service is available.
 *
 * Secrets are encrypted with AES-256-GCM under a random master key stored in a
 * separate `master.key` file with owner-only permissions (0600 on POSIX). This
 * is **not** OS-level protection: anyone who can read the user's home directory
 * as that user can decrypt the secrets. [isSecure] is therefore `false` and the
 * UI surfaces that state instead of hiding it.
 *
 * The file format is line-based `account<TAB>base64(iv||ciphertext)`; the whole
 * file is rewritten atomically on every mutation.
 */
public class EncryptedFileCredentialStore(
    private val directory: Path,
) : CredentialStore {
    override val backendName: String = "encrypted-file"
    override val isSecure: Boolean = false

    private val keyFile: Path = directory.resolve("master.key")
    private val random = SecureRandom()

    @Synchronized
    override fun put(service: String, account: String, secret: String) {
        val entries = readAll(service).toMutableMap()
        entries[account] = encrypt(secret)
        writeAll(service, entries)
    }

    @Synchronized
    override fun get(service: String, account: String): String? {
        val encoded = readAll(service)[account] ?: return null
        return decrypt(encoded)
    }

    @Synchronized
    override fun delete(service: String, account: String) {
        val entries = readAll(service).toMutableMap()
        if (entries.remove(account) != null) {
            writeAll(service, entries)
        }
    }

    @Synchronized
    override fun listAccounts(service: String): List<String> = readAll(service).keys.sorted()

    private fun serviceFile(service: String): Path =
        directory.resolve("secrets-${sanitize(service)}.enc")

    private fun readAll(service: String): Map<String, String> {
        val file = serviceFile(service)
        if (!Files.exists(file)) return emptyMap()
        return Files.readAllLines(file).filter { it.isNotBlank() }.associate { line ->
            val tab = line.indexOf('\t')
            require(tab > 0) { "Corrupt credential file: ${file.fileName}" }
            line.substring(0, tab) to line.substring(tab + 1)
        }
    }

    private fun writeAll(service: String, entries: Map<String, String>) {
        Files.createDirectories(directory)
        restrictDirectoryPermissions(directory)
        val file = serviceFile(service)
        val tmp = directory.resolve("${file.fileName}.tmp")
        val content = entries.entries.joinToString("\n") { "${it.key}\t${it.value}" }
        Files.write(tmp, content.toByteArray(Charsets.UTF_8))
        restrictPermissions(tmp)
        Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
    }

    private fun encrypt(plaintext: String): String {
        val iv = ByteArray(IV_BYTES).also(random::nextBytes)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, masterKey(), GCMParameterSpec(TAG_BITS, iv))
        val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        return Base64.getEncoder().encodeToString(iv + ciphertext)
    }

    private fun decrypt(encoded: String): String {
        val raw = Base64.getDecoder().decode(encoded)
        require(raw.size > IV_BYTES) { "Corrupt credential entry" }
        val iv = raw.copyOfRange(0, IV_BYTES)
        val ciphertext = raw.copyOfRange(IV_BYTES, raw.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, masterKey(), GCMParameterSpec(TAG_BITS, iv))
        return String(cipher.doFinal(ciphertext), Charsets.UTF_8)
    }

    private fun masterKey(): SecretKeySpec {
        Files.createDirectories(directory)
        restrictDirectoryPermissions(directory)
        if (!Files.exists(keyFile)) {
            val key = ByteArray(KEY_BYTES).also(random::nextBytes)
            Files.write(keyFile, key)
            restrictPermissions(keyFile)
        }
        val key = Files.readAllBytes(keyFile)
        require(key.size == KEY_BYTES) { "Corrupt master key file" }
        return SecretKeySpec(key, "AES")
    }

    /** Files keep the owner-only 0600 mode. */
    private fun restrictPermissions(path: Path) {
        runCatching {
            Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"))
        }
    }

    /** Directories need 0700: 0600 would remove the execute bit and block traversal. */
    private fun restrictDirectoryPermissions(path: Path) {
        runCatching {
            Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rwx------"))
        }
    }

    private fun sanitize(value: String): String =
        value.replace(Regex("[^A-Za-z0-9_.-]"), "_")

    private companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val KEY_BYTES = 32
        const val IV_BYTES = 12
        const val TAG_BITS = 128
    }
}
