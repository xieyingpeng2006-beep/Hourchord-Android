package com.hourchord.android

import java.time.LocalDate
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

internal const val AGENT_MAX_TOOL_ROUNDS = 4
internal const val AGENT_MAX_PROPOSALS_PER_TURN = 12
internal const val AGENT_TOOL_RESULT_MAX_CHARS = 3500
internal const val MODEL_NO_TOOLS_OPTION_PREFIX = "model.no_tools."

data class RemoteToolCall(
    val id: String,
    val name: String,
    val rawArguments: String,
)

internal data class CollectedProposals(
    val proposals: MutableList<Proposal> = mutableListOf(),
    val deviceProposals: MutableList<DeviceProposal> = mutableListOf(),
    val seenKeys: MutableSet<String> = mutableSetOf(),
) {
    val totalCount: Int get() = proposals.size + deviceProposals.size
}

data class RemoteToolExecOutcome(
    val toolCallId: String,
    val contentJson: String,
)

internal fun buildCapabilitiesSummary(snapshot: Snapshot, today: LocalDate): String {
    val canRemoteReadWork = snapshot.allowsAgentRemote(AgentScope.WORK_READ)
    val canWriteWork = snapshot.allowsAgent(AgentScope.WORK_WRITE)
    val canRemoteMemory = snapshot.option("remote_memory") == "on"
    val canWriteMemory = snapshot.allowsAgent(AgentScope.MEMORY_WRITE)
    val canAlarm = snapshot.allowsAgent(AgentScope.ALARM_SET)
    val canWeb = snapshot.allowsAgentRemote(AgentScope.WEB_SEARCH)
    val canSocialRead = snapshot.allowsAgentRemote(AgentScope.SOCIAL_READ)
    val canSocialWrite = snapshot.allowsAgent(AgentScope.SOCIAL_WRITE)
    val enabled = buildList {
        if (canRemoteReadWork) add("读取本机日程/待办摘要与查找空闲时段")
        if (canWriteWork) add("生成创建/完成/重开/删除待办和任务、管理定时任务的确认卡片")
        if (canRemoteMemory) add("检索你单独授权共享的私人记忆")
        if (canWriteMemory) add("提出保存私人记忆的确认建议")
        if (canAlarm) add("生成设置系统闹钟或倒计时的确认卡片")
        if (canWeb) add("联网搜索公开网页与读取网页正文（须引用来源链接）")
        if (canSocialRead) add("读取通知聚合的社交会话消息摘要（验证码已脱敏）")
        if (canSocialWrite) add("生成社交消息回复/分享确认卡片（用户确认后才执行）")
    }
    val disabled = buildList {
        if (!canRemoteReadWork) add("读取本机日程待办远程摘要（可在「我的 → 助手权限 → 查看日程、待办与任务」下开启允许向远程 API 发送摘要）")
        if (!canWriteWork) add("创建/修改/删除待办与任务草稿（可在助手权限开启）")
        if (!canRemoteMemory) add("读取私人记忆（可在「我的 → 数据与隐私」开启 API 记忆共享并逐条授权）")
        if (!canAlarm) add("设置闹钟与计时器（可在助手权限开启）")
        if (!canWeb) add("联网搜索与网页读取（可在助手权限开启并单独授权远程共享）")
        if (!canSocialRead) add("读取社交会话消息（可在助手权限开启并单独授权远程共享）")
        if (!canSocialWrite) add("社交消息回复与分享确认卡片（可在助手权限开启）")
    }
    return buildString {
        append("当前（")
        append(today)
        append("）已授权给本次远程对话的助手工具：")
        append(if (enabled.isEmpty()) "无（仅可纯文本交流，未授权写入与读取工具）" else enabled.joinToString("；"))
        append("。")
        if (disabled.isNotEmpty()) {
            append("未向远程模型开放的本机权限：")
            append(disabled.joinToString("；"))
            append("。")
        }
        append("产品能力边界：不具备生成图片/视频、代拨电话、代付款或输验证码、直接发送短信及接入外部第三方账号连接器的能力；PDF/DOCX/XLSX/PPTX 正文已在本机提取并随消息提供，扫描页图仅在用户开启图片上传时可见。")
        append("联网搜索与网页读取、社交会话读取/回复/分享仅在用户于「助手权限」开启并（如需）单独授权远程共享后可用；回复与分享必须经确认卡片，绝不自动代发。")
    }
}

private fun fnDef(
    name: String,
    description: String,
    properties: JSONObject,
    required: List<String> = emptyList(),
): JSONObject {
    val schema = JSONObject()
        .put("type", "object")
        .put("properties", properties)
    if (required.isNotEmpty()) schema.put("required", JSONArray(required))
    return JSONObject()
        .put("type", "function")
        .put(
            "function",
            JSONObject()
                .put("name", name)
                .put("description", description)
                .put("parameters", schema),
        )
}

private fun prop(type: String, description: String, enumValues: List<String>? = null): JSONObject =
    JSONObject().put("type", type).put("description", description).apply {
        if (enumValues != null) put("enum", JSONArray(enumValues))
    }

internal fun buildRemoteToolDefinitions(snapshot: Snapshot): JSONArray {
    val array = JSONArray()
    if (snapshot.allowsAgentRemote(AgentScope.WORK_READ)) {
        array.put(
            fnDef(
                name = "query_schedule",
                description = "查询用户本机日程与待办记录。可按日期范围、关键词筛选；询问安排或查找已有待办 ID 时使用。",
                properties = JSONObject()
                    .put("start_date", prop("string", "起始日期 YYYY-MM-DD，可选"))
                    .put("end_date", prop("string", "截止日期 YYYY-MM-DD，可选"))
                    .put("date", prop("string", "单日 YYYY-MM-DD（等同同时设起止日期），可选"))
                    .put("keyword", prop("string", "标题、地点或备注关键词，可选"))
                    .put("include_completed", prop("boolean", "是否包含已完成待办，默认 false"))
                    .put("limit", prop("integer", "返回条数上限（1..20，默认 20）")),
            ),
        )
        array.put(
            fnDef(
                name = "find_free_slots",
                description = "根据本机日程和未完成待办计算指定日期范围内的空闲时间段。",
                properties = JSONObject()
                    .put("start_date", prop("string", "起始日期 YYYY-MM-DD，默认今天"))
                    .put("end_date", prop("string", "截止日期 YYYY-MM-DD，默认与起始日期相同（最多 14 天）"))
                    .put("date", prop("string", "单日 YYYY-MM-DD，可选"))
                    .put("duration_minutes", prop("integer", "所需最小时长（分钟），默认 60"))
                    .put("period", prop("string", "时段筛选", listOf("all", "morning", "afternoon", "evening"))),
            ),
        )
        array.put(
            fnDef(
                name = "query_automations",
                description = "查询用户本机定时任务。需要管理已有任务时先查询 ID；可返回启停状态、模板、周期与自定义提醒文案。",
                properties = JSONObject()
                    .put("keyword", prop("string", "任务名称或自定义文案关键词，可选"))
                    .put("include_paused", prop("boolean", "是否包含已暂停任务，默认 true"))
                    .put("limit", prop("integer", "返回条数上限（1..20，默认 20）")),
            ),
        )
    }
    if (snapshot.option("remote_memory") == "on") {
        array.put(
            fnDef(
                name = "search_memory",
                description = "检索用户已单独授权向模型共享的私人记忆。",
                properties = JSONObject()
                    .put("keyword", prop("string", "搜索关键词，留空返回最近已授权记忆")),
            ),
        )
    }
    if (snapshot.allowsAgent(AgentScope.WORK_WRITE)) {
        array.put(
            fnDef(
                name = "create_todo",
                description = "创建一条待办或日程安排草稿并生成确认卡片（需用户点确认才会写入）。多条事项请分别调用。",
                properties = JSONObject()
                    .put("title", prop("string", "待办或日程标题（简洁明确，120 字以内）"))
                    .put("date", prop("string", "日期 YYYY-MM-DD，未指定日期可留空"))
                    .put("start_time", prop("string", "开始或截止时刻 HH:mm，可选"))
                    .put("end_time", prop("string", "结束时刻 HH:mm（有 start_time 时可用）"))
                    .put("location", prop("string", "地点或教室，可选"))
                    .put("note", prop("string", "补充备注，可选"))
                    .put("priority", prop("string", "优先级", listOf("normal", "low", "medium", "high")))
                    .put("repeat", prop("string", "重复周期", listOf("none", "daily", "weekdays", "weekly", "monthly", "yearly")))
                    .put("reminder_minutes", prop("integer", "提前提醒分钟数（0=准时，5/10/15/30/60，1440=1天，10080=1周）")),
                required = listOf("title"),
            ),
        )
        array.put(
            fnDef(
                name = "complete_todo",
                description = "生成将指定待办标记为已完成的确认卡片。",
                properties = JSONObject()
                    .put("id", prop("string", "待办 ID（优先使用 query_schedule 查到的 ID）"))
                    .put("title", prop("string", "待办精确标题")),
            ),
        )
        array.put(
            fnDef(
                name = "reopen_todo",
                description = "生成将已完成待办重新打开的确认卡片。",
                properties = JSONObject()
                    .put("id", prop("string", "待办 ID"))
                    .put("title", prop("string", "待办精确标题")),
            ),
        )
        array.put(
            fnDef(
                name = "delete_todo",
                description = "生成删除指定待办的确认卡片（不可逆操作，需用户点确认）。",
                properties = JSONObject()
                    .put("id", prop("string", "待办 ID"))
                    .put("title", prop("string", "待办精确标题")),
            ),
        )
        array.put(
            fnDef(
                name = "create_task",
                description = "生成一条任务草稿确认卡片。",
                properties = JSONObject()
                    .put("title", prop("string", "任务标题"))
                    .put("date", prop("string", "截止日期 YYYY-MM-DD，可选"))
                    .put("note", prop("string", "补充说明，可选")),
                required = listOf("title"),
            ),
        )
        array.put(
            fnDef(
                name = "create_automation",
                description = "创建本机定时任务确认卡片。支持早晚简报、截止检查、七日回顾与自定义文案提醒；用户确认后才保存并启用。",
                properties = JSONObject()
                    .put("title", prop("string", "任务名称，可选；默认使用模板名或提醒文案"))
                    .put("template", prop("string", "运行模板", listOf("BRIEF", "EVENING_BRIEF", "DEADLINES", "REVIEW", "CUSTOM")))
                    .put("cadence", prop("string", "重复周期", listOf("ONCE", "DAILY", "WEEKLY")))
                    .put("first_run", prop("string", "首次运行本地时间 YYYY-MM-DDTHH:mm；单次任务必须是未来时间"))
                    .put("custom_message", prop("string", "CUSTOM 模板必填的自定义提醒正文，500 字以内"))
                    .put("notify_when_done", prop("boolean", "完成时是否发送概括系统通知，默认 false")),
                required = listOf("template", "cadence", "first_run"),
            ),
        )
        array.put(
            fnDef(
                name = "set_automation_enabled",
                description = "生成启用或暂停指定定时任务的确认卡片。优先使用 query_automations 返回的 ID。",
                properties = JSONObject()
                    .put("id", prop("string", "定时任务 ID"))
                    .put("title", prop("string", "定时任务精确名称，无 ID 时可用"))
                    .put("enabled", prop("boolean", "true=启用，false=暂停")),
                required = listOf("enabled"),
            ),
        )
        array.put(
            fnDef(
                name = "delete_automation",
                description = "生成删除指定定时任务的确认卡片；已有执行历史保留，用户确认后才删除。",
                properties = JSONObject()
                    .put("id", prop("string", "定时任务 ID"))
                    .put("title", prop("string", "定时任务精确名称，无 ID 时可用")),
            ),
        )
    }
    if (snapshot.allowsAgent(AgentScope.MEMORY_WRITE)) {
        array.put(
            fnDef(
                name = "save_memory",
                description = "提出保存一条私人记忆的建议卡片（自动过滤密码、验证码等敏感凭据）。",
                properties = JSONObject()
                    .put("content", prop("string", "要记住的偏好、习惯、目标或事件"))
                    .put("category", prop("string", "记忆分类", listOf("PROFILE", "HABIT", "GOAL", "PROJECT", "EVENT"))),
                required = listOf("content"),
            ),
        )
    }
    if (snapshot.allowsAgent(AgentScope.ALARM_SET)) {
        array.put(
            fnDef(
                name = "set_alarm",
                description = "生成设置手机系统闹钟的确认卡片（用户确认后调起系统时钟）。",
                properties = JSONObject()
                    .put("hour", prop("integer", "小时 0..23"))
                    .put("minute", prop("integer", "分钟 0..59"))
                    .put("label", prop("string", "闹钟标签，可选")),
                required = listOf("hour", "minute"),
            ),
        )
        array.put(
            fnDef(
                name = "set_timer",
                description = "生成启动手机系统倒计时的确认卡片（用户确认后调起系统时钟）。",
                properties = JSONObject()
                    .put("seconds", prop("integer", "倒计时秒数（1..86400）"))
                    .put("label", prop("string", "计时标签，可选")),
                required = listOf("seconds"),
            ),
        )
    }
    if (snapshot.allowsAgentRemote(AgentScope.WEB_SEARCH)) {
        array.put(
            fnDef(
                name = "web_search",
                description = "联网搜索公开网页，返回标题、链接与摘要。仅公开 HTTPS 来源；遇反爬或验证码会如实返回错误，绝不绕过。引用结果时须给出链接。",
                properties = JSONObject()
                    .put("query", prop("string", "搜索关键词")),
                required = listOf("query"),
            ),
        )
        array.put(
            fnDef(
                name = "web_fetch",
                description = "读取指定公开 HTTPS 网页的正文文本（有体积与字数上限）。内网、本机或非 HTTPS 地址会被拒绝。",
                properties = JSONObject()
                    .put("url", prop("string", "要读取的公开 HTTPS 网页链接")),
                required = listOf("url"),
            ),
        )
    }
    if (snapshot.allowsAgentRemote(AgentScope.SOCIAL_READ)) {
        array.put(
            fnDef(
                name = "read_social_messages",
                description = "读取通知监听聚合的社交会话消息（微信/QQ 等，验证码已脱敏，仅内存缓存）。",
                properties = JSONObject()
                    .put("reference", prop("string", "应用名或联系人，可选")),
            ),
        )
    }
    if (snapshot.allowsAgent(AgentScope.SOCIAL_WRITE) && snapshot.allowsAgentRemote(AgentScope.SOCIAL_READ)) {
        array.put(
            fnDef(
                name = "reply_social_message",
                description = "生成经官方 RemoteInput 回复社交通知的确认卡片；用户确认后才发送，绝不自动代发。",
                properties = JSONObject()
                    .put("reference", prop("string", "应用名+联系人或会话标题"))
                    .put("text", prop("string", "回复内容")),
                required = listOf("reference", "text"),
            ),
        )
    }
    if (snapshot.allowsAgent(AgentScope.SOCIAL_WRITE)) {
        array.put(
            fnDef(
                name = "send_social_message",
                description = "生成分享确认卡片：复制正文并调起目标社交应用，由用户本人完成发送；不直接代发。",
                properties = JSONObject()
                    .put("app", prop("string", "目标应用名，如微信/QQ，可选"))
                    .put("text", prop("string", "要分享的文案")),
                required = listOf("text"),
            ),
        )
    }
    return array
}

internal fun parseModelToolCalls(msgObj: JSONObject): List<RemoteToolCall> {
    val array = msgObj.optJSONArray("tool_calls") ?: return emptyList()
    val result = mutableListOf<RemoteToolCall>()
    for (i in 0 until array.length()) {
        val obj = array.optJSONObject(i) ?: continue
        val id = obj.optString("id").trim().ifEmpty { "call_$i" }
        val fn = obj.optJSONObject("function") ?: continue
        val name = fn.optString("name").trim()
        if (name.isEmpty()) continue
        val argsRaw = when (val raw = fn.opt("arguments")) {
            is String -> raw
            is JSONObject -> raw.toString()
            null, JSONObject.NULL -> "{}"
            else -> raw.toString()
        }
        result += RemoteToolCall(id = id, name = name, rawArguments = argsRaw)
    }
    return result
}

internal fun validToolCallBatch(message: JSONObject, calls: List<RemoteToolCall>): Boolean {
    val raw = message.optJSONArray("tool_calls") ?: return false
    if (raw.length() != calls.size || calls.isEmpty()) return false
    val ids = mutableSetOf<String>()
    return calls.indices.all { i ->
        val id = raw.optJSONObject(i)?.opt("id") as? String
        id != null && id == calls[i].id && ids.add(id)
    }
}

internal fun shouldFallbackWithoutTools(httpCode: Int, errorBody: String): Boolean {
    if (httpCode != 400 && httpCode != 422) return false
    val lower = errorBody.lowercase(Locale.ROOT)
    val nonToolErrors = listOf("invalid_api_key", "insufficient_quota", "context_length_exceeded", "authentication_error")
    return nonToolErrors.none { lower.contains(it) }
}

internal fun JSONObject.str(vararg keys: String): String {
    for (k in keys) {
        if (has(k) && !isNull(k)) {
            val v = optString(k, "").trim()
            if (v.isNotEmpty() && v != "null") return v
        }
    }
    return ""
}

private fun JSONObject.intOrNull(vararg keys: String): Int? {
    for (k in keys) {
        if (has(k) && !isNull(k)) {
            val raw = opt(k)
            when (raw) {
                is Number -> return raw.toInt()
                is String -> raw.trim().toIntOrNull()?.let { return it }
            }
        }
    }
    return null
}

internal fun toolError(code: String, message: String): String =
    JSONObject().put("error", code).put("message", message).toString()

private fun toolQueued(title: String, detail: String = ""): String = JSONObject()
    .put("status", "queued_for_confirmation")
    .put("title", title)
    .apply { if (detail.isNotEmpty()) put("detail", detail) }
    .put("message", "已生成确认卡片，等待用户点击确认，尚未写入本机数据。")
    .toString()

private fun mapPriorityArg(raw: String): TodoPriority? = when (raw.trim().lowercase(Locale.ROOT)) {
    "", "normal", "普通", "p3" -> TodoPriority.NORMAL
    "low", "低", "低优先", "p2" -> TodoPriority.LOW
    "medium", "mid", "中", "中优先", "p1" -> TodoPriority.MEDIUM
    "high", "高", "高优先", "紧急", "p0" -> TodoPriority.HIGH
    else -> null
}

private fun mapRepeatArg(raw: String): TodoRepeat? = when (raw.trim().lowercase(Locale.ROOT)) {
    "", "none", "不重复" -> TodoRepeat.NONE
    "daily", "每天", "每日" -> TodoRepeat.DAILY
    "weekdays", "工作日" -> TodoRepeat.WEEKDAYS
    "weekly", "每周" -> TodoRepeat.WEEKLY
    "monthly", "每月" -> TodoRepeat.MONTHLY
    "yearly", "每年" -> TodoRepeat.YEARLY
    else -> null
}

internal fun executeRemoteToolCall(
    call: RemoteToolCall,
    snapshot: Snapshot,
    today: LocalDate,
    collected: CollectedProposals,
): RemoteToolExecOutcome {
    val args = runCatching {
        val trimmed = call.rawArguments.trim()
        if (trimmed.isEmpty()) JSONObject() else JSONObject(trimmed)
    }.getOrElse {
        return RemoteToolExecOutcome(call.id, toolError("invalid_arguments", "参数 JSON 格式无效，请检查后重试。"))
    }

    val payload = when (call.name) {
        "query_schedule" -> execQuerySchedule(args, snapshot, today)
        "find_free_slots" -> execFindFreeSlots(args, snapshot, today)
        "query_automations" -> execQueryAutomations(args, snapshot)
        "search_memory" -> execSearchMemory(args, snapshot)
        "create_todo" -> execCreateTodo(args, snapshot, collected)
        "complete_todo" -> execMutateTodo(args, snapshot, collected, complete = true, delete = false)
        "reopen_todo" -> execMutateTodo(args, snapshot, collected, complete = false, delete = false)
        "delete_todo" -> execMutateTodo(args, snapshot, collected, complete = null, delete = true)
        "create_task" -> execCreateTask(args, snapshot, collected)
        "create_automation" -> execCreateAutomation(args, snapshot, collected)
        "set_automation_enabled" -> execSetAutomationEnabled(args, snapshot, collected)
        "delete_automation" -> execDeleteAutomation(args, snapshot, collected)
        "save_memory" -> execSaveMemory(args, snapshot, collected)
        "set_alarm" -> execSetAlarm(args, snapshot, collected)
        "set_timer" -> execSetTimer(args, snapshot, collected)
        "web_search" -> execWebSearch(args, snapshot)
        "web_fetch" -> execWebFetch(args, snapshot)
        "read_social_messages" -> execReadSocialMessages(args, snapshot)
        "reply_social_message" -> execReplySocialMessage(args, snapshot, collected)
        "send_social_message" -> execSendSocialMessage(args, snapshot, collected)
        else -> toolError("unknown_tool", "未识别的工具名：${call.name}")
    }
    // 修改权限不包含读取权限。确认卡保留在手机上，仅向模型报告排队状态。
    val result = when {
        call.name in setOf("complete_todo", "reopen_todo", "delete_todo", "set_automation_enabled", "delete_automation") &&
            !snapshot.allowsAgentRemote(AgentScope.WORK_READ) &&
            JSONObject(payload).optString("status") == "queued_for_confirmation" -> toolQueued("操作待确认")
        else -> boundedToolResult(payload)
    }
    return RemoteToolExecOutcome(call.id, result)
}

private fun execQuerySchedule(args: JSONObject, snapshot: Snapshot, today: LocalDate): String {
    if (!snapshot.allowsAgentRemote(AgentScope.WORK_READ)) {
        return toolError("permission_denied", "用户未开启向远程 API 共享日程与待办摘要权限。")
    }
    val singleDateRaw = args.str("date", "日期")
    val startRaw = args.str("start_date", "开始日期").ifEmpty { singleDateRaw }
    val endRaw = args.str("end_date", "结束日期").ifEmpty { singleDateRaw }
    val startDate = if (startRaw.isNotEmpty()) {
        runCatching { LocalDate.parse(startRaw) }.getOrElse {
            return toolError("invalid_date", "start_date 格式需为 YYYY-MM-DD。")
        }
    } else null
    val endDate = if (endRaw.isNotEmpty()) {
        runCatching { LocalDate.parse(endRaw) }.getOrElse {
            return toolError("invalid_date", "end_date 格式需为 YYYY-MM-DD。")
        }
    } else null
    val keyword = args.str("keyword", "关键词")
    val includeCompleted = args.optBoolean("include_completed", false)
    val limit = (args.intOrNull("limit") ?: 20).coerceIn(1, 20)

    val allItems = snapshot.allUnifiedScheduleItems()
    val filtered = allItems.filter { entry ->
        if (!includeCompleted && entry.kind == Kind.TODO && entry.flag) return@filter false
        val day = entry.unifiedDay()
        if (startDate != null && (day == null || day.isBefore(startDate))) return@filter false
        if (endDate != null && (day == null || day.isAfter(endDate))) return@filter false
        if (keyword.isNotEmpty()) {
            val d = entry.todoDetails()
            val hit = entry.title.contains(keyword, true) ||
                entry.body.contains(keyword, true) ||
                d.cleanLocation.contains(keyword, true)
            if (!hit) return@filter false
        }
        true
    }.sortedWith(compareBy<Entry>({ it.unifiedDay() ?: LocalDate.MAX }, { it.unifiedSortMinuteKey() }))

    val total = filtered.size
    val itemsArr = JSONArray()
    filtered.take(limit).forEach { entry ->
        val obj = JSONObject()
            .put("id", entry.id)
            .put("kind", if (entry.kind == Kind.EVENT) "event" else "todo")
            .put("title", entry.title)
            .put("date", entry.day)
            .put("completed", entry.flag)
        if (entry.kind == Kind.TODO) {
            val d = entry.todoDetails()
            if (d.cleanDueTime.isNotEmpty()) obj.put("start_time", d.cleanDueTime)
            if (d.cleanEndTime.isNotEmpty()) obj.put("end_time", d.cleanEndTime)
            if (d.cleanLocation.isNotEmpty()) obj.put("location", d.cleanLocation)
            if (d.priority != TodoPriority.NORMAL) obj.put("priority", d.priority.name)
            if (d.repeat != TodoRepeat.NONE) obj.put("repeat", d.repeat.name)
            reminderLabel(entry)?.let { obj.put("reminder", it) }
        } else {
            obj.put("time", entry.formatEventTimeSummary())
            val loc = entry.eventLocation()
            if (loc.isNotEmpty()) obj.put("location", loc)
        }
        itemsArr.put(obj)
    }
    return JSONObject()
        .put("today", today.toString())
        .put("total", total)
        .put("items", itemsArr)
        .toString()
}

private fun execFindFreeSlots(args: JSONObject, snapshot: Snapshot, today: LocalDate): String {
    if (!snapshot.allowsAgentRemote(AgentScope.WORK_READ)) {
        return toolError("permission_denied", "用户未开启向远程 API 共享日程与待办摘要权限。")
    }
    val singleRaw = args.str("date", "日期")
    val startRaw = args.str("start_date", "开始日期").ifEmpty { singleRaw }
    val endRaw = args.str("end_date", "结束日期").ifEmpty { singleRaw }
    val start = if (startRaw.isNotEmpty()) {
        runCatching { LocalDate.parse(startRaw) }.getOrElse {
            return toolError("invalid_date", "日期格式需为 YYYY-MM-DD。")
        }
    } else today
    val end = if (endRaw.isNotEmpty()) {
        runCatching { LocalDate.parse(endRaw) }.getOrElse {
            return toolError("invalid_date", "日期格式需为 YYYY-MM-DD。")
        }
    } else start
    val duration = (args.intOrNull("duration_minutes", "时长") ?: 60).coerceIn(15, 720)
    val period = DayPeriod.fromInput(args.str("period", "时段"))
    val slots = computeFreeSlots(snapshot, start, end, duration, period)
    return JSONObject()
        .put("period", period.label)
        .put("duration_minutes", duration)
        .put("summary", formatFreeSlotsReply(slots, duration, period))
        .toString()
}

private fun execSearchMemory(args: JSONObject, snapshot: Snapshot): String {
    if (snapshot.option("remote_memory") != "on") {
        return toolError("permission_denied", "用户未开启 API 记忆共享总开关。")
    }
    val keyword = args.str("keyword", "关键词")
    val authorized = snapshot.shareableMemories().filter { entry ->
        keyword.isEmpty() ||
            entry.title.contains(keyword, true) ||
            entry.body.contains(keyword, true) ||
            entry.tag.contains(keyword, true)
    }
    val arr = JSONArray()
    authorized.take(12).forEach { entry ->
        val label = MemoryType.entries.firstOrNull { it.name == entry.tag }?.label ?: entry.tag
        arr.put(
            JSONObject()
                .put("id", entry.id)
                .put("category", label)
                .put("content", entry.capturedMemory().take(300)),
        )
    }
    return JSONObject()
        .put("total", authorized.size)
        .put("memories", arr)
        .toString()
}

internal fun queueProposal(
    collected: CollectedProposals,
    dedupKey: String,
    proposal: Proposal,
): String {
    if (dedupKey in collected.seenKeys) {
        return toolQueued(proposal.title, proposal.approvalDetail)
    }
    if (collected.totalCount >= AGENT_MAX_PROPOSALS_PER_TURN) {
        return toolError("limit_exceeded", "单轮最多生成 $AGENT_MAX_PROPOSALS_PER_TURN 张确认卡片，其余请分批处理。")
    }
    collected.seenKeys += dedupKey
    collected.proposals += proposal
    return toolQueued(proposal.title, proposal.approvalDetail)
}

private fun queueDeviceProposal(
    collected: CollectedProposals,
    dedupKey: String,
    proposal: DeviceProposal,
): String {
    if (dedupKey in collected.seenKeys) {
        return toolQueued(proposal.title, proposal.approvalDetail)
    }
    if (collected.totalCount >= AGENT_MAX_PROPOSALS_PER_TURN) {
        return toolError("limit_exceeded", "单轮最多生成 $AGENT_MAX_PROPOSALS_PER_TURN 张确认卡片，其余请分批处理。")
    }
    collected.seenKeys += dedupKey
    collected.deviceProposals += proposal
    return toolQueued(proposal.title, proposal.approvalDetail)
}

private fun execCreateTodo(args: JSONObject, snapshot: Snapshot, collected: CollectedProposals): String {
    if (!snapshot.allowsAgent(AgentScope.WORK_WRITE)) {
        return toolError("permission_denied", "「${AgentScope.WORK_WRITE.title}」已关闭。")
    }
    val title = args.str("title", "标题").take(120)
    if (title.isBlank()) return toolError("invalid_arguments", "title 不能为空。")
    val dateStr = args.str("date", "日期")
    if (dateStr.isNotEmpty() && runCatching { LocalDate.parse(dateStr) }.isFailure) {
        return toolError("invalid_date", "date 格式无效，需为 YYYY-MM-DD。")
    }
    val rawStart = args.str("start_time", "开始时间")
    val startTime = if (rawStart.isEmpty()) "" else {
        normalizeClockString(rawStart) ?: return toolError("invalid_time", "start_time 格式无效，需为 HH:mm。")
    }
    val rawEnd = args.str("end_time", "结束时间")
    val endTime = if (rawEnd.isEmpty()) "" else {
        if (startTime.isEmpty()) return toolError("invalid_time", "设置 end_time 时必须同时提供 start_time。")
        normalizeClockString(rawEnd, allowDayEnd = true) ?: return toolError("invalid_time", "end_time 格式无效，需为 HH:mm。")
    }
    val location = args.str("location", "地点").take(TODO_LOCATION_LENGTH)
    val note = args.str("note", "备注").take(500)
    val priority = mapPriorityArg(args.str("priority", "优先级"))
        ?: return toolError("invalid_arguments", "priority 无效，可选 normal/low/medium/high。")
    val repeat = mapRepeatArg(args.str("repeat", "重复"))
        ?: return toolError("invalid_arguments", "repeat 无效，可选 none/daily/weekdays/weekly/monthly/yearly。")
    if (repeat != TodoRepeat.NONE && dateStr.isEmpty()) {
        return toolError("missing_date", "设置重复周期时需要先确定起始日期（请先向用户询问日期）。")
    }
    val remMins = args.intOrNull("reminder_minutes", "提前提醒分钟")
    val reminder = when {
        remMins == null -> ""
        remMins < 0 -> return toolError("invalid_arguments", "reminder_minutes 不能为负数。")
        dateStr.isEmpty() -> return toolError("missing_date", "设置提醒需要确定日期。")
        else -> "due:${nearestReminderLead(remMins)}"
    }
    val proposal = Proposal(
        kind = Kind.TODO,
        title = title,
        body = note,
        date = dateStr,
        clock = startTime,
        endTime = endTime,
        location = location,
        priority = if (priority == TodoPriority.NORMAL) "" else priority.name,
        repeat = if (repeat == TodoRepeat.NONE) "" else repeat.name,
        reminder = reminder,
    )
    val dedupKey = "create_todo|$title|$dateStr|$startTime|$endTime|$location"
    return queueProposal(collected, dedupKey, proposal)
}

private fun execMutateTodo(
    args: JSONObject,
    snapshot: Snapshot,
    collected: CollectedProposals,
    complete: Boolean?,
    delete: Boolean,
): String {
    if (!snapshot.allowsAgent(AgentScope.WORK_WRITE)) {
        return toolError("permission_denied", "「${AgentScope.WORK_WRITE.title}」已关闭。")
    }
    val targetId = args.str("id")
    val title = args.str("title", "标题")
    if (targetId.isEmpty() && title.isEmpty()) {
        return toolError("invalid_arguments", "请提供 id 或精确 title。")
    }
    val canRevealList = snapshot.allowsAgentRemote(AgentScope.WORK_READ)
    val pool = snapshot[Kind.TODO].filter { item ->
        if (delete) true else item.flag != complete
    }
    val candidates = if (targetId.isNotEmpty()) {
        pool.filter { it.id == targetId }
    } else {
        pool.filter { it.title.equals(title, ignoreCase = true) }
    }
    val target = candidates.singleOrNull() ?: return when {
        candidates.isEmpty() -> toolError("not_found", "没有找到符合条件的待办。")
        canRevealList -> {
            val listText = candidates.take(5).joinToString("；") { "${it.title}(id=${it.id}, 日期=${it.day.ifEmpty { "无" }})" }
            toolError("ambiguous", "匹配到多条同名待办，请向用户确认或传 id：$listText")
        }
        else -> toolError("ambiguous", "存在多条同名待办，请让用户提供更具体的名称或在待办列表中操作。")
    }
    val proposal = Proposal(
        kind = Kind.TODO,
        title = target.title,
        date = target.day,
        targetId = target.id,
        targetUpdatedAt = target.updatedAt,
        complete = complete,
        delete = delete,
    )
    val actionTag = if (delete) "delete" else if (complete == true) "complete" else "reopen"
    return queueProposal(collected, "$actionTag|${target.id}", proposal)
}

private fun execCreateTask(args: JSONObject, snapshot: Snapshot, collected: CollectedProposals): String {
    if (!snapshot.allowsAgent(AgentScope.WORK_WRITE)) {
        return toolError("permission_denied", "「${AgentScope.WORK_WRITE.title}」已关闭。")
    }
    val title = args.str("title", "标题").take(120)
    if (title.isBlank()) return toolError("invalid_arguments", "title 不能为空。")
    val dateStr = args.str("date", "日期")
    if (dateStr.isNotEmpty() && runCatching { LocalDate.parse(dateStr) }.isFailure) {
        return toolError("invalid_date", "date 格式无效，需为 YYYY-MM-DD。")
    }
    val note = args.str("note", "备注").take(500)
    return queueProposal(
        collected,
        "create_task|$title|$dateStr",
        Proposal(Kind.TASK, title = title, body = note, date = dateStr),
    )
}

private fun execSaveMemory(args: JSONObject, snapshot: Snapshot, collected: CollectedProposals): String {
    if (!snapshot.allowsAgent(AgentScope.MEMORY_WRITE)) {
        return toolError("permission_denied", "「${AgentScope.MEMORY_WRITE.title}」已关闭。")
    }
    val content = args.str("content", "内容").take(500)
    if (content.isBlank()) return toolError("invalid_arguments", "content 不能为空。")
    if (sensitivePattern.containsMatchIn(content)) {
        return toolError("sensitive_rejected", "包含凭据、验证码或证件信息，安全策略拒绝保存为记忆。")
    }
    val rawCat = args.str("category", "分类").uppercase(Locale.ROOT)
    val type = MemoryType.entries.firstOrNull { it.name == rawCat } ?: when {
        content.contains("项目") -> MemoryType.PROJECT
        content.contains("目标") || content.contains("计划") -> MemoryType.GOAL
        content.contains("习惯") || content.contains("通常") || content.contains("喜欢") -> MemoryType.HABIT
        content.contains("发生") || content.contains("经历") || content.contains("生日") -> MemoryType.EVENT
        else -> MemoryType.PROFILE
    }
    val proposal = Proposal(
        kind = Kind.MEMORY,
        title = content.take(100),
        body = content.takeIf { it.length > 100 }.orEmpty(),
        category = type.name,
    )
    return queueProposal(collected, "save_memory|${proposal.title}|${type.name}", proposal)
}

private fun execSetAlarm(args: JSONObject, snapshot: Snapshot, collected: CollectedProposals): String {
    if (!snapshot.allowsAgent(AgentScope.ALARM_SET)) {
        return toolError("permission_denied", "「${AgentScope.ALARM_SET.title}」已关闭。")
    }
    val hour = args.intOrNull("hour", "小时") ?: return toolError("invalid_arguments", "缺少 hour。")
    val minute = args.intOrNull("minute", "分钟") ?: return toolError("invalid_arguments", "缺少 minute。")
    if (hour !in 0..23 || minute !in 0..59) {
        return toolError("invalid_arguments", "hour 需为 0..23，minute 需为 0..59。")
    }
    val label = args.str("label", "标签").take(60)
    val timeText = String.format(Locale.ROOT, "%02d:%02d", hour, minute)
    val dp = DeviceProposal(
        action = "alarm_set",
        title = "闹钟 $timeText" + if (label.isNotEmpty()) " · $label" else "",
        args = linkedMapOf(
            "hour" to hour.toString(),
            "minute" to minute.toString(),
            "time" to timeText,
            "message" to label,
        ),
    )
    return queueDeviceProposal(collected, "alarm|$timeText|$label", dp)
}

private fun execSetTimer(args: JSONObject, snapshot: Snapshot, collected: CollectedProposals): String {
    if (!snapshot.allowsAgent(AgentScope.ALARM_SET)) {
        return toolError("permission_denied", "「${AgentScope.ALARM_SET.title}」已关闭。")
    }
    val seconds = args.intOrNull("seconds", "秒数") ?: return toolError("invalid_arguments", "缺少 seconds。")
    if (seconds !in 1..86_400) {
        return toolError("invalid_arguments", "seconds 需在 1..86400 秒之间。")
    }
    val label = args.str("label", "标签").take(60)
    val durLabel = formatCallDuration(seconds.toLong())
    val dp = DeviceProposal(
        action = "timer_set",
        title = "倒计时 $durLabel" + if (label.isNotEmpty()) " · $label" else "",
        args = linkedMapOf(
            "seconds" to seconds.toString(),
            "durationLabel" to durLabel,
            "message" to label,
        ),
    )
    return queueDeviceProposal(collected, "timer|$seconds|$label", dp)
}

private val remoteWebClient = WebSearchClient()

private fun snapshotWebSearchKeys(snapshot: Snapshot): WebSearchKeys {
    fun read(key: String): String = runCatching { KeyVault.decrypt(snapshot.option(key)) }.getOrDefault("")
    return WebSearchKeys(
        bocha = read(WEB_SEARCH_KEY_BOCHA),
        tavily = read(WEB_SEARCH_KEY_TAVILY),
        serper = read(WEB_SEARCH_KEY_SERPER),
        kimi = read(WEB_SEARCH_KEY_KIMI),
    )
}

private fun execWebSearch(args: JSONObject, snapshot: Snapshot): String {
    if (!snapshot.allowsAgentRemote(AgentScope.WEB_SEARCH)) {
        return toolError("permission_denied", "用户未开启联网搜索或未授权向远程 API 共享搜索结果。")
    }
    val query = WebSearchPolicy.sanitizeQuery(args.str("query", "keyword"))
    if (query.isEmpty()) return toolError("invalid_arguments", "query 不能为空。")
    val outcome = kotlinx.coroutines.runBlocking {
        remoteWebClient.search(query, snapshotWebSearchKeys(snapshot), snapshot.option(WEB_SEARCH_ENGINE_OPTION).ifBlank { "auto" })
    }.getOrElse { return toolError("search_failed", it.message ?: "联网搜索失败") }
    val arr = JSONArray()
    outcome.results.forEach { r ->
        arr.put(JSONObject().put("title", r.title).put("url", r.url).put("snippet", r.snippet))
    }
    return JSONObject()
        .put("engine", outcome.engineLabel)
        .put("results", arr)
        .put("notice", outcome.notice)
        .toString()
}

private fun execWebFetch(args: JSONObject, snapshot: Snapshot): String {
    if (!snapshot.allowsAgentRemote(AgentScope.WEB_SEARCH)) {
        return toolError("permission_denied", "用户未开启联网搜索或未授权向远程 API 共享网页正文。")
    }
    val url = args.str("url", "链接")
    if (!WebSearchPolicy.isSafePublicUrl(url)) {
        return toolError("invalid_arguments", "仅支持公开 HTTPS 网页地址。")
    }
    val outcome = kotlinx.coroutines.runBlocking { remoteWebClient.fetch(url) }
        .getOrElse { return toolError("fetch_failed", it.message ?: "网页读取失败") }
    return JSONObject()
        .put("url", outcome.url)
        .put("title", outcome.title)
        .put("text", outcome.text)
        .put("truncated", outcome.truncated)
        .toString()
}

private fun execReadSocialMessages(args: JSONObject, snapshot: Snapshot): String {
    if (!snapshot.allowsAgentRemote(AgentScope.SOCIAL_READ)) {
        return toolError("permission_denied", "用户未开启社交会话读取或未授权向远程 API 共享摘要。")
    }
    val reference = args.str("reference", "应用或联系人")
    val list = SocialMessageStore.conversations.value
    val filtered = if (reference.isBlank()) list else socialCandidates(list, reference)
    val arr = JSONArray()
    filtered.take(8).forEach { c ->
        val messages = JSONArray()
        c.messages.takeLast(4).forEach { m ->
            messages.put(JSONObject().put("sender", m.sender).put("text", m.text))
        }
        arr.put(
            JSONObject()
                .put("app", c.appLabel)
                .put("conversation", c.title)
                .put("can_reply", c.canReply)
                .put("messages", messages),
        )
    }
    return JSONObject().put("total", filtered.size).put("conversations", arr).toString()
}

private fun execReplySocialMessage(args: JSONObject, snapshot: Snapshot, collected: CollectedProposals): String {
    if (!snapshot.allowsAgent(AgentScope.SOCIAL_WRITE)) {
        return toolError("permission_denied", "「${AgentScope.SOCIAL_WRITE.title}」已关闭。")
    }
    if (!snapshot.allowsAgentRemote(AgentScope.SOCIAL_READ)) {
        return toolError("permission_denied", "回复通知需单独授权远程读取社交会话。")
    }
    val reference = args.str("reference", "会话")
    if (reference.isBlank()) return toolError("invalid_arguments", "请指定回复对象。")
    val text = args.str("text", "回复内容").take(500)
    if (text.isBlank()) return toolError("invalid_arguments", "text 不能为空。")
    val conversations = SocialMessageStore.conversations.value
    val candidates = socialCandidates(conversations, reference)
    val target = candidates.singleOrNull()
        ?: return toolError(
            "target_not_found",
            if (candidates.isEmpty()) "找不到与「$reference」匹配的会话，请先 read_social_messages。"
            else "有 ${candidates.size} 个会话匹配「$reference」，请补全应用名或联系人。",
        )
    if (!target.canReply) return toolError("no_reply_action", "该通知没有官方回复入口，可改用 send_social_message。")
    val dp = target.replyProposal(text)
    return queueDeviceProposal(collected, "social_reply|${target.notificationKey}|$text", dp)
}

private fun execSendSocialMessage(args: JSONObject, snapshot: Snapshot, collected: CollectedProposals): String {
    if (!snapshot.allowsAgent(AgentScope.SOCIAL_WRITE)) {
        return toolError("permission_denied", "「${AgentScope.SOCIAL_WRITE.title}」已关闭。")
    }
    val app = args.str("app", "应用").take(40)
    val text = args.str("text", "文案").take(500)
    if (text.isBlank()) return toolError("invalid_arguments", "text 不能为空。")
    val dp = DeviceProposal(
        action = "social_share",
        title = if (app.isNotEmpty()) "分享文案到「$app」" else "分享文案到社交应用",
        args = linkedMapOf("app" to app, "text" to text),
    )
    return queueDeviceProposal(collected, "social_share|$app|$text", dp)
}
