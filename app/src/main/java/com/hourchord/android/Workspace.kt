package com.hourchord.android

import android.animation.ValueAnimator
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Intent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import android.provider.CalendarContract
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val hm = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
private val monthDay = DateTimeFormatter.ofPattern("M月d日", Locale.SIMPLIFIED_CHINESE)

private fun Kind.icon(): ImageVector = when (this) {
    Kind.EVENT -> AppIcons.CalendarToday
    Kind.TODO, Kind.TASK -> AppIcons.TaskAlt
    Kind.FINANCE -> AppIcons.AccountBalanceWallet
    Kind.ACCOUNT -> AppIcons.AccountBalance
    Kind.FINANCE_IMPORT -> AppIcons.FileUpload
    Kind.PROJECT -> AppIcons.FolderOpen
    Kind.TRACK -> AppIcons.Headphones
    Kind.MEMORY -> AppIcons.Psychology
    Kind.JOURNAL -> AppIcons.EditNote
    else -> AppIcons.History
}

@Composable
fun WorkspaceScreen(snapshot: Snapshot, nav: NavController) {
    val clock by rememberLiveClock()
    val today = clock.date
    val nowMinute = clock.hour * 60 + clock.minute
    val dayProgress = dayProgressFraction(clock.hour, clock.minute)
    val playbackState = MusicPlayerController.state.collectAsStateWithLifecycle()
    val playingTitle by remember(playbackState) {
        derivedStateOf {
            val s = playbackState.value
            if (s.isPlaying && s.title.isNotEmpty()) s.title else ""
        }
    }
    val hasActiveTrack by remember(playbackState) {
        derivedStateOf {
            val s = playbackState.value
            s.trackId.isNotEmpty() && s.error == null
        }
    }
    val showDockPlayer = LocalAppearance.current.keepMiniPlayer
    val financeSummary = remember(snapshot, today) { snapshot.monthFinanceSummary(YearMonth.from(today)) }
    val todayUnified = remember(snapshot, today) { snapshot.unifiedItemsForDay(today) }
    val allUnified = remember(snapshot) { snapshot.allUnifiedScheduleItems() }
    val todayEventCount = todayUnified.size
    val timelineSummary = remember(todayUnified, today) {
        val nextItem = todayUnified.firstOrNull { entry ->
            when (entry.kind) {
                Kind.EVENT -> entry.eventTimeMode() == EventTimeMode.TIMED
                Kind.TODO -> !entry.flag && entry.todoDetails().timeMode() != TodoTimeMode.ALL_DAY
                else -> false
            }
        }
        val nextTimeLabel = when (nextItem?.kind) {
            Kind.EVENT -> nextItem.formatEventTimeSummary()
            Kind.TODO -> nextItem.todoDetails().cleanDueTime
            else -> ""
        }
        when {
            nextItem != null && nextTimeLabel.isNotEmpty() -> "今日 $todayEventCount 项 · $nextTimeLabel ${nextItem.title}"
            todayEventCount > 0 -> "今日 $todayEventCount 项安排 · 查看全天时间轴"
            else -> "全面屏日/周时间轴 · 点击查看日程详情"
        }
    }
    val openTodoCount = remember(allUnified) {
        allUnified.count { it.kind != Kind.TODO || !it.flag }
    }
    val todayTodosAllDone = todayUnified.isNotEmpty() && todayUnified.all { it.kind == Kind.TODO && it.flag }
    val hasOngoingNow = remember(snapshot, today, nowMinute) {
        fun isWindowActiveSameDay(startMin: Int?, endMin: Int?): Boolean {
            if (startMin == null) return false
            val effectiveEnd = endMin ?: (startMin + 60).coerceAtMost(1440)
            return if (effectiveEnd < startMin) {
                nowMinute >= startMin
            } else {
                nowMinute in startMin until effectiveEnd
            }
        }
        fun isCrossMidnightHeadActive(startMin: Int?, endMin: Int?): Boolean =
            startMin != null && endMin != null && endMin < startMin && nowMinute < endMin

        val todayItems = snapshot.unifiedItemsForDay(today)
        val yesterdayItems = snapshot.unifiedItemsForDay(today.minusDays(1))
        val todayActive = todayItems.any { entry ->
            when (entry.kind) {
                Kind.EVENT -> entry.eventTimeMode() == EventTimeMode.TIMED &&
                    isWindowActiveSameDay(parseClockMinutes(entry.tag), parseClockMinutes(entry.eventEndTime(), allowDayEnd = true))
                Kind.TODO -> {
                    val d = entry.todoDetails()
                    !entry.flag && d.timeMode() != TodoTimeMode.ALL_DAY &&
                        isWindowActiveSameDay(parseClockMinutes(d.cleanDueTime), if (d.hasTimeRange) parseClockMinutes(d.cleanEndTime, allowDayEnd = true) else null)
                }
                else -> false
            }
        }
        val crossMidnightActive = yesterdayItems.any { entry ->
            when (entry.kind) {
                Kind.EVENT -> entry.eventTimeMode() == EventTimeMode.TIMED &&
                    isCrossMidnightHeadActive(parseClockMinutes(entry.tag), parseClockMinutes(entry.eventEndTime(), allowDayEnd = true))
                Kind.TODO -> {
                    val d = entry.todoDetails()
                    !entry.flag && d.hasTimeRange &&
                        isCrossMidnightHeadActive(parseClockMinutes(d.cleanDueTime), parseClockMinutes(d.cleanEndTime, allowDayEnd = true))
                }
                else -> false
            }
        }
        todayActive || crossMidnightActive
    }
    val trackCount = remember(snapshot) { snapshot[Kind.TRACK].size }
    val financeSubtitle = when {
        financeSummary.transactions.isNotEmpty() -> "本月净收支 ${formatMoney(financeSummary.net, showPlus = financeSummary.net > 0)}"
        financeSummary.budget.limit > 0L -> "月预算 ${formatMoney(financeSummary.budget.limit)}"
        else -> "本机收支账本"
    }
    val musicSubtitle = if (playingTitle.isNotEmpty()) {
        "正在播放 · $playingTitle"
    } else {
        "$trackCount 首本地音乐"
    }
    val todoSubtitle = if (openTodoCount == 0 && todayTodosAllDone) "今日已全部完成" else "$openTodoCount 项未完成"
    val favorites = listOf(
        Triple(Kind.EVENT, "日程", "今天 $todayEventCount 项"),
        Triple(Kind.TODO, "待办", todoSubtitle),
        Triple(Kind.FINANCE, "资金", financeSubtitle),
        Triple(Kind.TRACK, "音乐", musicSubtitle),
    )
    val hc = hcColors
    val dark = LocalDark.current
    val surfaceColor = MaterialTheme.colorScheme.surface
    val cardShape = ContinuousRoundedShape(20.dp)
    Page("工作台", "日程、项目与个人事务", trailing = {
        var open by remember { mutableStateOf(false) }
        Box {
            TonalIcon(onClick = { open = true }) { Icon(AppIcons.Add, "快速添加") }
            DropdownMenu(open, { open = false }) {
                DropdownMenuItem(
                    text = { Text("新增日程 / 待办") },
                    onClick = { open = false; nav.edit(Kind.TODO, day = today.toString()) },
                )
                listOf(Kind.FINANCE, Kind.PROJECT).forEach { kind ->
                    DropdownMenuItem(text = { Text("新增${kind.title}") }, onClick = { open = false; nav.edit(kind) })
                }
            }
        }
    }) {
        favorites.chunked(2).forEach { row ->
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                row.forEach { (kind, title, detail) ->
                    val iconTint = when (kind) {
                        Kind.EVENT -> hc.brand
                        Kind.TODO -> hc.warm
                        Kind.FINANCE -> hc.success
                        Kind.TRACK -> hc.brand
                        else -> hc.label
                    }
                    val iconBg = hc.fillSecondary
                    Column(
                        Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(cardShape)
                            .systemMaterial(surfaceColor, if (dark) 0.78f else 0.84f, 20.dp)
                            .actionFeedback {
                                nav.navigate(when (kind) {
                                    Kind.TRACK -> "music"
                                    Kind.FINANCE -> "finance"
                                    else -> "list/${kind.name}"
                                })
                            }
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            Modifier
                                .size(36.dp)
                                .clip(ContinuousRoundedShape(10.dp))
                                .background(iconBg),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(kind.icon(), null, Modifier.size(19.dp), tint = iconTint)
                        }
                        Text(title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = hc.label)
                        if (kind == Kind.TODO && todayTodosAllDone) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Box(Modifier.size(5.dp).clip(CircleShape).background(hc.success))
                                Text(
                                    detail,
                                    color = hc.secondaryLabel,
                                    fontSize = 12.sp,
                                    lineHeight = 18.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        } else {
                            Text(
                                detail,
                                color = hc.secondaryLabel,
                                fontSize = 12.sp,
                                lineHeight = 18.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
        // 24h 时间表专属快捷入口（默认进入日视图，底部嵌入向内收边的当日时间细线）
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(cardShape)
                .systemMaterial(surfaceColor, if (dark) 0.78f else 0.84f, 20.dp)
                .actionFeedback(label = "打开 24h 时间表") { nav.openTimeline() },
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    Modifier
                        .size(36.dp)
                        .clip(ContinuousRoundedShape(10.dp))
                        .background(hc.fillSecondary),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(AppIcons.Schedule, null, Modifier.size(19.dp), tint = hc.label)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("24h 时间表", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = hc.label)
                        Text(
                            "日 / 周",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = hc.secondaryLabel,
                            modifier = Modifier
                                .clip(ContinuousRoundedShape(6.dp))
                                .background(hc.fill)
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                    Text(
                        timelineSummary,
                        color = hc.secondaryLabel,
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Icon(AppIcons.KeyboardArrowRight, null, Modifier.size(16.dp), hc.tertiaryLabel)
            }
            Canvas(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 6.dp)
                    .height(3.dp),
            ) {
                val y = size.height / 2f
                val dotX = size.width * dayProgress
                val activeColor = if (hasOngoingNow) hc.brand else hc.secondaryLabel
                drawLine(
                    color = hc.separator.copy(alpha = 0.35f),
                    start = Offset(0f, y),
                    end = Offset(size.width, y),
                    strokeWidth = 1.dp.toPx(),
                    cap = StrokeCap.Round,
                )
                if (dayProgress > 0.005f) {
                    drawLine(
                        color = activeColor.copy(alpha = if (hasOngoingNow) 0.78f else 0.32f),
                        start = Offset(0f, y),
                        end = Offset(dotX, y),
                        strokeWidth = 1.dp.toPx(),
                        cap = StrokeCap.Round,
                    )
                }
                drawCircle(
                    color = activeColor.copy(alpha = if (hasOngoingNow) 0.95f else 0.65f),
                    radius = 1.8.dp.toPx(),
                    center = Offset(dotX, y),
                )
            }
        }
        // 与「我的 → 私人助理 → 用量中心」共用同一路由，保留完整五子页与本机状态。
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(cardShape)
                .systemMaterial(surfaceColor, if (dark) 0.78f else 0.84f, 20.dp)
                .actionFeedback(label = "打开用量中心") {
                    nav.navigate("usage") { launchSingleTop = true }
                }
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                Modifier
                    .size(36.dp)
                    .clip(ContinuousRoundedShape(10.dp))
                    .background(hc.fillSecondary),
                contentAlignment = Alignment.Center,
            ) {
                Icon(AppIcons.BarChart, null, Modifier.size(19.dp), tint = hc.label)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("用量中心", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = hc.label)
                    Text(
                        "Token / 额度",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = hc.secondaryLabel,
                        modifier = Modifier
                            .clip(ContinuousRoundedShape(6.dp))
                            .background(hc.fill)
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
                Text(
                    "本地调用 · 服务商额度 · 提醒与凭据",
                    color = hc.secondaryLabel,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(AppIcons.KeyboardArrowRight, null, Modifier.size(16.dp), hc.tertiaryLabel)
        }
        // 底部导航栏一体化迷你播放器开启时自动隐藏重复播放卡，避免同屏双播放器
        if (!showDockPlayer && hasActiveTrack) {
            WorkspaceMusicCard(playbackState = playbackState, snapshot = snapshot, nav = nav)
        }
        SectionTitle("我的项目", "查看全部") { nav.navigate("list/PROJECT") }
        val projects = snapshot[Kind.PROJECT]
        if (projects.isEmpty()) Empty(Kind.PROJECT.icon(), "还没有项目", "创建项目，集中记录背景和下一步。", "创建项目") { nav.edit(Kind.PROJECT) }
        else GroupedPanel {
            val shown = projects.take(4)
            shown.forEachIndexed { idx, it ->
                if (idx > 0) HcInsetDivider(startIndent = 34.dp)
                MenuRow(Kind.PROJECT.icon(), it.title, it.body.take(60).ifEmpty { null }) { nav.edit(Kind.PROJECT, it) }
            }
        }
    }
}

@Composable
private fun WorkspaceMusicCard(
    playbackState: State<PlaybackStateSnapshot>,
    snapshot: Snapshot,
    nav: NavController,
) {
    val context = LocalContext.current
    val playback by playbackState
    if (playback.trackId.isEmpty() || playback.error != null) return
    val dark = LocalDark.current
    val hc = hcColors
    val cardShape = ContinuousRoundedShape(20.dp)
    val rhythmMode = remember(snapshot.options) { snapshot.musicRhythmMode() }
    val rhythmPair = rememberRhythmColors(
        mode = rhythmMode,
        accentArgb = playback.accentArgb,
        secondaryAccentArgb = playback.secondaryAccentArgb,
        coverUrl = playback.coverUrl,
    )
    val borderBrush = if (rhythmPair != null && playback.isPlaying) {
        androidx.compose.ui.graphics.Brush.horizontalGradient(
            listOf(
                rhythmPair.first.copy(alpha = if (dark) 0.48f else 0.36f),
                rhythmPair.second.copy(alpha = if (dark) 0.48f else 0.36f),
            ),
        )
    } else null
    Row(
        Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .systemMaterial(MaterialTheme.colorScheme.surface, if (dark) 0.78f else 0.84f, 20.dp)
            .then(if (borderBrush != null) Modifier.border(0.8.dp, borderBrush, cardShape) else Modifier)
            .actionFeedback(label = "打开音乐") { nav.navigate("music") }
            .padding(start = 12.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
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
            modifier = Modifier.size(42.dp).clip(ContinuousRoundedShape(10.dp)),
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Text(
                    playback.title.ifBlank { "本地音频" },
                    fontWeight = FontWeight.SemiBold,
                    color = hc.label,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (playback.source != MusicTrackSource.LOCAL) {
                    MusicSourceTag(playback.source)
                }
            }
            Muted(
                listOf(
                    playback.artist.ifBlank { if (playback.source == MusicTrackSource.LOCAL) "本地音频" else playback.source.label },
                    if (playback.isPlaying) "正在播放" else "已暂停",
                ).joinToString(" · "),
                small = true,
            )
        }
        ActionIcon(onClick = { MusicPlayerController.prev(context) }, modifier = Modifier.size(34.dp)) {
            Icon(AppIcons.SkipPrevious, "上一首", Modifier.size(19.dp))
        }
        ActionIcon(onClick = { MusicPlayerController.togglePlayPause(context) }, modifier = Modifier.size(36.dp)) {
            AnimatedAppIcon(AppIconMotion.Playback, playback.isPlaying, if (playback.isPlaying) "暂停" else "播放")
        }
        ActionIcon(onClick = { MusicPlayerController.next(context) }, modifier = Modifier.size(34.dp)) {
            Icon(AppIcons.SkipNext, "下一首", Modifier.size(19.dp))
        }
    }
}

@Composable
fun TasksScreen(snapshot: Snapshot, nav: NavController) {
    var filter by rememberSaveable { mutableStateOf("全部") }
    val statuses = listOf("全部", "待处理", "进行中", "已完成")
    val tasks = snapshot[Kind.TASK]
    val visible = tasks.filter { filter == "全部" || TaskStatus.read(it.tag).label == filter }
    val hc = hcColors
    ListPage("任务", "跟踪任务状态与交付", trailing = {
        TonalIcon(onClick = { nav.edit(Kind.TASK) }) { Icon(AppIcons.Add, "新建任务") }
    }) {
        item { GroupedPanel {
            MenuRow(AppIcons.Rule, "待确认操作", "${snapshot.pending().size} 条等待确认") { nav.navigate("activity") }
            HcInsetDivider(startIndent = 34.dp)
            MenuRow(AppIcons.Schedule, "定时任务", "${snapshot[Kind.AUTOMATION].count { it.flag }} 项规则已开启") { nav.navigate("automations") }
        } }
        item { HcSegmentedControl(labels = statuses, selected = filter, onSelect = { filter = it }) }
        if (visible.isEmpty()) item { Empty(Kind.TASK.icon(), if (tasks.isEmpty()) "还没有任务" else "此状态下没有任务",
            if (tasks.isEmpty()) "手动创建任务，或在助手里说「创建任务：整理项目资料」。" else "切换筛选查看其他任务。",
            if (tasks.isEmpty()) "创建任务" else null) { nav.edit(Kind.TASK) } }
        items(visible, key = { it.id }) { item ->
            val status = TaskStatus.read(item.tag)
            val dotColor = when (status) {
                TaskStatus.RUNNING -> hc.brand
                TaskStatus.OPEN, TaskStatus.PAUSED -> hc.warm
                TaskStatus.DONE -> hc.success
                TaskStatus.CANCELED -> hc.tertiaryLabel
            }
            Panel {
                CompositionLocalProvider(LocalTextStyle provides LocalTextStyle.current.copy(fontFeatureSettings = HcTabularNums)) {
                    MenuRow(
                        title = item.title,
                        detail = listOf(status.label, item.day).filter { it.isNotEmpty() }.joinToString(" · "),
                        leading = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Box(Modifier.size(6.dp).clip(CircleShape).background(dotColor))
                                Icon(
                                    Kind.TASK.icon(),
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp),
                                    tint = hc.secondaryLabel,
                                )
                            }
                        },
                    ) {
                        nav.edit(Kind.TASK, item)
                    }
                }
            }
        }
    }
}

@Composable
fun ScrollChips(labels: List<String>, selected: String, select: (String) -> Unit) {
    if (labels.size in 2..3 && labels.all { it.length <= 5 } && selected in labels) {
        HcSegmentedControl(labels = labels, selected = selected, onSelect = select)
        return
    }
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        labels.forEach { label ->
            ChoiceChip(selected == label, { select(label) }, { Text(label) })
        }
    }
}

@Composable
fun RecordsScreen(kind: Kind, snapshot: Snapshot, model: WorkbenchModel, nav: NavController, initialDay: String = "") {
    val context = LocalContext.current
    val defaultDay = remember(initialDay) {
        runCatching { LocalDate.parse(initialDay) }.getOrNull()?.toString() ?: LocalDate.now().toString()
    }
    val isScheduleOrTodo = kind == Kind.EVENT || kind == Kind.TODO
    var scheduleAsCalendar by rememberSaveable(kind) { mutableStateOf(kind == Kind.EVENT) }
    val inCalendarMode = isScheduleOrTodo && scheduleAsCalendar
    val inScheduleListMode = isScheduleOrTodo && !scheduleAsCalendar

    var eventDate by rememberSaveable(defaultDay) { mutableStateOf(defaultDay) }
    var calendarBrowseDate by rememberSaveable(defaultDay) { mutableStateOf(eventDate) }
    var calendarModeName by rememberSaveable { mutableStateOf(CalendarViewMode.MONTH.name) }
    val calendarMode = CalendarViewMode.entries.firstOrNull { it.name == calendarModeName } ?: CalendarViewMode.MONTH
    var eventViewTimeline by rememberSaveable { mutableStateOf(false) }
    var todoFilterName by rememberSaveable { mutableStateOf(TodoFilter.ALL.name) }
    var todoSortName by rememberSaveable { mutableStateOf(TodoSort.DUE.name) }
    var todoQuery by rememberSaveable { mutableStateOf("") }
    var todoSearchOpen by rememberSaveable { mutableStateOf(false) }
    var todoSortOpen by remember { mutableStateOf(false) }
    val todoFilter = TodoFilter.valueOf(todoFilterName)
    val todoSort = TodoSort.valueOf(todoSortName)
    var todoGroupModeName by rememberSaveable { mutableStateOf(CalendarGroupMode.BY_MONTH.name) }
    val todoGroupMode = CalendarGroupMode.entries.firstOrNull { it.name == todoGroupModeName } ?: CalendarGroupMode.BY_MONTH
    var showWeatherSettingsDialog by rememberSaveable { mutableStateOf(false) }
    val todayLocal = LocalDate.now()
    val items = snapshot[kind]
    val allEvents = remember(snapshot) { snapshot[Kind.EVENT] }
    val allTodos = remember(snapshot) { snapshot[Kind.TODO] }
    val allUnified = remember(snapshot) { snapshot.allUnifiedScheduleItems() }
    val selectedDate = remember(eventDate) { LocalDate.parse(eventDate) }
    val browseDate = remember(calendarBrowseDate) { LocalDate.parse(calendarBrowseDate) }
    val selectedMonth = YearMonth.from(browseDate)
    val browseToDate: (LocalDate) -> Unit = { date ->
        calendarBrowseDate = date.toString()
        eventDate = calendarBrowseDate
    }
    val visible = remember(kind, inCalendarMode, inScheduleListMode, items, snapshot, selectedDate, allUnified, todoFilter, todoSort, todoQuery, todayLocal) {
        when {
            inCalendarMode -> snapshot.unifiedItemsForDay(selectedDate)
            inScheduleListMode -> filterUnifiedScheduleList(allUnified, todoFilter, todoSort, todoQuery, todayLocal)
            kind == Kind.JOURNAL -> items.sortedWith(compareByDescending<Entry> { it.day }.thenByDescending { it.createdAt })
            else -> items
        }
    }
    val anniversaries = remember(snapshot.options) { snapshot.anniversaries() }
    val weatherEnabled = snapshot.calendarWeatherEnabled()
    val weatherCity = remember(snapshot.options) { snapshot.weatherCity() }
    val weatherCache = remember(snapshot.options) { snapshot.weatherCache() }
    val weatherByDay = remember(weatherEnabled, weatherCache) {
        if (weatherEnabled && weatherCache != null) weatherCache.days.associateBy { it.date } else emptyMap()
    }
    val zone = ZoneId.systemDefault()
    val savedCalOption = snapshot.option(SYSTEM_CALENDAR_OPTION)
    val readAllCalendar = snapshot.systemCalendarReadAll()
    val legacyCal = SystemCalendarKey.decode(savedCalOption)
    val systemCalendarLinked = isScheduleOrTodo && (savedCalOption == SYSTEM_CALENDAR_ALL || legacyCal != null)
    val reader = remember(context) { SystemCalendarReader(context) }
    var calendarForeground by remember { mutableStateOf(false) }
    var systemCalendarTick by remember { mutableIntStateOf(0) }
    var viewingLocalEventId by rememberSaveable { mutableStateOf<String?>(null) }
    var viewingLocalTodoId by rememberSaveable { mutableStateOf<String?>(null) }
    var doneTodosExpanded by rememberSaveable { mutableStateOf(true) }
    val listState = rememberLazyListState()
    var openedSwipeTodoId by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmingDeleteTodo by remember { mutableStateOf<Entry?>(null) }
    val deletingTodoIds = remember { mutableStateListOf<String>() }
    val todoScope = rememberCoroutineScope()
    val pendingTodoToggle = remember { mutableStateMapOf<String, Boolean>() }
    LaunchedEffect(listState.isScrollInProgress) {
        if (listState.isScrollInProgress && openedSwipeTodoId != null) {
            openedSwipeTodoId = null
        }
    }
    LaunchedEffect(todoFilter, todoQuery, scheduleAsCalendar, selectedDate, eventViewTimeline) {
        openedSwipeTodoId = null
    }
    val confirmDeleteWithAnimation: (Entry) -> Unit = { target ->
        confirmingDeleteTodo = null
        openedSwipeTodoId = null
        val titleLabel = target.title.ifBlank { "未命名待办" }
        if (ValueAnimator.areAnimatorsEnabled()) {
            if (target.id !in deletingTodoIds) {
                deletingTodoIds.add(target.id)
            }
            todoScope.launch {
                try {
                    delay(220L)
                    model.delete(target)
                    model.notify("已删除「$titleLabel」")
                } finally {
                    deletingTodoIds.remove(target.id)
                }
            }
        } else {
            model.delete(target)
            model.notify("已删除「$titleLabel」")
        }
    }
    LaunchedEffect(allTodos) {
        if (pendingTodoToggle.isNotEmpty()) {
            val byId = allTodos.associateBy { it.id }
            val resolved = pendingTodoToggle.entries.filter { (id, target) ->
                val actual = byId[id]
                actual == null || actual.flag == target
            }.map { it.key }
            resolved.forEach { pendingTodoToggle.remove(it) }
        }
    }
    val toggleTodoWithFeedback: (Entry) -> Unit = { todo ->
        if (!pendingTodoToggle.containsKey(todo.id)) {
            val target = !todo.flag
            pendingTodoToggle[todo.id] = target
            val holdMs = if (ValueAnimator.areAnimatorsEnabled()) 280L else 0L
            todoScope.launch {
                try {
                    if (holdMs > 0L) delay(holdMs)
                    model.setTodoCompleted(todo.id, target)
                    delay(1200L)
                } finally {
                    if (pendingTodoToggle[todo.id] == target) pendingTodoToggle.remove(todo.id)
                }
            }
        }
    }
    var viewingSystemEvent by remember(savedCalOption, selectedDate, todoFilter, calendarForeground) {
        mutableStateOf<SourcedCalendarOccurrence?>(null)
    }
    var monthSystemRead by remember(savedCalOption, readAllCalendar, inCalendarMode, inScheduleListMode, zone, calendarForeground, systemCalendarTick) {
        mutableStateOf<SystemCalendarRead?>(null)
    }
    LifecycleResumeEffect(Unit) {
        calendarForeground = true
        onPauseOrDispose { calendarForeground = false }
    }
    LaunchedEffect(inCalendarMode, weatherEnabled, weatherCity?.lat, weatherCity?.lon, calendarForeground) {
        if (inCalendarMode && calendarForeground && weatherEnabled && weatherCity != null) {
            model.refreshCalendarWeather(force = false)
        }
    }

    LaunchedEffect(systemCalendarLinked, savedCalOption, selectedMonth, browseDate.takeIf { calendarMode == CalendarViewMode.AGENDA }, calendarMode, readAllCalendar, inCalendarMode, inScheduleListMode, zone, calendarForeground, systemCalendarTick) {
        if (!calendarForeground || !systemCalendarLinked || !context.hasCalendarReadPermission()) return@LaunchedEffect
        val todayNow = LocalDate.now()
        val window = when {
            inScheduleListMode -> if (readAllCalendar) CalendarReadRange.full(todayNow, zone) else CalendarReadRange.halfYear(todayNow, zone)
            calendarMode == CalendarViewMode.AGENDA -> {
                val anchor = maxOf(todayNow, browseDate)
                CalendarReadRange(anchor, anchor.plusDays(62), zone)
            }
            calendarMode == CalendarViewMode.CROSS -> CalendarReadRange(
                selectedMonth.minusMonths(3).atDay(1),
                selectedMonth.plusMonths(4).atDay(1),
                zone,
            )
            else -> CalendarReadRange(
                selectedMonth.atDay(1).minusDays(7),
                selectedMonth.plusMonths(1).atDay(1).plusDays(7),
                zone,
            )
        }
        monthSystemRead = try {
            reader.readRange(
                key = legacyCal,
                window = window,
                includeOutOfWindowSingles = inScheduleListMode && readAllCalendar,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    val systemDayEvents = remember(monthSystemRead, selectedDate, inCalendarMode, zone) {
        if (!inCalendarMode) emptyList()
        else monthSystemRead?.occurrences.orEmpty()
            .filter { it.event.coversDay(selectedDate, zone) }
            .sortedWith(nearestCalendarComparator(selectedDate, zone))
    }
    val systemListOccurrences = remember(monthSystemRead, inScheduleListMode, todoFilter, todoQuery, todayLocal, zone) {
        if (!inScheduleListMode) emptyList()
        else monthSystemRead?.occurrences.orEmpty()
            .filter { todoFilter.matches(it.event.completed, it.event.startDay(zone), todayLocal) }
            .filter { row ->
                val query = todoQuery.trim()
                query.isEmpty() || row.event.title.contains(query, true) ||
                    row.event.description.contains(query, true) || row.source.label.contains(query, true)
            }
            .sortedWith(nearestCalendarComparator(todayLocal, zone))
    }
    val groupedSystemTodos = remember(systemListOccurrences, todoGroupMode, todayLocal, zone) {
        groupCalendarOccurrences(systemListOccurrences, todoGroupMode, todayLocal, zone)
    }
    val (systemMarkedEventDays, systemMarkedTodoDays) = remember<Pair<Set<LocalDate>, Set<LocalDate>>>(
        monthSystemRead,
        selectedMonth,
        calendarMode,
        inCalendarMode,
        zone,
    ) {
        if (!inCalendarMode) {
            emptySet<LocalDate>() to emptySet<LocalDate>()
        } else {
            val rangeStart = if (calendarMode == CalendarViewMode.CROSS) selectedMonth.minusMonths(3).atDay(1) else selectedMonth.atDay(1).minusDays(7)
            val rangeEnd = if (calendarMode == CalendarViewMode.CROSS) selectedMonth.plusMonths(4).atDay(1) else selectedMonth.plusMonths(1).atDay(1).plusDays(7)
            val eventsSet = HashSet<LocalDate>()
            val todosSet = HashSet<LocalDate>()
            monthSystemRead?.occurrences.orEmpty().forEach { row ->
                val target = if (row.event.entryKind == CalendarEntryKind.TODO) todosSet else eventsSet
                var cursor = maxOf(row.event.startDay(zone), rangeStart)
                val last = minOf(row.event.endDay(zone), rangeEnd)
                while (!cursor.isAfter(last)) {
                    target.add(cursor)
                    cursor = cursor.plusDays(1)
                }
            }
            eventsSet to todosSet
        }
    }

    val screenTitle = when {
        inCalendarMode -> "日程"
        inScheduleListMode -> "待办"
        kind == Kind.PROJECT -> "项目空间"
        else -> kind.title
    }
    val add = { nav.edit(if (isScheduleOrTodo) Kind.TODO else kind, day = if (inCalendarMode) eventDate else "") }

    val openTimelineDay: (LocalDate) -> Unit = { day ->
        eventDate = day.toString()
        eventViewTimeline = true
    }
    AnimatedContent(
        targetState = inCalendarMode && eventViewTimeline,
        modifier = Modifier.fillMaxSize(),
        transitionSpec = { timelineEnterTransition() togetherWith timelineExitTransition() },
        label = "日程与24小时时间表",
    ) { showTimeline ->
        if (showTimeline) {
            Timeline24hContent(
                snapshot = snapshot,
                model = model,
                nav = nav,
                selectedDate = selectedDate,
                onSelectDate = browseToDate,
                onBack = { nav.popBackStack() },
                onSwitchCalendar = { eventViewTimeline = false },
                modifier = Modifier.fillMaxSize(),
            )
        } else ListPage(screenTitle, back = { nav.popBackStack() }, trailing = {
            if (inCalendarMode) ActionIcon(onClick = { openTimelineDay(selectedDate) }) {
                val fontSize = with(LocalDensity.current) { 10.dp.toSp() }
                Box(
                    Modifier.size(22.dp)
                        .border(2.dp, MaterialTheme.colorScheme.onSurface, CircleShape)
                        .clearAndSetSemantics { contentDescription = "打开 24 小时时间表" },
                    contentAlignment = Alignment.Center,
                ) {
                    Text("24", fontSize = fontSize, lineHeight = fontSize, fontWeight = FontWeight.Bold)
                }
            }
            if (inScheduleListMode) ActionIcon(onClick = {
                todoSearchOpen = !todoSearchOpen
                if (!todoSearchOpen) todoQuery = ""
            }) { Icon(if (todoSearchOpen) AppIcons.Close else AppIcons.Search, if (todoSearchOpen) "关闭搜索" else "搜索日程与待办") }
            if (isScheduleOrTodo) {
                ActionIcon(onClick = { showWeatherSettingsDialog = true }) {
                    Icon(AppIcons.CloudSun, "日程天气与定位")
                }
                ActionIcon(onClick = { nav.navigate(SYSTEM_CALENDAR_ROUTE) }) {
                    Icon(AppIcons.CalendarSync, "查看系统日历与待办")
                }
            }
            ActionIcon(onClick = add) { Icon(AppIcons.Add, if (isScheduleOrTodo) "新建日程与待办" else "新建${kind.title}") }
        }, state = listState) {
            if (isScheduleOrTodo) {
                item(key = "schedule-view-switch") {
                    HcSegmentedControl(
                        labels = listOf("日历", "列表"),
                        selected = if (scheduleAsCalendar) "日历" else "列表",
                        onSelect = { label -> scheduleAsCalendar = (label == "日历") },
                    )
                }
            }
            when {
                inCalendarMode -> {
                    item(key = "calendar-panel") {
                        CalendarPanel(
                            selected = selectedDate,
                            browseDate = browseDate,
                            today = todayLocal,
                            mode = calendarMode,
                            events = allEvents,
                            anniversaries = anniversaries,
                            setDate = { eventDate = it.toString() },
                            browseTo = browseToDate,
                            setMode = {
                                calendarBrowseDate = eventDate
                                calendarModeName = it.name
                            },
                            onEditEvent = { viewingLocalEventId = it.id },
                            onMoveEvent = { target, newDay ->
                                model.save(target.copy(day = newDay.toString())) { ok ->
                                    if (ok) {
                                        browseToDate(newDay)
                                        model.notify("已将「${target.title}」移至 ${newDay.format(monthDay)}")
                                    }
                                }
                            },
                            extraEventDays = systemMarkedEventDays,
                            extraTodoDays = systemMarkedTodoDays,
                            systemOccurrences = monthSystemRead?.occurrences.orEmpty(),
                            onOpenSystemEvent = { viewingSystemEvent = it },
                            onOpenTimelineDay = openTimelineDay,
                            zone = zone,
                            todos = allTodos,
                            onOpenTodo = { viewingLocalTodoId = it.id },
                            onToggleTodo = toggleTodoWithFeedback,
                            pendingTodoToggle = pendingTodoToggle,
                            weatherByDay = weatherByDay,
                        )
                    }
                    item(key = "calendar-lunar-weather-strip") {
                        val dark = LocalDark.current
                        val hc = hcColors
                        val lunar = remember(selectedDate) { chineseLunarInfo(selectedDate) }
                        val relDay = remember(selectedDate, todayLocal) { formatRelativeDayLabel(selectedDate, todayLocal) }
                        val dayWeather = weatherByDay[selectedDate.toString()]
                        val stripText = buildString {
                            append(relDay)
                            if (lunar != null) {
                                append(" ")
                                append(lunar.monthDayText)
                                append(" ")
                                append(lunar.ganzhiLine)
                            }
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(ContinuousRoundedShape(12.dp))
                                .background(hc.fillSecondary)
                                .actionFeedback(label = "设置日程天气与定位") { showWeatherSettingsDialog = true }
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = stripText,
                                fontSize = 12.sp,
                                lineHeight = 16.sp,
                                color = hc.secondaryLabel,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (weatherEnabled && dayWeather != null) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(
                                        imageVector = dayWeather.kind.icon(),
                                        contentDescription = dayWeather.text,
                                        modifier = Modifier.size(14.dp),
                                        tint = dayWeather.kind.tint(dark),
                                    )
                                    Text(
                                        text = "${dayWeather.minTempC}~${dayWeather.maxTempC}°C",
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = hc.label,
                                        maxLines = 1,
                                        softWrap = false,
                                        style = LocalTextStyle.current.copy(fontFeatureSettings = HcTabularNums),
                                    )
                                }
                            } else {
                                Text(
                                    text = if (weatherEnabled) (weatherCity?.name ?: "设置天气") else "天气未开启",
                                    fontSize = 11.sp,
                                    color = hc.tertiaryLabel,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                            Icon(AppIcons.ChevronRight, null, Modifier.size(15.dp), tint = hc.tertiaryLabel)
                        }
                    }
                    item(key = "calendar-day-header") {
                        val titlePrefix = if (selectedDate == todayLocal) "今天" else selectedDate.format(monthDay)
                        val totalDayCount = visible.size + systemDayEvents.size
                        SectionTitle("${titlePrefix}的安排 · ${totalDayCount} 项", "24h 时间表") {
                            eventViewTimeline = true
                        }
                    }
                }
                inScheduleListMode -> {
                    if (todoSearchOpen) item {
                        OutlinedTextField(todoQuery, { todoQuery = it.take(120) }, Modifier.fillMaxWidth(),
                            singleLine = true, label = { Text("搜索日程与待办") }, leadingIcon = { Icon(AppIcons.Search, null) })
                    }
                    item {
                        ScrollChips(TodoFilter.entries.map { it.label }, todoFilter.label) { picked ->
                            todoFilterName = TodoFilter.entries.first { it.label == picked }.name
                        }
                    }
                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "本机安排 · ${visible.size} 项",
                                modifier = Modifier.weight(1f),
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = hcColors.label,
                            )
                            Box {
                                LinkButton(
                                    onClick = { todoSortOpen = true },
                                    contentPadding = PaddingValues(start = 8.dp, end = 0.dp, top = 4.dp, bottom = 4.dp),
                                ) {
                                    Icon(AppIcons.ArrowUpDown, null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(todoSort.label, maxLines = 1, softWrap = false)
                                }
                                DropdownMenu(todoSortOpen, { todoSortOpen = false }) {
                                    TodoSort.entries.forEach { sort ->
                                        DropdownMenuItem(text = { Text(sort.label) }, onClick = {
                                            todoSortName = sort.name
                                            todoSortOpen = false
                                        })
                                    }
                                }
                            }
                        }
                    }
                }
                else -> Unit
            }
            val noScheduleMatches = inScheduleListMode && (todoFilter != TodoFilter.ALL || todoQuery.isNotBlank())
            val isEmptyScreen = when {
                inCalendarMode -> visible.isEmpty() && systemDayEvents.isEmpty()
                inScheduleListMode -> visible.isEmpty() && systemListOccurrences.isEmpty()
                else -> visible.isEmpty()
            }
            if (isEmptyScreen) item(key = "schedule-empty") {
                val emptyTitle = when {
                    noScheduleMatches -> "没有符合条件的安排"
                    inCalendarMode -> "这一天还没有安排"
                    inScheduleListMode -> "暂无日程与待办"
                    else -> "暂无" + kind.title
                }
                val detail = when {
                    noScheduleMatches -> "试试其他筛选条件或关键词。"
                    inCalendarMode -> "点击新建，记录一条日程或待办。"
                    inScheduleListMode -> "创建日程或待办后会在这里显示。"
                    else -> "创建" + kind.title + "后会在这里显示。"
                }
                Empty(kind.icon(), emptyTitle, detail, if (isScheduleOrTodo) "新建日程 / 待办" else "新建" + kind.title, add)
            }
            when {
                inCalendarMode -> {
                    items(visible, key = { it.id }) { item ->
                        if (item.kind == Kind.TODO) {
                            RecordsTodoSwipeRow(
                                item = item,
                                today = todayLocal,
                                pendingCompleted = pendingTodoToggle[item.id],
                                revealed = openedSwipeTodoId == item.id,
                                deleting = item.id in deletingTodoIds,
                                onRevealChange = { open ->
                                    openedSwipeTodoId = if (open) item.id else if (openedSwipeTodoId == item.id) null else openedSwipeTodoId
                                },
                                onToggleComplete = { toggleTodoWithFeedback(item) },
                                onClick = { viewingLocalTodoId = item.id },
                                onEdit = { nav.edit(Kind.TODO, item) },
                                onRequestDelete = { confirmingDeleteTodo = item },
                                modifier = Modifier.animateItem(),
                            )
                        } else {
                            LegacyEventUnifiedRow(
                                item = item,
                                onComplete = { model.completeLegacyEvent(item) },
                                onClick = { viewingLocalEventId = item.id },
                                modifier = Modifier.animateItem(),
                            )
                        }
                    }
                    if (systemDayEvents.isNotEmpty()) {
                        items(systemDayEvents, key = { "sys:${it.event.key}" }) { row ->
                            SystemCalendarEventCard(
                                item = row,
                                zone = zone,
                                referenceYear = todayLocal.year,
                                onClick = { viewingSystemEvent = row },
                            )
                        }
                    }
                }
                inScheduleListMode -> {
                    val placementSpec = spring<androidx.compose.ui.unit.IntOffset>(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMediumLow,
                    )
                    if (todoFilter == TodoFilter.ALL) {
                        val openItems = visible.filterNot { it.kind == Kind.TODO && it.flag }
                        val doneItems = visible.filter { it.kind == Kind.TODO && it.flag }
                        items(openItems, key = { it.id }) { item ->
                            if (item.kind == Kind.TODO) {
                                RecordsTodoSwipeRow(
                                    item = item,
                                    today = todayLocal,
                                    pendingCompleted = pendingTodoToggle[item.id],
                                    revealed = openedSwipeTodoId == item.id,
                                    deleting = item.id in deletingTodoIds,
                                    onRevealChange = { open ->
                                        openedSwipeTodoId = if (open) item.id else if (openedSwipeTodoId == item.id) null else openedSwipeTodoId
                                    },
                                    onToggleComplete = { toggleTodoWithFeedback(item) },
                                    onClick = { viewingLocalTodoId = item.id },
                                    onEdit = { nav.edit(Kind.TODO, item) },
                                    onRequestDelete = { confirmingDeleteTodo = item },
                                    modifier = Modifier.animateItem(tween(180), placementSpec, tween(150)),
                                )
                            } else {
                                LegacyEventUnifiedRow(
                                    item = item,
                                    onComplete = { model.completeLegacyEvent(item) },
                                    onClick = { viewingLocalEventId = item.id },
                                    modifier = Modifier.animateItem(tween(180), placementSpec, tween(150)),
                                )
                            }
                        }
                        if (doneItems.isNotEmpty()) {
                            item(key = "todo-done-header") {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .animateItem(tween(180), placementSpec, tween(150))
                                        .clip(RoundedCornerShape(12.dp))
                                        .actionFeedback(label = if (doneTodosExpanded) "收起已完成" else "展开已完成") {
                                            doneTodosExpanded = !doneTodosExpanded
                                        }
                                        .padding(horizontal = 4.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = "已完成 · ${doneItems.size} 项",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Icon(
                                        imageVector = if (doneTodosExpanded) AppIcons.ArrowDropDown else AppIcons.ChevronRight,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            if (doneTodosExpanded) {
                                items(doneItems, key = { it.id }) { item ->
                                    RecordsTodoSwipeRow(
                                        item = item,
                                        today = todayLocal,
                                        pendingCompleted = pendingTodoToggle[item.id],
                                        revealed = openedSwipeTodoId == item.id,
                                        deleting = item.id in deletingTodoIds,
                                        onRevealChange = { open ->
                                            openedSwipeTodoId = if (open) item.id else if (openedSwipeTodoId == item.id) null else openedSwipeTodoId
                                        },
                                        onToggleComplete = { toggleTodoWithFeedback(item) },
                                        onClick = { viewingLocalTodoId = item.id },
                                        onEdit = { nav.edit(Kind.TODO, item) },
                                        onRequestDelete = { confirmingDeleteTodo = item },
                                        modifier = Modifier.animateItem(tween(180), placementSpec, tween(150)),
                                    )
                                }
                            }
                        }
                    } else {
                        items(visible, key = { it.id }) { item ->
                            if (item.kind == Kind.TODO) {
                                RecordsTodoSwipeRow(
                                    item = item,
                                    today = todayLocal,
                                    pendingCompleted = pendingTodoToggle[item.id],
                                    revealed = openedSwipeTodoId == item.id,
                                    deleting = item.id in deletingTodoIds,
                                    onRevealChange = { open ->
                                        openedSwipeTodoId = if (open) item.id else if (openedSwipeTodoId == item.id) null else openedSwipeTodoId
                                    },
                                    onToggleComplete = { toggleTodoWithFeedback(item) },
                                    onClick = { viewingLocalTodoId = item.id },
                                    onEdit = { nav.edit(Kind.TODO, item) },
                                    onRequestDelete = { confirmingDeleteTodo = item },
                                    modifier = Modifier.animateItem(tween(180), placementSpec, tween(150)),
                                )
                            } else {
                                LegacyEventUnifiedRow(
                                    item = item,
                                    onComplete = { model.completeLegacyEvent(item) },
                                    onClick = { viewingLocalEventId = item.id },
                                    modifier = Modifier.animateItem(tween(180), placementSpec, tween(150)),
                                )
                            }
                        }
                    }
                }
                else -> items(visible, key = { it.id }) { item ->
                    Panel {
                        val detail = when (kind) {
                            Kind.JOURNAL -> listOf(item.day, item.body.take(64)).filter(String::isNotBlank).joinToString(" · ")
                            else -> item.day.ifEmpty { item.body.take(80) }
                        }
                        val metadata = listOfNotNull(detail.ifEmpty { null }, reminderLabel(item)).joinToString(" · ")
                        MenuRow(kind.icon(), item.title, metadata.ifEmpty { null }) {
                            nav.edit(kind, item)
                        }
                    }
                }
            }
            if (inCalendarMode) {
                item(key = "anniversaries") {
                    AnniversaryManagerPanel(
                        anniversaries = anniversaries,
                        today = todayLocal,
                        onAdd = { name, md, remindDays ->
                            val next = anniversaries + Anniversary(name = name, monthDay = md, remindDays = remindDays)
                            model.setting(ANNIVERSARIES_OPTION, encodeAnniversaries(next))
                            model.notify("纪念日「$name」已添加")
                        },
                        onDelete = { annId ->
                            val next = anniversaries.filterNot { it.id == annId }
                            model.setting(ANNIVERSARIES_OPTION, encodeAnniversaries(next))
                            model.notify("已删除纪念日")
                        },
                    )
                }
            }
            if (inScheduleListMode && systemListOccurrences.isNotEmpty()) {
                item {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "系统日历联动 · ${systemListOccurrences.size} 项",
                                modifier = Modifier.weight(1f),
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = hcColors.label,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            LinkButton(
                                onClick = { nav.navigate(SYSTEM_CALENDAR_ROUTE) },
                                contentPadding = PaddingValues(start = 8.dp, end = 0.dp, top = 4.dp, bottom = 4.dp),
                            ) {
                                Text("查看全部", fontSize = 13.sp, maxLines = 1, softWrap = false)
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Muted(
                                text = "由近到远 · ${todoGroupMode.label}排序",
                                modifier = Modifier.weight(1f),
                                small = true,
                            )
                            CalendarGroupSwitch(mode = todoGroupMode) { todoGroupModeName = it.name }
                        }
                    }
                }
                groupedSystemTodos.forEach { group ->
                    item(key = "sys-todo-hdr:${group.key}") {
                        CalendarGroupHeader(group)
                    }
                    items(group.items, key = { "sys-todo:${group.key}:${it.event.key}" }) { row ->
                        SystemCalendarEventCard(
                            item = row,
                            zone = zone,
                            referenceYear = todayLocal.year,
                            onClick = { viewingSystemEvent = row },
                        )
                    }
                }
            }
        }
    }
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
            onOpenTimeline = {
                val targetDay = runCatching { LocalDate.parse(current.day) }.getOrDefault(selectedDate)
                viewingLocalEventId = null
                openTimelineDay(targetDay)
            },
            onNotify = model::notify,
            onSystemCalendarWritten = { systemCalendarTick++ },
            onDismiss = { viewingLocalEventId = null },
        )
    }
    viewingLocalTodoId?.let { targetId ->
        snapshot.find(targetId)?.takeIf { it.kind == Kind.TODO }
    }?.let { current ->
        val todoDate = current.todoDay()
        TodoDetailDialog(
            entry = current,
            today = todayLocal,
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
                browseToDate(todoDate)
                scheduleAsCalendar = true
            }) else null,
            onOpenInTimeline = if (todoDate != null) ({
                viewingLocalTodoId = null
                openTimelineDay(todoDate)
            }) else null,
            onNotify = model::notify,
            onSystemCalendarWritten = { systemCalendarTick++ },
            onDismiss = { viewingLocalTodoId = null },
        )
    }
    val viewingList = if (inScheduleListMode) systemListOccurrences else monthSystemRead?.occurrences.orEmpty()
    viewingSystemEvent?.let { selected ->
        viewingList.find { it.source.key == selected.source.key && it.event.key == selected.event.key }
    }?.let { current ->
        SystemCalendarDetailDialog(
            item = current,
            zone = zone,
            model = model,
            snapshot = snapshot,
            onViewInApp = {
                val day = current.event.startDay(zone)
                if (isScheduleOrTodo) {
                    browseToDate(day)
                    scheduleAsCalendar = true
                    eventViewTimeline = true
                } else nav.navigate("timeline?day=$day") { launchSingleTop = true }
            },
            onDeleted = { systemCalendarTick++ },
            onDismiss = { viewingSystemEvent = null },
        )
    }
    if (showWeatherSettingsDialog) {
        CalendarWeatherSettingsDialog(
            snapshot = snapshot,
            model = model,
            onDismiss = { showWeatherSettingsDialog = false },
        )
    }
    confirmingDeleteTodo?.let { target ->
        TodoDeleteConfirmDialog(
            item = target,
            onConfirm = { confirmDeleteWithAnimation(target) },
            onDismiss = {
                confirmingDeleteTodo = null
                openedSwipeTodoId = null
            },
        )
    }
}

@Composable
private fun RecordsTodoSwipeRow(
    item: Entry,
    today: LocalDate,
    pendingCompleted: Boolean?,
    revealed: Boolean,
    deleting: Boolean,
    onRevealChange: (Boolean) -> Unit,
    onToggleComplete: () -> Unit,
    onClick: () -> Unit,
    onEdit: () -> Unit,
    onRequestDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SwipeableTodoRowCard(
        item = item,
        today = today,
        displayCompleted = pendingCompleted ?: item.flag,
        revealed = revealed,
        deleting = deleting,
        onRevealChange = onRevealChange,
        onToggleComplete = onToggleComplete,
        onClick = onClick,
        onEdit = onEdit,
        onRequestDelete = onRequestDelete,
        modifier = modifier,
        dayEventCount = 0,
        toggleEnabled = pendingCompleted == null,
    )
}

@Composable
private fun LegacyEventUnifiedRow(
    item: Entry,
    onComplete: () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val hc = hcColors
    val shape = RoundedCornerShape(22.dp)
    val noteLine = remember(item.body) { item.body.lineSequence().map(String::trim).firstOrNull(String::isNotEmpty).orEmpty() }
    val timeSummary = remember(item.day, item.tag, item.parent, item.flag) {
        listOfNotNull(
            item.day.ifBlank { null },
            item.formatEventTimeSummary().ifBlank { null },
        ).joinToString(" · ")
    }
    val location = remember(item.parent) { item.eventLocation() }
    val reminderText = remember(item.kind, item.reminder, item.tag) { reminderLabel(item).orEmpty() }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .systemMaterial(colors.surface, 0.94f, 22.dp)
            .border(0.5.dp, hc.separator, shape)
            .actionFeedback(label = "查看日程 ${item.title}", action = onClick)
            .padding(start = 6.dp, end = 16.dp, top = 13.dp, bottom = 13.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            TodoCheckCircle(
                checked = false,
                ringColor = hc.brand,
                contentDesc = "完成 ${item.title}",
                onToggle = onComplete,
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Text(
                    text = item.title,
                    fontSize = 16.sp,
                    lineHeight = 22.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (noteLine.isNotEmpty()) {
                    Text(
                        text = noteLine,
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (timeSummary.isNotEmpty()) {
                    Text(
                        text = timeSummary,
                        fontSize = 12.5.sp,
                        lineHeight = 18.sp,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (location.isNotEmpty() || reminderText.isNotEmpty()) {
                    val metaTint = colors.onSurfaceVariant.copy(alpha = 0.88f)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (location.isNotEmpty()) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.weight(1f, fill = false),
                            ) {
                                Icon(AppIcons.LocationOn, contentDescription = null, modifier = Modifier.size(13.dp), tint = metaTint)
                                Text(
                                    text = location,
                                    fontSize = 12.sp,
                                    lineHeight = 16.sp,
                                    color = metaTint,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        if (reminderText.isNotEmpty()) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(AppIcons.NotificationsNone, contentDescription = null, modifier = Modifier.size(13.dp), tint = metaTint)
                                Text(
                                    text = reminderText,
                                    fontSize = 12.sp,
                                    lineHeight = 16.sp,
                                    color = metaTint,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

fun parseCents(value: String): Long? {
    val trimmed = value.trim()
    return if (trimmed.matches(Regex("\\d{1,9}(?:\\.\\d{1,2})?"))) {
        BigDecimal(trimmed).movePointRight(2).longValueExact().takeIf { it > 0 }
    } else null
}

@Composable
fun EntryScreen(
    kind: Kind,
    existing: Entry?,
    snapshot: Snapshot,
    model: WorkbenchModel,
    nav: NavController,
    initialDay: String,
    initialStart: String = "",
    initialEnd: String = "",
) {
    val defaultDate = LocalDate.now().toString()
    val key = existing?.id
    val bodyLimit = if (kind == Kind.JOURNAL) journalBodyLimit(existing?.body) else CHAT_TEXT_MAX_CHARS
    val existingMeta = remember(existing) { existing?.eventMeta() ?: EventMeta() }
    val normalizedInitialStart = remember(initialStart) { normalizeClockString(initialStart).orEmpty() }
    val normalizedInitialEnd = remember(initialEnd) { normalizeClockString(initialEnd, allowDayEnd = true).orEmpty() }
    var title by rememberSaveable(key) { mutableStateOf(existing?.title.orEmpty()) }
    var body by rememberSaveable(key) { mutableStateOf(existing?.body.orEmpty()) }
    var day by rememberSaveable(key, initialDay) {
        mutableStateOf(existing?.day ?: initialDay.ifEmpty { if (kind in setOf(Kind.EVENT, Kind.FINANCE, Kind.JOURNAL)) defaultDate else "" })
    }
    var tag by rememberSaveable(key, normalizedInitialStart) {
        mutableStateOf(
            existing?.tag ?: when (kind) {
                Kind.EVENT -> normalizedInitialStart
                Kind.MEMORY -> MemoryType.PROFILE.name
                Kind.TASK -> TaskStatus.OPEN.name
                Kind.FINANCE -> "支出"
                else -> ""
            },
        )
    }
    var eventModeName by rememberSaveable(key, normalizedInitialStart) {
        val initMode = when {
            kind != Kind.EVENT -> EventTimeMode.ALL_DAY
            existing != null -> existing.eventTimeMode()
            normalizedInitialStart.isNotEmpty() -> EventTimeMode.TIMED
            else -> EventTimeMode.ALL_DAY
        }
        mutableStateOf(initMode.name)
    }
    val eventMode = EventTimeMode.entries.firstOrNull { it.name == eventModeName } ?: EventTimeMode.ALL_DAY
    var eventEndTime by rememberSaveable(key, normalizedInitialEnd) {
        mutableStateOf(
            when {
                existing != null -> existingMeta.endTime
                normalizedInitialEnd.isNotEmpty() -> normalizedInitialEnd
                normalizedInitialStart.isNotEmpty() -> defaultEndTimeForStart(normalizedInitialStart)
                else -> ""
            },
        )
    }
    var eventLocation by rememberSaveable(key) { mutableStateOf(existingMeta.location) }
    var amount by rememberSaveable(key) { mutableStateOf(existing?.amount?.let { BigDecimal.valueOf(it, 2).toPlainString() }.orEmpty()) }
    var category by rememberSaveable(key) { mutableStateOf(existing?.financeCategory() ?: financeCategoriesFor("支出").first()) }
    var accountId by rememberSaveable(key) { mutableStateOf(existing?.parent.orEmpty()) }
    var shared by rememberSaveable(key) { mutableStateOf(existing?.flag ?: false) }
    var reminder by rememberSaveable(key) { mutableStateOf(existing?.reminder.orEmpty()) }
    var todoDetailsTag by rememberSaveable(key, normalizedInitialStart, normalizedInitialEnd) {
        mutableStateOf(
            existing?.takeIf { it.kind == Kind.TODO }?.tag
                ?: if (kind == Kind.TODO && normalizedInitialStart.isNotEmpty()) {
                    TodoDetails(dueTime = normalizedInitialStart, endTime = normalizedInitialEnd).encode()
                } else "",
        )
    }
    val todoDetails = remember(todoDetailsTag) { TodoDetails.decode(todoDetailsTag) }
    var deleting by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val cents = parseCents(amount)
    val eventStartValid = kind != Kind.EVENT || eventMode != EventTimeMode.TIMED || parseClockMinutes(tag) != null
    val valid = !saving && title.isNotBlank() && (kind != Kind.FINANCE || cents != null) && eventStartValid
    val status = existing?.let { TaskStatus.read(it.tag) }
    val effectiveEventTag = if (kind == Kind.EVENT) {
        if (eventMode == EventTimeMode.TIMED) normalizeClockString(tag).orEmpty() else ""
    } else if (kind == Kind.TODO) {
        val details = if (day.isEmpty()) todoDetails.withoutDateSchedule() else todoDetails
        details.encode().ifEmpty { if (existing?.tag?.startsWith("todo.v1:") == true) "todo.v1:{}" else "" }
    } else tag
    val effectiveEventParent = if (kind == Kind.EVENT) {
        EventMeta(
            endTime = if (eventMode == EventTimeMode.TIMED) eventEndTime else "",
            location = eventLocation,
            timeMode = eventMode,
        ).encode()
    } else if (kind == Kind.FINANCE) accountId else existing?.parent.orEmpty()
    val originalMemory = remember(key, kind) { existing?.takeIf { kind == Kind.MEMORY } }
    var consent by remember(key, kind) {
        mutableStateOf(originalMemory?.takeIf(Entry::canShareMemory)?.let(snapshot::memoryConsent))
    }
    val effectiveFlag = when (kind) {
        Kind.MEMORY -> false
        Kind.EVENT -> eventMode == EventTimeMode.ALL_DAY
        else -> shared
    }
    val savedReminder = when {
        kind == Kind.FINANCE -> category
        day.isEmpty() || kind == Kind.EVENT && effectiveEventTag.isEmpty() -> ""
        kind == Kind.TODO && todoReminderLead(reminder) != null && todoDetails.dueTime.isEmpty() -> ""
        else -> reminder
    }
    val edited = (existing ?: remember(kind) { Entry(kind, "") }).copy(
        title = title,
        body = body,
        day = day,
        tag = if (kind == Kind.TASK && status != null) status.name else effectiveEventTag,
        parent = effectiveEventParent,
        amount = cents ?: 0,
        flag = effectiveFlag,
        reminder = savedReminder,
    )
    val draft = if (kind == Kind.MEMORY) edited.copy(flag = consent?.matches(edited, snapshot) == true) else edited
    val submit = {
        if (!saving) {
            saving = true
            val editor = nav.currentBackStackEntry
            model.save(draft, originalMemory, consent) { success ->
                saving = false
                if (success && nav.currentBackStackEntry == editor) nav.popBackStack()
            }
        }
    }
    Box(Modifier.fillMaxSize()) {
        Page(if (existing == null) "新建${kind.title}" else "${kind.title}详情", back = { nav.popBackStack() }, trailing = {
            if (existing != null) ActionIcon(onClick = { deleting = true }) { Icon(AppIcons.DeleteOutline, "删除${kind.title}") }
            LinkButton(onClick = { submit() }, enabled = valid) { Text("保存") }
        }) {
        OutlinedTextField(title, { title = it.take(120) }, Modifier.fillMaxWidth(), label = { Text("标题") }, singleLine = true)
        if (kind == Kind.TODO) {
            if (existing != null) Panel {
                SettingsSwitch("已完成", "完成后暂停此待办的提醒。", shared) { shared = it }
            }
            val tomorrow = LocalDate.parse(defaultDate).plusDays(1).toString()
            ScrollChips(listOf("未定日期", "今天", "明天"), when (day) {
                "" -> "未定日期"
                defaultDate -> "今天"
                tomorrow -> "明天"
                else -> ""
            }) { label ->
                day = when (label) {
                    "今天" -> defaultDate
                    "明天" -> tomorrow
                    else -> ""
                }
                if (day.isEmpty()) {
                    reminder = ""
                    todoDetailsTag = todoDetails.withoutDateSchedule().encode()
                }
            }
        }
        if (kind in setOf(Kind.EVENT, Kind.TODO, Kind.TASK, Kind.FINANCE, Kind.JOURNAL)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.weight(1f)) { DateButton(day.takeIf { it.isNotEmpty() }?.let(LocalDate::parse), { day = it.toString() }) }
                if (day.isNotEmpty() && kind == Kind.TASK) LinkButton(onClick = { day = ""; reminder = "" }) { Text("清除日期") }
            }
        }
        if (kind == Kind.EVENT) {
            SectionTitle("时间安排")
            ScrollChips(EventTimeMode.entries.map { it.label }, eventMode.label) { label ->
                val nextMode = EventTimeMode.entries.first { it.label == label }
                eventModeName = nextMode.name
                when (nextMode) {
                    EventTimeMode.TIMED -> {
                        if (parseClockMinutes(tag) == null) {
                            tag = "09:00"
                            if (eventEndTime.isBlank()) eventEndTime = "10:00"
                        }
                    }
                    EventTimeMode.ALL_DAY, EventTimeMode.UNTIMED -> {
                        reminder = ""
                    }
                }
            }
            if (eventMode == EventTimeMode.TIMED) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.weight(1f)) {
                        TimeButton(
                            value = tag,
                            onChange = { nextStart ->
                                tag = nextStart
                                if (nextStart.isNotEmpty() && eventEndTime.isEmpty()) {
                                    eventEndTime = defaultEndTimeForStart(nextStart)
                                }
                            },
                            emptyLabel = "开始时间",
                            clearLabel = null,
                            fillWidth = true,
                        )
                    }
                    Muted("—")
                    Box(Modifier.weight(1f)) {
                        TimeButton(
                            value = eventEndTime,
                            onChange = { eventEndTime = it },
                            emptyLabel = "结束时间",
                            clearLabel = null,
                            fillWidth = true,
                        )
                    }
                }
                val startMin = parseClockMinutes(tag)
                val endMin = parseClockMinutes(eventEndTime, allowDayEnd = true)
                if (startMin != null && endMin != null && endMin <= startMin) {
                    Muted("结束时间早于开始时间，将在 24h 时间表中按跨午夜续段显示至次日 $eventEndTime。", small = true)
                }
                if (eventEndTime.isNotEmpty()) {
                    LinkButton(onClick = { eventEndTime = "" }, contentPadding = PaddingValues(horizontal = 4.dp)) {
                        Text("清除结束时间", fontSize = 12.sp)
                    }
                }
            }
            OutlinedTextField(
                value = eventLocation,
                onValueChange = { eventLocation = it.take(100) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("地点（可选）") },
                leadingIcon = { Icon(AppIcons.LocationOn, null, Modifier.size(18.dp)) },
                singleLine = true,
            )
        }
        if (kind == Kind.TODO) {
            TodoDetailsEditor(todoDetails, day.isNotEmpty(), !saving) { todoDetailsTag = it.encode() }
        }
        if (kind.supportsReminders()) ReminderEditor(draft, !saving, { reminder = it }) { nav.navigate("reminder-settings") }
        if (kind == Kind.FINANCE) {
            ScrollChips(listOf("支出", "收入"), tag) { nextType ->
                tag = nextType
                val allowed = financeCategoriesFor(nextType)
                if (category !in allowed) category = allowed.first()
            }
            OutlinedTextField(amount, { amount = it.take(12) }, Modifier.fillMaxWidth(), label = { Text("金额（元）") }, singleLine = true,
                isError = amount.isNotEmpty() && cents == null, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
            SectionTitle("分类")
            val categoryChoices = (financeCategoriesFor(tag) + category).filter { it.isNotBlank() }.distinct()
            ScrollChips(categoryChoices, category) { category = it }
            val accounts = remember(snapshot, accountId) { snapshot.selectableAccounts(accountId) }
            SectionTitle("账户", "管理账户") { nav.navigate("finance-accounts") }
            val accountLabels = listOf("不指定") + accounts.map { if (it.flag) "${it.title}（已归档）" else it.title }
            val selectedAccountLabel = accounts.firstOrNull { it.id == accountId }?.let {
                if (it.flag) "${it.title}（已归档）" else it.title
            } ?: "不指定"
            ScrollChips(accountLabels, selectedAccountLabel) { chosen ->
                accountId = if (chosen == "不指定") "" else accounts.firstOrNull {
                    (if (it.flag) "${it.title}（已归档）" else it.title) == chosen
                }?.id.orEmpty()
            }
        }
        if (kind == Kind.MEMORY) {
            SectionTitle("记忆类别")
            ScrollChips(MemoryType.entries.map { it.label }, MemoryType.entries.firstOrNull { it.name == tag }?.label.orEmpty()) { label ->
                tag = MemoryType.entries.first { it.label == label }.name
            }
        }
        OutlinedTextField(body, { body = it.take(bodyLimit) }, Modifier.fillMaxWidth(), label = { Text(when (kind) {
            Kind.MEMORY -> "记忆内容"
            Kind.JOURNAL -> "日记正文"
            else -> "备注"
        }) }, minLines = if (kind == Kind.JOURNAL) 7 else 3, maxLines = if (kind == Kind.JOURNAL) 12 else Int.MAX_VALUE)
        if (kind == Kind.EVENT && existing != null) SystemCalendarAction(existing, model)
        if (kind == Kind.MEMORY) Panel {
            val restricted = remember(title, body) { memoryShareRestricted(title, body) }
            val scope = snapshot.memoryConsent(draft)
            var confirmMemoryShare by remember(scope) { mutableStateOf(false) }
            val detail = when {
                restricted -> "含凭据、验证码或证件等敏感标记，不能授权给 API 模型。"
                title.isBlank() -> "请先填写标题和需要分享的内容。"
                !draft.flag && (consent != null || originalMemory?.flag == true) ->
                    "保存后不再共享。如需分享修改后的内容，请重新授权。"
                draft.flag && snapshot.option("remote_memory") != "on" ->
                    "已勾选。数据与隐私中的总开关目前关闭。"
                else -> "只授权当前标题、正文和类别。修改内容后需重新确认。"
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f)) {
                    Text("允许分享给 API 模型", fontWeight = FontWeight.SemiBold)
                    Muted(detail, small = true)
                }
                HcSwitch(
                    checked = draft.flag,
                    enabled = !restricted && title.isNotBlank() && !saving,
                    onCheckedChange = { next ->
                        if (next) confirmMemoryShare = true else consent = null
                    },
                )
            }
            if (confirmMemoryShare) {
                PermissionModalDialog(
                    spec = AppPermissionModals.singleMemoryApiShare(title),
                    onConfirm = {
                        confirmMemoryShare = false
                        consent = scope
                    },
                    onDismiss = { confirmMemoryShare = false },
                )
            }
            if (existing != null) {
                Muted("来源 · ${snapshot.memorySourceLabel(existing)}")
                SectionTitle("更新记录")
                snapshot[Kind.AUDIT].filter { it.parent == existing.id }.forEach { Muted("${it.title} · ${formatTime(it.createdAt)}", small = true) }
            }
        }
        if (kind == Kind.TASK && status != null) {
            Panel {
                SectionTitle("状态 · ${status.label}")
                Muted(if (existing.parent.isBlank()) "来源 · 手动创建" else "来源 · 鲸鱼娘建议，经你确认", small = true)
                ScrollChips(taskTransitions(status).map { it.label }, "") { label ->
                    model.taskStatus(existing.id, TaskStatus.entries.first { it.label == label })
                }
            }
            Panel {
                SectionTitle("执行记录")
                snapshot[Kind.AUDIT].filter { it.parent == existing.id }.forEach { record ->
                    Muted(listOf(record.title, record.body, formatTime(record.createdAt)).filter { it.isNotEmpty() }.joinToString(" · "))
                }
            }
        }
        if (kind == Kind.TODO && existing != null) {
            Spacer(Modifier.height(76.dp))
        }
    }
        if (kind == Kind.TODO && existing != null) {
            val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
            val animate = ValueAnimator.areAnimatorsEnabled()
            AnimatedVisibility(
                visible = !imeVisible,
                modifier = Modifier.align(Alignment.BottomCenter),
                enter = if (animate) fadeIn(tween(150)) else EnterTransition.None,
                exit = if (animate) fadeOut(tween(120)) else ExitTransition.None,
            ) {
                val colors = MaterialTheme.colorScheme
                val dark = LocalDark.current
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(
                                    Color.Transparent,
                                    colors.background.copy(alpha = 0.88f),
                                    colors.background,
                                ),
                            ),
                        )
                        .navigationBarsPadding()
                        .padding(top = 12.dp, bottom = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Surface(
                        onClick = { deleting = true },
                        enabled = !saving,
                        shape = RoundedCornerShape(22.dp),
                        color = if (dark) colors.surfaceContainerHigh else colors.surface,
                        border = BorderStroke(1.dp, colors.error.copy(alpha = if (dark) 0.42f else 0.25f)),
                        shadowElevation = 4.dp,
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Icon(
                                AppIcons.DeleteOutline,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                                tint = colors.error,
                            )
                            Text(
                                text = "删除",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                color = colors.error,
                            )
                        }
                    }
                }
            }
        }
    }
    if (deleting && existing != null) {
        if (kind == Kind.TODO) {
            TodoDeleteConfirmDialog(
                item = existing,
                onConfirm = {
                    model.delete(existing)
                    model.notify("已删除「${existing.title.ifBlank { "未命名待办" }}」")
                    deleting = false
                    nav.popBackStack()
                },
                onDismiss = { deleting = false },
            )
        } else {
            ConfirmDelete(existing, { deleting = false }) {
                model.delete(existing)
                deleting = false
                nav.popBackStack()
            }
        }
    }
}

@Composable
private fun SystemCalendarAction(event: Entry, model: WorkbenchModel) {
    val context = LocalContext.current
    OutlineButton(onClick = {
        val day = LocalDate.parse(event.day)
        val asDate = event.eventTimeMode() != EventTimeMode.TIMED
        val startTime = if (asDate) LocalTime.MIDNIGHT else (runCatching { LocalTime.parse(event.tag) }.getOrNull() ?: LocalTime.of(9, 0))
        val zone = if (asDate) java.time.ZoneOffset.UTC else java.time.ZoneId.systemDefault()
        val begin = day.atTime(startTime).atZone(zone)
        val end = if (asDate) {
            begin.plusDays(1)
        } else {
            val endMin = parseClockMinutes(event.eventEndTime(), allowDayEnd = true)
            val startMin = startTime.hour * 60 + startTime.minute
            when {
                endMin == null -> begin.plusHours(1)
                endMin >= TIMELINE_DAY_MINUTES -> day.plusDays(1).atStartOfDay(zone)
                endMin <= startMin -> day.plusDays(1).atTime(LocalTime.of(endMin / 60, endMin % 60)).atZone(zone)
                else -> day.atTime(LocalTime.of(endMin / 60, endMin % 60)).atZone(zone)
            }
        }
        val intent = Intent(Intent.ACTION_INSERT).setData(CalendarContract.Events.CONTENT_URI)
            .putExtra(CalendarContract.Events.TITLE, event.title)
            .putExtra(CalendarContract.Events.DESCRIPTION, event.body)
            .putExtra(CalendarContract.Events.EVENT_LOCATION, event.eventLocation())
            .putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, asDate)
            .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, begin.toInstant().toEpochMilli())
            .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, end.toInstant().toEpochMilli())
        runCatching { context.startActivity(intent) }.onFailure { model.notify("当前设备没有可打开的日历应用。") }
    }) { Text("添加到系统日历") }
}

@Composable
fun ConfirmDelete(item: Entry, dismiss: () -> Unit, delete: () -> Unit) {
    AlertDialog(onDismissRequest = dismiss, title = { Text("删除${item.kind.title}？") }, text = { Text(item.title) },
        confirmButton = { LinkButton(onClick = delete) { Text("删除", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { LinkButton(onClick = dismiss) { Text("取消") } })
}

@Composable
fun DateButton(value: LocalDate?, onChange: (LocalDate) -> Unit) {
    val context = LocalContext.current
    OutlineButton(modifier = Modifier.fillMaxWidth(), onClick = {
        val date = value ?: LocalDate.now()
        DatePickerDialog(context, { _, year, month, day -> onChange(LocalDate.of(year, month + 1, day)) }, date.year, date.monthValue - 1, date.dayOfMonth).show()
    }) {
        Icon(AppIcons.CalendarToday, null, Modifier.size(16.dp))
        Spacer(Modifier.width(7.dp))
        Text(value?.format(monthDay) ?: "选择日期")
    }
}

@Composable
fun TimeButton(
    value: String,
    onChange: (String) -> Unit,
    emptyLabel: String = "全天 · 选择时间",
    clearLabel: String? = "全天",
    enabled: Boolean = true,
    fillWidth: Boolean = false,
) {
    val context = LocalContext.current
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlineButton(
            modifier = if (fillWidth) Modifier.fillMaxWidth() else Modifier,
            enabled = enabled,
            onClick = {
                val time = value.takeIf { it.isNotBlank() }?.let { runCatching { LocalTime.parse(it) }.getOrNull() } ?: LocalTime.of(9, 0)
                TimePickerDialog(context, { _, hour, minute -> onChange(LocalTime.of(hour, minute).format(hm)) }, time.hour, time.minute, true).show()
            },
        ) {
            Icon(AppIcons.Schedule, null, Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(value.ifEmpty { emptyLabel }, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (value.isNotEmpty() && clearLabel != null) LinkButton(onClick = { onChange("") }, enabled = enabled) { Text(clearLabel) }
    }
}
