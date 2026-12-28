package com.hourchord.android

import android.animation.ValueAnimator
import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

// 12 频段交错排布（中央承载低频主拍，左右肩位饱满承接中高频段，呈现单/双/三峰灵动起伏）
private val WaveBandOrder = intArrayOf(7, 9, 11, 5, 2, 0, 1, 3, 4, 10, 8, 6)

/** 校准封面取色的饱和度与明度（对齐 Windows 版 useRhythmArtwork.ts，避免浅米灰封面在亮色模式下发灰）。 */
private fun calibrateRhythmColor(raw: Color, dark: Boolean, fallback: Color): Color {
    val r = raw.red
    val g = raw.green
    val b = raw.blue
    val max = maxOf(r, g, b)
    val min = minOf(r, g, b)
    val delta = max - min
    val light = (max + min) * 0.5f
    val sat = if (delta < 0.001f) 0f else (delta / (1f - abs(2f * light - 1f))).coerceIn(0f, 1f)
    if (sat < 0.20f) {
        return lerp(fallback, raw, sat / 0.20f * 0.35f)
    }
    val hueRaw = when (max) {
        r -> ((g - b) / delta) % 6f
        g -> (b - r) / delta + 2f
        else -> (r - g) / delta + 4f
    }
    val hue = ((hueRaw * 60f) % 360f + 360f) % 360f
    val tunedSat = sat.coerceIn(0.58f, 0.88f)
    val tunedLight = if (dark) light.coerceIn(0.58f, 0.70f) else light.coerceIn(0.42f, 0.54f)
    return Color(hslToArgbLong(hue, tunedSat, tunedLight).toInt())
}

@Composable
internal fun MusicRhythmMenuItems(current: MusicRhythmMode, select: (MusicRhythmMode) -> Unit) {
    MusicRhythmMode.entries.forEach { mode ->
        DropdownMenuItem(
            text = { Text("律动光效：${mode.label}") },
            trailingIcon = { if (mode == current) Icon(AppIcons.Check, "已选中") },
            onClick = { select(mode) },
        )
    }
}

/** 解析双色流光配色（1:1 对齐 Windows 版 MusicRhythm：随专辑封面 / 固定色 / 关闭）。 */
@Composable
internal fun rememberRhythmColors(
    mode: MusicRhythmMode,
    accentArgb: Long,
    secondaryAccentArgb: Long,
    coverUrl: String = "",
): Pair<Color, Color>? {
    val dark = LocalDark.current
    var onlinePalette by remember(coverUrl, mode) {
        mutableStateOf(if (mode == MusicRhythmMode.ALBUM) OnlineImageCache.getPaletteSync(coverUrl) else null)
    }
    LaunchedEffect(coverUrl, mode, accentArgb) {
        if (mode == MusicRhythmMode.ALBUM && accentArgb == 0L && coverUrl.isNotBlank() && onlinePalette == null) {
            OnlineImageCache.load(coverUrl)
            onlinePalette = OnlineImageCache.getPaletteSync(coverUrl)
        }
    }
    return remember(mode, accentArgb, secondaryAccentArgb, onlinePalette, dark) {
        val defaultPrimary = if (dark) Color(0xFFE2687A) else Color(0xFF9E1F33)
        val defaultSecondary = if (dark) Color(0xFFF2B65A) else Color(0xFFE8A33D)
        when (mode) {
            MusicRhythmMode.OFF -> null
            MusicRhythmMode.FIXED -> defaultPrimary to defaultSecondary
            MusicRhythmMode.ALBUM -> {
                val pArgb = accentArgb.takeIf { it != 0L } ?: onlinePalette?.primaryArgb ?: 0L
                val sArgb = secondaryAccentArgb.takeIf { it != 0L } ?: onlinePalette?.secondaryArgb ?: 0L
                val primary = if (pArgb != 0L) {
                    calibrateRhythmColor(Color(pArgb.toInt()), dark, defaultPrimary)
                } else {
                    defaultPrimary
                }
                val secondary = if (sArgb != 0L) {
                    calibrateRhythmColor(Color(sArgb.toInt()), dark, defaultSecondary)
                } else {
                    defaultSecondary
                }
                primary to secondary
            }
        }
    }
}

@Composable
private fun rememberAudioMotion(enabled: Boolean): State<MusicAudioFrame> =
    if (enabled) MusicAudioFrame.flow.collectAsStateWithLifecycle() else remember { mutableStateOf(MusicAudioFrame.Silence) }

/**
 * 1:1 回归 Windows 版音乐播放背景三层结构（App.css + CoverImage.tsx + musicRhythm.css + MusicRhythm.tsx）：
 * 1) 底层：时弦标志性 蓝(#347DD5) × 暖珊瑚(#FF896A) 双弧几何壁纸；
 * 2) 中层：轻量预模糊专辑封面底纹（.mp-bg，亮色低透明度清透不发灰，暗色沉静通透）；
 * 3) 上层：双椭圆封面色律动呼吸层（.mp-rhythm-background，随低频平滑缩放与透明度呼吸）。
 */
@Composable
internal fun MusicRhythmBackdrop(
    mode: MusicRhythmMode,
    playing: Boolean,
    accentArgb: Long,
    secondaryAccentArgb: Long,
    coverUrl: String = "",
    modifier: Modifier = Modifier,
    motion: State<MusicAudioFrame>? = null,
    resolvedColors: Pair<Color, Color>? = null,
    coverFile: String = "",
) {
    val dark = LocalDark.current
    val animationsEnabled = ValueAnimator.areAnimatorsEnabled()
    val pair = resolvedColors ?: rememberRhythmColors(mode, accentArgb, secondaryAccentArgb, coverUrl)

    val blurredCover = rememberBlurredMusicCover(coverFile, coverUrl)

    Box(modifier) {
        WallpaperLayer(WallpaperTarget.MUSIC, Modifier.matchParentSize())
        // 中层：Windows 版 .mp-bg 柔焦模糊专辑封面底纹
        val coverBmp = blurredCover
        if (coverBmp != null && !coverBmp.isRecycled) {
            Image(
                painter = remember(coverBmp) { BitmapPainter(coverBmp.asImageBitmap()) },
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alpha = if (dark) 0.42f else 0.15f,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = 1.15f
                        scaleY = 1.15f
                    },
            )
            if (dark) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                0f to WallpaperNight.copy(alpha = 0.24f),
                                0.55f to WallpaperNight.copy(alpha = 0.30f),
                                1f to WallpaperNight.copy(alpha = 0.56f),
                            ),
                        ),
                )
            }
        }

        // 上层：Windows 版 .mp-rhythm-background 双椭圆律动呼吸层
        if (pair != null) {
            Box(Modifier.fillMaxSize().drawWithCache {
                if (size.isEmpty()) return@drawWithCache onDrawBehind {}
                val (primary, secondary) = pair
                val mainOrb = Brush.radialGradient(
                    0f to primary.copy(alpha = if (dark) 0.34f else 0.26f),
                    0.74f to Color.Transparent,
                    center = Offset.Zero,
                    radius = 1f,
                )
                val secondOrb = Brush.radialGradient(
                    0f to secondary.copy(alpha = if (dark) 0.32f else 0.24f),
                    0.76f to Color.Transparent,
                    center = Offset.Zero,
                    radius = 1f,
                )
                onDrawBehind {
                    val audio = motion?.value ?: MusicAudioFrame.Silence
                    val activeGlow = if (playing && animationsEnabled) {
                        (audio.bass * 0.72f + audio.beat * 0.28f).coerceIn(0f, 1f)
                    } else 0.14f
                    val layerOpacity = (0.18f + activeGlow * (if (dark) 0.72f else 0.56f)).coerceIn(0.18f, 0.90f)
                    val layerScale = 1f + activeGlow * 0.075f
                    scale(layerScale, layerScale, pivot = Offset(size.width * 0.5f, size.height * 0.55f)) {
                        translate(size.width * 0.30f, size.height * 0.45f) {
                            scale(size.width * 0.54f, size.height * 0.48f, pivot = Offset.Zero) {
                                drawCircle(mainOrb, 1f, Offset.Zero, alpha = layerOpacity)
                            }
                        }
                        translate(size.width * 0.68f, size.height * 0.78f) {
                            scale(size.width * 0.56f, size.height * 0.34f, pivot = Offset.Zero) {
                                drawCircle(secondOrb, 1f, Offset.Zero, alpha = layerOpacity)
                            }
                        }
                    }
                }
            })
        }
    }
}

@Composable
private fun rememberBlurredMusicCover(
    coverFile: String, coverUrl: String, fallbacks: List<String> = emptyList(),
): Bitmap? {
    val context = LocalContext.current
    var cover by remember(coverFile, coverUrl, fallbacks) {
        mutableStateOf(loadBlurredCoverBackdropSync(coverFile, coverUrl, fallbacks))
    }
    LaunchedEffect(coverFile, coverUrl, fallbacks) {
        if (cover == null && (coverFile.isNotBlank() || coverUrl.isNotBlank() || fallbacks.isNotEmpty())) {
            cover = loadBlurredCoverBackdrop(context, coverFile, coverUrl, fallbacks)
        }
    }
    return cover
}

@Composable
private fun ImmersivePlayerBackdrop(
    coverFile: String,
    coverUrl: String,
    coverFallbackUrls: List<String>,
    palette: Pair<Color, Color>?,
    playing: Boolean,
    showLyrics: Boolean,
    motion: State<MusicAudioFrame>,
) {
    val dark = LocalDark.current
    val custom = LocalAppearance.current[WallpaperTarget.FULL_PLAYER].active != null
    val cover = if (custom) null else rememberBlurredMusicCover(coverFile, coverUrl, coverFallbackUrls)
    val base = if (dark) Color(0xFF000000) else Color(0xFFF2F2F7)

    Box(Modifier.fillMaxSize()) {
        WallpaperLayer(WallpaperTarget.FULL_PLAYER, Modifier.matchParentSize())
        if (cover != null && !cover.isRecycled) {
            Image(
                painter = remember(cover) { BitmapPainter(cover.asImageBitmap()) },
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alpha = if (dark) 0.55f else 0.38f,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Box(Modifier.fillMaxSize().background(
            Brush.verticalGradient(
                0f to base.copy(alpha = if (dark) 0.18f else 0.12f),
                0.46f to base.copy(alpha = if (dark) 0.22f else 0.15f),
                0.82f to base.copy(alpha = if (dark) 0.45f else 0.28f),
                1f to base.copy(alpha = if (dark) 0.75f else 0.62f),
            ),
        ))
        if (palette != null) {
            PlayerBackdropGrain(
                colors = palette,
                playing = playing,
                showLyrics = showLyrics,
                motion = motion,
            )
        }
    }
}

@Composable
private fun PlayerBackdropGrain(
    colors: Pair<Color, Color>,
    playing: Boolean,
    showLyrics: Boolean,
    motion: State<MusicAudioFrame>,
) {
    val dark = LocalDark.current
    val phase = if (playing && ValueAnimator.areAnimatorsEnabled()) {
        rememberInfiniteTransition(label = "背景微粒").animateFloat(
            initialValue = 0f,
            targetValue = (2 * PI).toFloat(),
            animationSpec = infiniteRepeatable(tween(9_600, easing = LinearEasing)),
            label = "背景颗粒漂移",
        )
    } else null
    Box(Modifier.fillMaxSize().drawWithCache {
        if (size.isEmpty()) return@drawWithCache onDrawBehind {}
        val random = Random(15)
        val grain = Array(96) {
            val x = random.nextFloat()
            val y = (0.69f - x * 0.41f + (random.nextFloat() - 0.5f) * 0.47f).coerceIn(0.12f, 0.83f)
            val radius = (0.35f + random.nextFloat() * 0.84f).dp.toPx()
            Triple(Offset(x, y), radius, random.nextFloat())
        }
        val primary = if (dark) lerp(colors.first, Color.White, 0.58f) else colors.first
        val secondary = if (dark) lerp(colors.second, Color.White, 0.58f) else colors.second
        val ambientRadius = size.width * 0.80f
        fun ambient(color: Color) = Brush.radialGradient(
            listOf(color.copy(alpha = 0.65f), color.copy(alpha = 0.28f), Color.Transparent),
            center = Offset.Zero, radius = ambientRadius,
        )
        val upperGlow = ambient(colors.first)
        val lowerGlow = ambient(colors.second)
        val wash = Brush.linearGradient(
            0f to Color.Transparent,
            0.32f to colors.first.copy(alpha = 0.32f),
            0.69f to colors.second.copy(alpha = 0.30f),
            1f to Color.Transparent,
            start = Offset(0f, size.height * 0.70f),
            end = Offset(size.width, size.height * 0.13f),
        )
        onDrawBehind {
            val audio = motion.value
            val time = phase?.value ?: 0f
            val active = if (playing) 1f else 0.46f
            val volume = maxOf(audio.bass, audio.mid, audio.treble)
            val strength = active * (0.65f + volume * 0.35f)
            translate(size.width * (0.10f + 0.19f * sin(time)), size.height * (0.26f + 0.08f * sin(time))) {
                drawCircle(upperGlow, ambientRadius, Offset.Zero, alpha = strength)
            }
            translate(size.width * (0.90f - 0.19f * sin(time)), size.height * (0.68f - 0.08f * sin(time))) {
                drawCircle(lowerGlow, ambientRadius, Offset.Zero, alpha = strength)
            }
            drawRect(wash, alpha = active * (0.48f + audio.bass * 0.44f) * if (showLyrics) 0.55f else 1f)
            for ((point, radius, seed) in grain) {
                val edge = (abs(point.x - 0.50f) * 2f).coerceIn(0f, 1f)
                val lyricMask = if (showLyrics) 0.30f + edge * 0.63f else 1f
                val shimmer = 0.70f + 0.30f * sin(time + seed * 15f)
                val x = point.x + sin(time + seed * 6f) * (0.009f + audio.mid * 0.011f)
                val y = point.y + sin(time + seed * 9f) * (0.006f + audio.bass * 0.012f)
                val strength = (if (dark) 0.25f else 0.21f) + volume * 0.20f + audio.beat * seed * 0.18f
                drawCircle(
                    color = if (seed < point.x) secondary else primary,
                    radius = radius * (1f + audio.beat * seed * 0.45f),
                    center = Offset(x * size.width, y * size.height),
                    alpha = active * lyricMask * shimmer * strength,
                )
            }
        }
    })
}

private val MusicTrackInset = 8.dp

/** Draws a fixed progress rail with audio-driven, feathered light behind it. */
@Composable
private fun MusicSeekBar(
    trackKey: String,
    positionMs: Int,
    bufferedPositionMs: Int,
    durationMs: Int,
    enabled: Boolean,
    primaryColor: Color,
    secondaryColor: Color,
    onSeekCommit: (Int) -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    playing: Boolean = false,
    rhythmEnabled: Boolean = false,
    motion: State<MusicAudioFrame>? = null,
    onPreviewChange: (Int?) -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    val dark = LocalDark.current
    val haptic = LocalHapticFeedback.current
    val animationsEnabled = ValueAnimator.areAnimatorsEnabled()
    var draggingFraction by remember(trackKey) { mutableStateOf<Float?>(null) }

    val safeDuration = durationMs.coerceAtLeast(1)
    val liveFraction = (positionMs.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f)
    val bufferedFraction = (bufferedPositionMs.toFloat() / safeDuration.toFloat()).coerceIn(liveFraction, 1f)
    val shownFraction = draggingFraction ?: liveFraction
    val isDragging = draggingFraction != null
    val currentLiveFraction by rememberUpdatedState(liveFraction)
    val commitSeek by rememberUpdatedState(onSeekCommit)
    val updatePreview by rememberUpdatedState(onPreviewChange)
    val trackHeight by animateDpAsState(
        targetValue = when {
            compact && isDragging -> 3.5.dp
            compact -> 2.4.dp
            isDragging -> 5.5.dp
            else -> 3.6.dp
        },
        animationSpec = tween(140),
        label = "轨道粗细",
    )
    val thumbRadius by animateDpAsState(
        targetValue = when {
            compact && isDragging -> 5.dp
            compact -> 3.2.dp
            isDragging -> 7.5.dp
            else -> 5.2.dp
        },
        animationSpec = tween(140),
        label = "游标半径",
    )
    val wavePhase = if (rhythmEnabled && playing && animationsEnabled) {
        rememberInfiniteTransition(label = "进度波浪相位").animateFloat(
            initialValue = 0f,
            targetValue = (2 * PI).toFloat(),
            animationSpec = infiniteRepeatable(tween(4_800, easing = LinearEasing)),
            label = "波峰呼吸微移",
        )
    } else null

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(if (compact) 29.dp else 48.dp)
            .semantics {
                contentDescription = "播放进度"
                progressBarRangeInfo = ProgressBarRangeInfo(shownFraction, 0f..1f)
                if (enabled) {
                    setProgress { requested ->
                        commitSeek((requested.coerceIn(0f, 1f) * safeDuration).roundToInt())
                        true
                    }
                }
            }
            .pointerInput(enabled, safeDuration, trackKey) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val inset = MusicTrackInset.toPx()
                    val railWidth = (size.width - inset * 2f).coerceAtLeast(1f)
                    val thumbX = inset + railWidth * currentLiveFraction
                    val grabOffset = down.position.x - thumbX
                    if (abs(grabOffset) > 22.dp.toPx() || down.position.y !in 0f..size.height.toFloat()) {
                        return@awaitEachGesture
                    }
                    val start = awaitHorizontalTouchSlopOrCancellation(down.id) { change, _ -> change.consume() }
                        ?: return@awaitEachGesture
                    fun preview(x: Float) {
                        val fraction = ((x - grabOffset - inset) / railWidth).coerceIn(0f, 1f)
                        draggingFraction = fraction
                        updatePreview((fraction * safeDuration).roundToInt())
                    }
                    try {
                        preview(start.position.x)
                        val completed = horizontalDrag(start.id) { change ->
                            change.consume()
                            preview(change.position.x)
                        }
                        val target = draggingFraction
                        if (completed && target != null) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            commitSeek((target * safeDuration).roundToInt())
                        }
                    } finally {
                        draggingFraction = null
                        updatePreview(null)
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.fillMaxSize().drawWithCache {
            val cy = size.height * 0.66f
            val padX = MusicTrackInset.toPx()
            val barWidth = (size.width - padX * 2f).coerceAtLeast(1f)
            val endX = padX + barWidth
            val progressBrush = Brush.horizontalGradient(listOf(primaryColor, secondaryColor), startX = padX, endX = endX)

            val lightPrimary = if (dark) lerp(primaryColor, Color.White, 0.64f) else lerp(primaryColor, Color(0xFF1C1C1E), 0.14f)
            val lightSecondary = if (dark) lerp(secondaryColor, Color.White, 0.62f) else lerp(secondaryColor, Color(0xFF2C1E22), 0.13f)
            val lightMiddle = lerp(lightPrimary, lightSecondary, 0.42f)
            fun feather(color: Color) = Brush.radialGradient(
                0f to color,
                0.22f to color.copy(alpha = 0.93f),
                0.46f to color.copy(alpha = 0.48f),
                0.69f to color.copy(alpha = 0.10f),
                1f to Color.Transparent,
                center = Offset.Zero,
                radius = 1f,
            )
            val wash = feather(lightMiddle)
            val glowHeight = (if (compact) 17.dp else 30.dp).toPx()
            val ridge = Path()
            val fill = Path()
            val ridgeBrush = Brush.horizontalGradient(
                0f to Color.Transparent,
                0.16f to lightPrimary,
                0.5f to lightMiddle,
                0.84f to lightSecondary,
                1f to Color.Transparent,
                startX = padX,
                endX = padX + barWidth,
            )

            onDrawBehind {
                val hPx = trackHeight.toPx()
                val rPx = thumbRadius.toPx()
                val corner = CornerRadius(hPx / 2f, hPx / 2f)
                val filledW = barWidth * shownFraction
                val thumbX = padX + filledW

                if (rhythmEnabled && barWidth > 16f) {
                    val animated = playing && animationsEnabled
                    val audio = if (animated) motion?.value ?: MusicAudioFrame.Silence else MusicAudioFrame.Silence
                    val energy = sqrt(maxOf(audio.bass, audio.mid, audio.treble))
                    val phase = wavePhase?.value ?: 0f
                    val quietBreath = if (animated) (0.5f + sin(phase) * 0.5f) * (1f - energy) else 0f
                    val dragAlpha = if (isDragging) 0.58f else 1f
                    val idle = if (playing) 1f else 0.56f
                    val coreY = cy - hPx / 2f
                    translate(padX + barWidth * 0.5f, coreY) {
                        scale(barWidth * 0.51f, glowHeight * (0.39f + audio.bass * 0.25f), pivot = Offset.Zero) {
                            drawCircle(wash, 1f, Offset.Zero, alpha = (0.42f * idle + energy * 0.29f) * dragAlpha)
                        }
                    }
                    // An explicit light ridge keeps the effect legible before the first PCM frame.
                    ridge.rewind()
                    fill.rewind()
                    ridge.moveTo(padX, coreY)
                    for (sample in 1..72) {
                        val t = sample / 72f
                        val bandProgress = t * (WaveBandOrder.size - 1)
                        val band = bandProgress.toInt().coerceAtMost(WaveBandOrder.size - 2)
                        val blend = bandProgress - band
                        val level = audio.bands[WaveBandOrder[band]] * (1f - blend) +
                            audio.bands[WaveBandOrder[band + 1]] * blend
                        val shape = sin(t * PI.toFloat()).coerceAtLeast(0f)
                        val ripple = 0.64f + 0.36f * sin(t * 4f * PI.toFloat() - phase)
                        val height = shape * glowHeight * (
                            (if (playing) 0.31f else 0.19f) + ripple * (0.30f + quietBreath * 0.18f) +
                                level * 0.41f + audio.bass * 0.14f + audio.beat * 0.13f
                            ).coerceAtMost(0.91f)
                        ridge.lineTo(padX + barWidth * t, coreY - height)
                    }
                    fill.addPath(ridge)
                    fill.lineTo(padX + barWidth, coreY + hPx / 2f)
                    fill.lineTo(padX, coreY + hPx / 2f)
                    fill.close()
                    drawPath(fill, ridgeBrush, alpha = (0.38f * idle + energy * 0.22f) * dragAlpha)
                    drawPath(ridge, ridgeBrush, alpha = (0.22f + energy * 0.12f) * dragAlpha,
                        style = Stroke((if (compact) 3.dp else 5.dp).toPx(), cap = StrokeCap.Round))
                    drawPath(ridge, ridgeBrush, alpha = (if (playing) 0.88f else 0.55f) * dragAlpha,
                        style = Stroke((if (compact) 1.2.dp else 1.7.dp).toPx(), cap = StrokeCap.Round))
                }

                // 1) 底层半透明轨道
                drawRoundRect(
                    color = if (dark) Color.White.copy(alpha = 0.16f) else colors.onSurface.copy(alpha = 0.14f),
                    topLeft = Offset(padX, cy - hPx / 2f),
                    size = Size(barWidth, hPx),
                    cornerRadius = corner,
                )

                // 2) 中层缓冲进度条（在线流媒清晰可见）
                if (bufferedFraction > shownFraction) {
                    drawRoundRect(
                        color = primaryColor.copy(alpha = if (dark) 0.36f else 0.28f),
                        topLeft = Offset(padX, cy - hPx / 2f),
                        size = Size(barWidth * bufferedFraction, hPx),
                        cornerRadius = corner,
                    )
                }

                // 3) 顶层双色流光渐变已播进度
                if (filledW > 0.5f) {
                    drawRoundRect(
                        brush = progressBrush,
                        topLeft = Offset(padX, cy - hPx / 2f),
                        size = Size(filledW, hPx),
                        cornerRadius = corner,
                    )
                }

                // 4) 精致发光游标圆点
                if (enabled) {
                    drawCircle(
                        color = primaryColor.copy(alpha = if (isDragging) 0.36f else 0.24f),
                        radius = rPx * 1.78f,
                        center = Offset(thumbX, cy),
                    )
                    drawCircle(
                        color = Color.White,
                        radius = rPx,
                        center = Offset(thumbX, cy),
                    )
                    drawCircle(
                        color = primaryColor,
                        radius = rPx * 0.52f,
                        center = Offset(thumbX, cy),
                    )
                }
            }
        })
    }
}

/**
 * 底部常驻迷你播放条（点击展开全屏沉浸播放页）：
 * - 补齐「上一首」按键：上一首 | 播放/暂停 | 下一首 | 队列；
 * - 与全屏播放器共享随音乐扩散的轨道氛围光。
 */
@Composable
internal fun MusicMiniPlayerBar(
    playback: PlaybackStateSnapshot,
    rhythmMode: MusicRhythmMode,
    onOpenFull: () -> Unit,
    onPrev: () -> Unit,
    onTogglePlay: () -> Unit,
    onNext: () -> Unit,
    onOpenQueue: () -> Unit,
    onSeek: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val dark = LocalDark.current
    val liquid = LocalAppearance.current.effectiveMaterial == SurfaceMaterial.LIQUID
    val cardColor = if (dark) Color(0xFF1C1C1E) else Color.White
    val cardMaterial = if (liquid) Modifier.systemMaterial(cardColor, 0.92f, 18.dp) else Modifier
    val rhythmPair = rememberRhythmColors(
        mode = rhythmMode,
        accentArgb = playback.accentArgb,
        secondaryAccentArgb = playback.secondaryAccentArgb,
        coverUrl = playback.coverUrl,
    )
    val primaryAccent = rhythmPair?.first
        ?: if (playback.accentArgb != 0L) Color(playback.accentArgb.toInt()) else colors.primary
    val secondaryAccent = rhythmPair?.second ?: primaryAccent

    val playing = playback.isPlaying && playback.error == null && !playback.isPreparing
    val glowAlpha = if (playing) 0.48f else 0.25f
    val motion = rememberAudioMotion(playing && rhythmPair != null && ValueAnimator.areAnimatorsEnabled())

    // 外层不裁剪 Box，确保顶部进度条偏上的羽化极光波浪不被圆角卡片硬切边
    Box(modifier = modifier.fillMaxWidth()) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            color = if (liquid) Color.Transparent else cardColor,
            shadowElevation = if (rhythmPair != null && playback.isPlaying) 10.dp else 6.dp,
            border = BorderStroke(
                width = if (rhythmPair != null && playback.isPlaying) 1.3.dp else 1.dp,
                brush = if (rhythmPair != null) {
                    Brush.horizontalGradient(
                        listOf(
                            primaryAccent.copy(alpha = glowAlpha),
                            secondaryAccent.copy(alpha = glowAlpha),
                        ),
                    )
                } else {
                    Brush.horizontalGradient(listOf(colors.outlineVariant, colors.outlineVariant))
                },
            ),
        ) {
            Column(Modifier.fillMaxWidth().then(cardMaterial)) {
                // 为叠加在顶缘的进度条预留等高占位，避免与下方信息行重叠
                Spacer(Modifier.height(29.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .actionFeedback(label = "打开全屏播放页", action = onOpenFull)
                        .padding(start = 10.dp, end = 4.dp, top = 5.dp, bottom = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    TrackCoverImage(
                        coverFile = playback.coverFile,
                        coverUrl = playback.coverUrl,
                        fallbackCoverUrls = playback.coverFallbackUrls,
                        accentArgb = playback.accentArgb,
                        iconSize = 18.dp,
                        decodePx = 128,
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .border(1.5.dp, primaryAccent.copy(alpha = 0.55f), CircleShape),
                    )
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        Text(
                            text = playback.title.ifBlank { playback.source.label },
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val sub = when {
                            playback.error != null -> "播放异常"
                            playback.recoveryNotice != null -> playback.recoveryNotice
                            playback.isPreparing -> "正在加载音频…"
                            else -> playback.artist.ifBlank { playback.source.label }
                        }
                        Text(
                            text = sub,
                            fontSize = 11.sp,
                            color = if (playback.error != null) colors.error else colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    ActionIcon(onClick = onPrev, modifier = Modifier.size(34.dp)) {
                        Icon(AppIcons.SkipPrevious, "上一首", Modifier.size(19.dp))
                    }
                    ActionIcon(onClick = onTogglePlay, enabled = !playback.isPreparing, modifier = Modifier.size(36.dp)) {
                        AnimatedAppIcon(
                            AppIconMotion.Playback,
                            playback.isPlaying,
                            if (playback.isPlaying) "暂停" else "播放",
                        )
                    }
                    ActionIcon(onClick = onNext, modifier = Modifier.size(34.dp)) {
                        Icon(AppIcons.SkipNext, "下一首", Modifier.size(19.dp))
                    }
                    ActionIcon(onClick = onOpenQueue, modifier = Modifier.size(34.dp)) {
                        Icon(AppIcons.Checklist, "播放队列", Modifier.size(19.dp))
                    }
                }
            }
        }
        MusicSeekBar(
            trackKey = playback.currentQueueEntryId,
            positionMs = playback.positionMs,
            bufferedPositionMs = playback.bufferedPositionMs,
            durationMs = playback.durationMs,
            enabled = playback.durationMs > 0 && !playback.isPreparing && playback.error == null,
            primaryColor = primaryAccent,
            secondaryColor = secondaryAccent,
            onSeekCommit = onSeek,
            compact = true,
            playing = playing,
            rhythmEnabled = rhythmPair != null && playback.error == null,
            motion = motion,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(horizontal = 10.dp),
        )
    }
}

/**
 * 全屏沉浸音乐播放页（参考 Windows 版 MusicPlayer 全屏舞台）：
 * - 影院式封面底纹与渐变遮罩，保留黑胶与唱臂；
 * - 唱片态 ⇄ 沉浸歌词态（含滑动中线时间预览引导线与一键从该句起播）；
 * - 音频驱动的进度条柔光、原位恢复及曲库操作。
 */
@Composable
internal fun ImmersiveMusicPlayerOverlay(
    playback: PlaybackStateSnapshot,
    activeTrack: Entry?,
    rawLyrics: String,
    lyricOffsetMs: Int,
    rhythmMode: MusicRhythmMode,
    onChangeRhythmMode: (MusicRhythmMode) -> Unit,
    onClose: () -> Unit,
    onToggleFavorite: () -> Unit,
    onCycleRepeat: () -> Unit,
    onOpenQueue: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onEditMetadata: () -> Unit,
    onImportLrc: () -> Unit,
    onEditLyrics: () -> Unit,
    onSearchLyrics: () -> Unit,
    refreshingLocalInfo: Boolean,
    onChangeLyricOffset: (Int) -> Unit,
    onRelink: () -> Unit,
    onRemoveBroken: () -> Unit,
    onOpenAccounts: (MusicPlatform) -> Unit,
    compactMode: Boolean = false,
    onOpenMusicLibrary: (() -> Unit)? = null,
) {
    BackHandler(onBack = onClose)

    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val colors = MaterialTheme.colorScheme
    val dark = LocalDark.current
    val animationsEnabled = ValueAnimator.areAnimatorsEnabled()
    val bottomSafe = WindowInsets.navigationBars.only(WindowInsetsSides.Bottom)
        .union(WindowInsets.mandatorySystemGestures.only(WindowInsetsSides.Bottom))
        .asPaddingValues()
        .calculateBottomPadding()
    val dismissThresholdPx = with(density) { 108.dp.toPx() }
    val flingMinDragPx = with(density) { 48.dp.toPx() }
    val flingVelocityPx = with(density) { 820.dp.toPx() }
    var rawDragOffsetY by remember { mutableFloatStateOf(0f) }
    var draggingToDismiss by remember { mutableStateOf(false) }
    var dismissedByDrag by remember { mutableStateOf(false) }
    var rootTopPx by remember { mutableFloatStateOf(0f) }
    var topBarBottomPx by remember { mutableFloatStateOf(0f) }
    var stageBottomPx by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(dismissedByDrag) {
        if (dismissedByDrag) {
            delay(420L)
            rawDragOffsetY = 0f
            dismissedByDrag = false
        }
    }
    val displayOffsetY by if (draggingToDismiss || dismissedByDrag || !animationsEnabled) {
        rememberUpdatedState(rawDragOffsetY)
    } else {
        animateFloatAsState(rawDragOffsetY, tween(180, easing = FastOutSlowInEasing), label = "播放页下拉回弹")
    }

    var showLyricsStage by rememberSaveable(playback.trackId) { mutableStateOf(false) }
    val currentShowLyrics by rememberUpdatedState(showLyricsStage)
    val currentOnClose by rememberUpdatedState(onClose)
    var showOffsetDialog by rememberSaveable { mutableStateOf(false) }
    var moreMenuOpen by remember { mutableStateOf(false) }
    var showOnlineDetails by rememberSaveable(playback.source, playback.trackId) { mutableStateOf(false) }
    var seekPreviewMs by remember(playback.trackId) { mutableStateOf<Int?>(null) }

    val effectiveLyrics = remember(rawLyrics, playback.onlineLyrics) {
        rawLyrics.ifBlank { playback.onlineLyrics }
    }
    val parsedLyrics = remember(effectiveLyrics, lyricOffsetMs) { parseLyrics(effectiveLyrics, lyricOffsetMs) }
    val activeLyricIdx = remember(parsedLyrics, playback.positionMs) {
        activeLyricIndex(parsedLyrics, playback.positionMs)
    }

    val rhythmPair = rememberRhythmColors(
        mode = rhythmMode,
        accentArgb = playback.accentArgb,
        secondaryAccentArgb = playback.secondaryAccentArgb,
        coverUrl = playback.coverUrl,
    )
    val primaryAccent = rhythmPair?.first
        ?: if (playback.accentArgb != 0L) Color(playback.accentArgb.toInt()) else colors.primary
    val secondaryAccent = rhythmPair?.second ?: primaryAccent

    val duration = playback.durationMs.coerceAtLeast(0)
    val shownPos = (seekPreviewMs ?: playback.positionMs).coerceIn(0, duration.coerceAtLeast(1))
    val repeatIcon = when (playback.repeatMode) {
        MusicRepeatMode.LIST -> AppIcons.Repeat
        MusicRepeatMode.SINGLE -> AppIcons.RepeatOne
        MusicRepeatMode.SHUFFLE -> AppIcons.Shuffle
    }
    val isLocal = playback.source == MusicTrackSource.LOCAL
    val playing = playback.isPlaying && playback.error == null && !playback.isPreparing
    val motion = rememberAudioMotion(playing && rhythmPair != null && animationsEnabled)
    val openTrackDetails = {
        if (activeTrack != null) onEditMetadata() else showOnlineDetails = true
    }

    // 外层静止容器承接下拉收起手势（避免随 translationY 自移动引起坐标反馈抵消），并阻断未消费触控穿透底层页面。
    Box(
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned { coords -> rootTopPx = coords.positionInRoot().y }
            .pointerInput(dismissThresholdPx) {
                val touchSlop = viewConfiguration.touchSlop
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    val startX = down.position.x
                    val startY = down.position.y
                    val inTopBar = topBarBottomPx > 0f && startY <= topBarBottomPx
                    val inVinylStage = !currentShowLyrics && stageBottomPx > 0f && startY < stageBottomPx
                    if (!inTopBar && !inVinylStage) return@awaitEachGesture
                    val pointerId = down.id
                    var activeDrag = false
                    var lastY = startY
                    var lastTime = down.uptimeMillis
                    var velocityY = 0f
                    try {
                        while (true) {
                            val event = awaitPointerEvent(pass = PointerEventPass.Initial)
                            val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                            if (!change.pressed) {
                                if (activeDrag) {
                                    draggingToDismiss = false
                                    val shouldDismiss = rawDragOffsetY >= dismissThresholdPx ||
                                        (rawDragOffsetY >= flingMinDragPx && velocityY >= flingVelocityPx)
                                    if (shouldDismiss) {
                                        dismissedByDrag = true
                                        currentOnClose()
                                    } else {
                                        rawDragOffsetY = 0f
                                    }
                                    change.consume()
                                }
                                break
                            }
                            val totalDy = change.position.y - startY
                            val totalDx = change.position.x - startX
                            if (!activeDrag) {
                                if (totalDy > touchSlop && totalDy > abs(totalDx) * 1.15f) {
                                    activeDrag = true
                                    draggingToDismiss = true
                                } else if (abs(totalDx) > touchSlop || totalDy < -touchSlop) {
                                    break
                                }
                            }
                            if (activeDrag) {
                                val dt = (change.uptimeMillis - lastTime).coerceAtLeast(1L)
                                val stepDy = change.position.y - lastY
                                velocityY = velocityY * 0.45f + (stepDy * 1000f / dt) * 0.55f
                                lastY = change.position.y
                                lastTime = change.uptimeMillis
                                rawDragOffsetY = (change.position.y - startY - touchSlop).coerceAtLeast(0f)
                                change.consume()
                            }
                        }
                    } finally {
                        if (activeDrag && draggingToDismiss && !dismissedByDrag) {
                            draggingToDismiss = false
                            rawDragOffsetY = 0f
                        }
                    }
                }
            }
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(pass = PointerEventPass.Main)
                        event.changes.forEach { if (!it.isConsumed) it.consume() }
                    }
                }
            },
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    translationY = displayOffsetY
                    if (displayOffsetY > 0f && size.height > 0f) {
                        val ratio = (displayOffsetY / size.height).coerceIn(0f, 1f)
                        alpha = (1f - ratio * 0.28f).coerceIn(0.72f, 1f)
                    }
                },
        ) {
        ImmersivePlayerBackdrop(
            coverFile = playback.coverFile,
            coverUrl = playback.coverUrl,
            coverFallbackUrls = playback.coverFallbackUrls,
            palette = rhythmPair,
            playing = playing,
            showLyrics = showLyricsStage,
            motion = motion,
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .padding(bottom = bottomSafe + 12.dp),
        ) {
            // 1) 顶部栏：收起、唱片/歌词分段、更多操作（支持下拉手势收起）
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .onGloballyPositioned { coords ->
                        if (!draggingToDismiss && rawDragOffsetY == 0f) {
                            topBarBottomPx = (coords.positionInRoot().y - rootTopPx + coords.size.height).coerceAtLeast(0f)
                        }
                    }
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ActionIcon(onClick = onClose) {
                    Icon(AppIcons.ArrowDropDown, "收起播放页", Modifier.size(26.dp), tint = colors.onSurface)
                }
                Spacer(Modifier.weight(1f))
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .systemMaterial(colors.surface, if (dark) 0.36f else 0.72f, 24.dp)
                        .border(1.dp, colors.outlineVariant.copy(alpha = 0.65f), RoundedCornerShape(999.dp))
                        .padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    listOf(false to "唱片", true to "歌词").forEach { (isLyrics, label) ->
                        val active = showLyricsStage == isLyrics
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(if (active) colors.surface else Color.Transparent)
                                .clickable(role = Role.Tab) { showLyricsStage = isLyrics }
                                .padding(horizontal = 16.dp, vertical = 5.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = label,
                                fontSize = 13.sp,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                color = if (active) primaryAccent else colors.onSurfaceVariant,
                            )
                        }
                    }
                }
                Spacer(Modifier.weight(1f))
                Box {
                    ActionIcon(onClick = { moreMenuOpen = true }) {
                        Icon(AppIcons.MoreVert, "更多音乐操作", tint = colors.onSurface)
                    }
                    DropdownMenu(expanded = moreMenuOpen, onDismissRequest = { moreMenuOpen = false }) {
                        if (compactMode) {
                            DropdownMenuItem(
                                text = { Text("播放队列与排序") },
                                leadingIcon = { Icon(AppIcons.Checklist, null, Modifier.size(18.dp)) },
                                onClick = { moreMenuOpen = false; onOpenQueue() },
                            )
                        }
                        MusicRhythmMenuItems(rhythmMode) { selected ->
                            moreMenuOpen = false
                            onChangeRhythmMode(selected)
                        }
                        if (parsedLyrics.synced) {
                            DropdownMenuItem(
                                text = { Text("歌词时间校准（${formatLyricOffsetLabel(lyricOffsetMs)}）") },
                                leadingIcon = { Icon(AppIcons.Schedule, null, Modifier.size(18.dp)) },
                                onClick = { moreMenuOpen = false; showOffsetDialog = true },
                            )
                        }
                        if (compactMode) {
                            onOpenMusicLibrary?.let { openLibrary ->
                                DropdownMenuItem(
                                    text = { Text("前往音乐页") },
                                    leadingIcon = { Icon(AppIcons.Headphones, null, Modifier.size(18.dp)) },
                                    onClick = { moreMenuOpen = false; openLibrary() },
                                )
                            }
                        } else {
                            if (isLocal) {
                                DropdownMenuItem(
                                    text = { Text("导入 .lrc 歌词文件") },
                                    leadingIcon = { Icon(AppIcons.FileUpload, null, Modifier.size(18.dp)) },
                                    onClick = { moreMenuOpen = false; onImportLrc() },
                                )
                                DropdownMenuItem(
                                    text = { Text("编辑 / 粘贴歌词") },
                                    leadingIcon = { Icon(AppIcons.EditNote, null, Modifier.size(18.dp)) },
                                    onClick = { moreMenuOpen = false; onEditLyrics() },
                                )
                            }
                            DropdownMenuItem(
                                text = { Text("添加到歌单") },
                                leadingIcon = { Icon(AppIcons.Add, null, Modifier.size(18.dp)) },
                                onClick = { moreMenuOpen = false; onAddToPlaylist() },
                            )
                            DropdownMenuItem(
                                text = { Text("歌曲信息") },
                                leadingIcon = { Icon(AppIcons.Info, null, Modifier.size(18.dp)) },
                                onClick = { moreMenuOpen = false; openTrackDetails() },
                            )
                            if (!isLocal) {
                                DropdownMenuItem(
                                    text = { Text("重新连接当前音源") },
                                    leadingIcon = { Icon(AppIcons.Sync, null, Modifier.size(18.dp)) },
                                    onClick = {
                                        moreMenuOpen = false
                                        MusicPlayerController.retryCurrent(context)
                                    },
                                )
                            }
                        }
                    }
                }
            }

            // 原位续播恢复温和状态胶囊
            playback.recoveryNotice?.let { notice ->
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 2.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = primaryAccent.copy(alpha = if (dark) 0.24f else 0.14f),
                        border = BorderStroke(1.dp, primaryAccent.copy(alpha = 0.45f)),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.8.dp, color = primaryAccent)
                            Text(notice, fontSize = 11.sp, color = colors.onSurface, fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }

            // 2) 中央舞台：旋转黑胶 + 脉动光环 或 沉浸歌词（带滑动预览中线引导线）
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .onGloballyPositioned { coords ->
                        if (!draggingToDismiss && rawDragOffsetY == 0f) {
                            stageBottomPx = (coords.positionInRoot().y - rootTopPx + coords.size.height).coerceAtLeast(0f)
                        }
                    }
                    .padding(horizontal = 20.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (!showLyricsStage) {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.SpaceEvenly,
                    ) {
                        VinylRecordStage(
                            coverFile = playback.coverFile,
                            coverUrl = playback.coverUrl,
                            fallbackCoverUrls = playback.coverFallbackUrls,
                            accentArgb = playback.accentArgb,
                            rhythmColors = rhythmPair,
                            isPlaying = playing,
                            motion = motion,
                            animationsEnabled = animationsEnabled,
                            onTapDisc = { showLyricsStage = true },
                        )
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .clickable { showLyricsStage = true }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            if (parsedLyrics.lines.isEmpty()) {
                                Text(
                                    text = when {
                                        refreshingLocalInfo -> "正在读取本地歌词…"
                                        isLocal && !compactMode -> "查看歌词 · 可搜索在线歌词或导入 LRC"
                                        else -> "查看歌词"
                                    },
                                    fontSize = 13.sp,
                                    color = colors.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                )
                            } else {
                                val currentIdx = activeLyricIdx.coerceAtLeast(0)
                                val currentLine = parsedLyrics.lines[currentIdx]
                                val nextLine = parsedLyrics.lines.getOrNull(currentIdx + 1)
                                Text(
                                    text = currentLine.primary,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.onSurface,
                                    textAlign = TextAlign.Center,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val secondText = currentLine.translation.ifBlank { nextLine?.primary.orEmpty() }
                                if (secondText.isNotBlank()) {
                                    Text(
                                        text = secondText,
                                        fontSize = 12.sp,
                                        color = colors.onSurfaceVariant,
                                        textAlign = TextAlign.Center,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                } else {
                    SyncedLyricsStage(
                        parsedLyrics = parsedLyrics,
                        activeIndex = activeLyricIdx,
                        accentColor = primaryAccent,
                        canEditLyrics = isLocal && !compactMode,
                        canSeekLyrics = duration > 0 && !playback.isPreparing && playback.error == null,
                        refreshingLocalInfo = refreshingLocalInfo,
                        animationsEnabled = animationsEnabled,
                        onSeekToLine = { stampMs ->
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            MusicPlayerController.seekTo(context, stampMs, playback.currentQueueEntryId)
                        },
                        onImportLrc = onImportLrc,
                        onEditLyrics = onEditLyrics,
                        onSearchLyrics = onSearchLyrics,
                    )
                }
            }

            Spacer(Modifier.height(8.dp))

            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = playback.title.ifBlank { playback.source.label },
                    modifier = Modifier.fillMaxWidth(),
                    fontSize = 21.sp,
                    lineHeight = 26.sp,
                    fontWeight = FontWeight.Bold,
                    color = colors.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = playback.artist.ifBlank {
                        if (playback.isPreparing) "正在加载音频…" else playback.source.label
                    },
                    modifier = Modifier.fillMaxWidth(),
                    fontSize = 14.sp,
                    lineHeight = 19.sp,
                    color = colors.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MusicSourceTag(playback.source)
                    Spacer(Modifier.weight(1f))
                    if (!compactMode) {
                        ActionIcon(onClick = openTrackDetails) {
                            Icon(AppIcons.Info, "歌曲信息", tint = colors.onSurfaceVariant)
                        }
                    }
                    ActionIcon(onClick = onToggleFavorite) {
                        Icon(
                            if (playback.isFavorite) AppIcons.Favorite else AppIcons.FavoriteBorder,
                            if (playback.isFavorite) "取消收藏" else "收藏",
                            tint = if (playback.isFavorite) favoriteHeartColor(playback.source, dark) else colors.onSurfaceVariant,
                        )
                    }
                    if (!compactMode) {
                        ActionIcon(onClick = onAddToPlaylist) {
                            Icon(AppIcons.Add, "加入歌单", tint = colors.onSurfaceVariant)
                        }
                    }
                }
            }

            // 5) 播放异常恢复 或 酷狗羽化波浪进度条 + 主控行
            val errorText = playback.error
            if (errorText != null) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(errorText, color = colors.error, fontSize = 13.sp, lineHeight = 19.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (compactMode) {
                            PrimaryButton(onClick = { MusicPlayerController.retryCurrent(context) }) { Text("重试播放") }
                            OutlineButton(onClick = { MusicPlayerController.next(context) }) { Text("下一首") }
                            onOpenMusicLibrary?.let { openLibrary ->
                                OutlineButton(onClick = openLibrary) { Text("音乐页") }
                            }
                        } else if (isLocal) {
                            PrimaryButton(onClick = onRelink) { Text("重新选取文件") }
                            OutlineButton(onClick = onRemoveBroken) { Text("从曲库移除") }
                        } else {
                            PrimaryButton(onClick = { MusicPlayerController.retryCurrent(context) }) { Text("重试播放") }
                            OutlineButton(onClick = { MusicPlayerController.next(context) }) { Text("下一首") }
                            playback.source.toPlatformOrNull()?.let { pf ->
                                OutlineButton(onClick = { onOpenAccounts(pf) }) { Text("账号") }
                            }
                        }
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .zIndex(1f)
                        .padding(horizontal = 18.dp),
                ) {
                    MusicSeekBar(
                        trackKey = playback.currentQueueEntryId,
                        positionMs = playback.positionMs,
                        bufferedPositionMs = playback.bufferedPositionMs,
                        durationMs = duration,
                        enabled = duration > 0 && !playback.isPreparing,
                        primaryColor = primaryAccent,
                        secondaryColor = secondaryAccent,
                        onSeekCommit = { MusicPlayerController.seekTo(context, it, playback.currentQueueEntryId) },
                        playing = playing,
                        rhythmEnabled = rhythmPair != null,
                        motion = motion,
                        onPreviewChange = { seekPreviewMs = it },
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(formatPlaytime(shownPos), fontSize = 11.sp, color = colors.onSurfaceVariant)
                        Text(formatPlaytime(duration), fontSize = 11.sp, color = colors.onSurfaceVariant)
                    }
                }

                Spacer(Modifier.height(8.dp))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ActionIcon(onClick = onCycleRepeat) {
                        Icon(repeatIcon, playback.repeatMode.label, tint = colors.onSurface)
                    }
                    ActionIcon(onClick = { MusicPlayerController.prev(context) }) {
                        Icon(AppIcons.SkipPrevious, "上一首", Modifier.size(26.dp), tint = colors.onSurface)
                    }
                    Surface(
                        onClick = { MusicPlayerController.togglePlayPause(context) },
                        enabled = !playback.isPreparing,
                        shape = CircleShape,
                        color = primaryAccent,
                        contentColor = Color.White,
                        shadowElevation = 8.dp,
                        modifier = Modifier.size(62.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            AnimatedAppIcon(
                                AppIconMotion.Playback,
                                playback.isPlaying,
                                if (playback.isPlaying) "暂停" else "播放",
                                modifier = Modifier.size(28.dp),
                                tint = Color.White,
                            )
                        }
                    }
                    ActionIcon(onClick = { MusicPlayerController.next(context) }) {
                        Icon(AppIcons.SkipNext, "下一首", Modifier.size(26.dp), tint = colors.onSurface)
                    }
                    ActionIcon(onClick = onOpenQueue) {
                        Icon(AppIcons.Checklist, "播放队列", tint = colors.onSurface)
                    }
                }
            }
        }
        }
    }

    if (showOnlineDetails) {
        AlertDialog(
            onDismissRequest = { showOnlineDetails = false },
            title = { Text("歌曲信息") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(playback.title, fontWeight = FontWeight.SemiBold)
                    if (playback.artist.isNotBlank()) Text(playback.artist)
                    if (playback.album.isNotBlank()) Text(playback.album)
                    Text(listOfNotNull(
                        playback.source.label,
                        formatPlaytime(duration).takeIf { duration > 0 },
                    ).joinToString(" · "))
                }
            },
            confirmButton = { TextButton(onClick = { showOnlineDetails = false }) { Text("关闭") } },
        )
    }
    if (showOffsetDialog) {
        LyricOffsetDialog(
            offsetMs = lyricOffsetMs,
            onChange = onChangeLyricOffset,
            onDismiss = { showOffsetDialog = false },
        )
    }
}

/** 旋转黑胶、唱针与沿沟槽展开的双色律动。 */
@Composable
private fun VinylRecordStage(
    coverFile: String,
    coverUrl: String,
    fallbackCoverUrls: List<String>,
    accentArgb: Long,
    rhythmColors: Pair<Color, Color>?,
    isPlaying: Boolean,
    motion: State<MusicAudioFrame>,
    animationsEnabled: Boolean,
    onTapDisc: () -> Unit,
) {
    val rotation = remember { Animatable(0f) }
    LaunchedEffect(isPlaying, animationsEnabled) {
        if (isPlaying && animationsEnabled) {
            while (isActive) {
                val nextTarget = rotation.value + 360f
                rotation.animateTo(
                    targetValue = nextTarget,
                    animationSpec = tween(durationMillis = 22_000, easing = LinearEasing),
                )
                rotation.snapTo(rotation.value % 360f)
            }
        }
    }
    val armAngle by animateFloatAsState(
        targetValue = if (isPlaying) 18f else -10f,
        animationSpec = tween(if (animationsEnabled) 380 else 0, easing = FastOutSlowInEasing),
        label = "唱针角度",
    )
    val dark = LocalDark.current
    val accent = rhythmColors?.first
        ?: if (accentArgb != 0L) Color(accentArgb.toInt()) else MaterialTheme.colorScheme.primary
    val accent2 = rhythmColors?.second ?: accent

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 310.dp),
        contentAlignment = Alignment.Center,
    ) {
        val discSize = minOf(maxWidth - 34.dp, maxHeight - 38.dp, 252.dp).coerceAtLeast(48.dp)
        Box(
            modifier = Modifier.width(discSize + 40.dp).height(discSize + 38.dp),
            contentAlignment = Alignment.BottomCenter,
        ) {
            if (rhythmColors != null) {
                Box(
                    Modifier.size(discSize + 42.dp).offset(y = 21.dp).drawWithCache {
                        val radius = size.minDimension / 2f
                        val rim = (discSize / 2).toPx()
                        val rimFraction = (rim / radius).coerceIn(0.2f, 0.95f)
                        val halo = Brush.radialGradient(
                            (rimFraction * 0.9f) to Color.Transparent,
                            rimFraction to accent.copy(alpha = 0.72f),
                            (rimFraction + (1f - rimFraction) * 0.45f) to accent2.copy(alpha = 0.42f),
                            1f to Color.Transparent,
                            radius = radius,
                        )
                        val random = Random(47)
                        val grains = List(620) {
                            Triple(random.nextFloat() * (2 * PI).toFloat(), random.nextFloat(), random.nextFloat())
                        }
                        val highlight = lerp(accent, Color.White, if (dark) 0.64f else 0.26f)
                        val highlight2 = lerp(accent2, Color.White, if (dark) 0.58f else 0.23f)
                        onDrawBehind {
                            val audio = motion.value
                            val phase = rotation.value * PI.toFloat() / 180f
                            val pulse = maxOf(audio.bass, audio.beat)
                            val active = if (isPlaying) 1f else 0.42f
                            drawCircle(halo, radius, alpha = active * (0.68f + pulse * 0.28f))
                            for ((angle, depth, seed) in grains) {
                                val beam = 0.34f + 0.66f * (0.5f + 0.5f * cos(angle * 2f - phase))
                                val distance = rim + (radius - rim) * depth * (0.69f + pulse * 0.27f)
                                drawCircle(
                                    color = if (seed < 0.56f) highlight else highlight2,
                                    radius = (0.38f + seed * 0.78f).dp.toPx(),
                                    center = center + Offset(cos(angle), sin(angle)) * distance,
                                    alpha = active * (1f - depth * 0.62f) * beam * (0.38f + pulse * 0.50f),
                                )
                            }
                        }
                    },
                )
            }

            // 黑胶唱片本体
            Box(
                modifier = Modifier
                    .size(discSize)
                    .shadow(16.dp, CircleShape, ambientColor = accent.copy(alpha = 0.30f), spotColor = Color.Black.copy(alpha = 0.35f))
                    .clip(CircleShape)
                    .clickable(onClick = onTapDisc)
                    .graphicsLayer { rotationZ = rotation.value },
                contentAlignment = Alignment.Center,
            ) {
                Canvas(Modifier.fillMaxSize()) {
                    val r = size.minDimension / 2f
                    val center = Offset(size.width / 2f, size.height / 2f)
                    drawCircle(
                        color = if (dark) Color(0xFF172232) else Color(0xFF273448),
                        radius = r,
                        center = center,
                    )
                    drawCircle(
                        brush = Brush.radialGradient(
                            0.0f to Color(0xFF1A2230),
                            0.55f to Color(0xFF0E141E),
                            0.85f to Color(0xFF1B2433),
                            1.0f to Color(0xFF090D14),
                            center = center,
                            radius = r * 0.96f,
                        ),
                        radius = r * 0.96f,
                        center = center,
                    )
                    for (step in 0 until 24) {
                        val grooveR = r * (0.634f + step * 0.0132f)
                        val major = step % 5 == 0
                        drawCircle(Color.Black.copy(alpha = if (major) 0.50f else 0.27f), grooveR, center,
                            style = Stroke((if (major) 1.3f else 0.8f).dp.toPx()))
                        drawCircle(Color(0xFFC8E0F3).copy(alpha = if (major) 0.13f else 0.065f),
                            grooveR + 0.65.dp.toPx(), center, style = Stroke(0.6.dp.toPx()))
                    }
                }
                if (coverFile.isNotBlank() || coverUrl.isNotBlank() || fallbackCoverUrls.isNotEmpty()) {
                    TrackCoverImage(
                        coverFile = coverFile,
                        coverUrl = coverUrl,
                        fallbackCoverUrls = fallbackCoverUrls,
                        accentArgb = accentArgb,
                        iconSize = 36.dp,
                        decodePx = 512,
                        modifier = Modifier
                            .size(discSize * 0.62f)
                            .clip(CircleShape)
                            .border(2.5.dp, Color(0xFF111824), CircleShape),
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(discSize * 0.62f)
                            .clip(CircleShape)
                            .background(
                                Brush.radialGradient(
                                    0.0f to accent.copy(alpha = 0.72f),
                                    0.65f to accent2.copy(alpha = 0.42f),
                                    1.0f to Color(0xFF1B273A),
                                ),
                            )
                            .border(2.5.dp, Color(0xFF111824), CircleShape),
                    ) {
                        Canvas(Modifier.fillMaxSize()) {
                            val r = size.minDimension / 2f
                            val c = Offset(size.width / 2f, size.height / 2f)
                            drawCircle(Color.White.copy(alpha = 0.22f), r * 0.84f, c, style = Stroke(1.2.dp.toPx()))
                            drawCircle(Color.White.copy(alpha = 0.14f), r * 0.56f, c, style = Stroke(1.dp.toPx()))
                        }
                    }
                }
                Box(
                    Modifier
                        .size(16.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF1A2230))
                        .border(2.dp, Color(0xFFC5D5E3), CircleShape),
                )
            }

            // 回归 Windows 版纯净黑胶镜面反光（随中高频柔和轻晃，移除非 Windows 盘缘刻度线）
            Box(
                Modifier.size(discSize).drawWithCache {
                    val r = size.minDimension / 2f
                    val reflection = Brush.sweepGradient(
                        0f to Color.Transparent,
                        0.10f to Color.Transparent,
                        0.19f to Color(0xFFBFD0E8).copy(alpha = 0.38f),
                        0.217f to Color(0xFFE1EEFC).copy(alpha = 0.64f),
                        0.25f to Color(0xFFBFD0E8).copy(alpha = 0.20f),
                        0.34f to Color.Transparent,
                        0.62f to Color.Transparent,
                        0.70f to (rhythmColors?.second ?: Color(0xFFBFD0E8)).copy(alpha = 0.44f),
                        0.82f to Color.Transparent,
                        1f to Color.Transparent,
                    )
                    val reflectionWidth = r * 0.33f
                    onDrawBehind {
                        val audio = motion.value
                        rotate(-111f + audio.mid * 15f + if (rhythmColors != null) 12f * sin(rotation.value * PI.toFloat() / 180f) else 0f) {
                            drawCircle(
                                reflection,
                                r * 0.80f,
                                alpha = 0.40f + audio.treble * 0.38f,
                                style = Stroke(reflectionWidth),
                            )
                        }
                    }
                },
            )

            // 金属唱针
            Canvas(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .size(minOf(120.dp, discSize * 0.50f))
                    .offset(x = (-6).dp, y = 0.dp),
            ) {
                val pivot = Offset(size.width * 0.78f, size.height * 0.14f)
                rotate(degrees = armAngle, pivot = pivot) {
                    val elbow = Offset(pivot.x + size.width * 0.03f, pivot.y + size.height * 0.44f)
                    val tip = Offset(pivot.x - size.width * 0.16f, pivot.y + size.height * 0.68f)
                    drawLine(Color(0xFF33475B), pivot, elbow, strokeWidth = 6.dp.toPx(), cap = StrokeCap.Round)
                    drawLine(Color(0xFF33475B), elbow, tip, strokeWidth = 5.dp.toPx(), cap = StrokeCap.Round)
                    drawLine(Color(0xFFD5E1EC), pivot, elbow, strokeWidth = 3.dp.toPx(), cap = StrokeCap.Round)
                    drawLine(Color(0xFFD5E1EC), elbow, tip, strokeWidth = 2.6.dp.toPx(), cap = StrokeCap.Round)
                    drawRoundRect(
                        color = Color(0xFFE6EEF6),
                        topLeft = Offset(tip.x - 6.dp.toPx(), tip.y - 4.dp.toPx()),
                        size = Size(12.dp.toPx(), 16.dp.toPx()),
                        cornerRadius = CornerRadius(3.dp.toPx()),
                    )
                }
                drawCircle(Color(0xFF22364B), radius = 11.dp.toPx(), center = pivot)
                drawCircle(Color(0xFFA7BACB), radius = 11.dp.toPx(), center = pivot, style = Stroke(2.dp.toPx()))
                drawCircle(Color(0xFFEAF2F8), radius = 4.5.dp.toPx(), center = pivot)
            }
        }
    }
}

/**
 * 沉浸滚动歌词舞台（对齐 Windows 版 .mp-lyric-guide）：
 * - 手动滑动歌词时暂停自动跟随 5 秒，屏幕中央浮现横线引导线 + 左侧时间戳 + 右侧一键播放按钮；
 * - 点击任意同步歌词行或引导线播放键立即跳播并恢复自动跟随。
 */
@Composable
private fun SyncedLyricsStage(
    parsedLyrics: ParsedLyrics,
    activeIndex: Int,
    accentColor: Color,
    canEditLyrics: Boolean,
    canSeekLyrics: Boolean,
    refreshingLocalInfo: Boolean,
    animationsEnabled: Boolean,
    onSeekToLine: (Int) -> Unit,
    onImportLrc: () -> Unit,
    onEditLyrics: () -> Unit,
    onSearchLyrics: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val dark = LocalDark.current
    val currentLyricColor = if (dark) Color(0xFFFFE4A3) else Color(0xFF713719)
    val listState = rememberLazyListState()
    val lyricsDragging by listState.interactionSource.collectIsDraggedAsState()
    val scrolling = listState.isScrollInProgress
    var browsingGuide by remember(parsedLyrics) { mutableStateOf(false) }

    LaunchedEffect(lyricsDragging, scrolling, parsedLyrics.synced) {
        if (parsedLyrics.synced && lyricsDragging) {
            browsingGuide = true
        } else if (browsingGuide && !scrolling) {
            delay(5_000L)
            browsingGuide = false
        }
    }

    // 计算当前最靠近可视区域中央的歌词行索引（用于中线引导预览）
    val centerPreviewIndex by remember(parsedLyrics.lines) {
        derivedStateOf {
            val layout = listState.layoutInfo
            val visible = layout.visibleItemsInfo
            if (visible.isEmpty()) return@derivedStateOf -1
            val viewportMid = (layout.viewportStartOffset + layout.viewportEndOffset) / 2
            visible.minByOrNull { abs((it.offset + it.size / 2) - viewportMid) }?.index ?: -1
        }
    }

    val previewTimeMs = if (browsingGuide && parsedLyrics.synced) {
        parsedLyrics.lines.getOrNull(centerPreviewIndex)?.timeMs
    } else null
    val confirmPreview = {
        if (browsingGuide && !listState.isScrollInProgress && canSeekLyrics && previewTimeMs != null) {
            browsingGuide = false
            onSeekToLine(previewTimeMs)
        }
    }

    LaunchedEffect(activeIndex, parsedLyrics.lines.size, browsingGuide) {
        if (parsedLyrics.synced && !browsingGuide && activeIndex in parsedLyrics.lines.indices) {
            val viewportHeight = listState.layoutInfo.viewportSize.height
            val rowHeight = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == activeIndex }?.size
                ?: listState.layoutInfo.visibleItemsInfo.firstOrNull()?.size ?: 0
            val padding = listState.layoutInfo.beforeContentPadding
            val targetOffset = padding - (viewportHeight - rowHeight) / 2
            if (animationsEnabled) {
                listState.animateScrollToItem(activeIndex, targetOffset)
            } else {
                listState.scrollToItem(activeIndex, targetOffset)
            }
            val actualHeight = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == activeIndex }?.size
            if (actualHeight != null && abs(actualHeight - rowHeight) > 3) {
                listState.scrollToItem(activeIndex, padding - (viewportHeight - actualHeight) / 2)
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (parsedLyrics.lines.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(AppIcons.MusicNote, null, Modifier.size(40.dp), tint = colors.onSurfaceVariant.copy(alpha = 0.6f))
                    Text(
                        if (refreshingLocalInfo) "正在读取本地歌词…" else "还没有歌词",
                        fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface,
                    )
                    if (canEditLyrics) {
                        TonalButton(onClick = onSearchLyrics) {
                            Icon(AppIcons.Search, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("搜索在线歌词")
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            OutlineButton(onClick = onImportLrc) { Text("导入 LRC") }
                            OutlineButton(onClick = onEditLyrics) { Text("手动编辑") }
                        }
                    }
                }
            }
        } else {
            BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxWidth()) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(vertical = if (parsedLyrics.synced) maxOf(0.dp, maxHeight / 2 - 22.dp) else 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    itemsIndexed(parsedLyrics.lines) { idx, line ->
                        val isCurrent = parsedLyrics.synced && idx == activeIndex
                        val isGuideFocused = browsingGuide && idx == centerPreviewIndex
                        val distance = if (parsedLyrics.synced && activeIndex >= 0) abs(idx - activeIndex) else 0
                        val emphasis = when {
                            !parsedLyrics.synced -> 0.91f
                            isCurrent || isGuideFocused -> 1f
                            distance <= 1 -> 0.64f
                            distance <= 3 -> 0.50f
                            else -> 0.37f
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .then(if (isCurrent) Modifier.semantics { selected = true } else Modifier)
                                .then(
                                    if (isGuideFocused && !scrolling && canSeekLyrics && previewTimeMs != null) {
                                        Modifier.clickable(onClickLabel = "从中线歌词播放", onClick = confirmPreview)
                                    } else Modifier,
                                )
                                .padding(horizontal = 12.dp, vertical = if (isCurrent) 10.dp else 6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Text(
                                text = line.primary,
                                fontSize = if (isCurrent) 22.sp else 14.sp,
                                lineHeight = if (isCurrent) 30.sp else 21.sp,
                                fontWeight = when {
                                    isCurrent -> FontWeight.ExtraBold
                                    isGuideFocused -> FontWeight.SemiBold
                                    else -> FontWeight.Normal
                                },
                                color = if (isCurrent) currentLyricColor else colors.onSurface.copy(alpha = emphasis),
                                style = LocalTextStyle.current.merge(
                                    if (isCurrent && dark) TextStyle(shadow = Shadow(Color.Black.copy(alpha = 0.36f), blurRadius = 5f))
                                    else TextStyle.Default,
                                ),
                                textAlign = TextAlign.Center,
                            )
                            if (line.translation.isNotBlank()) {
                                Text(
                                    text = line.translation,
                                    fontSize = if (isCurrent) 14.sp else 12.sp,
                                    lineHeight = if (isCurrent) 20.sp else 18.sp,
                                    color = if (isCurrent) colors.onSurface.copy(alpha = 0.83f)
                                        else colors.onSurfaceVariant.copy(alpha = emphasis),
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }
                    }
                }

                if (previewTimeMs != null) {
                    Row(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .fillMaxWidth()
                            .padding(horizontal = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = colors.surface.copy(alpha = 0.88f),
                            border = BorderStroke(1.dp, accentColor.copy(alpha = 0.5f)),
                        ) {
                            Text(
                                text = formatPlaytime(previewTimeMs),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = accentColor,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            )
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(1.dp)
                                .background(
                                    Brush.horizontalGradient(
                                        listOf(
                                            accentColor.copy(alpha = 0.55f),
                                            accentColor.copy(alpha = 0.14f),
                                            accentColor.copy(alpha = 0.55f),
                                        ),
                                    ),
                                ),
                        )
                        Surface(
                            onClick = confirmPreview,
                            enabled = canSeekLyrics && !scrolling,
                            shape = CircleShape,
                            color = accentColor.copy(alpha = if (canSeekLyrics && !scrolling) 1f else 0.55f),
                            contentColor = Color.White,
                            shadowElevation = 4.dp,
                            modifier = Modifier.size(36.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(AppIcons.PlayArrow, "从此句播放", Modifier.size(16.dp), tint = Color.White)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 歌词时间校准弹窗（±0.1s / ±0.5s 精细微调并按单曲持久化）。 */
@Composable
internal fun LyricOffsetDialog(
    offsetMs: Int,
    onChange: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("歌词时间校准") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = formatLyricOffsetLabel(offsetMs),
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = colors.primary,
                )
                Muted("歌词偏慢请点「提前」，偏快请点「延后」，单曲自动记住。", small = true)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlineButton(
                        onClick = { onChange(offsetMs - 500) },
                        enabled = offsetMs > -MUSIC_LYRIC_OFFSET_LIMIT_MS,
                        modifier = Modifier.weight(1f),
                    ) { Text("-0.5s") }
                    TonalButton(
                        onClick = { onChange(offsetMs - MUSIC_LYRIC_OFFSET_STEP_MS) },
                        enabled = offsetMs > -MUSIC_LYRIC_OFFSET_LIMIT_MS,
                        modifier = Modifier.weight(1f),
                    ) { Text("提前 0.1s") }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    TonalButton(
                        onClick = { onChange(offsetMs + MUSIC_LYRIC_OFFSET_STEP_MS) },
                        enabled = offsetMs < MUSIC_LYRIC_OFFSET_LIMIT_MS,
                        modifier = Modifier.weight(1f),
                    ) { Text("延后 0.1s") }
                    OutlineButton(
                        onClick = { onChange(offsetMs + 500) },
                        enabled = offsetMs < MUSIC_LYRIC_OFFSET_LIMIT_MS,
                        modifier = Modifier.weight(1f),
                    ) { Text("+0.5s") }
                }
            }
        },
        dismissButton = {
            if (offsetMs != 0) {
                LinkButton(onClick = { onChange(0) }) { Text("重置原时间") }
            }
        },
        confirmButton = {
            LinkButton(onClick = onDismiss) { Text("完成") }
        },
    )
}

/**
 * 底部播放队列抽屉（完整覆盖本地与三平台混编队列）：
 * - 每行带 40dp 专辑封面 + 音源来源标签 + 「插播」一次性徽标；
 * - 右侧拖动手柄支持实时拖动排序（不打断当前播放）+ 一键「下一首播放」+ 移出；
 * - 顶栏支持循环模式切换、一键存为歌单与清空队列。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MusicQueuePanel(
    playbackState: State<PlaybackStateSnapshot>,
    model: WorkbenchModel,
    open: Boolean,
    onDismiss: () -> Unit,
    onCleared: () -> Unit = {},
) {
    var savingPlaylist by rememberSaveable { mutableStateOf(false) }
    if (!open && !savingPlaylist) return
    val playback by playbackState
    val context = LocalContext.current
    if (open) {
        PlayQueueModalSheet(
            playback = playback,
            onPlayQueueEntry = { MusicPlayerController.playQueueEntry(context, it) },
            onMoveNext = {
                MusicPlayerController.moveQueueEntryNext(context, it)
                model.notify("已移至下一首播放")
            },
            onReorder = { from, to -> MusicPlayerController.reorderQueue(context, from, to) },
            onRemoveEntry = { MusicPlayerController.removeQueueEntry(context, it) },
            onCycleRepeat = {
                val next = MusicPlayerController.cycleRepeatMode(context)
                model.notify("播放模式：" + next.label)
            },
            onSaveAsPlaylist = {
                onDismiss()
                savingPlaylist = true
            },
            onClearAll = {
                MusicPlayerController.clearQueue(context)
                onDismiss()
                onCleared()
            },
            onDismiss = onDismiss,
        )
    }
    if (savingPlaylist) {
        PlaylistNameDialog(
            title = "将当前队列存为歌单",
            initialName = "当前播放队列",
            confirmLabel = "保存",
            onConfirm = { name ->
                val refs = playback.queueItems.map { item ->
                    PlaylistEntryRef(item.source, item.trackId, if (item.isLocal) null else item.onlineTrackSnapshot())
                }
                model.createLocalPlaylist(
                    name = name,
                    combined = refs.any { it.source != MusicTrackSource.LOCAL },
                    initialEntries = refs,
                )
                savingPlaylist = false
            },
            onDismiss = { savingPlaylist = false },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlayQueueModalSheet(
    playback: PlaybackStateSnapshot,
    onPlayQueueEntry: (String) -> Unit,
    onMoveNext: (String) -> Unit,
    onReorder: (fromIndex: Int, toIndex: Int) -> Unit,
    onRemoveEntry: (String) -> Unit,
    onCycleRepeat: () -> Unit,
    onSaveAsPlaylist: () -> Unit,
    onClearAll: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val dark = LocalDark.current
    val listState = rememberLazyListState()
    var localQueue by remember { mutableStateOf(playback.queueItems) }

    val reorderState = rememberLazyDragReorderState(
        listState = listState,
        keys = localQueue.map { it.queueEntryId },
        onMove = { from, to ->
            localQueue = reorderListItem(localQueue, from, to)
            onReorder(from, to)
        },
        onDragFinished = {},
    )

    LaunchedEffect(playback.queueItems) {
        if (reorderState.draggingKey == null) {
            localQueue = playback.queueItems
        }
    }

    val repeatIcon = when (playback.repeatMode) {
        MusicRepeatMode.LIST -> AppIcons.Repeat
        MusicRepeatMode.SINGLE -> AppIcons.RepeatOne
        MusicRepeatMode.SHUFFLE -> AppIcons.Shuffle
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 520.dp)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    "播放队列·${localQueue.size}",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
                Surface(
                    onClick = onCycleRepeat,
                    shape = RoundedCornerShape(999.dp),
                    color = colors.surfaceVariant,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Icon(repeatIcon, null, Modifier.size(13.dp), tint = colors.primary)
                        Text(playback.repeatMode.label, fontSize = 11.sp, color = colors.onSurface, maxLines = 1, softWrap = false)
                    }
                }
                if (localQueue.isNotEmpty()) {
                    LinkButton(onClick = onSaveAsPlaylist, contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp)) {
                        Text("存为歌单", fontSize = 12.sp, maxLines = 1, softWrap = false)
                    }
                    LinkButton(onClick = onClearAll, contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp)) {
                        Text("清空", color = colors.error, fontSize = 12.sp, maxLines = 1, softWrap = false)
                    }
                }
            }
            HorizontalDivider(color = colors.outlineVariant)
            if (localQueue.isEmpty()) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(vertical = 36.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Muted("播放队列为空")
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f, fill = false),
                    contentPadding = PaddingValues(bottom = 26.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    itemsIndexed(localQueue, key = { _, item -> item.queueEntryId }) { _, item ->
                        val active = item.queueEntryId == playback.currentQueueEntryId
                        val palette = MusicBrandPalette.forSource(item.source)
                        val rowBg = rememberAnimatedBrandColor(
                            target = when {
                                reorderState.isDragging(item.queueEntryId) -> colors.surfaceVariant
                                active -> palette.selectedBg(dark, colors.surface)
                                else -> colors.surface
                            },
                            label = "播放队列背景",
                        )
                        val rowBorder = rememberAnimatedBrandColor(
                            target = if (active) palette.selectedBorder(dark) else colors.outlineVariant.copy(alpha = 0.5f),
                            label = "播放队列边框",
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .dragReorderItem(reorderState, item.queueEntryId)
                                .clip(RoundedCornerShape(13.dp))
                                .background(rowBg)
                                .border(
                                    width = if (active) 1.2.dp else 0.6.dp,
                                    color = rowBorder,
                                    shape = RoundedCornerShape(13.dp),
                                )
                                .musicCurrentStripe(active = active, color = palette.primary, barHeight = 30.dp)
                                .clickable { onPlayQueueEntry(item.queueEntryId) }
                                .padding(start = 12.dp, end = 4.dp, top = 7.dp, bottom = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                TrackCoverImage(
                                    coverFile = item.coverFile,
                                    coverUrl = item.coverUrl,
                                    fallbackCoverUrls = item.coverFallbackUrls,
                                    accentArgb = item.accentArgb,
                                    iconSize = 16.dp,
                                    decodePx = 112,
                                    modifier = Modifier
                                        .size(40.dp)
                                        .clip(RoundedCornerShape(9.dp)),
                                )
                                if (active) {
                                    Box(
                                        modifier = Modifier
                                            .size(40.dp)
                                            .clip(RoundedCornerShape(9.dp))
                                            .background(Color.Black.copy(alpha = 0.36f)),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(AppIcons.AudioLines, "正在播放", Modifier.size(18.dp), tint = Color.White)
                                    }
                                }
                            }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(
                                        text = item.title,
                                        fontSize = 13.sp,
                                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                        color = if (active) palette.text(dark) else colors.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                    if (item.oneShot) {
                                        Text(
                                            text = "插播",
                                            fontSize = 9.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = colors.onTertiaryContainer,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(4.dp))
                                                .background(colors.tertiaryContainer)
                                                .padding(horizontal = 4.dp, vertical = 1.dp),
                                        )
                                    }
                                    if (!item.isLocal) {
                                        MusicSourceTag(item.source)
                                    }
                                }
                                Text(
                                    text = item.subtitleDisplay(),
                                    fontSize = 11.sp,
                                    color = colors.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (!active) {
                                ActionIcon(
                                    onClick = { onMoveNext(item.queueEntryId) },
                                    modifier = Modifier.size(30.dp),
                                ) {
                                    Icon(AppIcons.ArrowUpward, "移到下一首", Modifier.size(15.dp), tint = colors.onSurfaceVariant)
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .size(30.dp)
                                    .dragReorderHandle(reorderState, item.queueEntryId),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(AppIcons.DragHandle, "拖动排序", Modifier.size(16.dp), tint = colors.onSurfaceVariant)
                            }
                            ActionIcon(
                                onClick = { onRemoveEntry(item.queueEntryId) },
                                modifier = Modifier.size(30.dp),
                            ) {
                                Icon(AppIcons.Close, "移出队列", Modifier.size(15.dp), tint = colors.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
    }
}
