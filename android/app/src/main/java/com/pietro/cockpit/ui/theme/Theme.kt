package com.pietro.cockpit.ui.theme

import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.pietro.cockpit.R

@OptIn(ExperimentalTextApi::class)
private fun flex(weight: Int, width: Float = 100f, optical: Float = 18f) = Font(
    R.font.google_sans_flex, FontWeight(weight),
    variationSettings = FontVariation.Settings(
        FontVariation.weight(weight), FontVariation.width(width), FontVariation.Setting("opsz", optical),
    ),
)

internal val FlexText = FontFamily(flex(500), flex(600), flex(700), flex(800))
/** Narrow and heavy, for the giant figures only. */
private val FlexFigures = FontFamily(flex(800, 78f, 144f))
private const val TABULAR = "tnum"

private fun text(size: Int, weight: Int, line: Int = size * 5 / 4) =
    TextStyle(fontFamily = FlexText, fontWeight = FontWeight(weight), fontSize = size.sp, lineHeight = line.sp, fontFeatureSettings = TABULAR)

private fun figures(size: Int) = TextStyle(
    fontFamily = FlexFigures, fontWeight = FontWeight(800), fontSize = size.sp, lineHeight = size.sp,
    letterSpacing = (-0.033).em, fontFeatureSettings = TABULAR,
)

private val Type = Typography(
    displayLarge = figures(112),
    displayMedium = figures(64),
    displaySmall = figures(44),
    headlineMedium = text(28, 800),
    titleLarge = text(26, 800),
    titleMedium = text(18, 700),
    bodyLarge = text(17, 600, 23),
    bodyMedium = text(15, 500, 21),
    labelLarge = text(16, 700),
    labelMedium = text(14, 500, 18),
)

/** The app is always dark: the colours are made for a black background. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun CockpitTheme(content: @Composable () -> Unit) = MaterialExpressiveTheme(
    colorScheme = darkColorScheme(
        primary = Color.White, onPrimary = CockpitTokens.Night,
        background = Color.Black, onBackground = Color.White,
        surface = Color.Black, onSurface = Color.White, onSurfaceVariant = CockpitTokens.InkSecondary,
        surfaceContainer = CockpitTokens.Surface1, surfaceContainerLow = CockpitTokens.Surface1,
        surfaceContainerHigh = CockpitTokens.Surface2, surfaceContainerHighest = CockpitTokens.Surface2,
        secondaryContainer = CockpitTokens.Surface2, onSecondaryContainer = Color.White,
        outline = CockpitTokens.InkDim, outlineVariant = CockpitTokens.Hairline,
        error = CockpitTokens.AccentCrimson, onError = CockpitTokens.Night,
    ),
    motionScheme = MotionScheme.expressive(),
    typography = Type,
) {
    CompositionLocalProvider(
        LocalContentColor provides Color.White,
        // No line height here: the screens set their own sizes on top of it
        LocalTextStyle provides TextStyle(fontFamily = FlexText, fontWeight = FontWeight.Medium, fontFeatureSettings = TABULAR),
        content = content,
    )
}
