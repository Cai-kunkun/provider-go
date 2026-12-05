package dev.providergo.desktop.theme

import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * The app's type scale.
 *
 * Expressive leans on emphasised weights for the few pieces of text that carry
 * hierarchy — page titles and the large numbers on the overview. Everything else
 * keeps the baseline scale so dense tables stay readable.
 *
 * Only the emphasised roles are overridden; `Typography` fills the rest, which
 * means an upstream change to the baseline scale still reaches us.
 */
internal val AppTypography: Typography
    @Composable get() {
        val base = Typography()
        return base.copy(
            headlineLarge = base.headlineLarge.copy(fontWeight = FontWeight.SemiBold),
            headlineMedium = base.headlineMedium.copy(fontWeight = FontWeight.SemiBold),
            headlineSmall = Typography().headlineSmall.copy(fontWeight = FontWeight.SemiBold),
            titleLarge = base.titleLarge.copy(fontWeight = FontWeight.SemiBold),
            titleMedium = base.titleMedium.copy(fontWeight = FontWeight.Medium),
            // A larger, tighter display face for the overview's stat numbers.
            displaySmall = base.displaySmall.copy(
                fontWeight = FontWeight.SemiBold,
                letterSpacing = (-1).sp,
            ),
        )
    }

/** A style for the large numeric value on a stat card. */
internal fun statValueStyle(base: Typography): TextStyle =
    base.headlineMedium.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.5).sp)
