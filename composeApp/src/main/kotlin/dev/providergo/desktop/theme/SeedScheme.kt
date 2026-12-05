package dev.providergo.desktop.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import dev.providergo.core.theme.SeedColors

/**
 * Converts a seed-derived ARGB role set into a Compose `ColorScheme`.
 *
 * `darkColorScheme` and `lightColorScheme` take the same parameters, and the role
 * set already carries dark-appropriate tones when built for dark, so both come
 * from one place.
 */
internal fun colorSchemeFrom(colors: SeedColors, dark: Boolean): ColorScheme =
    if (dark) {
        darkColorScheme(
            primary = Color(colors.primary),
            onPrimary = Color(colors.onPrimary),
            primaryContainer = Color(colors.primaryContainer),
            onPrimaryContainer = Color(colors.onPrimaryContainer),
            inversePrimary = Color(colors.inversePrimary),
            secondary = Color(colors.secondary),
            onSecondary = Color(colors.onSecondary),
            secondaryContainer = Color(colors.secondaryContainer),
            onSecondaryContainer = Color(colors.onSecondaryContainer),
            tertiary = Color(colors.tertiary),
            onTertiary = Color(colors.onTertiary),
            tertiaryContainer = Color(colors.tertiaryContainer),
            onTertiaryContainer = Color(colors.onTertiaryContainer),
            error = Color(colors.error),
            onError = Color(colors.onError),
            errorContainer = Color(colors.errorContainer),
            onErrorContainer = Color(colors.onErrorContainer),
            background = Color(colors.background),
            onBackground = Color(colors.onBackground),
            surface = Color(colors.surface),
            onSurface = Color(colors.onSurface),
            surfaceVariant = Color(colors.surfaceVariant),
            onSurfaceVariant = Color(colors.onSurfaceVariant),
            surfaceTint = Color(colors.surfaceTint),
            inverseSurface = Color(colors.inverseSurface),
            inverseOnSurface = Color(colors.inverseOnSurface),
            outline = Color(colors.outline),
            outlineVariant = Color(colors.outlineVariant),
            scrim = Color(colors.scrim),
            surfaceBright = Color(colors.surfaceBright),
            surfaceDim = Color(colors.surfaceDim),
            surfaceContainer = Color(colors.surfaceContainer),
            surfaceContainerHigh = Color(colors.surfaceContainerHigh),
            surfaceContainerHighest = Color(colors.surfaceContainerHighest),
            surfaceContainerLow = Color(colors.surfaceContainerLow),
            surfaceContainerLowest = Color(colors.surfaceContainerLowest),
        )
    } else {
        lightColorScheme(
            primary = Color(colors.primary),
            onPrimary = Color(colors.onPrimary),
            primaryContainer = Color(colors.primaryContainer),
            onPrimaryContainer = Color(colors.onPrimaryContainer),
            inversePrimary = Color(colors.inversePrimary),
            secondary = Color(colors.secondary),
            onSecondary = Color(colors.onSecondary),
            secondaryContainer = Color(colors.secondaryContainer),
            onSecondaryContainer = Color(colors.onSecondaryContainer),
            tertiary = Color(colors.tertiary),
            onTertiary = Color(colors.onTertiary),
            tertiaryContainer = Color(colors.tertiaryContainer),
            onTertiaryContainer = Color(colors.onTertiaryContainer),
            error = Color(colors.error),
            onError = Color(colors.onError),
            errorContainer = Color(colors.errorContainer),
            onErrorContainer = Color(colors.onErrorContainer),
            background = Color(colors.background),
            onBackground = Color(colors.onBackground),
            surface = Color(colors.surface),
            onSurface = Color(colors.onSurface),
            surfaceVariant = Color(colors.surfaceVariant),
            onSurfaceVariant = Color(colors.onSurfaceVariant),
            surfaceTint = Color(colors.surfaceTint),
            inverseSurface = Color(colors.inverseSurface),
            inverseOnSurface = Color(colors.inverseOnSurface),
            outline = Color(colors.outline),
            outlineVariant = Color(colors.outlineVariant),
            scrim = Color(colors.scrim),
            surfaceBright = Color(colors.surfaceBright),
            surfaceDim = Color(colors.surfaceDim),
            surfaceContainer = Color(colors.surfaceContainer),
            surfaceContainerHigh = Color(colors.surfaceContainerHigh),
            surfaceContainerHighest = Color(colors.surfaceContainerHighest),
            surfaceContainerLow = Color(colors.surfaceContainerLow),
            surfaceContainerLowest = Color(colors.surfaceContainerLowest),
        )
    }
