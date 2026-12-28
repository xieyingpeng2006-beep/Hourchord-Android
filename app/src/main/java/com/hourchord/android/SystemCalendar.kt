package com.hourchord.android

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.os.CancellationSignal
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.ExtendedProperties
import android.provider.CalendarContract.Instances
import androidx.core.content.ContextCompat
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.TreeSet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

const val SYSTEM_CALENDAR_OPTION = "calendar.read_source"
const val SYSTEM_CALENDAR_ALL = "all"
const val SYSTEM_CALENDAR_READ_ALL_OPTION = "calendar.read_all"
private const val MAX_CALENDAR_OCCURRENCES = 2000

private val calendarFingerprintPattern = Regex("[0-9a-f]{64}")
private val todoCalendarKeywordRegex = Regex(
    "(待办|任务|提醒|\\btasks?\\b|\\bto-?dos?\\b|\\breminders?\\b)",
    RegexOption.IGNORE_CASE,
)
private val todoTitlePrefixRegex = Regex(
    "^\\s*(\\[[ xX✓✔]]|[☐☑✓✔✅]|(待办|任务|todo|task)\\s*[:：\\-])",
    RegexOption.IGNORE_CASE,
)
private val todoCompletedPrefixRegex = Regex(
    "^\\s*(\\[[xX✓✔]]|[☑✓✔✅]|已完成\\s*[:：\\-])",
    RegexOption.IGNORE_CASE,
)
private val todoPackageHintRegex = Regex(
    "(todo|to_do|task|reminder|checklist)",
    RegexOption.IGNORE_CASE,
)

enum class CalendarEntryKind(val label: String) {
    EVENT("日程"),
    TODO("待办"),
}

enum class CalendarGroupMode(val label: String) {
    BY_MONTH("按月"),
    BY_YEAR("按年"),
}

data class CalendarTimeGroup(
    val key: String,
    val title: String,
    val badge: String?,
    val items: List<SourcedCalendarOccurrence>,
)

fun Snapshot.systemCalendarReadAll(): Boolean = option(SYSTEM_CALENDAR_READ_ALL_OPTION) == "on"

data class SystemCalendarKey(val id: Long, val fingerprint: String) {
    fun encode(): String = "$id:$fingerprint"

    companion object {
        fun decode(value: String): SystemCalendarKey? {
            val id = value.substringBefore(':').toLongOrNull()?.takeIf { it >= 0 } ?: return null
            val fingerprint = value.substringAfter(':', "")
            return fingerprint.takeIf(calendarFingerprintPattern::matches)?.let { SystemCalendarKey(id, it) }
        }
    }
}

fun calendarFingerprint(accountType: String, accountName: String, name: String, owner: String): String =
    MessageDigest.getInstance("SHA-256")
        .digest(listOf(accountType, accountName, name, owner).joinToString("") { "${it.length}:$it" }.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

internal fun isTodoCalendarMetadata(displayName: String, accountName: String, internalName: String): Boolean {
    val combined = listOf(displayName, internalName).joinToString(" ")
    return todoCalendarKeywordRegex.containsMatchIn(combined) ||
        todoCalendarKeywordRegex.containsMatchIn(accountName.substringBefore('@'))
}

internal fun classifyCalendarEntry(
    sourceIsTodo: Boolean,
    title: String,
    description: String,
    customAppPackage: String = "",
    customAppUri: String = "",
    hasEndOrDuration: Boolean = true,
    allDay: Boolean = false,
    extendedTodoHint: Boolean = false,
    extendedCompleted: Boolean = false,
): Pair<CalendarEntryKind, Boolean> {
    val hasTitleTodoPrefix = todoTitlePrefixRegex.containsMatchIn(title)
    val hasAppTodoHint = todoPackageHintRegex.containsMatchIn(customAppPackage) ||
        todoPackageHintRegex.containsMatchIn(customAppUri)
    val hasStandaloneReminderHint = !hasEndOrDuration && !allDay &&
        (todoCalendarKeywordRegex.containsMatchIn(title) || todoCalendarKeywordRegex.containsMatchIn(description))
    val isTodo = sourceIsTodo || extendedTodoHint || hasTitleTodoPrefix || hasAppTodoHint || hasStandaloneReminderHint
    val completed = extendedCompleted || (isTodo && todoCompletedPrefixRegex.containsMatchIn(title))
    return (if (isTodo) CalendarEntryKind.TODO else CalendarEntryKind.EVENT) to completed
}

data class SystemCalendarSource(
    val key: SystemCalendarKey,
    val name: String,
    val account: String,
    val isDeviceLocal: Boolean,
    val color: Int? = null,
    val isTodoCalendar: Boolean = false,
    val isWritable: Boolean = false,
) {
    val label: String get() = when {
        isDeviceLocal && name.equals("Local calendar", ignoreCase = true) -> "手机本地日历"
        isDeviceLocal || name.equals(account, ignoreCase = true) -> name
        else -> "$name · $account"
    }
}

data class CalendarOccurrence(
    val eventId: Long,
    val title: String,
    val beginMillis: Long,
    val endMillis: Long,
    val allDay: Boolean,
    val location: String = "",
    val description: String = "",
    val rrule: String = "",
    val organizer: String = "",
    val eventTimezone: String = "",
    val displayColor: Int? = null,
    val status: Int? = null,
    val entryKind: CalendarEntryKind = CalendarEntryKind.EVENT,
    val completed: Boolean = false,
) {
    val key: String get() = "$eventId:$beginMillis"

    fun startDay(zone: ZoneId): LocalDate =
        Instant.ofEpochMilli(beginMillis).atZone(if (allDay) ZoneOffset.UTC else zone).toLocalDate()

    fun lastAllDayDate(): LocalDate {
        val start = startDay(ZoneOffset.UTC)
        if (endMillis <= beginMillis) return start
        return maxOf(start, Instant.ofEpochMilli(endMillis - 1).atZone(ZoneOffset.UTC).toLocalDate())
    }

    fun endDay(zone: ZoneId): LocalDate {
        if (allDay) return lastAllDayDate()
        if (endMillis <= beginMillis) return startDay(zone)
        return maxOf(startDay(zone), Instant.ofEpochMilli(endMillis - 1).atZone(zone).toLocalDate())
    }

    fun coversDay(day: LocalDate, zone: ZoneId): Boolean {
        val first = startDay(zone)
        val last = endDay(zone)
        return !day.isBefore(first) && !day.isAfter(last)
    }
}

/**
 * 通用系统日历查询时间窗口，默认覆盖当天起前后各 6 个月，也可按需扩展为完整读取或单月/单周。
 */
data class CalendarReadRange(
    val startDay: LocalDate,
    val endExclusive: LocalDate,
    val zone: ZoneId,
) {
    init {
        require(!endExclusive.isBefore(startDay)) { "endExclusive must not precede startDay" }
    }

    private val localBegin = startDay.atStartOfDay(zone).toInstant().toEpochMilli()
    private val localEnd = endExclusive.atStartOfDay(zone).toInstant().toEpochMilli()
    private val utcBegin = startDay.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    private val utcEnd = endExclusive.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    val queryBeginMillis: Long = minOf(localBegin, utcBegin)
    val queryEndMillis: Long = maxOf(localEnd, utcEnd)
    internal val outsideStartCutoff: Long = maxOf(localBegin, utcBegin)
    internal val outsideEndCutoff: Long = minOf(localEnd, utcEnd)

    fun includes(occurrence: CalendarOccurrence): Boolean {
        val (start, end) = if (occurrence.allDay) utcBegin to utcEnd else localBegin to localEnd
        return occurrence.beginMillis < end &&
            (occurrence.endMillis > start || occurrence.beginMillis in start until end)
    }

    companion object {
        /** 默认范围：当天起前 6 个月至后 6 个月（含边界当日）。 */
        fun halfYear(today: LocalDate, zone: ZoneId): CalendarReadRange =
            CalendarReadRange(today.minusMonths(6), today.plusMonths(6).plusDays(1), zone)

        /** 全部读取时的主实例展开范围（配合窗口外单次事件补查）。 */
        fun full(today: LocalDate, zone: ZoneId): CalendarReadRange =
            CalendarReadRange(today.minusYears(5), today.plusYears(5), zone)

        fun upcoming(today: LocalDate, zone: ZoneId, readAll: Boolean = true): CalendarReadRange =
            CalendarReadRange(today, if (readAll) today.plusYears(5) else today.plusMonths(6).plusDays(1), zone)

        fun month(month: YearMonth, zone: ZoneId): CalendarReadRange =
            CalendarReadRange(month.atDay(1), month.plusMonths(1).atDay(1), zone)

        fun week(firstDay: LocalDate, zone: ZoneId): CalendarReadRange =
            CalendarReadRange(firstDay, firstDay.plusDays(7), zone)
    }
}

/**
 * 保留既有七天窗口类型兼容旧单测，内部委托给通用 CalendarReadRange。
 */
data class CalendarReadWeek(val firstDay: LocalDate, val zone: ZoneId) {
    val nextWeek: LocalDate = firstDay.plusDays(7)
    val range: CalendarReadRange = CalendarReadRange(firstDay, nextWeek, zone)
    val queryBeginMillis: Long = range.queryBeginMillis
    val queryEndMillis: Long = range.queryEndMillis

    fun includes(occurrence: CalendarOccurrence): Boolean = range.includes(occurrence)
}

data class SourcedCalendarOccurrence(val source: SystemCalendarSource, val event: CalendarOccurrence)

data class SystemCalendarRead(
    val sources: List<SystemCalendarSource>,
    val occurrences: List<SourcedCalendarOccurrence>,
    val truncated: Boolean = false,
)

/**
 * 按距离今天由近到远排序的比较器：
 * 1. 今天及未来事项优先，按开始日期/时刻升序由近到远（今天 -> 明天 -> 下月）；
 * 2. 已过去事项紧随其后，按结束日期/开始时刻降序由近到远（昨天 -> 上月 -> 去年）。
 */
internal fun nearestCalendarComparator(today: LocalDate, zone: ZoneId): Comparator<SourcedCalendarOccurrence> =
    Comparator { a, b ->
        val aEnd = a.event.endDay(zone)
        val bEnd = b.event.endDay(zone)
        val aPast = aEnd.isBefore(today)
        val bPast = bEnd.isBefore(today)
        if (aPast != bPast) return@Comparator if (aPast) 1 else -1

        val aStart = a.event.startDay(zone)
        val bStart = b.event.startDay(zone)
        if (!aPast) {
            val aEffective = if (aStart.isBefore(today)) today else aStart
            val bEffective = if (bStart.isBefore(today)) today else bStart
            aEffective.compareTo(bEffective).takeIf { it != 0 }?.let { return@Comparator it }
            b.event.allDay.compareTo(a.event.allDay).takeIf { it != 0 }?.let { return@Comparator it }
            a.event.beginMillis.compareTo(b.event.beginMillis).takeIf { it != 0 }?.let { return@Comparator it }
        } else {
            aEnd.compareTo(bEnd).let { -it }.takeIf { it != 0 }?.let { return@Comparator it }
            aStart.compareTo(bStart).let { -it }.takeIf { it != 0 }?.let { return@Comparator it }
            b.event.beginMillis.compareTo(a.event.beginMillis).takeIf { it != 0 }?.let { return@Comparator it }
        }
        a.event.eventId.compareTo(b.event.eventId).takeIf { it != 0 }?.let { return@Comparator it }
        a.source.key.id.compareTo(b.source.key.id)
    }

/**
 * 将系统日历日程/待办按「按月」或「按年」分组，组间与组内均严格按时间由近到远排列。
 */
internal fun groupCalendarOccurrences(
    items: List<SourcedCalendarOccurrence>,
    mode: CalendarGroupMode,
    today: LocalDate,
    zone: ZoneId,
): List<CalendarTimeGroup> {
    if (items.isEmpty()) return emptyList()
    val sorted = items.sortedWith(nearestCalendarComparator(today, zone))
    return when (mode) {
        CalendarGroupMode.BY_MONTH -> {
            val currentMonth = YearMonth.from(today)
            val grouped = sorted.groupBy { row ->
                val start = row.event.startDay(zone)
                val end = row.event.endDay(zone)
                val effective = if (start.isBefore(today) && !end.isBefore(today)) today else start
                YearMonth.from(effective)
            }
            val orderedMonths = grouped.keys.sortedWith { a, b ->
                val aPast = a.isBefore(currentMonth)
                val bPast = b.isBefore(currentMonth)
                when {
                    aPast != bPast -> if (aPast) 1 else -1
                    !aPast -> a.compareTo(b)
                    else -> b.compareTo(a)
                }
            }
            orderedMonths.map { ym ->
                val badge = when {
                    ym == currentMonth -> "本月"
                    ym.isBefore(currentMonth) -> "较早"
                    else -> null
                }
                CalendarTimeGroup(
                    key = "m:$ym",
                    title = "${ym.year}年${ym.monthValue}月",
                    badge = badge,
                    items = grouped.getValue(ym),
                )
            }
        }
        CalendarGroupMode.BY_YEAR -> {
            val currentYear = today.year
            val grouped = sorted.groupBy { row ->
                val start = row.event.startDay(zone)
                val end = row.event.endDay(zone)
                val effective = if (start.isBefore(today) && !end.isBefore(today)) today else start
                effective.year
            }
            val orderedYears = grouped.keys.sortedWith { a, b ->
                val aPast = a < currentYear
                val bPast = b < currentYear
                when {
                    aPast != bPast -> if (aPast) 1 else -1
                    !aPast -> a.compareTo(b)
                    else -> b.compareTo(a)
                }
            }
            orderedYears.map { year ->
                val badge = when {
                    year == currentYear -> "今年"
                    year < currentYear -> "往年"
                    else -> null
                }
                CalendarTimeGroup(
                    key = "y:$year",
                    title = "${year}年",
                    badge = badge,
                    items = grouped.getValue(year),
                )
            }
        }
    }
}

/**
 * 将本机日程/待办 Entry 按距离今天由近到远排序：
 * 今天及未来升序优先 -> 过去日期降序次之 -> 无日期按最近更新时间降序垫底。
 */
internal fun sortEntriesNearestFirst(items: List<Entry>, today: LocalDate): List<Entry> =
    items.sortedWith { a, b ->
        val aDay = a.day.takeIf { it.isNotBlank() }?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        val bDay = b.day.takeIf { it.isNotBlank() }?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        when {
            aDay == null && bDay == null -> b.updatedAt.compareTo(a.updatedAt)
            aDay == null -> 1
            bDay == null -> -1
            else -> {
                val aPast = aDay.isBefore(today)
                val bPast = bDay.isBefore(today)
                when {
                    aPast != bPast -> if (aPast) 1 else -1
                    !aPast -> aDay.compareTo(bDay).takeIf { it != 0 } ?: a.tag.compareTo(b.tag)
                    else -> bDay.compareTo(aDay).takeIf { it != 0 } ?: b.tag.compareTo(a.tag)
                }
            }
        }
    }

internal class CalendarOccurrenceLimit(
    zone: ZoneId,
    private val limit: Int = MAX_CALENDAR_OCCURRENCES,
    referenceDay: LocalDate? = null,
) {
    private val rows = TreeSet(
        if (referenceDay != null) {
            nearestCalendarComparator(referenceDay, zone)
        } else {
            compareBy<SourcedCalendarOccurrence> { it.event.startDay(zone) }
                .thenByDescending { it.event.allDay }
                .thenBy { it.event.beginMillis }
                .thenBy { it.event.eventId }
                .thenBy { it.source.key.id }
        },
    )
    var truncated = false
        private set

    fun add(row: SourcedCalendarOccurrence) {
        if (rows.add(row) && rows.size > limit) {
            rows.pollLast()
            truncated = true
        }
    }

    fun currentRows(sources: List<SystemCalendarSource>): List<SourcedCalendarOccurrence> {
        val byKey = sources.associateBy { it.key }
        return rows.mapNotNull { row -> byKey[row.source.key]?.let { row.copy(source = it) } }
    }
}

internal fun SourcedCalendarOccurrence.matchesCalendarQuery(query: String): Boolean =
    query.isEmpty() || event.title.contains(query, ignoreCase = true) || event.location.contains(query, ignoreCase = true) ||
        event.description.contains(query, ignoreCase = true) || event.organizer.contains(query, ignoreCase = true) ||
        source.label.contains(query, ignoreCase = true) || event.entryKind.label.contains(query, ignoreCase = true)

fun formatCalendarRRule(rrule: String): String {
    val clean = rrule.trim()
    if (clean.isEmpty()) return ""
    val parts = clean.split(';').mapNotNull { segment ->
        val idx = segment.indexOf('=')
        if (idx <= 0) null else segment.substring(0, idx).uppercase() to segment.substring(idx + 1).uppercase()
    }.toMap()
    val interval = parts["INTERVAL"]?.toIntOrNull()?.takeIf { it > 1 }
    val freqLabel = when (parts["FREQ"]) {
        "DAILY" -> if (interval != null) "每 $interval 天重复" else "每天重复"
        "WEEKLY" -> if (interval != null) "每 $interval 周重复" else "每周重复"
        "MONTHLY" -> if (interval != null) "每 $interval 个月重复" else "每月重复"
        "YEARLY" -> if (interval != null) "每 $interval 年重复" else "每年重复"
        else -> return "重复日程"
    }
    val count = parts["COUNT"]?.toIntOrNull()?.takeIf { it > 0 }?.let { " · 共 $it 次" }.orEmpty()
    return freqLabel + count
}

fun formatCalendarStatus(status: Int?): String? = when (status) {
    Events.STATUS_CONFIRMED -> "已确认"
    Events.STATUS_TENTATIVE -> "待定"
    else -> null
}

fun Context.hasCalendarReadPermission(): Boolean =
    ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

private data class ExtendedTodoFlags(
    val isTodo: Boolean = false,
    val completed: Boolean = false,
)

class SystemCalendarReader(context: Context) {
    private val appContext = context.applicationContext
    private val resolver = appContext.contentResolver
    private val eventProjection = arrayOf(
        Events._ID,
        Events.TITLE,
        Events.DTSTART,
        Events.DTEND,
        Events.ALL_DAY,
        Events.CALENDAR_ID,
        Events.EVENT_LOCATION,
        Events.DESCRIPTION,
        Events.RRULE,
        Events.ORGANIZER,
        Events.EVENT_TIMEZONE,
        Events.DISPLAY_COLOR,
        Events.STATUS,
        Events.DURATION,
        Events.CUSTOM_APP_PACKAGE,
        Events.CUSTOM_APP_URI,
    )


    suspend fun week(key: SystemCalendarKey?, window: CalendarReadWeek): SystemCalendarRead? =
        readRange(key, window.range, includeOutOfWindowSingles = false)

    /**
     * 读取指定范围的系统日历日程与待办；
     * 当 includeOutOfWindowSingles 为 true 时，还会补充窗口外的全部历史/远期单次日程与待办。
     */
    suspend fun readRange(
        key: SystemCalendarKey?,
        window: CalendarReadRange,
        includeOutOfWindowSingles: Boolean = false,
        query: String = "",
    ): SystemCalendarRead? = read { signal ->
        val before = listSources(signal, key?.id).filter { key == null || it.key == key }
        if (key != null && before.isEmpty()) return@read null
        if (before.isEmpty()) return@read SystemCalendarRead(emptyList(), emptyList())
        val byId = before.associateBy { it.key.id }
        val rows = CalendarOccurrenceLimit(window.zone, referenceDay = LocalDate.now(window.zone))
        val cleanQuery = query.trim()
        val rawCollected = ArrayList<Pair<Long, CalendarOccurrence>>()
        val collect: (Long, CalendarOccurrence) -> Unit = { id, event ->
            if (byId.containsKey(id)) rawCollected.add(id to event)
        }
        before.map { it.key.id }.chunked(300).forEach { ids ->
            readOccurrences(ids, byId, window, signal, collect)
            readWindowPointEvents(ids, byId, window, signal, collect)
            if (includeOutOfWindowSingles) readNonRecurringEvents(ids, byId, window, signal, collect)
        }
        val extendedFlags = readExtendedTodoFlags(rawCollected.map { it.second.eventId }.distinct(), signal)
        rawCollected.forEach { (calId, rawEvent) ->
            val source = byId[calId] ?: return@forEach
            val ext = extendedFlags[rawEvent.eventId]
            val finalEvent = if (ext != null && (ext.isTodo || ext.completed)) {
                rawEvent.copy(
                    entryKind = if (ext.isTodo) CalendarEntryKind.TODO else rawEvent.entryKind,
                    completed = rawEvent.completed || ext.completed,
                )
            } else rawEvent
            val row = SourcedCalendarOccurrence(source, finalEvent)
            if (row.matchesCalendarQuery(cleanQuery)) rows.add(row)
        }
        signal.throwIfCanceled()
        val current = listSources(signal, key?.id).filter { byId[it.key.id]?.key == it.key }
        if (key != null && current.isEmpty()) return@read null
        SystemCalendarRead(current, rows.currentRows(current), rows.truncated)
    }

    @SuppressLint("MissingPermission")
    internal suspend fun findEvent(link: CalendarViewLink, zone: ZoneId): SourcedCalendarOccurrence? {
        val eventId = link.eventId ?: return null
        val base = read { signal ->
            val sources = listSources(signal).associateBy { it.key.id }
            if (sources.isEmpty()) return@read null
            val uri = ContentUris.withAppendedId(Events.CONTENT_URI, eventId)
            var item: SourcedCalendarOccurrence? = null
            resolver.query(uri, eventProjection, null, null, null, signal)?.use { cursor ->
                collectRows(cursor, sources, null, inside = true, signal) { calendarId, raw ->
                    val source = sources[calendarId]
                    if (source != null && raw.status != Events.STATUS_CANCELED) {
                        val task = readExtendedTodoFlags(listOf(eventId), signal)[eventId]
                        val event = if (task == null) raw else raw.copy(
                            entryKind = if (task.isTodo) CalendarEntryKind.TODO else raw.entryKind,
                            completed = raw.completed || task.completed,
                        )
                        item = SourcedCalendarOccurrence(source, event)
                    }
                }
            }
            item
        } ?: return null
        val begin = link.beginMillis ?: return base
        if (begin == base.event.beginMillis || base.event.rrule.isBlank()) return base
        val day = Instant.ofEpochMilli(begin).atZone(if (base.event.allDay) ZoneOffset.UTC else zone).toLocalDate()
        val range = CalendarReadRange(day, day.plusDays(1), zone)
        return readRange(base.source.key, range)?.occurrences?.firstOrNull {
            it.event.eventId == eventId && it.event.beginMillis == begin
        } ?: base
    }

    private fun <T> readWithPermission(block: () -> T): T {
        if (!appContext.hasCalendarReadPermission()) throw SecurityException("Calendar permission is unavailable")
        val result = block()
        if (!appContext.hasCalendarReadPermission()) throw SecurityException("Calendar permission is unavailable")
        return result
    }

    private suspend fun <T> read(block: (CancellationSignal) -> T): T = withContext(Dispatchers.IO) {
        suspendCancellableCoroutine { result ->
            val signal = CancellationSignal()
            result.invokeOnCancellation { signal.cancel() }
            val outcome = try {
                signal.throwIfCanceled()
                Result.success(readWithPermission { block(signal) })
            } catch (error: Exception) {
                Result.failure(error)
            }
            result.resumeWith(outcome)
        }
    }

    @SuppressLint("MissingPermission")
    private fun listSources(signal: CancellationSignal, id: Long? = null): List<SystemCalendarSource> {
        val projection = arrayOf(
            Calendars._ID,
            Calendars.CALENDAR_DISPLAY_NAME,
            Calendars.ACCOUNT_NAME,
            Calendars.ACCOUNT_TYPE,
            Calendars.NAME,
            Calendars.OWNER_ACCOUNT,
            Calendars.CALENDAR_COLOR,
            Calendars.VISIBLE,
            Calendars.CALENDAR_ACCESS_LEVEL,
        )
        val filter = "${Calendars.CALENDAR_ACCESS_LEVEL} >= ?" +
            if (id == null) "" else " AND ${Calendars._ID} = ?"
        val args = listOfNotNull(Calendars.CAL_ACCESS_READ.toString(), id?.toString()).toTypedArray()
        return checkNotNull(resolver.query(Calendars.CONTENT_URI, projection, filter, args, null, signal)).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    signal.throwIfCanceled()
                    val account = cursor.getString(2).orEmpty()
                    val type = cursor.getString(3).orEmpty()
                    val name = cursor.getString(4).orEmpty()
                    val label = cursor.getString(1).orEmpty().ifBlank { name.ifBlank { "未命名日历" } }
                    val visible = cursor.getInt(7) == 1
                    val isTodoCal = isTodoCalendarMetadata(label, account, name)
                    // 保留隐藏普通日历过滤，同时纳入系统日历中专门承载待办/任务/提醒的可读日历
                    if (!visible && !isTodoCal) continue
                    val identity = calendarFingerprint(type, account, name, cursor.getString(5).orEmpty())
                    val key = SystemCalendarKey(cursor.getLong(0), identity)
                    val isDeviceLocal = type == CalendarContract.ACCOUNT_TYPE_LOCAL
                    val ownerLabel = if (isDeviceLocal) "设备本地" else account.ifBlank { "设备日历账号" }
                    val color = if (cursor.isNull(6)) null else cursor.getInt(6)
                    val isWritable = cursor.getInt(8) >= Calendars.CAL_ACCESS_CONTRIBUTOR
                    add(SystemCalendarSource(key, label, ownerLabel, isDeviceLocal, color, isTodoCal, isWritable))
                }
            }.sortedWith(compareBy(SystemCalendarSource::name, SystemCalendarSource::account))
        }
    }

    @SuppressLint("MissingPermission")
    private fun readOccurrences(
        ids: List<Long>,
        sourcesById: Map<Long, SystemCalendarSource>,
        window: CalendarReadRange,
        signal: CancellationSignal,
        collect: (Long, CalendarOccurrence) -> Unit,
    ) {
        val uri = Instances.CONTENT_URI.buildUpon().apply {
            ContentUris.appendId(this, window.queryBeginMillis)
            ContentUris.appendId(this, window.queryEndMillis)
        }.build()
        val projection = arrayOf(
            Instances.EVENT_ID,
            Instances.TITLE,
            Instances.BEGIN,
            Instances.END,
            Instances.ALL_DAY,
            Instances.CALENDAR_ID,
            Events.EVENT_LOCATION,
            Events.DESCRIPTION,
            Events.RRULE,
            Events.ORGANIZER,
            Events.EVENT_TIMEZONE,
            Instances.DISPLAY_COLOR,
            Events.STATUS,
            Events.DURATION,
            Events.CUSTOM_APP_PACKAGE,
            Events.CUSTOM_APP_URI,
        )
        val placeholders = ids.joinToString(", ") { "?" }
        val filter = "${Instances.CALENDAR_ID} IN ($placeholders) AND (${Events.STATUS} IS NULL OR ${Events.STATUS} != ?)"
        val args = (ids.map(Long::toString) + Events.STATUS_CANCELED.toString()).toTypedArray()
        checkNotNull(resolver.query(uri, projection, filter, args, null, signal)).use { cursor ->
            collectRows(cursor, sourcesById, window, inside = true, signal, collect)
        }
    }

    /**
     * 补充读取窗口内仅设置了 DTSTART、未设置 DTEND/DURATION 的待办或单点提醒事件，
     * 避免部分 Android 设备在 CalendarContract.Instances 表中漏展开此类条目。
     */
    @SuppressLint("MissingPermission")
    private fun readWindowPointEvents(
        ids: List<Long>,
        sourcesById: Map<Long, SystemCalendarSource>,
        window: CalendarReadRange,
        signal: CancellationSignal,
        collect: (Long, CalendarOccurrence) -> Unit,
    ) {
        val projection = eventProjection
        val placeholders = ids.joinToString(", ") { "?" }
        val filter = "${Events.CALENDAR_ID} IN ($placeholders) " +
            "AND (${Events.DELETED} IS NULL OR ${Events.DELETED} = 0) " +
            "AND (${Events.STATUS} IS NULL OR ${Events.STATUS} != ?) " +
            "AND (${Events.RRULE} IS NULL OR ${Events.RRULE} = '') " +
            "AND (${Events.RDATE} IS NULL OR ${Events.RDATE} = '') " +
            "AND (${Events.DTEND} IS NULL OR ${Events.DTEND} <= ${Events.DTSTART}) " +
            "AND (${Events.DURATION} IS NULL OR ${Events.DURATION} = '') " +
            "AND ${Events.DTSTART} >= ? AND ${Events.DTSTART} < ?"
        val args = (ids.map(Long::toString) + listOf(
            Events.STATUS_CANCELED.toString(),
            window.queryBeginMillis.toString(),
            window.queryEndMillis.toString(),
        )).toTypedArray()
        runCatching {
            resolver.query(Events.CONTENT_URI, projection, filter, args, null, signal)?.use { cursor ->
                collectRows(cursor, sourcesById, window, inside = true, signal, collect)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun readNonRecurringEvents(
        ids: List<Long>,
        sourcesById: Map<Long, SystemCalendarSource>,
        window: CalendarReadRange,
        signal: CancellationSignal,
        collect: (Long, CalendarOccurrence) -> Unit,
    ) {
        val projection = eventProjection
        val placeholders = ids.joinToString(", ") { "?" }
        val filter = "${Events.CALENDAR_ID} IN ($placeholders) " +
            "AND (${Events.DELETED} IS NULL OR ${Events.DELETED} = 0) " +
            "AND (${Events.STATUS} IS NULL OR ${Events.STATUS} != ?) " +
            "AND (${Events.RRULE} IS NULL OR ${Events.RRULE} = '') " +
            "AND (${Events.RDATE} IS NULL OR ${Events.RDATE} = '') " +
            "AND ${Events.ORIGINAL_ID} IS NULL " +
            "AND (${Events.ORIGINAL_SYNC_ID} IS NULL OR ${Events.ORIGINAL_SYNC_ID} = '') " +
            "AND (${Events.DTSTART} < ? OR ${Events.DTSTART} >= ?)"
        val args = (ids.map(Long::toString) + listOf(
            Events.STATUS_CANCELED.toString(), window.outsideStartCutoff.toString(), window.outsideEndCutoff.toString(),
        )).toTypedArray()
        checkNotNull(resolver.query(Events.CONTENT_URI, projection, filter, args, null, signal)).use { cursor ->
            collectRows(cursor, sourcesById, window, inside = false, signal, collect)
        }
    }

    @SuppressLint("MissingPermission")
    private fun readExtendedTodoFlags(
        eventIds: List<Long>,
        signal: CancellationSignal,
    ): Map<Long, ExtendedTodoFlags> {
        if (eventIds.isEmpty()) return emptyMap()
        val result = mutableMapOf<Long, ExtendedTodoFlags>()
        eventIds.chunked(300).forEach { chunk ->
            signal.throwIfCanceled()
            val placeholders = chunk.joinToString(", ") { "?" }
            val selection = "${ExtendedProperties.EVENT_ID} IN ($placeholders)"
            val args = chunk.map(Long::toString).toTypedArray()
            runCatching {
                resolver.query(
                    ExtendedProperties.CONTENT_URI,
                    arrayOf(ExtendedProperties.EVENT_ID, ExtendedProperties.NAME, ExtendedProperties.VALUE),
                    selection,
                    args,
                    null,
                    signal,
                )?.use { cursor ->
                    while (cursor.moveToNext()) {
                        signal.throwIfCanceled()
                        val eventId = cursor.getLong(0)
                        val name = cursor.getString(1).orEmpty().lowercase()
                        val value = cursor.getString(2).orEmpty().lowercase()
                        val isTodo = name.contains("todo") || name.contains("task") ||
                            value.contains("todo") || value.contains("vtodo")
                        val isCompleted = (name.contains("complete") || name.contains("done") || name.contains("status")) &&
                            (value == "1" || value == "true" || value == "completed" || value == "done")
                        if (isTodo || isCompleted) {
                            val prev = result[eventId] ?: ExtendedTodoFlags()
                            result[eventId] = ExtendedTodoFlags(
                                isTodo = prev.isTodo || isTodo,
                                completed = prev.completed || isCompleted,
                            )
                        }
                    }
                }
            }
        }
        return result
    }

    private fun collectRows(
        cursor: Cursor,
        sourcesById: Map<Long, SystemCalendarSource>,
        window: CalendarReadRange?,
        inside: Boolean,
        signal: CancellationSignal,
        collect: (Long, CalendarOccurrence) -> Unit,
    ) {
        while (cursor.moveToNext()) {
            signal.throwIfCanceled()
            val begin = cursor.getLong(2)
            val endRaw = if (cursor.isNull(3)) null else cursor.getLong(3)
            val duration = cursor.getString(13).orEmpty().trim()
            val allDay = cursor.getInt(4) != 0
            val calId = cursor.getLong(5)
            val title = cursor.getString(1).orEmpty().ifBlank { "未命名日程" }
            val description = cursor.getString(7).orEmpty().trim()
            val customPkg = cursor.getString(14).orEmpty().trim()
            val customUri = cursor.getString(15).orEmpty().trim()
            val sourceIsTodo = sourcesById[calId]?.isTodoCalendar == true
            val hasEndOrDuration = (endRaw != null && endRaw > begin) || duration.isNotEmpty()
            val (entryKind, completed) = classifyCalendarEntry(
                sourceIsTodo = sourceIsTodo,
                title = title,
                description = description,
                customAppPackage = customPkg,
                customAppUri = customUri,
                hasEndOrDuration = hasEndOrDuration,
                allDay = allDay,
            )
            val event = CalendarOccurrence(
                eventId = cursor.getLong(0),
                title = if (title == "未命名日程" && entryKind == CalendarEntryKind.TODO) "未命名待办" else title,
                beginMillis = begin,
                endMillis = if (endRaw == null) begin else maxOf(begin, endRaw),
                allDay = allDay,
                location = cursor.getString(6).orEmpty().trim(),
                description = description,
                rrule = cursor.getString(8).orEmpty().trim(),
                organizer = cursor.getString(9).orEmpty().trim(),
                eventTimezone = cursor.getString(10).orEmpty().trim(),
                displayColor = if (cursor.isNull(11)) null else cursor.getInt(11),
                status = if (cursor.isNull(12)) null else cursor.getInt(12),
                entryKind = entryKind,
                completed = completed,
            )
            if (window == null || window.includes(event) == inside) collect(calId, event)
        }
    }
}
