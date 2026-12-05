package dev.providergo.core.settings

import java.util.Locale

/** UI language. [SYSTEM] follows the OS locale. */
public enum class Language {
    SYSTEM,
    ENGLISH,
    CHINESE_TRADITIONAL,
    CHINESE_SIMPLIFIED,
    ;

    /**
     * Resolves the concrete language to render.
     *
     * [SYSTEM] prefers the variant matching the OS locale's script hint: `CN`/`SG`
     * maps to Simplified, other Chinese locales map to Traditional, anything else
     * to English.
     */
    public fun resolve(systemLocale: Locale = Locale.getDefault()): Language = when (this) {
        ENGLISH, CHINESE_TRADITIONAL, CHINESE_SIMPLIFIED -> this
        SYSTEM -> when {
            !systemLocale.language.equals("zh", ignoreCase = true) -> ENGLISH
            systemLocale.country.equals("CN", ignoreCase = true) ||
                systemLocale.country.equals("SG", ignoreCase = true) -> CHINESE_SIMPLIFIED
            else -> CHINESE_TRADITIONAL
        }
    }

    /** BCP-47-ish tag used for persistence and diagnostics. */
    public val tag: String
        get() = when (this) {
            SYSTEM -> "system"
            ENGLISH -> "en"
            CHINESE_TRADITIONAL -> "zh-TW"
            CHINESE_SIMPLIFIED -> "zh-CN"
        }

    public companion object {
        /** Parses a stored tag, falling back to [SYSTEM]. */
        public fun fromTag(tag: String?): Language =
            entries.firstOrNull { it.tag.equals(tag, ignoreCase = true) } ?: SYSTEM
    }
}
