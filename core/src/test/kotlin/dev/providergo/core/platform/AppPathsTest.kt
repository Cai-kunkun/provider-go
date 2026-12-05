package dev.providergo.core.platform

import java.nio.file.Paths
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class AppPathsTest {
    private val home = "/home/example"

    @Test
    fun `linux respects xdg data home`() {
        val paths = AppPaths.resolve(
            environment = mapOf("XDG_DATA_HOME" to "/custom/data"),
            userHome = home,
            os = OperatingSystem.LINUX,
        )
        assertEquals(Paths.get("/custom/data/provider-go"), paths.dataDir)
    }

    @Test
    fun `linux falls back to local share`() {
        val paths = AppPaths.resolve(
            environment = emptyMap(),
            userHome = home,
            os = OperatingSystem.LINUX,
        )
        assertEquals(Paths.get(home, ".local", "share", "provider-go"), paths.dataDir)
    }

    @Test
    fun `macos uses application support`() {
        val paths = AppPaths.resolve(
            environment = emptyMap(),
            userHome = home,
            os = OperatingSystem.MACOS,
        )
        assertEquals(Paths.get(home, "Library", "Application Support", "provider-go"), paths.dataDir)
    }

    @Test
    fun `windows prefers appdata`() {
        val paths = AppPaths.resolve(
            environment = mapOf("APPDATA" to "C:\\Users\\example\\AppData\\Roaming"),
            userHome = "C:\\Users\\example",
            os = OperatingSystem.WINDOWS,
        )
        assertEquals(Paths.get("C:\\Users\\example\\AppData\\Roaming", "provider-go"), paths.dataDir)
    }

    @Test
    fun `derived directories hang off data dir`() {
        val paths = AppPaths.resolve(environment = emptyMap(), userHome = home, os = OperatingSystem.LINUX)
        assertEquals(paths.dataDir.resolve("database"), paths.databaseDir)
        assertEquals(paths.dataDir.resolve("logs"), paths.logDir)
        assertEquals(paths.databaseDir.resolve("provider-go.db"), paths.databaseFile)
    }

    @Test
    fun `ensureDirectories creates the directories`() {
        val root = kotlin.io.path.createTempDirectory("provider-go-paths")
        try {
            val paths = AppPaths.resolve(
                environment = mapOf("XDG_DATA_HOME" to root.toString()),
                userHome = home,
                os = OperatingSystem.LINUX,
            )
            paths.ensureDirectories()
            assertTrue(java.nio.file.Files.isDirectory(paths.databaseDir))
            assertTrue(java.nio.file.Files.isDirectory(paths.logDir))
        } finally {
            root.toFile().deleteRecursively()
        }
    }
}
