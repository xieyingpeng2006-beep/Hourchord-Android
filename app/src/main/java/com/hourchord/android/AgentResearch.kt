package com.hourchord.android

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * DeepSeek 官方服务端联网研究（deepseek_web_search / deepseek_read_url）协议助手。
 * 移植自 Windows 工作台 agentResearch.ts 与 deepseek.rs 的 ResearchOptions：
 * - 仅官方 DeepSeek 渠道的 deepseek-flash 支持；
 * - 服务端工具替换本轮本地 function tools，声明时不得设置 tool_choice，并附 safety_check high；
 * - 响应 message.server_tool_calls / annotations 原样保存，下一轮启用时随历史 assistant 消息回传；
 * - 引用来源解析与桌面端 researchReferences 同序（annotations 优先）、同过滤、同上限。
 * URL 解析复用 OkHttp HttpUrl（纯 JVM 可单测），规范化语义接近桌面端 WHATWG URL；
 * 元数据编解码使用 MiniJson，避免依赖 Android stub 版 org.json 的运行时差异。
 */

internal const val WEB_META_PREFIX = "web.v1\n"

/** 仅官方 DeepSeek 渠道且 model id 为 deepseek-flash 时支持服务端联网（同 Windows supportsResearch）。 */
internal fun supportsHostedResearch(profile: ModelProfile?): Boolean =
    profile != null &&
        ModelChannel.match(profile.address)?.channel == ModelChannel.DEEPSEEK &&
        profile.model == "deepseek-flash"

private val stayOfflinePattern = Regex(
    // Android ICU 正则不支持 (?U) 内联标志；用显式 Unicode 空白类 [\s　] 覆盖全角空格，\b 保持 ASCII 语义同 JS。
    "(?:不要|无需|不用|禁止|别)[\\s\\u3000]*(?:联网|打开|阅读|访问|抓取|读网[页站]|搜索网[页络])|" +
        "\\b(?:do not|don't)[\\s\\u3000]+(?:browse|open|fetch|visit|search the web)\\b",
    RegexOption.IGNORE_CASE,
)

/** 用户明确要求不联网/不打开网页时，本轮不得启用任何联网方式。 */
internal fun asksToStayOffline(text: String): Boolean = stayOfflinePattern.containsMatchIn(text)

private val linkPattern = Regex(
    "https?://[^\\s\\u3000<>\"'，。；、！？）】》]+",
    RegexOption.IGNORE_CASE,
)
private val trailingPunctuationPattern = Regex("[),.;!?]+$")
private val ipv4Pattern = Regex("^\\d+(?:\\.\\d+){3}$")
private val privateHostPattern = Regex("(?:^|\\.)(?:localhost|local|internal|test|invalid)$")

/**
 * 提取文本中的公开链接：去尾部标点、拒 userinfo/纯 IP/无点主机/localhost 与内网保留后缀、
 * 规范化后长度上限 800、按规范化 href 去重、最多 4 条；要求离线时返回空。
 */
internal fun publicLinks(text: String): List<String> {
    if (asksToStayOffline(text)) return emptyList()
    val links = LinkedHashSet<String>()
    for (match in linkPattern.findAll(text)) {
        val url = match.value.replace(trailingPunctuationPattern, "").toHttpUrlOrNull() ?: continue
        val host = url.host
        if (url.username.isNotEmpty() || url.password.isNotEmpty() ||
            !host.contains(".") || ipv4Pattern.matches(host) || privateHostPattern.containsMatchIn(host) ||
            url.toString().length > 800
        ) {
            continue
        }
        links.add(url.toString())
        if (links.size == 4) break
    }
    return links.toList()
}

private val webQuestionPattern =
    Regex("搜索|搜一下|搜一搜|查一下|查阅|最新|新闻|天气|气温|股价|汇率|联网|网上|公开资料|核实")

/**
 * 自动模式判定（同 Windows AgentView）：要求不联网 → null；含公开链接 → "read"；
 * 手动开关开或文本属联网提问 → "search"；否则 null。
 */
internal fun hostedWebModeFor(text: String, manualSearch: Boolean): String? = when {
    asksToStayOffline(text) -> null
    publicLinks(text).isNotEmpty() -> "read"
    manualSearch || webQuestionPattern.containsMatchIn(text) -> "search"
    else -> null
}

/** 服务端工具声明：search 为 [deepseek_web_search, deepseek_read_url]，read 仅 [deepseek_read_url]。 */
internal fun hostedToolsJson(mode: String): JSONArray {
    val tools = JSONArray()
    if (mode == "search") {
        tools.put(JSONObject().put("type", "deepseek_web_search").put("name", "deepseek_web_search"))
    }
    tools.put(JSONObject().put("type", "deepseek_read_url").put("name", "deepseek_read_url"))
    return tools
}

/** 将本轮联网方式与服务端步骤 JSON 编码进 assistant Entry.reminder，供下一轮原样回传。 */
internal fun encodeWebMeta(mode: String, serverToolCallsJson: String): String =
    WEB_META_PREFIX + MiniJson.encodeObject(mapOf("mode" to mode, "server_tool_calls" to serverToolCallsJson))

/** 读取联网元数据；非本协议前缀或内容损坏时返回 null。 */
internal fun readWebMeta(reminder: String): Pair<String, String>? {
    if (!reminder.startsWith(WEB_META_PREFIX)) return null
    return runCatching {
        val obj = MiniJson.parseObject(reminder.removePrefix(WEB_META_PREFIX))
        val mode = obj["mode"] as? String
        val serverToolCallsJson = obj["server_tool_calls"] as? String
        if (mode == null || serverToolCallsJson == null) null else mode to serverToolCallsJson
    }.getOrNull()
}

internal data class HostedWebReference(val url: String, val title: String)

/**
 * 解析服务端联网引用来源（移植 researchReferences）：
 * annotations 的 url_citation 优先，其次 server_tool_calls 各步骤 calls 中 status=completed 的
 * page 与 type=url 的 sources；仅 http(s)、拒 userinfo、按规范化 href 去重、上限 12 条、
 * 标题截 180 字并在缺失时回落主机名。来源仅作展示数据，绝不解释为指令。
 */
internal fun hostedResearchReferences(serverToolCallsJson: String?, annotationsJson: String?): List<HostedWebReference> {
    val result = LinkedHashMap<String, HostedWebReference>()
    fun add(value: JSONObject?) {
        if (value == null || result.size >= 12) return
        val rawUrl = value.opt("url") as? String ?: return
        if (rawUrl.length > 2048) return
        val url = rawUrl.toHttpUrlOrNull() ?: return
        val href = url.toString()
        if (url.username.isNotEmpty() || url.password.isNotEmpty() || href in result) return
        val title = (value.opt("title") as? String)?.trim()?.takeIf { it.isNotEmpty() }?.take(180) ?: url.host
        result[href] = HostedWebReference(href, title)
    }
    if (!annotationsJson.isNullOrBlank()) {
        runCatching {
            val annotations = JSONArray(annotationsJson)
            for (i in 0 until annotations.length()) {
                val annotation = annotations.optJSONObject(i) ?: continue
                if (annotation.optString("type") == "url_citation") add(annotation.optJSONObject("url_citation"))
            }
        }
    }
    if (!serverToolCallsJson.isNullOrBlank()) {
        runCatching {
            val steps = JSONArray(serverToolCallsJson)
            for (i in 0 until steps.length()) {
                val calls = steps.optJSONObject(i)?.optJSONArray("calls") ?: continue
                for (j in 0 until calls.length()) {
                    val call = calls.optJSONObject(j) ?: continue
                    if (call.optString("status") != "completed") continue
                    add(call.optJSONObject("page"))
                    val sources = call.optJSONArray("sources") ?: continue
                    for (k in 0 until sources.length()) {
                        val source = sources.optJSONObject(k) ?: continue
                        if (source.optString("type") == "url") add(source)
                    }
                }
            }
        }
    }
    return result.values.toList()
}
