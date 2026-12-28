package com.hourchord.android

import java.text.NumberFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToLong
import org.json.JSONArray
import org.json.JSONObject

internal const val USAGE_SNAPSHOTS_OPTION = "usage_center.snapshots.v1"
internal const val USAGE_HISTORY_OPTION_PREFIX = "usage_center.history."
internal const val USAGE_RULES_OPTION = "usage_center.rules.v1"
internal const val USAGE_EVENTS_OPTION = "usage_center.events.v1"
internal const val USAGE_MONITORS_OPTION = "usage_center.monitors.v1"
internal const val USAGE_CRED_GLM_CODING_ENC_OPTION = "usage_center.cred.glm_coding_enc"
internal const val USAGE_CRED_GLM_CODING_REGION_OPTION = "usage_center.cred.glm_coding_region"
internal const val USAGE_CRED_QWEN_AK_ID_ENC_OPTION = "usage_center.cred.qwen_ak_id_enc"
internal const val USAGE_CRED_QWEN_AK_SECRET_ENC_OPTION = "usage_center.cred.qwen_ak_secret_enc"

internal const val USAGE_PREVIEW_SIZE = 6
internal const val USAGE_PAGE_SIZE = 25
internal const val USAGE_MAX_CUSTOM_RANGE_DAYS = 366
internal const val USAGE_HISTORY_RETENTION_DAYS = 31
internal const val USAGE_HISTORY_MAX_SAMPLES = 400
internal const val USAGE_ALERT_EVENTS_MAX = 100
internal const val USAGE_NETWORK_NOTICE_ID = "monitor-network-notice"
private const val USAGE_META_PREFIX = "usage.v1:"

internal enum class UsageProviderId(
    val id: String,
    val displayName: String,
    val supportsRemoteQuota: Boolean,
    val channel: ModelChannel?,
) {
    // 声明顺序仅用于界面展示；持久化与账本关联始终使用稳定 id。
    DEEPSEEK("deepseek", "深度求索 DeepSeek", true, ModelChannel.DEEPSEEK),
    KIMI("kimi", "月之暗面 Kimi", true, ModelChannel.KIMI),
    GLM("glm", "智谱 GLM", true, ModelChannel.GLM),
    QWEN("qwen", "千问Qwen", true, ModelChannel.QWEN),
    MINIMAX("minimax", "MiniMax", false, ModelChannel.MINIMAX),
    HUNYUAN("hunyuan", "腾讯混元 HY", false, ModelChannel.HUNYUAN),
    OPENAI("openai", "OpenAI ChatGPT", false, ModelChannel.OPENAI),
    XAI("grok", "Grok", false, ModelChannel.XAI),
    GEMINI("gemini", "Google Gemini", false, ModelChannel.GEMINI),
    CUSTOM("custom", "第三方 API", false, null);

    companion object {
        val officialProviders: List<UsageProviderId> = entries.filter { it.supportsRemoteQuota }
        val ledgerOnlyProviders: List<UsageProviderId> = entries.filterNot { it.supportsRemoteQuota }

        fun fromId(raw: String?): UsageProviderId? =
            entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) }

        fun fromChannel(channel: ModelChannel): UsageProviderId =
            entries.firstOrNull { it.channel == channel } ?: CUSTOM
    }
}

internal data class UsageExternalLink(
    val label: String,
    val url: String,
    val detail: String = "",
)

internal val usageBillingLinks: Map<UsageProviderId, List<UsageExternalLink>> = mapOf(
    UsageProviderId.DEEPSEEK to listOf(
        UsageExternalLink("充值", "https://platform.deepseek.com/top_up"),
        UsageExternalLink("官网 API Key", "https://platform.deepseek.com/api_keys"),
    ),
    UsageProviderId.KIMI to listOf(
        UsageExternalLink("充值", "https://platform.moonshot.cn/console/pay"),
        UsageExternalLink("Kimi API 控制台", "https://platform.moonshot.cn/console"),
    ),
    UsageProviderId.GLM to listOf(
        UsageExternalLink("充值", "https://open.bigmodel.cn/finance/pay"),
        UsageExternalLink("智谱财务总览", "https://bigmodel.cn/finance-center/finance/overview"),
    ),
    UsageProviderId.QWEN to listOf(
        UsageExternalLink("阿里云充值", "https://billing-cost.console.aliyun.com/fortune/fund-management/recharge"),
    ),
    UsageProviderId.OPENAI to listOf(
        UsageExternalLink("OpenAI API 用量", "https://platform.openai.com/usage"),
    ),
    UsageProviderId.XAI to listOf(
        UsageExternalLink("xAI API 控制台", "https://console.x.ai/"),
    ),
    UsageProviderId.GEMINI to listOf(
        UsageExternalLink("AI Studio 用量", "https://aistudio.google.com/usage"),
        UsageExternalLink("AI Studio 账单", "https://aistudio.google.com/billing"),
    ),
    UsageProviderId.MINIMAX to listOf(
        UsageExternalLink("MiniMax 开放平台", "https://platform.minimaxi.com/"),
    ),
    UsageProviderId.HUNYUAN to listOf(
        UsageExternalLink("腾讯云混元控制台", "https://console.cloud.tencent.com/hunyuan"),
    ),
)

internal val usageSubscriptionLinks: Map<UsageProviderId, UsageExternalLink> = mapOf(
    UsageProviderId.OPENAI to UsageExternalLink(
        "ChatGPT 订阅用量",
        "https://chatgpt.com/codex/settings/usage",
        "Windows 桌面端可读取本机 CLI 动态套餐窗口，手机端可查看官网用量并记录 API 账本。",
    ),
    UsageProviderId.XAI to UsageExternalLink(
        "Grok 订阅用量",
        "https://grok.com/?_s=usage",
        "Windows 桌面端可读取本机 CLI 额度窗口，手机端可查看官网用量并记录 API 账本。",
    ),
    UsageProviderId.KIMI to UsageExternalLink(
        "Kimi Code 控制台",
        "https://www.kimi.com/code/console",
        "Kimi Code 与会员共享订阅额度。可用周期与重置时间以当前账户控制台为准。",
    ),
    UsageProviderId.QWEN to UsageExternalLink(
        "Token Plan 用量",
        "https://platform.qianwenai.com/home/analytics/token-plan/individual",
        "Token Plan 月度 Credits、重置时间和加油包以千问平台用量分析为准。",
    ),
)

internal fun resolveUsageProviderId(
    address: String = "",
    profileName: String = "",
    modelId: String = "",
): UsageProviderId {
    if (address.isNotBlank()) {
        ModelChannel.match(address)?.let { return UsageProviderId.fromChannel(it.channel) }
        val lowerAddr = address.lowercase(Locale.ROOT)
        when {
            "deepseek" in lowerAddr -> return UsageProviderId.DEEPSEEK
            "moonshot" in lowerAddr || "kimi" in lowerAddr -> return UsageProviderId.KIMI
            "bigmodel.cn" in lowerAddr || "z.ai" in lowerAddr -> return UsageProviderId.GLM
            "dashscope" in lowerAddr || "aliyun" in lowerAddr || "qianwen" in lowerAddr -> return UsageProviderId.QWEN
            "openai.com" in lowerAddr -> return UsageProviderId.OPENAI
            "x.ai" in lowerAddr -> return UsageProviderId.XAI
            "googleapis.com" in lowerAddr -> return UsageProviderId.GEMINI
            "minimax" in lowerAddr -> return UsageProviderId.MINIMAX
            "hunyuan" in lowerAddr -> return UsageProviderId.HUNYUAN
        }
    }
    val combined = "$profileName $modelId".lowercase(Locale.ROOT)
    return when {
        "deepseek" in combined -> UsageProviderId.DEEPSEEK
        "kimi" in combined || "moonshot" in combined -> UsageProviderId.KIMI
        "glm" in combined || "智谱" in combined -> UsageProviderId.GLM
        "qwen" in combined || "千问" in combined || "百炼" in combined -> UsageProviderId.QWEN
        "gpt-" in combined || "openai" in combined || "chatgpt" in combined -> UsageProviderId.OPENAI
        "grok" in combined -> UsageProviderId.XAI
        "gemini" in combined -> UsageProviderId.GEMINI
        "minimax" in combined -> UsageProviderId.MINIMAX
        "hunyuan" in combined || "hy4" in combined || "混元" in combined -> UsageProviderId.HUNYUAN
        else -> UsageProviderId.CUSTOM
    }
}

internal fun usageModelDisplayName(provider: UsageProviderId, modelId: String): String {
    val clean = modelId.trim()
    if (clean.isEmpty()) return "未命名模型"
    return provider.channel?.displayNameFor(clean) ?: clean
}

// =====================================================================
// 本地用量账本（Kind.USAGE 扩展元数据 + 统计报表 + CSV 导出）
// =====================================================================

internal data class UsageEntryMeta(
    val promptTokens: Long? = null,
    val completionTokens: Long? = null,
    val totalTokens: Long? = null,
    val latencyMs: Long = 0L,
    val providerId: String = "",
    val reasoningEffort: String = "",
    val host: String = "",
)

internal fun encodeUsageMeta(meta: UsageEntryMeta): String = USAGE_META_PREFIX + JSONObject().apply {
    meta.promptTokens?.let { put("in", it) }
    meta.completionTokens?.let { put("out", it) }
    meta.totalTokens?.let { put("total", it) }
    if (meta.latencyMs > 0L) put("ms", meta.latencyMs)
    if (meta.providerId.isNotEmpty()) put("provider", meta.providerId)
    if (meta.reasoningEffort.isNotEmpty()) put("effort", meta.reasoningEffort)
    if (meta.host.isNotEmpty()) put("host", meta.host)
}.toString()

internal fun decodeUsageMeta(raw: String): UsageEntryMeta? {
    if (!raw.startsWith(USAGE_META_PREFIX)) return null
    return runCatching {
        val obj = JSONObject(raw.removePrefix(USAGE_META_PREFIX))
        fun optLongNonNeg(k: String): Long? =
            if (obj.has(k) && !obj.isNull(k)) obj.optLong(k, -1L).takeIf { it >= 0L } else null
        UsageEntryMeta(
            promptTokens = optLongNonNeg("in"),
            completionTokens = optLongNonNeg("out"),
            totalTokens = optLongNonNeg("total"),
            latencyMs = obj.optLong("ms", 0L).coerceAtLeast(0L),
            providerId = obj.optString("provider", "").trim(),
            reasoningEffort = obj.optString("effort", "").trim(),
            host = obj.optString("host", "").trim(),
        )
    }.getOrNull()
}

internal data class UsageLedgerFilter(
    val from: String,
    val to: String,
    val provider: UsageProviderId? = null,
    val modelId: String = "",
)

internal fun defaultUsageRange(days: Int, today: LocalDate = LocalDate.now()): Pair<String, String> =
    today.minusDays((days - 1).coerceAtLeast(0).toLong()).toString() to today.toString()

internal fun validateUsageRange(from: String, to: String): String? {
    val start = runCatching { LocalDate.parse(from.trim()) }.getOrNull()
        ?: return "起始日期格式无效（应为 YYYY-MM-DD）"
    val end = runCatching { LocalDate.parse(to.trim()) }.getOrNull()
        ?: return "结束日期格式无效（应为 YYYY-MM-DD）"
    if (start.isBefore(LocalDate.of(1900, 1, 1)) || end.isAfter(LocalDate.of(9998, 12, 31))) {
        return "请选择有效日期范围"
    }
    if (end.isBefore(start)) return "结束日期不能早于起始日期"
    if (end.isAfter(start.plusDays((USAGE_MAX_CUSTOM_RANGE_DAYS - 1).toLong()))) {
        return "日期范围最多选择 $USAGE_MAX_CUSTOM_RANGE_DAYS 天"
    }
    return null
}

internal data class UsageLedgerTotals(
    val calls: Int = 0,
    val tokenIn: Long = 0L,
    val tokenOut: Long = 0L,
    val totalTokens: Long = 0L,
    val legacyWithoutBreakdownCalls: Int = 0,
)

internal data class UsageDayPoint(
    val day: String,
    val calls: Int = 0,
    val tokenIn: Long = 0L,
    val tokenOut: Long = 0L,
    val totalTokens: Long = 0L,
)

internal data class UsageModelSummary(
    val provider: UsageProviderId,
    val modelId: String,
    val displayName: String,
    val calls: Int,
    val tokenIn: Long,
    val tokenOut: Long,
    val totalTokens: Long,
)

internal data class UsageCallRow(
    val id: String,
    val provider: UsageProviderId,
    val modelId: String,
    val displayName: String,
    val profileName: String,
    val operation: String,
    val reasoningEffort: String,
    val tokenIn: Long?,
    val tokenOut: Long?,
    val totalTokens: Long?,
    val latencyMs: Long,
    val createdAt: Long,
    val day: String,
)

internal data class UsageLedgerReport(
    val filter: UsageLedgerFilter,
    val totals: UsageLedgerTotals,
    val unreportedCalls: Int,
    val days: List<UsageDayPoint>,
    val models: List<UsageModelSummary>,
    val recentEntries: List<UsageCallRow>,
    val allEntries: List<UsageCallRow>,
    val catalogModels: List<Pair<UsageProviderId, String>>,
) {
    fun pageSlice(page: Int, pageSize: Int = USAGE_PAGE_SIZE): List<UsageCallRow> {
        if (allEntries.isEmpty() || page < 0) return emptyList()
        val start = page * pageSize
        if (start >= allEntries.size) return emptyList()
        return allEntries.subList(start, minOf(start + pageSize, allEntries.size))
    }
}

internal fun Snapshot.buildUsageLedgerReport(
    filter: UsageLedgerFilter,
    zone: ZoneId = ZoneId.systemDefault(),
): UsageLedgerReport {
    val startDate = LocalDate.parse(filter.from)
    val endDate = LocalDate.parse(filter.to)
    val profilesById = modelProfiles().associateBy { it.id }

    fun entryDay(entry: Entry): LocalDate? =
        runCatching { LocalDate.parse(entry.day) }.getOrNull()
            ?: if (entry.createdAt > 0L) Instant.ofEpochMilli(entry.createdAt).atZone(zone).toLocalDate() else null

    fun resolveEntryProvider(entry: Entry, meta: UsageEntryMeta?): UsageProviderId {
        meta?.providerId?.takeIf { it.isNotEmpty() }?.let { UsageProviderId.fromId(it) }?.let { return it }
        profilesById[entry.parent]?.let { prof ->
            return resolveUsageProviderId(prof.address, prof.name, prof.model)
        }
        return resolveUsageProviderId(address = "", profileName = entry.tag, modelId = entry.title)
    }

    val allUsage = get(Kind.USAGE)
    val inDateRange = mutableListOf<Triple<Entry, UsageEntryMeta?, UsageProviderId>>()
    val catalogSet = linkedSetOf<Pair<UsageProviderId, String>>()

    for (entry in allUsage) {
        val day = entryDay(entry) ?: continue
        if (day.isBefore(startDate) || day.isAfter(endDate)) continue
        val meta = decodeUsageMeta(entry.reminder)
        val provider = resolveEntryProvider(entry, meta)
        inDateRange += Triple(entry, meta, provider)
        if (entry.flag && (filter.provider == null || filter.provider == provider)) {
            catalogSet += provider to entry.title
        }
    }

    val filteredByProviderModel = inDateRange.filter { (entry, _, provider) ->
        (filter.provider == null || provider == filter.provider) &&
            (filter.modelId.isEmpty() || entry.title == filter.modelId)
    }

    val unreportedCalls = filteredByProviderModel.count { (entry, _, _) -> !entry.flag }
    val reported = filteredByProviderModel.filter { (entry, _, _) -> entry.flag }

    var calls = 0
    var sumIn = 0L
    var sumOut = 0L
    var sumTotal = 0L
    var legacyNoBreakdown = 0

    val dayMap = linkedMapOf<String, UsageDayPoint>()
    var cursor = startDate
    while (!cursor.isAfter(endDate)) {
        val key = cursor.toString()
        dayMap[key] = UsageDayPoint(day = key)
        cursor = cursor.plusDays(1)
    }

    val modelMap = linkedMapOf<Pair<UsageProviderId, String>, UsageModelSummary>()
    val rows = mutableListOf<UsageCallRow>()

    for ((entry, meta, provider) in reported) {
        val dayKey = (entryDay(entry) ?: startDate).toString()
        val rowIn = meta?.promptTokens
        val rowOut = meta?.completionTokens
        val rowTotal = meta?.totalTokens ?: entry.amount
        val hasBreakdown = rowIn != null || rowOut != null
        calls++
        sumIn += rowIn ?: 0L
        sumOut += rowOut ?: 0L
        sumTotal += rowTotal
        if (!hasBreakdown) legacyNoBreakdown++

        dayMap[dayKey]?.let { cur ->
            dayMap[dayKey] = cur.copy(
                calls = cur.calls + 1,
                tokenIn = cur.tokenIn + (rowIn ?: 0L),
                tokenOut = cur.tokenOut + (rowOut ?: 0L),
                totalTokens = cur.totalTokens + rowTotal,
            )
        }

        val modelKey = provider to entry.title
        val existingModel = modelMap[modelKey]
        modelMap[modelKey] = if (existingModel == null) {
            UsageModelSummary(
                provider = provider,
                modelId = entry.title,
                displayName = usageModelDisplayName(provider, entry.title),
                calls = 1,
                tokenIn = rowIn ?: 0L,
                tokenOut = rowOut ?: 0L,
                totalTokens = rowTotal,
            )
        } else {
            existingModel.copy(
                calls = existingModel.calls + 1,
                tokenIn = existingModel.tokenIn + (rowIn ?: 0L),
                tokenOut = existingModel.tokenOut + (rowOut ?: 0L),
                totalTokens = existingModel.totalTokens + rowTotal,
            )
        }

        rows += UsageCallRow(
            id = entry.id,
            provider = provider,
            modelId = entry.title,
            displayName = usageModelDisplayName(provider, entry.title),
            profileName = entry.tag,
            operation = entry.body,
            reasoningEffort = meta?.reasoningEffort.orEmpty(),
            tokenIn = rowIn,
            tokenOut = rowOut,
            totalTokens = rowTotal,
            latencyMs = meta?.latencyMs ?: 0L,
            createdAt = entry.createdAt,
            day = dayKey,
        )
    }

    val sortedRows = rows.sortedByDescending { it.createdAt }
    val sortedModels = modelMap.values.sortedByDescending { it.totalTokens }

    return UsageLedgerReport(
        filter = filter,
        totals = UsageLedgerTotals(
            calls = calls,
            tokenIn = sumIn,
            tokenOut = sumOut,
            totalTokens = sumTotal,
            legacyWithoutBreakdownCalls = legacyNoBreakdown,
        ),
        unreportedCalls = unreportedCalls,
        days = dayMap.values.toList(),
        models = sortedModels,
        recentEntries = sortedRows.take(USAGE_PREVIEW_SIZE),
        allEntries = sortedRows,
        catalogModels = catalogSet.sortedWith(compareBy({ it.first.ordinal }, { it.second })),
    )
}

internal data class ProviderLocal30dSummary(
    val provider: UsageProviderId,
    val configured: Boolean,
    val profileCount: Int,
    val gatewayHost: String,
    val savedModelCount: Int,
    val calls: Int,
    val tokenIn: Long,
    val tokenOut: Long,
    val totalTokens: Long,
)

internal fun Snapshot.buildProviderLocal30dSummary(
    provider: UsageProviderId,
    today: LocalDate = LocalDate.now(),
): ProviderLocal30dSummary {
    val matchingProfiles = modelProfiles().filter {
        resolveUsageProviderId(it.address, it.name, it.model) == provider
    }
    val channel = provider.channel
    val savedModels = if (channel != null) {
        val prefs = channelCatalogPrefs(channel)
        (channel.models + prefs.customModels.map { it.id }).distinct().size
    } else {
        matchingProfiles.flatMap { prof ->
            val prefs = catalogPrefs(catalogPrefsScope(null, prof.id))
            listOf(prof.model) + prefs.customModels.map { it.id }
        }.filter { it.isNotBlank() }.distinct().size
    }
    val host = matchingProfiles.firstNotNullOfOrNull { prof ->
        runCatching { java.net.URI(prof.address).host }.getOrNull()?.takeIf { it.isNotBlank() }
    }.orEmpty()
    val (from, to) = defaultUsageRange(30, today)
    val report = buildUsageLedgerReport(UsageLedgerFilter(from = from, to = to, provider = provider))
    return ProviderLocal30dSummary(
        provider = provider,
        configured = matchingProfiles.isNotEmpty(),
        profileCount = matchingProfiles.size,
        gatewayHost = host,
        savedModelCount = savedModels,
        calls = report.totals.calls,
        tokenIn = report.totals.tokenIn,
        tokenOut = report.totals.tokenOut,
        totalTokens = report.totals.totalTokens,
    )
}

private fun escapeCsvCell(raw: String): String {
    val guarded = if (raw.isNotEmpty() && raw[0] in setOf('=', '+', '-', '@', '\t', '\r')) {
        "'$raw"
    } else raw
    val needsQuotes = guarded.any { it == ',' || it == '"' || it == '\n' || it == '\r' }
    return if (needsQuotes) "\"${guarded.replace("\"", "\"\"")}\"" else guarded
}

internal fun buildUsageSummaryCsv(
    from: String,
    to: String,
    rows: List<UsageModelSummary>,
): String = buildString {
    append('\uFEFF')
    append("开始日期,结束日期,服务商,模型,调用次数,输入 Token,输出 Token,总 Token\n")
    rows.forEach { row ->
        append(
            listOf(
                from,
                to,
                row.provider.displayName,
                row.modelId,
                row.calls.toString(),
                row.tokenIn.toString(),
                row.tokenOut.toString(),
                row.totalTokens.toString(),
            ).joinToString(",", transform = ::escapeCsvCell),
        )
        append('\n')
    }
}

// =====================================================================
// 服务商额度、健康度、历史趋势与提醒规则
// =====================================================================

internal enum class QuotaStatus(val code: String, val label: String) {
    OK("ok", "已更新"),
    WARNING("warning", "部分可用"),
    ERROR("error", "刷新失败"),
    UNAUTHORIZED("unauthorized", "授权失效"),
    NOT_CONFIGURED("not_configured", "待配置");

    companion object {
        fun fromCode(code: String?): QuotaStatus =
            entries.firstOrNull { it.code == code } ?: NOT_CONFIGURED
    }
}

internal enum class QuotaSource(val code: String, val label: String) {
    OFFICIAL_API("official_api", "服务商接口"),
    LOCAL_CACHE("local_cache", "本机缓存");

    companion object {
        fun fromCode(code: String?): QuotaSource =
            entries.firstOrNull { it.code == code } ?: LOCAL_CACHE
    }
}

internal enum class QuotaHealth(val code: String) {
    NORMAL("normal"),
    WARNING("warning"),
    CRITICAL("critical"),
    ERROR("error"),
    OFFLINE("offline"),
}

internal data class MonetaryBalance(
    val currency: String,
    val available: Double? = null,
    val cash: Double? = null,
    val granted: Double? = null,
    val voucher: Double? = null,
    val kind: String? = null,
) {
    val countsAsWallet: Boolean get() = kind != "credits"

    fun toJson(): JSONObject = JSONObject().apply {
        put("currency", currency)
        available?.let { put("available", it) }
        cash?.let { put("cash", it) }
        granted?.let { put("granted", it) }
        voucher?.let { put("voucher", it) }
        kind?.let { put("kind", it) }
    }

    companion object {
        fun fromJson(obj: JSONObject): MonetaryBalance = MonetaryBalance(
            currency = obj.optString("currency", "CNY"),
            available = obj.optDoubleOrNull("available"),
            cash = obj.optDoubleOrNull("cash"),
            granted = obj.optDoubleOrNull("granted"),
            voucher = obj.optDoubleOrNull("voucher"),
            kind = obj.optString("kind", "").takeIf { it.isNotEmpty() },
        )
    }
}

internal data class QuotaWindow(
    val id: String,
    val label: String,
    val usedPercent: Double? = null,
    val remainingPercent: Double? = null,
    val used: Double? = null,
    val limit: Double? = null,
    val unit: String? = null,
    val windowMinutes: Long? = null,
    val resetAt: String? = null,
) {
    fun usedPercentResolved(): Double? {
        val raw = usedPercent
            ?: remainingPercent?.let { 100.0 - it }
            ?: if (used != null && limit != null && limit > 0.0) used / limit * 100.0 else null
        return raw?.takeIf { it.isFinite() }?.coerceIn(0.0, 100.0)
    }

    fun remainingPercentResolved(): Double? {
        val raw = remainingPercent
            ?: usedPercentResolved()?.let { 100.0 - it }
        return raw?.takeIf { it.isFinite() }?.coerceIn(0.0, 100.0)
    }

    fun periodLabel(): String? {
        if (id.startsWith("pkg-")) return null
        val mins = windowMinutes
        if (mins == 300L) return "5 小时"
        if (mins == 10080L || label.contains("每周") || label.equals("weekly", true) || id == "weekly") {
            return "每周"
        }
        if (label.contains("每月") || label.contains("月度") || label.equals("monthly", true) || id == "monthly") {
            return "每月"
        }
        if (mins != null && mins > 0L) {
            return when {
                mins % 1440L == 0L -> "${mins / 1440L} 天"
                mins % 60L == 0L -> "${mins / 60L} 小时"
                else -> "$mins 分钟"
            }
        }
        return null
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("label", label)
        usedPercent?.let { put("usedPercent", it) }
        remainingPercent?.let { put("remainingPercent", it) }
        used?.let { put("used", it) }
        limit?.let { put("limit", it) }
        unit?.let { put("unit", it) }
        windowMinutes?.let { put("windowMinutes", it) }
        resetAt?.let { put("resetAt", it) }
    }

    companion object {
        fun fromJson(obj: JSONObject): QuotaWindow = QuotaWindow(
            id = obj.optString("id", ""),
            label = obj.optString("label", "额度"),
            usedPercent = obj.optDoubleOrNull("usedPercent"),
            remainingPercent = obj.optDoubleOrNull("remainingPercent"),
            used = obj.optDoubleOrNull("used"),
            limit = obj.optDoubleOrNull("limit"),
            unit = obj.optString("unit", "").takeIf { it.isNotEmpty() },
            windowMinutes = if (obj.has("windowMinutes") && !obj.isNull("windowMinutes")) obj.optLong("windowMinutes") else null,
            resetAt = obj.optString("resetAt", "").takeIf { it.isNotEmpty() },
        )
    }
}

internal data class ProviderQuotaSnapshot(
    val provider: UsageProviderId,
    val status: QuotaStatus,
    val source: QuotaSource,
    val planName: String? = null,
    val planTier: String? = null,
    val monetaryBalances: List<MonetaryBalance> = emptyList(),
    val quotaWindows: List<QuotaWindow> = emptyList(),
    val lastUpdatedMs: Long? = null,
    val errorCode: String? = null,
    val errorMessage: String? = null,
    val retryable: Boolean = false,
    val debugNote: String? = null,
    val parserVersion: String? = null,
) {
    fun health(): QuotaHealth = classifyQuotaHealth(this)

    fun membershipBadge(): String? = quotaMembershipBadge(provider, planName, planTier, status)

    fun toJson(): JSONObject = JSONObject().apply {
        put("provider", provider.id)
        put("status", status.code)
        put("source", source.code)
        planName?.let { put("planName", it) }
        planTier?.let { put("planTier", it) }
        put("balances", JSONArray().apply { monetaryBalances.forEach { put(it.toJson()) } })
        put("windows", JSONArray().apply { quotaWindows.forEach { put(it.toJson()) } })
        lastUpdatedMs?.let { put("lastUpdatedMs", it) }
        errorCode?.let { put("errorCode", it) }
        errorMessage?.let { put("errorMessage", it) }
        put("retryable", retryable)
        debugNote?.let { put("debugNote", it) }
        parserVersion?.let { put("parserVersion", it) }
    }

    companion object {
        fun notConfigured(provider: UsageProviderId, note: String? = null): ProviderQuotaSnapshot =
            ProviderQuotaSnapshot(
                provider = provider,
                status = QuotaStatus.NOT_CONFIGURED,
                source = QuotaSource.LOCAL_CACHE,
                debugNote = note,
            )

        fun fromJson(obj: JSONObject): ProviderQuotaSnapshot? {
            val provider = UsageProviderId.fromId(obj.optString("provider", "")) ?: return null
            val balances = obj.optJSONArray("balances")?.let { arr ->
                (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let(MonetaryBalance::fromJson) }
            }.orEmpty()
            val windows = obj.optJSONArray("windows")?.let { arr ->
                (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let(QuotaWindow::fromJson) }
            }.orEmpty()
            return ProviderQuotaSnapshot(
                provider = provider,
                status = QuotaStatus.fromCode(obj.optString("status")),
                source = QuotaSource.fromCode(obj.optString("source")),
                planName = obj.optString("planName", "").takeIf { it.isNotEmpty() },
                planTier = obj.optString("planTier", "").takeIf { it.isNotEmpty() },
                monetaryBalances = balances,
                quotaWindows = windows,
                lastUpdatedMs = if (obj.has("lastUpdatedMs") && !obj.isNull("lastUpdatedMs")) obj.optLong("lastUpdatedMs") else null,
                errorCode = obj.optString("errorCode", "").takeIf { it.isNotEmpty() },
                errorMessage = obj.optString("errorMessage", "").takeIf { it.isNotEmpty() },
                retryable = obj.optBoolean("retryable", false),
                debugNote = obj.optString("debugNote", "").takeIf { it.isNotEmpty() },
                parserVersion = obj.optString("parserVersion", "").takeIf { it.isNotEmpty() },
            )
        }
    }
}

internal fun quotaMembershipBadge(
    provider: UsageProviderId,
    planName: String?,
    planTier: String?,
    status: QuotaStatus,
): String? {
    if (status == QuotaStatus.UNAUTHORIZED || status == QuotaStatus.NOT_CONFIGURED) return null
    val tiers = when (provider) {
        UsageProviderId.GLM -> mapOf(
            "lite" to "Coding Plan Lite",
            "pro" to "Coding Plan Pro",
            "max" to "Coding Plan Max",
            "ultra" to "Coding Plan Ultra",
        )
        UsageProviderId.OPENAI -> mapOf(
            "go" to "Go", "plus" to "Plus", "pro" to "Pro", "prolight" to "Pro Lite",
            "ultra" to "Ultra", "team" to "Team", "business" to "Business",
            "enterprise" to "Enterprise", "edu" to "Edu",
        )
        UsageProviderId.XAI -> mapOf(
            "supergrok" to "SuperGrok", "supergroklite" to "SuperGrok Lite",
            "supergrokheavy" to "SuperGrok Heavy", "heavy" to "SuperGrok Heavy",
            "premium" to "Premium", "premiumplus" to "Premium+", "ultra" to "Ultra",
        )
        else -> return null
    }
    for (raw in listOfNotNull(planTier, planName)) {
        val key = raw.trim().lowercase(Locale.ROOT)
            .replace("+", "plus")
            .replace(Regex("[\\s_-]+"), "")
            .replace(Regex("^(?:chatgpt|grok|glmcodingplan|codingplan)"), "")
        tiers[key]?.let { return it }
    }
    return null
}

internal fun classifyQuotaHealth(snapshot: ProviderQuotaSnapshot): QuotaHealth {
    return when (snapshot.status) {
        QuotaStatus.NOT_CONFIGURED -> QuotaHealth.OFFLINE
        QuotaStatus.UNAUTHORIZED, QuotaStatus.ERROR -> QuotaHealth.ERROR
        QuotaStatus.WARNING -> QuotaHealth.WARNING
        QuotaStatus.OK -> {
            var health = QuotaHealth.NORMAL
            fun worse(a: QuotaHealth, b: QuotaHealth): QuotaHealth =
                if (a.ordinal >= b.ordinal) a else b

            val tightest = snapshot.quotaWindows
                .mapNotNull { it.remainingPercentResolved() }
                .minOrNull()
            val qHealth = when {
                tightest != null && tightest < 10.0 -> QuotaHealth.CRITICAL
                tightest != null && tightest < 15.0 -> QuotaHealth.WARNING
                else -> QuotaHealth.NORMAL
            }
            health = worse(health, qHealth)

            for (bal in snapshot.monetaryBalances) {
                if (!bal.countsAsWallet) continue
                val available = bal.available ?: continue
                val bHealth = if (bal.currency.equals("USD", ignoreCase = true)) {
                    when {
                        available < 1.0 -> QuotaHealth.CRITICAL
                        available < 5.0 -> QuotaHealth.WARNING
                        else -> QuotaHealth.NORMAL
                    }
                } else {
                    when {
                        available < 5.0 -> QuotaHealth.CRITICAL
                        available < 20.0 -> QuotaHealth.WARNING
                        else -> QuotaHealth.NORMAL
                    }
                }
                health = worse(health, bHealth)
            }
            health
        }
    }
}

internal fun decodeQuotaSnapshots(raw: String): Map<UsageProviderId, ProviderQuotaSnapshot> {
    if (raw.isBlank()) return emptyMap()
    return runCatching {
        val obj = JSONObject(raw)
        buildMap {
            UsageProviderId.officialProviders.forEach { p ->
                obj.optJSONObject(p.id)?.let(ProviderQuotaSnapshot::fromJson)?.let { put(p, it) }
            }
        }
    }.getOrDefault(emptyMap())
}

internal fun encodeQuotaSnapshots(map: Map<UsageProviderId, ProviderQuotaSnapshot>): String =
    JSONObject().apply {
        map.forEach { (provider, snap) -> put(provider.id, snap.toJson()) }
    }.toString()

// =====================================================================
// 额度历史（最近 31 天本机采样，单主导币种统计，防过期资源包幽灵行）
// =====================================================================

internal data class QuotaHistorySample(
    val recordedAtMs: Long,
    val balances: List<MonetaryBalance> = emptyList(),
    val windows: List<QuotaWindow> = emptyList(),
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("ts", recordedAtMs)
        put("b", JSONArray().apply {
            balances.filter { it.countsAsWallet }.forEach { put(it.toJson()) }
        })
        put("w", JSONArray().apply {
            windows.forEach { put(it.toJson()) }
        })
    }

    companion object {
        fun fromJson(obj: JSONObject): QuotaHistorySample? {
            val ts = obj.optLong("ts", -1L)
            if (ts <= 0L) return null
            val b = obj.optJSONArray("b")?.let { arr ->
                (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let(MonetaryBalance::fromJson) }
            }.orEmpty()
            val w = obj.optJSONArray("w")?.let { arr ->
                (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let(QuotaWindow::fromJson) }
            }.orEmpty()
            return QuotaHistorySample(ts, b, w)
        }
    }
}

internal fun decodeQuotaHistorySamples(raw: String): List<QuotaHistorySample> {
    if (raw.isBlank()) return emptyList()
    return runCatching {
        val arr = JSONArray(raw)
        (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let(QuotaHistorySample::fromJson) }
    }.getOrDefault(emptyList())
}

internal fun appendQuotaHistorySample(
    existing: List<QuotaHistorySample>,
    sample: QuotaHistorySample,
    nowMs: Long = sample.recordedAtMs,
): List<QuotaHistorySample> {
    val cutoff = nowMs - USAGE_HISTORY_RETENTION_DAYS * 86_400_000L
    return (existing + sample)
        .filter { it.recordedAtMs >= cutoff }
        .sortedBy { it.recordedAtMs }
        .takeLast(USAGE_HISTORY_MAX_SAMPLES)
}

internal fun encodeQuotaHistorySamples(samples: List<QuotaHistorySample>): String =
    JSONArray().apply { samples.forEach { put(it.toJson()) } }.toString()

internal data class QuotaRangeSummary(
    val label: String,
    val delta: Double? = null,
    val spend: Double? = null,
    val averageDailySpend: Double? = null,
    val estimatedExhaustion: String? = null,
)

internal data class QuotaHistoryPoint(
    val recordedAtMs: Long,
    val available: Double,
    val currency: String,
)

internal data class QuotaWindowSummary(
    val windowId: String,
    val label: String,
    val remainingPercent: Double?,
    val burnPercentPerDay: Double?,
    val resetAt: String?,
    val estimatedExhaustion: String?,
)

internal data class QuotaHistoryReport(
    val provider: UsageProviderId,
    val currency: String?,
    val day: QuotaRangeSummary,
    val week: QuotaRangeSummary,
    val month: QuotaRangeSummary,
    val series: List<QuotaHistoryPoint>,
    val quotas: List<QuotaWindowSummary>,
)

private fun formatEtaDays(days: Double): String {
    if (!days.isFinite() || days < 0.0) return "无法估计"
    return when {
        days < 1.0 / 24.0 -> "不到 1 小时"
        days < 2.0 -> "${(days * 24.0).roundToLong()} 小时后"
        else -> String.format(Locale.ROOT, "%.1f 天后", days)
    }
}

internal fun buildQuotaHistoryReport(
    provider: UsageProviderId,
    samples: List<QuotaHistorySample>,
    nowMs: Long = System.currentTimeMillis(),
): QuotaHistoryReport {
    val cutoff = nowMs - USAGE_HISTORY_RETENTION_DAYS * 86_400_000L
    val ordered = samples.filter { it.recordedAtMs >= cutoff }.sortedBy { it.recordedAtMs }

    val currencyCounts = linkedMapOf<String, Int>()
    ordered.forEach { sample ->
        sample.balances.filter { it.countsAsWallet && it.available != null }.forEach { b ->
            currencyCounts[b.currency] = (currencyCounts[b.currency] ?: 0) + 1
        }
    }
    val dominantCurrency = currencyCounts.entries.maxByOrNull { it.value }?.key

    val points = if (dominantCurrency == null) emptyList() else ordered.mapNotNull { sample ->
        val bal = sample.balances.firstOrNull {
            it.countsAsWallet && it.currency == dominantCurrency && it.available != null
        } ?: return@mapNotNull null
        QuotaHistoryPoint(sample.recordedAtMs, bal.available!!, dominantCurrency)
    }
    val latestAvailable = points.lastOrNull()?.available

    fun summarizeRange(label: String, startMs: Long): QuotaRangeSummary {
        val inWindow = points.filter { it.recordedAtMs >= startMs }
        if (inWindow.size < 2) return QuotaRangeSummary(label = label)
        val first = inWindow.first()
        val last = inWindow.last()
        val spend = max(0.0, first.available - last.available)
        val elapsedDays = (last.recordedAtMs - first.recordedAtMs).toDouble() / 86_400_000.0
        val avg = if (elapsedDays >= 1.0 / 24.0) spend / elapsedDays else null
        val eta = if (avg != null && avg > 0.0 && latestAvailable != null) {
            formatEtaDays(latestAvailable / avg)
        } else null
        return QuotaRangeSummary(
            label = label,
            delta = last.available - first.available,
            spend = spend,
            averageDailySpend = avg,
            estimatedExhaustion = eta,
        )
    }

    val latestSample = ordered.lastOrNull()
    val latestWindows = latestSample?.windows.orEmpty()
    val windowSummaries = latestWindows.map { cur ->
        val series = ordered.mapNotNull { sample ->
            val rem = sample.windows.firstOrNull { it.id == cur.id }?.remainingPercentResolved() ?: return@mapNotNull null
            sample.recordedAtMs to rem
        }
        val burn = if (series.size >= 2) {
            val first = series.first()
            val last = series.last()
            val days = (last.first - first.first).toDouble() / 86_400_000.0
            if (days >= 1.0 / 24.0) max(0.0, (first.second - last.second) / days) else null
        } else null
        val rem = cur.remainingPercentResolved()
        val eta = if (burn != null && burn > 0.0 && rem != null) formatEtaDays(rem / burn) else null
        QuotaWindowSummary(
            windowId = cur.id,
            label = cur.label,
            remainingPercent = rem,
            burnPercentPerDay = burn,
            resetAt = cur.resetAt,
            estimatedExhaustion = eta,
        )
    }

    return QuotaHistoryReport(
        provider = provider,
        currency = dominantCurrency,
        day = summarizeRange("近 24 小时", nowMs - 86_400_000L),
        week = summarizeRange("近 7 天", nowMs - 7L * 86_400_000L),
        month = summarizeRange("近 30 天", nowMs - 30L * 86_400_000L),
        series = points,
        quotas = windowSummaries,
    )
}

// =====================================================================
// 提醒规则与触发评估（30 分钟规则冷却 + 60 分钟网络提醒冷却 + 最近 100 条）
// =====================================================================

internal data class QuotaAlertRule(
    val id: String,
    val provider: UsageProviderId,
    val metric: String,
    val threshold: Double,
    val cooldownMinutes: Int = 30,
    val enabled: Boolean = true,
) {
    val isSubscriptionPercent: Boolean get() = metric.startsWith("quota.")

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("provider", provider.id)
        put("metric", metric)
        put("threshold", threshold)
        put("cooldown", cooldownMinutes)
        put("enabled", enabled)
    }

    companion object {
        fun fromJson(obj: JSONObject): QuotaAlertRule? {
            val id = obj.optString("id", "").trim()
            val provider = UsageProviderId.fromId(obj.optString("provider", "")) ?: return null
            val metric = obj.optString("metric", "").trim()
            val threshold = obj.optDoubleOrNull("threshold") ?: return null
            if (id.isEmpty() || metric.isEmpty()) return null
            return QuotaAlertRule(
                id = id,
                provider = provider,
                metric = metric,
                threshold = threshold,
                cooldownMinutes = obj.optInt("cooldown", 30).coerceAtLeast(1),
                enabled = obj.optBoolean("enabled", true),
            )
        }
    }
}

internal fun defaultQuotaAlertRules(): List<QuotaAlertRule> = listOf(
    QuotaAlertRule("deepseek-balance", UsageProviderId.DEEPSEEK, "balance.available.CNY", 20.0, 30, true),
    QuotaAlertRule("deepseek-balance-usd", UsageProviderId.DEEPSEEK, "balance.available.USD", 20.0, 30, true),
    QuotaAlertRule("kimi-balance", UsageProviderId.KIMI, "balance.available.CNY", 20.0, 30, true),
    QuotaAlertRule("kimi-balance-usd", UsageProviderId.KIMI, "balance.available.USD", 20.0, 30, true),
    QuotaAlertRule("qwen-balance", UsageProviderId.QWEN, "balance.available.CNY", 20.0, 30, true),
    QuotaAlertRule("qwen-balance-usd", UsageProviderId.QWEN, "balance.available.USD", 20.0, 30, true),
    QuotaAlertRule("glm-balance", UsageProviderId.GLM, "balance.available.CNY", 20.0, 30, false),
    QuotaAlertRule("glm-balance-usd", UsageProviderId.GLM, "balance.available.USD", 20.0, 30, false),
    QuotaAlertRule("glm-weekly", UsageProviderId.GLM, "quota.weekly.remaining_percent", 10.0, 30, true),
)

internal fun decodeQuotaAlertRules(raw: String): List<QuotaAlertRule> {
    val defaults = defaultQuotaAlertRules()
    if (raw.isBlank()) return defaults
    val saved = runCatching {
        val arr = JSONArray(raw)
        (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let(QuotaAlertRule::fromJson) }
    }.getOrDefault(emptyList())
    if (saved.isEmpty()) return defaults
    val byId = saved.associateBy { it.id }
    return defaults.map { def -> byId[def.id] ?: def }
}

internal fun encodeQuotaAlertRules(rules: List<QuotaAlertRule>): String =
    JSONArray().apply { rules.forEach { put(it.toJson()) } }.toString()

internal data class QuotaAlertEvent(
    val id: String,
    val ruleId: String,
    val provider: UsageProviderId,
    val metric: String,
    val message: String,
    val createdAtMs: Long,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("ruleId", ruleId)
        put("provider", provider.id)
        put("metric", metric)
        put("message", message)
        put("ts", createdAtMs)
    }

    companion object {
        fun fromJson(obj: JSONObject): QuotaAlertEvent? {
            val id = obj.optString("id", "").trim()
            val ruleId = obj.optString("ruleId", "").trim()
            val provider = UsageProviderId.fromId(obj.optString("provider", "")) ?: return null
            val message = obj.optString("message", "").trim()
            val ts = obj.optLong("ts", -1L)
            if (id.isEmpty() || message.isEmpty() || ts <= 0L) return null
            return QuotaAlertEvent(id, ruleId, provider, obj.optString("metric", ""), message, ts)
        }
    }
}

internal fun decodeQuotaAlertEvents(raw: String): List<QuotaAlertEvent> {
    if (raw.isBlank()) return emptyList()
    return runCatching {
        val arr = JSONArray(raw)
        (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let(QuotaAlertEvent::fromJson) }
    }.getOrDefault(emptyList())
}

internal fun encodeQuotaAlertEvents(events: List<QuotaAlertEvent>): String =
    JSONArray().apply { events.take(USAGE_ALERT_EVENTS_MAX).forEach { put(it.toJson()) } }.toString()

internal fun evaluateQuotaAlerts(
    rules: List<QuotaAlertRule>,
    snapshot: ProviderQuotaSnapshot,
    recentEvents: List<QuotaAlertEvent>,
    nowMs: Long = System.currentTimeMillis(),
): List<QuotaAlertEvent> {
    if (snapshot.status == QuotaStatus.NOT_CONFIGURED || snapshot.source == QuotaSource.LOCAL_CACHE) {
        return emptyList()
    }
    val fired = mutableListOf<QuotaAlertEvent>()
    for (rule in rules) {
        if (!rule.enabled || rule.provider != snapshot.provider) continue
        val lastFired = recentEvents
            .filter { it.ruleId == rule.id }
            .maxOfOrNull { it.createdAtMs }
        if (lastFired != null && (nowMs - lastFired) < rule.cooldownMinutes * 60_000L) continue

        if (rule.metric.startsWith("balance.available.")) {
            val targetCurrency = rule.metric.removePrefix("balance.available.")
            val bal = snapshot.monetaryBalances.firstOrNull {
                it.countsAsWallet && it.currency.equals(targetCurrency, ignoreCase = true) && it.available != null
            } ?: continue
            val value = bal.available!!
            if (value < rule.threshold) {
                fired += QuotaAlertEvent(
                    id = "${rule.id}-$nowMs",
                    ruleId = rule.id,
                    provider = rule.provider,
                    metric = rule.metric,
                    message = String.format(
                        Locale.ROOT,
                        "%s 可用余额 %.2f %s，低于阈值 %.2f %s",
                        rule.provider.displayName,
                        value,
                        targetCurrency,
                        rule.threshold,
                        targetCurrency,
                    ),
                    createdAtMs = nowMs,
                )
            }
        } else if (rule.metric.startsWith("quota.")) {
            val candidates = snapshot.quotaWindows
                .filter { it.id != "credits" && !it.id.startsWith("pkg-") }
                .filter { w ->
                    when (rule.metric) {
                        "quota.weekly.remaining_percent" ->
                            w.id == "weekly" || w.label.contains("每周") || w.label.contains("week", ignoreCase = true) ||
                                (w.windowMinutes in (6L * 1440L)..(8L * 1440L))
                        else -> true
                    }
                }
                .mapNotNull { it.remainingPercentResolved() }
                .filter { it < rule.threshold }
                .minOrNull() ?: continue
            fired += QuotaAlertEvent(
                id = "${rule.id}-$nowMs",
                ruleId = rule.id,
                provider = rule.provider,
                metric = rule.metric,
                message = String.format(
                    Locale.ROOT,
                    "%s 订阅可用额度 %.2f%%，低于阈值 %.2f%%",
                    rule.provider.displayName,
                    candidates,
                    rule.threshold,
                ),
                createdAtMs = nowMs,
            )
        }
    }
    return fired
}

internal fun tryBuildNetworkAlertEvent(
    provider: UsageProviderId,
    recentEvents: List<QuotaAlertEvent>,
    nowMs: Long = System.currentTimeMillis(),
): QuotaAlertEvent? {
    val last = recentEvents
        .filter { it.ruleId == USAGE_NETWORK_NOTICE_ID }
        .maxOfOrNull { it.createdAtMs }
    if (last != null && (nowMs - last) < 60 * 60_000L) return null
    return QuotaAlertEvent(
        id = "$USAGE_NETWORK_NOTICE_ID-$nowMs",
        ruleId = USAGE_NETWORK_NOTICE_ID,
        provider = provider,
        metric = "monitor.network",
        message = "${provider.displayName} 额度自动监测暂时无法连接，请检查网络设置。自动重试已放缓。",
        createdAtMs = nowMs,
    )
}

// =====================================================================
// 自动监测与退避调度（常态 10m、偏低 5m；失败 15/30/60/120m）
// =====================================================================

internal data class QuotaMonitorState(
    val enabled: Boolean = false,
    val consecutiveFailures: Int = 0,
    val paused: Boolean = false,
    val nextRefreshMs: Long? = null,
    val networkBackoff: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("enabled", enabled)
        put("failures", consecutiveFailures)
        put("paused", paused)
        nextRefreshMs?.let { put("nextMs", it) }
        put("backoff", networkBackoff)
    }

    companion object {
        fun fromJson(obj: JSONObject): QuotaMonitorState = QuotaMonitorState(
            enabled = obj.optBoolean("enabled", false),
            consecutiveFailures = obj.optInt("failures", 0).coerceAtLeast(0),
            paused = obj.optBoolean("paused", false),
            nextRefreshMs = if (obj.has("nextMs") && !obj.isNull("nextMs")) obj.optLong("nextMs") else null,
            networkBackoff = obj.optBoolean("backoff", false),
        )
    }
}

internal fun decodeQuotaMonitors(raw: String): Map<UsageProviderId, QuotaMonitorState> {
    if (raw.isBlank()) return emptyMap()
    return runCatching {
        val obj = JSONObject(raw)
        buildMap {
            UsageProviderId.officialProviders.forEach { p ->
                obj.optJSONObject(p.id)?.let(QuotaMonitorState::fromJson)?.let { put(p, it) }
            }
        }
    }.getOrDefault(emptyMap())
}

internal fun encodeQuotaMonitors(map: Map<UsageProviderId, QuotaMonitorState>): String =
    JSONObject().apply {
        map.forEach { (p, state) -> put(p.id, state.toJson()) }
    }.toString()

internal fun computeNextMonitorAfterSuccess(
    current: QuotaMonitorState,
    health: QuotaHealth,
    nowMs: Long,
): QuotaMonitorState {
    if (!current.enabled) return current.copy(consecutiveFailures = 0, paused = false, networkBackoff = false, nextRefreshMs = null)
    val intervalMs = if (health == QuotaHealth.WARNING || health == QuotaHealth.CRITICAL) 5 * 60_000L else 10 * 60_000L
    return current.copy(
        consecutiveFailures = 0,
        paused = false,
        networkBackoff = false,
        nextRefreshMs = nowMs + intervalMs,
    )
}

internal fun computeNextMonitorAfterFailure(
    current: QuotaMonitorState,
    retryable: Boolean,
    retryAfterSecs: Long? = null,
    nowMs: Long,
): QuotaMonitorState {
    if (!retryable) {
        return current.copy(paused = true, networkBackoff = false, nextRefreshMs = null)
    }
    if (!current.enabled) {
        return current.copy(networkBackoff = true, nextRefreshMs = null)
    }
    val nextFailures = current.consecutiveFailures + 1
    val backoffMinutes = when (nextFailures) {
        1 -> 15L
        2 -> 30L
        3 -> 60L
        else -> 120L
    }
    val delayMs = maxOf(
        backoffMinutes * 60_000L,
        (retryAfterSecs ?: 0L).coerceAtMost(7200L) * 1000L,
    )
    return current.copy(
        consecutiveFailures = nextFailures,
        paused = false,
        networkBackoff = true,
        nextRefreshMs = nowMs + delayMs,
    )
}

// =====================================================================
// 共享格式化与 JSON 辅助
// =====================================================================

private val usageDateTimeFormatter = DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm", Locale.ROOT)

internal fun formatUsageNumber(value: Number?, maxFractionDigits: Int = 2): String {
    if (value == null) return "—"
    val d = value.toDouble()
    if (!d.isFinite()) return "—"
    return NumberFormat.getNumberInstance(Locale.SIMPLIFIED_CHINESE).apply {
        maximumFractionDigits = maxFractionDigits
        isGroupingUsed = true
    }.format(d)
}

// NumberFormat.getCompactNumberInstance 仅适用于 Android 13（API 33）及以上。
// 用量趋势图在 minSdk 28 上统一使用本地紧凑格式，避免低版本运行时崩溃。
internal fun formatCompactUsageNumber(value: Long): String {
    val absolute = kotlin.math.abs(value.toDouble())
    val (divisor, suffix) = when {
        absolute >= 100_000_000.0 -> 100_000_000.0 to "亿"
        absolute >= 10_000.0 -> 10_000.0 to "万"
        absolute >= 1_000.0 -> 1_000.0 to "k"
        else -> return formatUsageNumber(value, 0)
    }
    val scaled = NumberFormat.getNumberInstance(Locale.SIMPLIFIED_CHINESE).apply {
        maximumFractionDigits = 1
        minimumFractionDigits = 0
        isGroupingUsed = false
    }.format(value.toDouble() / divisor)
    return "$scaled$suffix"
}

internal fun formatUsageDateTime(epochMs: Long?, zone: ZoneId = ZoneId.systemDefault()): String {
    if (epochMs == null || epochMs <= 0L) return "—"
    return Instant.ofEpochMilli(epochMs).atZone(zone).toLocalDateTime().format(usageDateTimeFormatter)
}

internal fun formatUsageIsoDateTime(iso: String?, zone: ZoneId = ZoneId.systemDefault()): String {
    if (iso.isNullOrBlank()) return "—"
    val ms = parseIsoEpochMs(iso) ?: return iso
    return formatUsageDateTime(ms, zone)
}

internal fun parseIsoEpochMs(iso: String?): Long? {
    if (iso.isNullOrBlank()) return null
    return runCatching { Instant.parse(iso.trim()).toEpochMilli() }.getOrNull()
}

internal fun JSONObject.optDoubleOrNull(key: String): Double? {
    if (!has(key) || isNull(key)) return null
    return when (val raw = opt(key)) {
        is Number -> raw.toDouble().takeIf { it.isFinite() }
        is String -> raw.trim().replace(",", "").toDoubleOrNull()?.takeIf { it.isFinite() }
        else -> null
    }
}
