package org.opentreadecg.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val base = Typography()

private val AppTypography = Typography(
    headlineMedium = base.headlineMedium.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.3).sp),
    headlineSmall = base.headlineSmall.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.2).sp),
    titleLarge = base.titleLarge.copy(fontWeight = FontWeight.SemiBold),
    titleMedium = base.titleMedium.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
    titleSmall = base.titleSmall.copy(fontWeight = FontWeight.SemiBold),
    bodyMedium = base.bodyMedium.copy(letterSpacing = 0.1.sp),
)

private val AppShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

/** Fixed-width digits, so a changing value never shifts sideways. */
fun TextStyle.tabular(): TextStyle = copy(fontFeatureSettings = "tnum")

/** Styles for measured values. All of them use tabular digits. */
object Readout {
    private val number = TextStyle(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.5).sp).tabular()
    val hero = number.copy(fontSize = 104.sp, lineHeight = 108.sp, letterSpacing = (-3).sp)
    val extraLarge = number.copy(fontSize = 64.sp, lineHeight = 70.sp, letterSpacing = (-2).sp)
    val large = number.copy(fontSize = 48.sp, lineHeight = 52.sp, letterSpacing = (-1).sp)
    val medium = number.copy(fontSize = 36.sp, lineHeight = 40.sp)
    val small = number.copy(fontSize = 24.sp, lineHeight = 28.sp)
}

@Composable
fun OpenTreadEcgTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalSignalColors provides if (darkTheme) DarkSignalColors else LightSignalColors) {
        MaterialTheme(if (darkTheme) DarkColors else LightColors, AppShapes, AppTypography, content)
    }
}

/** Always dark and high contrast, whatever the system theme. */
@Composable
fun RecordingTheme(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalSignalColors provides DarkSignalColors) {
        MaterialTheme(RecordingColors, AppShapes, AppTypography, content)
    }
}
