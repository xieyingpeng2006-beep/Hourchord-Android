package com.hourchord.android

import android.content.ActivityNotFoundException
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.provider.CalendarContract
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

internal const val CALENDAR_EVENT_MIME = "vnd.android.cursor.item/event"

internal data class CalendarViewLink(val eventId: Long?, val beginMillis: Long?) {
    fun day(zone: ZoneId): LocalDate? = beginMillis?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }
}

private val eventUri = Regex("""content://com\.android\.calendar/events/([0-9]+)""")
private val validCalendarMillis = -62135596800000L until 253402214400000L

internal fun parseCalendarViewLink(uri: String?, type: String?, beginMillis: Long?): CalendarViewLink? {
    if (type != null && type != CALENDAR_EVENT_MIME) return null
    val begin = beginMillis?.takeIf { it in validCalendarMillis }
    if (uri == null) return begin?.takeIf { type == CALENDAR_EVENT_MIME }?.let { CalendarViewLink(null, it) }
    val id = eventUri.matchEntire(uri)?.groupValues?.get(1)?.toLongOrNull()?.takeIf { it > 0 } ?: return null
    return CalendarViewLink(id, begin)
}

internal fun openSystemCalendarItem(context: Context, event: CalendarOccurrence): Boolean {
    val target = Intent(Intent.ACTION_VIEW)
        .setDataAndType(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, event.eventId), CALENDAR_EVENT_MIME)
        .addCategory(Intent.CATEGORY_DEFAULT)
        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, event.beginMillis)
        .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, event.endMillis)
    return try {
        context.startActivity(Intent.createChooser(target, null))
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
}

private val calendarCopyClock = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)

internal fun SourcedCalendarOccurrence.toLocalCalendarCopy(zone: ZoneId, now: Long): Entry {
    val day = event.startDay(zone)
    val isTodo = event.entryKind == CalendarEntryKind.TODO
    val start = Instant.ofEpochMilli(event.beginMillis).atZone(zone)
    val end = Instant.ofEpochMilli(event.endMillis).atZone(zone)
    val endDay = end.toLocalDate()
    val startClock = start.format(calendarCopyClock)
    val endClock = end.format(calendarCopyClock)
    val endsNextMidnight = endDay == day.plusDays(1) && end.toLocalTime() == LocalTime.MIDNIGHT
    val fitsTimedEntry = endDay == day || endsNextMidnight ||
        (endDay == day.plusDays(1) && endClock < startClock)
    val endText = when {
        event.allDay || event.endMillis <= event.beginMillis || !fitsTimedEntry -> ""
        endsNextMidnight -> "24:00"
        endClock != startClock -> endClock
        else -> ""
    }
    val todoTag = if (isTodo) {
        TodoDetails(
            dueTime = if (!event.allDay) startClock else "",
            endTime = if (!event.allDay) endText else "",
            location = event.location,
        ).encode()
    } else ""
    val notes = buildList {
        if (event.description.isNotBlank()) add(event.description.trim())
        if ((event.allDay && event.lastAllDayDate() > day) ||
            (!event.allDay && !fitsTimedEntry)
        ) add("原时间 · ${event.scheduleLabel(zone, referenceYear = -1)}")
    }.joinToString("\n")
    val sourceId = "calendar-copy:${source.key.id}:${source.key.fingerprint}:${event.eventId}:${event.beginMillis}"
    return Entry(
        kind = if (isTodo) Kind.TODO else Kind.EVENT,
        title = event.title.trim().ifBlank { if (isTodo) "未命名待办" else "未命名日程" }.take(80),
        body = notes,
        tag = if (isTodo) todoTag else if (!event.allDay) startClock else "",
        day = day.toString(),
        flag = isTodo && event.completed,
        parent = if (isTodo) "" else EventMeta(endTime = endText, location = event.location).encode(),
        createdAt = now,
        updatedAt = now,
        id = UUID.nameUUIDFromBytes(sourceId.toByteArray(Charsets.UTF_8)).toString(),
    )
}

internal data class SystemCalendarEventSpec(
    val title: String,
    val description: String,
    val location: String,
    val startMillis: Long,
    val endMillis: Long,
    val allDay: Boolean,
    val reminderMinutes: Int?,
    val whenLabel: String,
)

internal fun Entry.toSystemCalendarEventSpec(zone: ZoneId = ZoneId.systemDefault()): SystemCalendarEventSpec? {
    if (kind != Kind.TODO && kind != Kind.EVENT) return null
    val date = runCatching { LocalDate.parse(day) }.getOrNull() ?: LocalDate.now(zone)
    val startClock: String
    val endClock: String
    val location: String
    val allDay: Boolean
    val reminderMinutes: Int?
    if (kind == Kind.TODO) {
        val details = todoDetails()
        startClock = details.cleanDueTime
        endClock = details.cleanEndTime
        location = details.cleanLocation
        allDay = startClock.isEmpty()
        reminderMinutes = todoReminderLead(reminder)
    } else {
        val timed = eventTimeMode() == EventTimeMode.TIMED
        startClock = if (timed) normalizeClockString(tag).orEmpty() else ""
        endClock = if (timed) eventEndTime() else ""
        location = eventLocation()
        allDay = startClock.isEmpty()
        reminderMinutes = reminder.toIntOrNull()?.takeIf { it in reminderLeads }
    }

    val startMillis: Long
    val endMillis: Long
    if (allDay) {
        startMillis = date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        endMillis = date.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    } else {
        val startMin = parseClockMinutes(startClock) ?: return null
        val startTime = LocalTime.of(startMin / 60, startMin % 60)
        val startZdt = date.atTime(startTime).atZone(zone)
        startMillis = startZdt.toInstant().toEpochMilli()
        val endMin = parseClockMinutes(endClock, allowDayEnd = true)
        val endZdt = when {
            endMin == null -> startZdt.plusHours(1)
            endMin == TIMELINE_DAY_MINUTES -> date.plusDays(1).atStartOfDay(zone)
            endMin <= startMin -> date.plusDays(1).atTime(LocalTime.of(endMin / 60, endMin % 60)).atZone(zone)
            else -> date.atTime(LocalTime.of(endMin / 60, endMin % 60)).atZone(zone)
        }
        endMillis = endZdt.toInstant().toEpochMilli().coerceAtLeast(startMillis + 1_800_000L)
    }
    return SystemCalendarEventSpec(
        title = title.trim().ifBlank { if (kind == Kind.TODO) "未命名待办" else "未命名日程" },
        description = body.trim(),
        location = location,
        startMillis = startMillis,
        endMillis = endMillis,
        allDay = allDay,
        reminderMinutes = reminderMinutes,
        whenLabel = formatTimeRangeSummary(startMillis, endMillis, allDay),
    )
}
