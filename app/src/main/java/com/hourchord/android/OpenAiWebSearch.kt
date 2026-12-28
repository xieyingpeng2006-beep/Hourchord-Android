package com.hourchord.android

import org.json.JSONArray
import org.json.JSONObject

/**
 * OpenAI 服务端联网搜索（Chat Completions 限定 `gpt-5-search-api` + `web_search_options:{}`，每次必搜）。
 * 其余模型由模型自主决定搜索需 Responses `tools:[{type:web_search}]`，本项目仅 Chat 端点 →
 * 不支持时如实回退公共。引用在 `message.content[].annotations` 的 url_citation（兼容顶层 annotations），
 * 无需回传。按 web_search tool call 计费。纯 JVM + org.json，容错解析。
 */
internal object OpenAiWebSearch {

    const val SEARCH_API_MODEL = "gpt-5-search-api"

    fun supports(profile: ModelProfile?): Boolean =
        profile != null &&
            ModelChannel.match(profile.address)?.channel == ModelChannel.OPENAI &&
            profile.model.trim().equals(SEARCH_API_MODEL, ignoreCase = true)

    fun applyRequest(json: JSONObject) {
        json.put("web_search_options", JSONObject())
    }

    fun references(annotationsJson: String?): List<HostedWebReference> = urlCitationReferences(annotationsJson)

    /** 合并顶层 annotations 与 content 各 part 的 annotations（search-api 引用在 content[0].annotations）。 */
    fun annotationsFromMessage(msgObj: JSONObject): String? {
        val merged = JSONArray()
        msgObj.optJSONArray("annotations")?.let { top ->
            for (i in 0 until top.length()) merged.put(top.get(i))
        }
        val content = msgObj.opt("content")
        if (content is JSONArray) {
            for (i in 0 until content.length()) {
                val part = content.optJSONObject(i) ?: continue
                val partAnnotations = part.optJSONArray("annotations") ?: continue
                for (j in 0 until partAnnotations.length()) merged.put(partAnnotations.get(j))
            }
        }
        return if (merged.length() == 0) null else merged.toString()
    }
}