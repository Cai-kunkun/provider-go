package dev.providergo.core.credentials

import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class EncryptedFileCredentialStoreTest {
    @Test
    fun `stores reads and deletes secrets`() {
        val dir = kotlin.io.path.createTempDirectory("provider-go-creds")
        try {
            val store = EncryptedFileCredentialStore(dir)
            store.put("provider-go", "p/k", "sk-super-secret")
            assertEquals("sk-super-secret", store.get("provider-go", "p/k"))

            // Ciphertext must not contain the plaintext.
            val file = Files.list(dir).use { paths ->
                paths.filter { it.fileName.toString().startsWith("secrets-") }.findFirst().orElseThrow()
            }
            val raw = Files.readAllBytes(file).decodeToString()
            assertFalse(raw.contains("sk-super-secret"), "plaintext leaked into the credential file")

            store.delete("provider-go", "p/k")
            assertNull(store.get("provider-go", "p/k"))
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `persists across instances`() {
        val dir = kotlin.io.path.createTempDirectory("provider-go-creds")
        try {
            EncryptedFileCredentialStore(dir).put("svc", "acct", "value-1")
            val reopened = EncryptedFileCredentialStore(dir)
            assertEquals("value-1", reopened.get("svc", "acct"))
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `directory is traversable and files are owner only`() {
        // POSIX permissions do not exist on Windows; the ACL model differs and is
        // applied by the OS to the user profile. Assert nothing there rather than
        // pretending to have verified it.
        org.junit.jupiter.api.Assumptions.assumeTrue(
            java.nio.file.FileSystems.getDefault().supportedFileAttributeViews().contains("posix"),
            "POSIX file permissions are not supported on this platform",
        )

        val dir = kotlin.io.path.createTempDirectory("provider-go-creds")
        try {
            val store = EncryptedFileCredentialStore(dir.resolve("secrets"))
            store.put("svc", "acct", "v")

            val secretsDir = dir.resolve("secrets")
            val perms = Files.getPosixFilePermissions(secretsDir)
            assertTrue(perms.contains(java.nio.file.attribute.PosixFilePermission.OWNER_EXECUTE),
                "directory must stay traversable: $perms")

            Files.list(secretsDir).use { paths ->
                paths.filter { Files.isRegularFile(it) }.forEach { file ->
                    val filePerms = Files.getPosixFilePermissions(file)
                    assertFalse(filePerms.contains(java.nio.file.attribute.PosixFilePermission.GROUP_READ), "$file")
                    assertFalse(filePerms.contains(java.nio.file.attribute.PosixFilePermission.OTHERS_READ), "$file")
                }
            }
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `factory falls back only when secret service is unavailable`() {
        val dir = kotlin.io.path.createTempDirectory("provider-go-creds")
        try {
            val fallback = CredentialStoreFactory.create(
                secretsDirectory = dir,
                os = dev.providergo.core.platform.OperatingSystem.LINUX,
                secretServiceProbe = { false },
            )
            assertFalse(fallback.isSecure)
            assertEquals("encrypted-file", fallback.backendName)

            val secretService = CredentialStoreFactory.create(
                secretsDirectory = dir,
                os = dev.providergo.core.platform.OperatingSystem.LINUX,
                secretServiceProbe = { true },
            )
            assertEquals("linux-secret-service", secretService.backendName)
            assertTrue(secretService.isSecure)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }
}
