package dev.providergo.core

/**
 * Static application metadata shared by the desktop UI and the gateway.
 */
public object AppInfo {
    /** Human-readable application name. */
    public const val NAME: String = "provider-go"

    /**
     * Application version.
     *
     * Keep in sync with the version declared in the root build script.
     */
    public const val VERSION: String = "0.3.10"
}
