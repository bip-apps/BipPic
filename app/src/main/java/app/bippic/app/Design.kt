package app.bippic.app

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Typography
import androidx.compose.material3.Shapes
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.bippic.R

/**
 * BipPic's design system, built on the golden ratio.
 *
 * Spacing and sizes follow the Fibonacci numbers (8, 13, 21, 34, 55, 89): each step is about
 * φ ≈ 1.618 times the previous one, the proportion of Greek temples and of most "pleasing"
 * layouts. Type sizes follow the same scale.
 */
object Gold {
    const val PHI = 1.618034f

    // Spacing: Fibonacci steps.
    val s1 = 3.dp
    val s2 = 5.dp
    val s3 = 8.dp
    val s4 = 13.dp
    val s5 = 21.dp
    val s6 = 34.dp
    val s7 = 55.dp
    val s8 = 89.dp

    /** Gap between photo tiles: thin enough to read as one surface, wide enough to separate. */
    val gap = 3.dp

    val small = RoundedCornerShape(8.dp)
    val medium = RoundedCornerShape(13.dp)
    val large = RoundedCornerShape(21.dp)
    val pill = RoundedCornerShape(50)
}

// Shared Bip component geometry. Media layout continues to use Gold.gap.
val BipShapes = Shapes(
    extraSmall = Gold.small,
    small = Gold.medium,
    medium = Gold.medium,
    large = Gold.large,
    extraLarge = RoundedCornerShape(28.dp),
)

// Manrope (titles) and Inter (text), bundled (SIL Open Font License, see assets/licenses).
private fun manrope(w: Int) = Font(R.font.manrope, weight = FontWeight(w), variationSettings = FontVariation.Settings(FontVariation.weight(w)))
private fun inter(w: Int) = Font(R.font.inter, weight = FontWeight(w), variationSettings = FontVariation.Settings(FontVariation.weight(w)))

val Display = FontFamily(manrope(500), manrope(600), manrope(700), manrope(800))
val Body = FontFamily(inter(400), inter(500), inter(600), inter(700))

/** Type scale on the golden ratio: 13 → 21 → 34 (with 15/17/26 in between for comfort). */
val BipType = Typography(
    displaySmall = TextStyle(fontFamily = Display, fontWeight = FontWeight.ExtraBold, fontSize = 34.sp, lineHeight = 40.sp, letterSpacing = (-0.8).sp),
    headlineMedium = TextStyle(fontFamily = Display, fontWeight = FontWeight.ExtraBold, fontSize = 26.sp, lineHeight = 32.sp, letterSpacing = (-0.5).sp),
    headlineSmall = TextStyle(fontFamily = Display, fontWeight = FontWeight.Bold, fontSize = 21.sp, lineHeight = 26.sp, letterSpacing = (-0.3).sp),
    titleLarge = TextStyle(fontFamily = Display, fontWeight = FontWeight.Bold, fontSize = 21.sp, lineHeight = 26.sp),
    titleMedium = TextStyle(fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = 17.sp, lineHeight = 22.sp),
    titleSmall = TextStyle(fontFamily = Display, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 20.sp),
    bodyLarge = TextStyle(fontFamily = Body, fontWeight = FontWeight.Normal, fontSize = 16.sp, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontFamily = Body, fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 21.sp),
    bodySmall = TextStyle(fontFamily = Body, fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 18.sp),
    labelLarge = TextStyle(fontFamily = Body, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 20.sp),
    labelMedium = TextStyle(fontFamily = Body, fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 16.sp),
    labelSmall = TextStyle(fontFamily = Body, fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 14.sp, letterSpacing = 0.4.sp),
)
