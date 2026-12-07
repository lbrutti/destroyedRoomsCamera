package com.destroyedrooms.camera.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// Colours carried over from the web version's stylesheet.
private val LightColors = lightColorScheme(
    primary = Color(0xFF0D6EFD),
    onPrimary = Color.White,
    secondary = Color(0xFF198754),
    background = Color(0xFFF8F9FA),
    surface = Color(0xFFF8F9FA),
    onBackground = Color(0xFF212529),
    onSurface = Color(0xFF212529),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF0EA5A1),
    onPrimary = Color(0xFF061018),
    secondary = Color(0xFF10B981),
    background = Color(0xFF0F1720),
    surface = Color(0xFF0F1720),
    surfaceContainer = Color(0xFF071018),
    onBackground = Color(0xFFE6EEF8),
    onSurface = Color(0xFFE6EEF8),
    onSurfaceVariant = Color(0xFFCFE6FF),
)

@Composable
fun AppTheme(dark: Boolean, content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (dark) DarkColors else LightColors, content = content)
}
