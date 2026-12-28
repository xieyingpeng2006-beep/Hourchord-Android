package com.hourchord.android

import android.graphics.Bitmap
import android.util.LruCache
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.createBitmap
import androidx.navigation.NavController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

internal val LocalAppearance = compositionLocalOf { AppAppearance() }
internal const val APPEARANCE_ROUTE = "appearance"

internal val WallpaperNight = Color(0xFF000000)
private val wallpaperWine = Color(0xFF9E1F33)
private val wallpaperAmber = Color(0xFFE8A33D)

private val wallpaperCache = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
    override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
}

private fun Modifier.wallpaperPreset(preset: WallpaperPreset, dark: Boolean) = drawWithCache {
    onDrawBehind(wallpaperPaint(preset, dark, size))
}

private fun DrawScope.drawSoftEllipse(
    brush: Brush,
    centerX: Float,
    centerY: Float,
    radiusX: Float,
    radiusY: Float,
) {
    translate(centerX, centerY) {
        scale(radiusX.coerceAtLeast(1f), radiusY.coerceAtLeast(1f), pivot = Offset.Zero) {
            drawCircle(brush, 1f, Offset.Zero)
        }
    }
}

private fun softRadial(color: Color, peakAlpha: Float, midAlpha: Float = peakAlpha * 0.42f): Brush =
    Brush.radialGradient(
        0.0f to color.copy(alpha = peakAlpha),
        0.48f to color.copy(alpha = midAlpha),
        0.84f to color.copy(alpha = peakAlpha * 0.08f),
        1.0f to Color.Transparent,
        center = Offset.Zero,
        radius = 1f,
    )

private fun paintBlock(block: DrawScope.() -> Unit): DrawScope.() -> Unit = block

private fun wallpaperPaint(preset: WallpaperPreset, dark: Boolean, size: Size): DrawScope.() -> Unit {
    if (size.isEmpty()) return {}
    val w = size.width
    val h = size.height
    val end = Offset(w * 0.88f, h)
    return when (preset) {
        WallpaperPreset.PURE -> {
            val solid = if (dark) WallpaperNight else Color(0xFFF2F2F7)
            paintBlock { drawRect(solid) }
        }

        WallpaperPreset.SILK -> {
            val grad = if (dark) {
                Brush.linearGradient(
                    0f to Color(0xFF17171A),
                    0.48f to Color(0xFF09090B),
                    1f to WallpaperNight,
                    start = Offset.Zero,
                    end = end,
                )
            } else {
                Brush.linearGradient(
                    0f to Color(0xFFF8F6F2),
                    0.52f to Color(0xFFF1EEE8),
                    1f to Color(0xFFE9E5DD),
                    start = Offset.Zero,
                    end = end,
                )
            }
            val topSpot = softRadial(
                if (dark) Color(0xFF28282D) else Color(0xFFFFFFFF),
                peakAlpha = if (dark) 0.56f else 0.72f,
            )
            val lowSpot = softRadial(
                if (dark) Color(0xFF1D1A18) else Color(0xFFE8D9CA),
                peakAlpha = if (dark) 0.48f else 0.34f,
            )
            paintBlock {
                drawRect(grad)
                drawSoftEllipse(topSpot, w * 0.16f, h * 0.14f, w * 0.85f, h * 0.55f)
                drawSoftEllipse(lowSpot, w * 0.88f, h * 0.86f, w * 0.78f, h * 0.52f)
            }
        }

        WallpaperPreset.WINE_MIST -> {
            val base = if (dark) WallpaperNight else Color(0xFFF6F2F0)
            val wash = if (dark) {
                Brush.linearGradient(
                    0f to Color(0xFF120609),
                    0.55f to WallpaperNight,
                    1f to Color(0xFF0A0603),
                    start = Offset(w, 0f),
                    end = Offset(0f, h),
                )
            } else {
                Brush.linearGradient(
                    0f to Color(0xFFF9F3EC),
                    0.52f to base,
                    1f to Color(0xFFF4EAEB),
                    start = Offset(w, 0f),
                    end = Offset(0f, h),
                )
            }
            val topWarm = softRadial(
                if (dark) Color(0xFF56111E) else Color(0xFFF3D5AE),
                peakAlpha = if (dark) 0.64f else 0.42f,
            )
            val bottomWine = softRadial(
                if (dark) Color(0xFF332011) else Color(0xFFDBA6B0),
                peakAlpha = if (dark) 0.46f else 0.32f,
            )
            paintBlock {
                drawRect(wash)
                drawSoftEllipse(topWarm, w * 0.92f, h * 0.08f, w * 0.86f, h * 0.58f)
                drawSoftEllipse(bottomWine, w * 0.08f, h * 0.90f, w * 0.88f, h * 0.58f)
            }
        }

        WallpaperPreset.MORNING_FOG -> {
            val grad = if (dark) {
                Brush.verticalGradient(
                    0f to Color(0xFF131B24),
                    0.54f to Color(0xFF07090C),
                    1f to WallpaperNight,
                )
            } else {
                Brush.verticalGradient(
                    0f to Color(0xFFECEFF4),
                    0.48f to Color(0xFFF5F7FA),
                    1f to Color(0xFFE3E8EF),
                )
            }
            val mist = softRadial(
                if (dark) Color(0xFF1D2936) else Color(0xFFFFFFFF),
                peakAlpha = if (dark) 0.56f else 0.72f,
            )
            val silver = softRadial(
                if (dark) Color(0xFF10151C) else Color(0xFFCFD8E3),
                peakAlpha = if (dark) 0.40f else 0.40f,
            )
            paintBlock {
                drawRect(grad)
                drawSoftEllipse(mist, w * 0.50f, h * 0.16f, w * 0.90f, h * 0.48f)
                drawSoftEllipse(silver, w * 0.82f, h * 0.88f, w * 0.82f, h * 0.46f)
            }
        }

        WallpaperPreset.SAGE -> {
            val base = if (dark) WallpaperNight else Color(0xFFF1F4F0)
            val sageSpot = softRadial(
                if (dark) Color(0xFF13261C) else Color(0xFFCDE0CF),
                peakAlpha = if (dark) 0.76f else 0.52f,
            )
            val stoneSpot = softRadial(
                if (dark) Color(0xFF1C1913) else Color(0xFFE9E3D7),
                peakAlpha = if (dark) 0.48f else 0.44f,
            )
            paintBlock {
                drawRect(base)
                drawSoftEllipse(sageSpot, w * 0.12f, h * 0.10f, w * 0.90f, h * 0.58f)
                drawSoftEllipse(stoneSpot, w * 0.90f, h * 0.86f, w * 0.86f, h * 0.54f)
            }
        }

        WallpaperPreset.SAND_DUNE -> {
            val base = if (dark) {
                Brush.linearGradient(listOf(Color(0xFF140F0A), Color(0xFF070503), WallpaperNight), Offset.Zero, end)
            } else {
                Brush.linearGradient(listOf(Color(0xFFF7F2EA), Color(0xFFF2ECE2), Color(0xFFEBE2D5)), Offset.Zero, end)
            }
            val ridgeA = softRadial(
                if (dark) Color(0xFF2D2217) else Color(0xFFE0CEB8),
                peakAlpha = if (dark) 0.72f else 0.48f,
            )
            val ridgeB = softRadial(
                if (dark) Color(0xFF1C150E) else Color(0xFFFCF8F2),
                peakAlpha = if (dark) 0.56f else 0.65f,
            )
            paintBlock {
                drawRect(base)
                drawSoftEllipse(ridgeA, w * 0.86f, h * 0.24f, w * 0.96f, h * 0.56f)
                drawSoftEllipse(ridgeB, w * 0.14f, h * 0.78f, w * 0.98f, h * 0.54f)
            }
        }

        WallpaperPreset.CURVES -> {
            val base = if (dark) WallpaperNight else Color(0xFFF5F1F1)
            val background = Brush.linearGradient(
                0f to lerp(base, wallpaperWine, if (dark) 0.10f else 0.08f),
                0.52f to base,
                1f to lerp(base, wallpaperAmber, if (dark) 0.09f else 0.10f),
                start = Offset.Zero,
                end = end,
            )
            val wineArc = Brush.radialGradient(
                0.24f to lerp(base, wallpaperWine, if (dark) 0.42f else 0.32f),
                0.76f to lerp(base, wallpaperWine, if (dark) 0.22f else 0.16f),
                0.98f to lerp(base, wallpaperWine, if (dark) 0.08f else 0.06f),
                1f to Color.Transparent,
                center = Offset.Zero,
                radius = 1f,
            )
            val amberArc = Brush.radialGradient(
                0.18f to lerp(base, wallpaperAmber, if (dark) 0.30f else 0.34f),
                0.68f to lerp(base, wallpaperAmber, if (dark) 0.16f else 0.22f),
                0.98f to lerp(base, wallpaperAmber, if (dark) 0.06f else 0.08f),
                1f to Color.Transparent,
                center = Offset.Zero,
                radius = 1f,
            )
            paintBlock {
                drawRect(background)
                drawSoftEllipse(wineArc, -w * 0.12f, h * 1.04f, w * 1.00f, h * 0.70f)
                drawSoftEllipse(amberArc, w * 1.02f, -h * 0.08f, w * 0.82f, h * 0.58f)
            }
        }

        WallpaperPreset.ORIGINAL -> {
            val stops = if (dark) {
                listOf(Color(0xFF171719), Color(0xFF0B0B0D), WallpaperNight)
            } else {
                listOf(Color.White, Color(0xFFF2F2F5), Color(0xFFE5E6EA))
            }
            val gradient = Brush.linearGradient(stops, start = Offset.Zero, end = end)
            paintBlock { drawRect(gradient) }
        }
    }
}

internal fun wallpaperEdgeColor(selection: WallpaperSelection, dark: Boolean, top: Boolean): Color {
    if (selection.active != null) return if (dark) Color(0xFF000000) else Color(0xFFF2F2F7)
    return when (selection.preset) {
        WallpaperPreset.PURE -> if (dark) Color(0xFF000000) else Color(0xFFF2F2F7)
        WallpaperPreset.SILK -> if (dark) {
            if (top) Color(0xFF17171A) else Color(0xFF000000)
        } else {
            if (top) Color(0xFFF8F6F2) else Color(0xFFE9E5DD)
        }
        WallpaperPreset.WINE_MIST -> if (dark) {
            if (top) Color(0xFF28080F) else Color(0xFF160E07)
        } else {
            if (top) Color(0xFFF7ECE0) else Color(0xFFEFE3E5)
        }
        WallpaperPreset.MORNING_FOG -> if (dark) {
            if (top) Color(0xFF131B24) else Color(0xFF000000)
        } else {
            if (top) Color(0xFFEEF1F5) else Color(0xFFE3E8EF)
        }
        WallpaperPreset.SAGE -> if (dark) {
            if (top) Color(0xFF0C1811) else Color(0xFF080705)
        } else {
            if (top) Color(0xFFE5EDE5) else Color(0xFFEDEAE2)
        }
        WallpaperPreset.SAND_DUNE -> if (dark) {
            if (top) Color(0xFF1A140D) else Color(0xFF090705)
        } else {
            if (top) Color(0xFFF6F1E9) else Color(0xFFEEE5D8)
        }
        WallpaperPreset.CURVES -> if (dark) {
            if (top) Color(0xFF181109) else Color(0xFF21070C)
        } else {
            if (top) Color(0xFFF7EFE4) else Color(0xFFEEDDE0)
        }
        WallpaperPreset.ORIGINAL -> if (dark) {
            if (top) Color(0xFF171719) else Color(0xFF000000)
        } else {
            if (top) Color(0xFFFFFFFF) else Color(0xFFE5E6EA)
        }
    }
}

@Composable
internal fun rememberWallpaperImage(fileName: String?): Bitmap? {
    val context = LocalContext.current.applicationContext
    return key(fileName) {
        val image by produceState(fileName?.let(wallpaperCache::get), fileName) {
            if (fileName != null && value == null) {
                value = withContext(Dispatchers.IO) { decodeWallpaper(context, fileName) }
                    ?.also { wallpaperCache.put(fileName, it) }
            }
        }
        image
    }
}

private fun wallpaperScrim(dark: Boolean) =
    if (dark) Color(0xFF000000).copy(alpha = 0.56f) else Color(0xFFF2F2F7).copy(alpha = 0.44f)

@Composable
internal fun WallpaperLayer(target: WallpaperTarget, modifier: Modifier = Modifier, play: Boolean = true) {
    val selection = LocalAppearance.current[target]
    val dark = LocalDark.current
    val source = LocalGlassScene.current
    val bitmap = if (source?.target == target) source.image else rememberWallpaperImage(selection.active?.fileName)
    Box(modifier.wallpaperPreset(selection.preset, dark)) {
        if (bitmap != null) {
            Image(remember(bitmap) { bitmap.asImageBitmap() }, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
            val active = selection.active
            if (play && active?.animated == true && LocalAppearance.current.motionEnabled) {
                MovingWallpaper(active.fileName, Modifier.matchParentSize())
            }
            Box(Modifier.matchParentSize().background(wallpaperScrim(dark)))
        }
    }
}

internal fun renderWallpaperTexture(preset: WallpaperPreset, dark: Boolean, photo: Bitmap?, width: Int, height: Int): Bitmap {
    val result = createBitmap(width, height)
    val dimensions = Size(width.toFloat(), height.toFloat())
    CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(result.asImageBitmap()), dimensions) {
        wallpaperPaint(preset, dark, dimensions).invoke(this)
        if (photo != null) {
            val scale = maxOf(width.toFloat() / photo.width, height.toFloat() / photo.height)
            val croppedWidth = (width / scale).roundToInt().coerceIn(1, photo.width)
            val croppedHeight = (height / scale).roundToInt().coerceIn(1, photo.height)
            drawImage(
                photo.asImageBitmap(),
                srcOffset = IntOffset((photo.width - croppedWidth) / 2, (photo.height - croppedHeight) / 2),
                srcSize = IntSize(croppedWidth, croppedHeight),
                dstOffset = IntOffset.Zero,
                dstSize = IntSize(width, height),
            )
            drawRect(wallpaperScrim(dark))
        }
    }
    return result
}

@Composable
internal fun appearanceSurface(color: Color, alpha: Float): Color =
    if (LocalAppearance.current.effectiveMaterial == SurfaceMaterial.SOLID) color else color.copy(alpha = alpha)

@Composable
internal fun WallpaperSettingsScreen(snapshot: Snapshot, model: WorkbenchModel, nav: NavController) {
    val appearance = LocalAppearance.current
    val colors = MaterialTheme.colorScheme
    val hc = hcColors
    val dark = LocalDark.current
    var target by rememberSaveable { mutableStateOf(WallpaperTarget.APP) }
    var pendingTarget by rememberSaveable { mutableStateOf<WallpaperTarget?>(null) }
    var importing by remember { mutableStateOf(false) }
    var resetConfirm by remember { mutableStateOf<WallpaperTarget?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val chosen = pendingTarget
        pendingTarget = null
        if (uri != null && chosen != null) {
            importing = true
            model.importWallpaper(chosen, uri) { importing = false }
        }
    }
    val selection = appearance[target]
    Page("背景与显示", back = { nav.popBackStack() }) {
        ScrollChips(WallpaperTarget.entries.map { it.label }, target.label) { label ->
            target = WallpaperTarget.entries.first { it.label == label }
        }
        SectionTitle("简约背景预设")
        Panel {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                WallpaperPreset.entries.chunked(2).forEach { pair ->
                    Row(
                        modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Max),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        pair.forEach { preset ->
                            WallpaperPresetCard(
                                preset = preset,
                                selected = preset == selection.preset,
                                dark = dark,
                                onClick = { model.setWallpaperPreset(target, preset) },
                                modifier = Modifier.weight(1f).fillMaxHeight(),
                            )
                        }
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
            HcInsetDivider()
            if (selection.active != null) Muted("当前${selection.active.format} · ${selection.active.title}。恢复默认后应用所选预设。", small = true)
            Muted("JPG、PNG、GIF 或静音播放的 MP4，最多 25 MiB。动图和视频最高 1080p，视频限 60 秒。仅保存在本机。", small = true)
            if (selection.active?.animated == true) {
                SettingsSwitch("播放动态背景", "三处背景共用。切到后台暂停，关闭系统动画时显示静态画面。", appearance.motionEnabled) {
                    model.setting(WALLPAPER_MOTION_OPTION, if (it) "on" else "off")
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                PrimaryButton(enabled = !importing, onClick = {
                    pendingTarget = target
                    picker.launch(arrayOf("image/jpeg", "image/png", "image/gif", "video/mp4"))
                }) { Text(if (importing) "正在导入…" else "选择背景") }
                if (selection.active != null) LinkButton(onClick = { resetConfirm = target }, enabled = !importing) { Text("恢复默认") }
            }
        }
        if (selection.history.isNotEmpty()) {
            SectionTitle("${target.label}背景历史")
            Panel {
                selection.history.forEachIndexed { idx, item ->
                    if (idx > 0) HcInsetDivider()
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(item.title, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        TextButton(enabled = !importing && item.fileName != selection.active?.fileName,
                            onClick = { model.reuseWallpaper(target, item.fileName) }) {
                            Text(if (item.fileName == selection.active?.fileName) "使用中" else "应用")
                        }
                        ActionIcon(onClick = { model.forgetWallpaper(target, item.fileName) }, enabled = !importing) {
                            Icon(AppIcons.DeleteOutline, "从历史移除 ${item.title}", Modifier.size(18.dp), tint = hc.secondaryLabel)
                        }
                    }
                }
            }
        }
        SectionTitle("界面材质")
        Panel {
            ScrollChips(SurfaceMaterial.entries.map { it.label }, appearance.material.label) { label ->
                model.setting(SURFACE_MATERIAL_OPTION, SurfaceMaterial.entries.first { it.label == label }.code)
            }
            Muted(if (appearance.reduceTransparency) "已开启减少透明效果，界面当前使用实色。" else appearance.material.detail, small = true)
            HcInsetDivider()
            SettingsSwitch("减少透明效果", "悬浮导航和卡片使用实色。", appearance.reduceTransparency) {
                model.setting(REDUCE_TRANSPARENCY_OPTION, if (it) "on" else "off")
            }
            HcInsetDivider()
            SettingsSwitch("保留迷你播放器", "选有曲目时，在一级页导航栏上方和音乐页底部显示播放控件。", appearance.keepMiniPlayer) {
                model.setting(KEEP_MINI_PLAYER_OPTION, if (it) "on" else "off")
            }
            val showMusic = snapshot.todayCardEnabled(TODAY_CARD_MUSIC_OPTION)
            HcInsetDivider()
            SettingsSwitch("今日显示音乐快览", "在「今日」显示歌曲信息和播放控件。", showMusic) {
                model.setting(TODAY_CARD_MUSIC_OPTION, if (it) "on" else "off")
            }
        }
    }
    resetConfirm?.let { resetTarget ->
        AlertDialog(
            onDismissRequest = { resetConfirm = null },
            title = { Text("恢复${resetTarget.label}默认背景？") },
            text = { Text("将应用所选预设，原图片仍可在背景历史中重新应用。") },
            confirmButton = { TextButton(onClick = { model.restoreWallpaper(resetTarget); resetConfirm = null }) { Text("恢复默认") } },
            dismissButton = { TextButton(onClick = { resetConfirm = null }) { Text("取消") } },
            containerColor = colors.surface,
        )
    }
}

@Composable
private fun WallpaperPresetCard(
    preset: WallpaperPreset,
    selected: Boolean,
    dark: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val hc = hcColors
    val cardShape = ContinuousRoundedShape(14.dp)
    val previewShape = ContinuousRoundedShape(10.dp)
    val miniGlassShape = ContinuousRoundedShape(7.dp)
    val miniGlassColor = if (dark) Color(0xFF1C1C1E).copy(alpha = 0.72f) else Color.White.copy(alpha = 0.76f)
    val miniHighlight = if (dark) Color.White.copy(alpha = 0.18f) else Color.White.copy(alpha = 0.85f)
    val skeletonTone = if (dark) Color.White.copy(alpha = 0.24f) else Color(0xFF1C1C1E).copy(alpha = 0.16f)

    Column(
        modifier = modifier
            .clip(cardShape)
            .background(if (selected) hc.accentSoft.copy(alpha = if (dark) 0.45f else 0.55f) else hc.fillSecondary)
            .border(
                width = if (selected) 1.5.dp else 0.5.dp,
                color = if (selected) hc.accent else hc.separator,
                shape = cardShape,
            )
            .actionFeedback(label = "选择背景 ${preset.label}", action = onClick)
            .padding(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(74.dp)
                .clip(previewShape)
                .wallpaperPreset(preset, dark)
                .border(0.5.dp, hc.separator.copy(alpha = 0.55f), previewShape),
        ) {
            // 迷你磨砂浮片示意：直观看清此背景下的磨砂透色效果
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 7.dp)
                    .clip(miniGlassShape)
                    .background(miniGlassColor)
                    .border(0.5.dp, miniHighlight, miniGlassShape)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Box(
                    Modifier
                        .fillMaxWidth(0.56f)
                        .height(3.5.dp)
                        .clip(CircleShape)
                        .background(skeletonTone),
                )
                Box(
                    Modifier
                        .fillMaxWidth(0.36f)
                        .height(3.dp)
                        .clip(CircleShape)
                        .background(skeletonTone.copy(alpha = skeletonTone.alpha * 0.75f)),
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(
                    preset.label,
                    fontSize = 13.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    color = hc.label,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    preset.tagline,
                    fontSize = 11.sp,
                    color = hc.secondaryLabel,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (selected) {
                Box(
                    modifier = Modifier
                        .size(18.dp)
                        .clip(CircleShape)
                        .background(hc.accentFill),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(AppIcons.Check, "当前预设", Modifier.size(12.dp), tint = hc.onAccentFill)
                }
            }
        }
    }
}
