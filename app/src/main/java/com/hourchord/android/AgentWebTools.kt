package com.hourchord.android

internal const val WEB_SEARCH_ENGINE_OPTION = "websearch.engine"
internal const val WEB_SEARCH_KEY_BOCHA = "websearch.key.bocha"
internal const val WEB_SEARCH_KEY_TAVILY = "websearch.key.tavily"
internal const val WEB_SEARCH_KEY_SERPER = "websearch.key.serper"
internal const val WEB_SEARCH_KEY_KIMI = "websearch.key.kimi"

private val webSearchCmd = Regex(
    "^(?:请)?(?:帮我)?(?:联网)?(?:搜索|搜一下|搜一搜|查一下)(?:一下)?(?:网上|网络|互联网)?[：:，,\\s]*(.+)$",
)
private val webFetchCmd = Regex(
    "^(?:请)?(?:帮我)?(?:读取|抓取|阅读|打开)(?:这个|该)?(?:网页|链接|网站|页面)?[：:，,\\s]*(https?://\\S+)$",
)
private val webLocalTarget = Regex("短信|联系人|通话|文件|通知|待办|日程|记忆|歌曲|音乐|收支|账单")

internal fun webAgentToolReply(text: String, snapshot: Snapshot): LocalReply? {
    val normalized = text.trim().trimEnd('？', '?', '。', ' ')
    if (webLocalTarget.containsMatchIn(normalized)) return null
    val scope = AgentScope.WEB_SEARCH
    val fetchUrl = webFetchCmd.matchEntire(normalized)?.groupValues?.get(1)
        ?: webSearchCmd.matchEntire(normalized)?.groupValues?.get(1)?.trim()?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
    if (fetchUrl != null) {
        if (!snapshot.allowsAgent(scope)) return scope.deniedReply()
        if (!WebSearchPolicy.isSafePublicUrl(fetchUrl)) {
            return LocalReply("仅支持读取公开 HTTPS 网页；内网、本机或非 HTTPS 地址不会访问。", scope = scope)
        }
        return LocalReply("", scope = scope, deviceQuery = DeviceQuery.WebFetch(fetchUrl))
    }
    val term = webSearchCmd.matchEntire(normalized)?.groupValues?.get(1)?.trim().orEmpty()
    if (term.isEmpty()) return null
    if (!snapshot.allowsAgent(scope)) return scope.deniedReply()
    val clean = WebSearchPolicy.sanitizeQuery(term)
    if (clean.isEmpty()) return LocalReply("请告诉我要搜索的关键词，例如「搜索：明天北京天气」。", scope = scope)
    return LocalReply("", scope = scope, deviceQuery = DeviceQuery.WebSearch(clean))
}

internal fun formatWebSearchReply(outcome: WebSearchOutcome): String = buildString {
    if (outcome.results.isEmpty()) {
        append("没有获得可用搜索结果。")
    } else {
        append("为你找到 ${outcome.results.size} 条公开结果（${outcome.engineLabel}）：\n")
        outcome.results.forEachIndexed { index, r ->
            append("${index + 1}. ${r.title}\n${r.url}")
            if (r.snippet.isNotBlank()) append("\n${r.snippet}")
            append('\n')
        }
        append("点链接可在浏览器打开原文；需要我读取某条正文时说「读取网页：链接」。")
    }
    if (outcome.notice.isNotBlank()) append("\n${outcome.notice}")
}

internal fun formatWebFetchReply(outcome: WebFetchOutcome): String = buildString {
    append("已读取「${outcome.title.ifBlank { outcome.url }}」正文：\n")
    append(outcome.text)
    if (outcome.truncated) append("\n（正文或体积超过上限，已截断；未读取部分不会提供给模型。）")
}
