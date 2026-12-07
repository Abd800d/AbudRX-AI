package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val LightColorScheme = lightColorScheme(
    primary = Navy900,
    onPrimary = ClinicalWhite,
    primaryContainer = Turquoise50,
    onPrimaryContainer = Navy900,
    secondary = Turquoise600,
    onSecondary = ClinicalWhite,
    secondaryContainer = Turquoise100,
    onSecondaryContainer = Navy900,
    tertiary = Turquoise700,
    onTertiary = ClinicalWhite,
    background = ClinicalSurface,
    onBackground = SlateText,
    surface = ClinicalWhite,
    onSurface = SlateText,
    surfaceVariant = ClinicalSurfaceVariant,
    onSurfaceVariant = SlateMuted,
    outline = OutlineLight,
    error = CriticalRed,
    onError = ClinicalWhite,
    errorContainer = CriticalRedBg,
    onErrorContainer = CriticalRed,
)

private val DarkColorScheme = darkColorScheme(
    primary = Turquoise300,
    onPrimary = Navy950,
    primaryContainer = Navy700,
    onPrimaryContainer = Turquoise100,
    secondary = Turquoise500,
    onSecondary = Navy950,
    secondaryContainer = Navy800,
    onSecondaryContainer = Turquoise300,
    tertiary = Turquoise100,
    onTertiary = Navy950,
    background = Navy950,
    onBackground = ClinicalWhite,
    surface = Navy900,
    onSurface = ClinicalWhite,
    surfaceVariant = Navy800,
    onSurfaceVariant = Turquoise100,
    outline = OutlineDark,
    error = CriticalRed,
    onError = ClinicalWhite,
    errorContainer = Color(0xFF450A0A),
    onErrorContainer = CriticalRedBg,
)

private val AbudRxShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun AbudRxTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    isArabic: Boolean = false,
    content: @Composable () -> Unit,
) {
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme
    MaterialTheme(
        colorScheme = colorScheme,
        typography = abudRxTypography(isArabic),
        shapes = AbudRxShapes,
        content = content,
    )
}
