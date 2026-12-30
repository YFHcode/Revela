package com.revela.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// One accent on warm neutrals. Charts use primary for what a card is about and
// outlineVariant for everything it is compared with.
private val LightColors = lightColorScheme(
    primary = Color(0xFF1F6F63),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD5EAE4),
    onPrimaryContainer = Color(0xFF0B3B33),
    secondary = Color(0xFF4A5F5B),
    secondaryContainer = Color(0xFFD5EAE4),
    onSecondaryContainer = Color(0xFF0B3B33),
    background = Color(0xFFF6F4EE),
    onBackground = Color(0xFF1A2322),
    surface = Color(0xFFF6F4EE),
    onSurface = Color(0xFF1A2322),
    onSurfaceVariant = Color(0xFF56625F),
    surfaceContainer = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFFFFFF),
    surfaceContainerHigh = Color(0xFFFFFFFF),
    surfaceContainerHighest = Color(0xFFFFFFFF),
    outline = Color(0xFF84908D),
    outlineVariant = Color(0xFFC7D0CC),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF74CDBB),
    onPrimary = Color(0xFF00382F),
    primaryContainer = Color(0xFF1E4A42),
    onPrimaryContainer = Color(0xFFC4EDE3),
    secondary = Color(0xFFB1C7C1),
    secondaryContainer = Color(0xFF1E4A42),
    onSecondaryContainer = Color(0xFFC4EDE3),
    background = Color(0xFF111718),
    onBackground = Color(0xFFE4E9E7),
    surface = Color(0xFF111718),
    onSurface = Color(0xFFE4E9E7),
    onSurfaceVariant = Color(0xFFA5B1AE),
    surfaceContainer = Color(0xFF1B2324),
    surfaceContainerLow = Color(0xFF1B2324),
    surfaceContainerHigh = Color(0xFF232C2D),
    surfaceContainerHighest = Color(0xFF1B2324),
    outline = Color(0xFF75817E),
    outlineVariant = Color(0xFF3D4B49),
)

private val RevelaTypography = Typography().let {
    it.copy(
        displayMedium = it.displayMedium.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-1).sp),
        headlineMedium = it.headlineMedium.copy(fontWeight = FontWeight.SemiBold),
        titleLarge = it.titleLarge.copy(fontWeight = FontWeight.SemiBold),
        titleMedium = it.titleMedium.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
    )
}

@Composable
fun RevelaTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        typography = RevelaTypography,
        shapes = Shapes(medium = RoundedCornerShape(20.dp)),
        content = content,
    )
}
