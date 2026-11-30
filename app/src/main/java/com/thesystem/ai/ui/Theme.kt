package com.thesystem.ai.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Dark = darkColorScheme(
    primary = Color(0xFF8FA9FF), onPrimary = Color(0xFF0B1230), primaryContainer = Color(0xFF263463), onPrimaryContainer = Color(0xFFDCE3FF),
    secondary = Color(0xFF7FD6C2), tertiary = Color(0xFFFFB86B),
    background = Color(0xFF0E1116), onBackground = Color(0xFFE6E9EF),
    surface = Color(0xFF141922), onSurface = Color(0xFFE6E9EF),
    surfaceVariant = Color(0xFF1C2330), onSurfaceVariant = Color(0xFFA9B2C3),
    error = Color(0xFFFF6B6B), outline = Color(0xFF3A4457)
)
private val Light = lightColorScheme(
    primary = Color(0xFF3558D6), secondary = Color(0xFF0E8F77), tertiary = Color(0xFFB86100),
    background = Color(0xFFF6F7FB), surface = Color.White, surfaceVariant = Color(0xFFEAEDF5)
)

@Composable
fun SystemTheme(mode: String, content: @Composable () -> Unit) {
    val dark = when (mode) { "light" -> false; "system" -> isSystemInDarkTheme(); else -> true }
    MaterialTheme(colorScheme = if (dark) Dark else Light) {
        Surface(color = MaterialTheme.colorScheme.background, content = content)
    }
}
