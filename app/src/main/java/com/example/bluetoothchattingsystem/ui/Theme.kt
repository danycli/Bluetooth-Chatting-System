package com.example.bluetoothchattingsystem.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.bluetoothchattingsystem.data.ThemeMode

/** Colours with a fixed meaning: mint is in reach, amber is waiting, coral is live or destructive. */
@Immutable
data class Tones(
    val dark: Boolean,
    val bubbleMine: Color,
    val onBubbleMine: Color,
    val bubbleTheirs: Color,
    val inReach: Color,
    val waiting: Color,
    val waitingSoft: Color,
    val live: Color,
    val radarLine: Color
)

private val LightTones = Tones(
    dark = false,
    bubbleMine = Color(0xFF00736B), onBubbleMine = Color.White, bubbleTheirs = Color.White,
    inReach = Color(0xFF00A08F), waiting = Color(0xFF875300), waitingSoft = Color(0xFFFFEFD2),
    live = Color(0xFFC73A2E), radarLine = Color(0xFFBBD6D1)
)
private val DarkTones = Tones(
    dark = true,
    bubbleMine = Color(0xFF0D5850), onBubbleMine = Color(0xFFEAFFFB), bubbleTheirs = Color(0xFF1A2B28),
    inReach = Color(0xFF2FDBBD), waiting = Color(0xFFFFC662), waitingSoft = Color(0xFF3A2C0E),
    live = Color(0xFFFF8D7E), radarLine = Color(0xFF24443E)
)

val LocalTones = staticCompositionLocalOf { LightTones }
val MaterialTheme.tones: Tones
    @Composable get() = LocalTones.current

private val Light = lightColorScheme(
    primary = Color(0xFF00736B), onPrimary = Color.White,
    primaryContainer = Color(0xFFCDEFE9), onPrimaryContainer = Color(0xFF00332E),
    secondary = Color(0xFF3F625C), onSecondary = Color.White,
    secondaryContainer = Color(0xFFD5EAE6), onSecondaryContainer = Color(0xFF0B2925),
    background = Color(0xFFF5F9F8), onBackground = Color(0xFF0C1F1C),
    surface = Color(0xFFF5F9F8), onSurface = Color(0xFF0C1F1C),
    surfaceVariant = Color(0xFFE4EEEC), onSurfaceVariant = Color(0xFF50625E),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color.White,
    surfaceContainer = Color(0xFFECF3F1), surfaceContainerHigh = Color(0xFFE4EEEC), surfaceContainerHighest = Color(0xFFDBE7E4),
    outline = Color(0xFF7A8E89), outlineVariant = Color(0xFFD3E0DD),
    error = Color(0xFFB9352A), onError = Color.White, errorContainer = Color(0xFFFFE3DF), onErrorContainer = Color(0xFF5E130C),
    inverseSurface = Color(0xFF12302B), inverseOnSurface = Color(0xFFE4F1EE), inversePrimary = Color(0xFF5CE8CF)
)
private val Dark = darkColorScheme(
    primary = Color(0xFF2FDBBD), onPrimary = Color(0xFF00302A),
    primaryContainer = Color(0xFF0D4A43), onPrimaryContainer = Color(0xFFBDF7EB),
    secondary = Color(0xFFA5CCC4), onSecondary = Color(0xFF10312C),
    secondaryContainer = Color(0xFF1F3F39), onSecondaryContainer = Color(0xFFCDEBE5),
    background = Color(0xFF0A1412), onBackground = Color(0xFFE4F1EE),
    surface = Color(0xFF0A1412), onSurface = Color(0xFFE4F1EE),
    surfaceVariant = Color(0xFF1B2D29), onSurfaceVariant = Color(0xFF9AAFAA),
    surfaceContainerLowest = Color(0xFF0E1A18), surfaceContainerLow = Color(0xFF12201D),
    surfaceContainer = Color(0xFF14241F), surfaceContainerHigh = Color(0xFF1B2D29), surfaceContainerHighest = Color(0xFF233834),
    outline = Color(0xFF6D837E), outlineVariant = Color(0xFF243733),
    error = Color(0xFFFF8D7E), onError = Color(0xFF4E0D06), errorContainer = Color(0xFF52201A), onErrorContainer = Color(0xFFFFDAD4),
    inverseSurface = Color(0xFFE4F1EE), inverseOnSurface = Color(0xFF12201D), inversePrimary = Color(0xFF00736B)
)

private val Type = Typography().run {
    copy(
        headlineLarge = headlineLarge.copy(fontSize = 32.sp, lineHeight = 38.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.6).sp),
        headlineMedium = headlineMedium.copy(fontSize = 26.sp, lineHeight = 32.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.4).sp),
        titleLarge = titleLarge.copy(fontSize = 20.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.2).sp),
        titleMedium = titleMedium.copy(fontSize = 16.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
        titleSmall = titleSmall.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
        bodyLarge = bodyLarge.copy(fontSize = 16.sp, lineHeight = 22.sp, letterSpacing = 0.sp),
        bodyMedium = bodyMedium.copy(letterSpacing = 0.sp),
        bodySmall = bodySmall.copy(letterSpacing = 0.1.sp)
    )
}

/** Digits that line up: safety numbers, timers. */
val MonoNumber = TextStyle(fontFeatureSettings = "tnum", fontWeight = FontWeight.Medium, letterSpacing = 1.sp)

@Composable
fun BChatTheme(mode: ThemeMode, content: @Composable () -> Unit) {
    val dark = when (mode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    CompositionLocalProvider(LocalTones provides if (dark) DarkTones else LightTones) {
        MaterialTheme(
            colorScheme = if (dark) Dark else Light,
            typography = Type,
            shapes = Shapes(small = RoundedCornerShape(10.dp), medium = RoundedCornerShape(16.dp), large = RoundedCornerShape(24.dp))
        ) {
            CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground, content = content)
        }
    }
}
