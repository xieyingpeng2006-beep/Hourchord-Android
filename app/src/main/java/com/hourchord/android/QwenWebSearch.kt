package com.hourchord.android

import org.json.JSONObject

/**
 * 千问Qwen/百炼服务端联网搜索（Chat Completions 兼容 `enable_search` + `search_options`）。
 * 官方协议：Chat 端点用 enable_search；Qwen3.8/4 系列服务端搜索需 Responses web_search，
 * 本项目仅 Chat 端点 → 不支持时如实回退公共。search_strategy 取 turbo（兼顾速度与效果），
 * forced_search 保证启用轮必搜，enable_source/enable_citation 回传来源与引用。
 * 响应引用在 `search_info.search_results`；用量 `usage.x_tools.search.count` 按搜索次计费。
 * 无需回传历史服务端步骤。纯 JVM + org.json，容错解析。
 */
internal object QwenWebSearch {

    fun supports(profile: ModelProfile?): Boolean {
        if (profile == null || ModelChannel.match(profile.address)?.channel != ModelChannel.QWEN) return false
        val lower = profile.model.trim().lowercase()
        val versioned = Regex("^qwen([0-9]+(?:\\.[0-9]+)?)").find(lower)
            ?: return Regex("^qwen-(flash|plus|max|turbo|long)(?:-|$)").containsMatchIn(lower)
        val parts = versioned.groupValues[1].split('.')
        val major = parts.getOrElse(0) { "0" }.toIntOrNull() ?: 0
        val minor = parts.getOrElse(1) { "0" }.toIntOrNull() ?: 0
        return major < 3 || (major == 3 && minor <= 7)
    }

    fun applyRequest(json: JSONObject) {
        json.put("enable_search", true)
        json.put(
            "search_options",
            JSONObject()
                .put("search_strategy", "turbo")
                .put("forced_search", true)
                .put("enable_source", true)
                .put("enable_citation", true),
        )
    }

    fun references(searchInfoJson: String?): List<HostedWebReference> {
        val result = LinkedHashMap<String, HostedWebReference>()
        if (searchInfoJson.isNullOrBlank()) return emptyList()
        runCatching {
            val info = JSONObject(searchInfoJson)
            val arr = info.optJSONArray("search_results") ?: info.optJSONArray("results") ?: return@runCatching
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                collectHostedReference(result, item)
                collectHostedReference(result, item, "link")
            }
        }
        return result.values.toList()
    }
}