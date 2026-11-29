package io.github.acrylicus.bettersuspend.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// The launcher icon's colours: a warm moon on a night-blue square.
private val Moon = Color(0xFFF2C14E)
private val Night = Color(0xFF1B2A41)

private val Dark = darkColorScheme(
    primary = Moon,
    onPrimary = Color(0xFF3A2A00),
    primaryContainer = Color(0xFF4F3D0B),
    onPrimaryContainer = Color(0xFFFFE08F),
    secondary = Color(0xFF9FC4FF),
    onSecondary = Color(0xFF00315F),
    secondaryContainer = Color(0xFF233A5A),
    onSecondaryContainer = Color(0xFFD3E4FF),
    tertiary = Color(0xFF7FD8B6),
    onTertiary = Color(0xFF003828),
    tertiaryContainer = Color(0xFF13403A),
    onTertiaryContainer = Color(0xFF9CF5D1),
    error = Color(0xFFFFB4AB),
    errorContainer = Color(0xFF5C1A16),
    onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF0D131D),
    onBackground = Color(0xFFE2E6EE),
    surface = Color(0xFF0D131D),
    onSurface = Color(0xFFE2E6EE),
    surfaceVariant = Color(0xFF2A3342),
    onSurfaceVariant = Color(0xFFB9C2D2),
    surfaceContainerLowest = Color(0xFF090E16),
    surfaceContainerLow = Color(0xFF131B27),
    surfaceContainer = Color(0xFF17202D),
    surfaceContainerHigh = Color(0xFF1E2836),
    surfaceContainerHighest = Color(0xFF263141),
    outline = Color(0xFF838D9E),
    outlineVariant = Color(0xFF384252),
)

private val Light = lightColorScheme(
    primary = Color(0xFF775A00),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFDF95),
    onPrimaryContainer = Color(0xFF251A00),
    secondary = Night,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFD5E3FF),
    onSecondaryContainer = Color(0xFF0D1C30),
    tertiary = Color(0xFF006B53),
    tertiaryContainer = Color(0xFFA7F2D3),
    onTertiaryContainer = Color(0xFF002118),
    background = Color(0xFFF7F8FB),
    surface = Color(0xFFF7F8FB),
    surfaceContainerLow = Color(0xFFF1F3F8),
    surfaceContainer = Color(0xFFEBEEF4),
    surfaceContainerHigh = Color(0xFFE5E8EF),
    surfaceContainerHighest = Color(0xFFDFE3EA),
)

private val Type = Typography().run {
    copy(
        headlineSmall = headlineSmall.copy(fontWeight = FontWeight.SemiBold),
        titleLarge = titleLarge.copy(fontWeight = FontWeight.SemiBold),
        titleMedium = titleMedium.copy(fontWeight = FontWeight.SemiBold),
        labelLarge = labelLarge.copy(fontWeight = FontWeight.SemiBold),
        displaySmall = TextStyle(fontSize = 32.sp, lineHeight = 38.sp, fontWeight = FontWeight.SemiBold),
    )
}

@Composable
fun BetterSuspendTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) Dark else Light,
        typography = Type,
        shapes = Shapes(
            small = RoundedCornerShape(10.dp), medium = RoundedCornerShape(16.dp),
            large = RoundedCornerShape(24.dp), extraLarge = RoundedCornerShape(28.dp)
        ),
        content = content
    )
}
