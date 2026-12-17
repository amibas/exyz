package net.exyz.app.ui.theme

import android.app.Activity
import androidx.annotation.StringRes
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import net.exyz.app.R
import net.exyz.app.data.LocalStore
import net.exyz.app.model.DEFAULT_CORNER_RADIUS_SCALE
import net.exyz.app.model.normalizeCornerRadiusScale
import kotlin.math.roundToInt

internal enum class DemoTheme(@param:StringRes val label: Int) {
    AURORA(R.string.demo_theme_aurora),
    PEACH(R.string.demo_theme_peach),
    E621(R.string.demo_theme_e621),
}

internal val LocalCornerScale = staticCompositionLocalOf { DEFAULT_CORNER_RADIUS_SCALE }

private fun expressiveShapes(scale: Float): Shapes {
    fun rounded(radius: Dp): CornerBasedShape = RoundedCornerShape(radius * scale)
    return Shapes(
        extraSmall = rounded(10.dp),
        small = rounded(14.dp),
        medium = rounded(22.dp),
        large = rounded(28.dp),
        extraLarge = rounded(36.dp),
        largeIncreased = rounded(20.dp),
        extraLargeIncreased = rounded(32.dp),
        extraExtraLarge = rounded(48.dp),
    )
}

internal fun appFullCornerShape(scale: Float): CornerBasedShape =
    if (scale <= 0f) RoundedCornerShape(0.dp)
    else RoundedCornerShape(percent = (50f * scale).roundToInt().coerceIn(0, 50))

@Composable
internal fun appFullShape(): Shape = appFullCornerShape(LocalCornerScale.current)

@Composable
internal fun appFullCorner(): CornerBasedShape = appFullCornerShape(LocalCornerScale.current)

internal fun appCornerShape(scale: Float, radius: Dp): Shape =
    if (scale <= 0f) RectangleShape else RoundedCornerShape(radius * scale)

internal fun appCornerShape(
    scale: Float,
    topStart: Dp,
    topEnd: Dp,
    bottomEnd: Dp,
    bottomStart: Dp,
): Shape =
    if (scale <= 0f) RectangleShape
    else RoundedCornerShape(topStart * scale, topEnd * scale, bottomEnd * scale, bottomStart * scale)

private val ExpressiveTypography = Typography().let { base ->
    Typography(
        displayLarge = base.displayLarge.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp),
        displayMedium = base.displayMedium.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp),
        displaySmall = base.displaySmall.copy(fontWeight = FontWeight.Bold),
        headlineLarge = base.headlineLarge.copy(fontWeight = FontWeight.Bold),
        headlineMedium = base.headlineMedium.copy(fontWeight = FontWeight.Bold),
        headlineSmall = base.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
        titleLarge = base.titleLarge.copy(fontWeight = FontWeight.Bold),
        titleMedium = base.titleMedium.copy(fontWeight = FontWeight.SemiBold),
        titleSmall = base.titleSmall.copy(fontWeight = FontWeight.SemiBold),
        labelLarge = base.labelLarge.copy(fontWeight = FontWeight.SemiBold),
        labelMedium = base.labelMedium.copy(fontWeight = FontWeight.SemiBold),
    )
}

private val AuroraLight = lightColorScheme(
    primary = Color(0xFF6B5BC9), onPrimary = Color.White,
    primaryContainer = Color(0xFFEDE7FF), onPrimaryContainer = Color(0xFF2A1E63),
    secondary = Color(0xFF8E5C86), onSecondary = Color.White,
    secondaryContainer = Color(0xFFFBE5F2), onSecondaryContainer = Color(0xFF3B2238),
    tertiary = Color(0xFF2C7A8A), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFDFF3F7), onTertiaryContainer = Color(0xFF103138),
    background = Color(0xFFFDFBFF), onBackground = Color(0xFF252033),
    surface = Color(0xFFFDFBFF), onSurface = Color(0xFF252033),
    surfaceVariant = Color(0xFFECE6F5), onSurfaceVariant = Color(0xFF5B546C),
    outline = Color(0xFF8A849B), outlineVariant = Color(0xFFD9D3E4),
    surfaceContainerLowest = Color(0xFFFFFFFF), surfaceContainerLow = Color(0xFFFAF7FF),
    surfaceContainer = Color(0xFFF5F0FC), surfaceContainerHigh = Color(0xFFF0EAF9),
    surfaceContainerHighest = Color(0xFFEBE4F5),
    inverseSurface = Color(0xFF322E3D), inverseOnSurface = Color(0xFFF7F1FD),
    inversePrimary = Color(0xFFCFC4FF),
)

private val AuroraDark = darkColorScheme(
    primary = Color(0xFFCCBDFF), onPrimary = Color(0xFF2F0F8A),
    primaryContainer = Color(0xFF4526B8), onPrimaryContainer = Color(0xFFE8DFFF),
    secondary = Color(0xFFFFAFD4), onSecondary = Color(0xFF5E113F),
    secondaryContainer = Color(0xFF7A2D5B), onSecondaryContainer = Color(0xFFFFD8EA),
    tertiary = Color(0xFF84D4E8), onTertiary = Color(0xFF003641),
    tertiaryContainer = Color(0xFF004E5C), onTertiaryContainer = Color(0xFFB6EBF7),
    background = Color(0xFF15121C), onBackground = Color(0xFFE9DFF1),
    surface = Color(0xFF15121C), onSurface = Color(0xFFE9DFF1),
    surfaceVariant = Color(0xFF49454F), onSurfaceVariant = Color(0xFFCAC4D0),
    outline = Color(0xFF948F99), outlineVariant = Color(0xFF49454F),
    surfaceContainerLowest = Color(0xFF0F0D14), surfaceContainerLow = Color(0xFF1D1A23),
    surfaceContainer = Color(0xFF221E2B), surfaceContainerHigh = Color(0xFF2D2934),
    surfaceContainerHighest = Color(0xFF383440),
    inverseSurface = Color(0xFFE9DFF1), inverseOnSurface = Color(0xFF322F35),
    inversePrimary = Color(0xFF5A3FD6),
)

private val PeachLight = lightColorScheme(
    primary = Color(0xFFB95645), onPrimary = Color.White,
    primaryContainer = Color(0xFFFFE8E2), onPrimaryContainer = Color(0xFF4B1E16),
    secondary = Color(0xFF925F79), onSecondary = Color.White,
    secondaryContainer = Color(0xFFFBE6EE), onSecondaryContainer = Color(0xFF3D2432),
    tertiary = Color(0xFF876A23), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFF0C9), onTertiaryContainer = Color(0xFF2D2200),
    background = Color(0xFFFFFBF9), onBackground = Color(0xFF2C211E),
    surface = Color(0xFFFFFBF9), onSurface = Color(0xFF2C211E),
    surfaceVariant = Color(0xFFF6E8E3), onSurfaceVariant = Color(0xFF65534F),
    outline = Color(0xFF99847F), outlineVariant = Color(0xFFE3D0CA),
    surfaceContainerLowest = Color(0xFFFFFFFF), surfaceContainerLow = Color(0xFFFFF6F3),
    surfaceContainer = Color(0xFFFDF0EC), surfaceContainerHigh = Color(0xFFFAEAE4),
    surfaceContainerHighest = Color(0xFFF5E2DC),
    inverseSurface = Color(0xFF3A2E2A), inverseOnSurface = Color(0xFFFFEDE8),
    inversePrimary = Color(0xFFFFB4A6),
)

private val PeachDark = darkColorScheme(
    primary = Color(0xFFFFB4A6), onPrimary = Color(0xFF680900),
    primaryContainer = Color(0xFF9B291B), onPrimaryContainer = Color(0xFFFFDAD3),
    secondary = Color(0xFFFFB0D1), onSecondary = Color(0xFF541D3D),
    secondaryContainer = Color(0xFF703456), onSecondaryContainer = Color(0xFFFFD9E8),
    tertiary = Color(0xFFF5C341), onTertiary = Color(0xFF412D00),
    tertiaryContainer = Color(0xFF5E4200), onTertiaryContainer = Color(0xFFFFE08A),
    background = Color(0xFF1A1210), onBackground = Color(0xFFF6DED9),
    surface = Color(0xFF1A1210), onSurface = Color(0xFFF6DED9),
    surfaceVariant = Color(0xFF56413D), onSurfaceVariant = Color(0xFFDCC1BC),
    outline = Color(0xFFA48B86), outlineVariant = Color(0xFF56413D),
    surfaceContainerLowest = Color(0xFF140D0B), surfaceContainerLow = Color(0xFF231A18),
    surfaceContainer = Color(0xFF281E1C), surfaceContainerHigh = Color(0xFF332825),
    surfaceContainerHighest = Color(0xFF3E322F),
    inverseSurface = Color(0xFFF6DED9), inverseOnSurface = Color(0xFF3B2D2A),
    inversePrimary = Color(0xFFB53D2E),
)

private val E621Dark = darkColorScheme(
    primary = Color(0xFFB4C7D9), onPrimary = Color(0xFF061A33),
    primaryContainer = Color(0xFF1F4B7E), onPrimaryContainer = Color(0xFFE9F2FA),
    secondary = Color(0xFFE8C446), onSecondary = Color(0xFF2B2200),
    secondaryContainer = Color(0xFF584400), onSecondaryContainer = Color(0xFFFFE08A),
    tertiary = Color(0xFF17A2B8), onTertiary = Color(0xFF002B31),
    tertiaryContainer = Color(0xFF0B4D58), onTertiaryContainer = Color(0xFFB8F2FA),
    background = Color(0xFF020F23), onBackground = Color.White,
    surface = Color(0xFF020F23), onSurface = Color.White,
    surfaceVariant = Color(0xFF152F56), onSurfaceVariant = Color(0xFFB4C7D9),
    outline = Color(0xFF5F7FA3), outlineVariant = Color(0xFF294568),
    surfaceContainerLowest = Color(0xFF010A18), surfaceContainerLow = Color(0xFF071A35),
    surfaceContainer = Color(0xFF0D2344), surfaceContainerHigh = Color(0xFF152F56),
    surfaceContainerHighest = Color(0xFF1F3C67),
    inverseSurface = Color(0xFFDCE8F5), inverseOnSurface = Color(0xFF0D1F37),
    inversePrimary = Color(0xFF2E76B4),
    error = Color(0xFFE45F5F), onError = Color(0xFF2C0000),
    errorContainer = Color(0xFF7A2525), onErrorContainer = Color(0xFFFFDAD6),
)

private fun paletteFor(theme: DemoTheme, dark: Boolean) = when (theme) {
    DemoTheme.AURORA -> if (dark) AuroraDark else AuroraLight
    DemoTheme.PEACH -> if (dark) PeachDark else PeachLight
    DemoTheme.E621 -> E621Dark
}

@Composable
internal fun ExyzTheme(
    cornerScale: Float = DEFAULT_CORNER_RADIUS_SCALE,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val dark = isSystemInDarkTheme()
    val normalizedCornerScale = normalizeCornerRadiusScale(cornerScale)
    val shapes = remember(normalizedCornerScale) { expressiveShapes(normalizedCornerScale) }
    val demoTheme = remember(context) {
        val stored = DemoTheme.entries.firstOrNull { it.name == LocalStore(context).demoTheme() } ?: DemoTheme.E621
        if (!dark && stored == DemoTheme.E621) DemoTheme.AURORA else stored
    }
    val colors = paletteFor(demoTheme, dark)
    val darkColors = demoTheme == DemoTheme.E621 || dark
    val view = LocalView.current
    SideEffect {
        val window = (context as? Activity)?.window ?: return@SideEffect
        if (!view.isInEditMode) {
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !darkColors
                isAppearanceLightNavigationBars = !darkColors
            }
        }
    }
    CompositionLocalProvider(LocalCornerScale provides normalizedCornerScale) {
        MaterialExpressiveTheme(
            colorScheme = colors,
            motionScheme = MotionScheme.expressive(),
            shapes = shapes,
            typography = ExpressiveTypography,
            content = content,
        )
    }
}
