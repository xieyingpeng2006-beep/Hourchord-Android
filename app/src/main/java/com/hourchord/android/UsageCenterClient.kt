package com.hourchord.android

import java.io.IOException
import java.net.URI
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

internal data class QuotaHttpResponse(
    val status: Int,
    val body: String,
    val retryAfterSecs: Long? = null,
)

internal class QuotaTransportException(
    val code: String,
    override val message: String,
    val retryable: Boolean,
) : IOException(message)

internal interface QuotaHttpTransport {
    fun get(url: String, headers: Map<String, String> = emptyMap()): QuotaHttpResponse
}

internal class OkHttpQuotaTransport : QuotaHttpTransport {
    private val client = OkHttpClient.Builder()
        .callTimeout(20, TimeUnit.SECONDS)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .build()

    override fun get(url: String, headers: Map<String, String>): QuotaHttpResponse {
        val uri = runCatching { URI(url) }.getOrNull()
            ?: throw QuotaTransportException("INVALID_URL", "无效的官方接口地址", false)
        if (!uri.scheme.equals("https", ignoreCase = true) || uri.host !in ALLOWED_QUOTA_HOSTS) {
            throw QuotaTransportException("FORBIDDEN_HOST", "请求域名不在官方 HTTPS 白名单内", false)
        }
        val builder = Request.Builder().url(url).get()
        headers.forEach { (k, v) -> builder.header(k, v) }
        val resp = try {
            client.newCall(builder.build()).execute()
        } catch (e: IOException) {
            val isTimeout = e is java.net.SocketTimeoutException ||
                (e.message?.contains("timeout", ignoreCase = true) == true)
            throw QuotaTransportException(
                code = if (isTimeout) "TIMEOUT" else "NETWORK",
                message = if (isTimeout) "请求官方余额接口超时" else "无法连接到官方余额接口，请检查网络",
                retryable = true,
            )
        }
        return resp.use { r ->
            val retryAfter = r.header("Retry-After")?.trim()?.toLongOrNull()
            val bodyText = runCatching {
                val src = r.body?.source() ?: return@runCatching ""
                val limit = 512L * 1024L
                if (src.request(limit + 1L)) {
                    src.buffer.clone().readUtf8(limit)
                } else {
                    src.readUtf8()
                }
            }.getOrDefault("")
            QuotaHttpResponse(status = r.code, body = bodyText, retryAfterSecs = retryAfter)
        }
    }

    companion object {
        val ALLOWED_QUOTA_HOSTS = setOf(
            "api.deepseek.com",
            "api.moonshot.cn",
            "api.moonshot.ai",
            "open.bigmodel.cn",
            "api.z.ai",
            "business.aliyuncs.com",
        )
    }
}

internal data class QuotaFetchOutcome(
    val snapshot: ProviderQuotaSnapshot,
    val retryable: Boolean = false,
    val retryAfterSecs: Long? = null,
    val isNetworkIssue: Boolean = false,
)

private val sanitizeKeyRegex = Regex("(?i)(Bearer\\s+\\S+|sk-[A-Za-z0-9_-]{4,}|AccessKeySecret=[^&\\s]+|Signature=[^&\\s]+)")

internal fun sanitizeQuotaNote(raw: String): String =
    raw.replace(sanitizeKeyRegex, "[已脱敏]")
        .filter { !it.isISOControl() || it == ' ' }
        .trim()
        .take(240)

internal enum class GlmQuotaRegion(val code: String, val origin: String, val currency: String) {
    CN("cn", "https://open.bigmodel.cn", "CNY"),
    GLOBAL("global", "https://api.z.ai", "USD");

    companion object {
        fun fromAddress(address: String): GlmQuotaRegion =
            if (address.trim().lowercase(Locale.ROOT).startsWith("https://api.z.ai")) GLOBAL else CN

        fun fromCode(code: String?): GlmQuotaRegion =
            if (code.equals("global", ignoreCase = true)) GLOBAL else CN
    }
}

private fun quotaJsonNumber(raw: Any?): Double? = when (raw) {
    is Number -> raw.toDouble().takeIf { it.isFinite() }
    is String -> raw.trim().replace(",", "").toDoubleOrNull()?.takeIf { it.isFinite() }
    else -> null
}

private fun unixSecondsToIso(seconds: Double): String? {
    if (!seconds.isFinite() || seconds <= 0.0) return null
    return runCatching {
        Instant.ofEpochSecond(kotlin.math.round(seconds).toLong()).toString()
    }.getOrNull()
}

private fun unixMillisToIso(millis: Double): String? =
    unixSecondsToIso(millis / 1000.0)

private fun formatDurationLabel(minutes: Long?): String = when {
    minutes == null -> "额度"
    minutes in 290L..310L -> "5 小时"
    minutes in (6L * 1440L)..(8L * 1440L) -> "每周"
    minutes in 1L..59L -> "$minutes 分钟"
    minutes >= 60L && minutes % 1440L == 0L -> "${minutes / 1440L} 天"
    minutes >= 60L && minutes % 60L == 0L -> "${minutes / 60L} 小时"
    else -> "$minutes 分钟"
}

// FNV-1a 64 稳定哈希，确保 GLM 缺省 id 的资源包跨刷新 ID 稳定
private fun fnv1a64Hex(text: String): String {
    var hash = -0x340d631b7bdddcdbL // 0xcbf29ce484222325
    val prime = 0x00000100000001b3L
    for (b in text.toByteArray(Charsets.UTF_8)) {
        hash = hash xor (b.toLong() and 0xffL)
        hash *= prime
    }
    return java.lang.Long.toUnsignedString(hash, 16).padStart(16, '0')
}

private fun httpFailureOutcome(
    provider: UsageProviderId,
    status: Int,
    retryAfterSecs: Long?,
    nowMs: Long,
): QuotaFetchOutcome {
    val auth = status == 401 || status == 403
    val retryable = status == 429 || status >= 500
    val code = when {
        auth -> "UNAUTHORIZED"
        status == 429 -> "RATE_LIMITED"
        else -> "HTTP_ERROR"
    }
    val msg = when {
        auth -> "${provider.displayName} API Key 认证失败或无权限"
        status == 429 -> "${provider.displayName} 请求过于频繁，请稍后重试"
        else -> "${provider.displayName} 接口请求失败（HTTP $status）"
    }
    return QuotaFetchOutcome(
        snapshot = ProviderQuotaSnapshot(
            provider = provider,
            status = if (auth) QuotaStatus.UNAUTHORIZED else QuotaStatus.ERROR,
            source = QuotaSource.OFFICIAL_API,
            lastUpdatedMs = nowMs,
            errorCode = code,
            errorMessage = msg,
            retryable = retryable,
        ),
        retryable = retryable,
        retryAfterSecs = retryAfterSecs,
        isNetworkIssue = false,
    )
}

private fun transportFailureOutcome(
    provider: UsageProviderId,
    err: QuotaTransportException,
    nowMs: Long,
): QuotaFetchOutcome = QuotaFetchOutcome(
    snapshot = ProviderQuotaSnapshot(
        provider = provider,
        status = QuotaStatus.ERROR,
        source = QuotaSource.OFFICIAL_API,
        lastUpdatedMs = nowMs,
        errorCode = err.code,
        errorMessage = sanitizeQuotaNote(err.message),
        retryable = err.retryable,
    ),
    retryable = err.retryable,
    isNetworkIssue = err.retryable,
)

// =====================================================================
// DeepSeek
// =====================================================================

internal fun parseDeepSeekBalances(body: String): Result<List<MonetaryBalance>> = runCatching {
    val root = JSONObject(body)
    val infos = root.optJSONArray("balance_infos") ?: error("SCHEMA_CHANGED")
    val list = mutableListOf<MonetaryBalance>()
    for (i in 0 until infos.length()) {
        val item = infos.optJSONObject(i) ?: continue
        val currency = item.optString("currency", "CNY").ifBlank { "CNY" }
        val available = quotaJsonNumber(item.opt("total_balance"))
        val granted = quotaJsonNumber(item.opt("granted_balance"))
        val cash = quotaJsonNumber(item.opt("topped_up_balance"))
        if (available == null && granted == null && cash == null) error("SCHEMA_CHANGED")
        list += MonetaryBalance(
            currency = currency,
            available = available,
            cash = cash,
            granted = granted,
        )
    }
    list
}

// =====================================================================
// Kimi
// =====================================================================

internal fun kimiBalanceEndpoint(globalRegion: Boolean): Pair<String, String> =
    if (globalRegion) "https://api.moonshot.ai/v1/users/me/balance" to "USD"
    else "https://api.moonshot.cn/v1/users/me/balance" to "CNY"

internal fun parseKimiBalances(body: String, currency: String): Result<List<MonetaryBalance>> = runCatching {
    val root = JSONObject(body)
    if (root.has("code") && !root.isNull("code")) {
        val c = root.opt("code")
        val ok = (c is Number && c.toLong() == 0L) || (c is String && c.trim() == "0")
        if (!ok) {
            val msg = root.optString("message", "").ifBlank { root.optString("msg", "") }
                .ifBlank { "Kimi 余额接口返回错误" }
            throw IllegalStateException("PROVIDER_REJECTED:${sanitizeQuotaNote(msg)}")
        }
    }
    if (root.has("status") && root.opt("status") == false) {
        throw IllegalStateException("PROVIDER_REJECTED:Kimi 余额接口 status 不为 true")
    }
    val data = root.optJSONObject("data") ?: root
    val available = quotaJsonNumber(data.opt("available_balance"))
    val cash = quotaJsonNumber(data.opt("cash_balance"))
    val voucher = quotaJsonNumber(data.opt("voucher_balance"))
    if (available == null && cash == null && voucher == null) {
        throw IllegalStateException("SCHEMA_CHANGED")
    }
    listOf(MonetaryBalance(currency = currency, available = available, cash = cash, voucher = voucher))
}

// =====================================================================
// 智谱 GLM（钱包 / 资源包 / Coding Plan）
// =====================================================================

internal fun parseGlmWallet(body: String, region: GlmQuotaRegion): MonetaryBalance? {
    val root = runCatching { JSONObject(body) }.getOrNull() ?: return null
    if (glmBusinessError(root) != null) return null
    val data = root.optJSONObject("data") ?: root
    val available = quotaJsonNumber(data.opt("availableBalance"))
        ?: quotaJsonNumber(data.opt("available_balance"))
        ?: quotaJsonNumber(data.opt("balance"))
        ?: quotaJsonNumber(data.opt("total_balance"))
        ?: return null
    val currency = data.optString("currency", "").trim().ifEmpty { region.currency }
    val granted = quotaJsonNumber(data.opt("giveAmount")) ?: quotaJsonNumber(data.opt("grantedBalance"))
    // 禁止把 rechargeAmount（累计充值）当成现金余额：按可用余额减赠送兜底
    val cash = quotaJsonNumber(data.opt("cashBalance"))
        ?: quotaJsonNumber(data.opt("cash_balance"))
        ?: granted?.let { maxOf(0.0, available - it) }
        ?: quotaJsonNumber(data.opt("balance"))
        ?: available
    return MonetaryBalance(currency = currency, available = available, cash = cash, granted = granted)
}

internal fun parseGlmTokenPacks(body: String): Result<List<QuotaWindow>> = runCatching {
    val root = JSONObject(body)
    glmBusinessError(root)?.let { throw it }
    val rows: JSONArray = root.optJSONArray("rows")
        ?: root.optJSONObject("data")?.optJSONArray("rows")
        ?: root.optJSONArray("data")
        ?: throw IllegalStateException("SCHEMA_CHANGED")

    val windows = mutableListOf<QuotaWindow>()
    for (i in 0 until rows.length()) {
        val row = rows.optJSONObject(i) ?: continue
        if (!glmRowIsActive(row)) continue
        glmPackWindow(row)?.let { windows += it }
    }
    windows
}

private fun glmRowIsActive(row: JSONObject): Boolean {
    val display = row.optString("displayStatus", "")
    val status = row.optString("status", "")
    fun dead(text: String): Boolean {
        val lower = text.lowercase(Locale.ROOT)
        return "expir" in lower || "invalid" in lower || "disable" in lower ||
            "used_up" in lower || "used-up" in lower ||
            "失效" in text || "过期" in text || "已用完" in text
    }
    if (dead(display) || dead(status)) return false
    return display.equals("ACTIVE", ignoreCase = true) || status.equals("EFFECTIVE", ignoreCase = true)
}

private fun glmPackWindow(row: JSONObject): QuotaWindow? {
    val model = row.optString("suitableModel", "")
    val pkg = row.optString("resourcePackageName", "")
    val consume = row.optString("consumeType", "")
    val label = pkg.trim().ifEmpty { model.trim().ifEmpty { "资源包" } }
    val limit = quotaJsonNumber(row.opt("tokensMagnitude"))?.takeIf { it > 0.0 }
    val remaining = quotaJsonNumber(row.opt("availableBalance")) ?: quotaJsonNumber(row.opt("tokenBalance"))
    val used = if (remaining != null && limit != null) maxOf(0.0, limit - remaining) else null
    val remPct = if (remaining != null && limit != null && limit > 0.0) (remaining / limit * 100.0).coerceIn(0.0, 100.0) else null
    val usedPct = remPct?.let { (100.0 - it).coerceIn(0.0, 100.0) }
    val unit = when {
        consume.trim().equals("TIMES", ignoreCase = true) -> "times"
        consume.trim().equals("TOKENS", ignoreCase = true) -> "tokens"
        else -> null
    }
    val rowIdStr = if (row.has("id") && !row.isNull("id")) {
        val raw = row.opt("id")
        when (raw) {
            is Number -> raw.toLong().toString()
            is String -> raw.trim().takeIf { it.isNotEmpty() }
            else -> null
        }
    } else null
    val expiryStr = listOf("expirationTime", "packageExpirationTime").firstNotNullOfOrNull { f ->
        if (row.has(f) && !row.isNull(f)) row.opt(f)?.toString()?.trim()?.takeIf { it.isNotEmpty() } else null
    }.orEmpty()
    val id = if (rowIdStr != null) "pack-$rowIdStr" else "pack-${fnv1a64Hex("$label|$model|$expiryStr|$consume")}"

    val expIso = quotaJsonNumber(row.opt("expirationTime"))?.let { n ->
        if (n > 1_000_000_000_000.0) unixMillisToIso(n) else if (n > 1_000_000_000.0) unixSecondsToIso(n) else null
    } ?: row.optString("expirationTime", "").trim().takeIf { it.isNotEmpty() }?.let { txt ->
        runCatching {
            LocalDateTime.parse(txt, DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
                .atOffset(ZoneOffset.UTC).toInstant().toString()
        }.getOrDefault(txt)
    }

    return QuotaWindow(
        id = id,
        label = sanitizeQuotaNote(label),
        usedPercent = usedPct,
        remainingPercent = remPct,
        used = used,
        limit = limit,
        unit = unit,
        windowMinutes = null,
        resetAt = expIso,
    )
}

internal data class GlmParsedQuota(
    val level: String?,
    val windows: List<QuotaWindow>,
)

internal fun parseGlmQuota(body: String): Result<GlmParsedQuota> = runCatching {
    val root = JSONObject(body)
    glmBusinessError(root)?.let { throw it }
    val data = root.optJSONObject("data") ?: root
    val level = data.optString("level", "").trim().takeIf { it.isNotEmpty() }
    val limits = data.optJSONArray("limits")
    if (limits != null) {
        val windows = mutableListOf<QuotaWindow>()
        for (i in 0 until limits.length()) {
            val item = limits.optJSONObject(i) ?: continue
            glmLimitWindow(item)?.let { windows += it }
        }
        return@runCatching GlmParsedQuota(level, windows)
    }
    val legacyWindows = mutableListOf<QuotaWindow>()
    quotaJsonNumber(data.opt("fiveHourPercent"))?.let { used ->
        legacyWindows += QuotaWindow("tokens-5h", "5 小时", used.coerceIn(0.0, 100.0), (100.0 - used).coerceIn(0.0, 100.0), windowMinutes = 300L)
    }
    quotaJsonNumber(data.opt("weeklyPercent"))?.let { used ->
        legacyWindows += QuotaWindow("weekly", "每周", used.coerceIn(0.0, 100.0), (100.0 - used).coerceIn(0.0, 100.0), windowMinutes = 10080L)
    }
    quotaJsonNumber(data.opt("monthlyMCPUsage"))?.let { used ->
        legacyWindows += QuotaWindow("mcp", "MCP", used.coerceIn(0.0, 100.0), (100.0 - used).coerceIn(0.0, 100.0))
    }
    if (legacyWindows.isEmpty() && level == null) throw IllegalStateException("SCHEMA_CHANGED")
    GlmParsedQuota(level, legacyWindows)
}

private fun glmLimitWindow(item: JSONObject): QuotaWindow? {
    val kind = item.optString("type", "")
    val unit = if (item.has("unit") && !item.isNull("unit")) item.optLong("unit", -1L).takeIf { it >= 0 } else null
    val number = if (item.has("number") && !item.isNull("number")) item.optLong("number", -1L).takeIf { it >= 0 } else null
    val ratio = run {
        val cur = quotaJsonNumber(item.opt("currentValue"))
        val total = quotaJsonNumber(item.opt("usage"))?.takeIf { it > 0.0 }
        if (cur != null && total != null) (cur / total * 100.0) else null
    }
    val used = (quotaJsonNumber(item.opt("percentage")) ?: ratio ?: return null).coerceIn(0.0, 100.0)
    val reset = quotaJsonNumber(item.opt("nextResetTime"))?.let(::unixMillisToIso)
    val (id, label, mins) = when {
        (kind == "TOKENS_LIMIT" || kind == "CREDIT_LIMIT") && unit == 3L && number == 5L -> Triple("tokens-5h", "5 小时", 300L)
        (kind == "TOKENS_LIMIT" || kind == "CREDIT_LIMIT") && unit == 6L && number == 1L -> Triple("weekly", "每周", 10080L)
        kind == "TIME_LIMIT" -> Triple("mcp", "MCP", null)
        else -> {
            val mins = if (number != null) when (unit) {
                3L -> number * 60L
                6L -> number * 10080L
                else -> null
            } else null
            Triple("limit-$kind-${unit ?: 0}-${number ?: 0}", formatDurationLabel(mins), mins)
        }
    }
    return QuotaWindow(
        id = id,
        label = label,
        usedPercent = used,
        remainingPercent = (100.0 - used).coerceIn(0.0, 100.0),
        windowMinutes = mins,
        resetAt = reset,
    )
}

private fun glmBusinessError(root: JSONObject): QuotaTransportException? {
    val success = if (root.has("success") && !root.isNull("success")) root.optBoolean("success", true) else null
    val code = if (root.has("code") && !root.isNull("code")) quotaJsonNumber(root.opt("code"))?.toLong() else null
    val failed = success == false || (code != null && code != 0L && code != 200L)
    if (!failed || root.optJSONObject("data")?.has("limits") == true || root.has("rows")) return null
    val msg = root.optString("msg", "").ifBlank { root.optString("message", "") }.ifBlank { "GLM 额度接口返回错误" }
    val lower = msg.lowercase(Locale.ROOT)
    return when {
        code in setOf(401L, 403L, 1001L) || "unauthorized" in lower || "invalid api" in lower ->
            QuotaTransportException("UNAUTHORIZED", "GLM 认证失败", false)
        "coding plan" in lower || "不存在" in msg ->
            QuotaTransportException("NO_CODING_PLAN", "当前 Key 没有 Coding Plan", false)
        else ->
            QuotaTransportException("PROVIDER_REJECTED", "GLM 额度接口返回错误", false)
    }
}

// =====================================================================
// 千问Qwen & 阿里云费用中心（RPC v1 HMAC-SHA1）
// =====================================================================

private val aliyunNonceCounter = AtomicLong(1L)

internal fun aliyunPercentEncode(raw: String): String {
    val out = StringBuilder()
    for (byte in raw.toByteArray(Charsets.UTF_8)) {
        val u = byte.toInt() and 0xFF
        val isUnreserved = u in 'A'.code..'Z'.code || u in 'a'.code..'z'.code ||
            u in '0'.code..'9'.code || u == '-'.code || u == '_'.code || u == '.'.code || u == '~'.code
        if (isUnreserved) {
            out.append(u.toChar())
        } else {
            out.append('%')
            out.append("0123456789ABCDEF"[u ushr 4])
            out.append("0123456789ABCDEF"[u and 0x0F])
        }
    }
    return out.toString()
}

internal fun aliyunSignedQuery(
    method: String,
    params: List<Pair<String, String>>,
    accessKeySecret: String,
): String {
    val sorted = params.sortedWith(compareBy({ it.first }, { it.second }))
    val canonical = sorted.joinToString("&") { (k, v) -> "${aliyunPercentEncode(k)}=${aliyunPercentEncode(v)}" }
    val stringToSign = "${aliyunPercentEncode(method)}&${aliyunPercentEncode("/")}&${aliyunPercentEncode(canonical)}"
    val mac = Mac.getInstance("HmacSHA1").apply {
        init(SecretKeySpec("$accessKeySecret&".toByteArray(Charsets.UTF_8), "HmacSHA1"))
    }
    val signature = Base64.getEncoder().encodeToString(mac.doFinal(stringToSign.toByteArray(Charsets.UTF_8)))
    return "$canonical&Signature=${aliyunPercentEncode(signature)}"
}

internal fun aliyunSignedUrl(
    action: String,
    extra: List<Pair<String, String>>,
    accessKeyId: String,
    accessKeySecret: String,
): String {
    val nonce = "${java.lang.Long.toHexString(System.nanoTime())}${java.lang.Long.toHexString(aliyunNonceCounter.getAndIncrement())}"
    val timestamp = Instant.now().let {
        DateTimeFormatter.ISO_INSTANT.format(Instant.ofEpochSecond(it.epochSecond))
    }
    val params = buildList {
        add("AccessKeyId" to accessKeyId)
        add("Action" to action)
        add("Format" to "JSON")
        add("SignatureMethod" to "HMAC-SHA1")
        add("SignatureNonce" to nonce)
        add("SignatureVersion" to "1.0")
        add("Timestamp" to timestamp)
        add("Version" to "2017-12-14")
        addAll(extra)
    }
    return "https://business.aliyuncs.com/?${aliyunSignedQuery("GET", params, accessKeySecret)}"
}

internal fun parseAliyunAccountBalance(body: String): Result<MonetaryBalance> = runCatching {
    val root = JSONObject(body)
    aliyunBusinessError(root)?.let { throw it }
    val data = root.optJSONObject("Data") ?: throw IllegalStateException("SCHEMA_CHANGED")
    val available = quotaJsonNumber(data.opt("AvailableAmount")) ?: throw IllegalStateException("SCHEMA_CHANGED")
    val cash = quotaJsonNumber(data.opt("AvailableCashAmount"))
    val currency = data.optString("Currency", "CNY").ifBlank { "CNY" }
    MonetaryBalance(currency = currency, available = available, cash = cash)
}

internal data class AliyunPackagePage(
    val windows: List<QuotaWindow>,
    val rowCount: Int,
    val total: Int?,
)

internal fun parseAliyunPackages(body: String): Result<AliyunPackagePage> = runCatching {
    val root = JSONObject(body)
    aliyunBusinessError(root)?.let { throw it }
    val data = root.optJSONObject("Data") ?: throw IllegalStateException("SCHEMA_CHANGED")
    val instancesContainer = data.optJSONObject("Instances") ?: data.optJSONObject("instances")
    val rawList = instancesContainer?.opt("Instance") ?: instancesContainer?.opt("instance") ?: data.opt("Instances")
    val rows: List<JSONObject> = when (rawList) {
        is JSONArray -> (0 until rawList.length()).mapNotNull { rawList.optJSONObject(it) }
        is JSONObject -> listOf(rawList)
        else -> emptyList()
    }
    val total = if (data.has("TotalCount") && !data.isNull("TotalCount")) {
        quotaJsonNumber(data.opt("TotalCount"))?.toInt()
    } else if (root.has("Total") && !root.isNull("Total")) {
        quotaJsonNumber(root.opt("Total"))?.toInt()
    } else null

    val windows = rows.filter { row ->
        val status = row.optString("Status", "")
        val availableOk = status.isEmpty() || status.equals("Available", ignoreCase = true)
        val combined = listOf("Remark", "PackageType", "CommodityCode", "InstanceId")
            .joinToString(" ") { row.optString(it, "") }
            .lowercase(Locale.ROOT)
        val isBailian = listOf("sfm", "dashscope", "bailian", "qwen", "codingplan", "百炼", "通义").any { it in combined }
        availableOk && isBailian
    }.mapNotNull { row ->
        val rem = quotaJsonNumber(row.opt("RemainingAmount")) ?: return@mapNotNull null
        val totalAmt = quotaJsonNumber(row.opt("TotalAmount"))?.takeIf { it > 0.0 } ?: return@mapNotNull null
        val id = row.optString("InstanceId", "").trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        fun normUnit(field: String): String? {
            val u = row.optString(field, "").trim()
            if (u.isEmpty()) return null
            return when (u.lowercase(Locale.ROOT)) {
                "token", "tokens" -> "tokens"
                "time", "times", "次" -> "times"
                else -> sanitizeQuotaNote(u.take(24))
            }
        }
        val uTotal = normUnit("TotalAmountUnit")
        val uRem = normUnit("RemainingAmountUnit")
        if (uTotal != null && uRem != null && !uTotal.equals(uRem, ignoreCase = true)) return@mapNotNull null
        val unit = uTotal ?: uRem
        val used = (totalAmt - rem).coerceIn(0.0, totalAmt)
        val usedPct = (used / totalAmt * 100.0).coerceIn(0.0, 100.0)
        val label = row.optString("Remark", "").trim()
            .ifEmpty { row.optString("PackageType", "").trim() }
            .ifEmpty { "百炼资源包" }
        QuotaWindow(
            id = "pkg-$id",
            label = sanitizeQuotaNote(label),
            usedPercent = usedPct,
            remainingPercent = (100.0 - usedPct).coerceIn(0.0, 100.0),
            used = used,
            limit = totalAmt,
            unit = unit,
            resetAt = row.optString("ExpiryTime", "").trim().takeIf { it.isNotEmpty() },
        )
    }

    AliyunPackagePage(windows = windows, rowCount = rows.size, total = total)
}

private fun aliyunBusinessError(root: JSONObject): QuotaTransportException? {
    val success = if (root.has("Success") && !root.isNull("Success")) root.optBoolean("Success", true) else true
    val code = root.optString("Code", "").trim()
    val codeOk = code.isEmpty() || code in setOf("0", "200", "Success", "success", "OK", "ok")
    if (success && codeOk) return null
    val lower = code.lowercase(Locale.ROOT)
    if (lower == "invalidaccesskeyid.accesspolicydenied" || lower == "accesskeyid.accesspolicydenied") {
        return QuotaTransportException(
            "ACCESS_KEY_NETWORK_DENIED",
            "阿里云网络访问策略拦截了账单 AccessKey。请在 RAM 核对该 AccessKey 和账号的 IP 白名单后重试。",
            false,
        )
    }
    val auth = "accesskey" in lower || "signature" in lower || "forbidden" in lower ||
        "unauthorized" in lower || "notauthorized" in lower || "nopermission" in lower
    return QuotaTransportException(
        if (auth) "UNAUTHORIZED" else "PROVIDER_REJECTED",
        if (auth) "阿里云费用中心认证失败" else "费用中心拒绝了余额查询",
        false,
    )
}

// =====================================================================
// UsageCenterClient：统一按服务商直查官方余额与额度
// =====================================================================

internal class UsageCenterClient(
    private val transport: QuotaHttpTransport = OkHttpQuotaTransport(),
) {
    fun fetchDeepSeek(apiKey: String?, nowMs: Long = System.currentTimeMillis()): QuotaFetchOutcome {
        val key = apiKey?.trim().orEmpty()
        if (key.isEmpty()) return QuotaFetchOutcome(ProviderQuotaSnapshot.notConfigured(UsageProviderId.DEEPSEEK))
        val resp = try {
            transport.get(
                url = "https://api.deepseek.com/user/balance",
                headers = mapOf("Authorization" to "Bearer $key", "Accept" to "application/json"),
            )
        } catch (e: QuotaTransportException) {
            return transportFailureOutcome(UsageProviderId.DEEPSEEK, e, nowMs)
        }
        if (resp.status !in 200..299) {
            return httpFailureOutcome(UsageProviderId.DEEPSEEK, resp.status, resp.retryAfterSecs, nowMs)
        }
        val parsed = parseDeepSeekBalances(resp.body)
        return parsed.fold(
            onSuccess = { balances ->
                QuotaFetchOutcome(
                    ProviderQuotaSnapshot(
                        provider = UsageProviderId.DEEPSEEK,
                        status = QuotaStatus.OK,
                        source = QuotaSource.OFFICIAL_API,
                        monetaryBalances = balances,
                        lastUpdatedMs = nowMs,
                        parserVersion = "deepseek-balance-v1",
                    ),
                )
            },
            onFailure = {
                QuotaFetchOutcome(
                    ProviderQuotaSnapshot(
                        provider = UsageProviderId.DEEPSEEK,
                        status = QuotaStatus.ERROR,
                        source = QuotaSource.OFFICIAL_API,
                        lastUpdatedMs = nowMs,
                        errorCode = "SCHEMA_CHANGED",
                        errorMessage = "DeepSeek 余额响应无法识别，已暂停自动刷新",
                        debugNote = sanitizeQuotaNote(resp.body),
                    ),
                    retryable = false,
                )
            },
        )
    }

    fun fetchKimi(
        apiKey: String?,
        globalRegion: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ): QuotaFetchOutcome {
        val key = apiKey?.trim().orEmpty()
        if (key.isEmpty()) return QuotaFetchOutcome(ProviderQuotaSnapshot.notConfigured(UsageProviderId.KIMI))
        val (url, currency) = kimiBalanceEndpoint(globalRegion)
        val resp = try {
            transport.get(url, mapOf("Authorization" to "Bearer $key", "Accept" to "application/json"))
        } catch (e: QuotaTransportException) {
            return transportFailureOutcome(UsageProviderId.KIMI, e, nowMs)
        }
        if (resp.status !in 200..299) {
            return httpFailureOutcome(UsageProviderId.KIMI, resp.status, resp.retryAfterSecs, nowMs)
        }
        val parsed = parseKimiBalances(resp.body, currency)
        return parsed.fold(
            onSuccess = { balances ->
                QuotaFetchOutcome(
                    ProviderQuotaSnapshot(
                        provider = UsageProviderId.KIMI,
                        status = QuotaStatus.OK,
                        source = QuotaSource.OFFICIAL_API,
                        monetaryBalances = balances,
                        lastUpdatedMs = nowMs,
                        parserVersion = "kimi-balance-v1",
                    ),
                )
            },
            onFailure = { err ->
                val raw = err.message.orEmpty()
                val rejected = raw.startsWith("PROVIDER_REJECTED:")
                QuotaFetchOutcome(
                    ProviderQuotaSnapshot(
                        provider = UsageProviderId.KIMI,
                        status = QuotaStatus.ERROR,
                        source = QuotaSource.OFFICIAL_API,
                        lastUpdatedMs = nowMs,
                        errorCode = if (rejected) "PROVIDER_REJECTED" else "SCHEMA_CHANGED",
                        errorMessage = if (rejected) raw.removePrefix("PROVIDER_REJECTED:") else "Kimi 余额响应无法识别，已暂停自动刷新",
                        debugNote = sanitizeQuotaNote(resp.body),
                    ),
                    retryable = false,
                )
            },
        )
    }

    fun fetchGlm(
        standardKey: Pair<GlmQuotaRegion, String>?,
        codingKey: Pair<GlmQuotaRegion, String>?,
        nowMs: Long = System.currentTimeMillis(),
    ): QuotaFetchOutcome {
        val std = standardKey?.takeIf { it.second.isNotBlank() }
        val coding = codingKey?.takeIf { it.second.isNotBlank() }
        if (std == null && coding == null) {
            return QuotaFetchOutcome(ProviderQuotaSnapshot.notConfigured(UsageProviderId.GLM))
        }
        val balances = mutableListOf<MonetaryBalance>()
        val windows = mutableListOf<QuotaWindow>()
        var plan: String? = null
        val notes = mutableListOf<String>()
        var success = false
        var unauthorized = false
        var schema = false
        var retryableHttp = false
        var firstHttpStatus: Int? = null

        fun recordFailure(label: String, status: Int?, err: QuotaTransportException?) {
            if (err != null) {
                notes += "$label ${sanitizeQuotaNote(err.message)}"
                if (err.code == "UNAUTHORIZED") unauthorized = true
                if (err.retryable) retryableHttp = true
            } else if (status != null) {
                if (status == 401 || status == 403) unauthorized = true
                else {
                    if (firstHttpStatus == null) firstHttpStatus = status
                    if (status == 429 || status >= 500) retryableHttp = true
                    notes += "$label 请求失败（HTTP $status）"
                }
            }
        }

        if (std != null) {
            val (region, key) = std
            val headers = mapOf("Authorization" to key, "Accept" to "application/json")
            try {
                val r = transport.get("${region.origin}/api/biz/account/query-customer-account-report", headers)
                if (r.status in 200..299) {
                    val wallet = parseGlmWallet(r.body, region)
                    if (wallet != null) {
                        balances += wallet
                        success = true
                    } else {
                        val bErr = runCatching { glmBusinessError(JSONObject(r.body)) }.getOrNull()
                        if (bErr != null) recordFailure("普通 API", null, bErr) else schema = true
                    }
                } else recordFailure("普通 API", r.status, null)
            } catch (e: QuotaTransportException) {
                recordFailure("普通 API", null, e)
            }

            try {
                val r = transport.get("${region.origin}/api/biz/tokenAccounts/list/my", headers)
                if (r.status in 200..299) {
                    parseGlmTokenPacks(r.body).fold(
                        onSuccess = { list ->
                            windows += list
                            success = true
                        },
                        onFailure = { e ->
                            if (e is QuotaTransportException) recordFailure("资源包", null, e) else schema = true
                        },
                    )
                } else recordFailure("资源包", r.status, null)
            } catch (e: QuotaTransportException) {
                recordFailure("资源包", null, e)
            }
        }

        val quotaCred = coding ?: std
        val quotaLabel = if (coding != null) "Coding Plan" else "普通 API 的 Coding Plan"
        if (quotaCred != null) {
            val (region, key) = quotaCred
            val headers = mapOf("Authorization" to key, "Accept" to "application/json")
            try {
                val r = transport.get("${region.origin}/api/monitor/usage/quota/limit", headers)
                if (r.status in 200..299) {
                    parseGlmQuota(r.body).fold(
                        onSuccess = { q ->
                            if (q.level != null) plan = q.level
                            windows += q.windows
                            success = true
                        },
                        onFailure = { e ->
                            if (e is QuotaTransportException) {
                                if (e.code == "NO_CODING_PLAN") notes += e.message
                                else recordFailure(quotaLabel, null, e)
                            } else schema = true
                        },
                    )
                } else recordFailure(quotaLabel, r.status, null)
            } catch (e: QuotaTransportException) {
                recordFailure(quotaLabel, null, e)
            }
        }

        if (success) {
            return QuotaFetchOutcome(
                ProviderQuotaSnapshot(
                    provider = UsageProviderId.GLM,
                    status = QuotaStatus.OK,
                    source = QuotaSource.OFFICIAL_API,
                    planName = plan,
                    planTier = plan,
                    monetaryBalances = balances,
                    quotaWindows = windows,
                    lastUpdatedMs = nowMs,
                    debugNote = notes.distinct().joinToString("；").takeIf { it.isNotEmpty() },
                    parserVersion = "glm-quota-v3",
                ),
            )
        }
        if (schema && !unauthorized && firstHttpStatus == null) {
            return QuotaFetchOutcome(
                ProviderQuotaSnapshot(
                    provider = UsageProviderId.GLM,
                    status = QuotaStatus.ERROR,
                    source = QuotaSource.OFFICIAL_API,
                    lastUpdatedMs = nowMs,
                    errorCode = "SCHEMA_CHANGED",
                    errorMessage = "GLM 额度响应无法识别，已暂停自动刷新",
                ),
                retryable = false,
            )
        }
        if (unauthorized && firstHttpStatus == null) {
            return QuotaFetchOutcome(
                ProviderQuotaSnapshot(
                    provider = UsageProviderId.GLM,
                    status = QuotaStatus.UNAUTHORIZED,
                    source = QuotaSource.OFFICIAL_API,
                    lastUpdatedMs = nowMs,
                    errorCode = "UNAUTHORIZED",
                    errorMessage = notes.distinct().joinToString("；").ifEmpty { "GLM 认证失败" },
                ),
                retryable = false,
            )
        }
        return QuotaFetchOutcome(
            ProviderQuotaSnapshot(
                provider = UsageProviderId.GLM,
                status = if (retryableHttp) QuotaStatus.ERROR else QuotaStatus.WARNING,
                source = QuotaSource.OFFICIAL_API,
                lastUpdatedMs = nowMs,
                errorCode = if (retryableHttp) "HTTP_ERROR" else "NO_DATA",
                errorMessage = notes.distinct().joinToString("；").ifEmpty { "GLM 暂时没有可用的钱包或 Coding Plan 数据" },
                retryable = retryableHttp,
            ),
            retryable = retryableHttp,
            isNetworkIssue = retryableHttp,
        )
    }

    fun fetchQwen(
        modelApiKey: String?,
        accessKeyId: String?,
        accessKeySecret: String?,
        nowMs: Long = System.currentTimeMillis(),
    ): QuotaFetchOutcome {
        val apiKey = modelApiKey?.trim().orEmpty()
        val akId = accessKeyId?.trim().orEmpty()
        val akSecret = accessKeySecret?.trim().orEmpty()
        if (apiKey.isEmpty() && akId.isEmpty() && akSecret.isEmpty()) {
            return QuotaFetchOutcome(ProviderQuotaSnapshot.notConfigured(UsageProviderId.QWEN))
        }
        if ((akId.isNotEmpty()) != (akSecret.isNotEmpty())) {
            return QuotaFetchOutcome(
                ProviderQuotaSnapshot(
                    provider = UsageProviderId.QWEN,
                    status = QuotaStatus.WARNING,
                    source = QuotaSource.OFFICIAL_API,
                    lastUpdatedMs = nowMs,
                    errorCode = "ACCOUNT_INCOMPLETE",
                    errorMessage = "阿里云 AccessKey ID 和 Secret 需要成对保存。",
                ),
            )
        }
        if (akId.isEmpty()) {
            val isTokenPlan = apiKey.startsWith("sk-sp-")
            val msg = when {
                isTokenPlan -> "当前为 Token Plan 专属 Key（sk-sp-）。套餐 Credits 无公开余额接口，账户余额需在凭据管理保存阿里云 AccessKey。"
                apiKey.startsWith("sk-ws-") -> "已保存按量付费 Key（sk-ws-）。请在「凭据管理」保存同一阿里云账户的 AccessKey 以查询余额与百炼资源包。"
                else -> "已保存千问模型 Key。请在「凭据管理」保存同一阿里云账户的 AccessKey 以查询余额与百炼资源包。"
            }
            return QuotaFetchOutcome(
                ProviderQuotaSnapshot(
                    provider = UsageProviderId.QWEN,
                    status = QuotaStatus.WARNING,
                    source = QuotaSource.OFFICIAL_API,
                    lastUpdatedMs = nowMs,
                    errorCode = if (isTokenPlan) "TOKEN_PLAN_UNAVAILABLE" else "ACCOUNT_KEY_REQUIRED",
                    errorMessage = msg,
                ),
            )
        }

        val balances = mutableListOf<MonetaryBalance>()
        val windows = mutableListOf<QuotaWindow>()
        val notes = mutableListOf<String>()

        val balUrl = aliyunSignedUrl("QueryAccountBalance", emptyList(), akId, akSecret)
        val balResp = try {
            transport.get(balUrl, mapOf("Accept" to "application/json"))
        } catch (e: QuotaTransportException) {
            return transportFailureOutcome(UsageProviderId.QWEN, e, nowMs)
        }
        if (balResp.status !in 200..299) {
            val code = runCatching { JSONObject(balResp.body).optString("Code", "") }.getOrDefault("")
            if (code.equals("InvalidAccessKeyId.AccessPolicyDenied", true) || code.equals("AccessKeyId.AccessPolicyDenied", true)) {
                return QuotaFetchOutcome(
                    ProviderQuotaSnapshot(
                        provider = UsageProviderId.QWEN,
                        status = QuotaStatus.UNAUTHORIZED,
                        source = QuotaSource.OFFICIAL_API,
                        lastUpdatedMs = nowMs,
                        errorCode = "ACCESS_KEY_NETWORK_DENIED",
                        errorMessage = "阿里云网络访问策略拦截了账单 AccessKey。请在 RAM 核对该 AccessKey 和账号的 IP 白名单后重试。",
                    ),
                    retryable = false,
                )
            }
            return httpFailureOutcome(UsageProviderId.QWEN, balResp.status, balResp.retryAfterSecs, nowMs)
        }
        parseAliyunAccountBalance(balResp.body).fold(
            onSuccess = { balances += it },
            onFailure = { e ->
                val ex = e as? QuotaTransportException
                return QuotaFetchOutcome(
                    ProviderQuotaSnapshot(
                        provider = UsageProviderId.QWEN,
                        status = if (ex?.code in setOf("UNAUTHORIZED", "ACCESS_KEY_NETWORK_DENIED")) QuotaStatus.UNAUTHORIZED else QuotaStatus.ERROR,
                        source = QuotaSource.OFFICIAL_API,
                        lastUpdatedMs = nowMs,
                        errorCode = ex?.code ?: "SCHEMA_CHANGED",
                        errorMessage = ex?.message ?: "Qwen 余额响应无法识别，已暂停自动刷新",
                    ),
                    retryable = false,
                )
            },
        )

        val seenPkg = hashSetOf<String>()
        var scanned = 0
        for (page in 1..6) {
            val pkgUrl = aliyunSignedUrl(
                "QueryResourcePackageInstances",
                listOf("PageNum" to page.toString(), "PageSize" to "100"),
                akId,
                akSecret,
            )
            val resp = try {
                transport.get(pkgUrl, mapOf("Accept" to "application/json"))
            } catch (_: QuotaTransportException) {
                notes += "百炼资源包暂时查不到，请检查费用中心资源包查询权限。"
                break
            }
            if (resp.status !in 200..299) {
                notes += "百炼资源包暂时查不到，请检查费用中心资源包查询权限。"
                break
            }
            val parsed = parseAliyunPackages(resp.body).getOrNull()
            if (parsed == null) {
                notes += "百炼资源包暂时查不到，请检查费用中心资源包查询权限。"
                break
            }
            scanned += parsed.rowCount
            parsed.windows.filter { seenPkg.add(it.id) }.forEach { windows += it }
            val done = parsed.total?.let { scanned >= it } ?: (parsed.rowCount < 100)
            if (done || parsed.rowCount == 0) break
            if (page == 6) notes += "百炼资源包分页未读取完整，请在百炼控制台查看。"
        }

        notes += if (apiKey.startsWith("sk-sp-")) {
            "账户余额来自阿里云费用中心。Token Plan 的 Credits 仍无公开查询接口。"
        } else {
            "账户余额来自阿里云费用中心。"
        }

        return QuotaFetchOutcome(
            ProviderQuotaSnapshot(
                provider = UsageProviderId.QWEN,
                status = QuotaStatus.OK,
                source = QuotaSource.OFFICIAL_API,
                monetaryBalances = balances,
                quotaWindows = windows,
                lastUpdatedMs = nowMs,
                debugNote = notes.joinToString(" "),
                parserVersion = "qwen-balance-v3",
            ),
        )
    }
}
