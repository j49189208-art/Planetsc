package com.planetsc.app.ui.theme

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

/** 与应用图标同源的星球色系（深空蓝 + 青蓝星球 + 珊瑚红录制点）。 */
object AuroraColors {
    val Teal = Color(0xFF3AD6C8)
    val Mint = Color(0xFF7BF7C4)
    val Sky = Color(0xFF6FD3FF)
    val Violet = Color(0xFFB485FF)
    val Record = Color(0xFFFF4D6D)
    val RecordDim = Color(0xFF7A2233)

    val NightBg = Color(0xFF080D18)
    val NightSurface = Color(0xFF111A2B)
    val NightSurfaceHigh = Color(0xFF1A2438)
}

private val DarkScheme = darkColorScheme(
    primary = AuroraColors.Sky,
    onPrimary = Color(0xFF00253A),
    primaryContainer = Color(0xFF123A52),
    onPrimaryContainer = AuroraColors.Sky,
    secondary = AuroraColors.Mint,
    onSecondary = Color(0xFF00382A),
    secondaryContainer = Color(0xFF0F3B31),
    onSecondaryContainer = AuroraColors.Mint,
    tertiary = AuroraColors.Violet,
    onTertiary = Color(0xFF2A1250),
    tertiaryContainer = Color(0xFF33215C),
    onTertiaryContainer = AuroraColors.Violet,
    background = AuroraColors.NightBg,
    onBackground = Color(0xFFE6EEF8),
    surface = AuroraColors.NightSurface,
    onSurface = Color(0xFFE6EEF8),
    surfaceVariant = AuroraColors.NightSurfaceHigh,
    onSurfaceVariant = Color(0xFFA9B8CC),
    outline = Color(0xFF4A5A72),
    outlineVariant = Color(0xFF2A3547),
    error = AuroraColors.Record,
    onError = Color(0xFF3B0713),
    errorContainer = AuroraColors.RecordDim,
    onErrorContainer = Color(0xFFFFD9E0),
)

private val LightScheme = lightColorScheme(
    primary = Color(0xFF00696B),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFF9CF1F0),
    onPrimaryContainer = Color(0xFF002020),
    secondary = Color(0xFF10694F),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFA6F2D4),
    onSecondaryContainer = Color(0xFF002117),
    tertiary = Color(0xFF5B3D91),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFE9DDFF),
    onTertiaryContainer = Color(0xFF1D0A3D),
    background = Color(0xFFF7FAFD),
    onBackground = Color(0xFF161C24),
    surface = Color(0xFFF7FAFD),
    onSurface = Color(0xFF161C24),
    surfaceVariant = Color(0xFFDDE3EC),
    onSurfaceVariant = Color(0xFF41484F),
    outline = Color(0xFF71787F),
    error = Color(0xFFBA1A2B),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD9),
    onErrorContainer = Color(0xFF410008),
)

/**
 * MD3 主题。Android 12+ 跟随系统壁纸取色，其余版本用应用自定义配色，
 * 保证低版本也有同一套观感，而不是掉回默认紫。
 */
@Composable
fun AuroraTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val scheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }

        darkTheme -> DarkScheme
        else -> LightScheme
    }
    MaterialTheme(colorScheme = scheme, content = content)
}
