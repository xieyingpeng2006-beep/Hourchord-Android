package com.hourchord.android

import java.time.LocalDate

sealed class DeviceQuery {
    data class Contacts(val term: String) : DeviceQuery()
    data class Sms(val box: SmsBox, val keyword: String) : DeviceQuery()
    data class Calls(val missedOnly: Boolean) : DeviceQuery()
    data object PhoneState : DeviceQuery()
    data object Notifications : DeviceQuery()
    data class Usage(val days: Int) : DeviceQuery()
    data class Files(val term: String) : DeviceQuery()
    data class Media(val action: DeviceMediaAction) : DeviceQuery()
    data class WebSearch(val term: String) : DeviceQuery()
    data class WebFetch(val url: String) : DeviceQuery()
    data class Social(val reference: String) : DeviceQuery()
}

internal const val DEVICE_PROPOSAL_DAY = "DEVICE"

data class DeviceProposal(
    val action: String,
    val title: String,
    val args: Map<String, String> = emptyMap(),
) {
    fun encodeForApproval(): String {
        val info = MiniJson.encodeObject(
            linkedMapOf(
                "action" to action,
                "args" to args,
            ),
        )
        return "device.v1\n$info"
    }
}

internal fun Entry.readDeviceProposal(): DeviceProposal? {
    if (day != DEVICE_PROPOSAL_DAY || !body.startsWith("device.v1\n")) return null
    val data = runCatching { MiniJson.parseObject(body.substringAfter('\n')) }.getOrNull() ?: return null
    val action = data["action"] as? String ?: return null
    val rawArgs = data["args"] as? Map<*, *>
    val args = LinkedHashMap<String, String>()
    rawArgs?.forEach { (k, v) ->
        val ks = k as? String ?: return@forEach
        val vs = v?.toString() ?: return@forEach
        args[ks] = vs
    }
    return DeviceProposal(action = action, title = title, args = args)
}

internal fun Entry.claimDeviceProposal(expected: Entry, now: Long): Entry? =
    takeIf { it == expected && kind == Kind.PROPOSAL && tag == "pending" && readDeviceProposal() != null }
        ?.copy(tag = "executing", updatedAt = now)

internal val DeviceProposal.scope: AgentScope
    get() = when (action) {
        "contact_insert" -> AgentScope.CONTACTS_WRITE
        "calendar_insert" -> AgentScope.CALENDAR_WRITE
        "alarm_set", "timer_set" -> AgentScope.ALARM_SET
        "dnd_set" -> AgentScope.DND_CONTROL
        "notifications_clear" -> AgentScope.NOTIFICATION_READ
        "social_reply", "social_share" -> AgentScope.SOCIAL_WRITE
        else -> AgentScope.WORK_WRITE
    }

internal val DeviceProposal.approvalTitle: String
    get() = when (action) {
        "contact_insert" -> "新建系统联系人"
        "calendar_insert" -> "写入系统日历"
        "alarm_set" -> "设置系统闹钟"
        "timer_set" -> "设置系统计时器"
        "dnd_set" -> if (args["on"] == "true") "开启系统勿扰模式" else "关闭系统勿扰模式"
        "notifications_clear" -> "清除系统通知"
        "social_reply" -> "回复社交消息"
        "social_share" -> "分享文案到社交应用"
        else -> "设备操作确认"
    }

internal val DeviceProposal.approvalDetail: String
    get() = when (action) {
        "contact_insert" -> listOf(args["name"].orEmpty(), args["phone"].orEmpty())
            .filter(String::isNotBlank)
            .joinToString(" · ")
        "calendar_insert" -> listOf(args["when"].orEmpty(), args["location"].orEmpty())
            .filter(String::isNotBlank)
            .joinToString(" · ")
        "alarm_set" -> listOf(args["time"].orEmpty(), args["message"].orEmpty())
            .filter(String::isNotBlank)
            .joinToString(" · ")
        "timer_set" -> listOf(args["durationLabel"].orEmpty(), args["message"].orEmpty())
            .filter(String::isNotBlank)
            .joinToString(" · ")
        "dnd_set" -> if (args["on"] == "true") "切换为「仅限重要打扰」" else "恢复接收全部系统通知"
        "notifications_clear" -> "清除手机通知栏中的所有可清除通知"
        "social_reply" -> listOf(args["app"].orEmpty(), args["conversation"].orEmpty(), "回复：${args["text"].orEmpty()}")
            .filter(String::isNotBlank).joinToString(" · ")
        "social_share" -> listOf(args["app"].orEmpty(), "文案：${args["text"].orEmpty()}")
            .filter(String::isNotBlank).joinToString(" · ") + "（复制正文并打开应用，由你本人完成发送）"
        else -> ""
    }

private val alarmColonRegex = Regex("^(\\d{1,2})[:：]([0-5]\\d)$")
private val alarmCnRegex = Regex("^(\\d{1,2})点(?:(半)|(\\d{1,2})分?)?$")

internal fun parseAgentAlarm(raw: String): Pair<Int, Int>? {
    val clean = raw.trim()
    alarmColonRegex.matchEntire(clean)?.let { m ->
        val h = m.groupValues[1].toIntOrNull() ?: return null
        val min = m.groupValues[2].toIntOrNull() ?: return null
        return if (h in 0..23 && min in 0..59) h to min else null
    }
    alarmCnRegex.matchEntire(clean)?.let { m ->
        val h = m.groupValues[1].toIntOrNull() ?: return null
        val min = when {
            m.groupValues[2] == "半" -> 30
            m.groupValues[3].isNotEmpty() -> m.groupValues[3].toIntOrNull() ?: return null
            else -> 0
        }
        return if (h in 0..23 && min in 0..59) h to min else null
    }
    return null
}

private val timerRegex = Regex("^(\\d{1,4})\\s*(秒钟?|分钟?|小时)(?:[\\s：:，,]*(.+))?$")

internal fun parseAgentTimerSeconds(raw: String): Int? {
    val clean = raw.trim()
    val match = timerRegex.matchEntire(clean) ?: return null
    val num = match.groupValues[1].toIntOrNull()?.takeIf { it > 0 } ?: return null
    val unit = match.groupValues[2]
    val seconds = when {
        unit.startsWith("秒") -> num
        unit.startsWith("分") -> num * 60
        unit.startsWith("小时") -> num * 3600
        else -> return null
    }
    return seconds.takeIf { it in 1..86_400 }
}

private val contactSearchCmd = Regex("^(?:请)?(?:帮我)?(?:查找|搜索|查询|找一下|看看)?联系人[：:，,\\s]*(.+)$")
private val contactPhoneCmd = Regex("^(.{1,24}?)的?(?:电话|手机号|号码)[？?。 ]*$")
private val contactInsertCmd = Regex("^(?:请)?(?:帮我)?(?:新建|添加|保存)联系人[：:，,\\s]+(.+)$")
private val smsSearchCmd = Regex("^(?:请)?(?:帮我)?(?:查找|搜索|查询)?短信[：:，,\\s]+(.+)$")
private val smsRecentCmd = Regex("^(?:请)?(?:帮我)?(?:查看|查询|看看)?(最近|收件箱|已发送)?(?:的)?短信[？?。 ]*$")
private val callLogCmd = Regex("^(?:请)?(?:帮我)?(?:查看|查询|看看)?(?:最近(?:的)?)?(通话记录|通话|未接来电|未接电话|未接)[？?。 ]*$")
private val phoneStateCmd = Regex("^(?:请)?(?:帮我)?(?:查看|查询|看看)?(?:设备)?(SIM(?:卡)?状态|运营商|设备状态|电话状态|手机卡状态|网络状态)[？?。 ]*$", RegexOption.IGNORE_CASE)
private val alarmSetCmd = Regex("^(?:请)?(?:帮我)?(?:设置闹钟|设个?闹钟|定个?闹钟|闹钟)[：:，,\\s]+(.+)$")
private val timerSetCmd = Regex("^(?:请)?(?:帮我)?(?:设置|启动|定个?)?(?:倒计时|计时器?)[：:，,\\s]*(.+)$")
private val dndCmd = Regex("^(?:请)?(?:帮我)?(开启|打开|关闭|关掉)(?:系统)?勿扰(?:模式)?[？?。 ]*$")
private val calendarSyncCmd = Regex("^(?:请)?(?:帮我)?(?:同步|写入)(?:到|至)?系统日历[：:，,\\s]*(.+)$")
private val notifReadCmd = Regex("^(?:请)?(?:帮我)?(?:查看|查询|看看)?(?:最近(?:的)?)?(?:系统)?通知[？?。 ]*$")
private val notifClearCmd = Regex("^(?:请)?(?:帮我)?(?:清除|清空)(?:全部|所有)?(?:系统)?通知[？?。 ]*$")
private val usageReadCmd = Regex("^(?:请)?(?:帮我)?(?:查看|查询|看看)?(?:今天|今日|近7天|近七天)?(?:的)?(?:屏幕使用时间|屏幕时长|应用使用时间|今天用了多久手机|用了多久手机)[？?。 ]*$")
private val filesSearchCmd = Regex("^(?:请)?(?:帮我)?(?:查找|搜索|找一下)文件[：:，,\\s]*(.+)$")
private val systemMediaCmd = Regex("^(?:请)?(?:帮我)?系统媒体[：:，,\\s]*(暂停|播放|继续|下一首|上一首)[？?。 ]*$")

private fun buildAlarmDeviceProposal(hour: Int, minute: Int, label: String): DeviceProposal {
    val timeText = String.format(java.util.Locale.ROOT, "%02d:%02d", hour, minute)
    return DeviceProposal(
        action = "alarm_set",
        title = "闹钟 $timeText" + if (label.isNotEmpty()) " · $label" else "",
        args = linkedMapOf(
            "hour" to hour.toString(),
            "minute" to minute.toString(),
            "time" to timeText,
            "message" to label,
        ),
    )
}

private fun buildTimerDeviceProposal(seconds: Int, label: String): DeviceProposal {
    val durLabel = formatCallDuration(seconds.toLong())
    return DeviceProposal(
        action = "timer_set",
        title = "倒计时 $durLabel" + if (label.isNotEmpty()) " · $label" else "",
        args = linkedMapOf(
            "seconds" to seconds.toString(),
            "durationLabel" to durLabel,
            "message" to label,
        ),
    )
}

private fun tryNaturalAlarmProposal(segment: String): DeviceProposal? {
    if (!segment.contains("闹钟")) return null
    val parsed = parseNaturalAlarm(segment) ?: return null
    val label = segment
        .replace(Regex("(?:请|帮我|给我)?(?:在)?(?:设置|设个|设一个|定个|定一个)?闹钟[：:，,\\s]*"), "")
        .replace(Regex("(?:明早|今早|明天|今天|早上|上午|下午|晚上|今晚|明晚)?(?:\\d{1,2}[:：][0-5]\\d|(?:\\d{1,2}|[零〇一二两三四五六七八九十]{1,3})[点时](?:半|一刻|三刻|(?:\\d{1,2}|[零〇一二两三四五六七八九十]{1,3})分?)?)"), "")
        .replace(Regex("^(?:叫我|提醒我|起来|去)"), "")
        .trim('：', ':', '，', ',', '。', ' ')
        .take(40)
    return buildAlarmDeviceProposal(parsed.first, parsed.second, label)
}

private fun tryNaturalTimerProposal(segment: String): DeviceProposal? {
    if (!segment.contains("计时") && !segment.contains("倒计时")) return null
    val timePart = segment
        .replace(Regex("^(?:请|帮我|给我)?(?:再)?(?:设置|启动|开个|定个|定一个|设个|设一个)?(?:倒计时|计时器?)?[：:，,\\s]*"), "")
        .replace(Regex("(?:的)?(?:倒计时|计时器?)$"), "")
        .trim()
    val parsed = parseNaturalTimerSeconds(timePart)
        ?: parseAgentTimerSeconds(timePart)?.let { sec ->
            val lbl = timerRegex.matchEntire(timePart)?.groupValues?.get(3)?.trim().orEmpty()
            sec to lbl
        } ?: return null
    return buildTimerDeviceProposal(parsed.first, parsed.second.trimStart('的', ' ').take(40))
}

internal fun deviceAgentToolReply(text: String, snapshot: Snapshot, today: LocalDate): LocalReply? {
    val clean = text.trim()

    if (clean.contains("闹钟") && (clean.contains("计时") || clean.contains("倒计时"))) {
        val segments = clean.split(Regex("[，,；;。]+|\\s*(?:并且|然后|再)\\s*"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        val collected = mutableListOf<DeviceProposal>()
        for (seg in segments) {
            tryNaturalAlarmProposal(seg)?.let { collected += it }
            tryNaturalTimerProposal(seg)?.let { collected += it }
        }
        if (collected.isNotEmpty()) {
            val scope = AgentScope.ALARM_SET
            if (!snapshot.allowsAgent(scope)) return scope.deniedReply()
            val textSummary = if (collected.size > 1) {
                "已准备好 ${collected.size} 项系统时钟操作，确认后依次调起系统时钟。"
            } else {
                "已准备好时钟请求，确认后将调起系统时钟。"
            }
            return LocalReply(
                text = textSummary,
                scope = scope,
                deviceProposal = collected.first(),
                deviceProposals = collected,
            )
        }
    }

    contactInsertCmd.matchEntire(clean)?.groupValues?.get(1)?.trim()?.let { rest ->
        val scope = AgentScope.CONTACTS_WRITE
        if (!snapshot.allowsAgent(scope)) return scope.deniedReply()
        val parts = rest.split(Regex("[\\s，,]+")).filter { it.isNotBlank() }
        val name = parts.firstOrNull().orEmpty()
        val phone = parts.drop(1).firstOrNull().orEmpty()
        if (name.isBlank()) {
            return LocalReply("请提供联系人姓名，例如「新建联系人：张三 13800138000」。", scope = scope)
        }
        return LocalReply(
            text = "请确认保存系统联系人「$name」。",
            scope = scope,
            deviceProposal = DeviceProposal(
                action = "contact_insert",
                title = name,
                args = linkedMapOf("name" to name, "phone" to phone),
            ),
        )
    }

    contactSearchCmd.matchEntire(clean)?.groupValues?.get(1)?.trim()?.let { term ->
        val scope = AgentScope.CONTACTS_READ
        if (!snapshot.allowsAgent(scope)) return scope.deniedReply()
        return LocalReply("", scope = scope, deviceQuery = DeviceQuery.Contacts(term))
    }

    contactPhoneCmd.matchEntire(clean)?.groupValues?.get(1)?.trim()?.let { term ->
        if (term !in setOf("我", "我的", "你", "你的")) {
            val scope = AgentScope.CONTACTS_READ
            if (!snapshot.allowsAgent(scope)) return scope.deniedReply()
            return LocalReply("", scope = scope, deviceQuery = DeviceQuery.Contacts(term))
        }
    }

    smsSearchCmd.matchEntire(clean)?.groupValues?.get(1)?.trim()?.let { keyword ->
        val scope = AgentScope.SMS_READ
        if (!snapshot.allowsAgent(scope)) return scope.deniedReply()
        return LocalReply("", scope = scope, deviceQuery = DeviceQuery.Sms(SmsBox.ALL, keyword))
    }

    smsRecentCmd.matchEntire(clean)?.let { m ->
        val scope = AgentScope.SMS_READ
        if (!snapshot.allowsAgent(scope)) return scope.deniedReply()
        val box = when (m.groupValues[1]) {
            "收件箱" -> SmsBox.INBOX
            "已发送" -> SmsBox.SENT
            else -> SmsBox.ALL
        }
        return LocalReply("", scope = scope, deviceQuery = DeviceQuery.Sms(box, ""))
    }

    callLogCmd.matchEntire(clean)?.let { m ->
        val scope = AgentScope.CALL_LOG_READ
        if (!snapshot.allowsAgent(scope)) return scope.deniedReply()
        val missedOnly = m.groupValues[1].contains("未接")
        return LocalReply("", scope = scope, deviceQuery = DeviceQuery.Calls(missedOnly))
    }

    if (phoneStateCmd.matches(clean)) {
        val scope = AgentScope.PHONE_STATE_READ
        if (!snapshot.allowsAgent(scope)) return scope.deniedReply()
        return LocalReply("", scope = scope, deviceQuery = DeviceQuery.PhoneState)
    }

    alarmSetCmd.matchEntire(clean)?.groupValues?.get(1)?.trim()?.let { rest ->
        val scope = AgentScope.ALARM_SET
        if (!snapshot.allowsAgent(scope)) return scope.deniedReply()
        val tokens = rest.split(Regex("\\s+"), limit = 2)
        val parsedExact = parseAgentAlarm(tokens.firstOrNull().orEmpty())
        if (parsedExact != null) {
            val label = tokens.getOrNull(1)?.trim().orEmpty()
            return LocalReply(
                text = "已准备好闹钟请求，确认后将调起系统时钟。",
                scope = scope,
                deviceProposal = buildAlarmDeviceProposal(parsedExact.first, parsedExact.second, label),
            )
        }
        tryNaturalAlarmProposal(clean)?.let { dp ->
            return LocalReply("已准备好闹钟请求，确认后将调起系统时钟。", scope = scope, deviceProposal = dp)
        }
        return LocalReply("请提供有效的时间，例如「设置闹钟：07:30 起床」。", scope = scope)
    }

    if (clean.contains("闹钟")) {
        tryNaturalAlarmProposal(clean)?.let { dp ->
            val scope = AgentScope.ALARM_SET
            if (!snapshot.allowsAgent(scope)) return scope.deniedReply()
            return LocalReply("已准备好闹钟请求，确认后将调起系统时钟。", scope = scope, deviceProposal = dp)
        }
    }

    timerSetCmd.matchEntire(clean)?.groupValues?.get(1)?.trim()?.let { rest ->
        val scope = AgentScope.ALARM_SET
        if (!snapshot.allowsAgent(scope)) return scope.deniedReply()
        val seconds = parseAgentTimerSeconds(rest)
        if (seconds != null) {
            val label = timerRegex.matchEntire(rest)?.groupValues?.get(3)?.trim().orEmpty()
            return LocalReply(
                text = "已准备好倒计时请求，确认后将调起系统时钟。",
                scope = scope,
                deviceProposal = buildTimerDeviceProposal(seconds, label),
            )
        }
        val natural = parseNaturalTimerSeconds(rest)
        if (natural != null) {
            return LocalReply(
                text = "已准备好倒计时请求，确认后将调起系统时钟。",
                scope = scope,
                deviceProposal = buildTimerDeviceProposal(natural.first, natural.second.trimStart('的', ' ').take(40)),
            )
        }
        return LocalReply("请提供有效的计时时长，例如「倒计时 10 分钟」。", scope = scope)
    }

    if (clean.contains("计时") || clean.contains("倒计时")) {
        tryNaturalTimerProposal(clean)?.let { dp ->
            val scope = AgentScope.ALARM_SET
            if (!snapshot.allowsAgent(scope)) return scope.deniedReply()
            return LocalReply("已准备好倒计时请求，确认后将调起系统时钟。", scope = scope, deviceProposal = dp)
        }
    }

    dndCmd.matchEntire(clean)?.let { m ->
        val scope = AgentScope.DND_CONTROL
        if (!snapshot.allowsAgent(scope)) return scope.deniedReply()
        val on = m.groupValues[1] in setOf("开启", "打开")
        return LocalReply(
            text = if (on) "请确认是否开启系统勿扰模式。" else "请确认是否关闭系统勿扰模式。",
            scope = scope,
            deviceProposal = DeviceProposal(
                action = "dnd_set",
                title = if (on) "开启勿扰模式" else "关闭勿扰模式",
                args = linkedMapOf("on" to on.toString()),
            ),
        )
    }

    calendarSyncCmd.matchEntire(clean)?.groupValues?.get(1)?.trim()?.let { query ->
        val scope = AgentScope.CALENDAR_WRITE
        if (!snapshot.allowsAgent(scope)) return scope.deniedReply()
        val pool = snapshot[Kind.TODO] + snapshot[Kind.EVENT]
        val exact = pool.filter { it.title.equals(query, ignoreCase = true) }
        val candidates = exact.ifEmpty { pool.filter { it.title.contains(query, ignoreCase = true) } }
        val target = candidates.singleOrNull() ?: return LocalReply(
            text = if (candidates.isEmpty()) "在本机日程与待办中没有找到「$query」。"
            else "匹配到多条记录，请使用更完整的标题：${candidates.take(4).joinToString("、") { it.title }}",
            scope = scope,
        )
        val spec = target.toSystemCalendarEventSpec()
            ?: return LocalReply("「${target.title}」缺少有效时间信息，无法同步到系统日历。", scope = scope)
        return LocalReply(
            text = "请确认将「${target.title}」写入系统默认可写日历。",
            scope = scope,
            deviceProposal = DeviceProposal(
                action = "calendar_insert",
                title = spec.title,
                args = linkedMapOf(
                    "entryId" to target.id,
                    "title" to spec.title,
                    "description" to spec.description,
                    "location" to spec.location,
                    "startMillis" to spec.startMillis.toString(),
                    "endMillis" to spec.endMillis.toString(),
                    "allDay" to spec.allDay.toString(),
                    "reminderMinutes" to (spec.reminderMinutes?.toString() ?: ""),
                    "when" to spec.whenLabel,
                ),
            ),
        )
    }

    if (notifClearCmd.matches(clean)) {
        val scope = AgentScope.NOTIFICATION_READ
        if (!snapshot.allowsAgent(scope)) return scope.deniedReply()
        return LocalReply(
            text = "请确认是否清除当前所有可清除的系统通知。",
            scope = scope,
            deviceProposal = DeviceProposal(
                action = "notifications_clear",
                title = "清除可清除通知",
            ),
        )
    }

    if (notifReadCmd.matches(clean)) {
        val scope = AgentScope.NOTIFICATION_READ
        if (!snapshot.allowsAgent(scope)) return scope.deniedReply()
        return LocalReply("", scope = scope, deviceQuery = DeviceQuery.Notifications)
    }

    if (usageReadCmd.matches(clean)) {
        val scope = AgentScope.USAGE_READ
        if (!snapshot.allowsAgent(scope)) return scope.deniedReply()
        val days = if (clean.contains("7") || clean.contains("七")) 7 else 1
        return LocalReply("", scope = scope, deviceQuery = DeviceQuery.Usage(days))
    }

    filesSearchCmd.matchEntire(clean)?.groupValues?.get(1)?.trim()?.let { term ->
        val scope = AgentScope.FILES_READ
        if (!snapshot.allowsAgent(scope)) return scope.deniedReply()
        return LocalReply("", scope = scope, deviceQuery = DeviceQuery.Files(term))
    }

    systemMediaCmd.matchEntire(clean)?.groupValues?.get(1)?.let { verb ->
        val scope = AgentScope.NOTIFICATION_READ
        if (!snapshot.allowsAgent(scope)) return scope.deniedReply()
        val action = when (verb) {
            "暂停" -> DeviceMediaAction.PAUSE
            "播放", "继续" -> DeviceMediaAction.PLAY
            "下一首" -> DeviceMediaAction.NEXT
            "上一首" -> DeviceMediaAction.PREVIOUS
            else -> return null
        }
        return LocalReply("", scope = scope, deviceQuery = DeviceQuery.Media(action))
    }

    return null
}

internal fun remoteDeviceTopics(text: String): Set<AgentScope> {
    val t = text.substringBefore("【文件：").trim()
    if (t.isEmpty()) return emptySet()
    return buildSet {
        if (listOf("我在哪", "我的位置", "当前位置", "当前定位", "我附近", "我所在", "离我多远", "附近的", "当地天气")
                .any { it in t }) add(AgentScope.LOCATION_READ)
        if (t.contains("联系人") || t.contains("电话号码") || t.contains("手机号")) add(AgentScope.CONTACTS_READ)
        if (t.contains("短信")) add(AgentScope.SMS_READ)
        if (t.contains("通话") || t.contains("来电") || t.contains("未接")) add(AgentScope.CALL_LOG_READ)
        if (t.contains("运营商") || t.contains("SIM", ignoreCase = true) || t.contains("信号") || t.contains("流量")) {
            add(AgentScope.PHONE_STATE_READ)
        }
        if (t.contains("通知")) add(AgentScope.NOTIFICATION_READ)
        if (t.contains("微信") || t.contains("QQ") || t.contains("社交") || t.contains("会话") || t.contains("抖音") || t.contains("飞书") || t.contains("钉钉")) {
            add(AgentScope.SOCIAL_READ)
        }
        if (t.contains("屏幕时间") || t.contains("使用时长") || t.contains("用了多久") || t.contains("屏幕使用")) {
            add(AgentScope.USAGE_READ)
        }
    }
}
