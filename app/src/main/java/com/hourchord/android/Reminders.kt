package com.hourchord.android

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.util.Log
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

const val OPEN_REMINDER = "com.hourchord.android.OPEN_REMINDER"
const val REMINDER_RECEIPT = "com.hourchord.android.REMINDER_RECEIPT"
private const val TICK = "com.hourchord.android.REMINDER_TICK"
private const val CHANNEL = "local_reminders"
private val maxDelay = Duration.ofHours(24).toMillis()

val reminderLeads = listOf(0, 5, 10, 15, 30, 60, 1440, 10080)

internal fun nearestReminderLead(minutes: Int): Int = when {
    minutes <= 0 -> 0
    minutes <= 7 -> 5
    minutes <= 12 -> 10
    minutes <= 22 -> 15
    minutes <= 45 -> 30
    minutes <= 720 -> 60
    minutes <= 5040 -> 1440
    else -> 10080
}

data class ReminderPlan(val item: Entry, val atMillis: Long, val localTime: LocalDateTime) {
    private val originalId = "reminder:${item.id}:${item.day}:${if (item.kind == Kind.EVENT) item.tag else ""}:${item.reminder}"
    // 旧版相对提醒没有区分同日不同截止时间。以回执中的本地触发时刻兼容升级。
    val id = if (item.kind == Kind.TODO && todoReminderLead(item.reminder) != null) {
        "$originalId@$localTime"
    } else originalId

    internal fun alreadyDelivered(receipts: Map<String, Entry>): Boolean =
        id in receipts || (id != originalId && receipts[originalId]?.day == localTime.toString())

    fun receipt(now: Long) = Entry(Kind.REMINDER, "${item.kind.title}提醒", tag = item.kind.name,
        day = localTime.toString(), parent = item.id, createdAt = now, id = id)
}

fun Kind.supportsReminders() = this == Kind.EVENT || this == Kind.TODO || this == Kind.TASK

internal fun todoReminderLead(value: String): Int? =
    value.takeIf { it.startsWith("due:") }?.substringAfter(':')?.toIntOrNull()?.takeIf { it in reminderLeads }

internal fun todoReminderLeadLabel(minutes: Int, isRange: Boolean = false): String = when (minutes) {
    0 -> if (isRange) "开始时提醒" else "截止时提醒"
    1440 -> "提前 1 天提醒"
    10080 -> "提前 1 周提醒"
    else -> "提前 $minutes 分钟提醒"
}

fun reminderLabel(item: Entry): String? = when (item.kind) {
    Kind.EVENT -> item.reminder.toIntOrNull()?.takeIf { it in reminderLeads }?.let {
        when (it) {
            0 -> "开始时提醒"
            1440 -> "提前 1 天提醒"
            10080 -> "提前 1 周提醒"
            else -> "提前 $it 分钟提醒"
        }
    }
    Kind.TODO -> todoReminderLead(item.reminder)?.let { todoReminderLeadLabel(it, item.todoDetails().hasTimeRange) }
        ?: item.reminder.takeIf { validClock(it) != null }?.let { "$it 提醒" }
    Kind.TASK -> item.reminder.takeIf { validClock(it) != null }?.let { "$it 提醒" }
    else -> null
}

fun reminderPlan(item: Entry, zone: ZoneId = ZoneId.systemDefault()): ReminderPlan? {
    if (!item.kind.supportsReminders() || item.reminder.isEmpty()) return null
    val day = runCatching { LocalDate.parse(item.day) }.getOrNull() ?: return null
    val todoLead = if (item.kind == Kind.TODO) todoReminderLead(item.reminder) else null
    val clock = when {
        item.kind == Kind.EVENT -> validClock(item.tag)
        todoLead != null -> validClock(item.todoDetails().dueTime)
            ?: if (todoLead >= 1440) LocalTime.of(9, 0) else null
        else -> validClock(item.reminder)
    } ?: return null
    val target = day.atTime(clock).atZone(zone)
    val start = when (item.kind) {
        Kind.EVENT -> {
            val leads = item.reminder.toIntOrNull()?.takeIf { it in reminderLeads } ?: return null
            when (leads) {
                10080 -> target.minusDays(7)
                1440 -> target.minusDays(1)
                else -> target.minusMinutes(leads.toLong())
            }
        }
        Kind.TODO -> when {
            item.flag -> return null
            todoLead == 10080 -> target.minusDays(7)
            todoLead == 1440 -> target.minusDays(1)
            todoLead != null -> target.minusMinutes(todoLead.toLong())
            else -> target
        }
        Kind.TASK -> if (TaskStatus.read(item.tag) in listOf(TaskStatus.OPEN, TaskStatus.RUNNING)) target else return null
        else -> return null
    }
    return ReminderPlan(item, start.toInstant().toEpochMilli(), start.toLocalDateTime())
}

private fun validClock(value: String): LocalTime? = runCatching { LocalTime.parse(value) }.getOrNull()

fun pendingReminders(snapshot: Snapshot, now: Long, zone: ZoneId = ZoneId.systemDefault()): List<ReminderPlan> {
    val delivered = snapshot[Kind.REMINDER].associateBy { it.id }
    return snapshot.entries.asSequence().mapNotNull { reminderPlan(it, zone) }
        .filter { it.atMillis >= it.item.reminderSetAt && it.atMillis >= now - maxDelay && !it.alreadyDelivered(delivered) }
        .sortedBy { it.atMillis }.toList()
}

fun Entry.withReminderTimestamp(previous: Entry?, now: Long): Entry {
    val same = previous != null && previous.reminder == reminder && previous.day == day && (kind != Kind.EVENT || previous.tag == tag) &&
        (kind != Kind.TODO || todoReminderLead(reminder) == null || previous.todoDetails().dueTime == todoDetails().dueTime)
    return copy(reminderSetAt = when {
        reminder.isEmpty() -> 0
        same -> checkNotNull(previous).reminderSetAt
        else -> now
    })
}

fun Context.notificationsAvailable(): Boolean {
    val manager = getSystemService(NotificationManager::class.java)
    return (Build.VERSION.SDK_INT < 33 || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
        manager.areNotificationsEnabled() && manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
}

fun Context.exactAlarmsAvailable(): Boolean = Build.VERSION.SDK_INT < 31 || getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

class ReminderScheduler(private val context: Context) {
    private val alarms = context.getSystemService(AlarmManager::class.java)
    private val notifications = context.getSystemService(NotificationManager::class.java)

    @SuppressLint("ScheduleExactAlarm")
    fun schedule(snapshot: Snapshot) {
        val now = System.currentTimeMillis()
        val next = listOfNotNull(pendingReminders(snapshot, now).firstOrNull()?.atMillis,
            snapshot.automationsDueOrNext(now).firstOrNull()?.atMillis).minOrNull()
        val intent = Intent(context, ReminderReceiver::class.java).setAction(TICK)
        if (next == null) {
            PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE)?.let {
                alarms.cancel(it)
                it.cancel()
            }
            return
        }
        val operation = PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val whenMillis = next.coerceAtLeast(now + 100)
        if (context.exactAlarmsAvailable()) {
            try {
                alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, whenMillis, operation)
                return
            } catch (_: SecurityException) {
                // Android can revoke access between checking permission and scheduling.
            }
        }
        alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, whenMillis, operation)
    }

    @SuppressLint("MissingPermission")
    fun post(receiptId: String, contentText: String) {
        if (!context.notificationsAvailable()) return
        notifications.createNotificationChannel(NotificationChannel(CHANNEL, "时弦提醒", NotificationManager.IMPORTANCE_DEFAULT))
        val open = Intent(context, MainActivity::class.java).apply {
            action = OPEN_REMINDER
            data = Uri.Builder().scheme("hourchord").authority("reminder").appendPath(receiptId).build()
            putExtra(REMINDER_RECEIPT, receiptId)
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val content = PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notice = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_reminder)
            .setContentTitle("时弦提醒")
            .setContentText(contentText)
            .setCategory(Notification.CATEGORY_REMINDER)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setContentIntent(content)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .build()
        try { notifications.notify(receiptId, 0, notice) } catch (_: SecurityException) { /* Keep the in-app receipt. */ }
    }

    fun dismiss(receiptId: String) { notifications.cancel(receiptId, 0) }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in setOf(TICK, Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED,
                Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED, AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED)) return
        val delivery = goAsync()
        val app = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            try { Store.get(app).refreshScheduledWork() }
            catch (error: Exception) { Log.e("HourchordReminders", "Could not refresh scheduled work", error) }
            finally { delivery.finish() }
        }
    }
}
