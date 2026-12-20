package com.jingshibang.crawler.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * Duolingo-inspired Clean Light Design Tokens.
 */
object DuoPalette {
    val Green = Color(0xFF58CC02)
    val GreenDark = Color(0xFF58A700)
    val GreenLight = Color(0xFFD7FFB8)
    val GreenText = Color(0xFF46A302)

    val Red = Color(0xFFFF4B4B)
    val RedDark = Color(0xFFEA2B2B)
    val RedLight = Color(0xFFFFDFE0)
    val RedText = Color(0xFFEA2B2B)

    val Blue = Color(0xFF1CB0F6)
    val BlueDark = Color(0xFF1899D6)
    val BlueLight = Color(0xFFDDF4FF)

    val Orange = Color(0xFFFF9600)
    val OrangeDark = Color(0xFFE58700)
    val OrangeLight = Color(0xFFFFF3DC)

    val Yellow = Color(0xFFFFC800)
    val YellowDark = Color(0xFFE5A500)
    val YellowLight = Color(0xFFFFF8D6)

    val Purple = Color(0xFFCE82FF)
    val PurpleDark = Color(0xFFA560E8)
    val PurpleLight = Color(0xFFF3E5FF)

    val White = Color(0xFFFFFFFF)
    val Gray50 = Color(0xFFFAFAFA)
    val Gray100 = Color(0xFFF5F6F8)
    val Gray200 = Color(0xFFE5E5E5)
    val Gray300 = Color(0xFFAFAFAF)
    val Gray400 = Color(0xFF777777)
    val Gray500 = Color(0xFF3C3C3C)
}

private val DuoLightColors = lightColorScheme(
    primary = DuoPalette.Green,
    onPrimary = DuoPalette.White,
    primaryContainer = DuoPalette.GreenLight,
    onPrimaryContainer = DuoPalette.GreenText,
    secondary = DuoPalette.Blue,
    onSecondary = DuoPalette.White,
    secondaryContainer = DuoPalette.BlueLight,
    onSecondaryContainer = DuoPalette.BlueDark,
    tertiary = DuoPalette.Orange,
    onTertiary = DuoPalette.White,
    tertiaryContainer = DuoPalette.GreenLight,
    onTertiaryContainer = DuoPalette.GreenText,
    background = DuoPalette.White,
    onBackground = DuoPalette.Gray500,
    surface = DuoPalette.White,
    onSurface = DuoPalette.Gray500,
    surfaceVariant = DuoPalette.Gray100,
    onSurfaceVariant = DuoPalette.Gray400,
    surfaceContainerLowest = DuoPalette.White,
    surfaceContainerLow = DuoPalette.Gray50,
    surfaceContainer = DuoPalette.Gray100,
    surfaceContainerHigh = DuoPalette.Gray100,
    surfaceContainerHighest = DuoPalette.Gray200,
    outline = DuoPalette.Gray200,
    outlineVariant = DuoPalette.Gray200,
    error = DuoPalette.Red,
    onError = DuoPalette.White,
    errorContainer = DuoPalette.RedLight,
    onErrorContainer = DuoPalette.RedText,
    inverseSurface = DuoPalette.Gray500,
    inverseOnSurface = DuoPalette.White,
    inversePrimary = DuoPalette.Green,
)

private val DuoTypography = Typography(
    headlineSmall = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.ExtraBold),
    titleLarge = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.ExtraBold),
    titleMedium = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.ExtraBold),
    titleSmall = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.ExtraBold),
    bodyLarge = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontSize = 14.5.sp, fontWeight = FontWeight.Medium, lineHeight = 21.sp),
    bodySmall = TextStyle(fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, lineHeight = 18.sp),
    labelLarge = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.ExtraBold),
    labelMedium = TextStyle(fontSize = 12.5.sp, fontWeight = FontWeight.Bold),
    labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Bold),
)

@Composable
fun JingshibangTheme(
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = DuoLightColors,
        typography = DuoTypography,
        content = content,
    )
}
