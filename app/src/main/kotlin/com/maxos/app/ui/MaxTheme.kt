package com.maxos.app.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.maxos.app.R

/** Calm dark space, one living ember light. Always dark, whatever the phone's theme. */
object MaxColors {
    val ink = Color(0xFF0B0C0E)
    val surface = Color(0xFF15171B)
    val menu = Color(0xFF1C1F24)
    val hairline = Color(0x1FF3EFE9)
    val text = Color(0xFFF3EFE9)
    val textSecondary = Color(0xFFB0AAA2)
    val textTertiary = Color(0xFF8C867F)
    val ember = Color(0xFFFF8A3D)
    val amber = Color(0xFFFFC48A)
    val rose = Color(0xFFE2557A)
    val magenta = Color(0xFFD9468F)
    val violet = Color(0xFF8A3FA0)
    val error = Color(0xFFFF8A8A)
}

@OptIn(ExperimentalTextApi::class)
private fun family(res: Int, vararg weights: Int) = FontFamily(
    weights.map { Font(res, FontWeight(it), variationSettings = FontVariation.Settings(FontVariation.weight(it))) }
)

val SpaceGrotesk = family(R.font.space_grotesk, 500, 600)
val Inter = family(R.font.inter, 400, 500, 600)
val JetBrainsMono = family(R.font.jetbrains_mono, 400)

private fun display(size: Int) = TextStyle(fontFamily = SpaceGrotesk, fontWeight = FontWeight.SemiBold, fontSize = size.sp, lineHeight = (size * 1.2f).sp, letterSpacing = (-0.01).em)
private fun body(size: Int, weight: Int = 400) = TextStyle(fontFamily = Inter, fontWeight = FontWeight(weight), fontSize = size.sp, lineHeight = (size * 1.45f).sp)

private val TYPE = Typography(
    displaySmall = display(34),
    headlineMedium = display(28),
    headlineSmall = display(24),
    titleLarge = display(20),
    titleMedium = body(16, 600),
    titleSmall = body(14, 600),
    bodyLarge = body(16),
    bodyMedium = body(14),
    bodySmall = body(13),
    labelLarge = body(14, 600),
    labelMedium = body(12, 500),
    labelSmall = body(11, 600).copy(letterSpacing = 0.08.em)
)

private val COLORS = darkColorScheme(
    primary = MaxColors.ember,
    onPrimary = MaxColors.ink,
    secondary = MaxColors.amber,
    onSecondary = MaxColors.ink,
    background = MaxColors.ink,
    onBackground = MaxColors.text,
    surface = MaxColors.ink,
    onSurface = MaxColors.text,
    surfaceVariant = MaxColors.menu,
    onSurfaceVariant = MaxColors.textSecondary,
    surfaceContainerLow = MaxColors.surface,
    surfaceContainer = MaxColors.menu,
    surfaceContainerHigh = MaxColors.menu,
    surfaceContainerHighest = Color(0xFF2A2E35),
    secondaryContainer = Color(0xFF3A2A1E),
    onSecondaryContainer = MaxColors.amber,
    outline = Color(0xFF5A5650),
    outlineVariant = MaxColors.hairline,
    error = MaxColors.error,
    onError = MaxColors.ink
)

private val SHAPES = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(24.dp)
)

@Composable
fun MaxTheme(content: @Composable () -> Unit) = MaterialTheme(colorScheme = COLORS, typography = TYPE, shapes = SHAPES, content = content)
