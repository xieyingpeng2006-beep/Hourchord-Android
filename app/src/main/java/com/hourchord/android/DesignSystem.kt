package com.hourchord.android

import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Immutable
internal data class HcColors(
    val bgGrouped: Color,
    val surface: Color,
    val surfaceElevated: Color,
    val fill: Color,
    val fillSecondary: Color,
    val label: Color,
    val secondaryLabel: Color,
    val tertiaryLabel: Color,
    val separator: Color,
    val accent: Color,
    val accentFill: Color,
    val onAccentFill: Color,
    val accentSoft: Color,
    val brand: Color,
    val brandSoft: Color,
    val warm: Color,
    val cream: Color,
    val creamBorder: Color,
    val success: Color,
    val warning: Color,
    val error: Color,
    val toastBg: Color,
    val toastFg: Color,
    val pressOverlay: Color,
)

internal val HcLightColors = HcColors(
    bgGrouped = Color(0xFFF2F2F7),
    surface = Color(0xFFFFFFFF),
    surfaceElevated = Color(0xFFFFFFFF),
    fill = Color(0x1F767680),
    fillSecondary = Color(0x14767680),
    label = Color(0xFF1C1C1E),
    secondaryLabel = Color(0xFF6C6C70),
    tertiaryLabel = Color(0xFFAEAEB2),
    separator = Color(0x99C6C6C8),
    accent = Color(0xFF1C1C1E),
    accentFill = Color(0xFF1C1C1E),
    onAccentFill = Color(0xFFFFFFFF),
    accentSoft = Color(0xFFEAEAEF),
    brand = Color(0xFF9E1F33),
    brandSoft = Color(0xFFF6E8EA),
    warm = Color(0xFFE8A33D),
    cream = Color(0xFFFAF0E2),
    creamBorder = Color(0xFFEADBC6),
    success = Color(0xFF34C759),
    warning = Color(0xFFFF9500),
    error = Color(0xFFFF3B30),
    toastBg = Color(0xE01C1C1E),
    toastFg = Color(0xFFFFFFFF),
    pressOverlay = Color(0x0F1C1C1E),
)

internal val HcDarkColors = HcColors(
    bgGrouped = Color(0xFF000000),
    surface = Color(0xFF1C1C1E),
    surfaceElevated = Color(0xFF2C2C2E),
    fill = Color(0x3D767680),
    fillSecondary = Color(0x29767680),
    label = Color(0xFFFFFFFF),
    secondaryLabel = Color(0xFF98989F),
    tertiaryLabel = Color(0xFF5A5A5F),
    separator = Color(0xB338383A),
    accent = Color(0xFFFFFFFF),
    accentFill = Color(0xFFFFFFFF),
    onAccentFill = Color(0xFF111113),
    accentSoft = Color(0xFF2C2C2E),
    brand = Color(0xFFE2687A),
    brandSoft = Color(0xFF33181D),
    warm = Color(0xFFF2B65A),
    cream = Color(0xFF231D1A),
    creamBorder = Color(0xFF382E28),
    success = Color(0xFF30D158),
    warning = Color(0xFFFF9F0A),
    error = Color(0xFFFF453A),
    toastBg = Color(0xEB2C2C2E),
    toastFg = Color(0xFFFFFFFF),
    pressOverlay = Color(0x14FFFFFF),
)

internal val LocalHcColors = compositionLocalOf { HcLightColors }

internal val hcColors: HcColors
    @Composable
    @ReadOnlyComposable
    get() = LocalHcColors.current

internal val HcLightColorScheme: ColorScheme = lightColorScheme(
    primary = Color(0xFF1C1C1E),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFEAEAEF),
    onPrimaryContainer = Color(0xFF1C1C1E),
    surfaceTint = Color(0xFF1C1C1E),
    secondary = Color(0xFF6C6C70),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE5E5EA),
    onSecondaryContainer = Color(0xFF1C1C1E),
    tertiary = Color(0xFFE8A33D),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFAF0E2),
    onTertiaryContainer = Color(0xFF4A3000),
    background = Color(0xFFF2F2F7),
    onBackground = Color(0xFF1C1C1E),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF1C1C1E),
    surfaceVariant = Color(0xFFEAEAEF),
    onSurfaceVariant = Color(0xFF6C6C70),
    surfaceContainer = Color(0xFFEFEFF4),
    surfaceContainerLow = Color(0xFFF7F7FA),
    surfaceContainerHigh = Color(0xFFE5E5EA),
    surfaceContainerHighest = Color(0xFFDCDCE1),
    outline = Color(0xFFC6C6C8),
    outlineVariant = Color(0xFFD8D8DC),
    error = Color(0xFFFF3B30),
    onError = Color(0xFFFFFFFF),
)

internal val HcDarkColorScheme: ColorScheme = darkColorScheme(
    primary = Color(0xFFFFFFFF),
    onPrimary = Color(0xFF111113),
    primaryContainer = Color(0xFF2C2C2E),
    onPrimaryContainer = Color(0xFFFFFFFF),
    surfaceTint = Color(0xFFFFFFFF),
    secondary = Color(0xFF98989F),
    onSecondary = Color(0xFF1C1C1E),
    secondaryContainer = Color(0xFF2C2C2E),
    onSecondaryContainer = Color(0xFFFFFFFF),
    tertiary = Color(0xFFF2B65A),
    onTertiary = Color(0xFF231700),
    tertiaryContainer = Color(0xFF2E2212),
    onTertiaryContainer = Color(0xFFFFE4BA),
    background = Color(0xFF000000),
    onBackground = Color(0xFFFFFFFF),
    surface = Color(0xFF1C1C1E),
    onSurface = Color(0xFFFFFFFF),
    surfaceVariant = Color(0xFF2C2C2E),
    onSurfaceVariant = Color(0xFF98989F),
    surfaceContainer = Color(0xFF1C1C1E),
    surfaceContainerLow = Color(0xFF121214),
    surfaceContainerHigh = Color(0xFF2C2C2E),
    surfaceContainerHighest = Color(0xFF3A3A3C),
    outline = Color(0xFF48484A),
    outlineVariant = Color(0xFF38383A),
    error = Color(0xFFFF453A),
    onError = Color(0xFF1A060A),
)

internal const val HcTabularNums = "tnum"

internal val HcTypography = Typography(
    headlineLarge = TextStyle(fontSize = 34.sp, lineHeight = 42.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.sp),
    headlineMedium = TextStyle(fontSize = 28.sp, lineHeight = 36.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.sp),
    headlineSmall = TextStyle(fontSize = 22.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.sp),
    titleLarge = TextStyle(fontSize = 20.sp, lineHeight = 27.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
    titleMedium = TextStyle(fontSize = 17.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
    titleSmall = TextStyle(fontSize = 16.sp, lineHeight = 23.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.sp),
    bodyLarge = TextStyle(fontSize = 17.sp, lineHeight = 25.sp, fontWeight = FontWeight.Normal, letterSpacing = 0.sp),
    bodyMedium = TextStyle(fontSize = 15.sp, lineHeight = 21.sp, fontWeight = FontWeight.Normal, letterSpacing = 0.sp),
    bodySmall = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Normal, letterSpacing = 0.sp),
    labelLarge = TextStyle(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
    labelMedium = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.sp),
    labelSmall = TextStyle(fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.sp),
)

internal object HcSpacing {
    val xs = 4.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val gutter = 20.dp
    val xl = 24.dp
    val section = 28.dp
}

internal object HcMotion {
    fun <T> pressSpring(): SpringSpec<T> = spring(dampingRatio = 0.82f, stiffness = 620f)
    fun <T> switchSpring(): SpringSpec<T> = spring(dampingRatio = 0.78f, stiffness = 500f)
    fun <T> indicatorSpring(): SpringSpec<T> = spring(dampingRatio = 0.84f, stiffness = 520f)
}

/**
 * 连续曲率圆角（G2 近似 Squircle），在直线边界切入弧线时放缓曲率突变，呈现 Apple 式柔顺形体。
 * 对于全圆或胶囊边界（任意角 >= 最短边一半）自动回退标准 RoundRect，避免贝塞尔控制点交叉。
 */
internal class ContinuousRoundedShape(
    topStart: CornerSize,
    topEnd: CornerSize,
    bottomEnd: CornerSize,
    bottomStart: CornerSize,
) : CornerBasedShape(topStart, topEnd, bottomEnd, bottomStart) {
    constructor(corner: Dp) : this(CornerSize(corner), CornerSize(corner), CornerSize(corner), CornerSize(corner))

    override fun copy(
        topStart: CornerSize,
        topEnd: CornerSize,
        bottomEnd: CornerSize,
        bottomStart: CornerSize,
    ): ContinuousRoundedShape = ContinuousRoundedShape(topStart, topEnd, bottomEnd, bottomStart)

    override fun createOutline(
        size: Size,
        topStart: Float,
        topEnd: Float,
        bottomEnd: Float,
        bottomStart: Float,
        layoutDirection: LayoutDirection,
    ): Outline {
        if (size.isEmpty()) return Outline.Rectangle(Rect.Zero)
        val tl = if (layoutDirection == LayoutDirection.Ltr) topStart else topEnd
        val tr = if (layoutDirection == LayoutDirection.Ltr) topEnd else topStart
        val br = if (layoutDirection == LayoutDirection.Ltr) bottomEnd else bottomStart
        val bl = if (layoutDirection == LayoutDirection.Ltr) bottomStart else bottomEnd
        if (tl <= 0f && tr <= 0f && br <= 0f && bl <= 0f) {
            return Outline.Rectangle(Rect(0f, 0f, size.width, size.height))
        }
        val halfMin = size.minDimension / 2f
        if (tl >= halfMin - 0.5f || tr >= halfMin - 0.5f || br >= halfMin - 0.5f || bl >= halfMin - 0.5f) {
            return Outline.Rounded(
                RoundRect(
                    left = 0f,
                    top = 0f,
                    right = size.width,
                    bottom = size.height,
                    topLeftCornerRadius = CornerRadius(tl),
                    topRightCornerRadius = CornerRadius(tr),
                    bottomRightCornerRadius = CornerRadius(br),
                    bottomLeftCornerRadius = CornerRadius(bl),
                ),
            )
        }
        return Outline.Generic(buildContinuousRoundedPath(size.width, size.height, tl, tr, br, bl))
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ContinuousRoundedShape) return false
        return topStart == other.topStart &&
            topEnd == other.topEnd &&
            bottomEnd == other.bottomEnd &&
            bottomStart == other.bottomStart
    }

    override fun hashCode(): Int {
        var result = topStart.hashCode()
        result = 31 * result + topEnd.hashCode()
        result = 31 * result + bottomEnd.hashCode()
        result = 31 * result + bottomStart.hashCode()
        return result
    }
}

internal fun ContinuousRoundedShape(
    topStart: Dp = 0.dp,
    topEnd: Dp = 0.dp,
    bottomEnd: Dp = 0.dp,
    bottomStart: Dp = 0.dp,
): ContinuousRoundedShape = ContinuousRoundedShape(
    CornerSize(topStart),
    CornerSize(topEnd),
    CornerSize(bottomEnd),
    CornerSize(bottomStart),
)

internal fun buildContinuousRoundedPath(
    width: Float,
    height: Float,
    topLeft: Float,
    topRight: Float,
    bottomRight: Float,
    bottomLeft: Float,
    inset: Float = 0f,
): Path {
    val w = (width - inset * 2f).coerceAtLeast(0f)
    val h = (height - inset * 2f).coerceAtLeast(0f)
    val tl = (topLeft - inset).coerceAtLeast(0f)
    val tr = (topRight - inset).coerceAtLeast(0f)
    val br = (bottomRight - inset).coerceAtLeast(0f)
    val bl = (bottomLeft - inset).coerceAtLeast(0f)
    val k = 1.28f
    var scale = 1f
    if ((tl + tr) * k > w && tl + tr > 0f) scale = minOf(scale, w / ((tl + tr) * k))
    if ((bl + br) * k > w && bl + br > 0f) scale = minOf(scale, w / ((bl + br) * k))
    if ((tl + bl) * k > h && tl + bl > 0f) scale = minOf(scale, h / ((tl + bl) * k))
    if ((tr + br) * k > h && tr + br > 0f) scale = minOf(scale, h / ((tr + br) * k))
    val handleRatio = 0.35f / k
    val pTL = tl * k * scale
    val cTL = pTL * handleRatio
    val pTR = tr * k * scale
    val cTR = pTR * handleRatio
    val pBR = br * k * scale
    val cBR = pBR * handleRatio
    val pBL = bl * k * scale
    val cBL = pBL * handleRatio

    val left = inset
    val top = inset
    val right = inset + w
    val bottom = inset + h

    return Path().apply {
        moveTo(left + pTL, top)
        lineTo(right - pTR, top)
        if (pTR > 0f) cubicTo(right - cTR, top, right, top + cTR, right, top + pTR)
        lineTo(right, bottom - pBR)
        if (pBR > 0f) cubicTo(right, bottom - cBR, right - cBR, bottom, right - pBR, bottom)
        lineTo(left + pBL, bottom)
        if (pBL > 0f) cubicTo(left + cBL, bottom, left, bottom - cBL, left, bottom - pBL)
        lineTo(left, top + pTL)
        if (pTL > 0f) cubicTo(left, top + cTL, left + cTL, top, left + pTL, top)
        close()
    }
}

internal val HcShapes = Shapes(
    extraSmall = ContinuousRoundedShape(8.dp),
    small = ContinuousRoundedShape(12.dp),
    medium = ContinuousRoundedShape(16.dp),
    large = ContinuousRoundedShape(20.dp),
    extraLarge = ContinuousRoundedShape(28.dp),
)

internal fun Density.resolveCornerRadiusPx(corner: Dp): Float = corner.toPx().coerceAtLeast(0f)
