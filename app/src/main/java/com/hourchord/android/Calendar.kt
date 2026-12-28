package com.hourchord.android

import android.app.DatePickerDialog
import android.os.SystemClock
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale

private val monthFormat = DateTimeFormatter.ofPattern("yyyy年M月", Locale.SIMPLIFIED_CHINESE)
private val compactDate = DateTimeFormatter.ofPattern("M月d日", Locale.SIMPLIFIED_CHINESE)

enum class CalendarViewMode(val label: String) {
    MONTH("月"),
    CROSS("跨月"),
    AGENDA("日程"),
    WEEK("周"),
}

fun calendarDates(selected: LocalDate, week: Boolean): List<LocalDate> {
    val month = YearMonth.from(selected)
    val first = if (week) selected else month.atDay(1)
    val last = if (week) selected else month.atEndOfMonth()
    val monday = first.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    val sunday = last.with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY))
    return generateSequence(monday) { it.plusDays(1).takeUnless { candidate -> candidate.isAfter(sunday) } }.toList()
}

@Composable
internal fun CalendarPanel(
    selected: LocalDate,
    browseDate: LocalDate,
    today: LocalDate,
    mode: CalendarViewMode,
    events: List<Entry>,
    anniversaries: List<Anniversary>,
    setDate: (LocalDate) -> Unit,
    browseTo: (LocalDate) -> Unit,
    setMode: (CalendarViewMode) -> Unit,
    onEditEvent: (Entry) -> Unit,
    onMoveEvent: (Entry, LocalDate) -> Unit,
    extraEventDays: Set<LocalDate> = emptySet(),
    systemOccurrences: List<SourcedCalendarOccurrence> = emptyList(),
    onOpenSystemEvent: (SourcedCalendarOccurrence) -> Unit = {},
    zone: ZoneId = ZoneId.systemDefault(),
    onOpenTimelineDay: ((LocalDate) -> Unit)? = null,
    todos: List<Entry> = emptyList(),
    extraTodoDays: Set<LocalDate> = emptySet(),
    onOpenTodo: (Entry) -> Unit = {},
    onToggleTodo: (Entry) -> Unit = {},
    pendingTodoToggle: Map<String, Boolean> = emptyMap(),
    weatherByDay: Map<String, CalendarDayWeather> = emptyMap(),
) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val dark = LocalDark.current
    val hc = hcColors
    val unifiedSummaryByDay = remember(events, todos, today) {
        summarizeUnifiedScheduleDays(events, todos, today)
    }
    val eventByDay = remember(events) {
        events.groupBy { it.day }.mapValues { (_, list) -> list.sortedBy(::eventSortMinuteKey) }
    }
    val todoByDay = remember(todos) {
        todos.filter { it.kind == Kind.TODO && it.todoDay() != null }
            .groupBy { it.day }
            .mapValues { (_, list) ->
                list.sortedWith(
                    compareBy<Entry> { it.flag }
                        .thenByDescending { it.todoDetails().priority.ordinal }
                        .thenBy { it.todoDetails().cleanDueTime.ifEmpty { "24:00" } },
                )
            }
    }
    val upcomingAnns = remember(anniversaries, today) { upcomingAnniversaries(anniversaries, today) }
    val taps = remember(mode, browseDate) { CalendarDateTapTracker() }
    val configuration = LocalViewConfiguration.current
    val onTouchDate: (LocalDate) -> Unit = { day ->
        val opensTimeline = onOpenTimelineDay != null && taps.isSecondTap(
            day, SystemClock.uptimeMillis(), configuration.doubleTapMinTimeMillis, configuration.doubleTapTimeoutMillis,
        )
        if (opensTimeline) onOpenTimelineDay?.invoke(day) else setDate(day)
    }


    val openJumpPicker = {
        DatePickerDialog(
            context,
            { _, year, month, day -> browseTo(LocalDate.of(year, month + 1, day)) },
            selected.year,
            selected.monthValue - 1,
            selected.dayOfMonth,
        ).show()
    }

    Panel {
        // 顶栏：月份标题（点按跳转日期）+ 回到今天 + 跳转图标
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clip(MaterialTheme.shapes.small)
                    .actionFeedback(action = openJumpPicker)
                    .padding(vertical = 4.dp, horizontal = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(browseDate.format(monthFormat), fontSize = 18.sp, fontWeight = FontWeight.Bold, color = hc.label)
                Icon(AppIcons.ArrowDropDown, "跳转到日期", Modifier.size(18.dp), tint = hc.secondaryLabel)
            }
            LinkButton(onClick = { browseTo(today) }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                Text("今天", fontSize = 13.sp)
            }
            ActionIcon(onClick = openJumpPicker) {
                Icon(AppIcons.Search, "跳转到指定日期")
            }
        }

        // 四模式分段切换（月 / 跨月 / 日程 / 周）
        HcSegmentedControl(
            labels = CalendarViewMode.entries.map { it.label },
            selected = mode.label,
            onSelect = { label ->
                setMode(CalendarViewMode.entries.first { it.label == label })
            },
        )

        // 临近纪念日提醒横幅（对齐 Windows 版 ann-banner）
        if (upcomingAnns.isNotEmpty()) {
            val first = upcomingAnns.first()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(ContinuousRoundedShape(12.dp))
                    .background(hc.accentSoft)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(AppIcons.StarOutline, null, Modifier.size(16.dp), tint = hc.accent)
                val dayDesc = if (first.daysLeft == 0) "就是今天！" else "还有 ${first.daysLeft} 天"
                val extra = if (upcomingAnns.size > 1) "，另有 ${upcomingAnns.size - 1} 个临近" else ""
                Text(
                    "「${first.anniversary.name}」$dayDesc（每年 ${first.anniversary.monthDay}）$extra",
                    fontSize = 12.sp,
                    color = hc.accent,
                    fontWeight = FontWeight.Medium,
                    lineHeight = 17.sp,
                )
            }
        }

        when (mode) {
            CalendarViewMode.MONTH -> {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    ActionIcon(onClick = { browseTo(browseDate.minusMonths(1)) }) {
                        Icon(AppIcons.ChevronLeft, "上一月")
                    }
                    Spacer(Modifier.weight(1f))
                    Muted(browseDate.format(monthFormat), small = true)
                    Spacer(Modifier.weight(1f))
                    ActionIcon(onClick = { browseTo(browseDate.plusMonths(1)) }) {
                        Icon(AppIcons.ChevronRight, "下一月")
                    }
                }
                WeekdayHeaderRow()
                MonthGridCells(
                    month = YearMonth.from(browseDate),
                    selected = selected,
                    today = today,
                    unifiedSummaryByDay = unifiedSummaryByDay,
                    extraAnyDays = extraEventDays + extraTodoDays,
                    anniversaries = anniversaries,
                    weatherByDay = weatherByDay,
                    onPick = setDate,
                    onTouchDate = onTouchDate,
                    onOpenTimelineDay = onOpenTimelineDay,
                )
            }

            CalendarViewMode.CROSS -> {
                val baseMonth = YearMonth.from(browseDate)
                val months = remember(baseMonth) { (-3..3).map { baseMonth.plusMonths(it.toLong()) } }
                Muted("上下滑动连续浏览前后 7 个月", small = true)
                val crossList = key(baseMonth) { rememberLazyListState(initialFirstVisibleItemIndex = 3) }
                LazyColumn(
                    state = crossList,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(390.dp)
                        .clip(ContinuousRoundedShape(14.dp))
                        .background(hc.fillSecondary),
                    contentPadding = PaddingValues(10.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    items(months, key = { it.toString() }) { ym ->
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                "${ym.year} 年 ${ym.monthValue} 月",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (ym == YearMonth.from(selected)) hc.accent else hc.label,
                                modifier = Modifier.padding(horizontal = 4.dp),
                            )
                            WeekdayHeaderRow()
                            MonthGridCells(
                                month = ym,
                                selected = selected,
                                today = today,
                                unifiedSummaryByDay = unifiedSummaryByDay,
                                extraAnyDays = extraEventDays + extraTodoDays,
                                anniversaries = anniversaries,
                                onPick = setDate,
                                onTouchDate = onTouchDate,
                                onOpenTimelineDay = onOpenTimelineDay,
                            )
                        }
                    }
                }
            }

            CalendarViewMode.AGENDA -> {
                Agenda60DaysPanel(
                    startAnchor = maxOf(browseDate, today),
                    selected = selected,
                    today = today,
                    events = events,
                    todos = todos,
                    systemOccurrences = systemOccurrences,
                    anniversaries = anniversaries,
                    zone = zone,
                    pendingTodoToggle = pendingTodoToggle,
                    onPickDay = setDate,
                    onTouchDate = onTouchDate,
                    onOpenTimelineDay = onOpenTimelineDay,
                    onEditEvent = onEditEvent,
                    onOpenTodo = onOpenTodo,
                    onToggleTodo = onToggleTodo,
                    onOpenSystemEvent = onOpenSystemEvent,
                )
            }

            CalendarViewMode.WEEK -> {
                val weekDays = remember(browseDate) { weekDatesMondayFirst(browseDate) }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    ActionIcon(onClick = { browseTo(browseDate.minusWeeks(1)) }) {
                        Icon(AppIcons.ChevronLeft, "上一周")
                    }
                    Spacer(Modifier.weight(1f))
                    Muted(
                        "${weekDays.first().format(compactDate)} – ${weekDays.last().format(compactDate)}",
                        small = true,
                    )
                    Spacer(Modifier.weight(1f))
                    ActionIcon(onClick = { browseTo(browseDate.plusWeeks(1)) }) {
                        Icon(AppIcons.ChevronRight, "下一周")
                    }
                }
                WeekBoardColumns(
                    weekDays = weekDays,
                    selected = selected,
                    today = today,
                    eventByDay = eventByDay,
                    todoByDay = todoByDay,
                    systemOccurrences = systemOccurrences,
                    anniversaries = anniversaries,
                    zone = zone,
                    pendingTodoToggle = pendingTodoToggle,
                    onSelectDay = setDate,
                    onTouchDate = onTouchDate,
                    onOpenTimelineDay = onOpenTimelineDay,
                    onEditEvent = onEditEvent,
                    onMoveEvent = onMoveEvent,
                    onOpenTodo = onOpenTodo,
                    onOpenSystemEvent = onOpenSystemEvent,
                )
            }
        }
    }
}

@Composable
private fun WeekdayHeaderRow() {
    Row(Modifier.fillMaxWidth()) {
        listOf("一", "二", "三", "四", "五", "六", "日").forEach { label ->
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                Muted(label, small = true)
            }
        }
    }
}

internal class CalendarDateTapTracker {
    private var previousDay: LocalDate? = null
    private var previousTime = 0L

    fun isSecondTap(day: LocalDate, now: Long, minInterval: Long, timeout: Long): Boolean {
        val doubleTap = day == previousDay && now - previousTime in minInterval..timeout
        previousDay = if (doubleTap) null else day
        previousTime = now
        return doubleTap
    }
}

@Composable
private fun Modifier.calendarDateFeedback(
    isSelected: Boolean? = null,
    onSelect: () -> Unit,
    onTouch: () -> Unit,
    onOpenTimeline: (() -> Unit)?,
): Modifier = semantics {
    if (isSelected != null) selected = isSelected
    onClick(label = "选择日期") {
        onSelect()
        true
    }
    if (onOpenTimeline != null) {
        customActions = listOf(CustomAccessibilityAction("打开当天的 24 小时时间表") {
            onOpenTimeline()
            true
        })
    }
}.actionFeedback(action = onTouch)

@Composable
private fun MonthGridCells(
    month: YearMonth,
    selected: LocalDate,
    today: LocalDate,
    unifiedSummaryByDay: Map<String, UnifiedDayDotSummary>,
    extraAnyDays: Set<LocalDate>,
    anniversaries: List<Anniversary>,
    weatherByDay: Map<String, CalendarDayWeather> = emptyMap(),
    onPick: (LocalDate) -> Unit,
    onTouchDate: (LocalDate) -> Unit,
    onOpenTimelineDay: ((LocalDate) -> Unit)?,
) {
    val dark = LocalDark.current
    val hc = hcColors
    val dates = remember(month) { calendarDates(month.atDay(1), week = false) }
    val redBadge = if (dark) Color(0xFFFF8F9F) else Color(0xFFC8374E)
    val greenTerm = if (dark) Color(0xFF7AD4A6) else Color(0xFF287D56)
    val pinkAnn = hc.brand
    val workTagColor = if (dark) Color(0xFF9EB0CA) else Color(0xFF5B6B82)
    val showWeatherRow = weatherByDay.isNotEmpty()
    val cellHeight = if (showWeatherRow) 68.dp else 54.dp

    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val compactWeatherText = (maxWidth / 7) < 48.dp
        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            dates.chunked(7).forEach { line ->
                Row(Modifier.fillMaxWidth()) {
                    line.forEach { day ->
                        val inMonth = YearMonth.from(day) == month
                        val summary = unifiedSummaryByDay[day.toString()]
                        val hasSys = day in extraAnyDays
                        val openCount = (summary?.openCount ?: 0) + if (hasSys) 1 else 0
                        val doneCount = summary?.doneCount ?: 0
                        val hasAny = openCount > 0 || doneCount > 0
                        val active = selected == day
                        val isToday = day == today
                        val official = officialDayInfo(day)
                        val label = remember(day, anniversaries) { calendarDayLabel(day, anniversaries) }
                        val lunar = remember(day) { chineseLunarInfo(day) }
                        val dayWeather = weatherByDay[day.toString()]

                        val bg = when {
                            active -> hc.accentFill
                            isToday -> hc.fillSecondary.copy(alpha = 0.55f)
                            else -> Color.Transparent
                        }
                        val ink = when {
                            active -> hc.onAccentFill
                            isToday -> hc.brand
                            inMonth -> hc.label
                            else -> hc.tertiaryLabel.copy(alpha = 0.72f)
                        }
                        val subColor = when {
                            active -> hc.onAccentFill.copy(alpha = 0.90f)
                            !inMonth -> hc.tertiaryLabel.copy(alpha = 0.65f)
                            label?.kind == DayBadgeKind.OFFICIAL || label?.kind == DayBadgeKind.FESTIVAL -> redBadge
                            label?.kind == DayBadgeKind.SOLAR_TERM -> greenTerm
                            label?.kind == DayBadgeKind.ANNIVERSARY -> pinkAnn
                            lunar != null && label == null && lunar.isMonthFirst -> hc.brand
                            else -> hc.secondaryLabel
                        }

                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(cellHeight)
                                .padding(horizontal = 1.dp)
                                .clip(MaterialTheme.shapes.small)
                                .background(bg)
                                .then(
                                    if (isToday && !active) {
                                        Modifier.border(0.8.dp, hc.separator, MaterialTheme.shapes.small)
                                    } else Modifier,
                                )
                                .calendarDateFeedback(
                                    isSelected = active,
                                    onSelect = { onPick(day) },
                                    onTouch = { onTouchDate(day) },
                                    onOpenTimeline = onOpenTimelineDay?.let { open -> { open(day) } },
                                )
                                .semantics {
                                    contentDescription = buildString {
                                        append(day.format(compactDate))
                                        if (isToday) append("，今天")
                                        if (official != null) append(if (official.isOff) "，休" else "，班")
                                        if (label != null) append("，${label.text}")
                                        else if (lunar != null) append("，农历${lunar.monthDayText}")
                                        if (openCount > 0) append("，${openCount}项安排")
                                        if (summary?.hasOverdue == true) append("，含逾期")
                                        if (doneCount > 0 && openCount == 0) append("，${doneCount}项已完成")
                                        if (dayWeather != null && inMonth) append("，${dayWeather.text}${dayWeather.maxTempC}°C")
                                    }
                                },
                        ) {
                            if (official != null && inMonth) {
                                Text(
                                    text = if (official.isOff) "休" else "班",
                                    fontSize = 8.sp,
                                    lineHeight = 9.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (active) hc.onAccentFill else if (official.isOff) redBadge else workTagColor,
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(top = 2.dp, end = 3.dp),
                                )
                            }
                            Column(
                                modifier = Modifier.fillMaxSize().padding(horizontal = 1.dp, vertical = 2.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                            ) {
                                Text(
                                    text = day.dayOfMonth.toString(),
                                    fontSize = 14.sp,
                                    lineHeight = 16.sp,
                                    color = ink,
                                    fontWeight = if (active || isToday) FontWeight.Bold else FontWeight.Medium,
                                )
                                val subText = label?.text ?: lunar?.gridLabel
                                val showMonthUnderline = label == null && lunar?.isMonthFirst == true && inMonth
                                if (!subText.isNullOrEmpty()) {
                                    Column(
                                        modifier = Modifier.height(12.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.Center,
                                    ) {
                                        Text(
                                            text = subText,
                                            fontSize = 8.5.sp,
                                            lineHeight = 10.sp,
                                            fontWeight = if (showMonthUnderline) FontWeight.SemiBold else FontWeight.Normal,
                                            color = subColor,
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Clip,
                                            textAlign = TextAlign.Center,
                                        )
                                        if (showMonthUnderline) {
                                            Spacer(Modifier.height(0.8.dp))
                                            Box(
                                                Modifier
                                                    .width(16.dp)
                                                    .height(1.2.dp)
                                                    .background(if (active) hc.onAccentFill else hc.brand),
                                            )
                                        }
                                    }
                                } else {
                                    Spacer(Modifier.height(12.dp))
                                }
                                if (hasAny) {
                                    val dotTint = when {
                                        active -> hc.onAccentFill
                                        openCount == 0 -> hc.tertiaryLabel.copy(alpha = 0.55f)
                                        summary?.hasOverdue == true -> hc.error
                                        summary?.maxOpenPriority != null && summary.maxOpenPriority != TodoPriority.NORMAL ->
                                            todoPriorityColor(summary.maxOpenPriority, dark)
                                        else -> hc.brand
                                    }
                                    Box(
                                        modifier = Modifier.height(7.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Box(Modifier.size(4.5.dp).clip(CircleShape).background(dotTint))
                                    }
                                } else {
                                    Spacer(Modifier.height(7.dp))
                                }
                                if (showWeatherRow) {
                                    if (dayWeather != null && inMonth) {
                                        Row(
                                            modifier = Modifier.height(13.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                                        ) {
                                            Icon(
                                                imageVector = dayWeather.kind.icon(),
                                                contentDescription = null,
                                                modifier = Modifier.size(10.dp),
                                                tint = if (active) hc.onAccentFill else dayWeather.kind.tint(dark),
                                            )
                                            Text(
                                                text = if (compactWeatherText) "${dayWeather.maxTempC}°" else "${dayWeather.maxTempC}°C",
                                                fontSize = 8.5.sp,
                                                lineHeight = 10.sp,
                                                color = if (active) hc.onAccentFill.copy(alpha = 0.92f) else hc.secondaryLabel,
                                                maxLines = 1,
                                                softWrap = false,
                                                overflow = TextOverflow.Clip,
                                                style = LocalTextStyle.current.copy(fontFeatureSettings = HcTabularNums),
                                            )
                                        }
                                    } else {
                                        Spacer(Modifier.height(13.dp))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private sealed interface Agenda60Row {
    fun sortMinuteKey(zone: ZoneId): Int

    data class LocalEvent(val entry: Entry) : Agenda60Row {
        override fun sortMinuteKey(zone: ZoneId): Int = eventSortMinuteKey(entry)
    }

    data class LocalTodo(val entry: Entry) : Agenda60Row {
        override fun sortMinuteKey(zone: ZoneId): Int {
            val d = entry.todoDetails()
            val base = if (d.cleanDueTime.isEmpty()) -2 else parseClockMinutes(d.cleanDueTime) ?: -1
            return if (entry.flag) base + 2000 else base
        }
    }

    data class SystemEvent(val occ: SourcedCalendarOccurrence) : Agenda60Row {
        override fun sortMinuteKey(zone: ZoneId): Int {
            if (occ.event.allDay) return -2
            val lt = Instant.ofEpochMilli(occ.event.beginMillis).atZone(zone).toLocalTime()
            return lt.hour * 60 + lt.minute
        }
    }
}

@Composable
private fun Agenda60DaysPanel(
    startAnchor: LocalDate,
    selected: LocalDate,
    today: LocalDate,
    events: List<Entry>,
    todos: List<Entry> = emptyList(),
    systemOccurrences: List<SourcedCalendarOccurrence>,
    anniversaries: List<Anniversary>,
    zone: ZoneId,
    pendingTodoToggle: Map<String, Boolean> = emptyMap(),
    onPickDay: (LocalDate) -> Unit,
    onTouchDate: (LocalDate) -> Unit,
    onOpenTimelineDay: ((LocalDate) -> Unit)?,
    onEditEvent: (Entry) -> Unit,
    onOpenTodo: (Entry) -> Unit = {},
    onToggleTodo: (Entry) -> Unit = {},
    onOpenSystemEvent: (SourcedCalendarOccurrence) -> Unit,
) {
    val hc = hcColors
    val dark = LocalDark.current
    val endDate = startAnchor.plusDays(60)
    val grouped = remember(startAnchor, events, todos, systemOccurrences, zone) {
        val map = sortedMapOf<LocalDate, MutableList<Agenda60Row>>()
        events.forEach { e ->
            val d = runCatching { LocalDate.parse(e.day) }.getOrNull() ?: return@forEach
            if (!d.isBefore(startAnchor) && !d.isAfter(endDate)) {
                map.getOrPut(d) { mutableListOf() }.add(Agenda60Row.LocalEvent(e))
            }
        }
        todos.forEach { t ->
            if (t.kind != Kind.TODO) return@forEach
            val d = t.todoDay() ?: return@forEach
            if (!d.isBefore(startAnchor) && !d.isAfter(endDate)) {
                map.getOrPut(d) { mutableListOf() }.add(Agenda60Row.LocalTodo(t))
            }
        }
        systemOccurrences.forEach { occ ->
            val d = occ.event.startDay(zone)
            if (!d.isBefore(startAnchor) && !d.isAfter(endDate)) {
                map.getOrPut(d) { mutableListOf() }.add(Agenda60Row.SystemEvent(occ))
            }
        }
        map.entries.map { (day, rows) ->
            val sorted = rows.sortedBy { it.sortMinuteKey(zone) }
            day to sorted
        }
    }

    if (grouped.isEmpty()) {
        Muted("从 ${startAnchor.format(compactDate)} 起 60 天内没有日程或待办。")
        return
    }

    val eventTotal = remember(grouped) { grouped.sumOf { (_, rows) -> rows.count { it !is Agenda60Row.LocalTodo } } }
    val todoTotal = remember(grouped) { grouped.sumOf { (_, rows) -> rows.count { it is Agenda60Row.LocalTodo } } }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        val total = eventTotal + todoTotal
        Muted("${startAnchor.format(compactDate)} 起未来 60 天共 $total 项", small = true)
        grouped.forEach { (day, rows) ->
            val badge = remember(day, anniversaries) { calendarDayLabel(day, anniversaries) }
            val isToday = day == today
            val active = day == selected
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(ContinuousRoundedShape(14.dp))
                    .background(hc.fillSecondary)
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(ContinuousRoundedShape(8.dp))
                        .background(if (active) hc.accentSoft else Color.Transparent)
                        .calendarDateFeedback(
                            isSelected = active,
                            onSelect = { onPickDay(day) },
                            onTouch = { onTouchDate(day) },
                            onOpenTimeline = onOpenTimelineDay?.let { open -> { open(day) } },
                        )
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = if (isToday) "今天 · ${day.format(compactDate)}" else "${day.format(compactDate)} ${chineseWeekdayShort(day.dayOfWeek)}",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (active || isToday) hc.accent else hc.label,
                    )
                    if (badge != null) {
                        Text(badge.text, fontSize = 11.sp, color = hc.accent)
                    }
                    Spacer(Modifier.weight(1f))
                    Muted("${rows.size} 项", small = true)
                }
                rows.forEach { row ->
                    when (row) {
                        is Agenda60Row.LocalEvent -> {
                            val local = row.entry
                            val sub = listOfNotNull(
                                local.formatEventTimeSummary(),
                                local.eventLocation().ifBlank { null },
                            ).joinToString(" · ")
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(ContinuousRoundedShape(10.dp))
                                    .background(hc.surfaceElevated)
                                    .clickable { onEditEvent(local) }
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(AppIcons.Schedule, null, Modifier.size(15.dp), tint = hc.accent)
                                Column(Modifier.weight(1f)) {
                                    Text(local.title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = hc.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Muted(sub, small = true)
                                }
                                Icon(AppIcons.KeyboardArrowRight, null, Modifier.size(16.dp), tint = hc.tertiaryLabel)
                            }
                        }
                        is Agenda60Row.LocalTodo -> {
                            val todo = row.entry
                            val d = todo.todoDetails()
                            val pending = pendingTodoToggle[todo.id]
                            val completed = pending ?: todo.flag
                            val ringColor = todoRingColor(d.priority, dark, hc.warm)
                            val prefix = if (d.priority.bang.isNotEmpty()) "${d.priority.bang} " else ""
                            val sub = listOfNotNull(
                                when {
                                    d.hasTimeRange && d.isCrossMidnight() -> "${d.cleanDueTime}–次日 ${d.cleanEndTime}"
                                    d.hasTimeRange -> "${d.cleanDueTime}–${d.cleanEndTime}"
                                    d.cleanDueTime.isNotEmpty() -> d.cleanDueTime
                                    else -> "全天待办"
                                },
                                d.cleanLocation.ifBlank { null },
                            ).joinToString(" · ")
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(ContinuousRoundedShape(10.dp))
                                    .background(hc.surfaceElevated)
                                    .clickable { onOpenTodo(todo) }
                                    .padding(start = 2.dp, end = 10.dp, top = 4.dp, bottom = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                TodoCheckCircle(
                                    checked = completed,
                                    ringColor = ringColor,
                                    enabled = pending == null,
                                    size = 17.dp,
                                    contentDesc = if (completed) "重新打开 ${todo.title}" else "完成 ${todo.title}",
                                    onToggle = { onToggleTodo(todo) },
                                )
                                Column(Modifier.weight(1f).alpha(if (completed) 0.48f else 1f)) {
                                    Text(
                                        text = "$prefix${todo.title}",
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = hc.label,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Muted(sub, small = true)
                                }
                                Icon(AppIcons.KeyboardArrowRight, null, Modifier.size(16.dp), tint = hc.tertiaryLabel)
                            }
                        }
                        is Agenda60Row.SystemEvent -> {
                            val sys = row.occ
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(ContinuousRoundedShape(10.dp))
                                    .background(hc.surfaceElevated)
                                    .clickable { onOpenSystemEvent(sys) }
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(AppIcons.CalendarToday, null, Modifier.size(15.dp), tint = hc.secondaryLabel)
                                Column(Modifier.weight(1f)) {
                                    Text(sys.event.title.ifBlank { "未命名日程" }, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = hc.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Muted("${sys.source.label} · ${sys.event.formatShortTimeRange(zone)}", small = true)
                                }
                                Icon(AppIcons.KeyboardArrowRight, null, Modifier.size(16.dp), tint = hc.tertiaryLabel)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WeekBoardColumns(
    weekDays: List<LocalDate>,
    selected: LocalDate,
    today: LocalDate,
    eventByDay: Map<String, List<Entry>>,
    todoByDay: Map<String, List<Entry>> = emptyMap(),
    systemOccurrences: List<SourcedCalendarOccurrence>,
    anniversaries: List<Anniversary>,
    zone: ZoneId,
    pendingTodoToggle: Map<String, Boolean> = emptyMap(),
    onSelectDay: (LocalDate) -> Unit,
    onTouchDate: (LocalDate) -> Unit,
    onOpenTimelineDay: ((LocalDate) -> Unit)?,
    onEditEvent: (Entry) -> Unit,
    onMoveEvent: (Entry, LocalDate) -> Unit,
    onOpenTodo: (Entry) -> Unit = {},
    onOpenSystemEvent: (SourcedCalendarOccurrence) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val dark = LocalDark.current
    val hc = hcColors
    val scroll = rememberScrollState()
    var movingEvent by remember { mutableStateOf<Entry?>(null) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(scroll),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        weekDays.forEach { day ->
            val isToday = day == today
            val isSelected = day == selected
            val localList = eventByDay[day.toString()].orEmpty()
            val dayTodos = todoByDay[day.toString()].orEmpty()
            val sysList = remember(systemOccurrences, day, zone) {
                systemOccurrences.filter { it.event.coversDay(day, zone) }
            }
            val badge = calendarDayLabel(day, anniversaries)
            Column(
                modifier = Modifier
                    .width(126.dp)
                    .heightIn(min = 176.dp)
                    .clip(ContinuousRoundedShape(14.dp))
                    .background(
                        when {
                            isSelected -> hc.accentSoft.copy(alpha = 0.60f)
                            isToday -> hc.fill
                            else -> hc.fillSecondary
                        },
                    )
                    .border(
                        width = if (isSelected) 1.2.dp else 0.5.dp,
                        color = if (isSelected) hc.accent else hc.separator,
                        shape = ContinuousRoundedShape(14.dp),
                    )
                    .calendarDateFeedback(
                        isSelected = isSelected,
                        onSelect = { onSelectDay(day) },
                        onTouch = { onTouchDate(day) },
                        onOpenTimeline = onOpenTimelineDay?.let { open -> { open(day) } },
                    )
                    .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        chineseWeekdayShort(day.dayOfWeek),
                        fontSize = 11.sp,
                        color = if (isToday || isSelected) hc.accent else hc.secondaryLabel,
                    )
                    Text(
                        "${day.monthValue}/${day.dayOfMonth}",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (isToday || isSelected) hc.accent else hc.label,
                    )
                }
                if (badge != null) {
                    Text(badge.text, fontSize = 10.sp, color = hc.accent, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                HcInsetDivider()
                if (localList.isEmpty() && dayTodos.isEmpty() && sysList.isEmpty()) {
                    Box(Modifier.fillMaxWidth().padding(vertical = 18.dp), contentAlignment = Alignment.Center) {
                        Muted("—", small = true)
                    }
                } else {
                    localList.forEach { ev ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(ContinuousRoundedShape(8.dp))
                                .background(hc.surfaceElevated)
                                .border(0.5.dp, hc.separator, ContinuousRoundedShape(8.dp))
                                .actionFeedback(
                                    label = "查看日程详情",
                                    longLabel = "移动日期",
                                    longClick = { movingEvent = ev },
                                ) { onEditEvent(ev) }
                                .padding(horizontal = 7.dp, vertical = 5.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                ev.formatEventTimeSummary(),
                                fontSize = 10.sp,
                                color = hc.accent,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                ev.title,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = hc.label,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    dayTodos.forEach { todo ->
                        val d = todo.todoDetails()
                        val completed = pendingTodoToggle[todo.id] ?: todo.flag
                        val barColor = if (d.priority == TodoPriority.NORMAL) hc.warm else todoPriorityColor(d.priority, dark)
                        val prefix = if (d.priority.bang.isNotEmpty()) "${d.priority.bang} " else ""
                        val timeText = if (d.cleanDueTime.isNotEmpty()) d.cleanDueTime else "全天"
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(ContinuousRoundedShape(8.dp))
                                .background(hc.surfaceElevated)
                                .drawBehind {
                                    drawRect(barColor, topLeft = Offset.Zero, size = Size(2.5.dp.toPx(), size.height))
                                }
                                .border(0.5.dp, hc.separator, ContinuousRoundedShape(8.dp))
                                .actionFeedback(label = "查看待办详情") { onOpenTodo(todo) }
                                .alpha(if (completed) 0.50f else 1f)
                                .padding(start = 8.dp, end = 6.dp, top = 5.dp, bottom = 5.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                if (completed) {
                                    Box(
                                        Modifier.size(9.dp).clip(CircleShape).background(barColor.copy(alpha = 0.72f)),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(AppIcons.Check, null, Modifier.size(6.5.dp), tint = Color.White)
                                    }
                                } else {
                                    Box(Modifier.size(9.dp).border(1.3.dp, barColor, CircleShape))
                                }
                                Text(
                                    text = timeText,
                                    fontSize = 10.sp,
                                    color = barColor,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Text(
                                text = "$prefix${todo.title}",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = hc.label,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    sysList.forEach { occ ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(ContinuousRoundedShape(8.dp))
                                .background(hc.fillSecondary)
                                .border(0.5.dp, hc.separator, ContinuousRoundedShape(8.dp))
                                .clickable { onOpenSystemEvent(occ) }
                                .padding(horizontal = 7.dp, vertical = 5.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                "${occ.event.formatShortTimeRange(zone)} · 系统",
                                fontSize = 10.sp,
                                color = hc.secondaryLabel,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                occ.event.title.ifBlank { "未命名日程" },
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = hc.label,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }

    movingEvent?.let { target ->
        AlertDialog(
            onDismissRequest = { movingEvent = null },
            title = { Text("移动「${target.title}」到本周哪一天？") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    weekDays.forEach { candidate ->
                        val isCurrent = target.day == candidate.toString()
                        OutlineButton(
                            onClick = {
                                if (!isCurrent) onMoveEvent(target, candidate)
                                movingEvent = null
                            },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !isCurrent,
                        ) {
                            Text("${candidate.format(compactDate)} ${chineseWeekdayShort(candidate.dayOfWeek)}" + if (isCurrent) "（当前）" else "")
                        }
                    }
                }
            },
            confirmButton = {
                LinkButton(onClick = { movingEvent = null }) { Text("关闭") }
            },
        )
    }
}

/**
 * 纪念日管理卡片（对齐 Windows 版 ScheduleView 底部纪念日区）：
 * 每年重复、支持设置提前 N 天提醒与一键增删。
 */
@Composable
fun AnniversaryManagerPanel(
    anniversaries: List<Anniversary>,
    today: LocalDate,
    onAdd: (name: String, monthDay: String, remindDays: Int) -> Unit,
    onDelete: (id: String) -> Unit,
) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val dark = LocalDark.current
    var showAddDialog by rememberSaveable { mutableStateOf(false) }

    Panel {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(AppIcons.StarOutline, null, Modifier.size(18.dp), tint = colors.primary)
            Column(Modifier.weight(1f)) {
                Text("纪念日", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                Muted("每年重复 · 可提前 N 天提醒", small = true)
            }
            TonalButton(onClick = { showAddDialog = true }) {
                Icon(AppIcons.Add, null, Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("添加", fontSize = 13.sp)
            }
        }
        if (anniversaries.isEmpty()) {
            Muted("还没有纪念日，添加一个吧（生日 / 周年 / 缴费日…）。", small = true)
        } else {
            val sorted = remember(anniversaries, today) {
                anniversaries.sortedBy { daysToAnniversary(it, today) }
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                sorted.forEach { ann ->
                    val days = daysToAnniversary(ann, today)
                    val soon = days <= ann.remindDays
                    val tagBg = if (soon) {
                        if (dark) Color(0xFF4C2232) else Color(0xFFFDE6EB)
                    } else {
                        colors.surfaceVariant
                    }
                    val tagInk = if (soon) colors.error else colors.onSurfaceVariant
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(colors.surfaceVariant.copy(alpha = 0.36f))
                            .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(ann.name, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    "每年 ${ann.monthDay}",
                                    fontSize = 11.sp,
                                    color = tagInk,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(tagBg)
                                        .padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                                Muted(
                                    (if (days == 0) "就是今天" else if (soon) "还有 $days 天" else "距下次 $days 天") +
                                        " · 提前 ${ann.remindDays} 天提醒",
                                    small = true,
                                )
                            }
                        }
                        ActionIcon(onClick = { onDelete(ann.id) }) {
                            Icon(AppIcons.DeleteOutline, "删除纪念日", tint = colors.error)
                        }
                    }
                }
            }
        }
    }

    if (showAddDialog) {
        var name by rememberSaveable { mutableStateOf("") }
        var pickedMonth by rememberSaveable { mutableIntStateOf(today.monthValue) }
        var pickedDay by rememberSaveable { mutableIntStateOf(today.dayOfMonth) }
        var remindText by rememberSaveable { mutableStateOf("3") }
        val formattedMd = String.format(Locale.ROOT, "%02d-%02d", pickedMonth, pickedDay)
        val remindDays = remindText.trim().toIntOrNull()?.coerceIn(0, 60) ?: 0

        AlertDialog(
            onDismissRequest = { showAddDialog = false },
            title = { Text("添加纪念日") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it.take(40) },
                        label = { Text("名称（如 生日、结婚纪念日）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlineButton(
                        onClick = {
                            DatePickerDialog(
                                context,
                                { _, _, month, day ->
                                    pickedMonth = month + 1
                                    pickedDay = day
                                },
                                today.year,
                                pickedMonth - 1,
                                pickedDay,
                            ).show()
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(AppIcons.CalendarToday, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("每年 $formattedMd（点此选日期）")
                    }
                    OutlinedTextField(
                        value = remindText,
                        onValueChange = { remindText = it.filter(Char::isDigit).take(2) },
                        label = { Text("提前提醒天数（0–60）") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                LinkButton(
                    enabled = name.isNotBlank(),
                    onClick = {
                        onAdd(name.trim(), formattedMd, remindDays)
                        showAddDialog = false
                    },
                ) { Text("保存") }
            },
            dismissButton = {
                LinkButton(onClick = { showAddDialog = false }) { Text("取消") }
            },
        )
    }
}

/**
 * 统一的本机日程详细信息弹窗（用于 24h 时间表、日程四模式与今日安排）：
 * 清晰分段展示标题、日期、时间、地点、提醒与备注（支持长按复制），
 * 底部提供「编辑」与「知道了」，删除与导出系统日历保留在编辑页内。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EventDetailDialog(
    entry: Entry,
    anniversaries: List<Anniversary> = emptyList(),
    onEdit: () -> Unit,
    onDismiss: () -> Unit,
    onOpenTimeline: (() -> Unit)? = null,
    onConvertToTodo: (() -> Unit)? = null,
    onNotify: ((String) -> Unit)? = null,
    onSystemCalendarWritten: ((Long) -> Unit)? = null,
) {
    val hc = hcColors
    val accent = timelineAccentForTitle(entry.title)
    val dateLabel = remember(entry.day, anniversaries) { entry.formatEventDetailDate(anniversaries) }
    val timeLabel = remember(entry.tag, entry.parent, entry.flag) { entry.formatEventDetailTime() }
    val location = remember(entry.parent) { entry.eventLocation() }
    val reminderText = remember(entry.day, entry.tag, entry.reminder) { reminderLabel(entry) }
    val note = entry.body.trim()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    Modifier
                        .width(4.dp)
                        .height(26.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(accent),
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = entry.title.ifBlank { "未命名日程" },
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        lineHeight = 24.sp,
                        color = hc.label,
                    )
                    Text(
                        text = "本机日程",
                        fontSize = 11.sp,
                        color = hc.secondaryLabel,
                    )
                }
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SelectionContainer {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 340.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        EventDetailField("日期", dateLabel)
                        EventDetailField("时间", timeLabel)
                        if (location.isNotEmpty()) {
                            EventDetailField("地点", location)
                        }
                        if (!reminderText.isNullOrBlank()) {
                            EventDetailField("提醒", reminderText)
                        }
                        if (note.isNotEmpty()) {
                            HcInsetDivider()
                            EventDetailField("详情", note)
                        }
                    }
                }
                if (onOpenTimeline != null || onNotify != null) {
                    HcInsetDivider()
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (onOpenTimeline != null) {
                            OutlineButton(
                                onClick = onOpenTimeline,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            ) {
                                Icon(AppIcons.Schedule, null, Modifier.size(14.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("在 24h 表查看", fontSize = 12.sp, maxLines = 1)
                            }
                        }
                        if (onNotify != null) {
                            SystemCalendarWriteFlow(
                                entry = entry,
                                onNotify = onNotify,
                                onWritten = { onSystemCalendarWritten?.invoke(it) },
                            ) { triggerWrite ->
                                OutlineButton(
                                    onClick = triggerWrite,
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                ) {
                                    Icon(AppIcons.CalendarSync, null, Modifier.size(14.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("写入系统日历", fontSize = 12.sp, maxLines = 1)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            LinkButton(onClick = onDismiss) { Text("知道了") }
        },
        dismissButton = {
            LinkButton(onClick = onEdit) { Text("编辑") }
        },
    )
}

@Composable
private fun EventDetailField(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary,
        )
        Text(
            text = value,
            fontSize = 14.sp,
            lineHeight = 21.sp,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}
