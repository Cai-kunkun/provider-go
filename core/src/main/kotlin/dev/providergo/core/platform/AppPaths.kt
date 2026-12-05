package dev.providergo.core.platform

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/**
 * Conventional per-user application directories for provider-go.
 *
 * Resolution follows each platform's convention:
 * - Linux: `$XDG_DATA_HOME/provider-go` (fallback `~/.local/share/provider-go`)
 * - macOS: `~/Library/Application Support/provider-go`
 * - Windows: `%APPDATA%\provider-go` (fallback `%LOCALAPPDATA%`)
 *
 * All paths are derived from [dataDir] so there is a single source of truth.
 */
public class AppPaths private constructor(
    public val dataDir: Path,
) {
    /** Directory holding the SQLite database file. */
    public val databaseDir: Path = dataDir.resolve("database")

    /** Directory for application logs. */
    public val logDir: Path = dataDir.resolve("logs")

    /** The SQLite database file used by the persistence module. */
    public val databaseFile: Path = databaseDir.resolve(DATABASE_FILE_NAME)

    /**
     * Creates the application directories if they do not exist yet.
     *
     * @return this instance, for convenient chaining.
     */
    public fun ensureDirectories(): AppPaths {
        Files.createDirectories(databaseDir)
        Files.createDirectories(logDir)
        return this
    }

    override fun toString(): String = "AppPaths(dataDir=$dataDir)"

    public companion object {
        /** Directory name shared by all platforms. */
        public const val APP_DIR_NAME: String = "provider-go"

        /** File name of the local SQLite database. */
        public const val DATABASE_FILE_NAME: String = "provider-go.db"

        /**
         * Resolves application paths for the given environment.
         *
         * The parameters are injectable so platform behaviour can be unit-tested
         * without depending on the machine running the tests.
         *
         * @throws IllegalStateException when the user home directory is unknown.
         */
        public fun resolve(
            environment: Map<String, String> = System.getenv(),
            userHome: String = System.getProperty("user.home").orEmpty(),
            os: OperatingSystem = OperatingSystem.detect(),
        ): AppPaths {
            require(userHome.isNotBlank()) { "User home directory is unknown" }

            val base: Path = when (os) {
                OperatingSystem.WINDOWS -> {
                    val appData = environment["APPDATA"]
                        ?: environment["LOCALAPPDATA"]
                        ?: Paths.get(userHome, "AppData", "Roaming").toString()
                    Paths.get(appData)
                }

                OperatingSystem.MACOS ->
                    Paths.get(userHome, "Library", "Application Support")

                OperatingSystem.LINUX, OperatingSystem.UNKNOWN -> {
                    val xdgDataHome = environment["XDG_DATA_HOME"]
                        ?.takeIf { it.isNotBlank() }
                        ?: Paths.get(userHome, ".local", "share").toString()
                    Paths.get(xdgDataHome)
                }
            }

            return AppPaths(base.resolve(APP_DIR_NAME))
        }
    }
}
