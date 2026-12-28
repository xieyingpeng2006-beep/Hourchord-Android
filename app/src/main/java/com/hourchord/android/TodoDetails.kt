package com.hourchord.android

import android.animation.ValueAnimator
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

internal enum class TodoPriority(val label: String, val shortLabel: String, val bang: String) {
    NORMAL("普通", "普通", ""),
    LOW("低优先", "低", "!"),
    MEDIUM("中优先", "中", "!!"),
    HIGH("高优先", "高", "!!!");
}

internal enum class TodoRepeat(val label: String, val days: Long) {
    NONE("不重复", 0),
    DAILY("每天", 1),
    WEEKDAYS("工作日", 1),
    WEEKLY("每周", 7),
    MONTHLY("每月", 30),
    YEARLY("每年", 365);
}

internal enum class TodoTimeMode(val label: String) {
    ALL_DAY("全天"),
    POINT("时间点"),
    RANGE("时间段"),
}

internal enum class TodoFilter(val label: String) {
    ALL("全部"), OPEN("未完成"), TODAY("今天"), OVERDUE("已逾期"), DONE("已完成");

    fun matches(completed: Boolean, day: LocalDate?, today: LocalDate): Boolean = when (this) {
        ALL -> true
        OPEN -> !completed
        TODAY -> day == today
        OVERDUE -> !completed && day != null && day < today
        DONE -> completed
    }
}

internal enum class TodoSort(val label: String) {
    DUE("截止日期"), PRIORITY("优先级"), RECENT("最近更新")
}

internal const val TODO_MAX_STEPS = 12
internal const val TODO_STEP_LENGTH = 60
internal const val TODO_LOCATION_LENGTH = 100
private const val TODO_DETAIL_PREFIX = "todo.v1:"
private val todoClockFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
private val todoDurationPresets = listOf(
    30 to "30分钟",
    60 to "1小时",
    90 to "1.5小时",
    120 to "2小时",
    180 to "3小时",
)

internal fun todoPriorityColor(priority: TodoPriority, dark: Boolean): Color = when (priority) {
    TodoPriority.HIGH -> if (dark) Color(0xFFFF6B6B) else Color(0xFFE53935)
    TodoPriority.MEDIUM -> if (dark) Color(0xFFFFC048) else Color(0xFFEA8A00)
    TodoPriority.LOW -> if (dark) Color(0xFF64B5F6) else Color(0xFF1F7AE0)
    TodoPriority.NORMAL -> Color(0xFF8E8E93)
}

internal fun todoRingColor(priority: TodoPriority, dark: Boolean, fallbackPrimary: Color): Color = when (priority) {
    TodoPriority.NORMAL -> if (dark) fallbackPrimary.copy(alpha = 0.65f) else Color(0xFF6C6C70)
    else -> todoPriorityColor(priority, dark)
}

internal data class TodoStep(val title: String, val completed: Boolean = false)

internal data class TodoDetails(
    val priority: TodoPriority = TodoPriority.NORMAL,
    val dueTime: String = "",
    val steps: List<TodoStep> = emptyList(),
    val repeat: TodoRepeat = TodoRepeat.NONE,
    val endTime: String = "",
    val location: String = "",
) {
    val cleanLocation: String get() = location.trim().take(TODO_LOCATION_LENGTH)
    val cleanDueTime: String get() = normalizeClockString(dueTime).orEmpty()
    val cleanEndTime: String
        get() = if (cleanDueTime.isEmpty()) "" else normalizeClockString(endTime, allowDayEnd = true).orEmpty()

    val hasTimeRange: Boolean get() = cleanDueTime.isNotEmpty() && cleanEndTime.isNotEmpty()

    fun timeMode(): TodoTimeMode = when {
        cleanDueTime.isEmpty() -> TodoTimeMode.ALL_DAY
        cleanEndTime.isNotEmpty() -> TodoTimeMode.RANGE
        else -> TodoTimeMode.POINT
    }

    /** 自动计算持续分钟数（若结束时间不晚于开始时间，按跨午夜至次日计算）。 */
    fun durationMinutes(): Int? {
        val startMin = parseClockMinutes(cleanDueTime) ?: return null
        val endMin = parseClockMinutes(cleanEndTime, allowDayEnd = true) ?: return null
        val diff = if (endMin > startMin) endMin - startMin else (TIMELINE_DAY_MINUTES - startMin) + endMin
        return diff.takeIf { it > 0 }
    }

    fun isCrossMidnight(): Boolean {
        val startMin = parseClockMinutes(cleanDueTime) ?: return false
        val endMin = parseClockMinutes(cleanEndTime, allowDayEnd = true) ?: return false
        return endMin < startMin && endMin > 0
    }

    fun withoutDateSchedule(): TodoDetails = copy(dueTime = "", endTime = "", repeat = TodoRepeat.NONE)

    fun encode(): String {
        val normalizedDue = cleanDueTime
        val normalizedEnd = cleanEndTime
        val normalizedLoc = cleanLocation
        val normalized = copy(dueTime = normalizedDue, endTime = normalizedEnd, location = normalizedLoc)
        if (normalized == TodoDetails()) return ""
        val map = linkedMapOf<String, Any?>(
            "priority" to normalized.priority.name,
            "dueTime" to normalized.dueTime,
            "repeat" to normalized.repeat.name,
            "steps" to normalized.steps.map { mapOf("title" to it.title, "done" to it.completed) },
        )
        if (normalizedEnd.isNotEmpty()) map["endTime"] = normalizedEnd
        if (normalizedLoc.isNotEmpty()) map["location"] = normalizedLoc
        return TODO_DETAIL_PREFIX + MiniJson.encodeObject(map)
    }

    companion object {
        fun decode(tag: String): TodoDetails {
            if (!tag.startsWith(TODO_DETAIL_PREFIX) || tag.length > 8192) return TodoDetails()
            val data = runCatching { MiniJson.parseObject(tag.removePrefix(TODO_DETAIL_PREFIX)) }.getOrNull() ?: return TodoDetails()
            val due = normalizeClockString(data["dueTime"] as? String ?: "").orEmpty()
            val end = if (due.isEmpty()) "" else normalizeClockString(data["endTime"] as? String ?: "", allowDayEnd = true).orEmpty()
            return TodoDetails(
                priority = TodoPriority.entries.firstOrNull { it.name == data["priority"] } ?: TodoPriority.NORMAL,
                dueTime = due,
                repeat = TodoRepeat.entries.firstOrNull { it.name == data["repeat"] } ?: TodoRepeat.NONE,
                steps = (data["steps"] as? List<*>)?.asSequence()?.take(TODO_MAX_STEPS)?.mapNotNull { raw ->
                    val step = raw as? Map<*, *> ?: return@mapNotNull null
                    val title = (step["title"] as? String)?.trim()?.take(TODO_STEP_LENGTH).orEmpty()
                    title.takeIf(String::isNotEmpty)?.let { TodoStep(it, step["done"] == true) }
                }?.toList().orEmpty(),
                endTime = end,
                location = (data["location"] as? String)?.trim()?.take(TODO_LOCATION_LENGTH).orEmpty(),
            )
        }
    }
}

internal fun formatTodoDuration(minutes: Int): String {
    if (minutes <= 0) return ""
    val hours = minutes / 60
    val mins = minutes % 60
    return when {
        hours > 0 && mins > 0 -> "$hours 小时 $mins 分钟"
        hours > 0 -> "$hours 小时"
        else -> "$mins 分钟"
    }
}

internal fun todoEndTimeForDuration(startClock: String, durationMinutes: Int): String {
    val startMin = parseClockMinutes(startClock) ?: return ""
    val target = startMin + durationMinutes.coerceIn(5, TIMELINE_DAY_MINUTES)
    return if (target == TIMELINE_DAY_MINUTES) {
        "24:00"
    } else {
        val wrapped = target % TIMELINE_DAY_MINUTES
        LocalTime.of(wrapped / 60, wrapped % 60).format(todoClockFormatter)
    }
}

internal fun chineseWeekdayFull(dayOfWeek: DayOfWeek): String = when (dayOfWeek) {
    DayOfWeek.MONDAY -> "星期一"
    DayOfWeek.TUESDAY -> "星期二"
    DayOfWeek.WEDNESDAY -> "星期三"
    DayOfWeek.THURSDAY -> "星期四"
    DayOfWeek.FRIDAY -> "星期五"
    DayOfWeek.SATURDAY -> "星期六"
    DayOfWeek.SUNDAY -> "星期日"
}

internal fun Entry.todoDetails() = TodoDetails.decode(tag)
internal fun Entry.todoDay(): LocalDate? = runCatching { LocalDate.parse(day) }.getOrNull()

internal fun Entry.formatTodoScheduleLine(): String {
    val date = todoDay() ?: return ""
    val details = todoDetails()
    val dateText = "%04d.%02d.%02d %s".format(Locale.ROOT, date.year, date.monthValue, date.dayOfMonth, chineseWeekdayFull(date.dayOfWeek))
    val due = details.cleanDueTime
    if (due.isEmpty()) return dateText
    val end = details.cleanEndTime
    if (end.isEmpty()) return "$dateText $due"
    val rangeText = if (details.isCrossMidnight()) "$due–次日 $end" else "$due–$end"
    val durText = details.durationMinutes()?.let(::formatTodoDuration).orEmpty()
    return if (durText.isNotEmpty()) "$dateText $rangeText · $durText" else "$dateText $rangeText"
}

internal fun Entry.nextTodoOccurrence(today: LocalDate, now: Long): Entry? {
    val originalDay = todoDay() ?: return null
    val details = todoDetails()
    val anchor = maxOf(originalDay, today)
    val nextDay = when (details.repeat) {
        TodoRepeat.NONE -> return null
        TodoRepeat.DAILY -> {
            val elapsed = ChronoUnit.DAYS.between(originalDay, today).coerceAtLeast(0)
            originalDay.plusDays(elapsed + 1)
        }
        TodoRepeat.WEEKDAYS -> {
            var candidate = anchor.plusDays(1)
            while (candidate.dayOfWeek == DayOfWeek.SATURDAY || candidate.dayOfWeek == DayOfWeek.SUNDAY) {
                candidate = candidate.plusDays(1)
            }
            candidate
        }
        TodoRepeat.WEEKLY -> {
            val elapsed = ChronoUnit.DAYS.between(originalDay, today).coerceAtLeast(0)
            originalDay.plusDays((elapsed / 7L + 1L) * 7L)
        }
        TodoRepeat.MONTHLY -> {
            var months = ChronoUnit.MONTHS.between(originalDay, anchor).coerceAtLeast(0)
            var candidate = originalDay.plusMonths(months)
            while (!candidate.isAfter(anchor)) {
                months += 1
                candidate = originalDay.plusMonths(months)
            }
            candidate
        }
        TodoRepeat.YEARLY -> {
            var years = ChronoUnit.YEARS.between(originalDay, anchor).coerceAtLeast(0)
            var candidate = originalDay.plusYears(years)
            while (!candidate.isAfter(anchor)) {
                years += 1
                candidate = originalDay.plusYears(years)
            }
            candidate
        }
    }
    val nextId = java.util.UUID.nameUUIDFromBytes(("hourchord:next-todo:" + id).toByteArray(Charsets.UTF_8)).toString()
    return copy(
        id = nextId,
        day = nextDay.toString(),
        flag = false,
        createdAt = now,
        updatedAt = now,
        tag = details.copy(steps = details.steps.map { it.copy(completed = false) }).encode(),
    ).withReminderTimestamp(null, now)
}

internal fun Entry.todoSummary(today: LocalDate): String {
    val details = todoDetails()
    return listOfNotNull(
        todoDay()?.let { date ->
            val label = when {
                !flag && date < today -> "已逾期 · $date"
                date == today -> "今天"
                else -> date.toString()
            }
            val timePart = when {
                details.hasTimeRange -> {
                    val range = if (details.isCrossMidnight()) "${details.cleanDueTime}–次日 ${details.cleanEndTime}" else "${details.cleanDueTime}–${details.cleanEndTime}"
                    val dur = details.durationMinutes()?.let(::formatTodoDuration).orEmpty()
                    if (dur.isNotEmpty()) "$range（$dur）" else range
                }
                details.cleanDueTime.isNotEmpty() -> details.cleanDueTime
                else -> ""
            }
            listOf(label, timePart).filter(String::isNotEmpty).joinToString(" ")
        },
        details.cleanLocation.ifEmpty { null },
        details.priority.label.takeUnless { details.priority == TodoPriority.NORMAL },
        details.repeat.label.takeUnless { details.repeat == TodoRepeat.NONE },
        details.steps.takeIf { it.isNotEmpty() }?.let { "子待办 " + it.count(TodoStep::completed) + "/" + it.size },
        body.lineSequence().firstOrNull()?.trim()?.take(60)?.ifBlank { null },
    ).joinToString(" · ")
}

internal fun filterLocalTodos(items: List<Entry>, filter: TodoFilter, sort: TodoSort, query: String, today: LocalDate): List<Entry> {
    val needle = query.trim()
    val matched = items.filter { entry ->
        val d = entry.todoDetails()
        filter.matches(entry.flag, entry.todoDay(), today) &&
            (needle.isEmpty() ||
                entry.title.contains(needle, true) ||
                entry.body.contains(needle, true) ||
                d.cleanLocation.contains(needle, true) ||
                d.steps.any { it.title.contains(needle, true) })
    }
    val details = matched.associate { it.id to it.todoDetails() }
    val due = compareBy<Entry> { it.day.ifEmpty { "9999-99-99" } }
        .thenBy { details.getValue(it.id).cleanDueTime.ifEmpty { "24:00" } }
    val priority = compareByDescending<Entry> { details.getValue(it.id).priority.ordinal }
    val recent = compareByDescending(Entry::updatedAt)
    val order = when (sort) {
        TodoSort.DUE -> due.then(priority).then(recent)
        TodoSort.PRIORITY -> priority.then(due).then(recent)
        TodoSort.RECENT -> recent.then(due)
    }
    return matched.sortedWith(compareBy(Entry::flag).then(order))
}

/**
 * 参考 vivo 待办的圆形勾选环：
 * - 未完成：清晰彩色空心圆环；
 * - 点击：弹性缩放 + 轻触觉反馈 + 实心填充 + 白色对勾；
 * - 已完成：柔和淡化实心圆 + 白色对勾；
 * - 触控热区 48dp，避免误点整卡。
 */
@Composable
internal fun TodoCheckCircle(
    checked: Boolean,
    ringColor: Color,
    contentDesc: String,
    enabled: Boolean = true,
    size: Dp = 22.dp,
    onToggle: () -> Unit,
) {
    val animate = ValueAnimator.areAnimatorsEnabled()
    val haptic = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val checkedColor = ringColor.copy(alpha = 0.72f)
    val targetFill = if (checked) checkedColor else Color.Transparent
    val targetBorder = if (checked) checkedColor else ringColor
    val fill by if (animate) animateColorAsState(targetFill, tween(170, easing = FastOutSlowInEasing), label = "待办勾选填充")
        else rememberUpdatedState(targetFill)
    val border by if (animate) animateColorAsState(targetBorder, tween(170, easing = FastOutSlowInEasing), label = "待办勾选描边")
        else rememberUpdatedState(targetBorder)
    val pressScale by if (animate) animateFloatAsState(
        targetValue = if (pressed) 0.84f else 1f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessHigh),
        label = "待办勾选按压",
    ) else rememberUpdatedState(1f)
    val checkScale by if (animate) animateFloatAsState(
        targetValue = if (checked) 1f else 0f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMediumLow),
        label = "待办对勾缩放",
    ) else rememberUpdatedState(if (checked) 1f else 0f)

    Box(
        modifier = Modifier
            .size(44.dp)
            .clip(CircleShape)
            .clickable(
                enabled = enabled,
                interactionSource = interaction,
                indication = null,
                role = Role.Checkbox,
                onClickLabel = contentDesc,
            ) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onToggle()
            }
            .semantics { contentDescription = contentDesc },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(size)
                .graphicsLayer {
                    scaleX = pressScale
                    scaleY = pressScale
                }
                .clip(CircleShape)
                .background(fill)
                .border(2.2.dp, border, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (checkScale > 0.05f) {
                Icon(
                    imageVector = AppIcons.Check,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier
                        .size(size * 0.64f)
                        .graphicsLayer {
                            scaleX = checkScale
                            scaleY = checkScale
                            alpha = checkScale.coerceIn(0f, 1f)
                        },
                )
            }
        }
    }
}

/**
 * 参考 vivo 待办设计的疏朗分层待办卡片：
 * 1) 左侧垂直居中圆形勾选环（无冗余方形列表图标与右箭头）；
 * 2) 标题行前置醒目彩色感叹号 `!!!` / `!!` / `!`，行尾仅在逾期时显示紧凑角标；
 * 3) 备注首行、日期星期+时间段+持续时长、地点/重复/提醒/子待办严格分行，绝不挤压折词；
 * 4) 完成后整张卡片柔和变灰，与上方未完成项形成清晰视觉层次。
 */
@OptIn(ExperimentalLayoutApi::class)
/** 计算左滑待办卡片的横向位移，右滑归零，超滑施加橡皮筋阻尼。 */
internal fun clampTodoSwipeOffset(rawOffset: Float, revealWidthPx: Float): Float {
    if (revealWidthPx <= 0f || rawOffset >= 0f) return 0f
    if (rawOffset >= -revealWidthPx) return rawOffset
    val overDrag = -rawOffset - revealWidthPx
    return -(revealWidthPx + overDrag * 0.25f).coerceAtMost(revealWidthPx * 1.20f)
}

/** 判定左滑松手后是否展开右侧「编辑 / 删除」操作区。 */
internal fun shouldRevealTodoSwipe(offsetX: Float, revealWidthPx: Float, velocityX: Float): Boolean =
    revealWidthPx > 0f && (velocityX < -550f || -offsetX > revealWidthPx * 0.42f)

/**
 * 可左滑待办卡片：保留原卡片外观并叠加弹性左滑露出独立圆角编辑/删除图标按钮，
 * 删除时执行滑出、淡出并收窄高度的退场动画。
 */
@Composable
internal fun SwipeableTodoRowCard(
    item: Entry,
    today: LocalDate,
    displayCompleted: Boolean,
    revealed: Boolean,
    deleting: Boolean,
    onRevealChange: (Boolean) -> Unit,
    onToggleComplete: () -> Unit,
    onClick: () -> Unit,
    onEdit: () -> Unit,
    onRequestDelete: () -> Unit,
    modifier: Modifier = Modifier,
    dayEventCount: Int = 0,
    toggleEnabled: Boolean = true,
) {
    val animate = ValueAnimator.areAnimatorsEnabled()
    val colors = MaterialTheme.colorScheme
    val dark = LocalDark.current
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val revealWidthPx = with(density) { 116.dp.toPx() }
    val maxTranslatePx = with(density) { 14.dp.toPx() }
    val offsetX = remember(item.id) { Animatable(if (revealed) -revealWidthPx else 0f) }
    val scope = rememberCoroutineScope()
    val currentOnRevealChange by rememberUpdatedState(onRevealChange)

    LaunchedEffect(revealed, animate) {
        val target = if (revealed) -revealWidthPx else 0f
        if (animate) {
            offsetX.animateTo(
                targetValue = target,
                animationSpec = spring(
                    dampingRatio = 0.78f,
                    stiffness = Spring.StiffnessMediumLow,
                ),
            )
        } else {
            offsetX.snapTo(target)
        }
    }

    AnimatedVisibility(
        visible = !deleting,
        modifier = modifier,
        exit = if (animate) {
            slideOutHorizontally(tween(220, easing = FastOutSlowInEasing)) { -it / 2 } +
                fadeOut(tween(180, easing = FastOutSlowInEasing)) +
                shrinkVertically(tween(220, easing = FastOutSlowInEasing))
        } else {
            ExitTransition.None
        },
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .semantics {
                    customActions = listOf(
                        CustomAccessibilityAction("编辑待办") {
                            currentOnRevealChange(false)
                            onEdit()
                            true
                        },
                        CustomAccessibilityAction("删除待办") {
                            onRequestDelete()
                            true
                        },
                    )
                },
        ) {
            val progress = (-offsetX.value / revealWidthPx).coerceIn(0f, 1f)
            if (progress > 0.01f) {
                val actionScale = if (animate) 0.72f + 0.28f * progress else 1f
                Row(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .padding(end = 6.dp)
                        .graphicsLayer {
                            alpha = progress
                            translationX = (1f - progress) * maxTranslatePx
                        },
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TodoSwipeActionButton(
                        icon = AppIcons.MoreHoriz,
                        contentDesc = "编辑 ${item.title}",
                        tint = colors.onSurfaceVariant,
                        borderColor = colors.outlineVariant.copy(alpha = if (dark) 0.7f else 0.9f),
                        containerColor = if (dark) colors.surfaceContainerHigh else colors.surface,
                        pressedColor = colors.surfaceContainerHighest,
                        scale = actionScale,
                        enabled = progress > 0.15f && toggleEnabled,
                        onClick = {
                            currentOnRevealChange(false)
                            onEdit()
                        },
                    )
                    TodoSwipeActionButton(
                        icon = AppIcons.DeleteOutline,
                        contentDesc = "删除 ${item.title}",
                        tint = colors.error,
                        borderColor = colors.error.copy(alpha = if (dark) 0.42f else 0.28f),
                        containerColor = if (dark) colors.surfaceContainerHigh else colors.surface,
                        pressedColor = colors.error.copy(alpha = if (dark) 0.22f else 0.12f),
                        scale = actionScale,
                        enabled = progress > 0.15f && toggleEnabled,
                        onClick = onRequestDelete,
                    )
                }
            }

            TodoRowCard(
                item = item,
                today = today,
                displayCompleted = displayCompleted,
                dayEventCount = dayEventCount,
                toggleEnabled = toggleEnabled,
                onToggleComplete = {
                    if (revealed) currentOnRevealChange(false)
                    onToggleComplete()
                },
                onClick = {
                    if (revealed || offsetX.value < -revealWidthPx * 0.2f) {
                        currentOnRevealChange(false)
                    } else {
                        onClick()
                    }
                },
                modifier = Modifier
                    .offset { IntOffset(offsetX.value.roundToInt(), 0) }
                    .draggable(
                        state = rememberDraggableState { delta ->
                            scope.launch {
                                val next = clampTodoSwipeOffset(offsetX.value + delta, revealWidthPx)
                                offsetX.snapTo(next)
                            }
                        },
                        orientation = Orientation.Horizontal,
                        enabled = toggleEnabled && !deleting,
                        onDragStarted = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        },
                        onDragStopped = { velocity ->
                            val open = shouldRevealTodoSwipe(offsetX.value, revealWidthPx, velocity)
                            currentOnRevealChange(open)
                            scope.launch {
                                val target = if (open) -revealWidthPx else 0f
                                if (animate) {
                                    offsetX.animateTo(
                                        targetValue = target,
                                        animationSpec = spring(
                                            dampingRatio = 0.78f,
                                            stiffness = Spring.StiffnessMediumLow,
                                        ),
                                    )
                                } else {
                                    offsetX.snapTo(target)
                                }
                            }
                        },
                    ),
            )
        }
    }
}

@Composable
private fun TodoSwipeActionButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDesc: String,
    tint: Color,
    borderColor: Color,
    containerColor: Color,
    pressedColor: Color,
    scale: Float,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val bg by animateColorAsState(
        targetValue = if (pressed) pressedColor else containerColor,
        animationSpec = tween(120),
        label = "滑动操作按钮按压背景",
    )
    Surface(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interactionSource,
        shape = CircleShape,
        color = bg,
        border = BorderStroke(1.dp, borderColor),
        shadowElevation = 2.dp,
        modifier = Modifier
            .size(44.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .semantics { contentDescription = contentDesc },
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(19.dp), tint = tint)
        }
    }
}

/** 底部悬浮圆角待办删除确认弹窗，与单手快捷删除手势一致。 */
@Composable
internal fun TodoDeleteConfirmDialog(
    item: Entry,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val dark = LocalDark.current
    val animate = ValueAnimator.areAnimatorsEnabled()
    val safeTitle = item.title.ifBlank { "未命名待办" }
    var visible by remember { mutableStateOf(!animate) }
    LaunchedEffect(Unit) {
        visible = true
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        val backdropInteraction = remember { MutableInteractionSource() }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clickable(
                    interactionSource = backdropInteraction,
                    indication = null,
                    onClick = onDismiss,
                )
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            contentAlignment = Alignment.BottomCenter,
        ) {
            val cardInteraction = remember { MutableInteractionSource() }
            AnimatedVisibility(
                visible = visible,
                enter = if (animate) {
                    slideInVertically(tween(220, easing = FastOutSlowInEasing)) { it / 2 } +
                        fadeIn(tween(180, easing = FastOutSlowInEasing))
                } else {
                    androidx.compose.animation.EnterTransition.None
                },
            ) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 420.dp)
                        .clickable(
                            interactionSource = cardInteraction,
                            indication = null,
                            onClick = {},
                        ),
                    shape = RoundedCornerShape(28.dp),
                    color = if (dark) colors.surfaceContainerLow else colors.surface,
                    tonalElevation = 6.dp,
                    shadowElevation = 16.dp,
                    border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = if (dark) 0.7f else 0.9f)),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "删除「$safeTitle」？",
                            fontSize = 17.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.onSurface,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "删除后将从本机待办与关联提醒中移除。",
                            fontSize = 13.sp,
                            lineHeight = 18.sp,
                            color = colors.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(4.dp))
                        TodoDeleteConfirmPillButton(
                            label = "删除",
                            color = colors.error,
                            fontWeight = FontWeight.SemiBold,
                            onClick = onConfirm,
                        )
                        TodoDeleteConfirmPillButton(
                            label = "取消",
                            color = colors.primary,
                            fontWeight = FontWeight.Medium,
                            onClick = onDismiss,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TodoDeleteConfirmPillButton(
    label: String,
    color: Color,
    fontWeight: FontWeight,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth().height(48.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = label,
                fontSize = 16.sp,
                fontWeight = fontWeight,
                color = color,
            )
        }
    }
}

@Composable
internal fun TodoRowCard(
    item: Entry,
    today: LocalDate,
    displayCompleted: Boolean,
    modifier: Modifier = Modifier,
    dayEventCount: Int = 0,
    toggleEnabled: Boolean = true,
    onToggleComplete: () -> Unit,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val dark = LocalDark.current
    val hc = hcColors
    val animate = ValueAnimator.areAnimatorsEnabled()
    val details = remember(item.tag) { item.todoDetails() }
    val date = remember(item.day) { item.todoDay() }
    val overdue = !displayCompleted && date != null && date < today
    val priorityColor = todoPriorityColor(details.priority, dark)
    val ringColor = todoRingColor(details.priority, dark, colors.primary)
    val noteLine = remember(item.body) { item.body.lineSequence().map(String::trim).firstOrNull(String::isNotEmpty).orEmpty() }
    val scheduleLine = remember(item.day, item.tag) { item.formatTodoScheduleLine() }
    val reminderText = remember(item.kind, item.reminder, item.tag) { reminderLabel(item).orEmpty() }
    val contentAlpha by if (animate) animateFloatAsState(
        targetValue = if (displayCompleted) 0.44f else 1f,
        animationSpec = tween(200, easing = FastOutSlowInEasing),
        label = "待办完成变灰",
    ) else rememberUpdatedState(if (displayCompleted) 0.44f else 1f)
    val cardBg = if (displayCompleted) {
        if (dark) colors.surface.copy(alpha = 0.72f) else colors.surfaceContainer.copy(alpha = 0.78f)
    } else colors.surface
    val shape = RoundedCornerShape(22.dp)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .systemMaterial(cardBg, if (displayCompleted) 0.80f else 0.94f, 22.dp)
            .border(
                width = if (overdue) 1.dp else 0.5.dp,
                color = if (overdue) colors.error.copy(alpha = if (dark) 0.48f else 0.34f) else hc.separator,
                shape = shape,
            )
            .actionFeedback(label = "查看待办 ${item.title}", action = onClick)
            .padding(start = 6.dp, end = 16.dp, top = 13.dp, bottom = 13.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            TodoCheckCircle(
                checked = displayCompleted,
                ringColor = ringColor,
                enabled = toggleEnabled,
                contentDesc = if (displayCompleted) "重新打开 ${item.title}" else "完成 ${item.title}",
                onToggle = onToggleComplete,
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .alpha(contentAlpha),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val titleText = buildAnnotatedString {
                        if (details.priority.bang.isNotEmpty()) {
                            withStyle(
                                SpanStyle(
                                    color = priorityColor,
                                    fontWeight = FontWeight.ExtraBold,
                                    letterSpacing = (-0.5).sp,
                                ),
                            ) {
                                append(details.priority.bang)
                                append(" ")
                            }
                        }
                        append(item.title)
                    }
                    Text(
                        text = titleText,
                        modifier = Modifier.weight(1f),
                        fontSize = 16.sp,
                        lineHeight = 22.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (overdue) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(colors.error.copy(alpha = if (dark) 0.24f else 0.12f))
                                .padding(horizontal = 7.dp, vertical = 2.dp),
                        ) {
                            Text(
                                text = "已逾期",
                                fontSize = 11.sp,
                                lineHeight = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.error,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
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
                if (scheduleLine.isNotEmpty()) {
                    Text(
                        text = scheduleLine,
                        fontSize = 12.5.sp,
                        lineHeight = 18.sp,
                        color = if (overdue) colors.error.copy(alpha = 0.90f) else colors.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                val hasMetaRow = details.cleanLocation.isNotEmpty() ||
                    details.repeat != TodoRepeat.NONE ||
                    reminderText.isNotEmpty() ||
                    details.steps.isNotEmpty() ||
                    dayEventCount > 0
                if (hasMetaRow) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (details.cleanLocation.isNotEmpty()) {
                            TodoMetaInline(AppIcons.LocationOn, details.cleanLocation)
                        }
                        if (dayEventCount > 0) {
                            TodoMetaInline(AppIcons.CalendarToday, "当日 $dayEventCount 个日程")
                        }
                        if (details.repeat != TodoRepeat.NONE) {
                            TodoMetaInline(AppIcons.Repeat, details.repeat.label)
                        }
                        if (reminderText.isNotEmpty() && !displayCompleted) {
                            TodoMetaInline(AppIcons.NotificationsNone, reminderText)
                        }
                        if (details.steps.isNotEmpty()) {
                            val done = details.steps.count(TodoStep::completed)
                            TodoMetaInline(AppIcons.Checklist, "$done/${details.steps.size}")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TodoMetaInline(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String) {
    val tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.88f)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(13.dp), tint = tint)
        Text(
            text = text,
            fontSize = 12.sp,
            lineHeight = 16.sp,
            color = tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 待办只读详情弹窗（与日程 EventDetailDialog 风格统一）：
 * 支持长按复制、直接勾选完成或勾选子待办，底部提供「编辑」与「知道了」。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TodoDetailDialog(
    entry: Entry,
    today: LocalDate,
    onToggleComplete: (Boolean) -> Unit,
    onToggleStep: (Int, Boolean) -> Unit,
    onEdit: () -> Unit,
    onDismiss: () -> Unit,
    onDelete: (() -> Unit)? = null,
    onOpenInCalendar: (() -> Unit)? = null,
    onOpenInTimeline: (() -> Unit)? = null,
    onConvertToEvent: (() -> Unit)? = null,
    onNotify: ((String) -> Unit)? = null,
    onSystemCalendarWritten: ((Long) -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val dark = LocalDark.current
    val details = remember(entry.tag) { entry.todoDetails() }
    val date = remember(entry.day) { entry.todoDay() }
    val overdue = !entry.flag && date != null && date < today
    val priorityColor = todoPriorityColor(details.priority, dark)
    val ringColor = todoRingColor(details.priority, dark, colors.primary)
    val scheduleText = remember(entry.day, entry.tag) { entry.formatTodoScheduleLine().ifEmpty { "未定日期" } }
    val reminderText = remember(entry.kind, entry.reminder, entry.tag) { reminderLabel(entry).orEmpty() }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .widthIn(max = 420.dp),
            shape = RoundedCornerShape(26.dp),
            color = colors.surface,
            tonalElevation = 6.dp,
            shadowElevation = 14.dp,
            border = BorderStroke(1.dp, colors.outlineVariant),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    TodoCheckCircle(
                        checked = entry.flag,
                        ringColor = ringColor,
                        contentDesc = if (entry.flag) "重新打开 ${entry.title}" else "完成 ${entry.title}",
                        onToggle = { onToggleComplete(!entry.flag) },
                    )
                    SelectionContainer(Modifier.weight(1f)) {
                        Text(
                            text = buildAnnotatedString {
                                if (details.priority.bang.isNotEmpty()) {
                                    withStyle(SpanStyle(color = priorityColor, fontWeight = FontWeight.ExtraBold)) {
                                        append(details.priority.bang)
                                        append(" ")
                                    }
                                }
                                append(entry.title)
                            },
                            fontSize = 19.sp,
                            lineHeight = 26.sp,
                            fontWeight = FontWeight.Bold,
                            color = colors.onSurface.copy(alpha = if (entry.flag) 0.50f else 1f),
                        )
                    }
                }

                // 状态与优先级徽标行
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = priorityColor.copy(alpha = if (dark) 0.22f else 0.12f),
                    ) {
                        Text(
                            text = if (details.priority.bang.isNotEmpty()) "${details.priority.bang} ${details.priority.label}" else "普通优先级",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = priorityColor,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = when {
                            entry.flag -> colors.surfaceVariant
                            overdue -> colors.error.copy(alpha = if (dark) 0.24f else 0.12f)
                            else -> colors.primaryContainer.copy(alpha = 0.72f)
                        },
                    ) {
                        Text(
                            text = when {
                                entry.flag -> "已完成"
                                overdue -> "已逾期"
                                else -> "进行中"
                            },
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = when {
                                entry.flag -> colors.onSurfaceVariant
                                overdue -> colors.error
                                else -> colors.onPrimaryContainer
                            },
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = colors.surfaceVariant.copy(alpha = 0.48f),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        TodoDetailRow("时间", scheduleText)
                        if (details.cleanLocation.isNotEmpty()) {
                            TodoDetailRow("地点", details.cleanLocation)
                        }
                        if (details.repeat != TodoRepeat.NONE) {
                            TodoDetailRow("重复", details.repeat.label)
                        }
                        if (reminderText.isNotEmpty()) {
                            TodoDetailRow("提醒", reminderText)
                        }
                        if (entry.body.isNotBlank()) {
                            TodoDetailRow("备注", entry.body.trim())
                        }
                    }
                }

                if (details.steps.isNotEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = colors.surfaceVariant.copy(alpha = 0.48f),
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = "子待办 · ${details.steps.count(TodoStep::completed)}/${details.steps.size}",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                            )
                            details.steps.forEachIndexed { index, step ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    TodoCheckCircle(
                                        checked = step.completed,
                                        ringColor = ringColor,
                                        size = 18.dp,
                                        contentDesc = step.title,
                                        onToggle = { onToggleStep(index, !step.completed) },
                                    )
                                    Text(
                                        text = step.title,
                                        fontSize = 14.sp,
                                        color = colors.onSurface.copy(alpha = if (step.completed) 0.45f else 1f),
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                    }
                }

                if (onOpenInCalendar != null || onOpenInTimeline != null || onConvertToEvent != null || onNotify != null) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (onOpenInCalendar != null) {
                            OutlineButton(
                                onClick = onOpenInCalendar,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            ) {
                                Icon(AppIcons.CalendarDays, null, Modifier.size(14.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("在日历看", fontSize = 12.sp, maxLines = 1)
                            }
                        }
                        if (onOpenInTimeline != null) {
                            OutlineButton(
                                onClick = onOpenInTimeline,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            ) {
                                Icon(AppIcons.Schedule, null, Modifier.size(14.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("24h 表", fontSize = 12.sp, maxLines = 1)
                            }
                        }
                        if (onConvertToEvent != null) {
                            OutlineButton(
                                onClick = onConvertToEvent,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            ) {
                                Icon(AppIcons.CalendarToday, null, Modifier.size(14.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("转为日程", fontSize = 12.sp, maxLines = 1)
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

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (onDelete != null) {
                        Surface(
                            onClick = onDelete,
                            shape = CircleShape,
                            color = colors.error.copy(alpha = if (dark) 0.16f else 0.08f),
                            border = BorderStroke(1.dp, colors.error.copy(alpha = if (dark) 0.42f else 0.28f)),
                            modifier = Modifier
                                .size(44.dp)
                                .semantics { contentDescription = "删除待办" },
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    AppIcons.DeleteOutline,
                                    contentDescription = null,
                                    modifier = Modifier.size(19.dp),
                                    tint = colors.error,
                                )
                            }
                        }
                    }
                    OutlineButton(onClick = onEdit, modifier = Modifier.weight(1f)) {
                        Icon(AppIcons.Edit, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("编辑", maxLines = 1, softWrap = false)
                    }
                    PrimaryButton(onClick = onDismiss, modifier = Modifier.weight(1f)) {
                        Text("知道了", maxLines = 1, softWrap = false)
                    }
                }
            }
        }
    }
}

@Composable
private fun TodoDetailRow(label: String, value: String) {
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurfaceVariant)
        SelectionContainer {
            Text(value, fontSize = 14.sp, lineHeight = 20.sp, color = colors.onSurface)
        }
    }
}

@Composable
internal fun TodoDetailsEditor(details: TodoDetails, hasDate: Boolean, enabled: Boolean, onChange: (TodoDetails) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val dark = LocalDark.current
    var nextStep by rememberSaveable { mutableStateOf("") }
    val timeMode = details.timeMode()
    Panel {
        SectionTitle("优先级")
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(TodoPriority.entries, key = { it.name }) { priority ->
                val selected = details.priority == priority
                val tone = todoPriorityColor(priority, dark)
                Surface(
                    onClick = { if (enabled) onChange(details.copy(priority = priority)) },
                    enabled = enabled,
                    shape = RoundedCornerShape(12.dp),
                    color = if (selected) tone.copy(alpha = if (dark) 0.28f else 0.14f) else Color.Transparent,
                    border = BorderStroke(
                        width = if (selected) 1.5.dp else 1.dp,
                        color = if (selected) tone else colors.outlineVariant,
                    ),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        if (priority.bang.isNotEmpty()) {
                            Text(
                                text = priority.bang,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = tone,
                                letterSpacing = (-0.5).sp,
                            )
                        }
                        Text(
                            text = priority.label,
                            fontSize = 13.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            color = if (selected && priority != TodoPriority.NORMAL) tone else colors.onSurface,
                        )
                    }
                }
            }
        }
        if (hasDate) {
            HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.7f))
            SectionTitle("时间与持续时长")
            ScrollChips(TodoTimeMode.entries.map { it.label }, timeMode.label) { label ->
                when (TodoTimeMode.entries.first { it.label == label }) {
                    TodoTimeMode.ALL_DAY -> onChange(details.copy(dueTime = "", endTime = ""))
                    TodoTimeMode.POINT -> {
                        val baseStart = details.cleanDueTime.ifEmpty { "09:00" }
                        onChange(details.copy(dueTime = baseStart, endTime = ""))
                    }
                    TodoTimeMode.RANGE -> {
                        val baseStart = details.cleanDueTime.ifEmpty { "09:00" }
                        val baseEnd = details.cleanEndTime.ifEmpty { todoEndTimeForDuration(baseStart, 60) }
                        onChange(details.copy(dueTime = baseStart, endTime = baseEnd))
                    }
                }
            }
            when (timeMode) {
                TodoTimeMode.ALL_DAY -> Muted("未指定具体时刻，按当日全天待办显示。", small = true)
                TodoTimeMode.POINT -> {
                    TimeButton(
                        value = details.cleanDueTime,
                        onChange = { onChange(details.copy(dueTime = it, endTime = "")) },
                        emptyLabel = "选择截止时间",
                        clearLabel = "改为全天",
                        enabled = enabled,
                    )
                }
                TodoTimeMode.RANGE -> {
                    val startClock = details.cleanDueTime.ifEmpty { "09:00" }
                    val currentDur = details.durationMinutes()
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.weight(1f)) {
                            TimeButton(
                                value = startClock,
                                onChange = { nextStart ->
                                    val keepDur = currentDur ?: 60
                                    val nextEnd = if (nextStart.isNotEmpty()) todoEndTimeForDuration(nextStart, keepDur) else ""
                                    onChange(details.copy(dueTime = nextStart, endTime = nextEnd))
                                },
                                emptyLabel = "开始时间",
                                clearLabel = null,
                                enabled = enabled,
                                fillWidth = true,
                            )
                        }
                        Muted("—")
                        Box(Modifier.weight(1f)) {
                            TimeButton(
                                value = details.cleanEndTime,
                                onChange = { onChange(details.copy(dueTime = startClock, endTime = it)) },
                                emptyLabel = "结束时间",
                                clearLabel = null,
                                enabled = enabled,
                                fillWidth = true,
                            )
                        }
                    }
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(todoDurationPresets, key = { it.first }) { (mins, label) ->
                            ChoiceChip(
                                selected = currentDur == mins,
                                onClick = { onChange(details.copy(dueTime = startClock, endTime = todoEndTimeForDuration(startClock, mins))) },
                                label = { Text(label, fontSize = 12.sp) },
                                enabled = enabled,
                            )
                        }
                    }
                    if (currentDur != null) {
                        val crossNote = if (details.isCrossMidnight()) "（跨午夜至次日 ${details.cleanEndTime}）" else ""
                        Muted("持续时长 · ${formatTodoDuration(currentDur)}$crossNote", small = true)
                    }
                }
            }
            HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.7f))
            SectionTitle("重复")
            ScrollChips(TodoRepeat.entries.map { it.label }, details.repeat.label) { label ->
                onChange(details.copy(repeat = TodoRepeat.entries.first { it.label == label }))
            }
        }
        HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.7f))
        OutlinedTextField(
            value = details.location,
            onValueChange = { onChange(details.copy(location = it.take(TODO_LOCATION_LENGTH))) },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            enabled = enabled,
            label = { Text("地点（可选，如考场/教室/会议室）") },
            leadingIcon = { Icon(AppIcons.LocationOn, null, Modifier.size(18.dp)) },
            trailingIcon = if (details.location.isNotEmpty() && enabled) {
                { ActionIcon(onClick = { onChange(details.copy(location = "")) }) { Icon(AppIcons.Close, "清除地点", Modifier.size(16.dp)) } }
            } else null,
        )
    }
    Panel {
        SectionTitle("子待办")
        details.steps.forEachIndexed { index, step ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TodoCheckCircle(
                    checked = step.completed,
                    ringColor = todoRingColor(details.priority, dark, colors.primary),
                    size = 19.dp,
                    enabled = enabled,
                    contentDesc = step.title,
                    onToggle = {
                        onChange(details.copy(steps = details.steps.toMutableList().apply { set(index, step.copy(completed = !step.completed)) }))
                    },
                )
                Text(
                    text = step.title,
                    modifier = Modifier.weight(1f),
                    color = colors.onSurface.copy(alpha = if (step.completed) 0.45f else 1f),
                )
                ActionIcon(onClick = {
                    onChange(details.copy(steps = details.steps.filterIndexed { position, _ -> position != index }))
                }, enabled = enabled) { Icon(AppIcons.Close, "移除子待办 " + step.title) }
            }
        }
        if (details.steps.size < TODO_MAX_STEPS) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(
                    nextStep,
                    { nextStep = it.take(TODO_STEP_LENGTH) },
                    Modifier.weight(1f),
                    singleLine = true,
                    label = { Text("新子待办") },
                    enabled = enabled,
                )
                ActionIcon(onClick = {
                    onChange(details.copy(steps = details.steps + TodoStep(nextStep.trim())))
                    nextStep = ""
                }, enabled = enabled && nextStep.isNotBlank()) { Icon(AppIcons.Add, "添加子待办") }
            }
        }
    }
}
