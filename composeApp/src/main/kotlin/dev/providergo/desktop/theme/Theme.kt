package dev.providergo.desktop.theme

import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * A restrained Material 3 color scheme generated from a single indigo seed.
 *
 * One seed drives both the light and dark schemes, and every foreground role is
 * paired with its matching container/`on*` role so contrast holds in both
 * themes.
 */
private val LightColors = lightColorScheme(
    primary = Color(0xFF4956A3),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFDFE0FF),
    onPrimaryContainer = Color(0xFF00105C),
    secondary = Color(0xFF5B5D72),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE0E1F9),
    onSecondaryContainer = Color(0xFF181A2C),
    tertiary = Color(0xFF76546E),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFFD7F3),
    onTertiaryContainer = Color(0xFF2C1228),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    background = Color(0xFFFBF8FF),
    onBackground = Color(0xFF1B1B21),
    surface = Color(0xFFFBF8FF),
    onSurface = Color(0xFF1B1B21),
    surfaceVariant = Color(0xFFE3E1EC),
    onSurfaceVariant = Color(0xFF46464F),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF5F2FA),
    surfaceContainer = Color(0xFFEFEDF4),
    surfaceContainerHigh = Color(0xFFE9E7EF),
    surfaceContainerHighest = Color(0xFFE3E1E9),
    outline = Color(0xFF777680),
    outlineVariant = Color(0xFFC7C5D0),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFBAC3FF),
    onPrimary = Color(0xFF16277A),
    primaryContainer = Color(0xFF303E92),
    onPrimaryContainer = Color(0xFFDFE0FF),
    secondary = Color(0xFFC4C5DD),
    onSecondary = Color(0xFF2D2F42),
    secondaryContainer = Color(0xFF434559),
    onSecondaryContainer = Color(0xFFE0E1F9),
    tertiary = Color(0xFFE5BADB),
    onTertiary = Color(0xFF44263E),
    tertiaryContainer = Color(0xFF5C3C55),
    onTertiaryContainer = Color(0xFFFFD7F3),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF121318),
    onBackground = Color(0xFFE4E1E9),
    surface = Color(0xFF121318),
    onSurface = Color(0xFFE4E1E9),
    surfaceVariant = Color(0xFF46464F),
    onSurfaceVariant = Color(0xFFC7C5D0),
    surfaceContainerLowest = Color(0xFF0C0E13),
    surfaceContainerLow = Color(0xFF1B1B21),
    surfaceContainer = Color(0xFF1F1F25),
    surfaceContainerHigh = Color(0xFF292A2F),
    surfaceContainerHighest = Color(0xFF34343A),
    outline = Color(0xFF918F9A),
    outlineVariant = Color(0xFF46464F),
)

/** Spacing scale shared by the desktop UI, based on a 4dp grid. */
public object Spacing {
    public val ExtraSmall: Dp = 4.dp
    public val Small: Dp = 8.dp
    public val Medium: Dp = 16.dp
    public val Large: Dp = 24.dp
    public val ExtraLarge: Dp = 32.dp
}

/**
 * Wraps content in the provider-go Material 3 Expressive theme.
 *
 * @param darkTheme whether to use the dark colour scheme.
 * @param seedColor the ARGB colour the whole scheme derives from. `null` keeps
 *   the built-in hand-tuned indigo, which is what earlier versions shipped.
 *
 * A seed is re-derived on every theme change rather than cached: the tonal
 * palettes cost a few hundred HCT solves, which is imperceptible next to a
 * composition pass, and caching would put a mutable table behind a global.
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
@Composable
public fun ProviderGoTheme(
    darkTheme: Boolean,
    seedColor: Int? = null,
    content: @Composable () -> Unit,
) {
    val scheme = if (seedColor == null) {
        if (darkTheme) DarkColors else LightColors
    } else {
        androidx.compose.runtime.remember(seedColor, darkTheme) {
            colorSchemeFrom(
                dev.providergo.core.theme.SeedColors.from(seedColor, dark = darkTheme),
                dark = darkTheme,
            )
        }
    }
    MaterialExpressiveTheme(
        colorScheme = scheme,
        motionScheme = androidx.compose.material3.MotionScheme.expressive(),
        shapes = ExpressiveShapes,
        content = content,
    )
}

/**
 * The Expressive corner scale.
 *
 * Numerically the same as the baseline scale for the five shared tiers — the
 * visible Expressive change is motion, not corner size — but spelled out so a
 * future graphics-shapes upgrade has one place to hook into.
 */
private val ExpressiveShapes: androidx.compose.material3.Shapes
    @Composable get() = androidx.compose.material3.Shapes()
