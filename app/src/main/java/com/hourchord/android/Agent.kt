package com.hourchord.android

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.io.IOException
import java.security.KeyStore
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import kotlin.coroutines.resume

data class Proposal(
    val kind: Kind,
    val title: String,
    val body: String = "",
    val category: String = "",
    val date: String = "",
    val clock: String = "",
    val targetId: String = "",
    val targetUpdatedAt: Long = 0L,
    val complete: Boolean? = null,
    val endTime: String = "",
    val location: String = "",
    val priority: String = "",
    val repeat: String = "",
    val reminder: String = "",
    val delete: Boolean = false,
)
data class LocalReply(
    val text: String,
    val proposal: Proposal? = null,
    val sticker: Boolean = false,
    internal val scope: AgentScope? = null,
    internal val playback: AgentPlaybackRequest? = null,
    internal val queryLocation: Boolean = false,
    internal val deviceQuery: DeviceQuery? = null,
    internal val deviceProposal: DeviceProposal? = null,
    val proposals: List<Proposal> = emptyList(),
    internal val deviceProposals: List<DeviceProposal> = emptyList(),
)

internal fun LocalReply.allProposals(): List<Proposal> =
    (listOfNotNull(proposal) + proposals).distinct()

internal fun LocalReply.allDeviceProposals(): List<DeviceProposal> =
    (listOfNotNull(deviceProposal) + deviceProposals).distinct()

fun Snapshot.remoteHistory(session: String, source: String) = get(Kind.MESSAGE)
    .filter { it.parent == session && it.title == source && it.tag in setOf("user_remote", "remote") }
    .asReversed()

fun Snapshot.remoteMemories() = shareableMemories().take(8)

internal const val ASSISTANT_REPLY_STYLE =
    "优先用简短、自然、口语化的段落直接回答，像熟悉对方的真人私人助理那样交流，少用客服套话和机械开场白。" +
        "尽量不要使用 Markdown 标题（#）、加粗星号（**）、分隔线（---）、项目符号清单（- / *）和装饰性 emoji，" +
        "需要分点时用自然过渡词或短段落表达；仅在展示代码或技术命令时保留必要代码符号。"

internal fun buildAssistantSystemPrompt(
    userName: String = "",
    today: LocalDate = LocalDate.now(),
    nowTime: LocalTime? = null,
    zoneId: ZoneId = ZoneId.systemDefault(),
    capabilitiesSummary: String = "",
    toolsEnabled: Boolean = false,
): String = buildString {
    append("你是时弦里的私人助理鲸鱼娘，默认使用简体中文回答。")
    append(ASSISTANT_REPLY_STYLE)
    val weekday = chineseWeekdayFull(today.dayOfWeek).replace("星期", "周")
    append("今天是 ")
    append(today)
    append("（")
    append(weekday)
    append("）")
    if (nowTime != null) {
        append("，当前本地时间 ")
        append(String.format(java.util.Locale.ROOT, "%02d:%02d", nowTime.hour, nowTime.minute))
    }
    append("，时区 ")
    append(zoneId.id)
    append("。")
    val cleanName = userName.trim().take(24)
    if (cleanName.isNotEmpty()) {
        append("用户希望被称为「")
        append(cleanName)
        append("」，可在打招呼或自然场合轻声称呼，不必每句重复。")
    }
    append("用户附加 PDF/Office 时，可直接分析消息里提供的提取正文；若扫描页只有本机页图且用户未开启图片上传，不得声称已经看过这些页面。")
    append("用户要求联网搜索或读取网页时，若 web_search/web_fetch 可用应调用并引用来源链接；工具未授权、被反爬或验证码拦截时如实说明，绝不编造搜索结果或网页内容。")
    if (toolsEnabled) {
        append("你可以陪用户聊天、整理思路、写作、翻译、答疑、解读发来的文本与图片；同时你拥有下方声明的时弦本机工具。")
        if (capabilitiesSummary.isNotBlank()) {
            append(capabilitiesSummary)
        }
        append("行动规则：")
        append("1）当用户请求新建、完成、重开、删除待办或日程、创建任务、管理定时任务、记住偏好、或设置闹钟/倒计时时，必须调用对应工具生成确认卡片，不要声称「无法直接操作待办 APP」。")
        append("2）当用户从截图、文本或上文一次提出多条待办或考试安排时，对每一条事项分别调用一次 create_todo，一次把所有条目的确认卡都准备好。")
        append("3）写入、修改、删除或设备控制工具返回 queued_for_confirmation 只代表确认卡片已生成、尚未写入；回复里要简明提醒用户点卡片确认，绝不谎称已经保存。")
        append("4）把「明天」「下周三」「大后天」等相对日期准确换算为 YYYY-MM-DD；遇到年度重复但缺日期的请求（例如设生日重复）时，先问清具体日期或先检索已授权记忆。")
        append("5）如果用户流露隐含的提醒需求（如「明天晚上要交报告」），可简洁给出建议并询问是否建待办，避免强行塞入无关卡片。")
        append("6）绝不编造未查询到的日程、待办或记忆内容；若只读权限未开启，用一句话说明可以在「我的 → 助手权限」开启对应摘要共享。")
        append("7）社交消息回复与分享必须生成确认卡片，由用户确认后才执行；绝不声称已替用户发送消息；通知没有官方回复入口时如实说明并建议改用分享文案。")
        append("8）对于当前产品不支持的生成图片/视频、代拨电话、代付款、输入验证码、发短信或第三方连接器，直接诚实说明并给出可行的本机替代方式。")
    } else {
        append("你可以陪用户聊天、整理思路、写作、翻译、答疑或分析发来的资料；当前对话未启用或该模型不支持端侧工具调用，")
        if (capabilitiesSummary.isNotBlank()) {
            append(capabilitiesSummary)
        }
        append("因此无法在本次回复中直接生成待办卡片或读写系统数据，聊到这些限制时用一两句自然口语如实说明，并可把要点整理好方便用户使用本机离线指令处理。")
    }
}

private val memoryPattern = Regex("^(?:请)?(?:帮我)?(?:记住|记一下|记下来)[：:，,\\s]*(.+)$")
private val preferencePattern = Regex("^我(?:习惯|更喜欢|更偏好|通常).+")
private val memoryQueryPattern = Regex("^(?:你记得我什么|查看记忆|我的记忆|列出记忆|你记住了(?:哪些|什么)事?)[？?。 ]*$")
private val memoryDeletePattern = Regex("^(?:请)?(?:帮我)?(?:忘掉|忘记|删掉|删除)(?:关于)?(.+?)(?:的)?记忆[？?。 ]*$")
private val memoryDeletePrefixPattern = Regex("^(?:请)?(?:帮我)?(?:删除|忘掉)记忆[：:，,\\s]+(.+)$")
private val workPattern = Regex("^(?:请)?(?:帮我)?(创建任务|新建任务|添加任务|添加待办|新建待办|创建待办|记个待办)[：:，,\\s]*(.+)$")
internal val sensitivePattern = Regex("密码|口令|验证码|密钥|身份证|银行卡|API[ _-]?KEY|\\b\\d{15,19}\\b", RegexOption.IGNORE_CASE)
private val greetingWords = setOf("你好", "你好！", "你好。", "嗨", "嗨！", "hi", "hello", "鲸鱼娘", "在吗", "在吗？")

fun localReply(text: String, snapshot: Snapshot, today: LocalDate): LocalReply? {
    val normalized = text.trim()
    if (normalized in setOf("吃白饭", "给你吃白饭")) return LocalReply("谢谢，我先吃一口。", sticker = true)
    if (memoryQueryPattern.matches(normalized)) {
        if (snapshot.option("local_memory") == "off") {
            return LocalReply("本机私人记忆功能当前已关闭，可在「我的 → 隐私与记忆」查看设置。")
        }
        val items = snapshot[Kind.MEMORY]
        if (items.isEmpty()) return LocalReply("你还没有保存过私人记忆。可以说「记住：我每天早上只想看三条重点」。")
        val lines = items.take(10).map { entry ->
            val label = MemoryType.entries.firstOrNull { it.name == entry.tag }?.label ?: "记忆"
            "[$label] ${entry.title}"
        }
        val tail = if (items.size > 10) "\n共 ${items.size} 条，可在「我的 → 记忆管理」查看全部。" else ""
        return LocalReply("我记得的本机私人记忆：\n${lines.joinToString("\n")}$tail")
    }
    (memoryDeletePrefixPattern.matchEntire(normalized)?.groupValues?.get(1)
        ?: memoryDeletePattern.matchEntire(normalized)?.groupValues?.get(1))?.trim()?.let { rawQuery ->
        val scope = AgentScope.MEMORY_WRITE
        if (!snapshot.allowsAgent(scope)) return scope.deniedReply()
        val query = rawQuery.trim('「', '」', '"', '“', '”', '的', ' ')
        if (query.isBlank()) return LocalReply("请告诉我想要删除哪条记忆的关键词。")
        val hits = snapshot[Kind.MEMORY].filter {
            it.title.contains(query, ignoreCase = true) || it.body.contains(query, ignoreCase = true)
        }
        val target = hits.singleOrNull() ?: return LocalReply(
            if (hits.isEmpty()) "没有找到包含「$query」的本机记忆。"
            else "找到多条相关记忆（${hits.take(4).joinToString("、") { it.title }}），请说得更具体一点，或在「我的 → 记忆管理」中直接删除。",
            scope = scope,
        )
        return LocalReply(
            "确认删除这条私人记忆吗？删除后无法撤销。",
            Proposal(
                kind = Kind.MEMORY,
                title = target.title,
                body = target.body,
                category = target.tag,
                targetId = target.id,
                targetUpdatedAt = target.updatedAt,
                delete = true,
            ),
            scope = scope,
        )
    }
    memoryPattern.matchEntire(normalized)?.groupValues?.get(1)?.trim()?.let { return suggestMemory(it, snapshot) }
    if (preferencePattern.matches(normalized) && !sensitivePattern.containsMatchIn(normalized)) return suggestMemory(normalized, snapshot)
    workPattern.matchEntire(normalized)?.let { match ->
        val raw = match.groupValues[2].trim()
        if (raw.isEmpty()) return LocalReply("请告诉我标题。")
        if (isContextualReferenceTitle(raw)) return null
        val scope = AgentScope.WORK_WRITE
        if (!snapshot.allowsAgent(scope)) return scope.deniedReply()
        val kind = if (match.groupValues[1].endsWith("待办")) Kind.TODO else Kind.TASK
        val dated = parseAgentDatedTitle(raw, today)
        if (dated != null && (dated.day.isNotEmpty() || dated.time.isNotEmpty())) {
            if (kind == Kind.TASK && dated.time.isNotEmpty()) {
                return LocalReply("任务草稿支持截止日期。需要记录具体时间时，可以建待办或日程。")
            }
            return LocalReply(
                "我准备好了" + kind.title + "草稿。确认后会保存。",
                Proposal(kind, dated.title.take(120), date = dated.day, clock = dated.time),
                scope = scope,
            )
        }
        val natural = if (kind == Kind.TODO) parseNaturalSchedule(raw, today) else null
        if (natural != null && natural.title.isNotEmpty()) {
            if (isContextualReferenceTitle(natural.title)) return null
            return buildNaturalTodoReply(natural, scope)
        }
        return if (dated == null) {
            LocalReply("这个日期或时间格式有误。可以试试「明天 19:00 交报告」。")
        } else {
            LocalReply(
                "我准备好了" + kind.title + "草稿。确认后会保存。",
                Proposal(kind, dated.title.take(120), date = dated.day, clock = dated.time),
                scope = scope,
            )
        }
    }
    if (normalized.trimEnd('？', '?', '。') in setOf("今日简报", "今天有什么安排", "看看今天")) {
        val scope = AgentScope.WORK_READ
        if (!snapshot.allowsAgent(scope)) return scope.deniedReply()
        return LocalReply(brief(snapshot, today), scope = scope)
    }
    if (normalized.trimEnd('。') == "晚间简报") {
        val scope = AgentScope.WORK_READ
        if (!snapshot.allowsAgent(scope)) return scope.deniedReply()
        return LocalReply(eveningBrief(snapshot, today), scope = scope)
    }
    agentToolReply(normalized, snapshot, today)?.let { return it }
    naturalTodoReply(normalized, snapshot, today)?.let { return it }
    if (normalized.lowercase() in greetingWords) {
        val name = snapshot.option("name").trim().let { if (it.isEmpty()) "" else "，$it" }
        return LocalReply("你好$name，我在。想看看今日简报、记个待办，还是聊聊别的事？")
    }
    return null
}

private fun buildNaturalTodoReply(parsed: ParsedScheduleDraft, scope: AgentScope): LocalReply {
    val effectiveReminder = if (parsed.reminder.isEmpty() && parsed.startTime.isNotEmpty() && parsed.date.isNotEmpty()) {
        "due:0"
    } else parsed.reminder
    val proposal = Proposal(
        kind = Kind.TODO,
        title = parsed.title.take(120),
        date = parsed.date,
        clock = parsed.startTime,
        endTime = parsed.endTime,
        location = parsed.location,
        priority = if (parsed.priority == TodoPriority.NORMAL) "" else parsed.priority.name,
        repeat = if (parsed.repeat == TodoRepeat.NONE) "" else parsed.repeat.name,
        reminder = effectiveReminder,
    )
    val note = parsed.reminderSnappedNote
    return LocalReply("我准备好了待办草稿$note。确认后会保存到本机。", proposal, scope = scope)
}

private val explicitNaturalIntentRegex = Regex(
    "(?:提醒我|设成.*重复|设为.*重复|设置为.*重复|(?:加|添加|新建|创建|安排|记)(?:一[个条项场]|个))",
)

private fun naturalTodoReply(text: String, snapshot: Snapshot, today: LocalDate): LocalReply? {
    if (!explicitNaturalIntentRegex.containsMatchIn(text)) return null
    val parsed = parseNaturalSchedule(text, today) ?: return null
    if (parsed.title.isBlank() || isContextualReferenceTitle(parsed.title)) return null
    val scope = AgentScope.WORK_WRITE
    if (!snapshot.allowsAgent(scope)) return scope.deniedReply()
    if (parsed.date.isEmpty() && parsed.repeat != TodoRepeat.NONE) {
        val resolvedDate = resolveSubjectDateFromLocal(parsed.title, snapshot, today)
        if (resolvedDate.isNullOrEmpty()) {
            return LocalReply(
                "我记下了要把「${parsed.title}」设为${parsed.repeat.label}重复，不过本机记录和记忆里还没找到它的具体日期。告诉我几月几日，我马上帮你建好。",
                scope = scope,
            )
        }
        return buildNaturalTodoReply(parsed.copy(date = resolvedDate), scope)
    }
    return buildNaturalTodoReply(parsed, scope)
}

private fun resolveSubjectDateFromLocal(subject: String, snapshot: Snapshot, today: LocalDate): String? {
    val cleanSubject = subject.trim()
    val workHit = snapshot.allUnifiedScheduleItems()
        .firstOrNull { it.day.isNotEmpty() && (it.title.contains(cleanSubject, true) || cleanSubject.contains(it.title, true)) }
    if (workHit != null) return workHit.day
    if (snapshot.option("local_memory") == "off") return null
    val tokens = cleanSubject.split(Regex("[的\\s]+")).filter { it.isNotEmpty() }.ifEmpty { listOf(cleanSubject) }
    val memoryMatch = snapshot[Kind.MEMORY].firstOrNull { mem ->
        val full = mem.capturedMemory()
        full.contains(cleanSubject, true) || tokens.all { tok -> full.contains(tok, true) }
    } ?: return null
    return parseNaturalSchedule(memoryMatch.capturedMemory(), today)?.date?.takeIf { it.isNotEmpty() }
}

private fun suggestMemory(text: String, snapshot: Snapshot): LocalReply {
    val scope = AgentScope.MEMORY_WRITE
    if (!snapshot.allowsAgent(scope)) return scope.deniedReply()
    if (text.isBlank() || sensitivePattern.containsMatchIn(text)) {
        return LocalReply("这段里带有凭据或证件号码，为了安全没有生成记忆草稿，换个不含敏感信息的说法就行。")
    }
    val type = when {
        text.contains("项目") -> MemoryType.PROJECT
        text.contains("目标") || text.contains("计划") -> MemoryType.GOAL
        text.contains("习惯") || text.contains("通常") || text.contains("偏好") ||
            text.contains("喜欢") || text.contains("只看") || text.contains("只想看") -> MemoryType.HABIT
        text.contains("发生") || text.contains("经历") -> MemoryType.EVENT
        else -> MemoryType.PROFILE
    }
    return LocalReply(
        "这条内容要记到「${type.label}」里吗？以后随时都能在记忆管理里改或删。",
        Proposal(Kind.MEMORY, text.take(100), text.takeIf { it.length > 100 }.orEmpty(), type.name),
        scope = scope,
    )
}

fun brief(snapshot: Snapshot, today: LocalDate, includeMemory: Boolean = true): String {
    val events = if (snapshot.briefIncludes("schedule")) snapshot.agenda(today) else emptyList()
    val todos = if (snapshot.briefIncludes("todo")) snapshot.todayTodos(today).filterNot { it.flag } else emptyList()
    val waiting = if (snapshot.briefIncludes("approval")) snapshot.pending().size else 0
    val goals = if (includeMemory && snapshot.option("local_memory") != "off") {
        snapshot[Kind.MEMORY].filter { it.tag == MemoryType.GOAL.name }.take(2)
    } else emptyList()
    return buildList {
        if (events.isEmpty() && todos.isEmpty() && waiting == 0 && goals.isEmpty()) add("当前没有符合简报偏好的内容。")
        if (events.isNotEmpty()) add("今日有 ${events.size} 项日程：${events.take(3).joinToString("、") { "${it.tag} ${it.title}".trim() }}。")
        if (todos.isNotEmpty()) add("有 ${todos.size} 项待办：${todos.take(3).joinToString("、") { it.title }}。")
        if (waiting > 0) add("有 $waiting 条鲸鱼娘建议等待确认。")
        if (goals.isNotEmpty()) add("你正在关注的目标：${goals.joinToString("、") { it.title }}。")
    }.joinToString("\n")
}

object KeyVault {
    private const val alias = "hourchord.model.credentials"

    @Synchronized private fun key(create: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        check(create) { "Credential key unavailable" }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build())
        }.generateKey()
    }

    fun encrypt(value: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key(true)) }
        val payload = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        return listOf(cipher.iv, payload).joinToString(".") { Base64.encodeToString(it, Base64.NO_WRAP) }
    }

    fun decrypt(value: String): String {
        if (value.isEmpty()) return ""
        val (iv, contents) = value.split('.').map { Base64.decode(it, Base64.NO_WRAP) }
        return Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, iv))
            doFinal(contents).toString(Charsets.UTF_8)
        }
    }
}

data class ModelEndpoint(val url: HttpUrl, val model: String, val secret: String, val reasoningEffort: String = "") {
    companion object {
        fun url(value: String): HttpUrl? {
            val base = value.trim().toHttpUrlOrNull()?.takeIf {
                it.isHttps && it.username.isEmpty() && it.password.isEmpty() && it.query == null && it.fragment == null
            } ?: return null
            val path = base.encodedPath.trimEnd('/')
            return base.newBuilder().encodedPath(if (path.endsWith("/chat/completions")) path else "$path/chat/completions").build()
        }
    }
}

sealed interface ModelResult {
    data class Reply(
        val text: String,
        val reportedTokens: Long?,
        val proposals: List<Proposal> = emptyList(),
        val deviceProposals: List<DeviceProposal> = emptyList(),
        val toolsUnsupported: Boolean = false,
        val promptTokens: Long? = null,
        val completionTokens: Long? = null,
        val latencyMs: Long = 0L,
        val serverToolCallsJson: String? = null,
        val annotationsJson: String? = null,
        val toolCallsJson: String? = null,
        val searchInfoJson: String? = null,
        val preservedAssistantJson: String? = null,
    ) : ModelResult
    data class Failure(val reason: String) : ModelResult
}

private data class ParsedTokenUsage(
    val prompt: Long?,
    val completion: Long?,
    val total: Long?,
)

private sealed interface HttpTurnOutcome {
    data class FinalText(val text: String, val usage: ParsedTokenUsage?, val msgObj: JSONObject) : HttpTurnOutcome
    data class ToolCalls(val msgObj: JSONObject, val usage: ParsedTokenUsage?) : HttpTurnOutcome
    data class HttpFailure(val code: Int, val bodySnippet: String, val message: String) : HttpTurnOutcome
    data class NetworkFailure(val message: String) : HttpTurnOutcome
}

class ModelClient {
    private val transport = OkHttpClient.Builder().callTimeout(45, TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build()
    private val reasoningTransport = transport.newBuilder().callTimeout(180, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS).build()
    private val preservedLock = Any()
    private val preservedMaxBytes = 2 * 1024 * 1024
    private var preservedBytes = 0
    private val preservedAssistantMessages = LinkedHashMap<String, String>(32, 0.75f, true)

    fun rememberPreservedAssistantMessage(replyId: String, rawJson: String) {
        if (replyId.isBlank() || rawJson.isBlank()) return
        val addedBytes = rawJson.length * 2
        if (addedBytes > preservedMaxBytes) return
        synchronized(preservedLock) {
            preservedAssistantMessages.remove(replyId)?.let { preservedBytes -= it.length * 2 }
            preservedAssistantMessages[replyId] = rawJson
            preservedBytes += addedBytes
            val it = preservedAssistantMessages.entries.iterator()
            while (preservedBytes > preservedMaxBytes && it.hasNext()) {
                val eldest = it.next()
                preservedBytes -= eldest.value.length * 2
                it.remove()
            }
        }
    }

    fun preservedAssistantMessage(replyId: String): String? =
        if (replyId.isBlank()) null else synchronized(preservedLock) { preservedAssistantMessages[replyId] }

    fun evictPreservedAssistantMessages(ids: Collection<String>) {
        synchronized(preservedLock) {
            ids.forEach { id ->
                if (id.isNotBlank()) preservedAssistantMessages.remove(id)?.let { preservedBytes -= it.length * 2 }
            }
        }
    }

    fun clearPreservedAssistantMessages() {
        synchronized(preservedLock) {
            preservedAssistantMessages.clear()
            preservedBytes = 0
        }
    }

    internal suspend fun request(
        endpoint: ModelEndpoint,
        history: List<Entry>,
        memories: List<Entry>,
        imageDataUrl: String? = null,
        replyId: String? = null,
        userName: String = "",
        today: LocalDate = LocalDate.now(),
        deviceContext: String = "",
        imageDataUrls: List<String> = emptyList(),
        tools: JSONArray? = null,
        toolExecutor: (suspend (RemoteToolCall) -> RemoteToolExecOutcome)? = null,
        maxToolRounds: Int = AGENT_MAX_TOOL_ROUNDS,
        capabilitiesSummary: String = "",
        nowTime: LocalTime? = null,
        zoneId: ZoneId = ZoneId.systemDefault(),
        fallbackTextOnProposalsOnly: (() -> String?)? = null,
        hosted: HostedWebRequest? = null,
        scopeValid: () -> Boolean = { true },
    ): ModelResult {
        // DeepSeek 服务端工具替换本轮本地 function tools；其余供应商服务端搜索与本地工具共存。
        val activeTools = if (hosted?.kind == HostedWebKind.DEEPSEEK) null else tools?.takeIf { it.length() > 0 && toolExecutor != null }
        val systemPrompt = buildAssistantSystemPrompt(
            userName = userName,
            today = today,
            nowTime = nowTime,
            zoneId = zoneId,
            capabilitiesSummary = capabilitiesSummary,
            toolsEnabled = activeTools != null,
        )
        val messages = JSONArray().put(message("system", systemPrompt))
        val memorySummary = remoteMemorySummary(memories)
        if (memorySummary.isNotEmpty()) messages.put(message("user", memorySummary))
        if (deviceContext.isNotBlank()) {
            messages.put(message("user", "经我单独授权共享的设备上下文摘要（仅用于回答当前问题）：\n${deviceContext.take(1200)}"))
        }
        val preserve = preservesAssistantMessage(endpoint.url.toString(), endpoint.model)
        val candidates = history.takeLast(16)
        val preserved = if (preserve) candidates.mapNotNull { entry ->
            if (entry.tag == "user") null else preservedAssistantMessage(entry.id)?.let { entry.id to it }
        }.toMap() else emptyMap()
        val current = candidates.lastOrNull()
        if (current == null || current.tag != "user" || current.body.length > CHAT_MULTI_TEXT_MAX_CHARS) {
            return ModelResult.Failure("当前输入为空或过长，请检查文字或拆分附件。")
        }
        val historyStart = messages.length()
        val historyWindow = fitRemoteHistory(candidates, estimateContextTokens(messages.toString()), preserved)
        val firstExactTurn = if (preserve) historyWindow.indexOfLast { it.tag != "user" && it.id !in preserved } + 1 else 0
        if (firstExactTurn > 0) {
            val transcript = historyWindow.take(firstExactTurn).joinToString("\n") {
                val speaker = if (it.tag == "user") "用户" else "助手"
                "$speaker：${it.body.chatPrefix(1200)}"
            }
            messages.put(message("user", "以下是此前的对话记录，供理解接下来的问题：\n$transcript"))
        }
        val allImages = if (imageDataUrls.isNotEmpty()) imageDataUrls
        else listOfNotNull(imageDataUrl?.takeIf { it.isNotBlank() })
        val recent = historyWindow.drop(firstExactTurn)
        recent.forEachIndexed { idx, entry ->
            preserved[entry.id]?.let {
                messages.put(JSONObject(it))
                return@forEachIndexed
            }
            val role = if (entry.tag == "user") "user" else "assistant"
            val isCurrentUserTurn = idx == recent.lastIndex && role == "user"
            val bodyLimit = if (isCurrentUserTurn) CHAT_MULTI_TEXT_MAX_CHARS else 6000
            val attachImages = isCurrentUserTurn && allImages.isNotEmpty()
            if (attachImages) {
                val parts = JSONArray()
                buildMultimodalUserParts(entry.body.chatPrefix(bodyLimit), allImages).forEach { part ->
                    if (part.type == "image_url" && !part.imageUrl.isNullOrBlank()) {
                        parts.put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", part.imageUrl)))
                    } else {
                        parts.put(JSONObject().put("type", "text").put("text", part.text.orEmpty()))
                    }
                }
                messages.put(JSONObject().put("role", "user").put("content", parts))
            } else {
                val historyMessage = message(role, entry.body.chatPrefix(bodyLimit))
                // 本轮启用 DeepSeek 服务端工具时，历史 assistant 消息原样附带 server_tool_calls；未启用时不附加。
                if (hosted != null && hostedPassbackServerBlocks(hosted.kind) && role != "user" &&
                    entry.reminder.startsWith(WEB_META_PREFIX)
                ) {
                    readHostedWebMeta(entry.reminder)?.serverToolCallsJson?.let { serverToolCallsJson ->
                        runCatching { historyMessage.put("server_tool_calls", JSONArray(serverToolCallsJson)) }
                    }
                }
                messages.put(historyMessage)
            }
        }

        var currentIndex = messages.length() - 1
        val reasoning = modelReasoningParameters(endpoint.url.toString(), endpoint.model, endpoint.reasoningEffort)
        val usesReasoningTimeout = endpoint.reasoningEffort != "none" && (
            endpoint.reasoningEffort.isNotEmpty() ||
                ModelChannel.match(endpoint.url.toString())?.channel?.reasoningEfforts(endpoint.model).orEmpty().isNotEmpty()
            )

        val startedNs = System.nanoTime()
        var currentTools: JSONArray? = activeTools
        var toolsUnsupported = false
        var fallbackRetried = false
        var totalPrompt: Long? = null
        var totalCompletion: Long? = null
        var totalTokens: Long? = null
        var round = 0

        fun absorbUsage(usage: ParsedTokenUsage?) {
            if (usage == null) return
            usage.prompt?.let { totalPrompt = (totalPrompt ?: 0L) + it }
            usage.completion?.let { totalCompletion = (totalCompletion ?: 0L) + it }
            usage.total?.let { totalTokens = (totalTokens ?: 0L) + it }
        }

        fun elapsedMs(): Long = ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(0L)

        while (true) {
            val json = JSONObject().put("model", endpoint.model).put("stream", false)
            reasoning.forEach { (field, value) ->
                json.put(field, if (value is Map<*, *>) JSONObject(value) else value)
            }
            // 按供应商写入服务端搜索字段并返回本轮 tools（DeepSeek 替换本地工具，其余共存）。
            if (hosted != null) currentTools = applyHostedRequest(json, hosted, activeTools)
            val allowToolsThisRound = currentTools != null && round < maxToolRounds
            if (allowToolsThisRound) {
                json.put("tools", currentTools)
                // 声明 DeepSeek 服务端工具时不得设置 tool_choice；GLM 仅内置 web_search 时同样不设。
                if (hosted?.kind != HostedWebKind.DEEPSEEK && activeTools != null) json.put("tool_choice", "auto")
            }

            currentIndex = fitRemoteRound(messages, historyStart, currentIndex, json)
                ?: return ModelResult.Failure(
                    if (round == 0) "当前内容超出估算的上下文预算，请减少图片、拆分附件或缩短问题后重试。"
                    else "工具结果过长，已停止后续请求。请缩小查询范围或分步提问。",
                )
            json.put("messages", messages)
            if (!scopeValid()) return ModelResult.Failure("模型、会话或授权已变更，已停止后续请求。")
            val turn = executeOnce(endpoint, json, usesReasoningTimeout)
            if (!scopeValid()) return ModelResult.Failure("模型、会话或授权已变更，已忽略本轮返回结果。")
            when (turn) {
                is HttpTurnOutcome.NetworkFailure -> return ModelResult.Failure(turn.message)
                is HttpTurnOutcome.HttpFailure -> {
                    if (hosted == null && round == 0 && allowToolsThisRound && !fallbackRetried &&
                        shouldFallbackWithoutTools(turn.code, turn.bodySnippet)
                    ) {
                        if (!scopeValid()) return ModelResult.Failure("模型、会话或授权已变更，已停止后续请求。")
                        fallbackRetried = true
                        toolsUnsupported = true
                        currentTools = null
                        val downgradedSystem = buildAssistantSystemPrompt(
                            userName = userName,
                            today = today,
                            nowTime = nowTime,
                            zoneId = zoneId,
                            capabilitiesSummary = capabilitiesSummary,
                            toolsEnabled = false,
                        )
                        messages.put(0, message("system", downgradedSystem))
                        continue
                    }
                    return ModelResult.Failure(turn.message)
                }
                is HttpTurnOutcome.FinalText -> {
                    absorbUsage(turn.usage)
                    val preservedRaw = if (preserve && replyId != null && turn.msgObj.optString("role") == "assistant") {
                        turn.msgObj.toString()
                    } else null
                    val finalText = turn.text.ifBlank { fallbackTextOnProposalsOnly?.invoke().orEmpty() }
                    if (finalText.isBlank()) return ModelResult.Failure("模型没有返回可读的回答。")
                    if (!scopeValid()) return ModelResult.Failure("模型、会话或授权已变更，已忽略本轮返回结果。")
                    return ModelResult.Reply(
                        text = finalText.take(CHAT_REPLY_MAX_CHARS),
                        reportedTokens = totalTokens,
                        toolsUnsupported = toolsUnsupported,
                        promptTokens = totalPrompt,
                        completionTokens = totalCompletion,
                        latencyMs = elapsedMs(),
                        serverToolCallsJson = turn.msgObj.optJSONArray("server_tool_calls")?.toString(),
                        annotationsJson = OpenAiWebSearch.annotationsFromMessage(turn.msgObj),
                        toolCallsJson = turn.msgObj.optJSONArray("tool_calls")?.toString(),
                        searchInfoJson = turn.msgObj.optJSONObject("search_info")?.toString(),
                        preservedAssistantJson = preservedRaw,
                    )
                }
                is HttpTurnOutcome.ToolCalls -> {
                    absorbUsage(turn.usage)
                    val calls = parseModelToolCalls(turn.msgObj)
                    if (!allowToolsThisRound || toolExecutor == null || calls.isEmpty()) {
                        val fallbackText = fallbackTextOnProposalsOnly?.invoke().orEmpty()
                        if (!scopeValid()) return ModelResult.Failure("模型、会话或授权已变更，已忽略本轮返回结果。")
                        return if (fallbackText.isNotBlank()) {
                            ModelResult.Reply(
                                text = fallbackText.take(CHAT_REPLY_MAX_CHARS),
                                reportedTokens = totalTokens,
                                toolsUnsupported = toolsUnsupported,
                                promptTokens = totalPrompt,
                                completionTokens = totalCompletion,
                                latencyMs = elapsedMs(),
                            )
                        } else {
                            ModelResult.Failure("模型没有返回可读的回答。")
                        }
                    }
                    if (!validToolCallBatch(turn.msgObj, calls)) {
                        return ModelResult.Failure("工具请求缺失或重复，已停止本轮调用。")
                    }
                    if (calls.size > AGENT_MAX_PROPOSALS_PER_TURN) {
                        return ModelResult.Failure("本轮工具请求过多，请分批处理。")
                    }
                    val assistantCopy = JSONObject(turn.msgObj.toString()).apply {
                        if (!has("content")) put("content", "")
                    }
                    messages.put(assistantCopy)
                    for (call in calls) {
                        if (!scopeValid()) return ModelResult.Failure("模型、会话或授权已变更，已停止工具调用。")
                        val outcome = toolExecutor(call)
                        if (!scopeValid()) return ModelResult.Failure("模型、会话或授权已变更，已停止工具调用。")
                        if (outcome.toolCallId != call.id) return ModelResult.Failure("工具结果无法对应原请求，已停止后续调用。")
                        messages.put(
                            JSONObject()
                                .put("role", "tool")
                                .put("tool_call_id", outcome.toolCallId)
                                .put("content", outcome.contentJson),
                        )
                    }
                    round++
                }
            }
        }
    }

    private suspend fun executeOnce(
        endpoint: ModelEndpoint,
        payload: JSONObject,
        usesReasoningTimeout: Boolean,
    ): HttpTurnOutcome {
        val request = Request.Builder().url(endpoint.url)
            .header("Authorization", "Bearer ${endpoint.secret}")
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType())).build()
        return suspendCancellableCoroutine { continuation ->
            val call = (if (usesReasoningTimeout) reasoningTransport else transport).newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) {
                        continuation.resume(HttpTurnOutcome.NetworkFailure("连接失败，请检查网络和模型地址。"))
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    val outcome = response.use { parse(it) }
                    if (continuation.isActive) continuation.resume(outcome)
                }
            })
        }
    }

    private fun parse(response: Response): HttpTurnOutcome {
        if (!response.isSuccessful) {
            val detail = when (response.code) {
                401, 403 -> "API Key 无效或无权访问该模型。"
                404 -> "模型 ID 不存在或接口地址不正确。"
                429 -> "请求过于频繁或额度不足。"
                else -> "请检查模型 ID、配置或额度。"
            }
            val snippet = runCatching {
                val src = response.body?.source() ?: return@runCatching ""
                src.request(16_384L)
                src.buffer.clone().readUtf8(minOf(src.buffer.size, 8192L))
            }.getOrDefault("")
            return HttpTurnOutcome.HttpFailure(
                code = response.code,
                bodySnippet = snippet,
                message = "模型请求失败（HTTP ${response.code}）。$detail",
            )
        }
        return runCatching {
            val source = response.body?.source() ?: error("Missing response")
            val limit = 1_048_576L
            if (source.request(limit + 1)) error("Response too large")
            val data = JSONObject(source.readUtf8())
            val msgObj = data.getJSONArray("choices").getJSONObject(0).getJSONObject("message")
            val parsedUsage = parseTokenUsage(data.optJSONObject("usage"))
            val toolCalls = parseModelToolCalls(msgObj)
            if (toolCalls.isNotEmpty()) {
                return@runCatching HttpTurnOutcome.ToolCalls(msgObj, parsedUsage)
            }
            val rawContent = msgObj.opt("content")
            val text = when (rawContent) {
                is String -> rawContent.trim()
                is JSONArray -> buildString {
                    for (i in 0 until rawContent.length()) {
                        val block = rawContent.optJSONObject(i)
                        if (block?.optString("type") == "text") {
                            append(block.optString("text"))
                        }
                    }
                }.trim()
                else -> ""
            }
            HttpTurnOutcome.FinalText(text, parsedUsage, msgObj)
        }.getOrElse {
            HttpTurnOutcome.HttpFailure(response.code, "", "模型没有返回可读的回答。")
        }
    }

    private fun parseTokenUsage(usageObj: JSONObject?): ParsedTokenUsage? {
        if (usageObj == null) return null
        fun readLong(vararg keys: String): Long? {
            for (key in keys) {
                if (usageObj.has(key) && !usageObj.isNull(key)) {
                    val v = usageObj.optLong(key, -1L)
                    if (v >= 0L) return v
                }
            }
            return null
        }
        val prompt = readLong("prompt_tokens", "input_tokens")
        val completion = readLong("completion_tokens", "output_tokens")
        val total = readLong("total_tokens") ?: if (prompt != null || completion != null) {
            (prompt ?: 0L) + (completion ?: 0L)
        } else null
        if (prompt == null && completion == null && total == null) return null
        return ParsedTokenUsage(prompt = prompt, completion = completion, total = total)
    }

    private fun message(role: String, text: String) = JSONObject().put("role", role).put("content", text)
}

internal enum class ReplyLineKind {
    PARAGRAPH,
    HEADING,
    CODE,
    BLANK,
}

internal enum class ReplySpanKind {
    NORMAL,
    BOLD,
    CODE,
    STRIKE,
}

internal data class ReplySpan(
    val text: String,
    val kind: ReplySpanKind = ReplySpanKind.NORMAL,
)

internal data class ReplyLine(
    val kind: ReplyLineKind,
    val spans: List<ReplySpan> = emptyList(),
)

private val markdownRuleLineRegex = Regex("^\\s*(?:[-*_]\\s*){3,}$")
private val markdownHeadingRegex = Regex("^\\s*#{1,6}\\s+(.+?)(?:\\s+#+\\s*)?$")
private val markdownBulletRegex = Regex("^\\s*[-*•]\\s+(.+)$")
private val markdownQuoteRegex = Regex("^\\s*>\\s?(.*)$")

/** 去除标题或列表行首用于装饰占位的 emoji（保留常规中文/英文/数字/标点）。 */
internal fun stripLeadingDecorativeEmoji(line: String): String {
    var idx = 0
    val len = line.length
    while (idx < len) {
        val cp = line.codePointAt(idx)
        val count = Character.charCount(cp)
        val decorative = cp in 0x1F300..0x1FAFF ||
            cp in 0x2600..0x27BF ||
            cp == 0xFE0F ||
            cp == 0x200D ||
            cp in 0x1F3FB..0x1F3FF
        if (decorative) {
            idx += count
            while (idx < len && (line[idx] == ' ' || line[idx] == '\t')) idx++
        } else {
            break
        }
    }
    return line.substring(idx)
}

private fun isAsciiWord(ch: Char?): Boolean =
    ch != null && (ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9')

/** 解析单行中的行内 Markdown 语法，去除多余星号/反引号/链接括号并保留语义样式。 */
internal fun parseReplySpans(text: String): List<ReplySpan> {
    if (text.isEmpty()) return emptyList()
    val spans = mutableListOf<ReplySpan>()
    val buf = StringBuilder()
    fun flushNormal() {
        if (buf.isNotEmpty()) {
            spans.add(ReplySpan(buf.toString(), ReplySpanKind.NORMAL))
            buf.setLength(0)
        }
    }

    var i = 0
    val n = text.length
    while (i < n) {
        val ch = text[i]
        // 1. 行内代码 `code`
        if (ch == '`') {
            val end = text.indexOf('`', i + 1)
            if (end > i + 1) {
                flushNormal()
                spans.add(ReplySpan(text.substring(i + 1, end), ReplySpanKind.CODE))
                i = end + 1
                continue
            }
        }
        // 2. 加粗 **text** 或 __text__
        if ((ch == '*' && i + 1 < n && text[i + 1] == '*') ||
            (ch == '_' && i + 1 < n && text[i + 1] == '_' && !isAsciiWord(text.getOrNull(i - 1)))
        ) {
            val marker = if (ch == '*') "**" else "__"
            val end = text.indexOf(marker, i + 2)
            if (end > i + 2 && (ch == '*' || !isAsciiWord(text.getOrNull(end + 2)))) {
                val inner = text.substring(i + 2, end)
                if (inner.isNotBlank()) {
                    flushNormal()
                    spans.add(ReplySpan(inner, ReplySpanKind.BOLD))
                    i = end + 2
                    continue
                }
            }
        }
        // 3. 删除线 ~~text~~
        if (ch == '~' && i + 1 < n && text[i + 1] == '~') {
            val end = text.indexOf("~~", i + 2)
            if (end > i + 2) {
                val inner = text.substring(i + 2, end)
                if (inner.isNotBlank()) {
                    flushNormal()
                    spans.add(ReplySpan(inner, ReplySpanKind.STRIKE))
                    i = end + 2
                    continue
                }
            }
        }
        // 4. 链接 [label](url) -> 仅保留自然可读文字
        if (ch == '[') {
            val closeBracket = text.indexOf(']', i + 1)
            if (closeBracket > i + 1 && text.getOrNull(closeBracket + 1) == '(') {
                val closeParen = text.indexOf(')', closeBracket + 2)
                if (closeParen > closeBracket + 2) {
                    val label = text.substring(i + 1, closeBracket)
                    val target = text.substring(closeBracket + 2, closeParen).trim()
                    if (label.isNotBlank() && target.isNotEmpty() && !target.contains(' ')) {
                        buf.append(label)
                        i = closeParen + 1
                        continue
                    }
                }
            }
        }
        // 5. 成对单星号斜体 *text*（避开数学乘号）
        if (ch == '*' && i + 1 < n && !text[i + 1].isWhitespace() && text[i + 1] != '*') {
            val end = text.indexOf('*', i + 1)
            if (end > i + 1 && !text[end - 1].isWhitespace()) {
                val inner = text.substring(i + 1, end)
                if (inner.isNotBlank()) {
                    buf.append(inner)
                    i = end + 1
                    continue
                }
            }
        }
        buf.append(ch)
        i++
    }
    flushNormal()
    return spans
}

/**
 * 将助手回复解析为清爽的自然阅读行：
 * - 隐藏冗余 Markdown 符号（#、**、---、- / * 列表占位、行首装饰 emoji、链接括号）；
 * - 完整保留代码块与行内代码所需符号；
 * - 合并多余连续空行，让气泡排版自然紧凑、更接近真人对话。
 */
internal fun parseAssistantReply(raw: String): List<ReplyLine> {
    val lines = raw.replace("\r\n", "\n").replace('\r', '\n').split('\n')
    val result = mutableListOf<ReplyLine>()
    var inCodeBlock = false

    fun appendBlank() {
        if (result.isNotEmpty() && result.last().kind != ReplyLineKind.BLANK) {
            result.add(ReplyLine(ReplyLineKind.BLANK))
        }
    }

    for (rawLine in lines) {
        val trimmed = rawLine.trim()
        if (trimmed.startsWith("```")) {
            inCodeBlock = !inCodeBlock
            if (!inCodeBlock) appendBlank()
            continue
        }
        if (inCodeBlock) {
            result.add(ReplyLine(ReplyLineKind.CODE, listOf(ReplySpan(rawLine, ReplySpanKind.CODE))))
            continue
        }
        if (trimmed.isEmpty()) {
            appendBlank()
            continue
        }
        if (markdownRuleLineRegex.matches(trimmed)) {
            appendBlank()
            continue
        }
        val heading = markdownHeadingRegex.matchEntire(rawLine)
        if (heading != null) {
            val cleanHeading = stripLeadingDecorativeEmoji(heading.groupValues[1].trim()).trim()
            if (cleanHeading.isNotEmpty()) {
                result.add(ReplyLine(ReplyLineKind.HEADING, parseReplySpans(cleanHeading)))
            }
            continue
        }
        val unwrapped = markdownQuoteRegex.matchEntire(rawLine)?.groupValues?.get(1) ?: rawLine
        val bullet = markdownBulletRegex.matchEntire(unwrapped)
        val bodyText = if (bullet != null) {
            stripLeadingDecorativeEmoji(bullet.groupValues[1].trim()).trim()
        } else {
            unwrapped.trim()
        }
        if (bodyText.isNotEmpty()) {
            result.add(ReplyLine(ReplyLineKind.PARAGRAPH, parseReplySpans(bodyText)))
        }
    }
    while (result.isNotEmpty() && result.last().kind == ReplyLineKind.BLANK) {
        result.removeAt(result.lastIndex)
    }
    return result
}

/** 将解析后的自然回复拼接回纯文本（供测试与简洁预览校验）。 */
internal fun formatAssistantReplyPlainText(raw: String): String =
    parseAssistantReply(raw).joinToString("\n") { line ->
        if (line.kind == ReplyLineKind.BLANK) "" else line.spans.joinToString("") { it.text }
    }
