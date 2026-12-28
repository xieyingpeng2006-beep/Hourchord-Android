package com.hourchord.android

import java.time.LocalDate
import java.time.format.DateTimeFormatter

const val TODAY_CARD_FINANCE_OPTION = "today.card.finance"
const val TODAY_CARD_MUSIC_OPTION = "today.card.music"

enum class BriefPeriod(val label: String) {
    MORNING("早间简报"), EVENING("晚间简报"),
}

enum class BriefDateRange(val label: String) {
    ALL("全部日期"),
    TODAY("今天"),
    LAST_7_DAYS("近 7 天"),
    THIS_MONTH("本月"),
    CUSTOM("指定日期"),
}

data class BriefRelatedItems(
    val scheduleDay: LocalDate,
    val events: List<Entry>,
    val todos: List<Entry>,
    val proposals: List<Entry>,
) {
    val totalCount: Int get() = events.size + todos.size + proposals.size
    val isEmpty: Boolean get() = totalCount == 0
}

private val briefDate = DateTimeFormatter.ofPattern("yyyy年M月d日")

fun Snapshot.todayCardEnabled(key: String): Boolean = option(key) != "off"

fun Entry.briefLabel(): String = "${LocalDate.parse(day).format(briefDate)} · $title"

fun Entry.briefPeriodOrDefault(): BriefPeriod =
    BriefPeriod.entries.firstOrNull { it.name == tag }
        ?: if (title == BriefPeriod.EVENING.label) BriefPeriod.EVENING else BriefPeriod.MORNING

fun filterBriefings(
    briefings: List<Entry>,
    periodLabel: String,
    dateRange: BriefDateRange,
    customDay: LocalDate?,
    today: LocalDate,
): List<Entry> = briefings.filter { entry ->
    val periodMatch = periodLabel == "全部" || entry.title == periodLabel
    if (!periodMatch) return@filter false
    val parsed = runCatching { LocalDate.parse(entry.day) }.getOrNull()
    when (dateRange) {
        BriefDateRange.ALL -> true
        BriefDateRange.TODAY -> parsed == today
        BriefDateRange.LAST_7_DAYS -> parsed != null && !parsed.isBefore(today.minusDays(6)) && !parsed.isAfter(today)
        BriefDateRange.THIS_MONTH -> parsed != null && parsed.year == today.year && parsed.month == today.month
        BriefDateRange.CUSTOM -> customDay == null || parsed == customDay
    }
}

fun briefRelatedItems(snapshot: Snapshot, day: LocalDate, period: BriefPeriod): BriefRelatedItems {
    val scheduleDay = if (period == BriefPeriod.EVENING) day.plusDays(1) else day
    val events = if (snapshot.briefIncludes("schedule")) snapshot.agenda(scheduleDay) else emptyList()
    val todos = if (snapshot.briefIncludes("todo")) snapshot.todayTodos(day).filterNot { it.flag } else emptyList()
    val proposals = if (snapshot.briefIncludes("approval")) snapshot.pending() else emptyList()
    return BriefRelatedItems(scheduleDay, events, todos, proposals)
}

fun Snapshot.pinnedBrief(sessionId: String): Entry? = find(sessionId)
    ?.takeIf { it.kind == Kind.SESSION }
    ?.let { find(it.parent) }
    ?.takeIf { it.kind == Kind.BRIEF }

fun archiveBriefText(snapshot: Snapshot, day: LocalDate, period: BriefPeriod): String = when (period) {
    BriefPeriod.MORNING -> brief(snapshot, day, includeMemory = false)
    BriefPeriod.EVENING -> eveningBrief(snapshot, day)
}

fun manualBrief(snapshot: Snapshot, day: LocalDate, period: BriefPeriod, now: Long): Entry {
    val text = archiveBriefText(snapshot, day, period)
    val latest = snapshot[Kind.BRIEF].firstOrNull { it.parent.isEmpty() && it.day == day.toString() && it.tag == period.name }
    return latest?.takeIf { it.body == text }
        ?: Entry(Kind.BRIEF, period.label, text, period.name, day.toString(), createdAt = now)
}

fun automationBrief(template: AutomationTemplate, run: Entry, day: LocalDate): Entry? {
    val period = template.briefPeriod ?: return null
    if (run.kind != Kind.AUTOMATION_RUN || run.tag != "success") return null
    return Entry(Kind.BRIEF, period.label, run.body, period.name, day.toString(), parent = run.id,
        createdAt = run.createdAt, id = "brief:${run.id}")
}

private val briefSchedules = Regex("^(今日有 |明天有 )\\d+ 项日程|^明天暂无日程")
private val briefTodos = Regex("^(有 |还有 )\\d+ 项待办|^今天的待办已清理")
private val briefApprovals = Regex("^(有 |还有 )\\d+ (条鲸鱼娘建议|项建议)等待确认")

fun localReplyWithBrief(prompt: String, snapshot: Snapshot, day: LocalDate, report: Entry?): LocalReply? {
    return localReply(prompt, snapshot, day) ?: report?.let {
        val scope = AgentScope.WORK_READ
        if (snapshot.allowsAgent(scope)) briefFollowUp(it, prompt).copy(scope = scope) else scope.deniedReply()
    }
}

fun briefFollowUp(report: Entry, prompt: String): LocalReply {
    val wanted = buildList {
        if (listOf("日程", "安排", "会议").any(prompt::contains)) add("日程" to briefSchedules)
        if (listOf("待办", "未完成").any(prompt::contains)) add("待办" to briefTodos)
        if (listOf("确认", "建议", "审批").any(prompt::contains)) add("待确认建议" to briefApprovals)
    }
    val lines = report.body.lineSequence().toList()
    val answer = when {
        wanted.isNotEmpty() -> wanted.joinToString("\n") { (label, prefix) ->
            lines.firstOrNull { prefix.containsMatchIn(it) } ?: "这份简报没有记录${label}。"
        }
        listOf("查看", "重看", "全文", "内容", "总结", "概括", "简报").any(prompt::contains) -> report.body
        else -> "我可以从这份已保存的简报里查找日程、待办和待确认建议。试试「这份简报有哪些日程？」"
    }
    return LocalReply("${report.briefLabel()}\n$answer")
}
