package dev.providergo.core.theme

/**
 * Derives a full set of Material 3 colour roles from one seed colour.
 *
 * Values are produced with the same tonal-palette rules as
 * `material-color-utilities`' `SchemeExpressive` (Apache 2.0), so a seed gives
 * the Expressive palette rather than a generic tonal spot. This is what lets the
 * desktop app offer "pick any colour and the whole UI follows" — Compose Desktop
 * has no system accent API, and material3 ships no dynamic colour for it.
 *
 * Roles whose tone is not expressive-specific (surfaces, outlines) use the
 * documented 2021 tones, because the 2025 spec builds them from a
 * contrast-level curve the app does not expose.
 */
public object ThemeSeed {

    /** Slots an ARGB colour at a tonal stop. */
    public class Palette(public val hue: Double, public val chroma: Double) {
        public fun tone(tone: Double): Int = Hct.from(hue, chroma, tone).argb
    }

    /** The five tonal palettes a scheme needs. */
    public class Scheme(private val source: Hct) {
        private val primary = Palette(
            ColorMath.sanitizeDegreesDouble(source.hue + 240), 40.0,
        )
        private val secondary = Palette(
            rotatedHue(
                source.hue,
                doubleArrayOf(0.0, 21.0, 51.0, 121.0, 151.0, 191.0, 271.0, 321.0, 360.0),
                doubleArrayOf(45.0, 95.0, 45.0, 20.0, 45.0, 90.0, 45.0, 45.0, 45.0),
            ),
            24.0,
        )
        private val tertiary = Palette(
            rotatedHue(
                source.hue,
                doubleArrayOf(0.0, 21.0, 51.0, 121.0, 151.0, 191.0, 271.0, 321.0, 360.0),
                doubleArrayOf(120.0, 120.0, 20.0, 45.0, 20.0, 15.0, 20.0, 120.0, 120.0),
            ),
            32.0,
        )
        private val neutral = Palette(ColorMath.sanitizeDegreesDouble(source.hue + 15), 8.0)
        private val neutralVariant = Palette(ColorMath.sanitizeDegreesDouble(source.hue + 15), 12.0)
        private val error = Palette(25.0, 84.0)

        /** The ARGB of a seed's key colour, for display in a picker. */
        public val keyColor: Int get() = source.argb

        public fun primary(t: Double): Int = primary.tone(t)
        public fun secondary(t: Double): Int = secondary.tone(t)
        public fun tertiary(t: Double): Int = tertiary.tone(t)
        public fun neutral(t: Double): Int = neutral.tone(t)
        public fun neutralVariant(t: Double): Int = neutralVariant.tone(t)
        public fun errorTone(t: Double): Int = error.tone(t)
        public fun inverse(t: Double): Int = neutral.tone(t)
    }

    /**
     * Builds the scheme for [seedArgb].
     *
     * @param dark whether to produce the dark roles.
     */
    public fun scheme(seedArgb: Int, dark: Boolean): Scheme = Scheme(Hct.fromInt(seedArgb))

    /** The piecewise hue rotation used by the expressive variant. */
    private fun rotatedHue(hue: Double, breakpoints: DoubleArray, rotations: DoubleArray): Double {
        val size = minOf(breakpoints.size - 1, rotations.size)
        var rotation = 0.0
        for (index in 0 until size) {
            if (hue >= breakpoints[index] && hue < breakpoints[index + 1]) {
                rotation = rotations[index]
                break
            }
        }
        if (size <= 0) rotation = 0.0
        return ColorMath.sanitizeDegreesDouble(hue + rotation)
    }
}

/** Every ARGB value a Material 3 `ColorScheme` needs, derived from a seed. */
public data class SeedColors(
    val primary: Int,
    val onPrimary: Int,
    val primaryContainer: Int,
    val onPrimaryContainer: Int,
    val inversePrimary: Int,
    val secondary: Int,
    val onSecondary: Int,
    val secondaryContainer: Int,
    val onSecondaryContainer: Int,
    val tertiary: Int,
    val onTertiary: Int,
    val tertiaryContainer: Int,
    val onTertiaryContainer: Int,
    val error: Int,
    val onError: Int,
    val errorContainer: Int,
    val onErrorContainer: Int,
    val background: Int,
    val onBackground: Int,
    val surface: Int,
    val onSurface: Int,
    val surfaceVariant: Int,
    val onSurfaceVariant: Int,
    val surfaceTint: Int,
    val inverseSurface: Int,
    val inverseOnSurface: Int,
    val outline: Int,
    val outlineVariant: Int,
    val scrim: Int,
    val surfaceBright: Int,
    val surfaceDim: Int,
    val surfaceContainer: Int,
    val surfaceContainerHigh: Int,
    val surfaceContainerHighest: Int,
    val surfaceContainerLow: Int,
    val surfaceContainerLowest: Int,
) {
    public companion object {
        /**
         * Derives the role set.
         *
         * Tone choices follow the Material baseline scheme so the result reads
         * as a normal M3 theme: 40/100/90/10 for the light accents, the mirrored
         * values for dark.
         */
        public fun from(seedArgb: Int, dark: Boolean): SeedColors {
            val s = ThemeSeed.scheme(seedArgb, dark)
            return if (dark) SeedColors(
                primary = s.primary(80.0),
                onPrimary = s.primary(20.0),
                primaryContainer = s.primary(30.0),
                onPrimaryContainer = s.primary(90.0),
                inversePrimary = s.primary(40.0),
                secondary = s.secondary(80.0),
                onSecondary = s.secondary(20.0),
                secondaryContainer = s.secondary(30.0),
                onSecondaryContainer = s.secondary(90.0),
                tertiary = s.tertiary(80.0),
                onTertiary = s.tertiary(20.0),
                tertiaryContainer = s.tertiary(30.0),
                onTertiaryContainer = s.tertiary(90.0),
                error = s.errorTone(80.0),
                onError = s.errorTone(20.0),
                errorContainer = s.errorTone(30.0),
                onErrorContainer = s.errorTone(90.0),
                background = s.neutral(6.0),
                onBackground = s.neutral(90.0),
                surface = s.neutral(6.0),
                onSurface = s.neutral(90.0),
                surfaceVariant = s.neutralVariant(30.0),
                onSurfaceVariant = s.neutralVariant(80.0),
                surfaceTint = s.primary(80.0),
                inverseSurface = s.neutral(90.0),
                inverseOnSurface = s.neutral(20.0),
                outline = s.neutralVariant(60.0),
                outlineVariant = s.neutralVariant(30.0),
                scrim = 0xFF000000.toInt(),
                surfaceBright = s.neutral(24.0),
                surfaceDim = s.neutral(6.0),
                surfaceContainer = s.neutral(12.0),
                surfaceContainerHigh = s.neutral(17.0),
                surfaceContainerHighest = s.neutral(22.0),
                surfaceContainerLow = s.neutral(10.0),
                surfaceContainerLowest = s.neutral(4.0),
            ) else SeedColors(
                primary = s.primary(40.0),
                onPrimary = s.primary(100.0),
                primaryContainer = s.primary(90.0),
                onPrimaryContainer = s.primary(10.0),
                inversePrimary = s.primary(80.0),
                secondary = s.secondary(40.0),
                onSecondary = s.secondary(100.0),
                secondaryContainer = s.secondary(90.0),
                onSecondaryContainer = s.secondary(10.0),
                tertiary = s.tertiary(40.0),
                onTertiary = s.tertiary(100.0),
                tertiaryContainer = s.tertiary(90.0),
                onTertiaryContainer = s.tertiary(10.0),
                error = s.errorTone(40.0),
                onError = s.errorTone(100.0),
                errorContainer = s.errorTone(90.0),
                onErrorContainer = s.errorTone(10.0),
                background = s.neutral(98.0),
                onBackground = s.neutral(10.0),
                surface = s.neutral(98.0),
                onSurface = s.neutral(10.0),
                surfaceVariant = s.neutralVariant(90.0),
                onSurfaceVariant = s.neutralVariant(30.0),
                surfaceTint = s.primary(40.0),
                inverseSurface = s.neutral(20.0),
                inverseOnSurface = s.neutral(95.0),
                outline = s.neutralVariant(50.0),
                outlineVariant = s.neutralVariant(80.0),
                scrim = 0xFF000000.toInt(),
                surfaceBright = s.neutral(98.0),
                surfaceDim = s.neutral(87.0),
                surfaceContainer = s.neutral(94.0),
                surfaceContainerHigh = s.neutral(92.0),
                surfaceContainerHighest = s.neutral(90.0),
                surfaceContainerLow = s.neutral(96.0),
                surfaceContainerLowest = s.neutral(100.0),
            )
        }
    }
}
