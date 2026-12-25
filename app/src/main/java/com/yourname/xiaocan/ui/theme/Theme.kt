package com.yourname.xiaocan.ui.theme

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import com.yourname.xiaocan.data.model.ThemeMode

private val LightColors = lightColorScheme(
    primary = Color(0xFF0EA586),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE5F7F2),
    onPrimaryContainer = Color(0xFF0A6E59),
    secondary = Color(0xFFF25C43),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFFFF0ED),
    onSecondaryContainer = Color(0xFF9C2E1B),
    tertiary = Color(0xFF1D72B8),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFEAF4FD),
    onTertiaryContainer = Color(0xFF124B7D),
    error = Color(0xFFDC4C4C),
    onError = Color.White,
    errorContainer = Color(0xFFFEEEEE),
    onErrorContainer = Color(0xFF8C2424),
    background = Color(0xFFF5F7FA),
    onBackground = Color(0xFF161F1D),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF161F1D),
    surfaceVariant = Color(0xFFEEF2F6),
    onSurfaceVariant = Color(0xFF667572),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF2F6F9),
    surfaceContainer = Color(0xFFE9EFF4),
    surfaceContainerHigh = Color(0xFFE1E8EE),
    outline = Color(0xFFD4DFE6),
    outlineVariant = Color(0xFFE8EEF2),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF2ED4AD),
    onPrimary = Color(0xFF06261E),
    primaryContainer = Color(0xFF113930),
    onPrimaryContainer = Color(0xFFD0F7EC),
    secondary = Color(0xFFF5836C),
    onSecondary = Color(0xFF331009),
    secondaryContainer = Color(0xFF3D1D16),
    onSecondaryContainer = Color(0xFFFEE4DE),
    tertiary = Color(0xFF6BB7EC),
    onTertiary = Color(0xFF0A2333),
    tertiaryContainer = Color(0xFF143347),
    onTertiaryContainer = Color(0xFFDDF0FC),
    error = Color(0xFFF07878),
    onError = Color(0xFF380F0F),
    errorContainer = Color(0xFF3D1919),
    onErrorContainer = Color(0xFFFCD9D9),
    background = Color(0xFF0E1317),
    onBackground = Color(0xFFECF2F4),
    surface = Color(0xFF161D22),
    onSurface = Color(0xFFECF2F4),
    surfaceVariant = Color(0xFF1F2830),
    onSurfaceVariant = Color(0xFF8E9FA8),
    surfaceContainerLowest = Color(0xFF0B1013),
    surfaceContainerLow = Color(0xFF1C242B),
    surfaceContainer = Color(0xFF222C34),
    surfaceContainerHigh = Color(0xFF2A3640),
    outline = Color(0xFF32404B),
    outlineVariant = Color(0xFF232E36),
)

@Immutable
data class XiaoChanColors(
    val success: Color,
    val successContainer: Color,
    val warning: Color,
    val warningContainer: Color,
    val priceAccent: Color,
    val meituanFg: Color,
    val meituanBg: Color,
    val elemeFg: Color,
    val elemeBg: Color,
    val jdFg: Color,
    val jdBg: Color,
    val heroStart: Color,
    val heroMid: Color,
    val heroEnd: Color,
    val ambientTop: Color,
    val softMintSurface: Color,
    val softPeachSurface: Color,
    val softSkySurface: Color,
    val softCreamSurface: Color,
    val mutedInk: Color,
    val sectionBand: Color,
)

private val LightXiaoChanColors = XiaoChanColors(
    success = Color(0xFF0EA586),
    successContainer = Color(0xFFE5F7F2),
    warning = Color(0xFFB4690E),
    warningContainer = Color(0xFFFEF6E7),
    priceAccent = Color(0xFFF25C43),
    meituanFg = Color(0xFFB47209),
    meituanBg = Color(0xFFFEF7E6),
    elemeFg = Color(0xFF1D72B8),
    elemeBg = Color(0xFFEAF4FD),
    jdFg = Color(0xFFC93B48),
    jdBg = Color(0xFFFDEEEF),
    heroStart = Color(0xFF0CA183),
    heroMid = Color(0xFF1DB998),
    heroEnd = Color(0xFF37CCA9),
    ambientTop = Color(0xFFF5F7FA),
    softMintSurface = Color(0xFFE5F7F2),
    softPeachSurface = Color(0xFFFFF0ED),
    softSkySurface = Color(0xFFEAF4FD),
    softCreamSurface = Color(0xFFFEF6E7),
    mutedInk = Color(0xFF98A6A3),
    sectionBand = Color(0xFFEEF2F5),
)

private val DarkXiaoChanColors = XiaoChanColors(
    success = Color(0xFF2ED4AD),
    successContainer = Color(0xFF113930),
    warning = Color(0xFFE8B45A),
    warningContainer = Color(0xFF332814),
    priceAccent = Color(0xFFF5836C),
    meituanFg = Color(0xFFECC266),
    meituanBg = Color(0xFF2E2513),
    elemeFg = Color(0xFF72BBE8),
    elemeBg = Color(0xFF142A38),
    jdFg = Color(0xFFEC848D),
    jdBg = Color(0xFF341A1E),
    heroStart = Color(0xFF0E493C),
    heroMid = Color(0xFF135E4E),
    heroEnd = Color(0xFF1B7461),
    ambientTop = Color(0xFF0E1317),
    softMintSurface = Color(0xFF122C26),
    softPeachSurface = Color(0xFF2E1D19),
    softSkySurface = Color(0xFF142636),
    softCreamSurface = Color(0xFF2B2415),
    mutedInk = Color(0xFF6B7D86),
    sectionBand = Color(0xFF141B20),
)

val LocalXiaoChanColors = staticCompositionLocalOf { LightXiaoChanColors }

val MaterialTheme.xiaoChanColors: XiaoChanColors
    @Composable
    @ReadOnlyComposable
    get() = LocalXiaoChanColors.current

/** 平台语义色（美团 / 饿了么 / 京东 / 其他） */
@Composable
@ReadOnlyComposable
fun platformColors(platform: String): Pair<Color, Color> {
    val xc = MaterialTheme.xiaoChanColors
    return when {
        platform.contains("美团") -> xc.meituanFg to xc.meituanBg
        platform.contains("饿了么") -> xc.elemeFg to xc.elemeBg
        platform.contains("京东") -> xc.jdFg to xc.jdBg
        else -> MaterialTheme.colorScheme.onSurfaceVariant to MaterialTheme.colorScheme.surfaceContainerLow
    }
}

@Composable
fun XiaoChanTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val darkTheme = when (themeMode) {
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> DarkColors
        else -> LightColors
    }
    val xiaoChanColors = if (darkTheme) DarkXiaoChanColors else LightXiaoChanColors

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as Activity).window
            window.statusBarColor = colorScheme.background.toArgb()
            window.navigationBarColor = colorScheme.surface.toArgb()
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = !darkTheme
            controller.isAppearanceLightNavigationBars = !darkTheme
        }
    }

    CompositionLocalProvider(LocalXiaoChanColors provides xiaoChanColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            content = content
        )
    }
}
