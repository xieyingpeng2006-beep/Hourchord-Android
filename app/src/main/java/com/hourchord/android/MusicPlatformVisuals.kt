package com.hourchord.android

import android.animation.ValueAnimator
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.DrawableRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 三平台及本地/综合品牌配色体系（亮/暗双主题色值规范）：
 * - 网易云 #E60026（亮字 #B51B37 / 暗字 #FF8391 / 登录渐变 #BD3447 → #9A3049）
 * - 酷狗 #008CFA（亮字 #0068BD / 暗字 #64BCFF / 登录渐变 #1979B8 → #236299）
 * - QQ 音乐 #31C27C（亮字 #087B4B / 暗字 #65E4AA / 登录渐变 #187F5C → #1B6958）
 * - 本地时弦酒红 #7E1929（亮 #6A1320 / 暗 #D96A7B）、综合中性石墨 #3A3A3C（亮 #1C1C1E / 暗 #F2F2F7）
 */
internal data class MusicBrandColors(
    val primary: Color,
    val textLight: Color,
    val textDark: Color,
    val loginGradStart: Color,
    val loginGradEnd: Color,
) {
    fun text(dark: Boolean): Color = if (dark) textDark else textLight
    fun softBg(dark: Boolean): Color = primary.copy(alpha = if (dark) 0.20f else 0.11f)
    fun border(dark: Boolean): Color = primary.copy(alpha = if (dark) 0.42f else 0.28f)
    fun selectedBg(dark: Boolean, baseSurface: Color): Color =
        primary.copy(alpha = if (dark) 0.22f else 0.12f).compositeOver(baseSurface)
    fun checkedBg(dark: Boolean, baseSurface: Color): Color =
        primary.copy(alpha = if (dark) 0.16f else 0.08f).compositeOver(baseSurface)
    fun selectedBorder(dark: Boolean): Color =
        primary.copy(alpha = if (dark) 0.58f else 0.42f)
    fun loginBrush(): Brush = Brush.horizontalGradient(listOf(loginGradStart, loginGradEnd))
}

@Composable
internal fun rememberAnimatedBrandColor(target: Color, label: String = "音乐平台色"): Color {
    val animated = ValueAnimator.areAnimatorsEnabled()
    val state by if (animated) {
        animateColorAsState(
            targetValue = target,
            animationSpec = tween(180, easing = FastOutSlowInEasing),
            label = label,
        )
    } else {
        rememberUpdatedState(target)
    }
    return state
}

internal fun favoriteHeartColor(source: MusicTrackSource, dark: Boolean): Color = when (source) {
    MusicTrackSource.NETEASE -> if (dark) Color(0xFFFF526C) else Color(0xFFE60026)
    MusicTrackSource.KUGOU -> if (dark) Color(0xFF64BCFF) else Color(0xFF007ACC)
    MusicTrackSource.QQMUSIC -> if (dark) Color(0xFF65E4AA) else Color(0xFF22B56E)
    // 与 App 图标 hourchord_logo.png 主底色 #6A1320 同款酒红色；暗色下适度提亮保证对比度且区分网易云亮红
    MusicTrackSource.LOCAL -> if (dark) Color(0xFFC44D5E) else Color(0xFF6A1320)
}

internal object MusicBrandPalette {
    val netease = MusicBrandColors(
        primary = Color(0xFFE60026),
        textLight = Color(0xFFB51B37),
        textDark = Color(0xFFFF8391),
        loginGradStart = Color(0xFFBD3447),
        loginGradEnd = Color(0xFF9A3049),
    )
    val kugou = MusicBrandColors(
        primary = Color(0xFF008CFA),
        textLight = Color(0xFF0068BD),
        textDark = Color(0xFF64BCFF),
        loginGradStart = Color(0xFF1979B8),
        loginGradEnd = Color(0xFF236299),
    )
    val qqmusic = MusicBrandColors(
        primary = Color(0xFF31C27C),
        textLight = Color(0xFF087B4B),
        textDark = Color(0xFF65E4AA),
        loginGradStart = Color(0xFF187F5C),
        loginGradEnd = Color(0xFF1B6958),
    )
    val local = MusicBrandColors(
        primary = Color(0xFF7E1929),
        textLight = Color(0xFF6A1320),
        textDark = Color(0xFFD96A7B),
        loginGradStart = Color(0xFF7E1929),
        loginGradEnd = Color(0xFF5D111E),
    )
    val combined = MusicBrandColors(
        primary = Color(0xFF3A3A3C),
        textLight = Color(0xFF1C1C1E),
        textDark = Color(0xFFF2F2F7),
        loginGradStart = Color(0xFF2C2C2E),
        loginGradEnd = Color(0xFF1C1C1E),
    )

    fun forPlatform(platform: MusicPlatform): MusicBrandColors = when (platform) {
        MusicPlatform.NETEASE -> netease
        MusicPlatform.KUGOU -> kugou
        MusicPlatform.QQMUSIC -> qqmusic
    }

    fun forSource(source: MusicTrackSource): MusicBrandColors = when (source) {
        MusicTrackSource.NETEASE -> netease
        MusicTrackSource.KUGOU -> kugou
        MusicTrackSource.QQMUSIC -> qqmusic
        MusicTrackSource.LOCAL -> local
    }

    fun forPlaylistScope(scope: MusicPlaylistScope): MusicBrandColors = when (scope) {
        MusicPlaylistScope.COMBINED -> combined
        MusicPlaylistScope.NETEASE -> netease
        MusicPlaylistScope.KUGOU -> kugou
        MusicPlaylistScope.QQMUSIC -> qqmusic
        MusicPlaylistScope.LOCAL -> local
    }

    @DrawableRes
    fun brandDrawable(platform: MusicPlatform): Int = when (platform) {
        MusicPlatform.NETEASE -> R.drawable.ic_brand_netease
        MusicPlatform.KUGOU -> R.drawable.ic_brand_kugou
        MusicPlatform.QQMUSIC -> R.drawable.ic_brand_qqmusic
    }
}

/** 原色品牌图标组件（不加主题滤镜，保持原授权品牌视觉）。 */
@Composable
internal fun MusicPlatformIcon(
    platform: MusicPlatform,
    size: Dp = 20.dp,
    modifier: Modifier = Modifier,
) {
    val radius = (size.value * 0.24f).dp
    Image(
        painter = painterResource(MusicBrandPalette.brandDrawable(platform)),
        contentDescription = platform.label,
        contentScale = ContentScale.Fit,
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(radius)),
    )
}

@Composable
internal fun MusicSourceIcon(source: MusicTrackSource, size: Dp = 15.dp) {
    val platform = source.toPlatformOrNull()
    if (platform != null) {
        MusicPlatformIcon(platform, size)
    } else {
        Artwork(
            R.drawable.hourchord_logo, "本地音频",
            Modifier.size(size).clip(RoundedCornerShape((size.value * 0.24f).dp)),
            size,
        )
    }
}

/** 品牌带字徽标（用于账号页、搜索结果标题、歌单头部）。 */
@Composable
internal fun MusicPlatformBadge(
    platform: MusicPlatform,
    modifier: Modifier = Modifier,
) {
    val dark = LocalDark.current
    val palette = MusicBrandPalette.forPlatform(platform)
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(palette.softBg(dark))
            .border(1.dp, palette.border(dark), RoundedCornerShape(999.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        MusicPlatformIcon(platform = platform, size = 15.dp)
        Text(
            text = platform.shortLabel,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = palette.text(dark),
            maxLines = 1,
        )
    }
}

/** 统一音源来源小标签（迷你播放条、全屏黑胶页、播放队列与综合歌单复用）。 */
@Composable
internal fun MusicSourceTag(
    source: MusicTrackSource,
    modifier: Modifier = Modifier,
) {
    val dark = LocalDark.current
    val palette = MusicBrandPalette.forSource(source)
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(palette.softBg(dark))
            .padding(horizontal = 5.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        MusicSourceIcon(source, size = 12.dp)
        Text(
            text = if (source == MusicTrackSource.LOCAL) "本地" else source.label,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            color = palette.text(dark),
            maxLines = 1,
        )
    }
}

/** 亮金会员徽标，同样用于账号面板和歌单入口。 */
@Composable
internal fun MusicMembershipBadge(
    membership: MusicMembership,
    modifier: Modifier = Modifier,
) {
    val dark = LocalDark.current
    when (membership) {
        MusicMembership.VIP, MusicMembership.SVIP -> {
            val brush = Brush.linearGradient(
                0f to Color(0xFFFFF0A3),
                0.47f to Color(0xFFFFD43B),
                1f to Color(0xFFFFB600),
            )
            val fg = Color(0xFF493000)
            val shape = RoundedCornerShape(50)
            Box(
                modifier = modifier
                    .clip(shape)
                    .background(brush)
                    .border(0.75.dp, Color(0xFFFFE37D), shape)
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            ) {
                Text(
                    text = membership.label,
                    fontSize = 10.sp,
                    lineHeight = 12.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = fg,
                    maxLines = 1,
                )
            }
        }
        MusicMembership.REGULAR, MusicMembership.UNKNOWN -> {
            val bg = if (dark) Color(0x26FFFFFF) else Color(0x14000000)
            val fg = if (dark) Color(0xFFB5C4D8) else Color(0xFF5C6B7C)
            Box(
                modifier = modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(bg)
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            ) {
                Text(
                    text = membership.label,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    color = fg,
                    maxLines = 1,
                )
            }
        }
    }
}

/** 列表歌曲行轻量 VIP 描边小标。 */
@Composable
internal fun MusicVipTrackPill(modifier: Modifier = Modifier) {
    val dark = LocalDark.current
    val stroke = if (dark) Color(0xFFFFD43B) else Color(0xFFDFA400)
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(50),
        color = stroke.copy(alpha = if (dark) 0.16f else 0.10f),
        border = BorderStroke(0.8.dp, stroke.copy(alpha = 0.7f)),
    ) {
        Text(
            text = "VIP",
            fontSize = 9.sp,
            lineHeight = 11.sp,
            fontWeight = FontWeight.Bold,
            color = if (dark) Color(0xFFFFDF63) else Color(0xFF725100),
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
        )
    }
}

/** 官方音乐/社交 App 安装检测与二维码存图唤起工具（配合 AndroidManifest <queries>）。 */
internal object MusicOfficialApps {
    const val PKG_NETEASE = "com.netease.cloudmusic"
    const val PKG_QQ = "com.tencent.mobileqq"
    const val PKG_WECHAT = "com.tencent.mm"
    const val PKG_KUGOU = "com.kugou.android"

    fun isInstalled(context: Context, packageName: String): Boolean = runCatching {
        context.packageManager.getPackageInfo(packageName, 0)
        true
    }.getOrDefault(false)

    fun launchApp(context: Context, packageName: String): Boolean = runCatching {
        val intent = context.packageManager.getLaunchIntentForPackage(packageName) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        true
    }.getOrDefault(false)

    /** 将登录二维码位图保存到系统相册（Pictures/Hourchord），Android 9 由界面按需申请写入权限。 */
    fun saveQrBitmapToGallery(context: Context, bitmap: Bitmap, filePrefix: String): Result<String> = runCatching {
        val name = "${filePrefix}_${System.currentTimeMillis()}.png"
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Hourchord")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("无法创建相册图片")
        try {
            resolver.openOutputStream(uri)?.use { out ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) { "保存二维码失败" }
            } ?: error("无法写入相册")
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                check(resolver.update(uri, values, null, null) == 1) { "发布相册图片失败" }
            }
        } catch (error: Exception) {
            resolver.delete(uri, null, null)
            throw error
        }
        name
    }
}

internal fun Modifier.musicCurrentStripe(
    active: Boolean,
    color: Color,
    barHeight: Dp = 32.dp,
): Modifier = if (!active) this else this.drawBehind {
    val barW = 3.5.dp.toPx()
    val barH = barHeight.toPx().coerceAtMost(size.height)
    val left = 3.5.dp.toPx()
    val top = (size.height - barH) / 2f
    drawRoundRect(
        color = color,
        topLeft = Offset(left, top),
        size = Size(barW, barH),
        cornerRadius = CornerRadius(barW / 2f, barW / 2f),
    )
}
