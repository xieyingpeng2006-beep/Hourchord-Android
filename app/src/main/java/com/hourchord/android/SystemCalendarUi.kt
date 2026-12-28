package com.hourchord.android

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.navigation.NavController
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

const val SYSTEM_CALENDAR_ROUTE = "system-calendar"

private enum class CalendarViewScope {
    DEFAULT_RANGE,
    UPCOMING,
    THIS_MONTH,
    BY_MONTH,
}

private enum class CalendarKindFilter(val label: String) {
    ALL("全部"),
    EVENT("日程"),
    TODO("待办"),
}

private sealed interface CalendarScreenState {
    data object Loading : CalendarScreenState
    data object PermissionRequired : CalendarScreenState
    data object Unlinked : CalendarScreenState
    data object MissingSource : CalendarScreenState
    data object Unavailable : CalendarScreenState
    data class Ready(val read: SystemCalendarRead) : CalendarScreenState
}

private val calendarDayLabel = DateTimeFormatter.ofPattern("M月d日")
private val calendarFullDayLabel = DateTimeFormatter.ofPattern("yyyy年M月d日")
private val calendarMonthLabel = DateTimeFormatter.ofPattern("yyyy年M月")
private val calendarClockLabel = DateTimeFormatter.ofPattern("HH:mm")

@Volatile
internal var cachedSystemCalendarState: Pair<String, SystemCalendarRead>? = null

@Composable
fun SystemCalendarScreen(snapshot: Snapshot, model: WorkbenchModel, nav: NavController) {
    val context = LocalContext.current
    val reader = remember(context) { SystemCalendarReader(context) }
    val savedSource = snapshot.option(SYSTEM_CALENDAR_OPTION)
    val readAll = snapshot.systemCalendarReadAll()
    val legacy = SystemCalendarKey.decode(savedSource)
    val connected = savedSource == SYSTEM_CALENDAR_ALL || legacy != null
    var changeTarget by remember { mutableStateOf<String?>(null) }
    var foreground by remember { mutableStateOf(false) }
    var generation by remember { mutableIntStateOf(0) }
    var scopeName by rememberSaveable { mutableStateOf(CalendarViewScope.DEFAULT_RANGE.name) }
    var kindFilterName by rememberSaveable { mutableStateOf(CalendarKindFilter.ALL.name) }
    var groupModeName by rememberSaveable { mutableStateOf(CalendarGroupMode.BY_MONTH.name) }
    var monthText by rememberSaveable { mutableStateOf(YearMonth.now().toString()) }
    var query by rememberSaveable { mutableStateOf("") }
    var viewingItem by remember(savedSource, foreground) { mutableStateOf<SourcedCalendarOccurrence?>(null) }
    var showRangeBubble by remember { mutableStateOf(false) }
    var bubbleFromToggle by remember { mutableStateOf(false) }
    var showPermissionModal by remember { mutableStateOf(false) }
    var permissionModalForSettings by remember { mutableStateOf(false) }

    val today = LocalDate.now()
    val currentMonth = YearMonth.from(today)
    val zone = ZoneId.systemDefault()
    val scope = CalendarViewScope.entries.firstOrNull { it.name == scopeName } ?: CalendarViewScope.DEFAULT_RANGE
    val kindFilter = CalendarKindFilter.entries.firstOrNull { it.name == kindFilterName } ?: CalendarKindFilter.ALL
    val groupMode = CalendarGroupMode.entries.firstOrNull { it.name == groupModeName } ?: CalendarGroupMode.BY_MONTH
    val selectedMonth = runCatching { YearMonth.parse(monthText) }.getOrDefault(currentMonth)
    val queryRange = remember(scope, readAll, selectedMonth, today, zone) {
        when (scope) {
            CalendarViewScope.DEFAULT_RANGE ->
                if (readAll) CalendarReadRange.full(today, zone) else CalendarReadRange.halfYear(today, zone)
            CalendarViewScope.UPCOMING -> CalendarReadRange.upcoming(today, zone, readAll = readAll)
            CalendarViewScope.THIS_MONTH -> CalendarReadRange.month(currentMonth, zone)
            CalendarViewScope.BY_MONTH -> CalendarReadRange.month(selectedMonth, zone)
        }
    }
    val cleanQuery = query.trim()
    val cacheKey = "$savedSource|$readAll|$scopeName|${queryRange.startDay}|${queryRange.endExclusive}|${queryRange.zone.id}|$cleanQuery"
    // 保留上次已授权缓存避免进出页面/刷新时先白屏塌陷再撑开跳屏；未连接或撤权时立即清空
    var state by remember {
        val hit = if (connected && context.hasCalendarReadPermission()) {
            cachedSystemCalendarState?.takeIf { it.first == cacheKey }?.second
        } else {
            cachedSystemCalendarState = null
            null
        }
        mutableStateOf<CalendarScreenState>(
            when {
                !connected -> CalendarScreenState.Unlinked
                !context.hasCalendarReadPermission() -> CalendarScreenState.PermissionRequired
                hit != null -> CalendarScreenState.Ready(hit)
                else -> CalendarScreenState.Loading
            },
        )
    }
    var loadedQuery by remember { mutableStateOf(if (state is CalendarScreenState.Ready) cleanQuery else "") }

    LifecycleResumeEffect(Unit) {
        foreground = true
        generation++
        onPauseOrDispose { foreground = false }
    }
    LaunchedEffect(changeTarget, savedSource) {
        if (changeTarget == savedSource) changeTarget = null
    }

    val setConnected: (Boolean) -> Unit = { enabled ->
        changeTarget = if (enabled) SYSTEM_CALENDAR_ALL else ""
        model.setSystemCalendar(enabled) { saved ->
            if (!saved) changeTarget = null
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            setConnected(true)
        } else {
            permissionModalForSettings = true
            showPermissionModal = true
        }
        generation++
    }
    val connect = {
        if (context.hasCalendarReadPermission()) {
            setConnected(true)
        } else {
            permissionModalForSettings = false
            showPermissionModal = true
        }
    }
    val requestSettingsModal = {
        permissionModalForSettings = true
        showPermissionModal = true
    }

    LaunchedEffect(foreground, savedSource, readAll, queryRange, scope, changeTarget, generation, cleanQuery) {
        if (!foreground || changeTarget != null) return@LaunchedEffect
        if (cleanQuery != loadedQuery && state is CalendarScreenState.Ready) delay(300)
        val nextState = when {
            !connected -> {
                cachedSystemCalendarState = null
                CalendarScreenState.Unlinked
            }
            !context.hasCalendarReadPermission() -> {
                cachedSystemCalendarState = null
                CalendarScreenState.PermissionRequired
            }
            else -> try {
                reader.readRange(
                    key = legacy,
                    window = queryRange,
                    includeOutOfWindowSingles = scope == CalendarViewScope.DEFAULT_RANGE && readAll,
                    query = cleanQuery,
                )?.let { read ->
                    cachedSystemCalendarState = cacheKey to read
                    CalendarScreenState.Ready(read)
                } ?: run {
                    cachedSystemCalendarState = null
                    CalendarScreenState.MissingSource
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: SecurityException) {
                cachedSystemCalendarState = null
                CalendarScreenState.PermissionRequired
            } catch (_: Exception) {
                CalendarScreenState.Unavailable
            }
        }
        state = nextState
        loadedQuery = cleanQuery
    }

    val subtitleText = if (readAll) "Android 日历与待办 · 全部范围（只读）" else "Android 日历与待办 · 默认前后各 6 个月（只读）"
    ListPage("系统日历", subtitleText, back = { nav.popBackStack() }, trailing = {
        if (state is CalendarScreenState.Ready) {
            ActionIcon(onClick = { generation++ }) { Icon(AppIcons.Refresh, "刷新系统日历") }
        }
        if (state == CalendarScreenState.Loading && connected && changeTarget == null) {
            ActionIcon(onClick = { setConnected(false) }) { Icon(AppIcons.LinkOff, "断开系统日历") }
        }
    }) {
        when (val value = state) {
            CalendarScreenState.Loading -> item {
                if (foreground) Panel {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                        Text(
                            when {
                                changeTarget != null -> "正在更新日历连接…"
                                readAll -> "正在读取全部系统日历与待办…"
                                else -> "正在读取前后 6 个月日程与待办…"
                            },
                        )
                    }
                }
            }
            CalendarScreenState.Unlinked, CalendarScreenState.PermissionRequired -> item {
                Panel {
                    Glyph(AppIcons.CalendarToday, size = 44)
                    Text(if (connected) "系统日历读取权限不可用" else "Android 日历", fontWeight = FontWeight.Bold)
                    Muted("一次连接手机系统中可见的全部本地与账号日历及待办，默认读取今天起前后各 6 个月，也可随时切换为全部读取。")
                    PrimaryButton(onClick = connect) { Text(if (connected) "重新授权并连接全部" else "连接 Android 日历") }
                    LinkButton(
                        onClick = requestSettingsModal,
                        contentPadding = PaddingValues(start = 0.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
                    ) { Text("管理系统权限") }
                    if (connected) {
                        LinkButton(
                            onClick = { setConnected(false) },
                            contentPadding = PaddingValues(start = 0.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
                        ) { Text("断开连接") }
                    }
                }
            }
            CalendarScreenState.MissingSource -> item {
                Empty(
                    AppIcons.EventBusy,
                    "旧版选择的日历已不可用",
                    "可连接 Android 系统中当前可见的所有日历与待办。",
                    "连接全部系统日历",
                    connect,
                )
                LinkButton(
                    onClick = { setConnected(false) },
                    contentPadding = PaddingValues(start = 0.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
                ) { Text("断开连接") }
            }
            CalendarScreenState.Unavailable -> item {
                Empty(AppIcons.EventBusy, "暂时无法读取系统日历", "可重试或在系统日历中检查账号。", "重试") { generation++ }
                if (connected) {
                    LinkButton(
                        onClick = { setConnected(false) },
                        contentPadding = PaddingValues(start = 0.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
                    ) { Text("断开连接") }
                }
            }
            is CalendarScreenState.Ready -> {
                val searching = cleanQuery != loadedQuery
                val allLoaded = if (searching) emptyList() else value.read.occurrences
                val eventCount = allLoaded.count { it.event.entryKind == CalendarEntryKind.EVENT }
                val todoCount = allLoaded.count { it.event.entryKind == CalendarEntryKind.TODO }
                val visible = when (kindFilter) {
                    CalendarKindFilter.ALL -> allLoaded
                    CalendarKindFilter.EVENT -> allLoaded.filter { it.event.entryKind == CalendarEntryKind.EVENT }
                    CalendarKindFilter.TODO -> allLoaded.filter { it.event.entryKind == CalendarEntryKind.TODO }
                }
                val grouped = groupCalendarOccurrences(visible, groupMode, today, zone)
                item {
                    Panel {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Glyph(AppIcons.CalendarToday, size = 38)
                            Column(Modifier.weight(1f)) {
                                Text("Android 日历", fontWeight = FontWeight.Bold)
                                val subtitle = if (legacy != null) "旧版来源 · ${value.read.sources.single().label}"
                                else "已连接 · ${value.read.sources.size} 个可读取日历"
                                Muted(subtitle, small = true)
                            }
                            ActionIcon(onClick = requestSettingsModal) {
                                Icon(AppIcons.Settings, "管理系统权限")
                            }
                        }
                        if (value.read.sources.isNotEmpty() && legacy == null) {
                            Muted(
                                "来源：${value.read.sources.joinToString("、") { it.label }}",
                                small = true,
                            )
                        }
                        HcInsetDivider()
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text("读取全部日程与待办", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                                    Box {
                                        ActionIcon(
                                            onClick = {
                                                bubbleFromToggle = false
                                                showRangeBubble = !showRangeBubble
                                            },
                                            modifier = Modifier.size(32.dp),
                                        ) {
                                            Icon(
                                                AppIcons.Info,
                                                "读取范围说明",
                                                modifier = Modifier.size(16.dp),
                                                tint = MaterialTheme.colorScheme.primary,
                                            )
                                        }
                                        AnchorBubbleTooltip(
                                            expanded = showRangeBubble,
                                            title = if (readAll) "当前：读取全部范围" else "默认：前后各 6 个月",
                                            message = if (bubbleFromToggle && readAll) {
                                                "已切换为「全部读取」，将载入系统日历中的全部历史与远期日程和待办。如条数较多，可随时关闭开关切回前后各 6 个月。"
                                            } else {
                                                "默认仅读取今天起前 6 个月至后 6 个月内的日程与待办，聚焦近期安排且加载更快。\n开启「读取全部」后将读取完整历史与远期记录（多年积累较多时加载可能稍慢）。"
                                            },
                                            onDismiss = { showRangeBubble = false },
                                            actionLabel = if (readAll) "恢复前后6个月" else "开启全部读取",
                                            onAction = {
                                                bubbleFromToggle = false
                                                model.setSystemCalendarReadAll(!readAll)
                                            },
                                        )
                                    }
                                }
                                Muted(
                                    if (readAll) "已开启全部读取 · 含历史与远期记录"
                                    else "默认仅读今天起前后各 6 个月",
                                    small = true,
                                )
                            }
                            HcSwitch(
                                checked = readAll,
                                onCheckedChange = { checked ->
                                    model.setSystemCalendarReadAll(checked)
                                    if (checked) {
                                        bubbleFromToggle = true
                                        showRangeBubble = true
                                    } else {
                                        showRangeBubble = false
                                    }
                                },
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (legacy != null) PrimaryButton(onClick = connect) { Text("连接全部系统日历") }
                            LinkButton(
                                onClick = { setConnected(false) },
                                contentPadding = PaddingValues(start = 0.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
                            ) { Text("断开连接") }
                        }
                    }
                }
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(
                            value = query,
                            onValueChange = { query = it.take(120) },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            label = { Text("搜索标题、地点、备注或来源") },
                            leadingIcon = { Icon(AppIcons.Search, null) },
                            trailingIcon = {
                                if (query.isNotEmpty()) {
                                    ActionIcon(onClick = { query = "" }) { Icon(AppIcons.Close, "清空搜索") }
                                }
                            },
                        )
                        val scopeLabels = listOf(
                            CalendarViewScope.DEFAULT_RANGE to if (readAll) "全部时段" else "前后6个月",
                            CalendarViewScope.UPCOMING to "即将到来",
                            CalendarViewScope.THIS_MONTH to "本月",
                            CalendarViewScope.BY_MONTH to "按月浏览",
                        )
                        ScrollChips(
                            labels = scopeLabels.map { it.second },
                            selected = scopeLabels.first { it.first == scope }.second,
                        ) { picked ->
                            scopeName = scopeLabels.first { it.second == picked }.first.name
                        }
                        val kindChipLabels = listOf(
                            CalendarKindFilter.ALL to "全部 (${allLoaded.size})",
                            CalendarKindFilter.EVENT to "日程 ($eventCount)",
                            CalendarKindFilter.TODO to "待办 ($todoCount)",
                        )
                        ScrollChips(
                            labels = kindChipLabels.map { it.second },
                            selected = kindChipLabels.first { it.first == kindFilter }.second,
                        ) { picked ->
                            kindFilterName = kindChipLabels.first { it.second == picked }.first.name
                        }
                        if (scope == CalendarViewScope.BY_MONTH) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                ActionIcon(onClick = { monthText = selectedMonth.minusMonths(1).toString() }) {
                                    Icon(AppIcons.ChevronLeft, "上一月")
                                }
                                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(selectedMonth.format(calendarMonthLabel), fontWeight = FontWeight.SemiBold)
                                    if (selectedMonth != currentMonth) {
                                        LinkButton(onClick = { monthText = currentMonth.toString() }) { Text("回到本月") }
                                    }
                                }
                                ActionIcon(onClick = { monthText = selectedMonth.plusMonths(1).toString() }) {
                                    Icon(AppIcons.ChevronRight, "下一月")
                                }
                            }
                        }
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                val rangeText = when (scope) {
                                    CalendarViewScope.DEFAULT_RANGE -> if (readAll) "全部范围" else "前后 6 个月"
                                    CalendarViewScope.UPCOMING -> if (readAll) "即将到来" else "未来 6 个月"
                                    CalendarViewScope.THIS_MONTH -> "${currentMonth.monthValue}月"
                                    CalendarViewScope.BY_MONTH -> selectedMonth.format(calendarMonthLabel)
                                }
                                val kindSuffix = when (kindFilter) {
                                    CalendarKindFilter.ALL -> "共 ${visible.size} 条（日程 $eventCount · 待办 $todoCount）"
                                    CalendarKindFilter.EVENT -> "日程 ${visible.size} 条"
                                    CalendarKindFilter.TODO -> "待办 ${visible.size} 条"
                                }
                                Muted(if (searching) "正在搜索…" else "$rangeText · $kindSuffix", small = true)
                                if (!searching) {
                                    Muted(
                                        buildString {
                                            append("由近到远 · ${groupMode.label}排序")
                                            if (value.read.truncated) append(" · 已显示最近 ${value.read.occurrences.size} 条")
                                        },
                                        small = true,
                                    )
                                }
                            }
                            CalendarGroupSwitch(
                                mode = groupMode,
                                onSelect = { groupModeName = it.name },
                            )
                        }
                    }
                }
                if (!searching && visible.isEmpty()) item {
                    when {
                        value.read.sources.isEmpty() ->
                            Empty(AppIcons.EventBusy, "暂无可读取的日历", "在手机的系统日历中显示或同步日历后刷新此页。")
                        cleanQuery.isNotEmpty() ->
                            Empty(AppIcons.FilterListOff, "没有匹配的记录", "可换个关键词或清空搜索条件。", "清空搜索") { query = "" }
                        kindFilter == CalendarKindFilter.TODO ->
                            Empty(
                                AppIcons.Checklist,
                                "当前范围暂无系统日历待办",
                                "仅可读取写入 Android 系统日历数据库的待办与提醒；若未开启全部读取，也可尝试开启「读取全部」查看更早的记录。",
                                if (!readAll) "开启全部读取" else null,
                            ) { model.setSystemCalendarReadAll(true) }
                        else ->
                            Empty(
                                AppIcons.EventAvailable,
                                "当前范围暂无记录",
                                if (!readAll) "当前默认只显示今天前后各 6 个月，可切换时段或开启「读取全部日程与待办」。"
                                else "可切换时段或按月浏览查看其他日期。",
                            )
                    }
                }
                grouped.forEach { group ->
                    item(key = "hdr:${group.key}") {
                        CalendarGroupHeader(group)
                    }
                    items(group.items, key = { "${group.key}:${it.event.key}" }) { item ->
                        SystemCalendarEventCard(
                            item = item,
                            zone = zone,
                            referenceYear = today.year,
                            onClick = { viewingItem = item },
                        )
                    }
                }
            }
        }
    }

    if (showPermissionModal) {
        PermissionModalDialog(
            spec = AppPermissionModals.calendarRead(forSettings = permissionModalForSettings),
            onConfirm = {
                showPermissionModal = false
                if (permissionModalForSettings) {
                    if (!openAppPermissionSettings(context)) model.notify("未能打开系统权限设置。")
                } else {
                    permission.launch(Manifest.permission.READ_CALENDAR)
                }
            },
            onDismiss = { showPermissionModal = false },
        )
    }

    val ready = state as? CalendarScreenState.Ready
    viewingItem?.let { selected ->
        ready?.read?.occurrences?.find { it.source.key == selected.source.key && it.event.key == selected.event.key }
    }?.let { current ->
        SystemCalendarDetailDialog(
            item = current,
            zone = zone,
            model = model,
            snapshot = snapshot,
            onViewInApp = { nav.navigate("timeline?day=${current.event.startDay(zone)}") { launchSingleTop = true } },
            onDeleted = { generation++ },
            onDismiss = { viewingItem = null },
        )
    }
}

@Composable
internal fun CalendarGroupSwitch(
    mode: CalendarGroupMode,
    onSelect: (CalendarGroupMode) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = colors.surfaceVariant.copy(alpha = 0.7f),
    ) {
        Row(
            modifier = Modifier.padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CalendarGroupMode.entries.forEach { option ->
                val selected = option == mode
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(if (selected) colors.surface else Color.Transparent)
                        .actionFeedback(label = "${option.label}排序") { onSelect(option) }
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = option.label,
                        fontSize = 12.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (selected) colors.primary else colors.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
internal fun CalendarGroupHeader(group: CalendarTimeGroup) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = group.title,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            color = colors.onSurface,
        )
        group.badge?.let { label ->
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = if (label == "本月" || label == "今年") colors.primaryContainer else colors.surfaceVariant,
            ) {
                Text(
                    text = label,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (label == "本月" || label == "今年") colors.onPrimaryContainer else colors.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }
        }
        Spacer(Modifier.weight(1f))
        Muted("${group.items.size} 项", small = true)
    }
}

@Composable
internal fun SystemCalendarEventCard(
    item: SourcedCalendarOccurrence,
    zone: ZoneId,
    referenceYear: Int,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val dotColor = item.event.displayColor?.let(::Color)
        ?: item.source.color?.let(::Color)
        ?: colors.primary
    val isTodo = item.event.entryKind == CalendarEntryKind.TODO
    val rruleLabel = remember(item.event.rrule) { formatCalendarRRule(item.event.rrule) }
    Panel {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.small)
                .actionFeedback(label = "查看${item.event.entryKind.label}详情 ${item.event.title}", action = onClick)
                .padding(vertical = 2.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (isTodo) {
                    Icon(
                        imageVector = AppIcons.CheckCircleOutline,
                        contentDescription = "待办",
                        tint = if (item.event.completed) colors.onSurfaceVariant else dotColor,
                        modifier = Modifier.size(16.dp),
                    )
                } else {
                    Box(Modifier.size(10.dp).clip(CircleShape).background(dotColor))
                }
                Text(
                    text = item.event.title,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp,
                    textDecoration = if (isTodo && item.event.completed) TextDecoration.LineThrough else TextDecoration.None,
                    color = if (isTodo && item.event.completed) colors.onSurfaceVariant else colors.onSurface,
                    modifier = Modifier.weight(1f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (isTodo) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = colors.secondaryContainer.copy(alpha = 0.85f),
                    ) {
                        Text(
                            text = if (item.event.completed) "已完成" else "待办",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            color = colors.onSecondaryContainer,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                        )
                    }
                }
                Icon(AppIcons.ChevronRight, null, Modifier.size(18.dp), colors.onSurfaceVariant)
            }
            Muted(item.event.scheduleLabel(zone, referenceYear), small = true)
            if (item.event.location.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Icon(AppIcons.LocationOn, null, Modifier.size(14.dp), colors.onSurfaceVariant)
                    Text(
                        item.event.location,
                        fontSize = 12.sp,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (item.event.description.isNotEmpty()) {
                Text(
                    text = item.event.description,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    color = colors.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val meta = listOfNotNull(
                item.source.label,
                rruleLabel.takeIf(String::isNotEmpty),
                formatCalendarStatus(item.event.status),
            ).joinToString(" · ")
            Muted(meta, small = true)
        }
    }
}

@Composable
internal fun SystemCalendarDetailDialog(
    item: SourcedCalendarOccurrence,
    zone: ZoneId,
    model: WorkbenchModel,
    onViewInApp: () -> Unit,
    onDismiss: () -> Unit,
    snapshot: Snapshot? = null,
    onDeleted: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val event = item.event
    val rruleLabel = remember(event.rrule) { formatCalendarRRule(event.rrule) }
    val statusLabel = remember(event.status) { formatCalendarStatus(event.status) }
    val typeText = if (event.entryKind == CalendarEntryKind.TODO) {
        if (event.completed) "系统日历待办（已完成）" else "系统日历待办"
    } else "系统日历日程"
    val canDeleteFromSystem = remember(item.source.isWritable, snapshot?.options) {
        val currentSnap = snapshot ?: runCatching { Store.get(context.applicationContext).state.value }.getOrNull()
        item.source.isWritable &&
            SystemCalendarWriter.granted(context) &&
            currentSnap?.isAppPermissionLocallyDisabled(PERM_KEY_CALENDAR_WRITE) != true
    }
    var confirmDeleteFromSystem by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(event.title) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().heightIn(max = 380.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DetailRow("类型", typeText)
                DetailRow("时间", event.scheduleLabel(zone, referenceYear = -1))
                DetailRow("日历来源", item.source.label)
                if (event.location.isNotEmpty()) DetailRow("地点", event.location)
                if (rruleLabel.isNotEmpty()) DetailRow("重复规则", rruleLabel)
                if (event.organizer.isNotEmpty()) DetailRow("组织者", event.organizer)
                if (statusLabel != null) DetailRow("状态", statusLabel)
                if (event.eventTimezone.isNotEmpty() && !event.allDay) DetailRow("原始时区", event.eventTimezone)
                if (event.description.isNotEmpty()) {
                    HcInsetDivider()
                    Text("备注与详情", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
                    androidx.compose.foundation.text.selection.SelectionContainer {
                        Text(event.description, fontSize = 13.sp, lineHeight = 20.sp)
                    }
                }
            }
        },
        confirmButton = {
            Column(Modifier.fillMaxWidth()) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    LinkButton(
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 4.dp),
                        onClick = {
                            onDismiss()
                            model.copySystemCalendarItem(item, zone)
                        },
                    ) {
                        Text(
                            if (event.entryKind == CalendarEntryKind.TODO) "复制为本机待办" else "复制为本机日程",
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                    LinkButton(
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 4.dp),
                        onClick = {
                            if (openSystemCalendarItem(context, event)) onDismiss()
                            else model.notify("当前设备没有可打开此条目的日历应用。")
                        },
                    ) { Text("在系统日历打开", maxLines = 1, softWrap = false) }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if (canDeleteFromSystem) {
                        LinkButton(
                            onClick = { confirmDeleteFromSystem = true },
                            contentPadding = PaddingValues(start = 0.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                        ) {
                            Text("删除", color = MaterialTheme.colorScheme.error, maxLines = 1, softWrap = false)
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    LinkButton(
                        onClick = onDismiss,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    ) { Text("知道了", maxLines = 1, softWrap = false) }
                    LinkButton(
                        onClick = {
                            onDismiss()
                            onViewInApp()
                        },
                        contentPadding = PaddingValues(start = 8.dp, end = 0.dp, top = 4.dp, bottom = 4.dp),
                    ) { Text("在时弦查看", maxLines = 1, softWrap = false) }
                }
            }
        },
    )

    if (confirmDeleteFromSystem) {
        PermissionModalDialog(
            spec = AppPermissionModals.calendarDeleteConfirm(event.title),
            onConfirm = {
                confirmDeleteFromSystem = false
                scope.launch {
                    val res = withContext(Dispatchers.IO) {
                        SystemCalendarWriter.deleteEvent(context, event.eventId, snapshot)
                    }
                    res.onSuccess {
                        cachedSystemCalendarState = null
                        model.recordDeviceAudit("删除系统日历", "eventId=${event.eventId} · ${event.title}")
                        model.notify("已从系统日历删除")
                        onDeleted?.invoke()
                        onDismiss()
                    }.onFailure {
                        model.notify(it.message ?: "删除系统日历条目失败")
                    }
                }
            },
            onDismiss = { confirmDeleteFromSystem = false },
        )
    }
}

@Composable
internal fun SystemCalendarWriteFlow(
    entry: Entry,
    onNotify: (String) -> Unit,
    onWritten: (Long) -> Unit = {},
    trigger: @Composable (onClick: () -> Unit) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember(context) { Store.get(context.applicationContext) }
    var showWritePermModal by remember { mutableStateOf(false) }
    var showLocalDisabledModal by remember { mutableStateOf(false) }
    var calendarChoices by remember { mutableStateOf<List<WritableCalendar>?>(null) }
    var pendingConfirmCal by remember { mutableStateOf<WritableCalendar?>(null) }

    fun loadCalendarsAndConfirm() {
        val snap = store.state.value
        scope.launch {
            val res = withContext(Dispatchers.IO) { SystemCalendarWriter.writableCalendars(context, snap) }
            res.onFailure { onNotify(it.message ?: "无法读取系统日历账户") }
                .onSuccess { cals ->
                    when {
                        cals.isEmpty() -> onNotify("没有可写入的系统日历账户")
                        cals.size == 1 -> pendingConfirmCal = cals.first()
                        else -> calendarChoices = cals
                    }
                }
        }
    }

    val writeLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            scope.launch {
                store.writeOption("$APP_PERMISSION_DISABLED_PREFIX$PERM_KEY_CALENDAR_WRITE", "on")
                loadCalendarsAndConfirm()
            }
        } else {
            onNotify("未授予写入系统日历权限")
        }
    }

    val startFlow: () -> Unit = {
        val snap = store.state.value
        when {
            !SystemCalendarWriter.granted(context) -> showWritePermModal = true
            snap?.isAppPermissionLocallyDisabled(PERM_KEY_CALENDAR_WRITE) == true -> showLocalDisabledModal = true
            else -> loadCalendarsAndConfirm()
        }
    }

    trigger(startFlow)

    if (showWritePermModal) {
        PermissionModalDialog(
            spec = AppPermissionModals.calendarWrite(forSettings = false),
            onConfirm = {
                showWritePermModal = false
                writeLauncher.launch(Manifest.permission.WRITE_CALENDAR)
            },
            onDismiss = { showWritePermModal = false },
        )
    }

    if (showLocalDisabledModal) {
        PermissionModalDialog(
            spec = AppPermissionModals.appPermissionLocallyDisabled(
                "写入系统日历",
                "经你弹窗确认后，将本机待办或日程写入手机系统日历。",
            ),
            onConfirm = {
                showLocalDisabledModal = false
                scope.launch {
                    store.writeOption("$APP_PERMISSION_DISABLED_PREFIX$PERM_KEY_CALENDAR_WRITE", "on")
                    loadCalendarsAndConfirm()
                }
            },
            onDismiss = { showLocalDisabledModal = false },
        )
    }

    calendarChoices?.let { cals ->
        AlertDialog(
            onDismissRequest = { calendarChoices = null },
            title = { Text("选择写入的系统日历") },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 280.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    cals.forEach { cal ->
                        val desc = if (cal.accountName.isNotBlank()) "${cal.displayName} · ${cal.accountName}" else cal.displayName
                        OutlineButton(
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {
                                calendarChoices = null
                                pendingConfirmCal = cal
                            },
                        ) {
                            Text(desc, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            },
            confirmButton = {
                LinkButton(onClick = { calendarChoices = null }) { Text("取消") }
            },
        )
    }

    pendingConfirmCal?.let { cal ->
        val spec = remember(entry) { entry.toSystemCalendarEventSpec() }
        if (spec == null) {
            pendingConfirmCal = null
            onNotify("当前条目无法转换为系统日历日程")
        } else {
            PermissionModalDialog(
                spec = AppPermissionModals.calendarWriteConfirm(spec.title, cal.displayName, spec.whenLabel),
                onConfirm = {
                    pendingConfirmCal = null
                    val snap = store.state.value
                    scope.launch {
                        val res = withContext(Dispatchers.IO) {
                            SystemCalendarWriter.insertEvent(
                                context = context,
                                calendarId = cal.id,
                                title = spec.title,
                                description = spec.description,
                                location = spec.location,
                                startMillis = spec.startMillis,
                                endMillis = spec.endMillis,
                                allDay = spec.allDay,
                                reminderMinutes = spec.reminderMinutes,
                                snapshot = snap,
                            )
                        }
                        res.onSuccess { eventId ->
                            cachedSystemCalendarState = null
                            store.write {
                                save(
                                    Entry(
                                        Kind.AUDIT,
                                        "写入系统日历",
                                        "eventId=$eventId · ${cal.displayName}",
                                        tag = entry.kind.name,
                                        parent = entry.id,
                                    ),
                                )
                            }
                            onNotify("已写入系统日历「${cal.displayName}」")
                            onWritten(eventId)
                        }.onFailure {
                            onNotify(it.message ?: "写入系统日历失败")
                        }
                    }
                },
                onDismiss = { pendingConfirmCal = null },
            )
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
        Text(label, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
        Text(value, fontSize = 13.sp, lineHeight = 19.sp, color = MaterialTheme.colorScheme.onSurface)
    }
}

internal fun CalendarOccurrence.scheduleLabel(zone: ZoneId, referenceYear: Int = LocalDate.now().year): String {
    val first = startDay(zone)
    fun fmt(day: LocalDate) = day.format(if (day.year == referenceYear) calendarDayLabel else calendarFullDayLabel)
    val date = fmt(first)
    if (allDay) {
        val last = lastAllDayDate()
        return if (first == last) "$date · 全天" else "$date – ${fmt(last)} · 全天"
    }
    val start = Instant.ofEpochMilli(beginMillis).atZone(zone)
    val end = Instant.ofEpochMilli(endMillis).atZone(zone)
    val startTime = start.format(calendarClockLabel)
    val endTime = end.format(calendarClockLabel)
    return when {
        endMillis == beginMillis -> "$date · $startTime"
        end.toLocalDate() == first -> "$date · $startTime – $endTime"
        else -> "$date $startTime – ${fmt(end.toLocalDate())} $endTime"
    }
}
