package com.lbc.liblcat.planetsc.app.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * 与应用图标同源的星球色系（深空蓝底 + 青蓝星球 + 珊瑚红录制点）。
 *
 * 深色底是**深空蓝**（`#080D18` 一类），不是中性灰：这是这套界面的身份色。
 * 强调色只保留一个（[Sky]）；原来当 secondary 用的 Mint 绿已经删除——
 * M3 的滑轨未激活段和底栏选中指示器都取 secondaryContainer，
 * 绿色一进去就出现"蓝控件 + 绿滑轨"的撞色。
 */
object AuroraColors {
    val Sky = Color(0xFF6FD3FF)
    val Violet = Color(0xFFB485FF)
    /** 星环与卫星的暖色点缀；只用在很小的面积上，不参与主色板。 */
    val PlanetGold = Color(0xFFFFD27D)
    val Record = Color(0xFFFF4D6D)
    val RecordDim = Color(0xFF7A2233)

    val NightBg = Color(0xFF080D18)
    val NightSurface = Color(0xFF111A2B)
    val NightSurfaceHigh = Color(0xFF1A2438)

    /** 卡片底色：深色是深空蓝，浅色是纯白。 */
    val CardDark = Color(0xFF111B2E)
    val CardLight = Color(0xFFFFFFFF)
}

private val DarkScheme = darkColorScheme(
    primary = AuroraColors.Sky,
    onPrimary = Color(0xFF00253A),
    primaryContainer = Color(0xFF123A52),
    onPrimaryContainer = AuroraColors.Sky,
    // secondary 是低饱和的冷灰蓝：滑轨未激活段、底栏选中指示器都用它，
    // 同色系才不会和主强调色打架。
    secondary = Color(0xFF9BB6C6),
    onSecondary = Color(0xFF10262F),
    secondaryContainer = Color(0xFF1D2B38),
    onSecondaryContainer = Color(0xFFC2D8E4),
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
    // MD3 的容器层级：卡片用 surfaceContainer，和背景拉开一档蓝，
    // 而不是在背景上叠一层半透明灰（那会看不出边界）。
    surfaceContainerLowest = AuroraColors.NightBg,
    surfaceContainerLow = Color(0xFF0D1524),
    surfaceContainer = AuroraColors.CardDark,
    surfaceContainerHigh = AuroraColors.NightSurfaceHigh,
    surfaceContainerHighest = Color(0xFF232E45),
    outline = Color(0xFF4A5A72),
    outlineVariant = Color(0xFF232F45),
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
    secondary = Color(0xFF44687D),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFD3E4EE),
    onSecondaryContainer = Color(0xFF0B2A3B),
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
    // 浅色下卡片必须是纯白：之前叠了半透明 surfaceVariant 就变成一整片灰。
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFFFFFF),
    surfaceContainer = AuroraColors.CardLight,
    surfaceContainerHigh = Color(0xFFFFFFFF),
    surfaceContainerHighest = Color(0xFFEDF1F8),
    outline = Color(0xFF71787F),
    outlineVariant = Color(0xFFD5DCE6),
    error = Color(0xFFBA1A2B),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD9),
    onErrorContainer = Color(0xFF410008),
)

/**
 * 字阶。
 *
 * Material 默认字阶在同一屏里几乎看不出层级——卡片标题、参数标签、说明文字
 * 都落在 12–14sp 的同一个视觉重量上，界面就显得"平"。这里只做三件事：
 * - 大标题收紧字距并加重，让页头有存在感；
 * - 卡片标题（titleSmall）加重并微放字距，和标签拉开；
 * - 中号文字（labelLarge）提到 Medium，按钮和开关标题不再和说明一样细。
 */
private val AuroraTypography = Typography().let { base ->
    base.copy(
        headlineSmall = base.headlineSmall.copy(
            fontWeight = FontWeight.Bold,
            letterSpacing = (-0.4).sp,
        ),
        titleMedium = base.titleMedium.copy(fontWeight = FontWeight.SemiBold),
        titleSmall = base.titleSmall.copy(
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.2.sp,
        ),
        labelLarge = base.labelLarge.copy(fontWeight = FontWeight.Medium),
    )
}

/**
 * MD3 主题。
 *
 * **默认不再跟随壁纸取色**（`dynamicColor = false`）：
 * 之前默认走 dynamicColorScheme，桌面的中性色壁纸会让整套表面变成中性灰——
 * 深色像"灰砖"、浅色像"灰白纸"，星球色系完全没体现出来。现在固定用
 * 自定义方案：深色是带蓝的深空色，浅色是白卡片 + 淡蓝背景。
 */
@Composable
fun AuroraTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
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
    MaterialTheme(colorScheme = scheme, typography = AuroraTypography, content = content)
}
