package dev.providergo.core.theme

/**
 * CAM16 colour appearance model and the HCT space built on it.
 *
 * Ported from Google's `material-color-utilities` (Apache 2.0), which has no
 * published Maven artifact — the Android library ships it inside AARs only. The
 * port is deliberately literal: the numerical constants and evaluation order are
 * copied verbatim, because the scheme generator relies on bit-exact tone values
 * and any "cleanup" would shift them.
 *
 * The upstream test vectors are reproduced in `HctTest`, so a drift in this file
 * fails a test rather than silently changing every generated colour.
 */
internal object ColorMath {
    const val WHITE_POINT_D65_X = 95.047
    const val WHITE_POINT_D65_Y = 100.0
    const val WHITE_POINT_D65_Z = 108.883

    fun signum(num: Double): Double = when {
        num < 0.0 -> -1.0
        num > 0.0 -> 1.0
        else -> 0.0
    }

    fun lerp(start: Double, stop: Double, amount: Double): Double =
        (1.0 - amount) * start + amount * stop

    fun sanitizeDegreesDouble(degrees: Double): Double {
        var result = degrees % 360.0
        if (result < 0.0) result += 360.0
        return result
    }

    fun clampInt(min: Int, max: Int, input: Int): Int = when {
        input < min -> min
        input > max -> max
        else -> input
    }

    /** Linearises an sRGB channel (0..255) to the 0..100 linear scale. */
    fun linearized(rgbComponent: Int): Double {
        val normalized = rgbComponent / 255.0
        return if (normalized <= 0.040449936) {
            normalized / 12.92 * 100.0
        } else {
            Math.pow((normalized + 0.055) / 1.055, 2.4) * 100.0
        }
    }

    /** Inverse of [linearized]; clamps and rounds to a 0..255 channel. */
    fun delinearized(rgbComponent: Double): Int {
        val normalized = rgbComponent / 100.0
        val delinearized = if (normalized <= 0.0031308) {
            normalized * 12.92
        } else {
            1.055 * Math.pow(normalized, 1.0 / 2.4) - 0.055
        }
        return clampInt(0, 255, Math.round(delinearized * 255.0).toInt())
    }

    fun yFromLstar(lstar: Double): Double = 100.0 * labInvf((lstar + 16.0) / 116.0)

    fun lstarFromY(y: Double): Double = labF(y / 100.0) * 116.0 - 16.0

    fun argbFromRgb(red: Int, green: Int, blue: Int): Int =
        (255 shl 24 or (red and 255 shl 16) or (green and 255 shl 8) or (blue and 255))

    fun argbFromLinrgb(linrgb: DoubleArray): Int = argbFromRgb(
        delinearized(linrgb[0]),
        delinearized(linrgb[1]),
        delinearized(linrgb[2]),
    )

    fun argbFromLstar(lstar: Double): Int {
        val y = yFromLstar(lstar)
        val component = delinearized(y)
        return argbFromRgb(component, component, component)
    }

    fun lstarFromArgb(argb: Int): Double = lstarFromY(xyzFromArgb(argb)[1])

    fun redFromArgb(argb: Int): Int = argb shr 16 and 255

    fun greenFromArgb(argb: Int): Int = argb shr 8 and 255

    fun blueFromArgb(argb: Int): Int = argb and 255

    fun argbFromXyz(x: Double, y: Double, z: Double): Int {
        val linearR = 3.2413774792388685 * x - 1.5376652402851851 * y - 0.49885366846268053 * z
        val linearG = -0.9691452513005321 * x + 1.8758853451067872 * y + 0.04156585616912061 * z
        val linearB = 0.05562093689691305 * x - 0.20395524564742123 * y + 1.0571799111220335 * z
        return argbFromRgb(delinearized(linearR), delinearized(linearG), delinearized(linearB))
    }

    fun xyzFromArgb(argb: Int): DoubleArray {
        val r = linearized(redFromArgb(argb))
        val g = linearized(greenFromArgb(argb))
        val b = linearized(blueFromArgb(argb))
        return doubleArrayOf(
            0.41233895 * r + 0.35762064 * g + 0.18051042 * b,
            0.2126 * r + 0.7152 * g + 0.0722 * b,
            0.01932141 * r + 0.11916382 * g + 0.95034478 * b,
        )
    }

    private fun labF(t: Double): Double {
        val e = 216.0 / 24389.0
        val kappa = 24389.0 / 27.0
        return if (t > e) Math.pow(t, 1.0 / 3.0) else (kappa * t + 16.0) / 116.0
    }

    private fun labInvf(ft: Double): Double {
        val e = 216.0 / 24389.0
        val kappa = 24389.0 / 27.0
        val ft3 = ft * ft * ft
        return if (ft3 > e) ft3 else (116.0 * ft - 16.0) / kappa
    }

    /** Multiplies a row vector by a 3x3 matrix. */
    fun matrixMultiply(vector: DoubleArray, matrix: Array<DoubleArray>): DoubleArray = doubleArrayOf(
        vector[0] * matrix[0][0] + vector[1] * matrix[0][1] + vector[2] * matrix[0][2],
        vector[0] * matrix[1][0] + vector[1] * matrix[1][1] + vector[2] * matrix[1][2],
        vector[0] * matrix[2][0] + vector[1] * matrix[2][1] + vector[2] * matrix[2][2],
    )
}

/** sRGB-like viewing conditions. Mirrors upstream `ViewingConditions.DEFAULT`. */
internal class ViewingConditions private constructor(
    val n: Double,
    val aw: Double,
    val nbb: Double,
    val ncb: Double,
    val c: Double,
    val nc: Double,
    val rgbD: DoubleArray,
    val fl: Double,
    val flRoot: Double,
    val z: Double,
) {
    companion object {
        val DEFAULT: ViewingConditions = make()

        fun make(
            whitePoint: DoubleArray = doubleArrayOf(
                ColorMath.WHITE_POINT_D65_X,
                ColorMath.WHITE_POINT_D65_Y,
                ColorMath.WHITE_POINT_D65_Z,
            ),
            adaptingLuminance: Double = 200.0 / Math.PI * ColorMath.yFromLstar(50.0) / 100.0,
            backgroundLstar: Double = 50.0,
            surround: Double = 2.0,
            discountingIlluminant: Boolean = false,
        ): ViewingConditions {
            val xyz = whitePoint
            val rW = xyz[0] * 0.401288 + xyz[1] * 0.650173 + xyz[2] * -0.051461
            val gW = xyz[0] * -0.250268 + xyz[1] * 1.204414 + xyz[2] * 0.045854
            val bW = xyz[0] * -0.002079 + xyz[1] * 0.048952 + xyz[2] * 0.953127
            val f = 0.8 + surround / 10.0
            val c = if (f >= 0.9) {
                ColorMath.lerp(0.59, 0.69, (f - 0.9) * 10.0)
            } else {
                ColorMath.lerp(0.525, 0.59, (f - 0.8) * 10.0)
            }
            var d = if (discountingIlluminant) {
                1.0
            } else {
                f * (1.0 - (1.0 / 3.6) * Math.exp((-adaptingLuminance - 42.0) / 92.0))
            }
            d = d.coerceIn(0.0, 1.0)
            val nc = f
            val rgbD = doubleArrayOf(
                d * (100.0 / rW) + 1.0 - d,
                d * (100.0 / gW) + 1.0 - d,
                d * (100.0 / bW) + 1.0 - d,
            )
            val k = 1.0 / (5.0 * adaptingLuminance + 1.0)
            val k4 = k * k * k * k
            val k4F = 1.0 - k4
            val fl = k4 * adaptingLuminance + 0.1 * k4F * k4F * Math.cbrt(5.0 * adaptingLuminance)
            val n = ColorMath.yFromLstar(backgroundLstar) / whitePoint[1]
            val z = 1.48 + Math.sqrt(n)
            val nbb = 0.725 / Math.pow(n, 0.2)
            val ncb = nbb
            val rgbAFactors = doubleArrayOf(
                Math.pow(fl * rgbD[0] * rW / 100.0, 0.42),
                Math.pow(fl * rgbD[1] * gW / 100.0, 0.42),
                Math.pow(fl * rgbD[2] * bW / 100.0, 0.42),
            )
            val rgbA = doubleArrayOf(
                400.0 * rgbAFactors[0] / (rgbAFactors[0] + 27.13),
                400.0 * rgbAFactors[1] / (rgbAFactors[1] + 27.13),
                400.0 * rgbAFactors[2] / (rgbAFactors[2] + 27.13),
            )
            val aw = (2.0 * rgbA[0] + rgbA[1] + 0.05 * rgbA[2]) * nbb
            return ViewingConditions(
                n, aw, nbb, ncb, c, nc, rgbD, fl, Math.pow(fl, 0.25), z,
            )
        }
    }
}

/** CAM16 appearance correlates for one colour. */
internal class Cam16(
    val hue: Double,
    val chroma: Double,
    val j: Double,
    val q: Double,
    val m: Double,
    val s: Double,
    val jstar: Double,
    val astar: Double,
    val bstar: Double,
) {
    companion object {
        fun fromInt(argb: Int): Cam16 =
            fromIntInViewingConditions(argb, ViewingConditions.DEFAULT)

        fun fromIntInViewingConditions(argb: Int, vc: ViewingConditions): Cam16 {
            val red = argb shr 16 and 255
            val green = argb shr 8 and 255
            val blue = argb and 255
            val redL = ColorMath.linearized(red)
            val greenL = ColorMath.linearized(green)
            val blueL = ColorMath.linearized(blue)
            val x = 0.41233895 * redL + 0.35762064 * greenL + 0.18051042 * blueL
            val y = 0.2126 * redL + 0.7152 * greenL + 0.0722 * blueL
            val z = 0.01932141 * redL + 0.11916382 * greenL + 0.95034478 * blueL
            return fromXyzInViewingConditions(x, y, z, vc)
        }

        fun fromXyzInViewingConditions(x: Double, y: Double, z: Double, vc: ViewingConditions): Cam16 {
            val rC = 0.401288 * x + 0.650173 * y - 0.051461 * z
            val gC = -0.250268 * x + 1.204414 * y + 0.045854 * z
            val bC = -0.002079 * x + 0.048952 * y + 0.953127 * z
            val rD = vc.rgbD[0] * rC
            val gD = vc.rgbD[1] * gC
            val bD = vc.rgbD[2] * bC
            val rAF = Math.pow(vc.fl * Math.abs(rD) / 100.0, 0.42)
            val gAF = Math.pow(vc.fl * Math.abs(gD) / 100.0, 0.42)
            val bAF = Math.pow(vc.fl * Math.abs(bD) / 100.0, 0.42)
            val rA = ColorMath.signum(rD) * 400.0 * rAF / (rAF + 27.13)
            val gA = ColorMath.signum(gD) * 400.0 * gAF / (gAF + 27.13)
            val bA = ColorMath.signum(bD) * 400.0 * bAF / (bAF + 27.13)

            val a = (11.0 * rA + -12.0 * gA + bA) / 11.0
            val b = (rA + gA - 2.0 * bA) / 9.0
            val u = (20.0 * rA + 20.0 * gA + 21.0 * bA) / 20.0
            val p2 = (40.0 * rA + 20.0 * gA + bA) / 20.0
            val atan2 = Math.atan2(b, a)
            val atanDegrees = atan2 * 180.0 / Math.PI
            val hue = ColorMath.sanitizeDegreesDouble(atanDegrees)
            val hueRadians = hue * Math.PI / 180.0
            val ac = p2 * vc.nbb
            val jStarDenom = Math.pow(ac / vc.aw, vc.c * vc.z)
            val j = 100.0 * jStarDenom
            val q = 4.0 / vc.c * Math.sqrt(j / 100.0) * (vc.aw + 4.0) * vc.flRoot
            val huePrime = if (hue < 20.14) hue + 360 else hue
            val eHue = 0.25 * (Math.cos(huePrime * Math.PI / 180.0 + 2.0) + 3.8)
            val p1 = 50000.0 / 13.0 * eHue * vc.nc * vc.ncb
            val t = p1 * Math.sqrt(a * a + b * b) / (u + 0.305)
            val alpha = Math.pow(t, 0.9) * Math.pow(1.64 - Math.pow(0.29, vc.n), 0.73)
            val c = alpha * Math.sqrt(j / 100.0)
            val m = c * vc.flRoot
            val sStar = 50.0 * Math.sqrt(alpha * vc.c / (vc.aw + 4.0))
            val jstar = (1.0 + 100.0 * 0.007) * j / (1.0 + 0.007 * j)
            val mstar = 1.0 / 0.0228 * Math.log(1.0 + 0.0228 * m)
            val astar = mstar * Math.cos(hueRadians)
            val bstar = mstar * Math.sin(hueRadians)
            return Cam16(hue, c, j, q, m, sStar, jstar, astar, bstar)
        }
    }

    /** Converts back to sRGB through the default viewing conditions. */
    fun viewed(vc: ViewingConditions = ViewingConditions.DEFAULT): Int {
        val alpha = if (chroma == 0.0 || j == 0.0) 0.0 else chroma / Math.sqrt(j / 100.0)
        val t = Math.pow(alpha / Math.pow(1.64 - Math.pow(0.29, vc.n), 0.73), 1.0 / 0.9)
        val hRad = hue * Math.PI / 180.0
        val eHue = 0.25 * (Math.cos(hRad + 2.0) + 3.8)
        val ac = vc.aw * Math.pow(j / 100.0, 1.0 / vc.c / vc.z)
        val p1 = eHue * (50000.0 / 13.0) * vc.nc * vc.ncb
        val p2 = ac / vc.nbb
        val hSin = Math.sin(hRad)
        val hCos = Math.cos(hRad)
        val gamma = 23.0 * (p2 + 0.305) * t / (23.0 * p1 + 11.0 * t * hCos + 108.0 * t * hSin)
        val a = gamma * hCos
        val b = gamma * hSin
        val rA = (460.0 * p2 + 451.0 * a + 288.0 * b) / 1403.0
        val gA = (460.0 * p2 - 891.0 * a - 261.0 * b) / 1403.0
        val bA = (460.0 * p2 - 220.0 * a - 6300.0 * b) / 1403.0
        val rC = inverse(rA, vc)
        val gC = inverse(gA, vc)
        val bC = inverse(bA, vc)
        val rF = rC / vc.rgbD[0]
        val gF = gC / vc.rgbD[1]
        val bF = bC / vc.rgbD[2]
        val x = 1.86206786 * rF - 1.01125463 * gF + 0.14918677 * bF
        val y = 0.38752654 * rF + 0.62144744 * gF - 0.00897398 * bF
        val z = -0.01584150 * rF - 0.03412294 * gF + 1.04996444 * bF
        return ColorMath.argbFromXyz(x, y, z)
    }

    private fun inverse(adapted: Double, vc: ViewingConditions): Double {
        val base = Math.max(0.0, 27.13 * Math.abs(adapted) / (400.0 - Math.abs(adapted)))
        return ColorMath.signum(adapted) * (100.0 / vc.fl) * Math.pow(base, 1.0 / 0.42)
    }

    /** The colour's XYZ under the given viewing conditions. */
    fun xyzInViewingConditions(vc: ViewingConditions = ViewingConditions.DEFAULT): DoubleArray {
        val alpha = if (chroma == 0.0 || j == 0.0) 0.0 else chroma / Math.sqrt(j / 100.0)
        val t = Math.pow(alpha / Math.pow(1.64 - Math.pow(0.29, vc.n), 0.73), 1.0 / 0.9)
        val hRad = hue * Math.PI / 180.0
        val eHue = 0.25 * (Math.cos(hRad + 2.0) + 3.8)
        val ac = vc.aw * Math.pow(j / 100.0, 1.0 / vc.c / vc.z)
        val p1 = eHue * (50000.0 / 13.0) * vc.nc * vc.ncb
        val p2 = ac / vc.nbb
        val hSin = Math.sin(hRad)
        val hCos = Math.cos(hRad)
        val gamma = 23.0 * (p2 + 0.305) * t / (23.0 * p1 + 11.0 * t * hCos + 108.0 * t * hSin)
        val a = gamma * hCos
        val b = gamma * hSin
        val rA = (460.0 * p2 + 451.0 * a + 288.0 * b) / 1403.0
        val gA = (460.0 * p2 - 891.0 * a - 261.0 * b) / 1403.0
        val bA = (460.0 * p2 - 220.0 * a - 6300.0 * b) / 1403.0
        val rF = inverse(rA, vc) / vc.rgbD[0]
        val gF = inverse(gA, vc) / vc.rgbD[1]
        val bF = inverse(bA, vc) / vc.rgbD[2]
        return doubleArrayOf(
            1.86206786 * rF - 1.01125463 * gF + 0.14918677 * bF,
            0.38752654 * rF + 0.62144744 * gF - 0.00897398 * bF,
            -0.01584150 * rF - 0.03412294 * gF + 1.04996444 * bF,
        )
    }
}
