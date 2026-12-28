package com.hourchord.android

import java.security.MessageDigest
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Phase 4 主动性引擎纯逻辑：日程 7 天基线 diff、任务停滞/事实日期/待办目标信号生成、
 * 合规双层脱敏通知、早晚简报增量拼接、巡检节流与社交通知持久化 8 条硬边界。
 * 无系统通知、闹钟或数据库副作用。
 */
internal fun calendarFieldHash(value: String): String {
    val digest = MessageDigest.getInstance("SHA-256")
        .digest(factKey(value).toByteArray(Charsets.UTF_8))
    return buildString(16) {
        for (i in 0 until 8) {
            val b = digest[i].toInt() and 0xFF
            append("0123456789abcdef"[b ushr 4])
            append("0123456789abcdef"[b and 0x0F])
        }
    }
}

internal data class CalendarEventSnapshot(
    val eventId: String,
    val title: String,
    val startMs: Long,
    val endMs: Long,
    val location: String = "",
    val titleHash: String = calendarFieldHash(title),
    val locationHash: String = calendarFieldHash(location),
) {
    init {
        require(eventId.isNotBlank())
        require(endMs >= startMs)
    }
}

internal enum class CalendarChangeKind {
    RESCHEDULED,
    LOCATION_CHANGED,
    CONFLICT,
}

internal data class CalendarDiffEvent(
    val changeId: String,
    val kind: CalendarChangeKind,
    val subject: String,
    val startMs: Long,
    val summaryInApp: String,
    val reasonInApp: String,
    val conflict: Boolean,
    val urgent: Boolean,
)

internal data class ProactiveCardItem(
    val signal: CardSignal,
    val titleInApp: String,
    val reasonInApp: String,
    val sensitive: Boolean = false,
)

internal fun diffCalendarBaseline(
    previous: Map<String, CalendarEventSnapshot>,
    current: List<CalendarEventSnapshot>,
    nowMs: Long,
    urgentWindowMs: Long = 2L * 3600_000L,
): List<CalendarDiffEvent> {
    val events = ArrayList<CalendarDiffEvent>()
    val byId = current.associateBy { it.eventId }

    // 1. 检出同 eventId 改期与改地点
    for (ev in byId.values) {
        val old = previous[ev.eventId] ?: continue
        val timeChanged = ev.startMs != old.startMs || ev.endMs != old.endMs
        val locChanged = ev.locationHash != old.locationHash
        if (!timeChanged && !locChanged) continue
        val kind = if (timeChanged) CalendarChangeKind.RESCHEDULED else CalendarChangeKind.LOCATION_CHANGED
        val urgent = ev.startMs in nowMs..(nowMs + urgentWindowMs)
        val summary = if (timeChanged) {
            "「${ev.title.ifBlank { "日程" }}」时间有调整"
        } else {
            "「${ev.title.ifBlank { "日程" }}」地点有变更"
        }
        val reason = if (timeChanged) {
            "对比此前日历基线检测到起止时间变化"
        } else {
            "对比此前日历基线检测到地点变化"
        }
        events.add(
            CalendarDiffEvent(
                changeId = "cal-change:${ev.eventId}:${ev.startMs}:${ev.endMs}:${ev.locationHash}",
                kind = kind,
                subject = ev.title.ifBlank { ev.eventId },
                startMs = ev.startMs,
                summaryInApp = summary,
                reasonInApp = reason,
                conflict = false,
                urgent = urgent,
            ),
        )
    }

    // 2. 检出不同 eventId 之间真实时间重叠（排除仅端点相接）
    val sorted = byId.values.sortedWith(compareBy<CalendarEventSnapshot> { it.startMs }.thenBy { it.eventId })
    val seenPairs = HashSet<String>()
    for (i in sorted.indices) {
        val a = sorted[i]
        for (j in i + 1 until sorted.size) {
            val b = sorted[j]
            if (b.startMs >= a.endMs) break
            if (a.startMs < b.endMs && b.startMs < a.endMs) {
                val minId = minOf(a.eventId, b.eventId)
                val maxId = maxOf(a.eventId, b.eventId)
                val overlapStart = maxOf(a.startMs, b.startMs)
                val overlapEnd = minOf(a.endMs, b.endMs)
                val oldA = previous[a.eventId]
                val oldB = previous[b.eventId]
                if (overlapEnd <= nowMs || (oldA != null && oldB != null &&
                    maxOf(oldA.startMs, oldB.startMs) == overlapStart && minOf(oldA.endMs, oldB.endMs) == overlapEnd)) continue
                val pairKey = "$minId|$maxId|$overlapStart|$overlapEnd"
                if (!seenPairs.add(pairKey)) continue
                val urgent = overlapStart in nowMs..(nowMs + urgentWindowMs)
                val titleA = a.title.ifBlank { "日程 A" }
                val titleB = b.title.ifBlank { "日程 B" }
                events.add(
                    CalendarDiffEvent(
                        changeId = "cal-conflict:$minId:$maxId:$overlapStart:$overlapEnd",
                        kind = CalendarChangeKind.CONFLICT,
                        subject = "$titleA / $titleB",
                        startMs = overlapStart,
                        summaryInApp = "「$titleA」与「$titleB」时间重叠",
                        reasonInApp = "未来 7 天日程基线检测到时段冲突",
                        conflict = true,
                        urgent = urgent,
                    ),
                )
            }
        }
    }
    return events
}

private fun elapsedWorkdays(from: LocalDate, to: LocalDate): Long {
    if (!to.isAfter(from)) return 0L
    var count = 0L
    var cursor = from
    while (cursor.isBefore(to)) {
        cursor = cursor.plusDays(1)
        if (cursor.dayOfWeek != DayOfWeek.SATURDAY && cursor.dayOfWeek != DayOfWeek.SUNDAY) {
            count++
        }
    }
    return count
}

/**
 * 仅扫描 OPEN / RUNNING 状态的任务（严格排除 PAUSED / DONE / CANCELED）。
 */
internal fun detectStagnantTaskSignals(
    tasks: List<Entry>,
    now: Instant,
    zone: ZoneId,
    thresholdDays: Long = 3,
    workdaysOnly: Boolean = false,
): List<ProactiveCardItem> {
    if (thresholdDays <= 0) return emptyList()
    val today = now.atZone(zone).toLocalDate()
    val result = ArrayList<ProactiveCardItem>()
    for (task in tasks) {
        if (task.kind != Kind.TASK) continue
        val status = TaskStatus.entries.firstOrNull { it.name == task.tag } ?: continue
        if (status !in setOf(TaskStatus.OPEN, TaskStatus.RUNNING)) continue
        val updatedInstant = Instant.ofEpochMilli(task.updatedAt)
        val idleDays = if (workdaysOnly) {
            elapsedWorkdays(updatedInstant.atZone(zone).toLocalDate(), today)
        } else {
            Duration.between(updatedInstant, now).toDays().coerceAtLeast(0L)
        }
        if (idleDays < thresholdDays) continue
        val title = task.title.ifBlank { "未命名任务" }
        val signal = CardSignal(
            eventId = "task-stagnant:${task.id}:${task.updatedAt}",
            subject = title,
            category = "task_stagnant",
            due = null,
            goal = true,
            conflict = false,
            keyPersonOrGroup = false,
            waitingSince = updatedInstant,
            retrospective = false,
            urgent = false,
        )
        result.add(
            ProactiveCardItem(
                signal = signal,
                titleInApp = "「$title」已 $idleDays 天未更新",
                reasonInApp = "该${status.label}任务自 ${updatedInstant.atZone(zone).toLocalDate()} 起无新进展",
                sensitive = memoryShareRestricted(title, task.body),
            ),
        )
    }
    return result
}

private val restrictedFactPredicates = setOf("疾病", "过敏原", "月租", "血型")

/**
 * 扫描未来 horizonDays 天内的存活结构化事实日期（严格排除 ARCHIVED / SUPERSEDED）。
 */
internal fun detectUpcomingFactSignals(
    facts: List<IndexedFact>,
    today: LocalDate,
    zone: ZoneId,
    horizonDays: Long = 7,
): List<ProactiveCardItem> {
    if (horizonDays < 0) return emptyList()
    val endDay = today.plusDays(horizonDays)
    val result = ArrayList<ProactiveCardItem>()
    for (fact in facts) {
        val version = fact.version
        if (!version.permits(FactUse.LOCAL, setOf(FactUse.LOCAL)) || version.candidate.openState == "done") continue
        val date = version.candidate.date ?: continue
        if (date.isBefore(today) || date.isAfter(endDay)) continue
        val candidate = version.candidate
        val sensitive = candidate.sensitivity == "secret" ||
            factKey(candidate.predicate) in restrictedFactPredicates ||
            memoryShareRestricted(candidate.subject, "${candidate.predicate} ${candidate.value}")
        val dueInstant = date.atTime(LocalTime.of(9, 0)).atZone(zone).toInstant()
        val signal = CardSignal(
            eventId = "fact-date:${version.id}:$date",
            subject = candidate.subject,
            category = "memory_event",
            due = dueInstant,
            goal = version.pinned,
            conflict = false,
            keyPersonOrGroup = fact.links.any { it.entityType == "person" && it.weight >= 1.0 },
            waitingSince = if (candidate.openState == "waiting") version.lastSeen else null,
            retrospective = false,
            urgent = date == today,
        )
        result.add(
            ProactiveCardItem(
                signal = signal,
                titleInApp = "${candidate.subject} · ${candidate.predicate}：$date",
                reasonInApp = "来自你确认的记忆（${date} 到期）",
                sensitive = sensitive,
            ),
        )
    }
    return result
}

/**
 * 扫描未完成且有合法日期的待办，并匹配用户目标关键词给予 goal 加成。
 */
internal fun detectDueTodoGoalSignals(
    todos: List<Entry>,
    goalKeywords: Set<String>,
    now: Instant,
    zone: ZoneId,
): List<ProactiveCardItem> {
    val normKeywords = goalKeywords.map(::factKey).filter { it.isNotEmpty() }.toSet()
    val result = ArrayList<ProactiveCardItem>()
    for (todo in todos) {
        if (todo.kind != Kind.TODO || todo.flag || todo.day.isBlank()) continue
        val date = runCatching { LocalDate.parse(todo.day) }.getOrNull() ?: continue
        if (date.toString() != todo.day) continue
        val title = todo.title.ifBlank { "未命名待办" }
        val combinedKey = factKey("$title ${todo.body}")
        val matchesGoal = normKeywords.any { combinedKey.contains(it) }
        val time = todo.todoDetails().cleanDueTime.takeIf { it.isNotBlank() }
            ?.let { runCatching { LocalTime.parse(it) }.getOrNull() } ?: LocalTime.of(18, 0)
        val dueInstant = date.atTime(time).atZone(zone).toInstant()
        val signal = CardSignal(
            eventId = "todo-due:${todo.id}:${todo.day}:${todo.updatedAt}",
            subject = title,
            category = "todo_due",
            due = dueInstant,
            goal = matchesGoal,
            conflict = false,
            keyPersonOrGroup = false,
            waitingSince = null,
            retrospective = false,
            urgent = Duration.between(now, dueInstant) <= Duration.ofHours(2) && !dueInstant.isBefore(now),
        )
        result.add(
            ProactiveCardItem(
                signal = signal,
                titleInApp = "待办「$title」于 $date 到期",
                reasonInApp = if (matchesGoal) "关联到你当前关注的目标" else "按截止日期临近提示",
                sensitive = memoryShareRestricted(title, todo.body),
            ),
        )
    }
    return result
}

internal const val PROACTIVE_GENERIC_NOTIFICATION_TEXT =
    "鲸鱼娘发现 1 项可能影响今天安排的变化，点此查看"

internal data class ProactiveNotificationPayload(
    val lockScreenPublicText: String,
    val unlockedText: String,
    val visibilityPrivate: Boolean = true,
    val reasonInAppOnly: Boolean = true,
)

/**
 * 双层脱敏通知：锁屏恒用概括文案；默认关闭摘要或属敏感事项时解锁态也恒脱敏；
 * 即使开启解锁摘要，也绝不在系统通知里携带 reasonInApp。
 */
internal fun formatProactiveNotification(
    item: ProactiveCardItem,
    allowUnlockedSummary: Boolean = false,
): ProactiveNotificationPayload {
    val cleanTitle = item.titleInApp.replace('\r', ' ').replace('\n', ' ').trim()
    val unsafe = item.sensitive || memoryShareRestricted(cleanTitle, item.signal.subject)
    val unlocked = if (allowUnlockedSummary && !unsafe && cleanTitle.isNotEmpty()) {
        cleanTitle.take(64)
    } else {
        PROACTIVE_GENERIC_NOTIFICATION_TEXT
    }
    return ProactiveNotificationPayload(
        lockScreenPublicText = PROACTIVE_GENERIC_NOTIFICATION_TEXT,
        unlockedText = unlocked,
        visibilityPrivate = true,
        reasonInAppOnly = true,
    )
}

/**
 * 向早晚简报末尾追加「今日变化与悬而未决」段：
 * 严格保留 baseBrief 全部既有行，确保 BriefHistory.kt 追问正则 100% 兼容。
 */
internal fun appendProactiveBriefSection(
    baseBrief: String,
    cards: List<ProactiveCardItem>,
    maxItems: Int = 3,
): String {
    if (maxItems <= 0) return baseBrief
    val safeSummaries = cards.asSequence()
        .filter { !it.sensitive }
        .map { it.titleInApp.replace('\r', ' ').replace('\n', ' ').trim() }
        .filter { it.isNotEmpty() && !memoryShareRestricted("", it) }
        .distinct()
        .take(maxItems)
        .toList()
    if (safeSummaries.isEmpty()) return baseBrief
    val suffix = "今日变化与悬而未决：${safeSummaries.joinToString("；")}。"
    return if (baseBrief.isBlank()) suffix else "$baseBrief\n$suffix"
}

internal val DEFAULT_PROACTIVE_CHECK_SLOTS: List<LocalTime> = listOf(
    LocalTime.of(8, 30),
    LocalTime.of(13, 30),
    LocalTime.of(19, 30),
)

internal fun shouldRunForegroundProactiveCheck(
    lastRunMs: Long,
    nowMs: Long,
    throttleMs: Long = 30L * 60_000L,
): Boolean {
    if (lastRunMs <= 0L) return true
    if (nowMs < lastRunMs) return false
    return (nowMs - lastRunMs) >= throttleMs
}

internal fun nextProactiveBackgroundSlot(
    now: ZonedDateTime,
    slots: List<LocalTime> = DEFAULT_PROACTIVE_CHECK_SLOTS,
): ZonedDateTime {
    require(slots.isNotEmpty())
    val sorted = slots.sorted()
    val today = now.toLocalDate()
    for (slot in sorted) {
        val candidate = today.atTime(slot).atZone(now.zone)
        if (candidate.isAfter(now)) return candidate
    }
    return today.plusDays(1).atTime(sorted.first()).atZone(now.zone)
}

internal data class SocialFactPersistenceGate(
    val enabled: Boolean = false,
    val enabledAtMs: Long = 0L,
    val allowedPackages: Set<String> = emptySet(),
)

internal enum class SocialGateReason {
    ALLOWED_LOCAL_INFER,
    DISABLED_MEMORY_ONLY,
    HISTORICAL_SKIPPED,
    PACKAGE_NOT_WHITELISTED,
    SENSITIVE_FILTERED,
    LOCAL_INFER_UNAVAILABLE_NO_CLOUD,
}

internal data class SocialGateDecision(
    val allowPersistExtraction: Boolean,
    val allowCloudFallback: Boolean = false,
    val retainRawNotificationText: Boolean = false,
    val reason: SocialGateReason,
)

private val socialSensitiveExtraRegex = Regex(
    "元|块|转账|工资|余额|月租|房租|还款|账单|￥|¥|偏头痛|诊断|病历|处方|过敏|手术|住院|癌症|抑郁|发烧|疾病|分手|离婚|吵架|冷战",
)

/**
 * 社交通知持久化受控门禁（§9 3.2.5 八条硬边界）：
 * 绝不回溯历史、绝不落盘通知原文、绝不转交云端、默认关闭且白名单 + 敏感过滤。
 */
internal fun evaluateSocialFactPersistence(
    gate: SocialFactPersistenceGate,
    packageName: String,
    postedAtMs: Long,
    text: String,
    localInferReady: Boolean,
): SocialGateDecision {
    val reason = when {
        !gate.enabled -> SocialGateReason.DISABLED_MEMORY_ONLY
        postedAtMs < gate.enabledAtMs -> SocialGateReason.HISTORICAL_SKIPPED
        packageName.isBlank() || packageName !in gate.allowedPackages -> SocialGateReason.PACKAGE_NOT_WHITELISTED
        memoryShareRestricted("", text) || socialSensitiveExtraRegex.containsMatchIn(factKey(text)) ->
            SocialGateReason.SENSITIVE_FILTERED
        !localInferReady -> SocialGateReason.LOCAL_INFER_UNAVAILABLE_NO_CLOUD
        else -> SocialGateReason.ALLOWED_LOCAL_INFER
    }
    return SocialGateDecision(
        allowPersistExtraction = reason == SocialGateReason.ALLOWED_LOCAL_INFER,
        allowCloudFallback = false,
        retainRawNotificationText = false,
        reason = reason,
    )
}
