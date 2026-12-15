package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val QuantDarkColorScheme = darkColorScheme(
    primary = ElectricCyan,
    onPrimary = ObsidianBg,
    primaryContainer = ElectricCyanDim,
    onPrimaryContainer = ElectricCyan,
    secondary = BullishEmerald,
    onSecondary = ObsidianBg,
    secondaryContainer = BullishEmeraldDim,
    onSecondaryContainer = BullishText,
    tertiary = CautionAmber,
    onTertiary = ObsidianBg,
    tertiaryContainer = CautionAmberDim,
    onTertiaryContainer = CautionAmber,
    error = BearishCrimson,
    onError = TextPrimary,
    errorContainer = BearishCrimsonDim,
    onErrorContainer = BearishText,
    background = ObsidianBg,
    onBackground = TextPrimary,
    surface = TerminalPanel,
    onSurface = TextPrimary,
    surfaceVariant = TerminalCard,
    onSurfaceVariant = TextSecondary,
    surfaceContainerLowest = ObsidianBg,
    surfaceContainerLow = TerminalPanel,
    surfaceContainer = TerminalCard,
    surfaceContainerHigh = TerminalCardElevated,
    outline = TerminalBorder,
    outlineVariant = TerminalGridLine
)

val QuantShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(24.dp)
)

@Composable
fun QuantPulseTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = QuantDarkColorScheme,
        typography = QuantTypography,
        shapes = QuantShapes,
        content = content
    )
}
