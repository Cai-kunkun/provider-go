package dev.providergo.core.platform

/** Desktop operating systems supported by provider-go. */
public enum class OperatingSystem {
    LINUX,
    WINDOWS,
    MACOS,
    UNKNOWN,
    ;

    public companion object {
        /**
         * Detects the host operating system from a JVM `os.name` value.
         *
         * Unknown values map to [UNKNOWN], which the path resolver treats like
         * Linux (XDG-style directories).
         */
        public fun detect(osName: String = System.getProperty("os.name").orEmpty()): OperatingSystem {
            val normalized = osName.lowercase()
            return when {
                // "Windows 10", "Windows 11"
                normalized.contains("win") -> WINDOWS
                // "Mac OS X", "macOS", "Darwin"
                normalized.contains("mac") || normalized.contains("darwin") -> MACOS
                // "Linux", "FreeBSD" is intentionally not treated as Linux
                normalized.contains("linux") -> LINUX
                else -> UNKNOWN
            }
        }
    }
}
