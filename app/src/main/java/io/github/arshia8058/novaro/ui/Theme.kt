package io.github.arshia8058.novaro.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * Ordinary Material 3 theme: light by default, follows the system dark
 * setting, one plain green primary used for main actions only.
 */
private val LightColors = lightColorScheme(
    primary = Color(0xFF1B873B),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD9EFDD),
    onPrimaryContainer = Color(0xFF0B3D1A),
    secondary = Color(0xFF4C6353),
    onSecondary = Color.White,
    tertiary = Color(0xFF8A5A00),
    onTertiary = Color.White,
    background = Color.White,
    onBackground = Color(0xFF1A1D1A),
    surface = Color.White,
    onSurface = Color(0xFF1A1D1A),
    surfaceVariant = Color(0xFFE8ECE8),
    onSurfaceVariant = Color(0xFF5A655C),
    surfaceContainerLow = Color(0xFFF4F6F4),
    outline = Color(0xFFC3CCC4),
    error = Color(0xFFB3261E),
    onError = Color.White,
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF5CC97E),
    onPrimary = Color(0xFF06280F),
    primaryContainer = Color(0xFF14532A),
    onPrimaryContainer = Color(0xFFC4EED0),
    secondary = Color(0xFFB3CCB9),
    onSecondary = Color(0xFF1E3524),
    tertiary = Color(0xFFE8B34B),
    onTertiary = Color(0xFF3A2A00),
    background = Color(0xFF111411),
    onBackground = Color(0xFFE6EAE6),
    surface = Color(0xFF111411),
    onSurface = Color(0xFFE6EAE6),
    surfaceVariant = Color(0xFF2A2F2A),
    onSurfaceVariant = Color(0xFFA9B3AA),
    surfaceContainerLow = Color(0xFF1B1F1B),
    outline = Color(0xFF3A403A),
    error = Color(0xFFFF8A80),
    onError = Color(0xFF3A0A06),
)

private val NovaroShapes = Shapes(
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
)

@Composable
fun NovaroTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors,
        shapes = NovaroShapes,
        content = content,
    )
}
