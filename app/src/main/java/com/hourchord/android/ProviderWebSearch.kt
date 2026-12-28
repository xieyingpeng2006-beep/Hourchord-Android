package com.hourchord.android

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * 统一每会话联网开关与多供应商服务端搜索中央调度（0.33.0-dev · 开发方案 §7.9）。
 * 三层路径：A 公共零 Key（本机抓公开页）；B 供应商服务端（DeepSeek/Qwen/GLM/OpenAI）；
 * C 本机工具回传（公共搜索结果作为 function-calling 工具结果回传远程模型）。
 * 会话开关 `chat.webmode.<sessionId>` ∈ public(默认)/hosted，兼容迁移旧 `chat.web.<id>`=on → hosted。
 * 选「服务端」而当前供应商不支持时如实提示并回退公共，不静默、不编造。
 * Kimi 官方 `$web_search` builtin 已于 2026-10-20 退役，独立 REST 搜索接入本机搜索源（路径 A/C），
 * 服务端直连一律如实回退。纯 JVM + org.json，容错解析，来源仅作展示数据绝不解释为指令。
 */

internal enum class HostedWebKind(val label: String) {
    DEEPSEEK("DeepSeek"),
    QWEN("千问Qwen"),
    GLM("智谱 GLM"),
    KIMI("月之暗面 Kimi"),
    OPENAI("OpenAI ChatGPT"),
}

internal const val CHAT_WEBMODE_OPTION_PREFIX = "chat.webmode."

/** 会话联网开关：新 option 优先；未写入时兼容迁移旧 `chat.web.<id>`=on → hosted，其余 public。 */
internal fun sessionWebMode(snapshot: Snapshot, sessionId: String): String {
    val explicit = snapshot.option(CHAT_WEBMODE_OPTION_PREFIX + sessionId)
    if (explicit == "hosted" || explicit == "public") return explicit
    return if (snapshot.option("chat.web.$sessionId") == "on") "hosted" else "public"
}

/** 按官方接入地址识别供应商；第三方/自定义网关与本机助手返回 null。 */
internal fun hostedKind(profile: ModelProfile?): HostedWebKind? {
    if (profile == null) return null
    return when (ModelChannel.match(profile.address)?.channel) {
        ModelChannel.DEEPSEEK -> HostedWebKind.DEEPSEEK
        ModelChannel.QWEN -> HostedWebKind.QWEN
        ModelChannel.GLM -> HostedWebKind.GLM
        ModelChannel.KIMI -> HostedWebKind.KIMI
        ModelChannel.OPENAI -> HostedWebKind.OPENAI
        else -> null
    }
}

/** 当前供应商 + 模型是否支持 Chat Completions 服务端搜索（路径 B）。 */
internal fun hostedSupported(kind: HostedWebKind?, profile: ModelProfile?): Boolean = when (kind) {
    HostedWebKind.DEEPSEEK -> supportsHostedResearch(profile)
    HostedWebKind.QWEN -> QwenWebSearch.supports(profile)
    HostedWebKind.GLM -> GlmWebSearch.supports(profile)
    HostedWebKind.OPENAI -> OpenAiWebSearch.supports(profile)
    // $web_search builtin 已退役；Kimi 搜索经独立 REST 走本机搜索源，不支持服务端直连。
    HostedWebKind.KIMI -> false
    null -> false
}

/** 不支持服务端时的如实提示（芯片点击与发送回退共用）。 */
internal fun hostedUnsupportedHint(kind: HostedWebKind?, profile: ModelProfile?): String = when {
    profile == null -> "当前为本机助手，服务端搜索需先连接 API 模型，已用公共。"
    kind == null -> "当前供应商不支持服务端搜索，已用公共。"
    kind == HostedWebKind.KIMI -> "Kimi 官方 \$web_search 已退役，其搜索密钥接入本机搜索源；服务端直连不可用，已用公共。"
    kind == HostedWebKind.DEEPSEEK -> "仅官方 DeepSeek deepseek-flash 支持服务端联网，已用公共。"
    kind == HostedWebKind.QWEN -> "Qwen3.8/4 系列服务端搜索需 Responses 协议，当前 Chat 端点不支持，已用公共。"
    kind == HostedWebKind.OPENAI -> "OpenAI Chat 端点仅 gpt-5-search-api 支持服务端搜索，已用公共。"
    else -> "当前供应商不支持服务端搜索，已用公共。"
}

internal data class HostedWebRequest(val kind: HostedWebKind, val mode: String)

/**
 * 按供应商把服务端搜索写入请求体，并返回本轮应声明的 tools：
 * DeepSeek 服务端工具替换本地 function tools（不设 tool_choice，附 safety_check high）；
 * Qwen enable_search + search_options；GLM 内置 web_search 工具（可与 function tools 共存）；
 * OpenAI web_search_options（仅 gpt-5-search-api）。Kimi 不会到达此处（不支持直连）。
 */
internal fun applyHostedRequest(json: JSONObject, request: HostedWebRequest, functionTools: JSONArray?): JSONArray? =
    when (request.kind) {
        HostedWebKind.DEEPSEEK -> {
            json.put("safety_check", JSONObject().put("level", "high"))
            hostedToolsJson(request.mode)
        }
        HostedWebKind.QWEN -> {
            QwenWebSearch.applyRequest(json)
            functionTools
        }
        HostedWebKind.GLM -> GlmWebSearch.applyRequest(functionTools)
        HostedWebKind.OPENAI -> {
            OpenAiWebSearch.applyRequest(json)
            functionTools
        }
        HostedWebKind.KIMI -> functionTools
    }

/** 启用服务端工具的轮次，历史 assistant 消息是否需要原样回传服务端步骤（仅 DeepSeek）。 */
internal fun hostedPassbackServerBlocks(kind: HostedWebKind): Boolean = kind == HostedWebKind.DEEPSEEK

internal data class WebMeta(
    val mode: String,
    val kind: HostedWebKind,
    val serverToolCallsJson: String? = null,
    val annotationsJson: String? = null,
    val toolCallsJson: String? = null,
    val searchInfoJson: String? = null,
)

/** 编码联网元数据进 assistant Entry.reminder；旧双参签名保持 DeepSeek 兼容。 */
internal fun encodeWebMeta(
    mode: String,
    serverToolCallsJson: String,
    kind: HostedWebKind = HostedWebKind.DEEPSEEK,
    annotationsJson: String? = null,
    toolCallsJson: String? = null,
    searchInfoJson: String? = null,
): String {
    val fields = linkedMapOf<String, Any?>("mode" to mode, "kind" to kind.name)
    if (serverToolCallsJson.isNotBlank()) fields["server_tool_calls"] = serverToolCallsJson
    if (!annotationsJson.isNullOrBlank()) fields["annotations"] = annotationsJson
    if (!toolCallsJson.isNullOrBlank()) fields["tool_calls"] = toolCallsJson
    if (!searchInfoJson.isNullOrBlank()) fields["search_info"] = searchInfoJson
    return WEB_META_PREFIX + MiniJson.encodeObject(fields)
}

/** 读取联网元数据；非本协议前缀或内容损坏时返回 null；旧记录缺 kind 视为 DeepSeek。
 *  旧版双字段读取 readWebMeta 保留在 AgentResearch.kt，DeepSeek 元数据兼容。 */
internal fun readHostedWebMeta(reminder: String): WebMeta? {
    if (!reminder.startsWith(WEB_META_PREFIX)) return null
    return runCatching {
        val obj = MiniJson.parseObject(reminder.removePrefix(WEB_META_PREFIX))
        val mode = obj["mode"] as? String ?: return@runCatching null
        val kind = (obj["kind"] as? String)?.let { name -> HostedWebKind.entries.firstOrNull { it.name == name } }
            ?: HostedWebKind.DEEPSEEK
        WebMeta(
            mode = mode,
            kind = kind,
            serverToolCallsJson = obj["server_tool_calls"] as? String,
            annotationsJson = obj["annotations"] as? String,
            toolCallsJson = obj["tool_calls"] as? String,
            searchInfoJson = obj["search_info"] as? String,
        )
    }.getOrNull()
}

/** 按供应商解析引用来源（展示数据，规则同 DeepSeek：仅 http(s)、拒 userinfo、去重、上限 12）。 */
internal fun hostedReferences(meta: WebMeta): List<HostedWebReference> = when (meta.kind) {
    HostedWebKind.DEEPSEEK -> hostedResearchReferences(meta.serverToolCallsJson, meta.annotationsJson)
    HostedWebKind.QWEN -> QwenWebSearch.references(meta.searchInfoJson)
    HostedWebKind.GLM -> GlmWebSearch.references(meta.toolCallsJson)
    HostedWebKind.OPENAI -> OpenAiWebSearch.references(meta.annotationsJson)
    HostedWebKind.KIMI -> emptyList()
}

/** 共享引用收集器：与 AgentResearch 同过滤、同去重、同上限。 */
internal fun collectHostedReference(
    result: LinkedHashMap<String, HostedWebReference>,
    value: JSONObject?,
    urlKey: String = "url",
) {
    if (value == null || result.size >= 12) return
    val rawUrl = value.opt(urlKey) as? String ?: return
    if (rawUrl.length > 2048) return
    val url = rawUrl.toHttpUrlOrNull() ?: return
    val href = url.toString()
    if (url.username.isNotEmpty() || url.password.isNotEmpty() || href in result) return
    val title = (value.opt("title") as? String)?.trim()?.takeIf { it.isNotEmpty() }?.take(180) ?: url.host
    result[href] = HostedWebReference(href, title)
}

/** 解析 url_citation annotations（OpenAI / 通用），容错损坏 JSON。 */
internal fun urlCitationReferences(annotationsJson: String?): List<HostedWebReference> {
    val result = LinkedHashMap<String, HostedWebReference>()
    if (annotationsJson.isNullOrBlank()) return emptyList()
    runCatching {
        val annotations = JSONArray(annotationsJson)
        for (i in 0 until annotations.length()) {
            val annotation = annotations.optJSONObject(i) ?: continue
            if (annotation.optString("type") == "url_citation") {
                collectHostedReference(result, annotation.optJSONObject("url_citation"))
            }
        }
    }
    return result.values.toList()
}