// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection

// Brand fallback palette (used when dynamic color is unavailable or turned off).
// Tones follow Material 3 roles for an apricot: seed #F5A05A, the launcher icon's background, at its own chroma.
// Values are checked for WCAG AA contrast on their surfaces.
// Every surface and outline role is set: any role left out falls back to Material's purple baseline (seen on Android 9).
private val LightColors = lightColorScheme(
    primary = Color(0xFF8F4D0B),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFFFDCC4),
    onPrimaryContainer = Color(0xFF2F1500),
    secondary = Color(0xFF745944),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFFFDCC4),
    onSecondaryContainer = Color(0xFF2A1707),
    tertiary = Color(0xFF5D6236),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFE2E7B0),
    onTertiaryContainer = Color(0xFF1A1E00),
    background = Color(0xFFFFF8F5),
    onBackground = Color(0xFF221A14),
    surface = Color(0xFFFFF8F5),
    onSurface = Color(0xFF221A14),
    surfaceVariant = Color(0xFFF3DFD2),
    onSurfaceVariant = Color(0xFF51443B),
    outline = Color(0xFF847469),
    outlineVariant = Color(0xFFD6C3B7),
    surfaceTint = Color(0xFF8F4D0B),
    inverseSurface = Color(0xFF382F28),
    inverseOnSurface = Color(0xFFFEEEE4),
    inversePrimary = Color(0xFFFFB77F),
    surfaceDim = Color(0xFFE7D7CE),
    surfaceBright = Color(0xFFFFF8F5),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFFF1E9),
    surfaceContainer = Color(0xFFFBEBE1),
    surfaceContainerHigh = Color(0xFFF5E5DC),
    surfaceContainerHighest = Color(0xFFEFDFD6),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFFFB77F),
    onPrimary = Color(0xFF4E2600),
    primaryContainer = Color(0xFF6F3800),
    onPrimaryContainer = Color(0xFFFFDCC4),
    secondary = Color(0xFFE4C0A6),
    onSecondary = Color(0xFF422C1A),
    secondaryContainer = Color(0xFF5A412E),
    onSecondaryContainer = Color(0xFFFFDCC4),
    tertiary = Color(0xFFC6CB96),
    onTertiary = Color(0xFF2F330C),
    tertiaryContainer = Color(0xFF454A21),
    onTertiaryContainer = Color(0xFFE2E7B0),
    background = Color(0xFF19120C),
    onBackground = Color(0xFFEFDFD6),
    surface = Color(0xFF19120C),
    onSurface = Color(0xFFEFDFD6),
    surfaceVariant = Color(0xFF51443B),
    onSurfaceVariant = Color(0xFFD6C3B7),
    outline = Color(0xFF9E8D82),
    outlineVariant = Color(0xFF51443B),
    surfaceTint = Color(0xFFFFB77F),
    inverseSurface = Color(0xFFEFDFD6),
    inverseOnSurface = Color(0xFF382F28),
    inversePrimary = Color(0xFF8F4D0B),
    surfaceDim = Color(0xFF19120C),
    surfaceBright = Color(0xFF413731),
    surfaceContainerLowest = Color(0xFF140D08),
    surfaceContainerLow = Color(0xFF221A14),
    surfaceContainer = Color(0xFF261E18),
    surfaceContainerHigh = Color(0xFF312822),
    surfaceContainerHighest = Color(0xFF3C332D),
)

/**
 * Texts run the way their own words do, not the way the screen is laid out: an English sentence in a right-to-left screen, or a
 * Hebrew file name in an English one, would otherwise have its full stop on the wrong side. They still begin on the side where
 * the screen's lines do ([start]).
 */
private fun Typography.asWritten(start: TextAlign): Typography {
    fun TextStyle.asWritten(start: TextAlign) = copy(textDirection = TextDirection.Content, textAlign = start)
    return copy(
        displayLarge = displayLarge.asWritten(start),
        displayMedium = displayMedium.asWritten(start),
        displaySmall = displaySmall.asWritten(start),
        headlineLarge = headlineLarge.asWritten(start),
        headlineMedium = headlineMedium.asWritten(start),
        headlineSmall = headlineSmall.asWritten(start),
        titleLarge = titleLarge.asWritten(start),
        titleMedium = titleMedium.asWritten(start),
        titleSmall = titleSmall.asWritten(start),
        bodyLarge = bodyLarge.asWritten(start),
        bodyMedium = bodyMedium.asWritten(start),
        bodySmall = bodySmall.asWritten(start),
        labelLarge = labelLarge.asWritten(start),
        labelMedium = labelMedium.asWritten(start),
        labelSmall = labelSmall.asWritten(start),
    )
}

private val LeftToRightTypography by lazy(LazyThreadSafetyMode.NONE) { Typography().asWritten(TextAlign.Left) }
private val RightToLeftTypography by lazy(LazyThreadSafetyMode.NONE) { Typography().asWritten(TextAlign.Right) }

/**
 * The app-wide Material 3 theme.
 *
 * @param darkTheme whether to use the dark color scheme; follows the system setting by default.
 * @param dynamicColor whether to use wallpaper-based colors on Android 12 and newer.
 */
@Composable
fun PapricotTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit,
) {
    val colorScheme: ColorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> DarkColors
        else -> LightColors
    }
    val typography = if (LocalLayoutDirection.current == LayoutDirection.Rtl) RightToLeftTypography else LeftToRightTypography
    MaterialTheme(colorScheme = colorScheme, typography = typography, content = content)
}
