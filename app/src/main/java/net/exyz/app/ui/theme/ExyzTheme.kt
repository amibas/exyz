package net.exyz.app.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

private val LightColors = lightColorScheme(
    primary = Color(0xFF164E97), onPrimary = Color.White,
    primaryContainer = Color(0xFFD6E4FF), onPrimaryContainer = Color(0xFF001B3D),
    secondary = Color(0xFF535F75), secondaryContainer = Color(0xFFD9E7FF),
    onSecondaryContainer = Color(0xFF123161),
    tertiary = Color(0xFF795900), tertiaryContainer = Color(0xFFFFDF99),
    onTertiaryContainer = Color(0xFF261A00),
    surface = Color(0xFFF8FAFF), onSurface = Color(0xFF12213B),
    surfaceContainerLow = Color(0xFFF1F5FD), surfaceContainer = Color(0xFFEDF2FC),
    surfaceContainerHigh = Color(0xFFE6EDF9), surfaceVariant = Color(0xFFE0E8F5),
    onSurfaceVariant = Color(0xFF42516B), outline = Color(0xFF737D90),
    outlineVariant = Color(0xFFC4CDDE),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFACCCFF), onPrimary = Color(0xFF102F57),
    primaryContainer = Color(0xFF19447A), onPrimaryContainer = Color(0xFFD6E4FF),
    secondary = Color(0xFFBCC8DF), secondaryContainer = Color(0xFF254875),
    onSecondaryContainer = Color(0xFFE1EDFF),
    tertiary = Color(0xFFFFCB54), tertiaryContainer = Color(0xFF5B4200),
    onTertiaryContainer = Color(0xFFFFDF99),
    surface = Color(0xFF0D1829), onSurface = Color(0xFFEDF3FF),
    surfaceContainerLow = Color(0xFF111E30), surfaceContainer = Color(0xFF15243A),
    surfaceContainerHigh = Color(0xFF1D2D43), surfaceVariant = Color(0xFF20334D),
    onSurfaceVariant = Color(0xFFB6C7DF), outline = Color(0xFF8D99AB),
    outlineVariant = Color(0xFF42516B),
)

@Composable
internal fun ExyzTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val dark = isSystemInDarkTheme()
    val colors = when {
        Build.VERSION.SDK_INT >= 31 && dark -> dynamicDarkColorScheme(context)
        Build.VERSION.SDK_INT >= 31 -> dynamicLightColorScheme(context)
        dark -> DarkColors
        else -> LightColors
    }
    MaterialTheme(colorScheme = colors, content = content)
}
