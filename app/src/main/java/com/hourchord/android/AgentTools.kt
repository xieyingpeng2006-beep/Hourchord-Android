package com.hourchord.android

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.format.DateTimeFormatter

internal const val AGENT_PERMISSIONS_ROUTE = "agent-permissions"

enum class AgentScopeGroup(val title: String) {
    WORK("工作与记忆"),
    DEVICE("设备能力"),
    NETWORK("联网与社交"),
}

enum class AgentScope(
    val key: String,
    val title: String,
    val detail: String,
    val defaultEnabled: Boolean = true,
    val supportsRemoteShare: Boolean = false,
    val group: AgentScopeGroup = AgentScopeGroup.WORK,
) {
    WORK_READ(
        key = "workRead",
        title = "查看日程、待办与任务",
        detail = "允许助手读取本机记录、定时任务摘要与已引用简报。",
        defaultEnabled = true,
        supportsRemoteShare = true,
        group = AgentScopeGroup.WORK,
    ),
    WORK_WRITE("workWrite", "新增和更新工作记录", "允许助手提出日程、待办、任务和定时任务操作，每次写入都需要确认。", group = AgentScopeGroup.WORK),
    MEMORY_WRITE("memoryWrite", "提出私人记忆", "允许生成记忆建议。确认后保存到本机。", group = AgentScopeGroup.WORK),
    FINANCE_READ("financeRead", "查看本月收支", "仅在对话中按需读取本机收支汇总。", false, group = AgentScopeGroup.WORK),
    MUSIC_CONTROL("musicControl", "音乐播放控制", "允许在对话中按指令点播本地歌曲、查看当前曲目和控制时弦播放器。", false, group = AgentScopeGroup.WORK),
    LOCATION_READ(
        key = "locationRead",
        title = "查看设备位置",
        detail = "允许助手按需读取当前或上次已知位置（需同时在应用权限授予系统权限）。",
        defaultEnabled = false,
        supportsRemoteShare = true,
        group = AgentScopeGroup.DEVICE,
    ),
    CONTACTS_READ(
        key = "contactsRead",
        title = "读取联系人",
        detail = "允许助手按姓名或号码查找本机通讯录（需同时在应用权限授予系统权限）。",
        defaultEnabled = false,
        supportsRemoteShare = true,
        group = AgentScopeGroup.DEVICE,
    ),
    CONTACTS_WRITE(
        key = "contactsWrite",
        title = "新建联系人",
        detail = "允许助手起草保存系统联系人的操作，每次写入都需确认（需同时在应用权限授予系统权限）。",
        defaultEnabled = false,
        supportsRemoteShare = false,
        group = AgentScopeGroup.DEVICE,
    ),
    SMS_READ(
        key = "smsRead",
        title = "只读短信",
        detail = "允许助手查阅最近或搜索短信（默认脱敏验证码，绝不发短信；需同时在应用权限授予系统权限）。",
        defaultEnabled = false,
        supportsRemoteShare = true,
        group = AgentScopeGroup.DEVICE,
    ),
    CALL_LOG_READ(
        key = "callLogRead",
        title = "读取通话记录",
        detail = "允许助手查阅近期通话与未接来电（需同时在应用权限授予系统权限）。",
        defaultEnabled = false,
        supportsRemoteShare = true,
        group = AgentScopeGroup.DEVICE,
    ),
    PHONE_STATE_READ(
        key = "phoneStateRead",
        title = "设备与 SIM 状态",
        detail = "允许助手查看运营商、SIM 与蜂窝网络状态（不读 IMEI/本机号；需同时在应用权限授予系统权限）。",
        defaultEnabled = false,
        supportsRemoteShare = true,
        group = AgentScopeGroup.DEVICE,
    ),
    CALENDAR_WRITE(
        key = "calendarWrite",
        title = "写入系统日历",
        detail = "允许助手起草将本机待办/日程写入系统日历，确认后执行（需同时在应用权限授予系统权限）。",
        defaultEnabled = false,
        supportsRemoteShare = false,
        group = AgentScopeGroup.DEVICE,
    ),
    ALARM_SET(
        key = "alarmSet",
        title = "设置闹钟与计时器",
        detail = "允许助手起草调起系统时钟设置闹钟或倒计时，每次都需确认（需同时在应用权限启用该能力）。",
        defaultEnabled = false,
        supportsRemoteShare = false,
        group = AgentScopeGroup.DEVICE,
    ),
    DND_CONTROL(
        key = "dndControl",
        title = "系统勿扰模式控制",
        detail = "允许助手起草开启或关闭系统勿扰模式，每次切换都需确认（需同时在应用权限授予系统权限）。",
        defaultEnabled = false,
        supportsRemoteShare = false,
        group = AgentScopeGroup.DEVICE,
    ),
    NOTIFICATION_READ(
        key = "notificationRead",
        title = "读取通知与媒体会话",
        detail = "允许助手查看内存中捕获的系统通知、清除可清除通知或控制媒体会话（需同时在应用权限授予系统权限）。",
        defaultEnabled = false,
        supportsRemoteShare = true,
        group = AgentScopeGroup.DEVICE,
    ),
    USAGE_READ(
        key = "usageRead",
        title = "读取屏幕使用统计",
        detail = "允许助手查看今日或近 7 天应用使用时长（需同时在应用权限授予系统权限）。",
        defaultEnabled = false,
        supportsRemoteShare = true,
        group = AgentScopeGroup.DEVICE,
    ),
    FILES_READ(
        key = "filesRead",
        title = "只读查找文件",
        detail = "允许助手在共享存储按关键词只读检索文件名，文件内容不外发（需同时在应用权限授予系统权限）。",
        defaultEnabled = false,
        supportsRemoteShare = false,
        group = AgentScopeGroup.DEVICE,
    ),
    WEB_SEARCH(
        key = "webSearch",
        title = "联网搜索与网页读取",
        detail = "允许助手按需联网搜索公开网页并读取正文（严格 HTTPS、拒绝内网与元数据地址、响应体上限；遇验证码或反爬拦截如实告知，绝不绕过）。",
        defaultEnabled = false,
        supportsRemoteShare = true,
        group = AgentScopeGroup.NETWORK,
    ),
    SOCIAL_READ(
        key = "socialRead",
        title = "读取社交会话消息",
        detail = "允许助手聚合查看微信/QQ 等应用通知中的会话消息（默认脱敏验证码，仅内存缓存；需同时在应用权限开启通知监听）。",
        defaultEnabled = false,
        supportsRemoteShare = true,
        group = AgentScopeGroup.NETWORK,
    ),
    SOCIAL_WRITE(
        key = "socialWrite",
        title = "回复与分享社交消息",
        detail = "允许助手起草确认卡片：经官方 RemoteInput 回复通知，或复制正文调起定向分享；每次均需确认，绝不自动代发。",
        defaultEnabled = false,
        supportsRemoteShare = false,
        group = AgentScopeGroup.NETWORK,
    );

    val option get() = "agent.capability.$key"
    val remoteOption get() = "agent.remote.$key"

    fun allows(value: String): Boolean = when (value) {
        "on" -> true
        "off" -> false
        else -> defaultEnabled
    }
}

internal fun Snapshot.allowsAgent(scope: AgentScope): Boolean = scope.allows(option(scope.option))

internal fun Snapshot.allowsAgentRemote(scope: AgentScope): Boolean =
    scope.supportsRemoteShare && allowsAgent(scope) && option(scope.remoteOption) == "on"

internal fun android.database.sqlite.SQLiteDatabase.clearAllAgentRemoteDeviceShares() {
    AgentScope.entries.filter { it.supportsRemoteShare }.forEach { scope ->
        val values = android.content.ContentValues().apply {
            put("key", scope.remoteOption)
            put("value", "off")
        }
        insertWithOnConflict("options", null, values, android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE)
    }
}

internal fun AgentScope.deniedReply() = LocalReply("「$title」已关闭。可在「我的 → 助手权限」开启。", scope = this)

@Composable
internal fun AgentPermissionsScreen(snapshot: Snapshot, model: WorkbenchModel, nav: NavController) {
    var pendingScope by remember { mutableStateOf<AgentScope?>(null) }
    var pendingRemoteToggle by remember { mutableStateOf<Pair<AgentScope, Boolean>?>(null) }
    val activeModelLabel = remember(snapshot.options) {
        snapshot.activeModelProfile()?.name?.ifBlank { null } ?: "未启用远程模型（本机模式）"
    }
    Page("助手权限", back = { nav.popBackStack() }) {
        AgentScopeGroup.entries.forEach { group ->
            SectionTitle(group.title)
            GroupedPanel {
                AgentScope.entries.filter { it.group == group }.forEachIndexed { index, scope ->
                    if (index > 0) HcInsetDivider()
                    val localEnabled = snapshot.allowsAgent(scope)
                    SettingsSwitch(scope.title, scope.detail, localEnabled) { allowed ->
                        if (allowed && !scope.defaultEnabled) {
                            pendingScope = scope
                        } else {
                            model.setting(scope.option, if (allowed) "on" else "off")
                            if (!allowed && scope.supportsRemoteShare) {
                                model.setting(scope.remoteOption, "off")
                            }
                        }
                    }
                    if (scope.supportsRemoteShare && localEnabled) {
                        val remoteEnabled = snapshot.allowsAgentRemote(scope)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 14.dp, top = 4.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = "允许向远程 API 发送摘要",
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = hcColors.label,
                                )
                                Muted(
                                    if (remoteEnabled) "已单独授权共享给「$activeModelLabel」（切换模型自动撤销）"
                                    else "默认关闭，仅限本机离线查看；开启后可随远程对话发送摘要",
                                    small = true,
                                )
                            }
                            HcSwitch(
                                checked = remoteEnabled,
                                onCheckedChange = { next -> pendingRemoteToggle = scope to next },
                            )
                        }
                    }
                }
            }
        }
        GroupedPanel {
            MenuRow(AppIcons.VerifiedUser, "应用权限管理", "查看并管理 Android 系统权限与分组授权") {
                nav.navigate(APP_PERMISSIONS_ROUTE)
            }
            HcInsetDivider(startIndent = 34.dp)
            MenuRow(AppIcons.AutoAwesome, "助手能力与示例", "按三层状态查看可用范围，点例句直接填入对话框") {
                nav.navigate(AGENT_CAPABILITIES_ROUTE)
            }
            HcInsetDivider(startIndent = 34.dp)
            MenuRow(AppIcons.Lock, "API 记忆共享与本机备份", "管理另行授权的私人记忆") { nav.navigate("privacy") }
        }
    }
    pendingScope?.let { scope ->
        PermissionModalDialog(
            spec = AppPermissionModals.agentSensitiveCapability(scope),
            onConfirm = {
                pendingScope = null
                model.setting(scope.option, "on")
                model.notify("已开启「${scope.title}」")
            },
            onDismiss = { pendingScope = null },
        )
    }
    pendingRemoteToggle?.let { (scope, enable) ->
        PermissionModalDialog(
            spec = AppPermissionModals.agentRemoteDeviceShare(
                scopeTitle = scope.title,
                detail = scope.detail,
                modelLabel = activeModelLabel,
                enable = enable,
            ),
            onConfirm = {
                pendingRemoteToggle = null
                model.setting(scope.remoteOption, if (enable) "on" else "off")
                model.notify(if (enable) "已授权「${scope.title}」向当前模型共享摘要" else "已关闭「${scope.title}」远程共享")
            },
            onDismiss = { pendingRemoteToggle = null },
        )
    }
}

enum class AgentPlaybackCommand { STATUS, PLAY_LOCAL, PAUSE, RESUME, PREVIOUS, NEXT }
data class AgentPlaybackRequest(val command: AgentPlaybackCommand, val value: String = "")

private val explicitRead = Regex("^(?:请)?(?:帮我)?(?:查看|查询|看看|列出)?(今天|明天|后天|今日|未完成|已逾期)?(?:的)?(日程|安排|待办|任务|还有哪些待办|有什么安排|有什么日程|有什么待办|有哪些待办|有哪些任务)[？?。 ]*$")
private val freeSlotAsk = Regex(".*(?:今天|明天|后天|这周|本周|下周|周[一二三四五六日天]|星期[一二三四五六日天]).*(?:有空|空闲|空档|能约|什么时候空).*")
private val freeSlotDaySpec = Regex("(这周|本周|下周|今天|今日|明天|后天|(?:这|本|下)?(?:周|星期)[一二三四五六日天])")
private val freeSlotDurSpec = Regex("(\\d{1,3}|[一二两三四五六七八九十]+)\\s*(分钟|分|小时|个小时)")
private val datedTitle = Regex("^(今天|明天|后天|\\d{4}-\\d{2}-\\d{2})(?:[ T]+(\\d{1,2}:\\d{2}))?[\\s：:，,]+(.+)$")
private val scheduleDraft = Regex("^(?:请)?(?:帮我)?(?:添加|新建|创建)(?:日程|日历事项)[：:，,\\s]*(.*)$")
private val todoUpdate = Regex("^(?:请)?(?:帮我)?(?:把)?(完成|重新打开|恢复)(?:待办)[：:，,\\s]*(.+)$")
private val todoDeletePrefix = Regex("^(?:请)?(?:帮我)?(?:删除|删掉)待办[：:，,\\s]+(.+)$")
private val todoDeleteObj = Regex("^(?:请)?(?:帮我)?把待办[「\"“]?(.+?)[」\"”]?删[掉除][？?。 ]*$")
private val playLocal = Regex("^(?:请)?(?:帮我)?播放本地(?:歌曲|音乐)[：:，,\\s]+(.+)$")
private val boundaryExclude = Regex("(?:提示词|prompt|文案|脚本|解释|什么是|区别|草稿|怎么写|思路|格式|整理)", RegexOption.IGNORE_CASE)
private val boundaryMediaGen = Regex("(?:生成|制作|做|画|合成).*(?:插画|透明背景|GIF|短视频|视频|图片|头像)|画一[张幅个].*(?:图|插画|头像)|视频剪辑|剪辑视频", RegexOption.IGNORE_CASE)
private val boundaryPhoneCall = Regex("(?:打电话|拨打电话|拨号)(?:问|订|预订|投诉|联系|催|查)|(?:帮我|替我|请)(?:打|拨)(?:个|一通)?电话")
private val boundaryPayment = Regex("(?:帮我|替我|请)(?:把[^，,。]{1,12})?(?:付款|支付|下单付款|买单|结账|转账|转钱|输入密码|填验证码|代填验证码)|帮我把购物车(?:买|付|结)了")
private val boundarySms = Regex("(?:帮我|替我|请)?(?:发|发送)(?:一[条个])?短信给|(?:帮我|替我|请)?群发(?:消息|微信|短信)")

internal data class AgentDatedTitle(val title: String, val day: String = "", val time: String = "")

internal fun parseAgentDatedTitle(raw: String, today: LocalDate): AgentDatedTitle? {
    val match = datedTitle.matchEntire(raw) ?: return AgentDatedTitle(raw)
    val (date, clock, title) = match.destructured
    val day = when (date) {
        "今天" -> today
        "明天" -> today.plusDays(1)
        "后天" -> today.plusDays(2)
        else -> runCatching { LocalDate.parse(date) }.getOrNull() ?: return null
    }
    val time = if (clock.isEmpty()) "" else normalizeClockString(clock) ?: return null
    return AgentDatedTitle(title.trim(), day.toString(), time)
}

internal fun agentToolReply(text: String, snapshot: Snapshot, today: LocalDate): LocalReply? {
    if (text in setOf("现在几点", "现在几点？", "今天几号", "今天几号？", "当前时间")) {
        return LocalReply("今天是 $today，现在是 " + LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm")) + "。")
    }
    val locationAsk = text.trimEnd('？', '?', '。', ' ')
    automationAgentToolReply(text, snapshot, today)?.let { return it }
    if (locationAsk in setOf("我现在在哪", "我在哪", "当前位置", "查看位置", "我的位置", "我在哪个城市", "定位信息")) {
        val scope = AgentScope.LOCATION_READ
        if (!snapshot.allowsAgent(scope)) return scope.deniedReply()
        return LocalReply("", scope = scope, queryLocation = true)
    }
    explicitRead.matchEntire(text)?.let { match ->
        val scope = AgentScope.WORK_READ
        if (!snapshot.allowsAgent(scope)) return scope.deniedReply()
        val (dateLabel, request) = match.destructured
        val date = when (dateLabel) {
            "明天" -> today.plusDays(1)
            "后天" -> today.plusDays(2)
            "今天", "今日" -> today
            else -> null
        }
        val rows = when {
            request.contains("待办") -> filterUnifiedScheduleList(
                snapshot.allUnifiedScheduleItems(),
                if (dateLabel == "已逾期") TodoFilter.OVERDUE else TodoFilter.OPEN,
                TodoSort.DUE, "", today,
            ).filter { item ->
                date == null || item.unifiedDay() == date
            }.map { entry ->
                if (entry.kind == Kind.TODO) {
                    listOf(entry.title, entry.todoSummary(today)).filter(String::isNotEmpty).joinToString(" · ")
                } else {
                    listOf(entry.title, entry.formatEventTimeSummary()).filter(String::isNotEmpty).joinToString(" · ")
                }
            }
            request.contains("任务") -> snapshot[Kind.TASK].filter {
                TaskStatus.read(it.tag) in setOf(TaskStatus.OPEN, TaskStatus.RUNNING, TaskStatus.PAUSED) &&
                    (date == null || it.day == date.toString())
            }.map { it.title + " · " + TaskStatus.read(it.tag).label }
            else -> snapshot.unifiedItemsForDay(date ?: today).map { entry ->
                if (entry.kind == Kind.TODO) {
                    listOf(entry.title, entry.todoSummary(today)).filter(String::isNotEmpty).joinToString(" · ")
                } else {
                    listOf(entry.title, entry.formatEventTimeSummary()).filter(String::isNotEmpty).joinToString(" · ")
                }
            }
        }
        return LocalReply(
            if (rows.isEmpty()) "没有符合条件的本机记录。"
            else rows.take(7).joinToString("\n") + if (rows.size > 7) "\n共 " + rows.size + " 项。" else "",
            scope = scope,
        )
    }
    if (freeSlotAsk.matches(text)) {
        val scope = AgentScope.WORK_READ
        if (!snapshot.allowsAgent(scope)) return scope.deniedReply()
        val period = when {
            text.contains("上午") || text.contains("早上") -> DayPeriod.MORNING
            text.contains("下午") || text.contains("午后") -> DayPeriod.AFTERNOON
            text.contains("晚上") || text.contains("今晚") -> DayPeriod.EVENING
            else -> DayPeriod.ALL
        }
        val duration = when {
            text.contains("半小时") || text.contains("半个小时") -> 30
            else -> freeSlotDurSpec.find(text)?.let { m ->
                val n = parseChineseInt(m.groupValues[1]) ?: 60
                if (m.groupValues[2].contains("小时")) n * 60 else n
            } ?: 60
        }
        val dayToken = freeSlotDaySpec.find(text)?.value.orEmpty()
        val thisMonday = today.with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY))
        val (startDay, endDay) = when {
            dayToken == "明天" -> today.plusDays(1) to today.plusDays(1)
            dayToken == "后天" -> today.plusDays(2) to today.plusDays(2)
            dayToken == "今天" || dayToken == "今日" -> today to today
            dayToken == "这周" || dayToken == "本周" -> today to thisMonday.plusDays(6)
            dayToken == "下周" -> thisMonday.plusWeeks(1) to thisMonday.plusWeeks(1).plusDays(6)
            else -> {
                val parsed = parseNaturalSchedule(dayToken, today)?.date?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
                (parsed ?: today) to (parsed ?: today)
            }
        }
        val slots = computeFreeSlots(snapshot, startDay, endDay, duration, period)
        return LocalReply(formatFreeSlotsReply(slots, duration, period), scope = scope)
    }
    scheduleDraft.matchEntire(text)?.groupValues?.get(1)?.trim()?.let { raw ->
        val scope = AgentScope.WORK_WRITE
        if (!snapshot.allowsAgent(scope)) return scope.deniedReply()
        if (isContextualReferenceTitle(raw)) return null
        val dated = parseAgentDatedTitle(raw, today)
        if (dated != null && dated.day.isNotEmpty() && dated.title.isNotBlank()) {
            return LocalReply(
                "我准备好了安排草稿。确认后会保存到本机日程与待办。",
                Proposal(Kind.TODO, dated.title.take(120), date = dated.day, clock = dated.time),
                scope = scope,
            )
        }
        val natural = parseNaturalSchedule(raw, today)
        if (natural != null && natural.date.isNotEmpty() && natural.title.isNotBlank()) {
            val rem = if (natural.reminder.isEmpty() && natural.startTime.isNotEmpty()) "due:0" else natural.reminder
            return LocalReply(
                "我准备好了安排草稿${natural.reminderSnappedNote}。确认后会保存到本机日程与待办。",
                Proposal(
                    Kind.TODO,
                    natural.title.take(120),
                    date = natural.date,
                    clock = natural.startTime,
                    endTime = natural.endTime,
                    location = natural.location,
                    priority = if (natural.priority == TodoPriority.NORMAL) "" else natural.priority.name,
                    repeat = if (natural.repeat == TodoRepeat.NONE) "" else natural.repeat.name,
                    reminder = rem,
                ),
                scope = scope,
            )
        }
        return LocalReply("请告诉我日期和日程标题，例如「新建日程：明天 14:30 开会」。")
    }
    (todoDeletePrefix.matchEntire(text)?.groupValues?.get(1)
        ?: todoDeleteObj.matchEntire(text)?.groupValues?.get(1))?.trim()?.let { title ->
        val scope = AgentScope.WORK_WRITE
        if (!snapshot.allowsAgent(scope)) return scope.deniedReply()
        val candidates = snapshot[Kind.TODO].filter { it.title.equals(title, ignoreCase = true) }
        val target = candidates.singleOrNull() ?: return LocalReply(
            if (candidates.isEmpty()) "找不到名为「$title」的待办。请核对完整标题。"
            else "有多条待办叫「$title」，请在待办列表中确认删除。",
            scope = scope,
        )
        return LocalReply(
            "确认删除待办「${target.title}」吗？删除后将无法恢复。",
            Proposal(
                kind = Kind.TODO,
                title = target.title,
                date = target.day,
                targetId = target.id,
                targetUpdatedAt = target.updatedAt,
                delete = true,
            ),
            scope = scope,
        )
    }
    todoUpdate.matchEntire(text)?.let { match ->
        val scope = AgentScope.WORK_WRITE
        if (!snapshot.allowsAgent(scope)) return scope.deniedReply()
        val complete = match.groupValues[1] == "完成"
        val title = match.groupValues[2].trim()
        val candidates = snapshot[Kind.TODO].filter { it.flag != complete && it.title.equals(title, ignoreCase = true) }
        val target = candidates.singleOrNull() ?: return LocalReply(
            if (candidates.isEmpty()) "找不到符合当前状态的待办「$title」。请核对完整标题。"
            else "有多条待办叫「$title」，请在待办列表中选择。", scope = scope,
        )
        return LocalReply("请确认这次待办状态变更。",
            Proposal(Kind.TODO, target.title, date = target.day, targetId = target.id, targetUpdatedAt = target.updatedAt, complete = complete),
            scope = scope)
    }
    if (text.trimEnd('？', '?', '。') in setOf("查看本月收支", "本月收支", "本月花了多少钱", "这个月花了多少钱")) {
        val scope = AgentScope.FINANCE_READ
        if (!snapshot.allowsAgent(scope)) return scope.deniedReply()
        val totals = snapshot.monthFinanceSummary(YearMonth.from(today))
        return LocalReply(
            "本月收入 " + formatMoney(totals.income) + "，支出 " + formatMoney(totals.expense) + "，净收支 " + formatMoney(totals.net) + "。",
            scope = scope,
        )
    }
    val command = when (text.removePrefix("请").removePrefix("帮我").trim().trimEnd('？', '?', '。')) {
        "现在在听什么", "现在在放什么", "正在播放什么", "当前播放" -> AgentPlaybackCommand.STATUS
        "暂停", "暂停音乐", "暂停播放" -> AgentPlaybackCommand.PAUSE
        "继续播放", "继续播放音乐" -> AgentPlaybackCommand.RESUME
        "上一首" -> AgentPlaybackCommand.PREVIOUS
        "下一首" -> AgentPlaybackCommand.NEXT
        else -> null
    }
    val playback = command?.let { AgentPlaybackRequest(it) } ?: playLocal.matchEntire(text)?.groupValues?.get(1)?.trim()?.let {
        AgentPlaybackRequest(AgentPlaybackCommand.PLAY_LOCAL, it)
    }
    if (playback != null) {
        val scope = AgentScope.MUSIC_CONTROL
        if (!snapshot.allowsAgent(scope)) return scope.deniedReply()
        return LocalReply("", scope = scope, playback = playback)
    }
    webAgentToolReply(text, snapshot)?.let { return it }
    socialAgentToolReply(text, snapshot)?.let { return it }
    deviceAgentToolReply(text, snapshot, today)?.let { return it }
    capabilityBoundaryReply(text)?.let { return it }
    return null
}

private fun capabilityBoundaryReply(text: String): LocalReply? {
    if (boundaryExclude.containsMatchIn(text)) return null
    return when {
        boundaryMediaGen.containsMatchIn(text) -> LocalReply(
            "时弦当前不支持直接生成插画、透明背景图、GIF 或视频，也不支持视频剪辑。不过我可以帮你起草生图提示词、找素材思路，或把发来的图片整理好。",
        )
        boundaryPhoneCall.containsMatchIn(text) -> LocalReply(
            "时弦手机端当前不支持代拨电话。我可以先帮你梳理通话要点、记录对方电话，或者建一条待办提醒你按时拨打。",
        )
        boundaryPayment.containsMatchIn(text) -> LocalReply(
            "涉及付款、转账、输入密码或验证码的操作必须由你本人完成，助手不会代付或代填。需要的话可以先帮你算价对比，或建待办提醒你及时处理。",
        )
        boundarySms.containsMatchIn(text) -> LocalReply(
            "为了保护隐私与通信安全，时弦绝不会替你发送短信或群发消息，但可以只读查阅验证码已打码的近期短信，也可以先帮你起草沟通文案。",
        )
        else -> null
    }
}

internal fun Proposal.encodeForApproval(): String {
    val map = linkedMapOf<String, Any?>(
        "body" to body, "category" to category, "date" to date, "clock" to clock,
        "target" to targetId, "updatedAt" to targetUpdatedAt, "complete" to complete,
    )
    if (endTime.isNotEmpty()) map["endTime"] = endTime
    if (location.isNotEmpty()) map["location"] = location
    if (priority.isNotEmpty()) map["priority"] = priority
    if (repeat.isNotEmpty()) map["repeat"] = repeat
    if (reminder.isNotEmpty()) map["reminder"] = reminder
    if (delete) map["delete"] = true
    val info = MiniJson.encodeObject(map)
    return "agent.v1\n$info"
}

internal fun Entry.readAgentProposal(): Proposal? {
    val kind = Kind.entries.firstOrNull {
        it.name == day && it in setOf(Kind.TODO, Kind.EVENT, Kind.TASK, Kind.MEMORY, Kind.AUTOMATION)
    } ?: return null
    if (!body.startsWith("agent.v1\n")) return Proposal(kind, title, body.substringAfter('\n', ""), body.substringBefore('\n'))
    val data = runCatching { MiniJson.parseObject(body.substringAfter('\n')) }.getOrNull() ?: return null
    return Proposal(
        kind = kind, title = title,
        body = data["body"] as? String ?: "", category = data["category"] as? String ?: "",
        date = data["date"] as? String ?: "", clock = data["clock"] as? String ?: "",
        targetId = data["target"] as? String ?: "", targetUpdatedAt = (data["updatedAt"] as? Number)?.toLong() ?: 0L,
        complete = data["complete"] as? Boolean,
        endTime = data["endTime"] as? String ?: "",
        location = data["location"] as? String ?: "",
        priority = data["priority"] as? String ?: "",
        repeat = data["repeat"] as? String ?: "",
        reminder = data["reminder"] as? String ?: "",
        delete = data["delete"] == true,
    )
}

internal val Proposal.scope: AgentScope
    get() = if (kind == Kind.MEMORY) AgentScope.MEMORY_WRITE else AgentScope.WORK_WRITE

internal val Proposal.approvalTitle: String
    get() = when {
        kind == Kind.AUTOMATION && delete -> "删除定时任务"
        kind == Kind.AUTOMATION && complete == true -> "启用定时任务"
        kind == Kind.AUTOMATION && complete == false -> "暂停定时任务"
        kind == Kind.AUTOMATION -> "创建定时任务"
        delete -> "删除" + kind.title
        complete == true -> "完成待办"
        complete == false -> "重新打开待办"
        kind == Kind.MEMORY -> "记忆建议"
        else -> "创建" + kind.title
    }

internal val Proposal.approvalDetail: String
    get() {
        if (kind == Kind.AUTOMATION) return automationApprovalDetail(this)
        val timeRange = when {
            clock.isNotEmpty() && endTime.isNotEmpty() -> "$clock-$endTime"
            clock.isNotEmpty() -> clock
            else -> ""
        }
        val priorityLabel = TodoPriority.entries.firstOrNull { it.name == priority && it != TodoPriority.NORMAL }?.label.orEmpty()
        val repeatLabel = TodoRepeat.entries.firstOrNull { it.name == repeat && it != TodoRepeat.NONE }?.label.orEmpty()
        val reminderText = when {
            reminder.isEmpty() -> ""
            else -> todoReminderLead(reminder)?.let {
                todoReminderLeadLabel(it, clock.isNotEmpty() && endTime.isNotEmpty())
            } ?: "$reminder 提醒"
        }
        val categoryLabel = if (kind == Kind.MEMORY && category.isNotEmpty()) {
            MemoryType.entries.firstOrNull { it.name == category }?.label.orEmpty()
        } else ""
        return listOf(date, timeRange, location, priorityLabel, repeatLabel, reminderText, categoryLabel, body.take(80))
            .filter(String::isNotEmpty)
            .joinToString(" · ")
    }

private val proposalIdRegex = Regex("^(.*)-proposal(?:-(\\d+))?$")

internal fun proposalIdFor(messageId: String, index: Int): String =
    if (index <= 0) "$messageId-proposal" else "$messageId-proposal-$index"

internal fun proposalMessageId(proposalId: String): Pair<String, Int>? {
    val match = proposalIdRegex.matchEntire(proposalId) ?: return null
    val msgId = match.groupValues[1]
    val idx = match.groupValues[2].toIntOrNull() ?: 0
    return msgId to idx
}

internal fun groupProposalsByMessage(entries: List<Entry>): Map<String, List<Entry>> {
    val grouped = linkedMapOf<String, MutableList<Pair<Int, Entry>>>()
    entries.forEach { entry ->
        val (msgId, idx) = proposalMessageId(entry.id) ?: return@forEach
        grouped.getOrPut(msgId) { mutableListOf() }.add(idx to entry)
    }
    return grouped.mapValues { (_, list) -> list.sortedBy { it.first }.map { it.second } }
}
