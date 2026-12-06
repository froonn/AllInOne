package org.froonn.all_in_one.core.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

// Fallback Precision Graphite + Cobalt palette (used when Dynamic Color is disabled)
val FallbackLightColorScheme = lightColorScheme(
    primary = Color(0xFF1E56C5),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFDAE3FF),
    onPrimaryContainer = Color(0xFF001848),
    secondary = Color(0xFF535E75),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFD7E2FD),
    onSecondaryContainer = Color(0xFF101B2F),
    tertiary = Color(0xFF2C6B59),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFB1F1DC),
    onTertiaryContainer = Color(0xFF002117),
    background = Color(0xFFF7F8FC),
    onBackground = Color(0xFF171A21),
    surface = Color(0xFFF7F8FC),
    onSurface = Color(0xFF171A21),
    surfaceVariant = Color(0xFFE3E7F0),
    onSurfaceVariant = Color(0xFF474E5D),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF1F3F9),
    surfaceContainer = Color(0xFFEBEEF5),
    surfaceContainerHigh = Color(0xFFE4E8F1),
    surfaceContainerHighest = Color(0xFFDDE2EC),
    outline = Color(0xFF757D8F),
    outlineVariant = Color(0xFFC5CBD8),
)

val FallbackDarkColorScheme = darkColorScheme(
    primary = Color(0xFFA9C3FF),
    onPrimary = Color(0xFF002B75),
    primaryContainer = Color(0xFF0B3FA3),
    onPrimaryContainer = Color(0xFFDAE3FF),
    secondary = Color(0xFFBBC6E0),
    onSecondary = Color(0xFF253045),
    secondaryContainer = Color(0xFF3B475C),
    onSecondaryContainer = Color(0xFFD7E2FD),
    tertiary = Color(0xFF95D5C0),
    onTertiary = Color(0xFF00382B),
    tertiaryContainer = Color(0xFF0F5141),
    onTertiaryContainer = Color(0xFFB1F1DC),
    background = Color(0xFF0D1016),
    onBackground = Color(0xFFE4E7EE),
    surface = Color(0xFF0D1016),
    onSurface = Color(0xFFE4E7EE),
    surfaceVariant = Color(0xFF222733),
    onSurfaceVariant = Color(0xFFA7B0C0),
    surfaceContainerLowest = Color(0xFF080A0E),
    surfaceContainerLow = Color(0xFF131720),
    surfaceContainer = Color(0xFF191E29),
    surfaceContainerHigh = Color(0xFF212735),
    surfaceContainerHighest = Color(0xFF2A3142),
    outline = Color(0xFF717A8C),
    outlineVariant = Color(0xFF333B4C),
)

fun ColorScheme.withAmoledBlack(): ColorScheme = copy(
    background = Color.Black,
    surface = Color.Black,
    surfaceContainerLowest = Color.Black,
    surfaceContainerLow = Color(0xFF101318),
    surfaceContainer = Color(0xFF161A22),
    surfaceContainerHigh = Color(0xFF1F2430),
    surfaceContainerHighest = Color(0xFF282F3E),
)
