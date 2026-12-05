package dev.providergo.core.theme

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Seed-derived schemes.
 *
 * The point of these tests is not that the numbers look nice but that they hold
 * the properties a theme depends on: dark and light are distinct, the same seed
 * is deterministic, and the contrast pairs are on opposite ends of the tone
 * scale. A palette bug would still produce "a theme", so nothing would fail
 * without an explicit check.
 */
class ThemeSeedTest {
    private val seed = 0xFF4956A3.toInt()

    @Test
    fun `the same seed always produces the same scheme`() {
        assertEquals(SeedColors.from(seed, dark = false), SeedColors.from(seed, dark = false))
        assertEquals(SeedColors.from(seed, dark = true), SeedColors.from(seed, dark = true))
    }

    @Test
    fun `different seeds produce different accents`() {
        val a = SeedColors.from(0xFF4956A3.toInt(), dark = false)
        val b = SeedColors.from(0xFFAA3322.toInt(), dark = false)
        assertTrue(a.primary != b.primary, "two seeds gave the same primary")
    }

    @Test
    fun `the seed hue is what the accent becomes`() {
        // The point of a seed picker is that the chosen colour is the colour you
        // see. Expressive maps primary to `seed + 240`, which would turn a green
        // seed into a red UI, so this guards against regressing to it.
        val green = 0xFF2E7D32.toInt()
        val colors = SeedColors.from(green, dark = false)
        val seedHue = Hct.fromInt(green).hue
        val primaryHue = Hct.fromInt(colors.primary).hue
        val delta = kotlin.math.abs(seedHue - primaryHue).let { if (it > 180) 360 - it else it }
        assertTrue(delta < 15.0, "seed hue $seedHue vs primary hue $primaryHue")
    }

    @Test
    fun `light and dark are not the same scheme`() {
        val light = SeedColors.from(seed, dark = false)
        val dark = SeedColors.from(seed, dark = true)
        assertTrue(light.surface != dark.surface)
        assertTrue(light.onSurface != dark.onSurface)
    }

    @Test
    fun `light surfaces are light and dark surfaces are dark`() {
        val light = SeedColors.from(seed, dark = false)
        val dark = SeedColors.from(seed, dark = true)
        assertTrue(Hct.fromInt(light.surface).tone > 90, "light surface should be near-white")
        assertTrue(Hct.fromInt(dark.surface).tone < 20, "dark surface should be near-black")
    }

    @Test
    fun `foreground and background sit on opposite tone ends`() {
        listOf(false, true).forEach { dark ->
            val c = SeedColors.from(seed, dark = dark)
            val surfaceTone = Hct.fromInt(c.surface).tone
            val onSurfaceTone = Hct.fromInt(c.onSurface).tone
            assertTrue(
                abs(surfaceTone - onSurfaceTone) > 50,
                "dark=$dark: surface $surfaceTone vs onSurface $onSurfaceTone is not a contrast pair",
            )
            val primaryTone = Hct.fromInt(c.primary).tone
            val onPrimaryTone = Hct.fromInt(c.onPrimary).tone
            assertTrue(
                abs(primaryTone - onPrimaryTone) > 40,
                "dark=$dark: primary $primaryTone vs onPrimary $onPrimaryTone",
            )
        }
    }

    @Test
    fun `every surface container tier is ordered`() {
        val c = SeedColors.from(seed, dark = false)
        val tones = listOf(
            c.surfaceContainerLowest, c.surfaceContainerLow, c.surfaceContainer,
            c.surfaceContainerHigh, c.surfaceContainerHighest,
        ).map { Hct.fromInt(it).tone }
        // Light: lowest is brightest, highest is dimmest.
        assertEquals(tones.sortedDescending(), tones, "container tiers are not monotonic: $tones")
    }

    @Test
    fun `the inverse roles exist and differ from the surface roles`() {
        // The snackbar uses inverseSurface/inverseOnSurface; leaving them unset
        // is what made every snackbar render in the baseline palette.
        val c = SeedColors.from(seed, dark = false)
        assertTrue(c.inverseSurface != c.surface)
        assertTrue(c.inverseOnSurface != c.onSurface)
        assertEquals(0xFF000000.toInt(), c.scrim)
    }

    @Test
    fun `every role is fully opaque`() {
        listOf(false, true).forEach { dark ->
            val c = SeedColors.from(seed, dark = dark)
            listOf(
                c.primary, c.onPrimary, c.primaryContainer, c.onPrimaryContainer,
                c.secondary, c.tertiary, c.error, c.background, c.onBackground,
                c.surface, c.onSurface, c.surfaceVariant, c.onSurfaceVariant,
                c.outline, c.outlineVariant, c.inverseSurface, c.inverseOnSurface,
                c.surfaceContainer, c.surfaceContainerHigh, c.surfaceContainerLowest,
            ).forEach { argb ->
                assertEquals(255, argb ushr 24 and 255, "role $argb is translucent")
            }
        }
    }

    private fun abs(value: Double) = if (value < 0) -value else value
}
