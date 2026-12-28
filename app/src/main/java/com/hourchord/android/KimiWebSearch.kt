package com.hourchord.android

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

/**
 * 月之暗面 Kimi 搜索接入。官方 `$web_search` builtin_function 已于 2026-10-20 退役，
 * 服务端直连（路径 B）一律不支持、如实回退公共；官方推荐的独立 REST
 * `POST /v1/tools/search` 属「本机调用 Kimi 搜索源」，接入公共路径 A/C（设置页付费引擎分段）。
 * 密钥经 Keystore 加密仅存本机，只发往 api.moonshot.cn 官方域名。纯 JVM + org.json，容错解析。
 */
internal object KimiWebSearch {

    const val REST_SEARCH_ENDPOINT = "https://api.moonshot.cn/v1/tools/search"

    /** builtin 已退役：任何 Kimi 模型都不再支持服务端直连。 */
    fun supportsHosted(@Suppress("UNUSED_PARAMETER") profile: ModelProfile?): Boolean = false

    fun restSearchPayload(query: String, count: Int): String =
        MiniJson.encodeObject(linkedMapOf("query" to query, "count" to count))

    /** 解析独立 REST 搜索结果：兼容 results/search_results/data.results，仅公开 HTTPS、上限 max。 */
    fun parseRestResults(json: String, max: Int = WebSearchPolicy.MAX_RESULTS): List<WebSearchResult> {
        val result = mutableListOf<WebSearchResult>()
        runCatching {
            val root = JSONObject(json)
            val arr = root.optJSONArray("results")
                ?: root.optJSONArray("search_results")
                ?: root.optJSONObject("data")?.optJSONArray("results")
                ?: return@runCatching
            for (i in 0 until arr.length()) {
                if (result.size >= max) break
                val item = arr.optJSONObject(i) ?: continue
                val rawUrl = (item.opt("url") as? String) ?: (item.opt("link") as? String) ?: continue
                val url = rawUrl.toHttpUrlOrNull() ?: continue
                if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty()) continue
                val title = (item.opt("title") as? String)?.trim().orEmpty().ifBlank { url.host }
                val snippet = ((item.opt("snippet") as? String) ?: (item.opt("content") as? String))
                    ?.trim().orEmpty().take(300)
                result.add(WebSearchResult(title.take(180), url.toString(), snippet))
            }
        }
        return result
    }
}