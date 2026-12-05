package dev.providergo.desktop.i18n

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import dev.providergo.core.settings.Language
import java.util.Locale

/** Provides the active [Strings] to the composable tree. */
internal val LocalStrings: ProvidableCompositionLocal<Strings> =
    compositionLocalOf { EnglishStrings }

/**
 * Current strings for use inside composable bodies.
 *
 * Note: this is a `@Composable` getter, so it cannot be read from inside a
 * non-composable lambda. Capture it into a local variable at the top of the
 * composable (e.g. `val s = strings`) before using it in callbacks.
 */
internal val strings: Strings
    @Composable
    @ReadOnlyComposable
    get() = LocalStrings.current

/** Selects the string table for [language]. */
internal fun stringsFor(language: Language, locale: Locale = Locale.getDefault()): Strings =
    when (language.resolve(locale)) {
        Language.ENGLISH -> EnglishStrings
        Language.CHINESE_TRADITIONAL -> TraditionalChineseStrings
        Language.CHINESE_SIMPLIFIED -> SimplifiedChineseStrings
        Language.SYSTEM -> EnglishStrings
    }

/**
 * Fills `{name}` placeholders in a template.
 *
 * Placeholders are plain tokens rather than positional `%s` because translators
 * routinely reorder clauses, and named tokens survive reordering.
 */
internal fun format(template: String, vararg values: Pair<String, Any>): String {
    var result = template
    for ((key, value) in values) {
        result = result.replace("{$key}", value.toString())
    }
    return result
}
