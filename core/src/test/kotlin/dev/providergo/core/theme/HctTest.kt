package dev.providergo.core.theme

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.math.abs

/**
 * Pins the ported HCT implementation to the upstream test vectors.
 *
 * These numbers come from `material-color-utilities`'s own `hct_test.ts`. They
 * matter because every generated theme colour is a chain of HCT round trips: a
 * small drift here shifts every tone, and the result still *looks* like a theme,
 * so nothing would fail without an explicit check.
 */
class HctTest {
    private fun assertClose(expected: Double, actual: Double, tolerance: Double = 0.05) {
        assertTrue(
            abs(expected - actual) <= tolerance,
            "expected $expected ± $tolerance but was $actual",
        )
    }

    @Test
    fun `cam16 correlates match upstream for red`() {
        val cam = Cam16.fromInt(0xffff0000.toInt())
        assertClose(27.408, cam.hue)
        assertClose(113.358, cam.chroma)
        assertClose(46.445, cam.j)
        assertClose(89.494, cam.m)
        assertClose(91.890, cam.s)
        assertClose(105.989, cam.q)
    }

    @Test
    fun `cam16 correlates match upstream for green`() {
        val cam = Cam16.fromInt(0xff00ff00.toInt())
        assertClose(142.140, cam.hue)
        assertClose(108.410, cam.chroma)
        assertClose(79.332, cam.j)
        assertClose(85.588, cam.m)
        assertClose(78.605, cam.s)
        assertClose(138.520, cam.q)
    }

    @Test
    fun `cam16 correlates match upstream for blue`() {
        val cam = Cam16.fromInt(0xff0000ff.toInt())
        assertClose(282.788, cam.hue)
        assertClose(87.231, cam.chroma)
        assertClose(25.466, cam.j)
        assertClose(68.867, cam.m)
        assertClose(93.675, cam.s)
        assertClose(78.481, cam.q)
    }

    @Test
    fun `cam16 correlates match upstream for white`() {
        val cam = Cam16.fromInt(0xffffffff.toInt())
        assertClose(209.492, cam.hue)
        assertClose(2.869, cam.chroma)
        assertClose(100.0, cam.j)
        assertClose(2.265, cam.m)
        assertClose(12.068, cam.s)
        assertClose(155.521, cam.q)
    }

    @Test
    fun `cam16 correlates match upstream for black`() {
        val cam = Cam16.fromInt(0xff000000.toInt())
        assertClose(0.0, cam.hue)
        assertClose(0.0, cam.chroma)
        assertClose(0.0, cam.j)
        assertClose(0.0, cam.m)
        assertClose(0.0, cam.s)
        assertClose(0.0, cam.q)
    }

    @Test
    fun `hct round trips a spread of colours`() {
        // The upstream round-trip test samples one in every 37 levels.
        for (r in 0 until 256 step 37) {
            for (g in 0 until 256 step 37) {
                for (b in 0 until 256 step 37) {
                    val argb = ColorMath.argbFromRgb(r, g, b)
                    val hct = Hct.fromInt(argb)
                    assertEquals(argb, hct.argb, "round trip changed the colour")
                }
            }
        }
    }

    @Test
    fun `lstar and tone agree with the upstream definition`() {
        assertClose(0.0, ColorMath.lstarFromArgb(0xff000000.toInt()), 0.1)
        assertClose(100.0, ColorMath.lstarFromArgb(0xffffffff.toInt()), 0.1)
        // Pure red has a known L* of about 53.24.
        assertClose(53.24, ColorMath.lstarFromArgb(0xffff0000.toInt()), 0.2)
    }

    @Test
    fun `solving for a tone lands on that tone`() {
        // The solver is the piece every palette tone goes through, so a
        // mis-solve here would quietly skew the whole scheme.
        val argb = HctSolver.solveToInt(270.0, 48.0, 40.0)
        val hct = Hct.fromInt(argb)
        assertClose(40.0, hct.tone, 1.0)
        assertClose(270.0, hct.hue, 6.0)
    }

    @Test
    fun `an out-of-gamut request clamps instead of failing`() {
        // Very high chroma at an extreme tone is not representable; the solver
        // must return a colour rather than 0 (which would be transparent black).
        val argb = HctSolver.solveToInt(270.0, 200.0, 99.0)
        assertTrue(argb != 0, "solver returned transparent black")
        assertTrue(Hct.fromInt(argb).tone > 95.0, "clamped colour should stay very light")
    }

    @Test
    fun `a palette samples its hue at the requested tones`() {
        val palette = TonalPalette.fromHueAndChroma(270.0, 48.0)
        val dark = palette.tone(10.0)
        val light = palette.tone(95.0)
        assertTrue(Hct.fromInt(dark).tone < Hct.fromInt(light).tone)
        // Tones are cached, so a second read is the same value.
        assertEquals(dark, palette.tone(10.0))
    }
}
