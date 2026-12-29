package com.tftcoach.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// TFT Hextech Dark + Liquid Glass palette
val ObsidianBg = Color(0xFF0A0F1A)
val HextechSurface = Color(0xFF131C2E)
val HextechSurfaceElevated = Color(0xFF1C2942)
val HextechGold = Color(0xFFE6B85C)
val ArcaneCyan = Color(0xFF38BDF8)
val EmeraldSuccess = Color(0xFF10B981)
val CrimsonAlert = Color(0xFFF43F5E)
val AmberScout = Color(0xFFF59E0B)
val TextPrimary = Color(0xFFF1F5F9)
val TextSecondary = Color(0xFF94A3B8)
val GlassSurface = Color(0xBD0D1524)
val GlassBorderLight = Color(0x52FFFFFF)
val GlassBorderSubtle = Color(0x1EFFFFFF)

private val TftDarkColorScheme = darkColorScheme(
    primary = HextechGold,
    onPrimary = Color(0xFF1C1404),
    primaryContainer = Color(0xFF3D2E0F),
    onPrimaryContainer = Color(0xFFFFE5A8),
    secondary = ArcaneCyan,
    onSecondary = Color(0xFF042233),
    secondaryContainer = Color(0xFF10354A),
    onSecondaryContainer = Color(0xFFBAE6FD),
    tertiary = EmeraldSuccess,
    onTertiary = Color(0xFF03261B),
    background = ObsidianBg,
    onBackground = TextPrimary,
    surface = HextechSurface,
    onSurface = TextPrimary,
    surfaceVariant = HextechSurfaceElevated,
    onSurfaceVariant = TextSecondary,
    error = CrimsonAlert,
    onError = Color.White,
    outline = Color(0xFF334155)
)

@Composable
fun TftCoachTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = TftDarkColorScheme,
        content = content
    )
}
