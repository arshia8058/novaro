package io.github.arshia8058.novaro.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Premium Dark + Neon Green, kept tasteful: near-black green-tinted surfaces,
 * one neon accent, no gradients or glow effects. Reads like a normal polished
 * consumer app.
 */
object NovaroColors {
    val Background = Color(0xFF0A0F0D)
    val Surface = Color(0xFF141A17)
    val SurfaceVariant = Color(0xFF1C2420)
    val Outline = Color(0xFF2A3530)
    val Neon = Color(0xFF2EE66B)
    val NeonDim = Color(0xFF1B8F43)
    val OnNeon = Color(0xFF04150A)
    val TextPrimary = Color(0xFFF2F5F3)
    val TextSecondary = Color(0xFF9DB0A5)
    val Error = Color(0xFFFF6B6B)
    val Warning = Color(0xFFFFC24B)
}

private val NovaroColorScheme = darkColorScheme(
    primary = NovaroColors.Neon,
    onPrimary = NovaroColors.OnNeon,
    primaryContainer = Color(0xFF12351F),
    onPrimaryContainer = Color(0xFFB9F5CB),
    secondary = NovaroColors.TextSecondary,
    onSecondary = NovaroColors.Background,
    background = NovaroColors.Background,
    onBackground = NovaroColors.TextPrimary,
    surface = NovaroColors.Surface,
    onSurface = NovaroColors.TextPrimary,
    surfaceVariant = NovaroColors.SurfaceVariant,
    onSurfaceVariant = NovaroColors.TextSecondary,
    outline = NovaroColors.Outline,
    error = NovaroColors.Error,
    onError = Color(0xFF2B0606),
)

private val NovaroTypography = Typography(
    headlineMedium = TextStyle(fontSize = 28.sp, fontWeight = FontWeight.Bold, lineHeight = 34.sp),
    titleLarge = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.Bold, lineHeight = 28.sp),
    titleMedium = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.SemiBold, lineHeight = 23.sp),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 23.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 17.sp),
    labelLarge = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
)

private val NovaroShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
)

@Composable
fun NovaroTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = NovaroColorScheme,
        typography = NovaroTypography,
        shapes = NovaroShapes,
        content = content,
    )
}
