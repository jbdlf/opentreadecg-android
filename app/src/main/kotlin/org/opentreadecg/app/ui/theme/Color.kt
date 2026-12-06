package org.opentreadecg.app.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import org.opentreadecg.core.workout.HrZone

/** Colors with a fixed meaning across the app: emerald is ECG, sky blue is the treadmill. */
@Immutable
data class SignalColors(
    val ecg: Color,
    val treadmill: Color,
    val zone1: Color,
    val zone2: Color,
    val zone3: Color,
    val positive: Color,
    val caution: Color,
    val neutral: Color,
) {
    fun zone(zone: HrZone): Color = when (zone) {
        HrZone.Z1 -> zone1
        HrZone.Z2 -> zone2
        HrZone.Z3 -> zone3
    }
}

internal val LightSignalColors = SignalColors(
    ecg = Color(0xFF04724F),
    treadmill = Color(0xFF0A659C),
    zone1 = Color(0xFF0B7180),
    zone2 = Color(0xFF8F5600),
    zone3 = Color(0xFFBF3325),
    positive = Color(0xFF04724F),
    caution = Color(0xFF8F5600),
    neutral = Color(0xFF4B5B70),
)

internal val DarkSignalColors = SignalColors(
    ecg = Color(0xFF34D399),
    treadmill = Color(0xFF5CC8FA),
    zone1 = Color(0xFF3FD6D0),
    zone2 = Color(0xFFFBBF24),
    zone3 = Color(0xFFFF8073),
    positive = Color(0xFF34D399),
    caution = Color(0xFFFBBF24),
    neutral = Color(0xFFA3B3C7),
)

val LocalSignalColors = staticCompositionLocalOf { DarkSignalColors }

internal val LightColors = lightColorScheme(
    primary = Color(0xFF04724F),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD2F4E4),
    onPrimaryContainer = Color(0xFF033D2B),
    inversePrimary = Color(0xFF34D399),
    secondary = Color(0xFF0A659C),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFD9EDFB),
    onSecondaryContainer = Color(0xFF06334F),
    tertiary = Color(0xFF8F5600),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFECC7),
    onTertiaryContainer = Color(0xFF462A00),
    background = Color(0xFFF3F6FA),
    onBackground = Color(0xFF0E1A2B),
    surface = Color(0xFFF3F6FA),
    onSurface = Color(0xFF0E1A2B),
    surfaceVariant = Color(0xFFE1E8F0),
    onSurfaceVariant = Color(0xFF4B5B70),
    surfaceTint = Color(0xFF04724F),
    inverseSurface = Color(0xFF1B2A40),
    inverseOnSurface = Color(0xFFF3F6FA),
    error = Color(0xFFB42318),
    onError = Color.White,
    errorContainer = Color(0xFFFDE4E1),
    onErrorContainer = Color(0xFF5C120C),
    outline = Color(0xFF7A8A9E),
    outlineVariant = Color(0xFFD0DAE5),
    surfaceBright = Color.White,
    surfaceDim = Color(0xFFDCE4ED),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color.White,
    surfaceContainer = Color(0xFFEBF0F6),
    surfaceContainerHigh = Color(0xFFFAFCFE),
    surfaceContainerHighest = Color(0xFFE1E8F0),
)

internal val DarkColors = darkColorScheme(
    primary = Color(0xFF34D399),
    onPrimary = Color(0xFF03291D),
    primaryContainer = Color(0xFF0B4634),
    onPrimaryContainer = Color(0xFFBDF5DC),
    inversePrimary = Color(0xFF04724F),
    secondary = Color(0xFF5CC8FA),
    onSecondary = Color(0xFF04263A),
    secondaryContainer = Color(0xFF113C58),
    onSecondaryContainer = Color(0xFFD0ECFD),
    tertiary = Color(0xFFFBBF24),
    onTertiary = Color(0xFF352200),
    tertiaryContainer = Color(0xFF4B3508),
    onTertiaryContainer = Color(0xFFFFE7B3),
    background = Color(0xFF0B1320),
    onBackground = Color(0xFFEAF0F7),
    surface = Color(0xFF0B1320),
    onSurface = Color(0xFFEAF0F7),
    surfaceVariant = Color(0xFF22314A),
    onSurfaceVariant = Color(0xFFA3B3C7),
    surfaceTint = Color(0xFF34D399),
    inverseSurface = Color(0xFFEAF0F7),
    inverseOnSurface = Color(0xFF16233A),
    error = Color(0xFFFF8073),
    onError = Color(0xFF4A0B05),
    errorContainer = Color(0xFF5E1C16),
    onErrorContainer = Color(0xFFFFDAD5),
    outline = Color(0xFF6D7E95),
    outlineVariant = Color(0xFF27364D),
    surfaceBright = Color(0xFF27364D),
    surfaceDim = Color(0xFF080E18),
    surfaceContainerLowest = Color(0xFF080E18),
    surfaceContainerLow = Color(0xFF121D2E),
    surfaceContainer = Color(0xFF101A2A),
    surfaceContainerHigh = Color(0xFF192539),
    surfaceContainerHighest = Color(0xFF22314A),
)

/** Near-black and brighter text, readable at arm's length on a treadmill and cheap on OLED. */
internal val RecordingColors = DarkColors.copy(
    background = Color(0xFF03060B),
    onBackground = Color.White,
    surface = Color(0xFF03060B),
    onSurface = Color.White,
    onSurfaceVariant = Color(0xFFB8C5D6),
    surfaceContainerLow = Color(0xFF0D1624),
    surfaceContainer = Color(0xFF0D1624),
)
