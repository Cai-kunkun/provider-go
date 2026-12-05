package dev.providergo.core.credentials

import dev.providergo.core.platform.OperatingSystem
import java.nio.file.Path

/**
 * Chooses the best credential backend for the current platform.
 *
 * Selection order:
 * 1. macOS → Keychain (`security`)
 * 2. Windows → Credential Manager (JNA / advapi32)
 * 3. Linux → Secret Service (`secret-tool`), **only if a daemon responds**
 * 4. otherwise → encrypted file store ([EncryptedFileCredentialStore.isSecure] == false)
 *
 * The fallback is never silent: callers can inspect [CredentialStore.isSecure]
 * and [CredentialStore.backendName] to warn the user.
 */
public object CredentialStoreFactory {
    /**
     * @param secretsDirectory where the encrypted fallback stores its files.
     * @param os platform override for tests.
     * @param secretServiceProbe availability probe override for tests.
     */
    public fun create(
        secretsDirectory: Path,
        os: OperatingSystem = OperatingSystem.detect(),
        secretServiceProbe: () -> Boolean = { SecretToolStore().isAvailable() },
    ): CredentialStore = when (os) {
        OperatingSystem.MACOS -> MacOsKeychainStore()
        OperatingSystem.WINDOWS -> WindowsCredentialStore()
        OperatingSystem.LINUX ->
            if (runCatching(secretServiceProbe).getOrDefault(false)) {
                SecretToolStore()
            } else {
                EncryptedFileCredentialStore(secretsDirectory)
            }
        OperatingSystem.UNKNOWN -> EncryptedFileCredentialStore(secretsDirectory)
    }
}
