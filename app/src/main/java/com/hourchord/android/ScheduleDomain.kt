package com.hourchord.android

import android.icu.util.ChineseCalendar
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.MonthDay
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import java.util.Calendar
import java.util.Locale
import java.util.UUID

const val ANNIVERSARIES_OPTION = "calendar.anniversaries"
const val TIMELINE_DAY_MINUTES = 1440
const val TIMELINE_SLOT_MINUTES = 30
const val TIMELINE_MIN_BLOCK_MINUTES = 24

private val clockHmFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)

enum class EventTimeMode(val code: String, val label: String) {
    TIMED("timed", "指定时间"),
    ALL_DAY("all_day", "全天"),
    UNTIMED("untimed", "未定时间");

    companion object {
        fun fromCode(raw: String?): EventTimeMode? =
            entries.firstOrNull { it.code.equals(raw?.trim(), ignoreCase = true) }
    }
}

/**
 * 本机日程（Kind.EVENT）的扩展元数据，以紧凑 JSON 存入 Entry.parent 列，
 * 保持 SQLite v3 零表结构变更且与既有提醒、同步协议 100% 向后兼容。
 */
data class EventMeta(
    val endTime: String = "",
    val location: String = "",
    val timeMode: EventTimeMode? = null,
) {
    fun encode(): String {
        val cleanEnd = normalizeClockString(endTime, allowDayEnd = true).orEmpty()
        val cleanLoc = location.trim().take(100)
        val keepMode = timeMode == EventTimeMode.UNTIMED
        if (cleanEnd.isEmpty() && cleanLoc.isEmpty() && !keepMode) return ""
        val map = linkedMapOf<String, Any?>()
        if (cleanEnd.isNotEmpty()) map["end"] = cleanEnd
        if (cleanLoc.isNotEmpty()) map["loc"] = cleanLoc
        if (keepMode) map["mode"] = EventTimeMode.UNTIMED.code
        return MiniJson.encodeObject(map)
    }

    companion object {
        fun decode(raw: String): EventMeta {
            val trimmed = raw.trim()
            if (!trimmed.startsWith("{")) return EventMeta()
            return runCatching {
                val obj = MiniJson.parseObject(trimmed)
                EventMeta(
                    endTime = normalizeClockString(obj["end"] as? String, allowDayEnd = true).orEmpty(),
                    location = (obj["loc"] as? String).orEmpty().trim().take(100),
                    timeMode = EventTimeMode.fromCode(obj["mode"] as? String),
                )
            }.getOrDefault(EventMeta())
        }
    }
}

fun Entry.eventMeta(): EventMeta = EventMeta.decode(parent)

fun Entry.eventTimeMode(): EventTimeMode {
    if (tag.isNotBlank() && parseClockMinutes(tag) != null) return EventTimeMode.TIMED
    if (flag) return EventTimeMode.ALL_DAY
    if (eventMeta().timeMode == EventTimeMode.UNTIMED) return EventTimeMode.UNTIMED
    return EventTimeMode.ALL_DAY
}

fun Entry.eventEndTime(): String = if (eventTimeMode() == EventTimeMode.TIMED) eventMeta().endTime else ""

fun Entry.eventLocation(): String = eventMeta().location

fun Entry.formatEventTimeSummary(): String = when (eventTimeMode()) {
    EventTimeMode.ALL_DAY -> "全天"
    EventTimeMode.UNTIMED -> "未定时间"
    EventTimeMode.TIMED -> {
        val end = eventEndTime()
        if (end.isNotEmpty()) "$tag – $end" else tag
    }
}

/** 日程详情弹窗中展示的完整日期行（含星期与当日节假日/节气/纪念日提示）。 */
fun Entry.formatEventDetailDate(anniversaries: List<Anniversary> = emptyList()): String {
    val parsed = runCatching { LocalDate.parse(day) }.getOrNull() ?: return day.ifBlank { "未设置日期" }
    val base = "${parsed.year}年${parsed.monthValue}月${parsed.dayOfMonth}日 ${chineseWeekdayShort(parsed.dayOfWeek)}"
    val badge = calendarDayLabel(parsed, anniversaries)?.text
    val official = officialDayInfo(parsed)
    val suffix = buildList {
        if (!badge.isNullOrBlank()) add(badge)
        if (official != null && !official.isOff) add("调休上班")
    }.joinToString(" · ")
    return if (suffix.isEmpty()) base else "$base · $suffix"
}

/** 日程详情弹窗中展示的完整时间段（明确标注跨午夜至次日）。 */
fun Entry.formatEventDetailTime(): String = when (eventTimeMode()) {
    EventTimeMode.ALL_DAY -> "全天"
    EventTimeMode.UNTIMED -> "未定时间"
    EventTimeMode.TIMED -> {
        val start = tag.trim()
        val end = eventEndTime()
        val startMin = parseClockMinutes(start)
        val endMin = parseClockMinutes(end, allowDayEnd = true)
        when {
            startMin != null && endMin != null && endMin <= startMin -> "$start – 次日 $end（跨午夜）"
            end.isNotEmpty() -> "$start – $end"
            else -> start
        }
    }
}

/** 24h 悬浮快捷新建按键的默认推荐起止时段：今天取下一个整/半点，其余日期默认 09:00–10:00。 */
fun suggestQuickEventSlot(
    selectedDate: LocalDate,
    today: LocalDate = LocalDate.now(),
    nowMinutes: Int = nowLocalMinutes(),
): Pair<String, String> {
    if (selectedDate != today) return "09:00" to "10:00"
    val nextSlot = (((nowMinutes + TIMELINE_SLOT_MINUTES) / TIMELINE_SLOT_MINUTES) * TIMELINE_SLOT_MINUTES)
        .coerceIn(0, TIMELINE_DAY_MINUTES - TIMELINE_SLOT_MINUTES)
    val startText = formatClockMinutes(nextSlot)
    val endText = defaultEndTimeForStart(startText, durationMinutes = 60)
    return startText to endText
}

fun parseClockMinutes(value: String?, allowDayEnd: Boolean = false): Int? {
    val clean = value?.trim().orEmpty()
    val match = Regex("^(\\d{1,2}):([0-5]\\d)(?::[0-5]\\d)?$").matchEntire(clean) ?: return null
    val hour = match.groupValues[1].toIntOrNull() ?: return null
    val minute = match.groupValues[2].toIntOrNull() ?: return null
    if (hour in 0..23) return hour * 60 + minute
    if (allowDayEnd && hour == 24 && minute == 0) return TIMELINE_DAY_MINUTES
    return null
}

fun normalizeClockString(value: String?, allowDayEnd: Boolean = false): String? {
    val minutes = parseClockMinutes(value, allowDayEnd) ?: return null
    return formatClockMinutes(minutes)
}

fun formatClockMinutes(minutes: Int): String {
    val clamped = minutes.coerceIn(0, TIMELINE_DAY_MINUTES)
    val h = clamped / 60
    val m = clamped % 60
    return String.format(Locale.ROOT, "%02d:%02d", h, m)
}

fun defaultEndTimeForStart(startClock: String, durationMinutes: Int = 60): String {
    val startMin = parseClockMinutes(startClock) ?: return ""
    val endMin = (startMin + durationMinutes).coerceAtMost(TIMELINE_DAY_MINUTES - 1)
    return formatClockMinutes(endMin)
}

fun eventSortMinuteKey(entry: Entry): Int = when (entry.eventTimeMode()) {
    EventTimeMode.ALL_DAY -> -2
    EventTimeMode.UNTIMED -> -1
    EventTimeMode.TIMED -> parseClockMinutes(entry.tag) ?: TIMELINE_DAY_MINUTES
}

// ============================================================
// 中国日历标签数据层（对齐 Windows 版 lunar.ts）
// ============================================================

enum class DayBadgeKind {
    OFFICIAL,
    FESTIVAL,
    SOLAR_TERM,
    ANNIVERSARY,
}

data class DayBadgeLabel(val text: String, val kind: DayBadgeKind)

data class OfficialDayInfo(val name: String, val isOff: Boolean)

data class Anniversary(
    val id: String = "ann-" + UUID.randomUUID().toString().take(8),
    val name: String,
    val monthDay: String, // "MM-DD"
    val remindDays: Int = 3,
)

private val SOLAR_FESTIVALS: Map<String, String> = mapOf(
    "01-01" to "元旦",
    "02-14" to "情人节",
    "03-08" to "妇女节",
    "03-12" to "植树节",
    "04-01" to "愚人节",
    "05-01" to "劳动节",
    "05-04" to "青年节",
    "06-01" to "儿童节",
    "07-01" to "建党节",
    "08-01" to "建军节",
    "09-10" to "教师节",
    "09-30" to "烈士纪念日",
    "10-01" to "国庆节",
    "10-25" to "抗美援朝",
    "10-31" to "万圣夜",
    "12-13" to "公祭日",
    "12-24" to "平安夜",
    "12-25" to "圣诞节",
)

private val LUNAR_FESTIVALS: Map<String, String> = mapOf(
    "2025-01-28" to "除夕", "2025-01-29" to "春节", "2025-02-12" to "元宵节",
    "2025-05-31" to "端午节", "2025-08-29" to "七夕", "2025-10-06" to "中秋节", "2025-10-29" to "重阳节",
    "2026-02-16" to "除夕", "2026-02-17" to "春节", "2026-03-03" to "元宵节",
    "2026-06-19" to "端午节", "2026-08-19" to "七夕", "2026-09-25" to "中秋节", "2026-10-18" to "重阳节",
    "2027-02-05" to "除夕", "2027-02-06" to "春节", "2027-02-20" to "元宵节",
    "2027-06-09" to "端午节", "2027-08-08" to "七夕", "2027-09-15" to "中秋节", "2027-10-08" to "重阳节",
    "2028-01-25" to "除夕", "2028-01-26" to "春节", "2028-02-09" to "元宵节",
    "2028-05-28" to "端午节", "2028-08-26" to "七夕", "2028-10-03" to "中秋节", "2028-10-26" to "重阳节",
)

private val SOLAR_TERMS: Map<String, String> = mapOf(
    "01-05" to "小寒", "01-20" to "大寒", "02-04" to "立春", "02-19" to "雨水",
    "03-06" to "惊蛰", "03-21" to "春分", "04-05" to "清明", "04-20" to "谷雨",
    "05-06" to "立夏", "05-21" to "小满", "06-06" to "芒种", "06-21" to "夏至",
    "07-07" to "小暑", "07-23" to "大暑", "08-08" to "立秋", "08-23" to "处暑",
    "09-08" to "白露", "09-23" to "秋分", "10-08" to "寒露", "10-24" to "霜降",
    "11-07" to "立冬", "11-22" to "小雪", "12-07" to "大雪", "12-22" to "冬至",
)

val OFFICIAL_DAYS: Map<String, OfficialDayInfo> = buildMap {
    fun range(y: Int, m: Int, d1: Int, d2: Int, name: String, off: Boolean) {
        for (d in d1..d2) {
            put(String.format(Locale.ROOT, "%04d-%02d-%02d", y, m, d), OfficialDayInfo(name, off))
        }
    }
    // 2025 法定节假日与调休
    range(2025, 1, 1, 1, "元旦", true)
    range(2025, 1, 28, 28, "除夕", true)
    range(2025, 1, 29, 31, "春节", true)
    range(2025, 2, 1, 4, "春节", true)
    put("2025-01-26", OfficialDayInfo("春节调休", false))
    put("2025-02-08", OfficialDayInfo("春节调休", false))
    range(2025, 4, 4, 6, "清明节", true)
    range(2025, 5, 1, 5, "劳动节", true)
    put("2025-04-27", OfficialDayInfo("劳动节调休", false))
    range(2025, 5, 31, 31, "端午节", true)
    range(2025, 6, 1, 2, "端午节", true)
    range(2025, 10, 1, 8, "国庆节·中秋", true)
    put("2025-09-28", OfficialDayInfo("国庆调休", false))
    put("2025-10-11", OfficialDayInfo("国庆调休", false))
    // 2026 法定节假日与调休
    range(2026, 1, 1, 3, "元旦", true)
    put("2026-01-04", OfficialDayInfo("元旦调休", false))
    range(2026, 2, 15, 23, "春节", true)
    put("2026-02-14", OfficialDayInfo("春节调休", false))
    put("2026-02-28", OfficialDayInfo("春节调休", false))
    range(2026, 4, 4, 6, "清明节", true)
    range(2026, 5, 1, 5, "劳动节", true)
    put("2026-05-09", OfficialDayInfo("劳动节调休", false))
    range(2026, 6, 19, 21, "端午节", true)
    range(2026, 9, 25, 27, "中秋节", true)
    range(2026, 10, 1, 7, "国庆节", true)
    put("2026-09-20", OfficialDayInfo("国庆调休", false))
    put("2026-10-10", OfficialDayInfo("国庆调休", false))
}

fun officialDayInfo(date: LocalDate): OfficialDayInfo? = OFFICIAL_DAYS[date.toString()]

fun parseAnniversaries(raw: String): List<Anniversary> {
    val trimmed = raw.trim()
    if (!trimmed.startsWith("[")) return emptyList()
    return runCatching {
        val wrapper = MiniJson.parseObject("{\"items\":$trimmed}")
        val arr = wrapper["items"] as? List<*> ?: return emptyList()
        buildList {
            arr.forEachIndexed { i, item ->
                val obj = item as? Map<*, *> ?: return@forEachIndexed
                val name = (obj["name"] as? String).orEmpty().trim().take(40)
                val md = normalizeMonthDay(obj["date"] as? String ?: "") ?: return@forEachIndexed
                if (name.isEmpty()) return@forEachIndexed
                val id = (obj["id"] as? String).orEmpty().ifBlank { "ann-$i-$md" }
                val remindDays = ((obj["remindDays"] as? Number)?.toInt() ?: 3).coerceIn(0, 60)
                add(Anniversary(id = id, name = name, monthDay = md, remindDays = remindDays))
            }
        }
    }.getOrDefault(emptyList())
}

fun encodeAnniversaries(list: List<Anniversary>): String {
    val rows = buildList<Map<String, Any?>> {
        list.forEach { a ->
            val md = normalizeMonthDay(a.monthDay) ?: return@forEach
            val name = a.name.trim().take(40)
            if (name.isEmpty()) return@forEach
            add(
                linkedMapOf(
                    "id" to a.id,
                    "name" to name,
                    "date" to md,
                    "remindDays" to a.remindDays.coerceIn(0, 60),
                ),
            )
        }
    }
    return MiniJson.encode(rows)
}

fun Snapshot.anniversaries(): List<Anniversary> = parseAnniversaries(option(ANNIVERSARIES_OPTION))

fun normalizeMonthDay(raw: String): String? {
    val clean = raw.trim()
    val mdPart = if (clean.matches(Regex("^\\d{4}-\\d{2}-\\d{2}$"))) clean.substring(5) else clean
    val match = Regex("^(\\d{1,2})-(\\d{1,2})$").matchEntire(mdPart) ?: return null
    val m = match.groupValues[1].toIntOrNull() ?: return null
    val d = match.groupValues[2].toIntOrNull() ?: return null
    if (runCatching { MonthDay.of(m, d) }.isFailure) return null
    return String.format(Locale.ROOT, "%02d-%02d", m, d)
}

fun anniversariesOn(list: List<Anniversary>, date: LocalDate): List<Anniversary> {
    val md = String.format(Locale.ROOT, "%02d-%02d", date.monthValue, date.dayOfMonth)
    return list.filter { it.monthDay == md }
}

fun daysToAnniversary(anniversary: Anniversary, today: LocalDate): Int {
    val parts = anniversary.monthDay.split("-")
    val month = parts.getOrNull(0)?.toIntOrNull() ?: return Int.MAX_VALUE
    val day = parts.getOrNull(1)?.toIntOrNull() ?: return Int.MAX_VALUE
    fun resolveInYear(year: Int): LocalDate {
        val maxDay = YearMonth.of(year, month).lengthOfMonth()
        return LocalDate.of(year, month, day.coerceAtMost(maxDay))
    }
    var next = resolveInYear(today.year)
    if (next.isBefore(today)) next = resolveInYear(today.year + 1)
    return ChronoUnit.DAYS.between(today, next).toInt().coerceAtLeast(0)
}

data class UpcomingAnniversary(val anniversary: Anniversary, val daysLeft: Int)

fun upcomingAnniversaries(list: List<Anniversary>, today: LocalDate): List<UpcomingAnniversary> =
    list.map { UpcomingAnniversary(it, daysToAnniversary(it, today)) }
        .filter { it.daysLeft <= it.anniversary.remindDays }
        .sortedBy { it.daysLeft }

/**
 * 日历格子底部标签（优先级对齐 Windows 版：法定休假日名 > 公历节日 > 农历节日 > 节气 > 自定义纪念日）。
 */
fun calendarDayLabel(date: LocalDate, anniversaries: List<Anniversary>): DayBadgeLabel? {
    val ds = date.toString()
    val md = ds.substring(5)
    val off = OFFICIAL_DAYS[ds]
    if (off != null && off.isOff && !off.name.contains("调休")) {
        return DayBadgeLabel(off.name.replace("·中秋", ""), DayBadgeKind.OFFICIAL)
    }
    SOLAR_FESTIVALS[md]?.let { return DayBadgeLabel(it, DayBadgeKind.FESTIVAL) }
    LUNAR_FESTIVALS[ds]?.let { return DayBadgeLabel(it, DayBadgeKind.FESTIVAL) }
    SOLAR_TERMS[md]?.let { return DayBadgeLabel(it, DayBadgeKind.SOLAR_TERM) }
    anniversariesOn(anniversaries, date).firstOrNull()?.let {
        return DayBadgeLabel(it.name, DayBadgeKind.ANNIVERSARY)
    }
    return null
}

fun chineseWeekdayShort(dayOfWeek: DayOfWeek): String = when (dayOfWeek) {
    DayOfWeek.MONDAY -> "周一"
    DayOfWeek.TUESDAY -> "周二"
    DayOfWeek.WEDNESDAY -> "周三"
    DayOfWeek.THURSDAY -> "周四"
    DayOfWeek.FRIDAY -> "周五"
    DayOfWeek.SATURDAY -> "周六"
    DayOfWeek.SUNDAY -> "周日"
}

fun weekDatesMondayFirst(anchor: LocalDate): List<LocalDate> {
    val monday = anchor.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    return List(7) { monday.plusDays(it.toLong()) }
}

// ============================================================
// 24 小时时间表统一模型与重叠分列排布引擎（对齐 Windows 版 TimelineView.tsx）
// ============================================================

data class TimelineEventItem(
    val id: String,
    val title: String,
    val date: LocalDate,
    val timeMode: EventTimeMode,
    val startMinute: Int?,
    val endMinute: Int?,
    val location: String = "",
    val note: String = "",
    val isSystem: Boolean = false,
    val sourceLabel: String? = null,
    val localEntry: Entry? = null,
    val systemOccurrence: SourcedCalendarOccurrence? = null,
    val isTodo: Boolean = false,
    val todoCompleted: Boolean = false,
    val todoPriorityName: String = "",
)

internal fun TimelineEventItem.todoPriority(): TodoPriority =
    TodoPriority.entries.firstOrNull { it.name == todoPriorityName } ?: TodoPriority.NORMAL

internal data class CalendarDayTodoSummary(
    val openCount: Int,
    val doneCount: Int,
    val maxOpenPriority: TodoPriority?,
    val hasOverdue: Boolean,
) {
    val totalCount: Int get() = openCount + doneCount
}

/** 按日期聚合本机待办摘要（供月历/跨月角标与语义播报使用）。 */
internal fun summarizeDayTodos(todos: List<Entry>, today: LocalDate): Map<String, CalendarDayTodoSummary> {
    val grouped = LinkedHashMap<String, MutableList<Entry>>()
    for (entry in todos) {
        if (entry.kind != Kind.TODO) continue
        if (entry.todoDay() == null) continue
        grouped.getOrPut(entry.day) { mutableListOf() }.add(entry)
    }
    return grouped.mapValues { (_, list) ->
        var openCount = 0
        var doneCount = 0
        var maxPrio: TodoPriority? = null
        var hasOverdue = false
        for (entry in list) {
            if (entry.flag) {
                doneCount++
            } else {
                openCount++
                val p = entry.todoDetails().priority
                if (maxPrio == null || p.ordinal > maxPrio.ordinal) {
                    maxPrio = p
                }
                val d = entry.todoDay()
                if (d != null && d < today) {
                    hasOverdue = true
                }
            }
        }
        CalendarDayTodoSummary(
            openCount = openCount,
            doneCount = doneCount,
            maxOpenPriority = maxPrio,
            hasOverdue = hasOverdue,
        )
    }
}

data class TimelineBlock(
    val item: TimelineEventItem,
    val startMinute: Int,
    val endMinute: Int,
    val visualMinutes: Int,
    val lane: Int,
    val lanes: Int,
    val isContinuation: Boolean = false,
    val continuesNextDay: Boolean = false,
)

data class TimelineDayLayout(
    val date: LocalDate,
    val allDay: List<TimelineEventItem>,
    val untimed: List<TimelineEventItem>,
    val timed: List<TimelineBlock>,
    val maxLanes: Int,
)

fun timelineColorIndex(title: String): Int {
    var hash = 0
    for (ch in title) {
        hash = hash * 31 + ch.code
    }
    return (hash.toUInt() % 5u).toInt()
}

fun Entry.toTimelineEventItem(): TimelineEventItem? {
    val parsedDay = runCatching { LocalDate.parse(day) }.getOrNull() ?: return null
    val mode = eventTimeMode()
    val startMin = if (mode == EventTimeMode.TIMED) parseClockMinutes(tag) else null
    val endMin = if (mode == EventTimeMode.TIMED) parseClockMinutes(eventEndTime(), allowDayEnd = true) else null
    return TimelineEventItem(
        id = "local:$id",
        title = title.ifBlank { "未命名日程" },
        date = parsedDay,
        timeMode = mode,
        startMinute = startMin,
        endMinute = endMin,
        location = eventLocation(),
        note = body,
        isSystem = false,
        sourceLabel = null,
        localEntry = this,
    )
}

/** 将带有效日期的本机待办映射为 24 小时时间表统一条目（全天 / 时间点 / 时间段及跨午夜）。 */
internal fun Entry.toTimelineTodoItem(): TimelineEventItem? {
    if (kind != Kind.TODO) return null
    val parsedDay = todoDay() ?: return null
    val details = todoDetails()
    val mode = when (details.timeMode()) {
        TodoTimeMode.ALL_DAY -> EventTimeMode.ALL_DAY
        TodoTimeMode.POINT, TodoTimeMode.RANGE -> EventTimeMode.TIMED
    }
    val startMin = if (mode == EventTimeMode.TIMED) parseClockMinutes(details.cleanDueTime) else null
    val endMin = if (details.hasTimeRange) parseClockMinutes(details.cleanEndTime, allowDayEnd = true) else null
    return TimelineEventItem(
        id = "todo:$id",
        title = title.ifBlank { "未命名待办" },
        date = parsedDay,
        timeMode = mode,
        startMinute = startMin,
        endMinute = endMin,
        location = details.cleanLocation,
        note = body,
        isSystem = false,
        sourceLabel = null,
        localEntry = this,
        isTodo = true,
        todoCompleted = flag,
        todoPriorityName = details.priority.name,
    )
}

/** 由本机待办生成一条可保存的新日程草稿（保持 SQLite v3 零表结构变更）。 */
internal fun Entry.toEventDraftFromTodo(now: Long = System.currentTimeMillis()): Entry {
    val d = todoDetails()
    val targetDay = day.takeIf { it.isNotBlank() && runCatching { LocalDate.parse(it) }.isSuccess }
        ?: LocalDate.now().toString()
    val startClock = d.cleanDueTime
    val hasTimed = startClock.isNotEmpty()
    val meta = if (hasTimed) {
        EventMeta(endTime = d.cleanEndTime, location = d.cleanLocation, timeMode = EventTimeMode.TIMED)
    } else {
        EventMeta(location = d.cleanLocation, timeMode = EventTimeMode.ALL_DAY)
    }
    return Entry(
        kind = Kind.EVENT,
        title = title.ifBlank { "未命名日程" },
        body = body,
        tag = if (hasTimed) startClock else "",
        day = targetDay,
        parent = meta.encode(),
        flag = !hasTimed,
        createdAt = now,
        updatedAt = now,
    )
}

/** 由本机日程生成一条可保存的新待办草稿（保持 SQLite v3 零表结构变更）。 */
internal fun Entry.toTodoDraftFromEvent(now: Long = System.currentTimeMillis()): Entry {
    val mode = eventTimeMode()
    val due = if (mode == EventTimeMode.TIMED) normalizeClockString(tag).orEmpty() else ""
    val end = if (mode == EventTimeMode.TIMED && due.isNotEmpty()) eventEndTime() else ""
    val details = TodoDetails(
        dueTime = due,
        endTime = end,
        location = eventLocation(),
    )
    return Entry(
        kind = Kind.TODO,
        title = title.ifBlank { "未命名待办" },
        body = body,
        tag = details.encode(),
        day = day.takeIf { it.isNotBlank() && runCatching { LocalDate.parse(it) }.isSuccess }.orEmpty(),
        flag = false,
        createdAt = now,
        updatedAt = now,
    )
}

fun CalendarOccurrence.formatShortTimeRange(zone: ZoneId = ZoneId.systemDefault()): String {
    if (allDay) return "全天"
    val start = Instant.ofEpochMilli(beginMillis).atZone(zone).toLocalTime()
    val startText = start.format(clockHmFormatter)
    if (endMillis <= beginMillis) return startText
    val end = Instant.ofEpochMilli(endMillis).atZone(zone).toLocalTime()
    return "$startText – ${end.format(clockHmFormatter)}"
}

fun SourcedCalendarOccurrence.toTimelineEventItemForDay(
    targetDay: LocalDate,
    zone: ZoneId = ZoneId.systemDefault(),
): TimelineEventItem? {
    if (!event.coversDay(targetDay, zone)) return null
    val titleText = event.title.ifBlank { "未命名日程" }
    if (event.allDay) {
        return TimelineEventItem(
            id = "sys:${event.key}:$targetDay",
            title = titleText,
            date = targetDay,
            timeMode = EventTimeMode.ALL_DAY,
            startMinute = null,
            endMinute = null,
            location = event.location,
            note = event.description,
            isSystem = true,
            sourceLabel = source.label,
            systemOccurrence = this,
        )
    }
    val dayStartMillis = targetDay.atStartOfDay(zone).toInstant().toEpochMilli()
    val dayEndMillis = targetDay.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    val clippedStart = maxOf(event.beginMillis, dayStartMillis)
    val clippedEnd = minOf(event.endMillis.coerceAtLeast(event.beginMillis), dayEndMillis)
    val startZdt = Instant.ofEpochMilli(clippedStart).atZone(zone)
    val startMin = if (clippedStart <= dayStartMillis) 0 else startZdt.hour * 60 + startZdt.minute
    val endMin = if (clippedEnd >= dayEndMillis) {
        TIMELINE_DAY_MINUTES
    } else {
        val endZdt = Instant.ofEpochMilli(clippedEnd).atZone(zone)
        (endZdt.hour * 60 + endZdt.minute).coerceAtLeast(startMin)
    }
    return TimelineEventItem(
        id = "sys:${event.key}:$targetDay",
        title = titleText,
        date = targetDay,
        timeMode = EventTimeMode.TIMED,
        startMinute = startMin,
        endMinute = endMin,
        location = event.location,
        note = event.description,
        isSystem = true,
        sourceLabel = source.label,
        systemOccurrence = this,
    )
}

/**
 * 24 小时时间表核心日布局算法（精确移植 Windows 版 TimelineView.layoutDay）：
 * - 分离「全天」「未定时间」「定时块」；
 * - 前一日跨午夜（end <= start 且 end > 0）的本机日程在当日 00:00..end 自动衔接续段；
 * - 当日跨午夜日程当日渲染到 24:00；
 * - 重叠事件按时间组贪心分列，释放后的泳道自动复用并计算组内最大并发列数。
 */
fun layoutTimelineDay(
    date: LocalDate,
    dayItems: List<TimelineEventItem>,
    previousDayLocalItems: List<TimelineEventItem> = emptyList(),
): TimelineDayLayout {
    val allDay = mutableListOf<TimelineEventItem>()
    val untimed = mutableListOf<TimelineEventItem>()
    val rawBlocks = mutableListOf<TimelineBlock>()

    fun addBlock(
        item: TimelineEventItem,
        start: Int,
        end: Int,
        isContinuation: Boolean = false,
        continuesNextDay: Boolean = false,
    ) {
        val safeStart = start.coerceIn(0, TIMELINE_DAY_MINUTES - 1)
        val safeEnd = end.coerceIn(safeStart, TIMELINE_DAY_MINUTES)
        val visual = minOf(TIMELINE_DAY_MINUTES - safeStart, maxOf(safeEnd - safeStart, TIMELINE_MIN_BLOCK_MINUTES))
        rawBlocks += TimelineBlock(
            item = item,
            startMinute = safeStart,
            endMinute = safeEnd,
            visualMinutes = visual,
            lane = 0,
            lanes = 1,
            isContinuation = isContinuation,
            continuesNextDay = continuesNextDay,
        )
    }

    for (prev in previousDayLocalItems) {
        if (prev.isSystem || prev.timeMode != EventTimeMode.TIMED) continue
        val s = prev.startMinute ?: continue
        val e = prev.endMinute ?: continue
        if (e in 1..s) {
            addBlock(prev, start = 0, end = e, isContinuation = true)
        }
    }

    for (item in dayItems) {
        when (item.timeMode) {
            EventTimeMode.ALL_DAY -> allDay += item
            EventTimeMode.UNTIMED -> untimed += item
            EventTimeMode.TIMED -> {
                val s = item.startMinute
                if (s == null) {
                    untimed += item
                } else {
                    val e = item.endMinute
                    when {
                        e == null -> addBlock(item, start = s, end = s)
                        e <= s && !item.isSystem -> addBlock(item, start = s, end = TIMELINE_DAY_MINUTES, continuesNextDay = true)
                        else -> addBlock(item, start = s, end = e)
                    }
                }
            }
        }
    }

    rawBlocks.sortWith(compareBy<TimelineBlock> { it.startMinute }.thenByDescending { it.endMinute }.thenBy { it.item.title })

    val result = rawBlocks.toMutableList()
    var groupStart = 0
    var groupEnd = 0
    val laneEnds = mutableListOf<Int>()
    var maxLanes = 1

    fun closeGroup(until: Int) {
        val count = laneEnds.size.coerceAtLeast(1)
        if (count > maxLanes) maxLanes = count
        for (i in groupStart until until) {
            result[i] = result[i].copy(lanes = count)
        }
        groupStart = until
        laneEnds.clear()
    }

    for (index in result.indices) {
        val block = result[index]
        if (block.startMinute >= groupEnd && index > groupStart) {
            closeGroup(index)
        }
        val freeLane = laneEnds.indexOfFirst { it <= block.startMinute }
        val assignedLane = if (freeLane < 0) {
            laneEnds.add(0)
            laneEnds.lastIndex
        } else {
            freeLane
        }
        val visualEnd = block.startMinute + block.visualMinutes
        laneEnds[assignedLane] = visualEnd
        if (visualEnd > groupEnd) groupEnd = visualEnd
        result[index] = block.copy(lane = assignedLane)
    }
    if (result.isNotEmpty()) closeGroup(result.size)

    return TimelineDayLayout(
        date = date,
        allDay = allDay,
        untimed = untimed,
        timed = result,
        maxLanes = maxLanes,
    )
}

fun formatTimelineBlockRange(block: TimelineBlock): String = when {
    block.isContinuation -> "00:00 – ${formatClockMinutes(block.endMinute)}（续）"
    block.continuesNextDay -> "${formatClockMinutes(block.startMinute)} – 次日 ${formatClockMinutes(block.item.endMinute ?: 0)}"
    block.endMinute > block.startMinute -> "${formatClockMinutes(block.startMinute)} – ${formatClockMinutes(block.endMinute)}"
    else -> formatClockMinutes(block.startMinute)
}

fun nowLocalMinutes(): Int {
    val now = LocalTime.now()
    return now.hour * 60 + now.minute
}

fun formatClockNow(time: LocalTime = LocalTime.now()): String = time.format(clockHmFormatter)

// ============================================================
// 农历与干支计算 + 日程待办统一信息源聚合
// ============================================================

private val HEAVENLY_STEMS = arrayOf("甲", "乙", "丙", "丁", "戊", "己", "庚", "辛", "壬", "癸")
private val EARTHLY_BRANCHES = arrayOf("子", "丑", "寅", "卯", "辰", "巳", "午", "未", "申", "酉", "戌", "亥")
private val CHINESE_ZODIACS = arrayOf("鼠", "牛", "虎", "兔", "龙", "蛇", "马", "羊", "猴", "鸡", "狗", "猪")
private val LUNAR_MONTH_NAMES = arrayOf("正月", "二月", "三月", "四月", "五月", "六月", "七月", "八月", "九月", "十月", "冬月", "腊月")

internal data class ChineseLunarInfo(
    val gridLabel: String,
    val isMonthFirst: Boolean,
    val monthDayText: String,
    val ganzhiLine: String,
)

/** 基于 2026-12-10（戊午日，epochDay=20797 -> idx=54，偏移 +17）精确计算日干支。 */
internal fun sexagenaryDayLabel(date: LocalDate): String {
    val idx = Math.floorMod(date.toEpochDay() + 17L, 60L).toInt()
    return "${HEAVENLY_STEMS[idx % 10]}${EARTHLY_BRANCHES[idx % 12]}日"
}

/** 五虎遁月法计算农历月干支（lunarMonthZeroBased: 0=正月 .. 10=冬月 .. 11=腊月）。 */
internal fun sexagenaryMonthLabel(yearStemIndex: Int, lunarMonthZeroBased: Int): String {
    val normalizedStem = Math.floorMod(yearStemIndex, 10)
    val normalizedMonth = Math.floorMod(lunarMonthZeroBased, 12)
    val monthStem = (normalizedStem % 5 * 2 + 2 + normalizedMonth) % 10
    val monthBranch = (normalizedMonth + 2) % 12
    return "${HEAVENLY_STEMS[monthStem]}${EARTHLY_BRANCHES[monthBranch]}"
}

internal fun formatLunarDayName(dayOfMonth: Int): String = when {
    dayOfMonth == 10 -> "初十"
    dayOfMonth == 20 -> "二十"
    dayOfMonth == 30 -> "三十"
    dayOfMonth in 1..9 -> "初" + arrayOf("一", "二", "三", "四", "五", "六", "七", "八", "九")[dayOfMonth - 1]
    dayOfMonth in 11..19 -> "十" + arrayOf("一", "二", "三", "四", "五", "六", "七", "八", "九")[dayOfMonth - 11]
    dayOfMonth in 21..29 -> "廿" + arrayOf("一", "二", "三", "四", "五", "六", "七", "八", "九")[dayOfMonth - 21]
    else -> ""
}

internal fun chineseLunarInfo(date: LocalDate, zone: ZoneId = ZoneId.systemDefault()): ChineseLunarInfo? = runCatching {
    val cal = ChineseCalendar()
    cal.timeInMillis = date.atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
    val yearCycle = (cal.get(Calendar.YEAR) - 1).coerceAtLeast(0)
    val yearStem = yearCycle % 10
    val yearBranch = yearCycle % 12
    val monthIdx = cal.get(Calendar.MONTH).coerceIn(0, 11)
    val isLeap = cal.get(ChineseCalendar.IS_LEAP_MONTH) == 1
    val dayOfMonth = cal.get(Calendar.DAY_OF_MONTH).coerceIn(1, 30)

    val monthName = (if (isLeap) "闰" else "") + LUNAR_MONTH_NAMES[monthIdx]
    val dayName = formatLunarDayName(dayOfMonth)
    val isMonthFirst = dayOfMonth == 1
    val gridLabel = if (isMonthFirst) monthName else dayName
    val yearLabel = "${HEAVENLY_STEMS[yearStem]}${EARTHLY_BRANCHES[yearBranch]}年[${CHINESE_ZODIACS[yearBranch]}]"
    val monthLabel = "${sexagenaryMonthLabel(yearStem, monthIdx)}月"
    val dayLabel = sexagenaryDayLabel(date)
    ChineseLunarInfo(
        gridLabel = gridLabel,
        isMonthFirst = isMonthFirst,
        monthDayText = "$monthName$dayName",
        ganzhiLine = "$yearLabel $monthLabel $dayLabel",
    )
}.getOrNull()

internal fun formatRelativeDayLabel(target: LocalDate, today: LocalDate): String = when (val diff = ChronoUnit.DAYS.between(today, target).toInt()) {
    0 -> "今天"
    1 -> "明天"
    2 -> "后天"
    -1 -> "昨天"
    -2 -> "前天"
    else -> if (diff > 0) "${diff}天后" else "${-diff}天前"
}

internal data class UnifiedDayDotSummary(
    val openCount: Int,
    val doneCount: Int,
    val maxOpenPriority: TodoPriority?,
    val hasOverdue: Boolean,
) {
    val totalCount: Int get() = openCount + doneCount
}

internal fun summarizeUnifiedScheduleDays(
    events: List<Entry>,
    todos: List<Entry>,
    today: LocalDate,
): Map<String, UnifiedDayDotSummary> {
    data class Acc(var open: Int = 0, var done: Int = 0, var maxPrio: TodoPriority? = null, var overdue: Boolean = false)

    val grouped = LinkedHashMap<String, Acc>()
    for (todo in todos) {
        if (todo.kind != Kind.TODO) continue
        val day = todo.todoDay() ?: continue
        val acc = grouped.getOrPut(todo.day) { Acc() }
        if (todo.flag) {
            acc.done++
        } else {
            acc.open++
            val p = todo.todoDetails().priority
            if (acc.maxPrio == null || p.ordinal > acc.maxPrio!!.ordinal) acc.maxPrio = p
            if (day < today) acc.overdue = true
        }
    }
    for (ev in events) {
        if (ev.kind != Kind.EVENT) continue
        if (runCatching { LocalDate.parse(ev.day) }.isFailure) continue
        val acc = grouped.getOrPut(ev.day) { Acc() }
        acc.open++
        if (acc.maxPrio == null) acc.maxPrio = TodoPriority.NORMAL
    }
    return grouped.mapValues { (_, acc) ->
        UnifiedDayDotSummary(
            openCount = acc.open,
            doneCount = acc.done,
            maxOpenPriority = acc.maxPrio,
            hasOverdue = acc.overdue,
        )
    }
}

internal fun Entry.unifiedDay(): LocalDate? = when (kind) {
    Kind.TODO -> todoDay()
    Kind.EVENT -> runCatching { LocalDate.parse(day) }.getOrNull()
    else -> null
}

internal fun Entry.unifiedSortMinuteKey(): Int = when (kind) {
    Kind.EVENT -> eventSortMinuteKey(this)
    Kind.TODO -> {
        val d = todoDetails()
        val base = if (d.cleanDueTime.isEmpty()) -2 else parseClockMinutes(d.cleanDueTime) ?: -1
        if (flag) base + 2000 else base
    }
    else -> Int.MAX_VALUE
}

internal fun Snapshot.unifiedItemsForDay(day: LocalDate): List<Entry> {
    val dayStr = day.toString()
    val dayTodos = get(Kind.TODO).filter { it.todoDay() == day }
    val dayEvents = get(Kind.EVENT).filter { it.day == dayStr }
    return (dayTodos + dayEvents).sortedWith(
        compareBy<Entry> { it.kind == Kind.TODO && it.flag }
            .thenBy { it.unifiedSortMinuteKey() }
            .thenByDescending { if (it.kind == Kind.TODO) it.todoDetails().priority.ordinal else TodoPriority.NORMAL.ordinal }
            .thenBy { it.title },
    )
}

internal fun Snapshot.allUnifiedScheduleItems(): List<Entry> = get(Kind.TODO) + get(Kind.EVENT)

internal fun filterUnifiedScheduleList(
    entries: List<Entry>,
    filter: TodoFilter,
    sort: TodoSort,
    query: String,
    today: LocalDate,
): List<Entry> {
    val q = query.trim()
    val filtered = entries.filter { item ->
        val completed = item.kind == Kind.TODO && item.flag
        val itemDay = when (item.kind) {
            Kind.TODO -> item.todoDay()
            Kind.EVENT -> runCatching { LocalDate.parse(item.day) }.getOrNull()
            else -> null
        }
        if (!filter.matches(completed, itemDay, today)) return@filter false
        if (q.isEmpty()) return@filter true
        val matchesCommon = item.title.contains(q, ignoreCase = true) || item.body.contains(q, ignoreCase = true)
        when (item.kind) {
            Kind.TODO -> {
                val d = item.todoDetails()
                matchesCommon || d.cleanLocation.contains(q, ignoreCase = true) ||
                    d.steps.any { it.title.contains(q, ignoreCase = true) }
            }
            Kind.EVENT -> matchesCommon || item.eventLocation().contains(q, ignoreCase = true)
            else -> matchesCommon
        }
    }
    return when (sort) {
        TodoSort.RECENT -> filtered.sortedWith(
            compareBy<Entry> { it.kind == Kind.TODO && it.flag }.thenByDescending { it.updatedAt },
        )
        TodoSort.PRIORITY -> filtered.sortedWith(
            compareBy<Entry> { it.kind == Kind.TODO && it.flag }
                .thenByDescending { if (it.kind == Kind.TODO) it.todoDetails().priority.ordinal else TodoPriority.NORMAL.ordinal }
                .thenBy { (if (it.kind == Kind.TODO) it.todoDay() else runCatching { LocalDate.parse(it.day) }.getOrNull()) ?: LocalDate.MAX }
                .thenBy {
                    val clock = if (it.kind == Kind.TODO) it.todoDetails().cleanDueTime else normalizeClockString(it.tag).orEmpty()
                    clock.ifEmpty { "24:00" }
                },
        )
        TodoSort.DUE -> filtered.sortedWith(
            compareBy<Entry> { it.kind == Kind.TODO && it.flag }
                .thenBy { (if (it.kind == Kind.TODO) it.todoDay() else runCatching { LocalDate.parse(it.day) }.getOrNull()) ?: LocalDate.MAX }
                .thenBy {
                    val clock = if (it.kind == Kind.TODO) it.todoDetails().cleanDueTime else normalizeClockString(it.tag).orEmpty()
                    clock.ifEmpty { "24:00" }
                }
                .thenByDescending { if (it.kind == Kind.TODO) it.todoDetails().priority.ordinal else TodoPriority.NORMAL.ordinal },
        )
    }
}
