package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import com.example.model.ThemeMode

private val LightColorScheme = lightColorScheme(
    primary = LightPrimary,
    onPrimary = LightOnPrimary,
    primaryContainer = LightPrimaryContainer,
    onPrimaryContainer = LightOnPrimaryContainer,
    secondary = LightSecondary,
    onSecondary = LightOnSecondary,
    secondaryContainer = LightSecondaryContainer,
    onSecondaryContainer = LightOnSecondaryContainer,
    background = LightBackground,
    onBackground = LightOnBackground,
    surface = LightSurface,
    onSurface = LightOnSurface,
    surfaceVariant = LightSurfaceVariant,
    onSurfaceVariant = LightOnSurfaceVariant,
    surfaceContainer = LightSurfaceContainer,
    outline = LightOutline,
    outlineVariant = LightOutlineVariant,
    error = LightError,
    onError = LightOnError,
    errorContainer = LightErrorContainer,
    onErrorContainer = LightOnErrorContainer
)

private val DarkColorScheme = darkColorScheme(
    primary = DarkPrimary,
    onPrimary = DarkOnPrimary,
    primaryContainer = DarkPrimaryContainer,
    onPrimaryContainer = DarkOnPrimaryContainer,
    secondary = DarkSecondary,
    onSecondary = DarkOnSecondary,
    secondaryContainer = DarkSecondaryContainer,
    onSecondaryContainer = DarkOnSecondaryContainer,
    background = DarkBackground,
    onBackground = DarkOnBackground,
    surface = DarkSurface,
    onSurface = DarkOnSurface,
    surfaceVariant = DarkSurfaceVariant,
    onSurfaceVariant = DarkOnSurfaceVariant,
    surfaceContainer = DarkSurfaceContainer,
    outline = DarkOutline,
    outlineVariant = DarkOutlineVariant,
    error = DarkError,
    onError = DarkOnError,
    errorContainer = DarkErrorContainer,
    onErrorContainer = DarkOnErrorContainer
)

@Immutable
data class ProxyTunnelExtendedColors(
    val isDark: Boolean,
    val statusConnected: Color,
    val statusWarning: Color,
    val chartDownload: Color,
    val chartUpload: Color,
    val logSurface: Color,
    val logText: Color,
    val logTimestamp: Color,
    val gridLine: Color
)

private val LightExtendedColors = ProxyTunnelExtendedColors(
    isDark = false,
    statusConnected = StatusConnectedLight,
    statusWarning = StatusWarningLight,
    chartDownload = ChartDownloadLight,
    chartUpload = ChartUploadLight,
    logSurface = Color(0xFFF1F5F9),
    logText = Color(0xFF0F172A),
    logTimestamp = Color(0xFF475569),
    gridLine = Color(0xFFE2E8F0)
)

private val DarkExtendedColors = ProxyTunnelExtendedColors(
    isDark = true,
    statusConnected = StatusConnectedDark,
    statusWarning = StatusWarningDark,
    chartDownload = ChartDownloadDark,
    chartUpload = ChartUploadDark,
    logSurface = Color(0xFF0A0F1C),
    logText = Color(0xFFE2E8F0),
    logTimestamp = Color(0xFF94A3B8),
    gridLine = Color(0xFF1E293B)
)

val LocalExtendedColors = staticCompositionLocalOf { LightExtendedColors }

@Composable
fun ProxyTunnelTheme(
    themeMode: ThemeMode,
    content: @Composable () -> Unit
) {
    val isDark = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val colorScheme = if (isDark) DarkColorScheme else LightColorScheme
    val extendedColors = if (isDark) DarkExtendedColors else LightExtendedColors

    CompositionLocalProvider(LocalExtendedColors provides extendedColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = ProxyTunnelTypography,
            content = content
        )
    }
}
