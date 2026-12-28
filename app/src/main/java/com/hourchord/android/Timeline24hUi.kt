package com.hourchord.android

import android.animation.ValueAnimator
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith

import android.app.DatePickerDialog
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.navigation.NavController
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val timelineHourHeight = 60.dp
private val timelineDividerWidth = 0.5.dp
private val timelineGutterWidth = 42.dp
private val timelineMonthDayFmt = DateTimeFormatter.ofPattern("M月d日", Locale.SIMPLIFIED_CHINESE)
private val timelineSlashDateFmt = DateTimeFormatter.ofPattern("M/dd", Locale.ROOT)

/**
 * 日模式顶部 7 天周条是否用紧凑日期：屏幕逻辑宽 < 380dp（如 360dp）或大字体时，
 * 非紧凑「12/08」11.5sp + 7dp 内边距会超出列宽被硬裁切，改紧凑「12/8」10sp 保证完整显示。
 */
internal fun timelineDayStripCompact(screenWidthDp: Int, fontScale: Float): Boolean =
    screenWidthDp < 380 || fontScale > 1.15f

private val timelineAccentPalette = listOf(
    Color(0xFF447CB7), // 蓝
    Color(0xFF378979), // 青绿
    Color(0xFF865FC3), // 紫
    Color(0xFFB46A31), // 琥珀
    Color(0xFFB8567E), // 玫红
)

internal fun timelineAccentForTitle(title: String): Color =
    timelineAccentPalette[timelineColorIndex(title)]

/** 周视图 7 列窄格去除符号/感叹号文本前缀以保留标题完整可读性，日视图保留待办优先级标记。 */
internal fun timelineCompactDisplayTitle(
    title: String,
    isTodo: Boolean,
    priorityBang: String,
    compactWeek: Boolean,
): String = when {
    compactWeek -> title
    isTodo && priorityBang.isNotEmpty() -> "$priorityBang $title"
    else -> title
}

/**
 * 周视图窄列中，无明确结束时间的单点事项在不重叠紧邻下文块的前提下扩展到更易读的最小高度，
 * 避免 1 行文本被裁成「○ !!!…」。
 */
internal fun computeTimelineBlockHeightDp(
    block: TimelineBlock,
    dayBlocks: List<TimelineBlock>,
    hourHeightDp: Float,
    compactWeek: Boolean,
): Float {
    val base = hourHeightDp * (block.visualMinutes / 60f)
    if (!compactWeek) return base.coerceAtLeast(28f)
    val targetMin = 44f
    if (base >= targetMin) return base
    val nextStart = dayBlocks
        .asSequence()
        .filter { other ->
            other !== block &&
                other.startMinute > block.startMinute &&
                (block.lanes == 1 || other.lanes == 1 || other.lane == block.lane)
        }
        .minOfOrNull { it.startMinute }
        ?: TIMELINE_DAY_MINUTES
    val availMin = (nextStart - block.startMinute - 2).coerceAtLeast(block.visualMinutes)
    val maxSafe = hourHeightDp * (availMin / 60f)
    return minOf(targetMin, maxSafe).coerceAtLeast(base.coerceAtLeast(26f))
}

/** 24 小时表待办与系统日程角标文案：待办完成后实时切为「已完成」。 */
internal fun timelineBadgeLabel(
    isTodo: Boolean,
    isSystem: Boolean,
    todoCompleted: Boolean,
): String? = when {
    isTodo && todoCompleted -> "已完成"
    isTodo && !isSystem -> "待办"
    isSystem -> "系统"
    else -> null
}

@Composable
private fun TimelineBadgeText(
    label: String,
    accent: Color,
    fontWeight: FontWeight,
    modifier: Modifier = Modifier,
) {
    val animate = ValueAnimator.areAnimatorsEnabled()
    if (animate) {
        AnimatedContent(
            targetState = label,
            transitionSpec = {
                (fadeIn(tween(160)) + scaleIn(tween(160), initialScale = 0.92f)) togetherWith
                    (fadeOut(tween(120)) + scaleOut(tween(120), targetScale = 0.92f))
            },
            modifier = modifier,
            label = "24h待办角标切换",
        ) { current ->
            Text(
                current,
                fontSize = 9.sp,
                fontWeight = fontWeight,
                color = accent,
                maxLines = 1,
                softWrap = false,
            )
        }
    } else {
        Text(
            label,
            fontSize = 9.sp,
            fontWeight = fontWeight,
            color = accent,
            maxLines = 1,
            softWrap = false,
            modifier = modifier,
        )
    }
}

private data class TimelinePalette(
    val panel: Color,
    val subtle: Color,
    val divider: Color,
    val halfDivider: Color,
    val todayTint: Color,
    val accentBlue: Color,
    val nowRed: Color,
    val text: Color,
    val textMuted: Color,
)

@Composable
private fun rememberTimelinePalette(): TimelinePalette {
    val dark = LocalDark.current
    val hc = hcColors
    return remember(dark, hc) {
        if (dark) {
            TimelinePalette(
                panel = Color(0xFF000000),
                subtle = Color(0xFF141416),
                divider = hc.separator.copy(alpha = 0.65f),
                halfDivider = hc.separator.copy(alpha = 0.24f),
                todayTint = hc.accentSoft.copy(alpha = 0.26f),
                accentBlue = hc.accent,
                nowRed = hc.brand,
                text = hc.label,
                textMuted = hc.secondaryLabel,
            )
        } else {
            TimelinePalette(
                panel = hc.surfaceElevated,
                subtle = hc.bgGrouped,
                divider = hc.separator.copy(alpha = 0.55f),
                halfDivider = hc.separator.copy(alpha = 0.22f),
                todayTint = hc.accentSoft.copy(alpha = 0.24f),
                accentBlue = hc.accent,
                nowRed = hc.brand,
                text = hc.label,
                textMuted = hc.secondaryLabel,
            )
        }
    }
}

private fun timelineItemColors(
    item: TimelineEventItem,
    dark: Boolean,
    palette: TimelinePalette,
    warmColor: Color,
    vividWeek: Boolean = false,
): Triple<Color, Color, Color> {
    val accent = if (item.isTodo) {
        val prio = item.todoPriority()
        if (prio == TodoPriority.NORMAL) warmColor else todoPriorityColor(prio, dark)
    } else {
        timelineAccentForTitle(item.title)
    }
    val bgAlpha = when {
        item.isTodo && vividWeek && dark -> 0.24f
        item.isTodo && vividWeek -> 0.14f
        item.isTodo && dark -> 0.18f
        item.isTodo -> 0.10f
        vividWeek && dark -> 0.44f
        vividWeek && !dark -> 0.22f
        dark -> 0.34f
        else -> 0.14f
    }
    val bg = accent.copy(alpha = bgAlpha).compositeOver(palette.panel)
    val textColor = if (dark) palette.text else accent.copy(alpha = 0.42f).compositeOver(palette.text)
    return Triple(accent, bg, textColor)
}

enum class TimelineViewMode(val label: String) {
    DAY("日"),
    WEEK("周"),
}

/**
 * 工作台直达的独立全面屏 24 小时时间表页面（默认进入日视图）。
 */
internal fun timelineEnterTransition(): EnterTransition =
    if (ValueAnimator.areAnimatorsEnabled()) {
        fadeIn(tween(115), initialAlpha = 0.55f) + scaleIn(tween(115), initialScale = 0.99f)
    } else EnterTransition.None

internal fun timelineExitTransition(): ExitTransition =
    if (ValueAnimator.areAnimatorsEnabled()) fadeOut(tween(80)) else ExitTransition.None

@Composable
fun Timeline24hScreen(
    snapshot: Snapshot,
    model: WorkbenchModel,
    nav: NavController,
    initialDay: String = "",
) {
    val today = remember { LocalDate.now() }
    var selectedDateText by rememberSaveable(initialDay) {
        val parsed = runCatching { LocalDate.parse(initialDay) }.getOrNull() ?: today
        mutableStateOf(parsed.toString())
    }
    val selectedDate = remember(selectedDateText) { LocalDate.parse(selectedDateText) }

    Timeline24hContent(
        snapshot = snapshot,
        model = model,
        nav = nav,
        selectedDate = selectedDate,
        onSelectDate = { selectedDateText = it.toString() },
        onBack = { nav.popBackStack() },
        onSwitchCalendar = { nav.navigate("list/${Kind.EVENT.name}?day=$selectedDate") },
        modifier = Modifier.fillMaxSize(),
    )
}

/**
 * 全面屏无边框 24 小时时间表主体（同时服务独立 24h 页面与日程页内「24h 时间表」模式）：
 * - 单行紧凑顶栏与无外边距全面屏贴边网格，最大化日/周视图有效展示面积；
 * - 周视图等分 7 列一屏全览，无需横向滚动；
 * - 取消空白网格点击误触新建，改由右下角专属圆形悬浮「+」按键发起快捷新建；
 * - 点击本机日程或系统日历日程均先展示详细信息弹窗，再按需进入编辑。
 */
@Composable
fun Timeline24hContent(
    snapshot: Snapshot,
    model: WorkbenchModel,
    nav: NavController,
    selectedDate: LocalDate,
    onSelectDate: (LocalDate) -> Unit,
    onBack: () -> Unit,
    onSwitchCalendar: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val dark = LocalDark.current
    val hc = hcColors
    val palette = rememberTimelinePalette()
    val colors = MaterialTheme.colorScheme
    val zone = ZoneId.systemDefault()
    val bottomSafe = WindowInsets.navigationBars.only(WindowInsetsSides.Bottom)
        .union(WindowInsets.mandatorySystemGestures.only(WindowInsetsSides.Bottom))
        .asPaddingValues()
        .calculateBottomPadding()

    var modeName by rememberSaveable { mutableStateOf(TimelineViewMode.DAY.name) }
    val mode = TimelineViewMode.entries.firstOrNull { it.name == modeName } ?: TimelineViewMode.DAY

    val nowMinutes by produceState(nowLocalMinutes()) {
        while (true) {
            delay(30_000L)
            value = nowLocalMinutes()
        }
    }
    val today = LocalDate.now()
    val weekDates = remember(selectedDate) { weekDatesMondayFirst(selectedDate) }
    val displayDates = remember(mode, selectedDate, weekDates) {
        if (mode == TimelineViewMode.WEEK) weekDates else listOf(selectedDate)
    }
    val anniversaries = remember(snapshot.options) { snapshot.anniversaries() }

    // 联动读取已授权的 Android 系统日历（含前一天避免跨午夜漏算）
    val savedCalOption = snapshot.option(SYSTEM_CALENDAR_OPTION)
    val legacyCal = remember(savedCalOption) { SystemCalendarKey.decode(savedCalOption) }
    val systemCalendarLinked = savedCalOption == SYSTEM_CALENDAR_ALL || legacyCal != null
    val reader = remember(context) { SystemCalendarReader(context) }
    var foreground by remember { mutableStateOf(false) }
    var systemCalendarTick by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        foreground = true
        onPauseOrDispose { foreground = false }
    }
    val weekAnchor = weekDates.first()
    var systemRead by remember(savedCalOption, weekAnchor, zone, foreground, systemCalendarTick) {
        mutableStateOf<SystemCalendarRead?>(null)
    }
    var viewingLocalEventId by rememberSaveable { mutableStateOf<String?>(null) }
    var viewingLocalTodoId by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmingDeleteTodo by remember { mutableStateOf<Entry?>(null) }
    var viewingSystemEvent by remember(savedCalOption, weekAnchor, foreground) {
        mutableStateOf<SourcedCalendarOccurrence?>(null)
    }
    LaunchedEffect(systemCalendarLinked, savedCalOption, weekAnchor, zone, foreground, systemCalendarTick) {
        if (!foreground || !systemCalendarLinked || !context.hasCalendarReadPermission()) return@LaunchedEffect
        val window = CalendarReadRange(weekAnchor.minusDays(1), weekAnchor.plusDays(8), zone)
        systemRead = try {
            reader.readRange(key = legacyCal, window = window, includeOutOfWindowSingles = false)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    val localEvents = snapshot[Kind.EVENT]
    val localTodos = snapshot[Kind.TODO]
    val localItemsByDay = remember(localEvents) {
        localEvents.mapNotNull { it.toTimelineEventItem() }.groupBy { it.date }
    }
    val localTodosByDay = remember(localTodos) {
        localTodos.mapNotNull { it.toTimelineTodoItem() }.groupBy { it.date }
    }
    val dayHasAnyMap = remember(localItemsByDay, localTodosByDay, systemRead, weekDates, zone) {
        weekDates.associateWith { d ->
            !localItemsByDay[d].isNullOrEmpty() ||
                !localTodosByDay[d].isNullOrEmpty() ||
                systemRead?.occurrences.orEmpty().any { it.event.coversDay(d, zone) }
        }
    }

    val dayLayouts = remember(displayDates, localItemsByDay, localTodosByDay, systemRead, zone) {
        val sysOccurrences = systemRead?.occurrences.orEmpty()
        displayDates.map { day ->
            val localForDay = localItemsByDay[day].orEmpty()
            val todoForDay = localTodosByDay[day].orEmpty()
            val sysForDay = sysOccurrences
                .mapNotNull { occ ->
                    occ.toTimelineEventItemForDay(day, zone)?.let { mapped ->
                        if (occ.event.entryKind == CalendarEntryKind.TODO) {
                            mapped.copy(isTodo = true, todoCompleted = occ.event.completed)
                        } else mapped
                    }
                }
            val prevLocal = localItemsByDay[day.minusDays(1)].orEmpty() +
                localTodosByDay[day.minusDays(1)].orEmpty()
            layoutTimelineDay(
                date = day,
                dayItems = localForDay + todoForDay + sysForDay,
                previousDayLocalItems = prevLocal,
            )
        }
    }
    val hasAnyAllDay = remember(dayLayouts) { dayLayouts.any { it.allDay.isNotEmpty() } }
    val hasAnyUntimed = remember(dayLayouts) { dayLayouts.any { it.untimed.isNotEmpty() } }

    val verticalScroll = rememberScrollState()
    val hourPx = with(density) { timelineHourHeight.toPx() }
    val swipeThresholdPx = with(density) { 64.dp.toPx() }

    // 首次打开定位于当前时刻前 1.5 小时（凌晨 0~6 点默认定位于 07:30 方便查看白天安排）
    var didInitialScroll by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!didInitialScroll) {
            didInitialScroll = true
            val anchorMin = if (nowMinutes in 360..1380) (nowMinutes - 90).coerceAtLeast(0) else 450
            val targetPx = (anchorMin * hourPx / 60f).toInt()
            verticalScroll.scrollTo(targetPx)
        }
    }

    val jumpToday = {
        if (selectedDate != today) onSelectDate(today)
        scope.launch {
            val targetPx = ((nowLocalMinutes() - 90).coerceAtLeast(0) * hourPx / 60f).toInt()
            verticalScroll.animateScrollTo(targetPx)
        }
    }

    val stepPeriod: (Int) -> Unit = { dir ->
        val deltaDays = (if (mode == TimelineViewMode.WEEK) 7L else 1L) * dir.toLong()
        onSelectDate(selectedDate.plusDays(deltaDays))
    }

    val openDatePicker = {
        DatePickerDialog(
            context,
            { _, year, month, day -> onSelectDate(LocalDate.of(year, month + 1, day)) },
            selectedDate.year,
            selectedDate.monthValue - 1,
            selectedDate.dayOfMonth,
        ).show()
    }

    val openItem: (TimelineEventItem) -> Unit = { item ->
        if (item.isSystem && item.systemOccurrence != null) {
            viewingSystemEvent = item.systemOccurrence
        } else if (item.isTodo && item.localEntry != null) {
            viewingLocalTodoId = item.localEntry.id
        } else if (item.localEntry != null) {
            viewingLocalEventId = item.localEntry.id
        }
    }

    val quickCreate: (Kind) -> Unit = { targetKind ->
        val (startClock, endClock) = suggestQuickEventSlot(selectedDate, today = today, nowMinutes = nowLocalMinutes())
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        nav.edit(
            targetKind,
            day = selectedDate.toString(),
            start = startClock,
            end = endClock,
        )
    }

    val periodTitle = if (mode == TimelineViewMode.DAY) {
        val separator = if (density.fontScale > 1.15f) "\n" else " "
        "${selectedDate.format(timelineMonthDayFmt)}$separator${chineseWeekdayShort(selectedDate.dayOfWeek)}"
    } else {
        "${weekDates.first().format(timelineSlashDateFmt)}–${weekDates.last().format(timelineSlashDateFmt)}"
    }

    Box(modifier = modifier) {
        Column(Modifier.fillMaxSize()) {
            // 1) 单行紧凑全面屏顶栏（返回 + 日期/翻页 + 今 + 待办显隐 + 日/周 + 日历）
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(appearanceSurface(palette.panel, 0.88f))
                    .statusBarsPadding()
                    .heightIn(min = 50.dp)
                    .padding(start = 2.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(1.dp),
            ) {
                ActionIcon(onClick = onBack, modifier = Modifier.size(32.dp)) {
                    Icon(AppIcons.ArrowBack, "返回", Modifier.size(20.dp), tint = palette.accentBlue)
                }
                IconButton(
                    onClick = { stepPeriod(-1) },
                    modifier = Modifier.size(22.dp),
                ) {
                    Icon(
                        AppIcons.ChevronLeft,
                        if (mode == TimelineViewMode.WEEK) "上一周" else "前一天",
                        Modifier.size(15.dp),
                        tint = palette.textMuted,
                    )
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = openDatePicker)
                        .padding(horizontal = 2.dp, vertical = 2.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        "${selectedDate.year}年",
                        fontSize = 10.sp,
                        lineHeight = 11.sp,
                        color = palette.textMuted,
                        maxLines = 1,
                        style = LocalTextStyle.current.copy(fontFeatureSettings = HcTabularNums),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Text(
                            text = periodTitle,
                            fontSize = 13.sp,
                            lineHeight = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = palette.text,
                            maxLines = if (mode == TimelineViewMode.DAY) 2 else 1,
                            softWrap = mode == TimelineViewMode.DAY,
                            overflow = if (mode == TimelineViewMode.DAY) TextOverflow.Clip else TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.weight(1f, fill = false),
                            style = LocalTextStyle.current.copy(fontFeatureSettings = HcTabularNums),
                        )
                        Icon(AppIcons.ArrowDropDown, "选择日期", Modifier.size(14.dp), tint = palette.textMuted)
                    }
                }
                IconButton(
                    onClick = { stepPeriod(1) },
                    modifier = Modifier.size(22.dp),
                ) {
                    Icon(
                        AppIcons.ChevronRight,
                        if (mode == TimelineViewMode.WEEK) "下一周" else "后一天",
                        Modifier.size(15.dp),
                        tint = palette.textMuted,
                    )
                }
                Surface(
                    onClick = { jumpToday() },
                    shape = RoundedCornerShape(8.dp),
                    color = if (selectedDate == today) hc.accentSoft else palette.subtle,
                    border = BorderStroke(0.5.dp, if (selectedDate == today) palette.accentBlue.copy(alpha = 0.55f) else palette.divider),
                ) {
                    Text(
                        text = "今",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = palette.accentBlue,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                    )
                }
                TimelineModeToggle(
                    mode = mode,
                    palette = palette,
                    onSelect = { modeName = it.name },
                )
                ActionIcon(onClick = onSwitchCalendar, modifier = Modifier.size(32.dp)) {
                    Icon(AppIcons.CalendarDays, "回到日程", Modifier.size(18.dp), tint = palette.text)
                }
            }

            HorizontalDivider(thickness = timelineDividerWidth, color = palette.divider)

            // 2) 日视图顶部紧凑 7 天周条
            if (mode == TimelineViewMode.DAY) {
                val stripDensity = LocalDensity.current
                val stripCompact = timelineDayStripCompact(
                    (LocalWindowInfo.current.containerSize.width / stripDensity.density).toInt(),
                    stripDensity.fontScale,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(palette.subtle)
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    weekDates.forEach { d ->
                        TimelineWeekStripDay(
                            date = d,
                            isSelected = d == selectedDate,
                            isToday = d == today,
                            hasEvent = dayHasAnyMap[d] == true,
                            hasTodo = false,
                            warmColor = hc.warm,
                            palette = palette,
                            compact = stripCompact,
                            modifier = Modifier.weight(1f),
                            onClick = { onSelectDate(d) },
                        )
                    }
                }
                HorizontalDivider(thickness = timelineDividerWidth, color = palette.divider)
            }

            // 3) 固定列头（周视图 7 列等宽贴边）+ 按需显示的全天/未定时间行 + 满屏 24 小时可滚动网格
            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .pointerInput(mode, selectedDate) {
                        var totalDragX = 0f
                        detectHorizontalDragGestures(
                            onDragStart = { totalDragX = 0f },
                            onHorizontalDrag = { _, dragAmount -> totalDragX += dragAmount },
                            onDragEnd = {
                                if (totalDragX <= -swipeThresholdPx) stepPeriod(1)
                                else if (totalDragX >= swipeThresholdPx) stepPeriod(-1)
                                totalDragX = 0f
                            },
                            onDragCancel = { totalDragX = 0f },
                        )
                    },
            ) {
                val dividerCount = if (mode == TimelineViewMode.WEEK) 6 else 0
                val availableForDays = (maxWidth - timelineGutterWidth - timelineDividerWidth - (timelineDividerWidth * dividerCount)).coerceAtLeast(180.dp)
                val columnWidth: Dp = if (mode == TimelineViewMode.DAY) {
                    availableForDays
                } else {
                    availableForDays / 7f
                }

                Column(Modifier.fillMaxSize()) {
                    // 3a. 周视图顶部 7 列日期头（参考课表样式：左侧单行月份，右侧 7 列铺满全宽）
                    if (mode == TimelineViewMode.WEEK) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(palette.subtle)
                                .height(IntrinsicSize.Min),
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(timelineGutterWidth)
                                    .fillMaxHeight()
                                    .clickable(onClick = openDatePicker)
                                    .padding(vertical = 4.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "${weekDates.first().monthValue}月",
                                    fontSize = 11.sp,
                                    lineHeight = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = palette.textMuted,
                                    textAlign = TextAlign.Center,
                                    maxLines = 1,
                                    softWrap = false,
                                    style = LocalTextStyle.current.copy(fontFeatureSettings = HcTabularNums),
                                )
                            }
                            Box(Modifier.width(timelineDividerWidth).fillMaxHeight().background(palette.divider))
                            Row(Modifier.weight(1f)) {
                                dayLayouts.forEachIndexed { idx, layout ->
                                    Box(
                                        modifier = Modifier
                                            .width(columnWidth)
                                            .background(if (layout.date == today) palette.todayTint else Color.Transparent)
                                            .padding(horizontal = 1.dp, vertical = 3.dp),
                                    ) {
                                        TimelineWeekStripDay(
                                            date = layout.date,
                                            isSelected = layout.date == selectedDate,
                                            isToday = layout.date == today,
                                            hasEvent = layout.allDay.isNotEmpty() || layout.untimed.isNotEmpty() || layout.timed.isNotEmpty(),
                                            hasTodo = false,
                                            warmColor = hc.warm,
                                            palette = palette,
                                            compact = true,
                                            modifier = Modifier.fillMaxWidth(),
                                            onClick = { onSelectDate(layout.date) },
                                        )
                                    }
                                    if (idx < dayLayouts.lastIndex) {
                                        Box(Modifier.width(timelineDividerWidth).fillMaxHeight().background(palette.divider))
                                    }
                                }
                            }
                        }
                        HorizontalDivider(thickness = timelineDividerWidth, color = palette.divider)
                    }

                    // 3b. 按需显示「全天」行与「未定时间」行（空时不占垂直空间）
                    if (hasAnyAllDay) {
                        TimelineUntimedStripRow(
                            rowName = "全天",
                            days = dayLayouts,
                            itemsSelector = { it.allDay },
                            today = today,
                            columnWidth = columnWidth,
                            compactWeek = mode == TimelineViewMode.WEEK,
                            palette = palette,
                            dark = dark,
                            warmColor = hc.warm,
                            onOpenItem = openItem,
                        )
                        HorizontalDivider(thickness = timelineDividerWidth, color = palette.divider)
                    }

                    if (hasAnyUntimed) {
                        TimelineUntimedStripRow(
                            rowName = "未定",
                            days = dayLayouts,
                            itemsSelector = { it.untimed },
                            today = today,
                            columnWidth = columnWidth,
                            compactWeek = mode == TimelineViewMode.WEEK,
                            palette = palette,
                            dark = dark,
                            warmColor = hc.warm,
                            onOpenItem = openItem,
                        )
                        HorizontalDivider(thickness = timelineDividerWidth, color = palette.divider)
                    }

                    // 3c. 24 小时可滚动时间轴本体（00:00 ~ 24:00），底部留足安全区与悬浮键避让空间
                    val gridBodyHeight = timelineHourHeight * 24 + 18.dp
                    val bottomScrollAllowance = bottomSafe + 84.dp
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .verticalScroll(verticalScroll),
                    ) {
                        Column(Modifier.fillMaxWidth()) {
                            Row(modifier = Modifier.fillMaxWidth().height(gridBodyHeight)) {
                                // 左侧紧凑时间轴刻度（00:00 ~ 24:00）
                                Box(
                                    modifier = Modifier
                                        .width(timelineGutterWidth)
                                        .fillMaxHeight()
                                        .background(appearanceSurface(palette.panel, 0.82f)),
                                ) {
                                    for (hour in 0..24) {
                                        val topDp = timelineHourHeight * hour
                                        Text(
                                            text = formatClockMinutes(hour * 60),
                                            fontSize = 10.sp,
                                            lineHeight = 12.sp,
                                            color = palette.textMuted,
                                            textAlign = TextAlign.End,
                                            style = LocalTextStyle.current.copy(fontFeatureSettings = HcTabularNums),
                                            modifier = Modifier
                                                .align(Alignment.TopEnd)
                                                .offset(y = (topDp - 6.dp).coerceAtLeast(1.dp))
                                                .padding(end = 5.dp),
                                        )
                                    }
                                }
                                Box(Modifier.width(timelineDividerWidth).fillMaxHeight().background(palette.divider))

                                // 右侧日/周列区域（全宽贴边铺开，已取消空白点击误触新建）
                                Row(
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxHeight(),
                                ) {
                                    dayLayouts.forEachIndexed { idx, dayLayout ->
                                        val isTodayCol = dayLayout.date == today
                                        val isCompactWeek = mode == TimelineViewMode.WEEK
                                        Box(
                                            modifier = Modifier
                                                .width(columnWidth)
                                                .fillMaxHeight()
                                                .background(appearanceSurface(if (isTodayCol && isCompactWeek) palette.todayTint else palette.panel, 0.76f)),
                                        ) {
                                            // 单画布一次性绘制全部整点/半点 0.5dp 精细网格线
                                            Canvas(modifier = Modifier.fillMaxSize()) {
                                                val w = size.width
                                                val hPx = timelineHourHeight.toPx()
                                                val halfPx = hPx / 2f
                                                val strokePx = 0.5.dp.toPx()
                                                for (hour in 0..24) {
                                                    val y = hour * hPx
                                                    drawLine(
                                                        color = palette.divider,
                                                        start = Offset(0f, y),
                                                        end = Offset(w, y),
                                                        strokeWidth = strokePx,
                                                    )
                                                    if (hour < 24) {
                                                        val yHalf = y + halfPx
                                                        drawLine(
                                                            color = palette.halfDivider,
                                                            start = Offset(0f, yHalf),
                                                            end = Offset(w, yHalf),
                                                            strokeWidth = strokePx,
                                                        )
                                                    }
                                                }
                                            }

                                            // 定时日程块（按重叠分列结果与周视图最小可读高度定位，点击查看详情）
                                            val padX = if (isCompactWeek) 1.dp else 3.dp
                                            dayLayout.timed.forEach { block ->
                                                val topDp = timelineHourHeight * (block.startMinute / 60f)
                                                val heightDp = computeTimelineBlockHeightDp(
                                                    block = block,
                                                    dayBlocks = dayLayout.timed,
                                                    hourHeightDp = timelineHourHeight.value,
                                                    compactWeek = isCompactWeek,
                                                ).dp
                                                val laneWidth = columnWidth / block.lanes
                                                val leftDp = laneWidth * block.lane + padX
                                                val blockWidth = (laneWidth - padX * 2).coerceAtLeast(18.dp)
                                                TimelineEventBlock(
                                                    block = block,
                                                    compactWeek = isCompactWeek,
                                                    dark = dark,
                                                    warmColor = hc.warm,
                                                    palette = palette,
                                                    heightDp = heightDp,
                                                    modifier = Modifier
                                                        .offset(x = leftDp, y = topDp)
                                                        .width(blockWidth)
                                                        .height(heightDp),
                                                    onClick = { openItem(block.item) },
                                                )
                                            }

                                            // 当日实时当前时间红线 + 圆点 + 时刻气泡
                                            if (isTodayCol) {
                                                val nowTopDp = timelineHourHeight * (nowMinutes / 60f)
                                                TimelineNowIndicator(
                                                    label = formatClockMinutes(nowMinutes),
                                                    compactWeek = isCompactWeek,
                                                    palette = palette,
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .offset(y = nowTopDp - 9.dp),
                                                )
                                            }
                                        }
                                        if (idx < dayLayouts.lastIndex) {
                                            Box(Modifier.width(timelineDividerWidth).fillMaxHeight().background(palette.divider))
                                        }
                                    }
                                }
                            }
                            Spacer(Modifier.height(bottomScrollAllowance))
                        }
                    }
                }
            }
        }

        // 右下角专属悬浮圆形快捷新建按键（单击直达新建统一日程/待办，避让底部系统手势区）
        val fabInteraction = remember { MutableInteractionSource() }
        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 18.dp, bottom = 18.dp + bottomSafe),
        ) {
            FloatingActionButton(
                onClick = { quickCreate(Kind.TODO) },
                shape = CircleShape,
                containerColor = hc.accentFill,
                contentColor = hc.onAccentFill,
                interactionSource = fabInteraction,
                elevation = FloatingActionButtonDefaults.elevation(
                    defaultElevation = 5.dp,
                    pressedElevation = 8.dp,
                ),
                modifier = Modifier
                    .size(56.dp)
                    .pressMotion(fabInteraction, pressedScale = 0.94f)
                    .semantics { contentDescription = "快捷新建日程与待办" },
            ) {
                Icon(AppIcons.Add, "快捷新建", modifier = Modifier.size(26.dp))
            }
        }
    }

    // 本机日程详细信息弹窗（点击日程先看详情，点「编辑」再进入表单）
    viewingLocalEventId?.let { targetId ->
        snapshot.find(targetId)?.takeIf { it.kind == Kind.EVENT }
    }?.let { current ->
        EventDetailDialog(
            entry = current,
            anniversaries = anniversaries,
            onEdit = {
                viewingLocalEventId = null
                nav.edit(Kind.EVENT, current)
            },
            onNotify = model::notify,
            onSystemCalendarWritten = { systemCalendarTick++ },
            onDismiss = { viewingLocalEventId = null },
        )
    }

    // 本机待办详细信息弹窗（直接勾选完成/子待办或定位日历）
    viewingLocalTodoId?.let { targetId ->
        snapshot.find(targetId)?.takeIf { it.kind == Kind.TODO }
    }?.let { current ->
        val todoDate = current.todoDay()
        TodoDetailDialog(
            entry = current,
            today = today,
            onToggleComplete = { completed -> model.setTodoCompleted(current.id, completed) },
            onToggleStep = { idx, done -> model.toggleTodoStep(current.id, idx, done) },
            onEdit = {
                viewingLocalTodoId = null
                nav.edit(Kind.TODO, current)
            },
            onDelete = {
                viewingLocalTodoId = null
                confirmingDeleteTodo = current
            },
            onOpenInCalendar = if (todoDate != null) ({
                viewingLocalTodoId = null
                onSelectDate(todoDate)
                onSwitchCalendar()
            }) else null,
            onNotify = model::notify,
            onSystemCalendarWritten = { systemCalendarTick++ },
            onDismiss = { viewingLocalTodoId = null },
        )
    }
    confirmingDeleteTodo?.let { target ->
        TodoDeleteConfirmDialog(
            item = target,
            onConfirm = {
                confirmingDeleteTodo = null
                model.delete(target)
                model.notify("已删除「${target.title.ifBlank { "未命名待办" }}」")
            },
            onDismiss = { confirmingDeleteTodo = null },
        )
    }

    // 系统日历事件详情弹窗（保持与日历页一致的只读权限核验与跳转）
    viewingSystemEvent?.let { current ->
        SystemCalendarDetailDialog(
            item = current,
            zone = zone,
            model = model,
            snapshot = snapshot,
            onViewInApp = { onSelectDate(current.event.startDay(zone)) },
            onDeleted = { systemCalendarTick++ },
            onDismiss = { viewingSystemEvent = null },
        )
    }
}

@Composable
private fun TimelineModeToggle(
    mode: TimelineViewMode,
    palette: TimelinePalette,
    onSelect: (TimelineViewMode) -> Unit,
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(palette.subtle)
            .border(1.dp, palette.divider, RoundedCornerShape(10.dp))
            .padding(2.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        TimelineViewMode.entries.forEach { item ->
            val active = item == mode
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (active) palette.panel else Color.Transparent)
                    .clickable(role = Role.Tab) { onSelect(item) }
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    item.label,
                    fontSize = 12.sp,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                    color = if (active) palette.accentBlue else palette.textMuted,
                )
            }
        }
    }
}

@Composable
private fun TimelineWeekStripDay(
    date: LocalDate,
    isSelected: Boolean,
    isToday: Boolean,
    hasEvent: Boolean,
    palette: TimelinePalette,
    compact: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    hasTodo: Boolean = false,
    warmColor: Color = Color(0xFFE8A33D),
) {
    val hc = hcColors
    val dark = LocalDark.current
    val largeFont = LocalDensity.current.fontScale > 1.15f
    val compactDate = compact || largeFont
    val cellBg = if (isToday && !isSelected) hc.brand.copy(alpha = if (dark) 0.14f else 0.08f) else Color.Transparent
    val weekdayColor = when {
        isToday -> hc.brand
        isSelected -> hc.label
        else -> palette.textMuted
    }
    val pillBg = when {
        isSelected && isToday -> hc.brand
        isSelected -> hc.accentFill
        else -> Color.Transparent
    }
    val dateColor = when {
        isSelected && isToday -> Color.White
        isSelected -> hc.onAccentFill
        isToday -> hc.brand
        else -> palette.text
    }
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(cellBg)
            .clickable(onClick = onClick)
            .padding(vertical = if (compact) 3.dp else 4.dp, horizontal = 1.dp)
            .semantics {
                contentDescription = buildString {
                    append("${date.format(timelineMonthDayFmt)} ${chineseWeekdayShort(date.dayOfWeek)}")
                    if (isToday) append("，今天")
                    if (hasEvent) append("，有日程")
                    if (hasTodo) append("，有待办")
                }
            },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            chineseWeekdayShort(date.dayOfWeek),
            fontSize = 10.sp,
            lineHeight = 12.sp,
            fontWeight = if (isSelected || isToday) FontWeight.SemiBold else FontWeight.Normal,
            color = weekdayColor,
            maxLines = 1,
        )
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .background(pillBg)
                .padding(horizontal = if (largeFont) 3.dp else if (compact) 5.dp else 7.dp, vertical = 1.5.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                if (compactDate) "${date.monthValue}/${date.dayOfMonth}" else date.format(timelineSlashDateFmt),
                fontSize = if (compactDate) 10.sp else 11.5.sp,
                lineHeight = if (compactDate) 12.sp else 14.sp,
                fontWeight = if (isSelected || isToday) FontWeight.Bold else FontWeight.SemiBold,
                color = dateColor,
                maxLines = 1,
                softWrap = false,
                style = LocalTextStyle.current.copy(fontFeatureSettings = HcTabularNums),
            )
        }
        if (hasEvent || hasTodo) {
            Row(
                modifier = Modifier.height(6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                if (hasEvent) {
                    Box(Modifier.size(4.dp).clip(CircleShape).background(hc.brand))
                }
                if (hasTodo) {
                    Box(Modifier.size(4.dp).border(1.1.dp, warmColor, CircleShape))
                }
            }
        } else {
            Spacer(Modifier.height(6.dp))
        }
    }
}

@Composable
private fun TimelineUntimedStripRow(
    rowName: String,
    days: List<TimelineDayLayout>,
    itemsSelector: (TimelineDayLayout) -> List<TimelineEventItem>,
    today: LocalDate,
    columnWidth: Dp,
    compactWeek: Boolean,
    palette: TimelinePalette,
    dark: Boolean,
    warmColor: Color,
    onOpenItem: (TimelineEventItem) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(appearanceSurface(palette.panel, 0.88f))
            .height(IntrinsicSize.Min)
            .heightIn(min = 32.dp),
    ) {
        Box(
            modifier = Modifier
                .width(timelineGutterWidth)
                .fillMaxHeight()
                .padding(horizontal = 2.dp, vertical = 4.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(rowName, fontSize = 10.sp, color = palette.textMuted, maxLines = 1)
        }
        Box(Modifier.width(timelineDividerWidth).fillMaxHeight().background(palette.divider))
        Row(modifier = Modifier.weight(1f)) {
            days.forEachIndexed { idx, day ->
                val list = itemsSelector(day)
                Column(
                    modifier = Modifier
                        .width(columnWidth)
                        .fillMaxHeight()
                        .background(if (day.date == today && days.size > 1) palette.todayTint else Color.Transparent)
                        .padding(horizontal = if (compactWeek) 1.dp else 4.dp, vertical = 3.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    list.take(3).forEach { item ->
                        val (accent, bg, textColor) = timelineItemColors(
                            item, dark, palette, warmColor, vividWeek = compactWeek,
                        )
                        val prioBang = if (item.isTodo) item.todoPriority().bang else ""
                        val displayText = timelineCompactDisplayTitle(item.title, item.isTodo, prioBang, compactWeek)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .alpha(if (item.isTodo && item.todoCompleted) 0.50f else 1f)
                                .clip(RoundedCornerShape(5.dp))
                                .background(bg)
                                .then(
                                    if (item.isTodo) {
                                        Modifier.border(
                                            0.5.dp,
                                            accent.copy(alpha = if (dark) 0.36f else 0.26f),
                                            RoundedCornerShape(5.dp),
                                        )
                                    } else Modifier,
                                )
                                .clickable { onOpenItem(item) }
                                .heightIn(min = 22.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                Modifier
                                    .padding(start = 1.5.dp, top = 2.dp, bottom = 2.dp)
                                    .width(if (compactWeek) 2.dp else 3.dp)
                                    .height(16.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(accent),
                            )
                            if (item.isTodo && !compactWeek) {
                                Spacer(Modifier.width(5.dp))
                                if (item.todoCompleted) {
                                    Box(
                                        Modifier.size(10.dp).clip(CircleShape).background(accent.copy(alpha = 0.78f)),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(AppIcons.Check, null, Modifier.size(7.dp), tint = Color.White)
                                    }
                                } else {
                                    Box(Modifier.size(10.dp).border(1.4.dp, accent, CircleShape))
                                }
                            }
                            Text(
                                text = displayText,
                                fontSize = if (compactWeek) 10.sp else 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = textColor,
                                textDecoration = if (item.isTodo && item.todoCompleted) TextDecoration.LineThrough else TextDecoration.None,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(horizontal = if (compactWeek) 3.dp else 6.dp, vertical = 2.dp),
                            )
                            if (!compactWeek) {
                                timelineBadgeLabel(item.isTodo, item.isSystem, item.todoCompleted)?.let { badge ->
                                    TimelineBadgeText(
                                        label = badge,
                                        accent = accent,
                                        fontWeight = FontWeight.Normal,
                                        modifier = Modifier.padding(end = 5.dp),
                                    )
                                }
                            }
                        }
                    }
                    if (list.size > 3) {
                        Text(
                            "+${list.size - 3}",
                            fontSize = 9.sp,
                            color = palette.textMuted,
                            modifier = Modifier.padding(start = 2.dp),
                        )
                    }
                }
                if (idx < days.lastIndex) {
                    Box(Modifier.width(timelineDividerWidth).fillMaxHeight().background(palette.divider))
                }
            }
        }
    }
}

@Composable
private fun TimelineEventBlock(
    block: TimelineBlock,
    compactWeek: Boolean,
    dark: Boolean,
    warmColor: Color,
    palette: TimelinePalette,
    heightDp: Dp,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val item = block.item
    val (accent, bg, textColor) = timelineItemColors(
        item, dark, palette, warmColor, vividWeek = compactWeek,
    )
    val timeLabel = formatTimelineBlockRange(block)
    val shortBlock = heightDp < 34.dp
    val prioBang = if (item.isTodo) item.todoPriority().bang else ""
    val displayTitle = timelineCompactDisplayTitle(item.title, item.isTodo, prioBang, compactWeek)
    val doneDecoration = if (item.isTodo && item.todoCompleted) TextDecoration.LineThrough else TextDecoration.None
    Row(
        modifier = modifier
            .alpha(if (item.isTodo && item.todoCompleted) 0.50f else 1f)
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .then(
                if (item.isTodo) {
                    Modifier.border(
                        0.5.dp,
                        accent.copy(alpha = if (dark) 0.38f else 0.28f),
                        RoundedCornerShape(6.dp),
                    )
                } else Modifier,
            )
            .clickable(onClick = onClick)
            .semantics {
                contentDescription = listOfNotNull(
                    if (item.isTodo) (if (item.todoCompleted) "已完成待办" else "待办") else null,
                    if (item.isTodo && prioBang.isNotEmpty()) "${item.todoPriority().label}优先级" else null,
                    item.title,
                    timeLabel,
                    item.location.ifBlank { null },
                    item.sourceLabel,
                ).joinToString("，")
            },
    ) {
        Box(
            Modifier
                .padding(start = 1.5.dp, top = 2.5.dp, bottom = 2.5.dp)
                .width(if (compactWeek) 2.5.dp else 3.dp)
                .fillMaxHeight()
                .clip(RoundedCornerShape(999.dp))
                .background(accent),
        )
        if (compactWeek) {
            // 周视图紧凑多行课表风格：去除符号前缀，优先完整展示多行标题与地点
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(start = 3.dp, end = 2.dp, top = 2.dp, bottom = 2.dp),
                verticalArrangement = Arrangement.spacedBy(1.dp),
            ) {
                Text(
                    text = displayTitle,
                    fontSize = 10.sp,
                    lineHeight = 11.5.sp,
                    letterSpacing = (-0.2).sp,
                    fontWeight = FontWeight.SemiBold,
                    color = textColor,
                    textDecoration = doneDecoration,
                    style = LocalTextStyle.current.copy(platformStyle = PlatformTextStyle(includeFontPadding = false)),
                    maxLines = when {
                        heightDp < 26.dp -> 1
                        heightDp < 38.dp -> 2
                        heightDp < 56.dp -> 3
                        heightDp < 82.dp -> 4
                        else -> 5
                    },
                    overflow = TextOverflow.Ellipsis,
                )
                if (item.location.isNotBlank() && heightDp >= 50.dp) {
                    Text(
                        text = item.location,
                        fontSize = 8.5.sp,
                        lineHeight = 10.5.sp,
                        color = textColor.copy(alpha = 0.82f),
                        style = LocalTextStyle.current.copy(platformStyle = PlatformTextStyle(includeFontPadding = false)),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else if (heightDp >= 60.dp) {
                    Text(
                        text = formatClockMinutes(block.startMinute),
                        fontSize = 8.5.sp,
                        lineHeight = 10.5.sp,
                        color = textColor.copy(alpha = 0.78f),
                        style = LocalTextStyle.current.copy(
                            fontFeatureSettings = HcTabularNums,
                            platformStyle = PlatformTextStyle(includeFontPadding = false),
                        ),
                        maxLines = 1,
                    )
                }
            }
        } else if (shortBlock) {
            Row(
                modifier = Modifier.fillMaxSize().padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                if (item.isTodo) {
                    if (item.todoCompleted) {
                        Box(
                            Modifier.size(9.dp).clip(CircleShape).background(accent.copy(alpha = 0.78f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(AppIcons.Check, null, Modifier.size(6.5.dp), tint = Color.White)
                        }
                    } else {
                        Box(Modifier.size(9.dp).border(1.3.dp, accent, CircleShape))
                    }
                }
                Text(
                    displayTitle,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = textColor,
                    textDecoration = doneDecoration,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Text(
                    timeLabel,
                    fontSize = 10.sp,
                    color = textColor.copy(alpha = 0.84f),
                    maxLines = 1,
                )
            }
        } else {
            Column(
                modifier = Modifier.fillMaxSize().padding(horizontal = 7.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    if (item.isTodo) {
                        if (item.todoCompleted) {
                            Box(
                                Modifier.size(10.dp).clip(CircleShape).background(accent.copy(alpha = 0.78f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(AppIcons.Check, null, Modifier.size(7.dp), tint = Color.White)
                            }
                        } else {
                            Box(Modifier.size(10.dp).border(1.4.dp, accent, CircleShape))
                        }
                    }
                    Text(
                        displayTitle,
                        fontSize = 13.sp,
                        lineHeight = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = textColor,
                        textDecoration = doneDecoration,
                        maxLines = if (heightDp >= 78.dp) 2 else 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    timelineBadgeLabel(item.isTodo, item.isSystem, item.todoCompleted)?.let { badge ->
                        TimelineBadgeText(
                            label = badge,
                            accent = accent,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                Text(
                    timeLabel,
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                    color = textColor.copy(alpha = 0.85f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (item.location.isNotBlank() && heightDp >= 54.dp) {
                    Text(
                        item.location,
                        fontSize = 10.sp,
                        lineHeight = 13.sp,
                        color = textColor.copy(alpha = 0.78f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (item.note.isNotBlank() && heightDp >= 82.dp) {
                    Text(
                        item.note.replace('\n', ' '),
                        fontSize = 10.sp,
                        lineHeight = 13.sp,
                        color = textColor.copy(alpha = 0.70f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun TimelineNowIndicator(
    label: String,
    compactWeek: Boolean,
    palette: TimelinePalette,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier.height(18.dp), contentAlignment = Alignment.CenterStart) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(1.2.dp)
                .background(palette.nowRed),
        )
        Box(
            Modifier
                .size(if (compactWeek) 6.dp else 8.dp)
                .drawBehind {
                    drawCircle(
                        color = palette.nowRed.copy(alpha = 0.22f),
                        radius = size.minDimension * 0.85f,
                    )
                }
                .clip(CircleShape)
                .background(palette.nowRed),
        )
        if (!compactWeek) {
            Text(
                text = label,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                color = palette.nowRed,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(end = 4.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(palette.panel.copy(alpha = 0.92f))
                    .padding(horizontal = 4.dp),
            )
        }
    }
}
