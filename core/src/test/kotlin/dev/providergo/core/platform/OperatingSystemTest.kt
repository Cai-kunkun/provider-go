package dev.providergo.core.platform

import kotlin.test.assertEquals
import org.junit.jupiter.api.Test

class OperatingSystemTest {
    @Test
    fun `detects linux`() {
        assertEquals(OperatingSystem.LINUX, OperatingSystem.detect("Linux"))
    }

    @Test
    fun `detects windows`() {
        assertEquals(OperatingSystem.WINDOWS, OperatingSystem.detect("Windows 11"))
    }

    @Test
    fun `detects macos`() {
        assertEquals(OperatingSystem.MACOS, OperatingSystem.detect("Mac OS X"))
    }

    @Test
    fun `falls back to unknown for unrecognised names`() {
        assertEquals(OperatingSystem.UNKNOWN, OperatingSystem.detect("Plan 9"))
    }
}
