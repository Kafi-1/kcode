package com.kafi.iptv.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import com.kafi.iptv.data.prefs.ThemeMode

private val DarkColors = darkColorScheme(
    primary = KafiDarkPrimary,
    onPrimary = KafiDarkOnPrimary,
    primaryContainer = KafiDarkPrimaryContainer,
    onPrimaryContainer = KafiDarkOnPrimaryContainer,
    secondary = KafiDarkPrimary,
    onSecondary = KafiDarkOnPrimary,
    secondaryContainer = KafiDarkSecondaryContainer,
    onSecondaryContainer = KafiDarkOnSurface,
    background = KafiDarkBackground,
    onBackground = KafiDarkOnSurface,
    surface = KafiDarkSurface,
    onSurface = KafiDarkOnSurface,
    surfaceVariant = KafiDarkSurfaceVariant,
    onSurfaceVariant = KafiDarkOnSurfaceVariant,
    surfaceContainer = KafiDarkSurfaceContainer,
    surfaceContainerHigh = KafiDarkSurfaceVariant,
    outline = KafiDarkOutline,
    error = KafiDarkError
)

private val LightColors = lightColorScheme(
    primary = KafiLightPrimary,
    onPrimary = KafiLightOnPrimary,
    primaryContainer = KafiLightPrimaryContainer,
    onPrimaryContainer = KafiLightOnPrimaryContainer,
    secondary = KafiLightPrimary,
    onSecondary = KafiLightOnPrimary,
    secondaryContainer = KafiLightSecondaryContainer,
    onSecondaryContainer = KafiLightOnSurface,
    background = KafiLightBackground,
    onBackground = KafiLightOnSurface,
    surface = KafiLightSurface,
    onSurface = KafiLightOnSurface,
    surfaceVariant = KafiLightSurfaceVariant,
    onSurfaceVariant = KafiLightOnSurfaceVariant,
    surfaceContainer = KafiLightSurfaceContainer,
    surfaceContainerHigh = KafiLightSurfaceVariant,
    outline = KafiLightOutline,
    error = KafiLightError
)

@Composable
fun KafiTheme(
    themeMode: ThemeMode = ThemeMode.DARK,
    content: @Composable () -> Unit
) {
    val darkTheme = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        typography = KafiTypography,
        content = content
    )
}
