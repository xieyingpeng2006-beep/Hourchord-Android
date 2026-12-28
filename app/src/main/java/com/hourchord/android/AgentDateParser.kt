package com.hourchord.android

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters
import java.util.Locale

internal enum class DayPeriod(val key: String, val label: String, val startMin: Int, val endMin: Int) {
    ALL("all", "全天", 8 * 60, 22 * 60),
    MORNING("morning", "上午", 8 * 60, 12 * 60),
    AFTERNOON("afternoon", "下午", 12 * 60, 18 * 60),
    EVENING("evening", "晚上", 18 * 60, 22 * 60);

    companion object {
        fun fromInput(raw: String?): DayPeriod = when (raw?.trim()?.lowercase(Locale.ROOT)) {
            "morning", "am", "上午", "早上", "早晨" -> MORNING
            "afternoon", "pm", "下午", "午后" -> AFTERNOON
            "evening", "night", "晚上", "晚间", "今晚" -> EVENING
            else -> ALL
        }
    }
}

internal data class ParsedScheduleDraft(
    val title: String,
    val date: String = "",
    val startTime: String = "",
    val endTime: String = "",
    val location: String = "",
    val priority: TodoPriority = TodoPriority.NORMAL,
    val repeat: TodoRepeat = TodoRepeat.NONE,
    val reminder: String = "",
    val reminderSnappedNote: String = "",
)

internal data class FreeSlot(
    val day: LocalDate,
    val startMin: Int,
    val endMin: Int,
) {
    fun durationMinutes(): Int = (endMin - startMin).coerceAtLeast(0)

    fun formatRange(): String = "${formatClockMinutes(startMin)}-${formatClockMinutes(endMin)}"
}

internal data class DayFreeSlots(
    val day: LocalDate,
    val slots: List<FreeSlot>,
    val allDayNotes: List<String> = emptyList(),
)

internal fun parseChineseInt(raw: String): Int? {
    val clean = raw.trim()
    if (clean.isEmpty()) return null
    clean.toIntOrNull()?.let { return it }
    if (clean == "两") return 2
    val digits = mapOf(
        '零' to 0, '〇' to 0, '一' to 1, '二' to 2, '两' to 2,
        '三' to 3, '四' to 4, '五' to 5, '六' to 6, '七' to 7, '八' to 8, '九' to 9,
    )
    if (clean.all { it in digits }) {
        return clean.fold(0) { acc, ch -> acc * 10 + digits.getValue(ch) }
    }
    var total = 0
    var current = 0
    var seenToken = false
    for (ch in clean) {
        when (ch) {
            in digits -> {
                current = digits.getValue(ch)
                seenToken = true
            }
            '十' -> {
                total += (if (current == 0 && !seenToken) 1 else current) * 10
                current = 0
                seenToken = true
            }
            '百' -> {
                total += (if (current == 0) 1 else current) * 100
                current = 0
                seenToken = true
            }
            else -> return null
        }
    }
    if (!seenToken) return null
    return total + current
}

private val numTokenPattern = "(?:\\d{1,3}|[零〇一二两三四五六七八九十百]{1,6})"

private val reminderExplicitRegex = Regex(
    "(?:记得)?提前\\s*($numTokenPattern)\\s*(分钟|分|小时|个小时|天|日|周|个星期|星期)(?:钟)?(?:给我|帮我)?提醒(?:我|一下)?",
)
private val reminderOnTimeRegex = Regex("(?:准时|到点|按时)提醒(?:我|一下)?")

private val repeatWeeklyExactRegex = Regex("(?:设成|设为|设置为|改成|改为)?(?:每(?:周|星期)([一二三四五六日天末])?)(?:重复)?")
private val repeatMonthlyExactRegex = Regex("(?:设成|设为|设置为|改成|改为)?每月(\\d{1,2}|[一二三四五六七八九十]{1,3})?[日号]?(?:重复)?")
private val repeatPatterns: List<Pair<Regex, TodoRepeat>> = listOf(
    Regex("(?:设成|设为|设置为|改成|改为)?(?:每个?工作日|工作日)(?:重复)?") to TodoRepeat.WEEKDAYS,
    Regex("(?:设成|设为|设置为|改成|改为)?(?:每[天日]|每日)(?:重复)?") to TodoRepeat.DAILY,
    repeatWeeklyExactRegex to TodoRepeat.WEEKLY,
    repeatMonthlyExactRegex to TodoRepeat.MONTHLY,
    Regex("(?:设成|设为|设置为|改成|改为)?每年(?:重复)?") to TodoRepeat.YEARLY,
)

private val priorityPatterns: List<Pair<Regex, TodoPriority>> = listOf(
    Regex("(?:高优先级|高优先|最优先|紧急|\\bP0\\b)", RegexOption.IGNORE_CASE) to TodoPriority.HIGH,
    Regex("(?:中优先级|中优先|\\bP1\\b)", RegexOption.IGNORE_CASE) to TodoPriority.MEDIUM,
    Regex("(?:低优先级|低优先|\\bP2\\b)", RegexOption.IGNORE_CASE) to TodoPriority.LOW,
)

private val isoDateRegex = Regex("(20\\d{2})[-/.](1?\\d)[-/.]([0-3]?\\d)")
private val fullCnDateRegex = Regex("(20\\d{2})年(1?\\d|[一二三四五六七八九十]{1,2})月([0-3]?\\d|[一二三四五六七八九十]{1,3})[日号]?")
private val monthDayCnRegex = Regex("(今年|明年|后年)?(1?\\d|[一二三四五六七八九十]{1,2})月([0-3]?\\d|[一二三四五六七八九十]{1,3})[日号]")
private val thisNextMonthDayRegex = Regex("(本月|这个月|下个月|下月)([0-3]?\\d|[一二三四五六七八九十]{1,3})[日号]")
private val daysAfterRegex = Regex("($numTokenPattern)\\s*[天日](?:之)?后")
private val relDayRegex = Regex("(大后天|后天|明天|明日|明早|明晚|今天|今日|今早|今晚)")
private val weekdayRegex = Regex("(这周|本周|下周|下下周|这星期|本星期|下星期|下下星期|周|星期)([一二三四五六日天末])")

private const val MOD_GROUP = "(?:凌晨|早上|早晨|清晨|早间|上午|中午|下午|午后|傍晚|晚上|晚间|今晚|明晚|今早|明早)"
private const val CLOCK_UNIT = "(?:\\d{1,2}[:：][0-5]\\d|(?:\\d{1,2}|[零〇一二两三四五六七八九十]{1,3})[点时](?:半|一刻|三刻|(?:\\d{1,2}|[零〇一二两三四五六七八九十]{1,3})分?)?)"
private val timeRangeRegex = Regex("($MOD_GROUP?$CLOCK_UNIT)\\s*(?:到|至|-|—|～|~)\\s*($MOD_GROUP?$CLOCK_UNIT)")
private val singleTimeRegex = Regex("$MOD_GROUP?$CLOCK_UNIT")
private val explicitLocationRegex = Regex("(?:地点|位置|教室)[：:]\\s*([^\\s，,。；;]+)|@([^\\s，,。；;]+)")
private val trailingRoomRegex = Regex("[，,]\\s*([A-Za-z]{1,4}\\d?[-_]?\\d{2,4}|[\\u4e00-\\u9fa5A-Za-z0-9]{2,16}(?:教室|会议室|实验室|图书馆|办公室|教学楼|中心|站|机场))\\s*$")

private data class DateMatchResult(val date: LocalDate, val timeHint: String, val range: IntRange)

private fun parseDayOfWeekToken(token: String): DayOfWeek? = when (token) {
    "一" -> DayOfWeek.MONDAY
    "二" -> DayOfWeek.TUESDAY
    "三" -> DayOfWeek.WEDNESDAY
    "四" -> DayOfWeek.THURSDAY
    "五" -> DayOfWeek.FRIDAY
    "六", "末" -> DayOfWeek.SATURDAY
    "日", "天" -> DayOfWeek.SUNDAY
    else -> null
}

private fun extractDate(text: String, today: LocalDate): DateMatchResult? {
    isoDateRegex.find(text)?.let { m ->
        val y = m.groupValues[1].toIntOrNull()
        val mo = m.groupValues[2].toIntOrNull()
        val d = m.groupValues[3].toIntOrNull()
        val date = if (y != null && mo != null && d != null) runCatching { LocalDate.of(y, mo, d) }.getOrNull() else null
        if (date != null) return DateMatchResult(date, "", m.range)
    }
    fullCnDateRegex.find(text)?.let { m ->
        val y = m.groupValues[1].toIntOrNull()
        val mo = parseChineseInt(m.groupValues[2])
        val d = parseChineseInt(m.groupValues[3])
        val date = if (y != null && mo != null && d != null) runCatching { LocalDate.of(y, mo, d) }.getOrNull() else null
        if (date != null) return DateMatchResult(date, "", m.range)
    }
    monthDayCnRegex.find(text)?.let { m ->
        val yearHint = m.groupValues[1]
        val mo = parseChineseInt(m.groupValues[2])
        val d = parseChineseInt(m.groupValues[3])
        if (mo != null && d != null) {
            val baseYear = when (yearHint) {
                "明年" -> today.year + 1
                "后年" -> today.year + 2
                else -> today.year
            }
            val parsed = runCatching { LocalDate.of(baseYear, mo, d) }.getOrNull()
            val resolved = if (parsed != null && yearHint.isEmpty() && parsed.isBefore(today)) {
                runCatching { LocalDate.of(baseYear + 1, mo, d) }.getOrNull() ?: parsed
            } else parsed
            if (resolved != null) return DateMatchResult(resolved, "", m.range)
        }
    }
    thisNextMonthDayRegex.find(text)?.let { m ->
        val d = parseChineseInt(m.groupValues[2])
        if (d != null) {
            val base = if (m.groupValues[1].startsWith("下")) today.plusMonths(1) else today
            val resolved = runCatching { LocalDate.of(base.year, base.monthValue, d) }.getOrNull()
            if (resolved != null) return DateMatchResult(resolved, "", m.range)
        }
    }
    daysAfterRegex.find(text)?.let { m ->
        val n = parseChineseInt(m.groupValues[1])?.takeIf { it in 0..365 }
        if (n != null) return DateMatchResult(today.plusDays(n.toLong()), "", m.range)
    }
    weekdayRegex.find(text)?.let { m ->
        val prefix = m.groupValues[1]
        val dow = parseDayOfWeekToken(m.groupValues[2])
        if (dow != null) {
            val thisMonday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
            val offsetDays = (dow.value - 1).toLong()
            val resolved = when {
                prefix.startsWith("下下") -> thisMonday.plusWeeks(2).plusDays(offsetDays)
                prefix.startsWith("下") -> thisMonday.plusWeeks(1).plusDays(offsetDays)
                prefix.startsWith("这") || prefix.startsWith("本") -> thisMonday.plusDays(offsetDays)
                else -> today.with(TemporalAdjusters.nextOrSame(dow))
            }
            return DateMatchResult(resolved, "", m.range)
        }
    }
    relDayRegex.find(text)?.let { m ->
        val tok = m.value
        val resolved = when (tok) {
            "大后天" -> today.plusDays(3)
            "后天" -> today.plusDays(2)
            "明天", "明日", "明早", "明晚" -> today.plusDays(1)
            else -> today
        }
        val hint = when (tok) {
            "明早", "今早" -> "早上"
            "明晚", "今晚" -> "晚上"
            else -> ""
        }
        return DateMatchResult(resolved, hint, m.range)
    }
    return null
}

private data class ParsedClockUnit(val clock: String, val modifier: String, val rawHour: Int)

private fun applyHourModifier(hour: Int, modifier: String): Int? {
    if (hour !in 0..24) return null
    val h = when (modifier) {
        "下午", "午后", "傍晚", "晚上", "晚间", "今晚", "明晚" -> if (hour in 1..11) hour + 12 else hour
        "中午" -> if (hour in 1..5) hour + 12 else hour
        "凌晨" -> if (hour == 12) 0 else hour
        else -> hour
    }
    return h.takeIf { it in 0..23 }
}

private fun parseClockToken(raw: String, fallbackModifier: String = ""): ParsedClockUnit? {
    val clean = raw.trim()
    val modMatch = Regex("^($MOD_GROUP)?(.*)$").matchEntire(clean) ?: return null
    val mod = modMatch.groupValues[1].ifEmpty { fallbackModifier }
    val body = modMatch.groupValues[2].trim()
    val colonMatch = Regex("^(\\d{1,2})[:：]([0-5]\\d)$").matchEntire(body)
    if (colonMatch != null) {
        val rawHour = colonMatch.groupValues[1].toIntOrNull() ?: return null
        val min = colonMatch.groupValues[2].toIntOrNull() ?: return null
        val hour = applyHourModifier(rawHour, mod) ?: return null
        return ParsedClockUnit(String.format(Locale.ROOT, "%02d:%02d", hour, min), mod, rawHour)
    }
    val cnMatch = Regex("^(\\d{1,2}|[零〇一二两三四五六七八九十]{1,3})[点时](半|一刻|三刻|(\\d{1,2}|[零〇一二两三四五六七八九十]{1,3})分?)?$").matchEntire(body)
        ?: return null
    val rawHour = parseChineseInt(cnMatch.groupValues[1]) ?: return null
    val hour = applyHourModifier(rawHour, mod) ?: return null
    val min = when (val tail = cnMatch.groupValues[2]) {
        "" -> 0
        "半" -> 30
        "一刻" -> 15
        "三刻" -> 45
        else -> parseChineseInt(cnMatch.groupValues[3])?.takeIf { it in 0..59 } ?: return null
    }
    return ParsedClockUnit(String.format(Locale.ROOT, "%02d:%02d", hour, min), mod, rawHour)
}

internal fun parseNaturalSchedule(raw: String, today: LocalDate): ParsedScheduleDraft? {
    var working = raw.trim()
    if (working.isEmpty()) return null

    var reminder = ""
    var snappedNote = ""
    reminderExplicitRegex.find(working)?.let { m ->
        val num = parseChineseInt(m.groupValues[1])
        val unit = m.groupValues[2]
        if (num != null && num >= 0) {
            val mins = when {
                unit.contains("周") || unit.contains("星期") -> num * 10080
                unit == "天" || unit == "日" -> num * 1440
                unit.contains("小时") -> num * 60
                else -> num
            }
            val snapped = nearestReminderLead(mins)
            reminder = "due:$snapped"
            if (snapped != mins) {
                snappedNote = "（已按支持的最接近档位设为${todoReminderLeadLabel(snapped)}）"
            }
            working = working.removeRange(m.range)
        }
    }
    if (reminder.isEmpty()) {
        reminderOnTimeRegex.find(working)?.let { m ->
            reminder = "due:0"
            working = working.removeRange(m.range)
        }
    }

    var repeat = TodoRepeat.NONE
    var repeatWeekdayToken = ""
    var repeatMonthlyDay: Int? = null
    for ((pattern, mode) in repeatPatterns) {
        val m = pattern.find(working)
        if (m != null) {
            repeat = mode
            if (mode == TodoRepeat.WEEKLY && m.groupValues.size > 1) {
                repeatWeekdayToken = m.groupValues[1]
            } else if (mode == TodoRepeat.MONTHLY && m.groupValues.size > 1 && m.groupValues[1].isNotEmpty()) {
                repeatMonthlyDay = parseChineseInt(m.groupValues[1])?.takeIf { it in 1..31 }
            }
            working = working.removeRange(m.range)
            break
        }
    }

    var priority = TodoPriority.NORMAL
    for ((pattern, level) in priorityPatterns) {
        val m = pattern.find(working)
        if (m != null) {
            priority = level
            working = working.removeRange(m.range)
            break
        }
    }

    var location = ""
    explicitLocationRegex.find(working)?.let { m ->
        location = (m.groupValues[1].ifBlank { m.groupValues[2] }).trim().take(TODO_LOCATION_LENGTH)
        working = working.removeRange(m.range)
    }

    val dateMatch = extractDate(working, today)
    var dayHint = ""
    var dateStr = if (dateMatch != null) {
        dayHint = dateMatch.timeHint
        working = working.removeRange(dateMatch.range)
        dateMatch.date.toString()
    } else ""
    if (dateStr.isEmpty()) {
        if (repeatWeekdayToken.isNotEmpty()) {
            dateStr = parseDayOfWeekToken(repeatWeekdayToken)
                ?.let { today.with(TemporalAdjusters.nextOrSame(it)).toString() }
                .orEmpty()
        } else if (repeatMonthlyDay != null) {
            val thisMonthDate = LocalDate.of(
                today.year,
                today.monthValue,
                repeatMonthlyDay.coerceAtMost(today.lengthOfMonth()),
            )
            val resolvedMonthly = if (!thisMonthDate.isBefore(today)) {
                thisMonthDate
            } else {
                val nextMonth = today.plusMonths(1)
                LocalDate.of(
                    nextMonth.year,
                    nextMonth.monthValue,
                    repeatMonthlyDay.coerceAtMost(nextMonth.lengthOfMonth()),
                )
            }
            dateStr = resolvedMonthly.toString()
        }
    }

    var startTime = ""
    var endTime = ""
    timeRangeRegex.find(working)?.let { m ->
        val left = parseClockToken(m.groupValues[1], dayHint)
        val rightMod = if (Regex("^$MOD_GROUP").containsMatchIn(m.groupValues[2].trim())) "" else (left?.modifier ?: dayHint)
        var right = parseClockToken(m.groupValues[2], rightMod)
        if (left != null && right != null) {
            val lMin = parseClockMinutes(left.clock) ?: 0
            var rMin = parseClockMinutes(right.clock) ?: 0
            if (rMin <= lMin && right.modifier.isEmpty() && right.rawHour in 1..11 && right.rawHour + 12 <= 23) {
                right = right.copy(clock = String.format(Locale.ROOT, "%02d:%02d", right.rawHour + 12, rMin % 60))
                rMin = parseClockMinutes(right.clock) ?: rMin
            }
            if (rMin > lMin || right.rawHour < left.rawHour) {
                startTime = left.clock
                endTime = right.clock
                working = working.removeRange(m.range)
            }
        }
    }
    if (startTime.isEmpty()) {
        singleTimeRegex.find(working)?.let { m ->
            val parsed = parseClockToken(m.value, dayHint)
            if (parsed != null) {
                startTime = parsed.clock
                working = working.removeRange(m.range)
            }
        }
    }

    if (location.isEmpty() && (dateStr.isNotEmpty() || startTime.isNotEmpty())) {
        trailingRoomRegex.find(working)?.let { m ->
            location = m.groupValues[1].trim().take(TODO_LOCATION_LENGTH)
            working = working.removeRange(m.range)
        }
    }

    val cleanedTitle = cleanScheduleTitle(working)
    if (dateStr.isEmpty() && startTime.isEmpty() && repeat == TodoRepeat.NONE && reminder.isEmpty()) return null
    return ParsedScheduleDraft(
        title = cleanedTitle,
        date = dateStr,
        startTime = startTime,
        endTime = endTime,
        location = location,
        priority = priority,
        repeat = repeat,
        reminder = reminder,
        reminderSnappedNote = snappedNote,
    )
}

private val titleLeadingVerbRegex = Regex(
    "^(?:请|麻烦)?(?:帮我|替我|给我)?(?:再)?(?:在)?(?:(?:添加|新建|创建|安排)(?:一[个条项场]|个)?|(?:加|定|设|记)(?:一[个条项场]|个|(?:日程|待办|事项|提醒))|(?:日程|待办|事项|提醒))[：:，,\\s]*",
)
private val titleRemindVerbRegex = Regex("^(?:请|麻烦)?(?:帮我|替我|给我)?提醒我?(?:去|要|得)?[：:，,\\s]*")
private val titleSetRepeatRegex = Regex("^(?:请|麻烦)?(?:帮我)?把\\s*")
private val titleTrailingFillerRegex = Regex(
    "[：:，,、。；;\\s]*(?:(?:记得|别忘了)?提醒我(?:一下)?|的(?:日程|待办|事项|提醒)|[：:，,、。；;\\s]+(?:日程|待办|事项|提醒))[：:，,、。；;\\s]*$",
)

internal fun cleanScheduleTitle(raw: String): String {
    var t = raw.trim()
    repeat(3) {
        t = t.replace(Regex("^(?:[的去：:，,、。；;\\s]+|在(?=[今明后这下本])|要(?=去))"), "")
        t = t.replace(titleRemindVerbRegex, "")
        t = t.replace(titleLeadingVerbRegex, "")
        t = t.replace(titleSetRepeatRegex, "")
        t = t.replace(titleTrailingFillerRegex, "")
        t = t.trimEnd('：', ':', '，', ',', '、', '。', '；', ';', ' ')
    }
    return t.trim().trim('"', '“', '”', '「', '」').take(120)
}

private val contextRefStripRegex = Regex(
    "(?:这些|那些|这个|那个|它们|上面|上述|刚才|前面|之前|其中|图里|图片|截图|照片|视频|文件|附件|内容|里面|帮我|待办|日程|事项|app|(?:几|[一二两三四五六七八九十百\\d]+)[条项个]|这|那|中|里|的|全|都|给|把|请)",
    RegexOption.IGNORE_CASE,
)

internal fun isContextualReferenceTitle(title: String): Boolean {
    val clean = title.trim()
    if (clean.isEmpty()) return true
    if (clean.length > 24) return false
    val remainder = clean.replace(contextRefStripRegex, "").replace(Regex("[\\s，,。：:、]"), "")
    return remainder.isEmpty() || remainder in setOf("加", "添", "记", "写", "导")
}

internal fun parseNaturalAlarm(raw: String): Pair<Int, Int>? {
    val clean = raw.trim()
    parseAgentAlarm(clean)?.let { return it }
    val stripped = relDayRegex.replace(clean, "").trim().ifEmpty { clean }
    val unitMatch = singleTimeRegex.find(stripped) ?: return null
    val hint = when {
        clean.contains("明早") || clean.contains("今早") -> "早上"
        clean.contains("明晚") || clean.contains("今晚") -> "晚上"
        else -> ""
    }
    val parsed = parseClockToken(unitMatch.value, hint) ?: return null
    val parts = parsed.clock.split(':')
    val h = parts[0].toIntOrNull() ?: return null
    val m = parts[1].toIntOrNull() ?: return null
    return h to m
}

internal fun parseNaturalTimerSeconds(raw: String): Pair<Int, String>? {
    val clean = raw.trim()
    if (clean.contains("半小时") || clean.contains("半个小时")) {
        val label = clean.replace(Regex("半个?小时"), "").trim('：', ':', '，', ',', ' ', '的')
        return 1800 to label
    }
    val m = Regex("^($numTokenPattern)\\s*(秒钟?|分钟?|小时|个小时)(?:的)?(?:倒?计时(?:器)?)?(?:[：:，,\\s]*(.+))?$")
        .matchEntire(clean) ?: return null
    val num = parseChineseInt(m.groupValues[1])?.takeIf { it > 0 } ?: return null
    val unit = m.groupValues[2]
    val seconds = when {
        unit.startsWith("秒") -> num
        unit.startsWith("分") -> num * 60
        unit.contains("小时") -> num * 3600
        else -> return null
    }.takeIf { it in 1..86_400 } ?: return null
    val label = m.groupValues[3].trim()
    return seconds to label
}

internal fun computeFreeSlots(
    snapshot: Snapshot,
    start: LocalDate,
    end: LocalDate,
    durationMinutes: Int = 60,
    period: DayPeriod = DayPeriod.ALL,
): List<DayFreeSlots> {
    val minDur = durationMinutes.coerceIn(15, 720)
    val safeEnd = if (end.isBefore(start)) start else minOf(end, start.plusDays(13))
    val result = mutableListOf<DayFreeSlots>()
    var day = start
    while (!day.isAfter(safeEnd)) {
        val items = snapshot.unifiedItemsForDay(day)
        val busy = mutableListOf<Pair<Int, Int>>()
        val allDayNotes = mutableListOf<String>()
        items.forEach { entry ->
            if (entry.kind == Kind.TODO) {
                if (entry.flag) return@forEach
                val d = entry.todoDetails()
                val startMin = parseClockMinutes(d.cleanDueTime)
                if (startMin == null) {
                    allDayNotes += entry.title
                } else {
                    val rawEnd = parseClockMinutes(d.cleanEndTime, allowDayEnd = true)
                    val endMin = when {
                        rawEnd == null -> (startMin + 60).coerceAtMost(TIMELINE_DAY_MINUTES)
                        rawEnd <= startMin -> TIMELINE_DAY_MINUTES
                        else -> rawEnd
                    }
                    busy += startMin to endMin
                }
            } else if (entry.kind == Kind.EVENT) {
                if (entry.eventTimeMode() == EventTimeMode.ALL_DAY) {
                    allDayNotes += entry.title
                } else {
                    val startMin = parseClockMinutes(entry.tag) ?: return@forEach
                    val rawEnd = parseClockMinutes(entry.eventEndTime(), allowDayEnd = true)
                    val endMin = when {
                        rawEnd == null -> (startMin + 60).coerceAtMost(TIMELINE_DAY_MINUTES)
                        rawEnd <= startMin -> TIMELINE_DAY_MINUTES
                        else -> rawEnd
                    }
                    busy += startMin to endMin
                }
            }
        }
        val clipped = busy.mapNotNull { (s, e) ->
            val cs = maxOf(s, period.startMin)
            val ce = minOf(e, period.endMin)
            if (ce > cs) cs to ce else null
        }.sortedBy { it.first }
        val merged = mutableListOf<Pair<Int, Int>>()
        for (interval in clipped) {
            if (merged.isEmpty() || interval.first > merged.last().second) {
                merged += interval
            } else {
                val last = merged.removeAt(merged.lastIndex)
                merged += last.first to maxOf(last.second, interval.second)
            }
        }
        val free = mutableListOf<FreeSlot>()
        var cursor = period.startMin
        for ((bs, be) in merged) {
            if (bs - cursor >= minDur) free += FreeSlot(day, cursor, bs)
            cursor = maxOf(cursor, be)
        }
        if (period.endMin - cursor >= minDur) free += FreeSlot(day, cursor, period.endMin)
        result += DayFreeSlots(day, free, allDayNotes)
        day = day.plusDays(1)
    }
    return result
}

internal fun formatFreeSlotsReply(days: List<DayFreeSlots>, durationMinutes: Int, period: DayPeriod): String {
    if (days.isEmpty()) return "没有可检查的日期范围。"
    val lines = days.map { d ->
        val dow = chineseWeekdayFull(d.day.dayOfWeek).replace("星期", "周")
        val slotsText = if (d.slots.isEmpty()) {
            "无 ${durationMinutes} 分钟以上空档"
        } else {
            d.slots.take(3).joinToString("、") { it.formatRange() }
        }
        val note = if (d.allDayNotes.isNotEmpty()) "（另有全天：${d.allDayNotes.take(2).joinToString("、")}）" else ""
        "${d.day.monthValue}月${d.day.dayOfMonth}日 $dow：$slotsText$note"
    }
    val prefix = if (period == DayPeriod.ALL) "" else "${period.label}"
    return "按本机日程与未完成待办检查${prefix}空闲时段（至少 ${durationMinutes} 分钟）：\n" + lines.joinToString("\n")
}
