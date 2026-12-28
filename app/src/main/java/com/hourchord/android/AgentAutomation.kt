package com.hourchord.android

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

private val automationCreatePrefix = Regex(
    "^(?:请)?(?:帮我)?(?:创建|新建|添加)(?:一个|一条)?定时(?:任务|自动化)[：:，,\\s]*(.+)$",
)
private val automationReminderPrefix = Regex(
    "^(?:请)?(?:帮我)?(?:设置|新建|创建)?(?:一个)?定时提醒[：:，,\\s]*(.+)$",
)
private val automationNaturalRepeat = Regex(
    "^(?:请)?(?:帮我)?(每天|每日|每周(?:[一二三四五六日天])?|每星期(?:[一二三四五六日天])?)[，,\\s]*(.+)$",
)
private val automationMutationPrefix = Regex(
    "^(?:请)?(?:帮我)?(暂停|停用|启用|开启|恢复|删除|删掉)(?:一下)?(?:名为)?定时(?:任务|自动化)[：:，,\\s]*(.+)$",
)
private val automationMutationObject = Regex(
    "^(?:请)?(?:帮我)?把定时(?:任务|自动化)[「\"“]?(.+?)[」\"”]?(暂停|停用|启用|开启|恢复|删除|删掉)[？?。 ]*$",
)
private val automationName = Regex("(?:名为|名称[是为]?|名字叫)[「\"“]?([^」\"”，,。；;]+)")
private val automationMessage = Regex("提醒我(?:一下)?[：:，,\\s]*(.+)$")

private val automationQueries = setOf(
    "定时任务", "定时任务列表", "查看定时任务", "查询定时任务", "列出定时任务",
    "我的定时任务", "查看我的定时任务", "有哪些定时任务", "我有哪些定时任务",
    "定时自动化", "查看定时自动化",
)

internal fun automationAgentToolReply(text: String, snapshot: Snapshot, today: LocalDate): LocalReply? {
    val normalized = text.trim().trimEnd('？', '?', '。', ' ')
    if (normalized in automationQueries) {
        val scope = AgentScope.WORK_READ
        if (!snapshot.allowsAgent(scope)) return scope.deniedReply()
        val rules = snapshot[Kind.AUTOMATION].mapNotNull(AutomationRule::from)
        return LocalReply(
            if (rules.isEmpty()) "还没有定时任务。你可以说「每天早上 8 点提醒我喝水」，我会先给你确认卡片。"
            else rules.take(7).joinToString("\n") { rule -> automationRuleSummary(rule) } +
                if (rules.size > 7) "\n共 ${rules.size} 项。" else "",
            scope = scope,
        )
    }

    val prefixMatch = automationMutationPrefix.matchEntire(normalized)
    val objectMatch = automationMutationObject.matchEntire(normalized)
    if (prefixMatch != null || objectMatch != null) {
        val action = (prefixMatch?.groupValues?.get(1) ?: objectMatch?.groupValues?.get(2)).orEmpty()
        val reference = (prefixMatch?.groupValues?.get(2) ?: objectMatch?.groupValues?.get(1)).orEmpty()
            .trim().trim('"', '“', '”', '「', '」')
        return automationMutationReply(action, reference, snapshot)
    }

    var raw = automationCreatePrefix.matchEntire(normalized)?.groupValues?.get(1)
        ?: automationReminderPrefix.matchEntire(normalized)?.groupValues?.get(1)
    if (raw == null) {
        val repeated = automationNaturalRepeat.matchEntire(normalized)
        if (repeated != null && listOf("提醒", "简报", "截止", "回顾").any(normalized::contains)) {
            raw = repeated.groupValues[1] + repeated.groupValues[2]
        }
    }
    raw = raw?.trim()
    if (raw.isNullOrEmpty()) return null
    return automationCreateReply(raw, snapshot, today)
}

private fun automationCreateReply(rawInput: String, snapshot: Snapshot, today: LocalDate): LocalReply {
    val scope = AgentScope.WORK_WRITE
    if (!snapshot.allowsAgent(scope)) return scope.deniedReply()
    val explicitName = automationName.find(rawInput)?.groupValues?.get(1)?.trim().orEmpty()
    val raw = rawInput.replace(automationName, "")
        .replace(Regex("\\s+(?=点|时|分|秒|半)"), "")
        .trim(' ', '，', ',', '：', ':')
    val template = detectAutomationTemplate(raw)
    val parsed = parseNaturalSchedule(raw, today)
        ?: return LocalReply("请提供执行时间，例如「新建定时任务：明天 09:00 提醒我喝水」。")
    if (parsed.repeat in setOf(TodoRepeat.MONTHLY, TodoRepeat.YEARLY, TodoRepeat.WEEKDAYS)) {
        return LocalReply("对话里的定时任务目前支持仅一次、每天或每周；这个重复周期可先保留为待办。")
    }
    val clock = parsed.startTime.ifEmpty {
        return LocalReply("还差一点信息：请告诉我几点运行，例如「每天 08:00」。")
    }
    val cadence = when {
        raw.contains("仅一次") || raw.contains("只运行一次") -> AutomationCadence.ONCE
        parsed.repeat == TodoRepeat.DAILY -> AutomationCadence.DAILY
        parsed.repeat == TodoRepeat.WEEKLY -> AutomationCadence.WEEKLY
        else -> template.cadence
    }
    val day = parsed.date.ifEmpty { today.toString() }
    val first = runCatching { LocalDate.parse(day).atTime(LocalTime.parse(clock)) }.getOrElse {
        return LocalReply("运行日期或时间格式不完整，请换一个明确的时间再试。")
    }
    if (cadence == AutomationCadence.ONCE && first.toLocalDate().isBefore(today)) {
        return LocalReply("仅一次的定时任务需要未来时间，请重新告诉我日期和时间。")
    }

    val customMessage = if (template == AutomationTemplate.CUSTOM) {
        extractAutomationMessage(raw, parsed.title)
    } else ""
    if (template == AutomationTemplate.CUSTOM && customMessage.isBlank()) {
        return LocalReply("请补上提醒文案，例如「每天 18:00 提醒我喝水」。")
    }
    val title = explicitName.ifEmpty {
        if (template == AutomationTemplate.CUSTOM) customMessage.take(40) else template.label
    }.take(120)
    val notify = template == AutomationTemplate.CUSTOM || raw.contains("完成时通知") || raw.contains("通知我")
    val proposal = Proposal(
        kind = Kind.AUTOMATION,
        title = title,
        body = customMessage.take(500),
        category = template.name,
        date = first.toString(),
        repeat = cadence.name,
        reminder = if (notify) "notify" else "",
    )
    return LocalReply(
        "我准备好了定时任务草稿。确认后会保存到本机并启用；系统通知仍使用不含事项标题的概括提示。",
        proposal = proposal,
        scope = scope,
    )
}

private fun detectAutomationTemplate(raw: String): AutomationTemplate = when {
    raw.contains("晚间简报") || raw.contains("晚上简报") -> AutomationTemplate.EVENING_BRIEF
    raw.contains("早间简报") || raw.contains("早上简报") || raw.contains("每日优先事项简报") -> AutomationTemplate.BRIEF
    raw.contains("截止事项") || raw.contains("到期检查") || raw.contains("截止检查") -> AutomationTemplate.DEADLINES
    raw.contains("七日回顾") || raw.contains("每周回顾") -> AutomationTemplate.REVIEW
    else -> AutomationTemplate.CUSTOM
}

private fun extractAutomationMessage(raw: String, parsedTitle: String): String {
    val fromReminder = automationMessage.find(raw)?.groupValues?.get(1)?.trim().orEmpty()
    val candidate = fromReminder.ifEmpty {
        parsedTitle.replace(Regex("^(?:自定义文案|提醒内容|内容|定时提醒)[：:，,\\s]*"), "")
    }
    return candidate.trim().trim('"', '“', '”', '「', '」').take(500)
}

private fun automationMutationReply(action: String, reference: String, snapshot: Snapshot): LocalReply {
    val scope = AgentScope.WORK_WRITE
    if (!snapshot.allowsAgent(scope)) return scope.deniedReply()
    if (reference.isBlank()) return LocalReply("请告诉我具体定时任务的完整名称。")
    val candidates = findAutomationTargets(snapshot, reference)
    val target = candidates.singleOrNull() ?: return LocalReply(
        if (candidates.isEmpty()) "找不到名为「$reference」的定时任务，请核对完整名称。"
        else "有多条定时任务叫「$reference」，请先在定时任务列表中确认具体一项。",
        scope = scope,
    )
    val rule = checkNotNull(AutomationRule.from(target))
    if (action in setOf("删除", "删掉")) {
        return LocalReply(
            "确认删除定时任务「${target.title}」吗？已有执行历史会保留。",
            proposal = rule.toProposal(delete = true),
            scope = scope,
        )
    }
    val enable = action in setOf("启用", "开启", "恢复")
    if (target.flag == enable) {
        return LocalReply("「${target.title}」已经处于${if (enable) "启用" else "暂停"}状态。", scope = scope)
    }
    return LocalReply(
        "请确认${if (enable) "启用" else "暂停"}定时任务「${target.title}」。",
        proposal = rule.toProposal(enabled = enable),
        scope = scope,
    )
}

private fun findAutomationTargets(snapshot: Snapshot, reference: String): List<Entry> =
    snapshot[Kind.AUTOMATION].filter { item ->
        AutomationRule.from(item) != null && (item.id == reference || item.title.equals(reference, ignoreCase = true))
    }

private fun AutomationRule.toProposal(enabled: Boolean? = null, delete: Boolean = false) = Proposal(
    kind = Kind.AUTOMATION,
    title = item.title,
    body = customMessage,
    category = template.name,
    date = item.day,
    repeat = cadence.name,
    targetId = item.id,
    targetUpdatedAt = item.updatedAt,
    complete = enabled,
    reminder = item.reminder,
    delete = delete,
)

internal fun automationRuleSummary(rule: AutomationRule): String {
    val schedule = when (rule.cadence) {
        AutomationCadence.ONCE -> "仅一次"
        AutomationCadence.DAILY -> "每天 ${rule.first.toLocalTime()}"
        AutomationCadence.WEEKLY -> "每${chineseWeekdayFull(rule.first.dayOfWeek).replace("星期", "周")} ${rule.first.toLocalTime()}"
    }
    return listOf(
        rule.item.title,
        rule.template.label,
        schedule,
        if (rule.item.flag) "已启用" else "已暂停",
    ).joinToString(" · ")
}

internal fun AutomationRule.matchesAutomationProposal(proposal: Proposal): Boolean =
    item.updatedAt == proposal.targetUpdatedAt && item.title == proposal.title && item.day == proposal.date &&
        item.tag == proposal.category && cadence.name == proposal.repeat && customMessage == proposal.body

internal fun automationApprovalDetail(proposal: Proposal): String {
    val template = AutomationTemplate.entries.firstOrNull { it.name == proposal.category }
    val cadence = AutomationCadence.entries.firstOrNull { it.name == proposal.repeat }
    val first = runCatching { LocalDateTime.parse(proposal.date) }.getOrNull()
    val schedule = when (cadence) {
        AutomationCadence.ONCE -> "仅一次 · ${proposal.date.replace('T', ' ')}"
        AutomationCadence.DAILY -> "每天 ${first?.toLocalTime()?.toString().orEmpty()}"
        AutomationCadence.WEEKLY -> {
            val weekday = first?.dayOfWeek?.let { chineseWeekdayFull(it).replace("星期", "周") }.orEmpty()
            "每$weekday ${first?.toLocalTime()?.toString().orEmpty()}"
        }
        null -> ""
    }
    return listOf(
        template?.label.orEmpty(),
        schedule,
        if (proposal.reminder == "notify") "完成时通知" else "",
        proposal.body.take(80),
    ).filter(String::isNotEmpty).joinToString(" · ")
}

internal fun automationEntryFromProposal(proposal: Proposal, now: Long): Entry? {
    if (proposal.kind != Kind.AUTOMATION) return null
    val title = proposal.title.trim().take(120)
    if (title.isEmpty()) return null
    val template = AutomationTemplate.entries.firstOrNull { it.name == proposal.category } ?: return null
    val cadence = AutomationCadence.entries.firstOrNull { it.name == proposal.repeat } ?: return null
    val firstInput = runCatching { LocalDateTime.parse(proposal.date) }.getOrNull() ?: return null
    val nowDateTime = java.time.Instant.ofEpochMilli(now).atZone(java.time.ZoneId.systemDefault()).toLocalDateTime()
    if (cadence == AutomationCadence.ONCE && firstInput <= nowDateTime) return null
    val first = when {
        firstInput > nowDateTime -> firstInput
        cadence == AutomationCadence.DAILY -> {
            val days = java.time.temporal.ChronoUnit.DAYS.between(firstInput.toLocalDate(), nowDateTime.toLocalDate())
            firstInput.plusDays(days).let { candidate -> if (candidate > nowDateTime) candidate else candidate.plusDays(1) }
        }
        cadence == AutomationCadence.WEEKLY -> {
            val weeks = java.time.temporal.ChronoUnit.DAYS.between(firstInput.toLocalDate(), nowDateTime.toLocalDate()) / 7L
            firstInput.plusWeeks(weeks).let { candidate -> if (candidate > nowDateTime) candidate else candidate.plusWeeks(1) }
        }
        else -> firstInput
    }
    val customMessage = if (template == AutomationTemplate.CUSTOM) proposal.body.trim().take(500) else ""
    if (template == AutomationTemplate.CUSTOM && customMessage.isEmpty()) return null
    return Entry(
        kind = Kind.AUTOMATION,
        title = title,
        body = cadence.name,
        tag = template.name,
        day = first.toString(),
        parent = customMessage,
        amount = now,
        flag = true,
        createdAt = now,
        updatedAt = now,
        reminder = if (proposal.reminder == "notify") "notify" else "",
    )
}

private fun parseAutomationTemplate(raw: String): AutomationTemplate? {
    val value = raw.trim()
    return AutomationTemplate.entries.firstOrNull { it.name.equals(value, true) || it.label == value } ?: when (value) {
        "早间简报", "早上简报", "MORNING_BRIEF" -> AutomationTemplate.BRIEF
        "晚上简报", "EVENING" -> AutomationTemplate.EVENING_BRIEF
        "截止检查", "到期检查" -> AutomationTemplate.DEADLINES
        "每周回顾" -> AutomationTemplate.REVIEW
        "自定义", "自定义提醒" -> AutomationTemplate.CUSTOM
        else -> null
    }
}

private fun parseAutomationCadence(raw: String): AutomationCadence? = when (raw.trim().lowercase(Locale.ROOT)) {
    "once", "仅一次", "单次", "不重复" -> AutomationCadence.ONCE
    "daily", "每天", "每日" -> AutomationCadence.DAILY
    "weekly", "每周", "每星期" -> AutomationCadence.WEEKLY
    else -> null
}

internal fun execQueryAutomations(args: JSONObject, snapshot: Snapshot): String {
    if (!snapshot.allowsAgentRemote(AgentScope.WORK_READ)) {
        return toolError("permission_denied", "用户未开启向远程 API 共享日程、任务与定时任务摘要权限。")
    }
    val keyword = args.str("keyword", "关键词")
    val includePaused = args.optBoolean("include_paused", true)
    val limit = args.optInt("limit", 20).coerceIn(1, 20)
    val filtered = snapshot[Kind.AUTOMATION].mapNotNull(AutomationRule::from).filter { rule ->
        (includePaused || rule.item.flag) &&
            (keyword.isEmpty() || rule.item.title.contains(keyword, true) || rule.customMessage.contains(keyword, true))
    }
    val items = JSONArray()
    filtered.take(limit).forEach { rule ->
        items.put(
            JSONObject()
                .put("id", rule.item.id)
                .put("title", rule.item.title)
                .put("template", rule.template.name)
                .put("cadence", rule.cadence.name)
                .put("first_run", rule.item.day)
                .put("enabled", rule.item.flag)
                .put("notify_when_done", rule.notifyWhenDone)
                .apply { if (rule.customMessage.isNotEmpty()) put("custom_message", rule.customMessage) },
        )
    }
    return JSONObject().put("total", filtered.size).put("items", items).toString()
}

internal fun execCreateAutomation(args: JSONObject, snapshot: Snapshot, collected: CollectedProposals): String {
    if (!snapshot.allowsAgent(AgentScope.WORK_WRITE)) {
        return toolError("permission_denied", "「${AgentScope.WORK_WRITE.title}」已关闭。")
    }
    val template = parseAutomationTemplate(args.str("template", "模板"))
        ?: return toolError("invalid_arguments", "template 需为 BRIEF/EVENING_BRIEF/DEADLINES/REVIEW/CUSTOM。")
    val cadence = parseAutomationCadence(args.str("cadence", "重复周期"))
        ?: return toolError("invalid_arguments", "cadence 需为 ONCE/DAILY/WEEKLY。")
    val first = runCatching { LocalDateTime.parse(args.str("first_run", "首次运行")) }.getOrElse {
        return toolError("invalid_datetime", "first_run 格式需为 YYYY-MM-DDTHH:mm。")
    }
    if (cadence == AutomationCadence.ONCE && first <= LocalDateTime.now()) {
        return toolError("invalid_datetime", "仅一次的定时任务需要未来时间。")
    }
    val customMessage = if (template == AutomationTemplate.CUSTOM) args.str("custom_message", "提醒文案").take(500) else ""
    if (template == AutomationTemplate.CUSTOM && customMessage.isBlank()) {
        return toolError("invalid_arguments", "CUSTOM 模板必须提供 custom_message。")
    }
    val title = args.str("title", "名称").ifEmpty {
        if (template == AutomationTemplate.CUSTOM) customMessage.take(40) else template.label
    }.take(120)
    val notify = args.optBoolean("notify_when_done", false)
    val proposal = Proposal(
        kind = Kind.AUTOMATION,
        title = title,
        body = customMessage,
        category = template.name,
        date = first.toString(),
        repeat = cadence.name,
        reminder = if (notify) "notify" else "",
    )
    return queueProposal(
        collected,
        "create_automation|$title|${template.name}|${cadence.name}|$first|$customMessage",
        proposal,
    )
}

internal fun execSetAutomationEnabled(args: JSONObject, snapshot: Snapshot, collected: CollectedProposals): String =
    execAutomationMutation(args, snapshot, collected, delete = false)

internal fun execDeleteAutomation(args: JSONObject, snapshot: Snapshot, collected: CollectedProposals): String =
    execAutomationMutation(args, snapshot, collected, delete = true)

private fun execAutomationMutation(
    args: JSONObject,
    snapshot: Snapshot,
    collected: CollectedProposals,
    delete: Boolean,
): String {
    if (!snapshot.allowsAgent(AgentScope.WORK_WRITE)) {
        return toolError("permission_denied", "「${AgentScope.WORK_WRITE.title}」已关闭。")
    }
    val reference = args.str("id").ifEmpty { args.str("title", "名称") }
    if (reference.isEmpty()) return toolError("invalid_arguments", "请提供 id 或精确 title。")
    val candidates = findAutomationTargets(snapshot, reference)
    val target = candidates.singleOrNull() ?: return when {
        candidates.isEmpty() -> toolError("not_found", "没有找到符合条件的定时任务。")
        snapshot.allowsAgentRemote(AgentScope.WORK_READ) -> {
            val list = candidates.take(5).joinToString("；") { "${it.title}(id=${it.id})" }
            toolError("ambiguous", "匹配到多条同名定时任务，请传 id：$list")
        }
        else -> toolError("ambiguous", "存在多条同名定时任务，请让用户提供更具体的名称。")
    }
    val rule = checkNotNull(AutomationRule.from(target))
    val enabled = if (delete) null else {
        if (!args.has("enabled")) return toolError("invalid_arguments", "缺少 enabled。")
        args.optBoolean("enabled")
    }
    if (!delete && target.flag == enabled) {
        return JSONObject().put("status", "unchanged").put("message", "任务已经处于该状态。").toString()
    }
    return queueProposal(
        collected,
        "automation_${if (delete) "delete" else "enable_$enabled"}|${target.id}",
        rule.toProposal(enabled = enabled, delete = delete),
    )
}
