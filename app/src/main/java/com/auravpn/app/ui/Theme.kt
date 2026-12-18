package com.auravpn.app.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.sp
import com.auravpn.app.data.ThemeMode

/**
 * هوية Hero VPN الموحدة (1.4.1):
 * داكن AMOLED أسود صافي #000000، أسطح #0A0A0C/#121216، سماوي #38BDF8 أساسي،
 * ذهبي #F5C451 لمسة بطولية، متصل أخضر #2EE6A8، خطأ أحمر ناعم.
 * فاتح: خلفية #F3F7FD، أسطح بيضاء، نص كحلي.
 *
 * [Brand] ثابتة داكنة للتوافق مع الشاشات التي لم تهاجر بعد؛
 * الشاشات الجديدة تستخدم [LocalHeroColors] لتتكيف مع الفاتح/الداكن.
 */
object Brand {
    val Bg = Color(0xFF000000)
    val BgSoft = Color(0xFF000000)
    val Surface = Color(0xFF0A0A0C)
    val SurfaceHi = Color(0xFF121216)
    val Line = Color(0xFF26262E)
    val Mint = Color(0xFF2EE6A8)
    val Blue = Color(0xFF38BDF8)
    val Amber = Color(0xFFF5C451)
    val Danger = Color(0xFFFF6B7A)
    val TextHi = Color(0xFFEDF4FF)
    val TextLo = Color(0xFF9AA3B2)
}

/**
 * ألوان الهوية القابلة لإعادة الاستخدام في كل الشاشات.
 * أسماء الحقول تطابق [Brand] (بأحرف صغيرة) لتسهيل الهجرة،
 * مع أسماء دلالية إضافية: [primary] سماوي، [gold] ذهبي، [connected] أخضر الاتصال.
 */
data class HeroColors(
    val isDark: Boolean,
    val bg: Color,
    val bgSoft: Color,
    val surface: Color,
    val surfaceHi: Color,
    val line: Color,
    /** أخضر «متصل». */
    val mint: Color,
    /** السماوي الأساسي. */
    val blue: Color,
    /** الذهبي البطولي / التحذير. */
    val amber: Color,
    val danger: Color,
    val textHi: Color,
    val textLo: Color,
    /** نص/أيقونة فوق السماوي الأساسي. */
    val onPrimary: Color
) {
    val primary: Color get() = blue
    val gold: Color get() = amber
    val connected: Color get() = mint
    val warning: Color get() = amber

    /** خلفية الشاشة: أسود AMOLED صافي في الداكن، تدرج خفيف في الفاتح. */
    fun backgroundBrush(): Brush =
        // AMOLED: bg/bgSoft أسود صافي فيبقى التدرج أسود؛ Material You: تدرج لوني هادئ
        Brush.verticalGradient(listOf(bg, bgSoft, bg))

    /** تدرج الهوية: سماوي ← ذهبي (شعار/لمسات بطولية). */
    fun heroBrush(): Brush =
        Brush.linearGradient(
            colors = listOf(primary, gold),
            start = Offset.Zero,
            end = Offset.Infinite
        )

    /** تدرج حالة الاتصال: سماوي ← أخضر. */
    fun connectedBrush(): Brush =
        Brush.linearGradient(
            colors = listOf(primary, connected),
            start = Offset.Zero,
            end = Offset.Infinite
        )
}

val DarkHeroColors = HeroColors(
    isDark = true,
    bg = Brand.Bg,
    bgSoft = Brand.BgSoft,
    surface = Brand.Surface,
    surfaceHi = Brand.SurfaceHi,
    line = Brand.Line,
    mint = Brand.Mint,
    blue = Brand.Blue,
    amber = Brand.Amber,
    danger = Brand.Danger,
    textHi = Brand.TextHi,
    textLo = Brand.TextLo,
    onPrimary = Color(0xFF03263D)
)

val LightHeroColors = HeroColors(
    isDark = false,
    bg = Color(0xFFF3F7FD),
    bgSoft = Color(0xFFE7F0FC),
    surface = Color(0xFFFFFFFF),
    surfaceHi = Color(0xFFEAF2FD),
    line = Color(0xFFD6E3F5),
    // درجات أغمق قليلاً من نفس الهوية لتباين مقروء على الأبيض
    mint = Color(0xFF0BA37A),
    blue = Color(0xFF0284C7),
    amber = Color(0xFFB97E0A),
    danger = Color(0xFFE5484D),
    textHi = Color(0xFF0A1B33),
    textLo = Color(0xFF5B6F8C),
    onPrimary = Color(0xFFFFFFFF)
)

/** ألوان الهوية الحالية حسب وضع النظام؛ الافتراضي داكن خارج [AuraVpnTheme]. */
val LocalHeroColors = compositionLocalOf { DarkHeroColors }

private val DarkScheme = darkColorScheme(
    primary = Brand.Blue,
    onPrimary = DarkHeroColors.onPrimary,
    primaryContainer = Color(0xFF0C3A5C),
    onPrimaryContainer = Color(0xFFBFE7FF),
    secondary = Brand.Amber,
    onSecondary = Color(0xFF3A2A00),
    secondaryContainer = Color(0xFF4A3808),
    onSecondaryContainer = Color(0xFFFFE3A3),
    tertiary = Brand.Mint,
    onTertiary = Color(0xFF04382A),
    tertiaryContainer = Color(0xFF0A3D30),
    onTertiaryContainer = Color(0xFFB8F5DF),
    background = Brand.Bg,
    onBackground = Brand.TextHi,
    surface = Brand.Surface,
    onSurface = Brand.TextHi,
    surfaceVariant = Brand.SurfaceHi,
    onSurfaceVariant = Brand.TextLo,
    surfaceTint = Brand.Blue,
    inverseSurface = Brand.TextHi,
    inverseOnSurface = Color(0xFF0A1B33),
    inversePrimary = Color(0xFF0277BD),
    outline = Color(0xFF3A3A44),
    outlineVariant = Brand.Line,
    scrim = Color(0xFF000000),
    error = Brand.Danger,
    onError = Color(0xFF3D0A10),
    errorContainer = Color(0xFF4D1620),
    onErrorContainer = Color(0xFFFFD9DE),
    surfaceBright = Color(0xFF1C1C22),
    surfaceDim = Brand.Bg,
    surfaceContainerLowest = Color(0xFF000000),
    surfaceContainerLow = Color(0xFF060607),
    surfaceContainer = Brand.Surface,
    surfaceContainerHigh = Brand.SurfaceHi,
    surfaceContainerHighest = Color(0xFF1C1C22)
)

private val LightScheme = lightColorScheme(
    primary = LightHeroColors.blue,
    onPrimary = LightHeroColors.onPrimary,
    primaryContainer = Color(0xFFD8F0FE),
    onPrimaryContainer = Color(0xFF063A5C),
    secondary = LightHeroColors.amber,
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFFCEFCB),
    onSecondaryContainer = Color(0xFF4A3200),
    tertiary = LightHeroColors.mint,
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFD2F5E7),
    onTertiaryContainer = Color(0xFF04402E),
    background = LightHeroColors.bg,
    onBackground = LightHeroColors.textHi,
    surface = LightHeroColors.surface,
    onSurface = LightHeroColors.textHi,
    surfaceVariant = LightHeroColors.surfaceHi,
    onSurfaceVariant = LightHeroColors.textLo,
    surfaceTint = LightHeroColors.blue,
    inverseSurface = Color(0xFF0A1B33),
    inverseOnSurface = Color(0xFFEDF4FF),
    inversePrimary = Brand.Blue,
    outline = Color(0xFF9DB6D6),
    outlineVariant = LightHeroColors.line,
    scrim = Color(0xFF000000),
    error = LightHeroColors.danger,
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFDE3E5),
    onErrorContainer = Color(0xFF5C0E14),
    surfaceBright = Color(0xFFFFFFFF),
    surfaceDim = Color(0xFFDCE8F7),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF8FBFF),
    surfaceContainer = Color(0xFFEFF5FD),
    surfaceContainerHigh = Color(0xFFE7F0FC),
    surfaceContainerHighest = Color(0xFFDCE8F7)
)

/** حواف موحدة: بطاقات 24dp، حوارات/أسطح كبيرة 28dp. */
private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(28.dp),
    extraLarge = RoundedCornerShape(32.dp)
)

// بدون letterSpacing: التباعد بين الحروف يفصل حروف العربية عن بعضها
private val AppTypography = Typography(
    displaySmall = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 32.sp,
        lineHeight = 40.sp
    ),
    headlineMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 24.sp,
        lineHeight = 32.sp
    ),
    titleLarge = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 28.sp
    ),
    titleMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 23.sp
    ),
    titleSmall = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 21.sp),
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 17.sp),
    labelLarge = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    labelMedium = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 13.sp,
        lineHeight = 18.sp
    ),
    labelSmall = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 15.sp
    )
)

/**
 * هل الوضع داكن فعلياً؟ [ThemeMode.DARK_AMOLED] داكن دائماً (أسود #000000 صافي
 * كما في 1.4.1)، و[ThemeMode.LIGHT] فاتح دائماً، و[ThemeMode.SYSTEM] حسب النظام.
 */
fun ThemeMode.resolveDark(systemDark: Boolean): Boolean = when (this) {
    ThemeMode.DARK_AMOLED -> true
    ThemeMode.LIGHT -> false
    ThemeMode.SYSTEM -> systemDark
}

/** الوضع الفعلي الحالي داخل Compose (يقرأ وضع النظام عند الحاجة). */
@Composable
fun ThemeMode.isDarkNow(): Boolean = resolveDark(isSystemInDarkTheme())

/** ألوان Hero مشتقة من مخطط Material 3 (ديناميكي أو احتياطي). */
private fun heroColorsFromScheme(scheme: ColorScheme, dark: Boolean): HeroColors = HeroColors(
    isDark = dark,
    bg = scheme.background,
    bgSoft = scheme.surfaceContainerLow,
    surface = scheme.surfaceContainerLow,
    surfaceHi = scheme.surfaceContainerHigh,
    line = scheme.outlineVariant,
    mint = scheme.tertiary,
    blue = scheme.primary,
    amber = scheme.secondary,
    danger = scheme.error,
    textHi = scheme.onSurface,
    textLo = scheme.onSurfaceVariant,
    onPrimary = scheme.onPrimary
)

/**
 * إعادة تصميم Material 3 / Material You (نسخة مقارنة):
 * - SYSTEM/LIGHT: ألوان ديناميكية من خلفية الجهاز على Android 12+،
 *   واحتياطي هوية Hero على الأقدم.
 * - DARK_AMOLED: أسود نقي #000000 بهوية Hero كما هو، بلا ألوان ديناميكية.
 */
@Composable
fun AuraVpnTheme(
    themeMode: ThemeMode,
    content: @Composable () -> Unit
) {
    val dark = themeMode.isDarkNow()
    val context = LocalContext.current
    val amoled = themeMode == ThemeMode.DARK_AMOLED
    val scheme = when {
        amoled -> DarkScheme
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> DarkScheme
        else -> LightScheme
    }
    val heroColors = if (amoled) DarkHeroColors else heroColorsFromScheme(scheme, dark)
    CompositionLocalProvider(LocalHeroColors provides heroColors) {
        MaterialTheme(
            colorScheme = scheme,
            typography = AppTypography,
            shapes = AppShapes,
            content = content
        )
    }
}

@Composable
fun AuraVpnTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    AuraVpnTheme(
        themeMode = if (darkTheme) ThemeMode.SYSTEM else ThemeMode.LIGHT,
        content = content
    )
}
