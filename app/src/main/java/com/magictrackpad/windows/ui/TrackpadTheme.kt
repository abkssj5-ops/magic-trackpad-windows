package com.magictrackpad.windows.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val MagicDarkColorScheme = darkColorScheme(
    primary = Color(0xFF4C9AFF),
    onPrimary = Color(0xFF041428),
    secondary = Color(0xFF34D399),
    background = Color(0xFF090A0D),
    surface = Color(0xFF13161D),
    surfaceVariant = Color(0xFF1E222D),
    onBackground = Color(0xFFF3F4F6),
    onSurface = Color(0xFFF3F4F6),
    onSurfaceVariant = Color(0xFF9CA3AF)
)

@Composable
fun MagicTrackpadTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = MagicDarkColorScheme,
        content = content
    )
}
