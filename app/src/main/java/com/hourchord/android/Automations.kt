package com.hourchord.android

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

enum class AutomationCadence(val label: String, val days: Long) {
    ONCE("仅一次", 0), DAILY("每天", 1), WEEKLY("每周", 7),
}

enum class AutomationTemplate(val label: String, val detail: String, val cadence: AutomationCadence, val briefPeriod: BriefPeriod? = null) {
    BRIEF("每日优先事项简报", "汇总当天的日程、未完成待办和待确认事项。", AutomationCadence.DAILY, BriefPeriod.MORNING),
    EVENING_BRIEF("生成晚间简报", "整理当天未完待办、待确认事项和次日安排。", AutomationCadence.DAILY, BriefPeriod.EVENING),
    DEADLINES("截止事项检查", "检查已逾期及未来两天到期的任务和待办。", AutomationCadence.DAILY),
    REVIEW("七日回顾", "汇总近七天的日程、办结任务和待办。", AutomationCadence.WEEKLY),
    CUSTOM("自定义文案提醒", "按设定时间保存一条自定义提醒结果，系统通知保持概括提示。", AutomationCadence.ONCE),
}

data class AutomationRule(val item: Entry, val template: AutomationTemplate, val cadence: AutomationCadence, val first: LocalDateTime) {
    val notifyWhenDone: Boolean get() = item.reminder == "notify"
    val customMessage: String get() = if (template == AutomationTemplate.CUSTOM) item.parent else ""

    companion object {
        fun from(item: Entry): AutomationRule? {
            if (item.kind != Kind.AUTOMATION) return null
            val template = AutomationTemplate.entries.firstOrNull { it.name == item.tag } ?: return null
            val cadence = AutomationCadence.entries.firstOrNull { it.name == item.body } ?: return null
            val first = runCatching { LocalDateTime.parse(item.day) }.getOrNull() ?: return null
            if (template == AutomationTemplate.CUSTOM && item.parent.isBlank()) return null
            return AutomationRule(item, template, cadence, first)
        }
    }
}

data class AutomationOccurrence(val rule: AutomationRule, val slot: LocalDateTime, val atMillis: Long)

private val catchUpWindow = Duration.ofHours(24).toMillis()

fun Snapshot.automationsDueOrNext(now: Long, zone: ZoneId = ZoneId.systemDefault()): List<AutomationOccurrence> {
    val lastCompleted = get(Kind.AUTOMATION_RUN).asSequence().filter { it.day.isNotEmpty() }.groupBy { it.parent }
    return get(Kind.AUTOMATION).mapNotNull(AutomationRule::from).filter { it.item.flag }.mapNotNull { rule ->
        val last = lastCompleted[rule.item.id].orEmpty().mapNotNull { runCatching { LocalDateTime.parse(it.day) }.getOrNull() }.maxOrNull()
        nextOccurrence(rule, last, now, zone)
    }.sortedBy { it.atMillis }
}

private fun nextOccurrence(rule: AutomationRule, last: LocalDateTime?, now: Long, zone: ZoneId): AutomationOccurrence? {
    val from = rule.item.amount
    val slots = if (rule.cadence == AutomationCadence.ONCE) listOf(rule.first) else {
        val step = rule.cadence.days
        val boundary = maxOf(
            Instant.ofEpochMilli(now).atZone(zone).toLocalDateTime(),
            Instant.ofEpochMilli(from).atZone(zone).toLocalDateTime(),
            last ?: rule.first,
        )
        val days = ChronoUnit.DAYS.between(rule.first.toLocalDate(), boundary.toLocalDate())
        val near = rule.first.plusDays(days / step * step)
        listOf(near.minusDays(step), near, near.plusDays(step))
    }
    val candidates = slots.filter { it >= rule.first && (last == null || it > last) }
        .map { AutomationOccurrence(rule, it, it.atZone(zone).toInstant().toEpochMilli()) }
        .filter { it.atMillis >= from && it.atMillis >= now - catchUpWindow }
    return candidates.lastOrNull { it.atMillis <= now } ?: candidates.firstOrNull()
}

fun Entry.withAutomationActivation(previous: Entry?, now: Long): Entry {
    val previousScheduleStillApplies = previous != null && previous.flag && flag &&
        previous.tag == tag && previous.body == body && previous.day == day
    return copy(amount = if (previousScheduleStillApplies) checkNotNull(previous).amount else now)
}

fun automationResult(
    rule: AutomationRule,
    snapshot: Snapshot,
    now: Long,
    slot: LocalDateTime? = null,
    zone: ZoneId = ZoneId.systemDefault(),
): Entry {
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val content = try {
        when (rule.template) {
            AutomationTemplate.BRIEF -> archiveBriefText(snapshot, today, BriefPeriod.MORNING)
            AutomationTemplate.EVENING_BRIEF -> archiveBriefText(snapshot, today, BriefPeriod.EVENING)
            AutomationTemplate.DEADLINES -> deadlineSummary(snapshot, today)
            AutomationTemplate.REVIEW -> reviewSummary(snapshot, today, zone)
            AutomationTemplate.CUSTOM -> rule.customMessage
        } to "success"
    } catch (_: IllegalArgumentException) {
        "部分本机记录的格式异常，无法生成这次结果。你可以检查数据后再次运行。" to "failed"
    }
    val result = Entry(Kind.AUTOMATION_RUN, rule.item.title, content.first, tag = content.second,
        day = slot?.toString().orEmpty(), parent = rule.item.id, createdAt = now)
    return if (slot == null) result else result.copy(id = "run:${rule.item.id}:$slot")
}

private fun deadlineSummary(snapshot: Snapshot, today: LocalDate): String {
    val unfinished = snapshot[Kind.TODO].filterNot { it.flag } + snapshot[Kind.TASK].filter {
        TaskStatus.read(it.tag) in setOf(TaskStatus.OPEN, TaskStatus.RUNNING, TaskStatus.PAUSED)
    }
    val timed = unfinished.filter { it.day.isNotEmpty() && it.day <= today.plusDays(2).toString() }
    val (late, upcoming) = timed.sortedBy { it.day }.partition { it.day < today.toString() }
    if (timed.isEmpty()) return "没有已逾期或未来两天内到期的未完成事项。"
    return listOf("已逾期" to late, "即将到期" to upcoming).filter { it.second.isNotEmpty() }.joinToString("\n\n") { (label, entries) ->
        "$label · ${entries.size} 项\n" + entries.take(8).joinToString("\n") { "${it.day}  ${it.title}" }
    }
}

private fun reviewSummary(snapshot: Snapshot, today: LocalDate, zone: ZoneId): String {
    val start = today.minusDays(6)
    val startMillis = start.atStartOfDay(zone).toInstant().toEpochMilli()
    val endMillis = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    val events = snapshot[Kind.EVENT].count { it.day >= start.toString() && it.day <= today.toString() }
    val auditedCompletions = snapshot[Kind.AUDIT].filter {
        it.tag == Kind.TASK.name && it.title == "状态变更" && it.body.endsWith("→ ${TaskStatus.DONE.label}") &&
            it.createdAt in startMillis until endMillis
    }.mapTo(hashSetOf()) { it.parent }
    val tasks = snapshot[Kind.TASK].filter { TaskStatus.read(it.tag) == TaskStatus.DONE && it.id in auditedCompletions }
    val todos = snapshot[Kind.TODO].count { it.flag && it.updatedAt in startMillis until endMillis }
    return buildString {
        append("$start 至 $today\n\n日程 $events 项\n办结任务 ${tasks.size} 项\n本周更新的已完成待办 $todos 项")
        if (tasks.isNotEmpty()) append("\n\n${tasks.take(8).joinToString("、") { it.title }}")
    }
}
