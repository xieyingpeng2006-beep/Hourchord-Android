package com.hourchord.android

import android.animation.ValueAnimator
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.ImageVector
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.time.LocalDate
import java.time.LocalTime

internal enum class Tab(val route: String, val label: String, val icon: ImageVector) {
    TODAY("today", "今日", AppIcons.LightMode),
    WORKSPACE("workspace", "工作台", AppIcons.GridView),
    ASSISTANT("assistant", "助手", AppIcons.AutoAwesome),
    TASKS("tasks", "任务", AppIcons.TaskAlt),
    ME("me", "我的", AppIcons.PersonOutline),
}

@Immutable
internal data class LiveClock(
    val date: LocalDate,
    val hour: Int,
    val minute: Int,
)

/** 判断小时是否属于白天时段（06:00–17:59 为太阳，18:00–05:59 为极简纯月亮）。 */
internal fun isDaytimeHour(hour: Int): Boolean = hour in 6..17

internal fun todayTabIcon(hour: Int): ImageVector =
    if (isDaytimeHour(hour)) AppIcons.LightMode else AppIcons.NightsStay

internal data class CrescentMoonGeometry(
    val outerCenterX: Float,
    val outerCenterY: Float,
    val outerRadius: Float,
    val innerCenterX: Float,
    val innerCenterY: Float,
    val innerRadius: Float,
    val topTipX: Float,
    val topTipY: Float,
    val bottomTipX: Float,
    val bottomTipY: Float,
    val outerStartDeg: Float,
    val outerSweepDeg: Float,
    val innerStartDeg: Float,
    val innerSweepDeg: Float,
    val maxBodyThickness: Float,
)

internal data class FourPointStarGeometry(
    val cx: Float,
    val cy: Float,
    val outerR: Float,
    val waistControl: Float,
    val vertices: List<Pair<Float, Float>>,
)

/** 在 24×24 视口计算纤细且弯钩更深的月亮几何参数（最厚约 4.8）。 */
internal fun computeCrescentMoonGeometry(): CrescentMoonGeometry {
    val o1x = 11.0f
    val o1y = 12.6f
    val r1 = 8.6f
    val r2 = 7.6f
    val offsetDist = 3.8f
    val theta = -36.0 * PI / 180.0
    val o2x = o1x + (offsetDist * cos(theta)).toFloat()
    val o2y = o1y + (offsetDist * sin(theta)).toFloat()

    val dx = o2x - o1x
    val dy = o2y - o1y
    val d = sqrt(dx * dx + dy * dy)
    val a = (r1 * r1 - r2 * r2 + d * d) / (2f * d)
    val h = sqrt((r1 * r1 - a * a).coerceAtLeast(0f))
    val ux = dx / d
    val uy = dy / d
    val px = o1x + a * ux
    val py = o1y + a * uy
    val pTopX = px + h * uy
    val pTopY = py - h * ux
    val pBotX = px - h * uy
    val pBotY = py + h * ux

    fun deg(cx: Float, cy: Float, x: Float, y: Float): Float =
        (atan2((y - cy).toDouble(), (x - cx).toDouble()) * 180.0 / PI).toFloat()

    val outerStart = deg(o1x, o1y, pBotX, pBotY)
    val outerEnd = deg(o1x, o1y, pTopX, pTopY)
    val outerSweep = ((outerEnd - outerStart + 360f) % 360f).let { if (it < 180f) it + 360f else it }

    val innerStart = deg(o2x, o2y, pTopX, pTopY)
    val innerEnd = deg(o2x, o2y, pBotX, pBotY)
    val ccwDelta = ((innerStart - innerEnd + 360f) % 360f).let { if (it < 180f) it + 360f else it }
    val innerSweep = -ccwDelta

    return CrescentMoonGeometry(
        outerCenterX = o1x,
        outerCenterY = o1y,
        outerRadius = r1,
        innerCenterX = o2x,
        innerCenterY = o2y,
        innerRadius = r2,
        topTipX = pTopX,
        topTipY = pTopY,
        bottomTipX = pBotX,
        bottomTipY = pBotY,
        outerStartDeg = outerStart,
        outerSweepDeg = outerSweep,
        innerStartDeg = innerStart,
        innerSweepDeg = innerSweep,
        maxBodyThickness = r1 + d - r2,
    )
}

/** 在 24×24 视口构造纤细且弯钩更深的月亮闭合路径（最厚约 4.8）。 */
internal fun buildCrescentMoonPath(): Path {
    val g = computeCrescentMoonGeometry()
    return Path().apply {
        arcTo(
            Rect(
                g.outerCenterX - g.outerRadius,
                g.outerCenterY - g.outerRadius,
                g.outerCenterX + g.outerRadius,
                g.outerCenterY + g.outerRadius,
            ),
            g.outerStartDeg,
            g.outerSweepDeg,
            true,
        )
        arcTo(
            Rect(
                g.innerCenterX - g.innerRadius,
                g.innerCenterY - g.innerRadius,
                g.innerCenterX + g.innerRadius,
                g.innerCenterY + g.innerRadius,
            ),
            g.innerStartDeg,
            g.innerSweepDeg,
            false,
        )
        close()
    }
}

internal fun computeFourPointStarGeometry(cx: Float, cy: Float, outerR: Float, waistControl: Float): FourPointStarGeometry =
    FourPointStarGeometry(
        cx = cx,
        cy = cy,
        outerR = outerR,
        waistControl = waistControl,
        vertices = listOf(
            cx to (cy - outerR),
            (cx + outerR) to cy,
            cx to (cy + outerR),
            (cx - outerR) to cy,
        ),
    )

/** 在 24×24 视口构造精致凹腰四角星路径。 */
internal fun buildFourPointStarPath(cx: Float, cy: Float, outerR: Float, waistControl: Float): Path {
    val star = computeFourPointStarGeometry(cx, cy, outerR, waistControl)
    return Path().apply {
        moveTo(star.cx, star.cy - star.outerR)
        quadraticTo(star.cx + star.waistControl, star.cy - star.waistControl, star.cx + star.outerR, star.cy)
        quadraticTo(star.cx + star.waistControl, star.cy + star.waistControl, star.cx, star.cy + star.outerR)
        quadraticTo(star.cx - star.waistControl, star.cy + star.waistControl, star.cx - star.outerR, star.cy)
        quadraticTo(star.cx - star.waistControl, star.cy - star.waistControl, star.cx, star.cy - star.outerR)
        close()
    }
}

@Immutable
internal data class TodaySkyPalette(
    val stroke: Color,
    val fill: Color,
    val glow: Color,
    val chordDot: Color,
)

internal fun todaySkyPalette(daytime: Boolean, dark: Boolean): TodaySkyPalette =
    if (daytime) {
        TodaySkyPalette(
            stroke = if (dark) Color(0xFFFF9F0A) else Color(0xFFEA6A00),
            fill = if (dark) Color(0xFFFFB340) else Color(0xFFFF9F0A),
            glow = if (dark) Color(0xFFFF9F0A) else Color(0xFFF57C00),
            chordDot = if (dark) Color(0xFFFF9F0A) else Color(0xFFF57C00),
        )
    } else {
        TodaySkyPalette(
            stroke = if (dark) Color(0xFFFFD60A) else Color(0xFFD49400),
            fill = if (dark) Color(0xFFFFE14D) else Color(0xFFFFDF33),
            glow = if (dark) Color(0xFFFFD60A) else Color(0xFFEAB308),
            chordDot = if (dark) Color(0xFFFFD60A) else Color(0xFFEAB308),
        )
    }

@Composable
private fun TodaySkyIcon(
    daytime: Boolean,
    active: Boolean,
    dark: Boolean,
    modifier: Modifier = Modifier,
) {
    val palette = todaySkyPalette(daytime = daytime, dark = dark)
    val crescentPath = remember { buildCrescentMoonPath() }
    val mainStarPath = remember { buildFourPointStarPath(cx = 17.3f, cy = 6.2f, outerR = 2.85f, waistControl = 0.30f) }
    val strokeColor = palette.stroke.copy(alpha = if (active) 1f else 0.78f)
    Box(modifier, contentAlignment = Alignment.Center) {
        Canvas(Modifier.matchParentSize()) {
            if (daytime) {
                val sunFillAlpha = if (active) (if (dark) 0.52f else 0.42f) else (if (dark) 0.28f else 0.24f)
                drawCircle(
                    color = palette.fill.copy(alpha = sunFillAlpha),
                    radius = size.minDimension * (4f / 24f),
                )
            } else {
                val moonFillAlpha = if (active) (if (dark) 0.68f else 0.74f) else (if (dark) 0.32f else 0.40f)
                val starFillAlpha = if (active) (if (dark) 0.85f else 0.82f) else (if (dark) 0.48f else 0.52f)
                withTransform({ scale(size.width / 24f, size.height / 24f, Offset.Zero) }) {
                    drawPath(crescentPath, palette.fill.copy(alpha = moonFillAlpha))
                    drawPath(
                        path = crescentPath,
                        color = strokeColor,
                        style = Stroke(width = 1.65f, cap = StrokeCap.Round, join = StrokeJoin.Round),
                    )
                    drawPath(mainStarPath, palette.fill.copy(alpha = starFillAlpha))
                    drawPath(
                        path = mainStarPath,
                        color = strokeColor,
                        style = Stroke(width = 1.15f, cap = StrokeCap.Round, join = StrokeJoin.Round),
                    )
                    drawCircle(
                        color = strokeColor,
                        radius = 0.95f,
                        center = Offset(20.6f, 10.2f),
                    )
                }
            }
        }
        if (daytime) {
            Icon(
                AppIcons.LightMode,
                contentDescription = null,
                modifier = Modifier.matchParentSize(),
                tint = strokeColor,
            )
        }
    }
}

internal fun dayProgressFraction(hour: Int, minute: Int): Float =
    ((hour.coerceIn(0, 23) * 60 + minute.coerceIn(0, 59)) / 1440f).coerceIn(0f, 1f)

private fun readLiveClockNow(): LiveClock {
    val now = LocalTime.now()
    return LiveClock(date = LocalDate.now(), hour = now.hour, minute = now.minute)
}

/** 通过系统分钟滴答与时间变更广播 + ON_RESUME 事件驱动的零轮询实时时钟。 */
@Composable
internal fun rememberLiveClock(): State<LiveClock> {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val state = remember { mutableStateOf(readLiveClockNow()) }
    DisposableEffect(context, lifecycleOwner) {
        val refresh = { state.value = readLiveClockNow() }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                refresh()
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refresh()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        refresh()
        onDispose {
            runCatching { context.unregisterReceiver(receiver) }
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }
    return state
}

internal val FloatingDockBottomGap = 10.dp
internal val FloatingDockPlayerHeight = 44.dp

internal data class FloatingDockMetrics(
    val heightDp: Float,
    val labelHeightDp: Float,
    val assistantMaxWidthDp: Float,
    val indicatorMaxWidthDp: Float,
)

internal data class DockIndicatorGeometry(
    val leftPx: Float,
    val topPx: Float,
    val widthPx: Float,
    val heightPx: Float,
    val cornerRadiusPx: Float,
)

internal fun computeFloatingDockMetrics(fontScale: Float): FloatingDockMetrics {
    val safeScale = fontScale.coerceIn(0.85f, 2.0f)
    val lines = if (safeScale >= 1.5f) 2 else 1
    val labelHeightDp = 15f * safeScale * lines
    val heightDp = maxOf(60f, labelHeightDp + 44f)
    val innerHeightDp = heightDp - 10f
    // 正常字号保持 54dp 外宽（扣 4dp 左右边距即 50x50 正圆），大字体按高度平滑放宽防止裁字
    val assistantMaxWidthDp = minOf(76f, maxOf(54f, innerHeightDp + 4f))
    val indicatorMaxWidthDp = maxOf(66f, innerHeightDp + 12f)
    return FloatingDockMetrics(
        heightDp = heightDp,
        labelHeightDp = labelHeightDp,
        assistantMaxWidthDp = assistantMaxWidthDp,
        indicatorMaxWidthDp = indicatorMaxWidthDp,
    )
}

internal fun computeDockIndicatorGeometry(
    containerWidthPx: Float,
    containerHeightPx: Float,
    slotCount: Int,
    position: Float,
    rtl: Boolean,
    horizontalInsetPx: Float,
    verticalInsetPx: Float,
    maxWidthPx: Float,
): DockIndicatorGeometry {
    val slotWidth = if (slotCount > 0) containerWidthPx / slotCount else 0f
    val width = minOf(slotWidth - horizontalInsetPx, maxWidthPx).coerceAtLeast(0f)
    val height = (containerHeightPx - verticalInsetPx).coerceAtLeast(0f)
    val index = if (rtl) (slotCount - 1) - position else position
    val left = slotWidth * (index + 0.5f) - width / 2f
    val top = (containerHeightPx - height) / 2f
    return DockIndicatorGeometry(
        leftPx = left,
        topPx = top,
        widthPx = width,
        heightPx = height,
        cornerRadiusPx = minOf(width, height) / 2f,
    )
}

@Composable
internal fun FloatingDock(
    selected: Tab,
    safeBottom: WindowInsets,
    metrics: FloatingDockMetrics,
    modifier: Modifier = Modifier,
    player: (@Composable () -> Unit)? = null,
    open: (Tab) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val dark = LocalDark.current
    val cornerRadius = if (player == null) 100.dp else 42.dp
    val shape = if (player == null) CircleShape else RoundedCornerShape(cornerRadius)
    val dockHeight = metrics.heightDp.dp
    val labelHeight = metrics.labelHeightDp.dp
    val indicatorMaxWidth = metrics.indicatorMaxWidthDp.dp
    val clock by rememberLiveClock()
    val isDaytime = isDaytimeHour(clock.hour)
    Box(
        modifier.fillMaxWidth().windowInsetsPadding(safeBottom)
            .padding(start = 16.dp, end = 16.dp, bottom = FloatingDockBottomGap),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.widthIn(max = 440.dp).fillMaxWidth()
                .shadow(
                    elevation = if (dark) 0.dp else 10.dp,
                    shape = shape,
                    ambientColor = Color.Black.copy(alpha = 0.08f),
                    spotColor = Color.Black.copy(alpha = 0.11f),
                )
                .clip(shape)
                .systemMaterial(colors.surface, if (dark) 0.94f else 0.95f, cornerRadius),
        ) {
            player?.invoke()
            Box(Modifier.fillMaxWidth().height(dockHeight).padding(horizontal = 4.dp)) {
                DockIndicator(selected, indicatorMaxWidth, Modifier.matchParentSize())
                Row(Modifier.fillMaxSize().selectableGroup()) {
                    Tab.entries.forEach { tab ->
                        DockItem(
                            tab = tab,
                            active = tab == selected,
                            isDaytime = isDaytime,
                            labelHeight = labelHeight,
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                        ) { open(tab) }
                    }
                }
            }
        }
    }
}

@Composable
internal fun FloatingDockPlayer(
    playbackState: State<PlaybackStateSnapshot>,
    onOpen: () -> Unit,
    onTogglePlay: () -> Unit,
    onOpenQueue: () -> Unit,
) {
    val playback by playbackState
    val hc = hcColors
    val accent = if (playback.accentArgb == 0L) hc.accent else Color(playback.accentArgb.toInt())
    Column(Modifier.fillMaxWidth().height(FloatingDockPlayerHeight)) {
        Row(
            Modifier.fillMaxWidth().weight(1f).padding(start = 18.dp, end = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier.weight(1f).fillMaxHeight()
                    .clip(ContinuousRoundedShape(10.dp)).actionFeedback(label = "打开全屏播放页", action = onOpen),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TrackCoverImage(
                    coverFile = playback.coverFile,
                    coverUrl = playback.coverUrl,
                    fallbackCoverUrls = playback.coverFallbackUrls,
                    accentArgb = playback.accentArgb,
                    decodePx = 96,
                    iconSize = 14.dp,
                    modifier = Modifier.size(30.dp).clip(ContinuousRoundedShape(8.dp)),
                )
                val detail = when {
                    playback.error != null -> "播放异常"
                    playback.isPreparing -> "正在加载…"
                    else -> playback.artist
                }
                val title = playback.title.ifBlank { playback.source.label }
                Text(
                    listOf(title, detail).filter(String::isNotBlank).joinToString(" · "),
                    color = hc.label,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            ActionIcon(onClick = onTogglePlay, enabled = !playback.isPreparing, modifier = Modifier.size(40.dp)) {
                AnimatedAppIcon(
                    AppIconMotion.Playback, playback.isPlaying,
                    if (playback.isPlaying) "暂停播放" else "继续播放",
                    modifier = Modifier.size(19.dp),
                    tint = hc.label,
                )
            }
            ActionIcon(onClick = onOpenQueue, modifier = Modifier.size(40.dp)) {
                Icon(AppIcons.Checklist, "播放队列", modifier = Modifier.size(19.dp), tint = hc.label)
            }
        }
        val separator = Modifier.fillMaxWidth().padding(horizontal = 26.dp)
        val separatorColor = hc.separator
        if (playback.durationMs > 0) {
            LinearProgressIndicator(
                progress = { (playback.positionMs.toFloat() / playback.durationMs).coerceIn(0f, 1f) },
                modifier = separator.height(1.dp),
                color = accent,
                trackColor = separatorColor,
                drawStopIndicator = {},
            )
        } else HorizontalDivider(modifier = separator, thickness = 0.5.dp, color = separatorColor)
    }
}

@Composable
private fun DockIndicator(selected: Tab, maxWidth: Dp, modifier: Modifier) {
    val dark = LocalDark.current
    val color = if (dark) Color(0x20FFFFFF) else Color(0x121C1C1E)
    val position = if (ValueAnimator.areAnimatorsEnabled()) {
        animateFloatAsState(
            selected.ordinal.toFloat(),
            HcMotion.indicatorSpring(),
            label = "导航选中位置",
        ).value
    } else selected.ordinal.toFloat()
    Canvas(modifier) {
        val geom = computeDockIndicatorGeometry(
            containerWidthPx = size.width,
            containerHeightPx = size.height,
            slotCount = Tab.entries.size,
            position = position,
            rtl = layoutDirection == LayoutDirection.Rtl,
            horizontalInsetPx = 4.dp.toPx(),
            verticalInsetPx = 10.dp.toPx(),
            maxWidthPx = maxWidth.toPx(),
        )
        drawRoundRect(
            color = color,
            topLeft = Offset(geom.leftPx, geom.topPx),
            size = Size(geom.widthPx, geom.heightPx),
            cornerRadius = CornerRadius(geom.cornerRadiusPx),
        )
    }
}

@Composable
private fun DockItem(
    tab: Tab,
    active: Boolean,
    isDaytime: Boolean,
    labelHeight: Dp,
    modifier: Modifier = Modifier,
    open: () -> Unit,
) {
    val hc = hcColors
    val dark = LocalDark.current
    val interaction = remember { MutableInteractionSource() }
    val pressed = interaction.collectIsPressedAsState()
    val foreground = if (active) hc.accent else hc.secondaryLabel
    val pressColor = hc.pressOverlay
    val iconGlow = if (tab == Tab.TODAY && active) {
        val skyColor = todaySkyPalette(daytime = isDaytime, dark = dark).glow
        val alpha = if (dark) 0.24f else 0.18f
        Modifier.drawBehind {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(skyColor.copy(alpha = alpha), Color.Transparent),
                    radius = 17.dp.toPx(),
                ),
            )
        }
    } else {
        Modifier
    }
    Box(
        modifier.clip(CircleShape)
            .drawBehind {
                if (pressed.value) drawCircle(pressColor, radius = size.minDimension * 0.37f)
            }
            .selectable(active, interactionSource = interaction, indication = null, role = Role.Tab, onClick = open),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.pressMotion(interaction, pressedScale = .93f, pressedAlpha = .78f).fillMaxSize().padding(horizontal = 2.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Box(iconGlow.size(22.dp), contentAlignment = Alignment.Center) {
                if (tab == Tab.TODAY) {
                    val animated = ValueAnimator.areAnimatorsEnabled()
                    if (animated) {
                        Crossfade(
                            targetState = isDaytime,
                            animationSpec = tween(durationMillis = 260),
                            label = "今日昼夜图标",
                        ) { daytime ->
                            TodaySkyIcon(
                                daytime = daytime,
                                active = active,
                                dark = dark,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    } else {
                        TodaySkyIcon(
                            daytime = isDaytime,
                            active = active,
                            dark = dark,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                } else {
                    Icon(tab.icon, contentDescription = null, modifier = Modifier.size(22.dp), tint = foreground)
                }
            }
            Spacer(Modifier.height(2.dp))
            Box(Modifier.fillMaxWidth().height(labelHeight), contentAlignment = Alignment.Center) {
                Text(
                    text = tab.label,
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                    color = foreground,
                )
            }
        }
    }
}
