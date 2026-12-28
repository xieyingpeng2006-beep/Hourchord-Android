package com.hourchord.android

import android.animation.ValueAnimator
import android.graphics.ImageDecoder
import android.graphics.drawable.Animatable2
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.util.LruCache
import android.widget.ImageView
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private val dateLabel = DateTimeFormatter.ofPattern("M月d日 · EEEE", Locale.SIMPLIFIED_CHINESE)

@Composable
private fun TodayTimeChord(hour: Int, minute: Int) {
    val hc = hcColors
    val dark = LocalDark.current
    val daytime = isDaytimeHour(hour)
    val progress = dayProgressFraction(hour, minute)
    val dotColor = todaySkyPalette(daytime = daytime, dark = dark).chordDot
    val timeText = String.format(Locale.ROOT, "%02d:%02d", hour, minute)
    Row(
        modifier = Modifier.semantics(mergeDescendants = true) {
            contentDescription = "当前时间 $timeText"
        },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = timeText,
            fontSize = 11.sp,
            color = hc.tertiaryLabel,
            style = LocalTextStyle.current.copy(fontFeatureSettings = HcTabularNums),
        )
        Canvas(Modifier.width(56.dp).height(10.dp)) {
            val y = size.height / 2f
            val pad = 3.dp.toPx()
            val startX = pad
            val endX = size.width - pad
            val dotX = startX + (endX - startX) * progress
            val stroke = 1.5.dp.toPx()
            drawLine(
                color = hc.separator.copy(alpha = 0.45f),
                start = Offset(startX, y),
                end = Offset(endX, y),
                strokeWidth = stroke,
                cap = StrokeCap.Round,
            )
            if (progress > 0.005f) {
                drawLine(
                    color = hc.label.copy(alpha = 0.28f),
                    start = Offset(startX, y),
                    end = Offset(dotX, y),
                    strokeWidth = stroke,
                    cap = StrokeCap.Round,
                )
            }
            drawCircle(
                color = dotColor.copy(alpha = 0.22f),
                radius = 4.5.dp.toPx(),
                center = Offset(dotX, y),
            )
            drawCircle(
                color = dotColor,
                radius = 2.2.dp.toPx(),
                center = Offset(dotX, y),
            )
        }
    }
}

@Composable
fun TodayScreen(snapshot: Snapshot, model: WorkbenchModel, nav: NavController) {
    val clock by rememberLiveClock()
    val today = clock.date
    val hour = clock.hour
    val minute = clock.minute
    val context = LocalContext.current
    val motion by model.motion.collectAsStateWithLifecycle()
    val playbackState = MusicPlayerController.state.collectAsStateWithLifecycle()
    val waiting = remember(snapshot) { snapshot.pending().size }
    val unread = remember(snapshot) { snapshot[Kind.REMINDER].count { !it.flag } }
    val active = remember(snapshot) { snapshot[Kind.TASK].count { TaskStatus.read(it.tag) == TaskStatus.RUNNING } }
    val todayUnified = remember(snapshot, today) { snapshot.unifiedItemsForDay(today) }
    val anniversaries = remember(snapshot.options) { snapshot.anniversaries() }
    var viewingEventId by rememberSaveable { mutableStateOf<String?>(null) }
    var viewingTodoId by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmingDeleteTodo by remember { mutableStateOf<Entry?>(null) }
    val openUnscheduledTodos = remember(snapshot) {
        snapshot[Kind.TODO].filter { !it.flag && it.todoDay() == null }
    }
    val todayScheduleItems = remember(todayUnified, openUnscheduledTodos) {
        (todayUnified + openUnscheduledTodos).distinctBy { it.id }
    }
    val todayOpenTodoCount = remember(snapshot) {
        snapshot.allUnifiedScheduleItems().count { it.kind != Kind.TODO || !it.flag }
    }
    val briefHeadline = remember(snapshot, today) { brief(snapshot, today).lineSequence().first() }
    val showFinanceCard = snapshot.todayCardEnabled(TODAY_CARD_FINANCE_OPTION)
    val showMusicCard = snapshot.todayCardEnabled(TODAY_CARD_MUSIC_OPTION)
    val financeSummary = remember(snapshot, today, showFinanceCard) {
        if (showFinanceCard) snapshot.monthFinanceSummary(YearMonth.from(today)) else null
    }
    val tracksCount = remember(snapshot) { snapshot[Kind.TRACK].size }
    val greeting = when (hour) { in 5..10 -> "早上好"; in 11..13 -> "中午好"; in 14..18 -> "下午好"; else -> "晚上好" }
    val name = snapshot.option("name")
    val shownMotion = if (motion == WhaleMotion.IDLE && waiting > 0) WhaleMotion.WAIT
        else if (motion == WhaleMotion.IDLE && active > 0) WhaleMotion.WORK else motion
    val foreground by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val idleAuto = snapshot.option(WHALE_AUTO_MOTION_OPTION) == "on" && shownMotion == WhaleMotion.IDLE &&
        foreground.isAtLeast(Lifecycle.State.RESUMED) && viewingEventId == null && ValueAnimator.areAnimatorsEnabled()
    LaunchedEffect(idleAuto) {
        if (idleAuto) {
            delay(30_000)
            model.playIdleWhaleMotion()
        }
    }

    val scrollState = rememberScrollState()
    val collapseThresholdPx = with(LocalDensity.current) { 104.dp.toPx() }
    val showTopFade by remember(scrollState) { derivedStateOf { scrollState.value > 0 } }
    val showCollapsedTitle by remember(scrollState, collapseThresholdPx) {
        derivedStateOf { scrollState.value > collapseThresholdPx }
    }
    val showBottomFade by remember(scrollState) { derivedStateOf { scrollState.canScrollForward } }
    val statusTopDp = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val hc = hcColors
    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(scrollState)
                .statusBarsPadding()
                .padding(start = PageGutter, end = PageGutter, top = 6.dp, bottom = PageGutter),
            verticalArrangement = Arrangement.spacedBy(PageSpacing),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Artwork(R.drawable.hourchord_logo, null, Modifier.size(34.dp).clip(ContinuousRoundedShape(9.dp)), 34.dp)
                Spacer(Modifier.width(9.dp))
                Text("时弦", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = hc.label)
                Spacer(Modifier.width(6.dp))
                Text("Hourchord", fontSize = 13.sp, color = hc.secondaryLabel)
                Spacer(Modifier.weight(1f))
                ActionIcon(onClick = { nav.navigate("activity") }) {
                    BadgedBox(badge = { if (waiting + unread > 0) Badge { Text((waiting + unread).coerceAtMost(99).toString()) } }) {
                        Icon(AppIcons.NotificationsNone, "通知与动态", tint = hc.label)
                    }
                }
                Avatar(false, 34, onClick = { nav.navigate("settings") }, description = "个人资料与头像设置")
            }
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Muted(today.format(dateLabel))
                    Spacer(Modifier.weight(1f))
                    TodayTimeChord(hour = hour, minute = minute)
                }
                Text(
                    if (name.isEmpty()) greeting else "$greeting，$name",
                    style = MaterialTheme.typography.headlineLarge,
                    color = hc.label,
                )
            }

            TodayWhaleOrbCard(
                motion = shownMotion,
                waitingCount = waiting,
                activeTaskCount = active,
                model = model,
                onStartChat = {
                    model.requestTextChat()
                    nav.showAssistantHome()
                },
                onStartVoice = {
                    model.requestVoiceChat()
                    nav.showAssistantHome()
                },
                onOpenMotionSettings = { nav.navigate("whale") },
            )

            Panel {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(AppIcons.AutoAwesome, null, Modifier.size(19.dp), tint = hc.warm)
                    Text("今日简报", Modifier.weight(1f), fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = hc.label)
                    LinkButton(
                        onClick = { nav.navigate("brief") },
                        contentPadding = PaddingValues(start = 8.dp, end = 0.dp, top = 4.dp, bottom = 4.dp),
                    ) { Text("查看详情") }
                }
                Muted(briefHeadline)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Metric(todayUnified.size, "今日安排", Modifier.weight(1f)) { nav.navigate("list/EVENT") }
                    Metric(todayOpenTodoCount, "待完成", Modifier.weight(1f)) { nav.navigate("list/TODO") }
                    Metric(waiting, "待确认", Modifier.weight(1f), highlight = waiting > 0) { nav.navigate("activity") }
                }
            }
            Column {
                SectionTitle("今日安排", "工作台") { nav.openTab("workspace") }
                if (todayScheduleItems.isEmpty()) {
                    Empty(AppIcons.CalendarToday, "今天还没有安排", "在工作台添加日程或待办，它们会出现在这里。", "添加安排") { nav.edit(Kind.TODO, day = today.toString()) }
                } else GroupedPanel {
                    val dark = LocalDark.current
                    val shownItems = todayScheduleItems.take(5)
                    shownItems.forEachIndexed { idx, entry ->
                        if (idx > 0) HcInsetDivider(startIndent = 32.dp)
                        if (entry.kind == Kind.EVENT) {
                            val sub = listOfNotNull(
                                entry.formatEventTimeSummary(),
                                entry.eventLocation().ifBlank { null },
                            ).joinToString(" · ")
                            MenuRow(
                                title = entry.title,
                                detail = sub,
                                leading = {
                                    TodoCheckCircle(
                                        checked = false,
                                        ringColor = hc.brand,
                                        size = 20.dp,
                                        contentDesc = "完成 ${entry.title}",
                                        onToggle = { model.completeLegacyEvent(entry) },
                                    )
                                },
                            ) { viewingEventId = entry.id }
                        } else {
                            val d = entry.todoDetails()
                            val prefix = if (d.priority.bang.isNotEmpty()) "${d.priority.bang} " else ""
                            val subtitle = entry.todoSummary(today).ifEmpty { "全天待办" }
                            MenuRow(
                                title = "$prefix${entry.title}",
                                detail = subtitle,
                                leading = {
                                    TodoCheckCircle(
                                        checked = entry.flag,
                                        ringColor = todoRingColor(d.priority, dark, hc.accent),
                                        size = 20.dp,
                                        contentDesc = "完成 ${entry.title}",
                                        onToggle = { model.setTodoCompleted(entry.id, !entry.flag) },
                                    )
                                },
                            ) { viewingTodoId = entry.id }
                        }
                    }
                }
            }
            if (showFinanceCard || showMusicCard) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SectionTitle("快捷卡片", "自定义") { nav.navigate("brief-settings") }
                    if (showFinanceCard && financeSummary != null) {
                        TodayFinanceQuickCard(
                            summary = financeSummary,
                            onOpen = { nav.navigate("finance") },
                            onQuickAdd = { nav.edit(Kind.FINANCE) },
                        )
                    }
                    if (showMusicCard) {
                        TodayMusicQuickCard(
                            playbackState = playbackState,
                            trackCount = tracksCount,
                            onOpen = { nav.navigate("music") },
                            onTogglePlay = { MusicPlayerController.togglePlayPause(context) },
                        )
                    }
                }
            }
            if (waiting > 0 || active > 0) {
                Panel {
                    MenuRow(
                        AppIcons.History,
                        if (waiting > 0) "$waiting 条建议等待确认" else "$active 项任务进行中",
                        if (waiting > 0 && active > 0) "另有 $active 项任务进行中 · 点击查看动态" else "查看执行记录与待确认建议",
                    ) { nav.navigate("activity") }
                }
            }
            Spacer(Modifier.height(FloatingNavSpace.current))
        }
        ScrollEdgeFades(
            showTop = showTopFade && !showCollapsedTitle,
            showBottom = showBottomFade && FloatingNavSpace.current <= 0.dp,
            topColor = todayGradientTopColor(),
            bottomColor = todayGradientBottomColor(),
            topHeight = statusTopDp + 18.dp,
            bottomHeight = 20.dp,
        )
        CollapsedTopHeader(
            title = "今日",
            visible = showCollapsedTitle,
            modifier = Modifier.align(Alignment.TopCenter),
        )
    }
    viewingEventId?.let { targetId ->
        snapshot.find(targetId)?.takeIf { it.kind == Kind.EVENT }
    }?.let { current ->
        EventDetailDialog(
            entry = current,
            anniversaries = anniversaries,
            onEdit = {
                viewingEventId = null
                nav.edit(Kind.EVENT, current)
            },
            onOpenTimeline = {
                viewingEventId = null
                nav.openTimeline(current.day.ifBlank { today.toString() })
            },
            onNotify = model::notify,
            onDismiss = { viewingEventId = null },
        )
    }
    viewingTodoId?.let { targetId ->
        snapshot.find(targetId)?.takeIf { it.kind == Kind.TODO }
    }?.let { current ->
        val todoDate = current.todoDay()
        TodoDetailDialog(
            entry = current,
            today = today,
            onToggleComplete = { completed -> model.setTodoCompleted(current.id, completed) },
            onToggleStep = { idx, done -> model.toggleTodoStep(current.id, idx, done) },
            onEdit = {
                viewingTodoId = null
                nav.edit(Kind.TODO, current)
            },
            onDelete = {
                viewingTodoId = null
                confirmingDeleteTodo = current
            },
            onOpenInCalendar = if (todoDate != null) ({
                viewingTodoId = null
                nav.navigate("list/${Kind.EVENT.name}?day=$todoDate")
            }) else null,
            onOpenInTimeline = if (todoDate != null) ({
                viewingTodoId = null
                nav.openTimeline(todoDate.toString())
            }) else null,
            onNotify = model::notify,
            onDismiss = { viewingTodoId = null },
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
}

@Composable
private fun TodayWhaleOrbCard(
    motion: WhaleMotion,
    waitingCount: Int,
    activeTaskCount: Int,
    model: WorkbenchModel,
    onStartChat: () -> Unit,
    onStartVoice: () -> Unit,
    onOpenMotionSettings: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val hc = hcColors
    val dark = LocalDark.current
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val visible = lifecycleState.isAtLeast(Lifecycle.State.RESUMED)
    val animationsEnabled = ValueAnimator.areAnimatorsEnabled()
    var whisperIndex by rememberSaveable { mutableIntStateOf(0) }

    LaunchedEffect(visible, animationsEnabled, motion, waitingCount, activeTaskCount) {
        if (visible && animationsEnabled && motion == WhaleMotion.IDLE && waitingCount == 0 && activeTaskCount == 0) {
            delay(4500L)
            whisperIndex = (whisperIndex + 1) % whaleWhispers.size
            model.playRandomWhaleMotion(excludeCurrent = true)
        }
    }

    Column(
        Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            val circleSize = minOf(192.dp, maxWidth - 48.dp).coerceAtLeast(100.dp)
            Box(Modifier.width(circleSize + 36.dp).height(circleSize + 4.dp)) {
                Box(
                    Modifier
                        .align(Alignment.TopCenter)
                        .size(circleSize)
                        .shadow(
                            elevation = if (dark) 0.dp else 10.dp,
                            shape = CircleShape,
                            ambientColor = Color.Black.copy(alpha = 0.08f),
                            spotColor = Color.Black.copy(alpha = 0.10f),
                        )
                        .clip(CircleShape)
                        .background(hc.cream)
                        .border(0.5.dp, hc.creamBorder, CircleShape)
                        .actionFeedback(
                            label = "切换鲸鱼娘动作",
                            longLabel = "自定义随机动作",
                            longClick = onOpenMotionSettings,
                            action = { model.playRandomWhaleMotion(excludeCurrent = true) },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    WhaleAnimation(
                        motion = motion,
                        modifier = Modifier.requiredSize(width = circleSize * 2.02f, height = circleSize * 1.14f),
                        onEnd = model::endMotion,
                    )
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .offset(x = (-6).dp, y = (-6).dp)
                        .size(48.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .shadow(
                                elevation = if (dark) 0.dp else 4.dp,
                                shape = CircleShape,
                                ambientColor = Color.Black.copy(alpha = 0.08f),
                                spotColor = Color.Black.copy(alpha = 0.10f),
                            )
                            .clip(CircleShape)
                            .systemMaterial(colors.surface, if (dark) 0.82f else 0.92f, 18.dp)
                            .border(0.5.dp, hc.separator, CircleShape)
                            .actionFeedback(label = "自定义鲸鱼娘动作", action = onOpenMotionSettings),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(AppIcons.Tune, "自定义鲸鱼娘动作", Modifier.size(18.dp), tint = hc.secondaryLabel)
                    }
                }
            }
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                "鲸鱼娘",
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = hc.label,
                maxLines = 1,
            )
            Text(
                if (motion == WhaleMotion.IDLE) whaleWhispers[whisperIndex % whaleWhispers.size] else motion.line,
                color = hc.secondaryLabel,
                textAlign = TextAlign.Center,
                fontSize = 13.sp,
                maxLines = 2,
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .shadow(
                    elevation = if (dark) 0.dp else 6.dp,
                    shape = CircleShape,
                    ambientColor = Color.Black.copy(alpha = 0.06f),
                    spotColor = Color.Black.copy(alpha = 0.08f),
                )
                .clip(CircleShape)
                .systemMaterial(colors.surface, if (dark) 0.78f else 0.86f, 28.dp)
                .padding(horizontal = 6.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .clip(CircleShape)
                    .actionFeedback(label = "打开助手输入框", action = onStartChat)
                    .padding(horizontal = 13.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(AppIcons.ChatBubbleOutline, null, Modifier.size(19.dp), tint = hc.accent)
                Text("和鲸鱼娘聊聊", color = hc.secondaryLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            ActionIcon(onClick = onStartVoice) {
                Icon(AppIcons.Mic, "语音输入", tint = hc.accent)
            }
        }
    }
}

@Composable
private fun Metric(amount: Int, label: String, modifier: Modifier, highlight: Boolean = false, onClick: () -> Unit) {
    val hc = hcColors
    Column(
        modifier
            .clip(ContinuousRoundedShape(14.dp))
            .background(hc.fillSecondary)
            .actionFeedback(action = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            amount.toString(),
            style = MaterialTheme.typography.headlineSmall.copy(
                fontSize = 24.sp,
                lineHeight = 30.sp,
                fontWeight = FontWeight.SemiBold,
                fontFeatureSettings = HcTabularNums,
            ),
            color = if (highlight) hc.accent else hc.label,
        )
        Muted(label, small = true)
    }
}

/**
 * 原「今日」渐变星轨动态鲸鱼娘舞台：已移至「助手」页面作为欢迎区核心形象展示。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun AssistantWhaleStage(
    motion: WhaleMotion,
    model: WorkbenchModel,
    onEatRice: () -> Unit,
    onOpenProfile: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val hc = hcColors
    val dark = LocalDark.current
    val shape = ContinuousRoundedShape(24.dp)
    val movable = ValueAnimator.areAnimatorsEnabled()
    val float = rememberInfiniteTransition(label = "助手舞台悬浮")
    val offset by float.animateFloat(-3f, 3f, infiniteRepeatable(tween(2100, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "悬浮高度")
    var menu by remember { mutableStateOf(false) }
    Box(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .systemMaterial(colors.surface, if (dark) 0.78f else 0.86f, 24.dp),
    ) {
        Box(
            Modifier
                .align(Alignment.Center)
                .padding(bottom = 26.dp)
                .size(164.dp)
                .clip(CircleShape)
                .background(hc.cream.copy(alpha = 0.75f)),
        )
        Box(Modifier.align(Alignment.TopEnd).padding(7.dp)) {
            ActionIcon(onClick = { menu = true }) { Icon(AppIcons.MoreHoriz, "鲸鱼娘快捷操作", tint = hc.secondaryLabel) }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem(text = { Text("随机动作") }, onClick = { menu = false; model.playRandomWhaleMotion() })
                DropdownMenuItem(text = { Text("打招呼") }, onClick = { menu = false; model.animate(WhaleMotion.WAVE) })
                DropdownMenuItem(text = { Text("吃白饭") }, onClick = { menu = false; onEatRice() })
                DropdownMenuItem(text = { Text("自定义随机动作") }, onClick = { menu = false; onOpenProfile() })
            }
        }
        Column(Modifier.align(Alignment.Center).padding(top = 10.dp, bottom = 14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(236.dp, 162.dp).clip(MaterialTheme.shapes.large)
                .actionFeedback(
                    label = "切换鲸鱼娘动作",
                    longLabel = "快捷操作",
                    longClick = { menu = true },
                    action = { model.playRandomWhaleMotion() },
                ),
                contentAlignment = Alignment.Center) {
                WhaleAnimation(motion, Modifier.requiredWidth(306.dp).height(174.dp).graphicsLayer {
                    translationY = if (movable) offset.dp.toPx() else 0f
                }, model::endMotion)
            }
            Text("鲸鱼娘", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = hc.label)
            Muted(if (motion == WhaleMotion.IDLE) "你的专属个人助理" else motion.line, small = true)
            Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LinkButton(onClick = { model.playRandomWhaleMotion() }) { Text("换个动作") }
                LinkButton(onClick = onEatRice) { Text("吃白饭") }
            }
        }
    }
}

private val whaleDrawableCache = LruCache<String, Drawable>(3)

@Composable
fun WhaleAnimation(motion: WhaleMotion, modifier: Modifier = Modifier, onEnd: (WhaleMotion) -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateFlow.collectAsState()
    val latestEnd by rememberUpdatedState(onEnd)
    val enabled = ValueAnimator.areAnimatorsEnabled()
    val cachedDrawable = remember(motion, enabled) {
        if (enabled) whaleDrawableCache.get(motion.file) else null
    }
    var shown by remember { mutableStateOf<Pair<WhaleMotion, Drawable?>?>(cachedDrawable?.let { motion to it }) }
    LaunchedEffect(motion, enabled) {
        if (!enabled) {
            shown = motion to null
            return@LaunchedEffect
        }
        val hit = whaleDrawableCache.get(motion.file)
        if (hit != null) {
            shown = motion to hit
            return@LaunchedEffect
        }
        val decoded = withContext(Dispatchers.IO) {
            runCatching {
                ImageDecoder.decodeDrawable(ImageDecoder.createSource(context.assets, "whale/${motion.file}.webp"))
            }.getOrNull()
        }
        if (decoded != null) whaleDrawableCache.put(motion.file, decoded)
        shown = motion to decoded
    }
    val current = if (shown?.first == motion) shown else cachedDrawable?.let { motion to it } ?: shown
    val animation = (current?.second as? AnimatedImageDrawable)?.takeIf { enabled }
    val visible = lifecycleState.isAtLeast(Lifecycle.State.STARTED)
    if (animation == null) {
        Artwork(R.drawable.whale_idle_frame, "鲸鱼娘", modifier, 640.dp)
        LaunchedEffect(current) {
            val played = current?.first
            if (played != null && !played.loop) {
                delay(900)
                latestEnd(played)
            }
        }
    } else {
        val played = current.first
        AndroidView(
            factory = {
                ImageView(it).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    importantForAccessibility = ImageView.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
            },
            modifier = modifier,
            update = { if (it.drawable !== animation) it.setImageDrawable(animation) },
            onRelease = { it.setImageDrawable(null) },
        )
        DisposableEffect(animation, visible) {
            val callback = object : Animatable2.AnimationCallback() {
                override fun onAnimationEnd(drawable: Drawable?) { latestEnd(played) }
            }
            animation.repeatCount = if (played.loop) AnimatedImageDrawable.REPEAT_INFINITE else 0
            animation.registerAnimationCallback(callback)
            if (visible) animation.start()
            onDispose { animation.unregisterAnimationCallback(callback); animation.stop() }
        }
    }
}

@Composable
fun Avatar(agent: Boolean, size: Int, onClick: (() -> Unit)? = null, description: String? = null) {
    val base = Modifier.size(size.dp).clip(CircleShape).background(hcColors.fill)
    val resource = if (agent) R.drawable.whale_avatar else R.drawable.orca_avatar
    val customPath = if (agent) "" else LocalUserAvatarPath.current
    val content: @Composable () -> Unit = {
        if (!agent && isValidUserAvatarName(customPath)) {
            CustomUserAvatarImage(customPath, description, base) {
                Artwork(resource, description, base, size.dp, ContentScale.Crop)
            }
        } else {
            Artwork(resource, description, base, size.dp, ContentScale.Crop)
        }
    }
    if (onClick == null) content()
    else Box(Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).clip(CircleShape).actionFeedback(label = description, action = onClick),
        contentAlignment = Alignment.Center) { content() }
}

@Composable
private fun TodayFinanceQuickCard(
    summary: MonthFinanceSummary,
    onOpen: () -> Unit,
    onQuickAdd: () -> Unit,
) {
    val hc = hcColors
    val budget = summary.budget
    val alert = budget.status in setOf(BudgetStatus.WARNING, BudgetStatus.EXHAUSTED, BudgetStatus.EXCEEDED)
    val detail = when {
        summary.transactions.isNotEmpty() ->
            "本月净收支 ${formatMoney(summary.net, showPlus = summary.net > 0)} · 支出 ${formatMoney(summary.expense)}"
        budget.limit > 0L -> "月度预算 ${formatMoney(budget.limit)} · 本月暂无支出"
        else -> "记录收支与预算预警"
    }
    Panel {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .clip(MaterialTheme.shapes.small)
                    .actionFeedback(label = "打开资金", action = onOpen),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(AppIcons.AccountBalanceWallet, null, Modifier.size(22.dp), tint = hc.success)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("资金快览", fontWeight = FontWeight.Medium, color = hc.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (alert) {
                            val badgeColor = if (budget.status == BudgetStatus.WARNING) hc.warning else hc.error
                            Text(
                                "${budget.status.label} ${budget.percent}%",
                                color = badgeColor,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                            )
                        }
                    }
                    Text(detail, color = hc.secondaryLabel, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            LinkButton(
                onClick = onQuickAdd,
                contentPadding = PaddingValues(start = 8.dp, end = 0.dp, top = 4.dp, bottom = 4.dp),
            ) { Text("记一笔") }
        }
    }
}

@Composable
private fun TodayMusicQuickCard(
    playbackState: State<PlaybackStateSnapshot>,
    trackCount: Int,
    onOpen: () -> Unit,
    onTogglePlay: () -> Unit,
) {
    val playback by playbackState
    val hc = hcColors
    val hasActiveTrack = playback.trackId.isNotEmpty() && playback.title.isNotEmpty()
    val subtitle = when {
        hasActiveTrack && playback.isPlaying -> "正在播放 · ${playback.title}"
        hasActiveTrack -> "已暂停 · ${playback.title}"
        trackCount > 0 -> "$trackCount 首本地音频"
        else -> "导入本地音频开始播放"
    }
    Panel {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .clip(MaterialTheme.shapes.small)
                    .actionFeedback(label = "打开音乐", action = onOpen),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(AppIcons.Headphones, null, Modifier.size(22.dp), tint = hc.accent)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("音乐快览", fontWeight = FontWeight.Medium, color = hc.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(subtitle, color = hc.secondaryLabel, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (hasActiveTrack) {
                ActionIcon(onClick = onTogglePlay) {
                    AnimatedAppIcon(AppIconMotion.Playback, playback.isPlaying, if (playback.isPlaying) "暂停播放" else "继续播放")
                }
            } else {
                Icon(AppIcons.ChevronRight, null, Modifier.size(16.dp), tint = hc.tertiaryLabel)
            }
        }
    }
}

@Composable
fun BriefScreen(snapshot: Snapshot, model: WorkbenchModel, nav: NavController) {
    val day = LocalDate.now()
    var period by rememberSaveable { mutableStateOf(BriefPeriod.MORNING) }
    var saving by remember { mutableStateOf(false) }
    val related = remember(snapshot, day, period) { briefRelatedItems(snapshot, day, period) }
    Page("今日简报", day.format(dateLabel), back = { nav.popBackStack() }, trailing = {
        ActionIcon(onClick = { nav.navigate("brief-history") }) { Icon(AppIcons.History, "简报历史") }
        ActionIcon(onClick = { nav.navigate("brief-settings") }) { Icon(AppIcons.Tune, "简报设置") }
    }) {
        ScrollChips(BriefPeriod.entries.map { it.label }, period.label) { label -> period = BriefPeriod.entries.first { it.label == label } }
        Panel {
            Text(archiveBriefText(snapshot, day, period), lineHeight = 26.sp)
            LinkButton(onClick = {
                val page = nav.currentBackStackEntry
                saving = true
                model.captureBrief(period) { report ->
                    saving = false
                    if (report != null && nav.currentBackStackEntry == page) nav.openBriefReport(report.id)
                }
            }, enabled = !saving) { Text(if (saving) "保存中…" else "保存简报") }
        }
        BriefRelatedPanel(items = related, isHistory = false, nav = nav)
    }
}

/**
 * 鲸鱼娘动作管理页：
 * - 单一圆框实时预览当前动作；
 * - 支持自定义挑选（勾选/取消勾选）参与随机播放的动作；
 * - 支持按住右侧拖动手柄上下自定义拖动排序并即时持久化。
 */
@Composable
fun WhaleScreen(snapshot: Snapshot, model: WorkbenchModel, nav: NavController) {
    val motion by model.motion.collectAsStateWithLifecycle()
    val prefs = remember(snapshot.options) { snapshot.whaleMotionPrefs() }
    val resolvedFromStore = remember(prefs) { prefs.resolvedMotions() }
    var orderedMotions by remember { mutableStateOf(resolvedFromStore) }
    val listState = rememberLazyListState()

    val reorderState = rememberLazyDragReorderState(
        listState = listState,
        keys = orderedMotions.map { it.name },
        onMove = { from, to ->
            if (from in orderedMotions.indices && to in orderedMotions.indices && from != to) {
                val mutable = orderedMotions.toMutableList()
                val moved = mutable.removeAt(from)
                mutable.add(to, moved)
                orderedMotions = mutable
            }
        },
        onDragFinished = {
            model.saveWhaleMotionPrefs(prefs.withOrder(orderedMotions))
        },
    )

    LaunchedEffect(resolvedFromStore) {
        if (reorderState.draggingKey == null) {
            orderedMotions = resolvedFromStore
        }
    }

    val enabledCount = orderedMotions.count { prefs.isEnabled(it) }
    val hc = hcColors

    ListPage(
        title = "鲸鱼娘动作",
        back = { nav.popBackStack() },
        state = listState,
        trailing = {
            ActionIcon(onClick = { model.playRandomWhaleMotion(excludeCurrent = true) }) {
                Icon(AppIcons.Shuffle, "随机试播", tint = hc.accent)
            }
        },
    ) {
        item(key = "header-preview") {
            Panel {
                Column(
                    Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(154.dp)
                            .clip(CircleShape)
                            .background(hc.cream)
                            .border(0.5.dp, hc.creamBorder, CircleShape)
                            .actionFeedback(label = "随机试播") { model.playRandomWhaleMotion(excludeCurrent = true) },
                        contentAlignment = Alignment.Center,
                    ) {
                        WhaleAnimation(
                            motion = motion,
                            modifier = Modifier.requiredWidth(220.dp).height(126.dp),
                            onEnd = model::endMotion,
                        )
                    }
                    Text(
                        text = if (motion == WhaleMotion.IDLE) "点击下方动作预览" else "${motion.label} · ${motion.line}",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
        item(key = "header-controls") {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Panel {
                    SettingsSwitch("自动小动作", "「今日」闲置时偶尔播放已勾选的小动作。", snapshot.option(WHALE_AUTO_MOTION_OPTION) == "on") {
                        model.setting(WHALE_AUTO_MOTION_OPTION, if (it) "on" else "off")
                    }
                }
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        "随机动作池 · $enabledCount / ${orderedMotions.size}",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (enabledCount < orderedMotions.size) {
                            LinkButton(onClick = {
                                model.saveWhaleMotionPrefs(prefs.withAllEnabled(), "已全选全部随机动作")
                            }) { Text("全选") }
                        }
                        if (prefs.isCustomized) {
                            LinkButton(onClick = {
                                model.saveWhaleMotionPrefs(WhaleMotionPrefs(), "已恢复默认动作与顺序")
                            }) { Text("恢复默认") }
                        }
                    }
                }
                Muted("勾选参与今日圆框随机播放；按住右侧手柄可上下拖动自定义排序。", small = true)
            }
        }
        itemsIndexed(orderedMotions, key = { _, item -> item.name }) { _, item ->
            val enabled = prefs.isEnabled(item)
            val playing = motion == item
            val dragging = reorderState.isDragging(item.name)
            Panel(
                modifier = Modifier
                    .dragReorderItem(reorderState, item.name)
                    .then(
                        if (dragging) Modifier.border(
                            1.5.dp,
                            MaterialTheme.colorScheme.primary,
                            MaterialTheme.shapes.large,
                        ) else Modifier,
                    ),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Checkbox(
                        checked = enabled,
                        onCheckedChange = {
                            val updated = prefs.withToggled(item)
                            if (updated == null) {
                                model.notify("至少需要保留 1 个随机动作。")
                            } else {
                                model.saveWhaleMotionPrefs(updated)
                            }
                        },
                    )
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clip(MaterialTheme.shapes.small)
                            .actionFeedback(label = "预览 ${item.label}") { model.animate(item) }
                            .padding(vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = item.label,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (playing) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            )
                            if (playing) {
                                Text(
                                    "播放中",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                        Muted(item.line, small = true)
                    }
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .dragReorderHandle(reorderState, item.name)
                            .semantics { contentDescription = "拖动排序 ${item.label}" },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            AppIcons.DragHandle,
                            contentDescription = "拖动排序",
                            tint = if (dragging) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}
