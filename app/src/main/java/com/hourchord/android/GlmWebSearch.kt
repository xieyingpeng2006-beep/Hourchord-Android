package com.hourchord.android

import org.json.JSONArray
import org.json.JSONObject

/**
 * 智谱 GLM 服务端联网搜索（Chat Completions 内置 `web_search` 工具）。
 * 请求：`tools:[{type:"web_search", web_search:{enable:true, search_result:true}}]`，
 * 可与本地 function tools 共存；服务端执行检索并把来源融入回答，无需回传历史步骤。
 * 响应引用在 `tool_calls[].function.web_search[]`（title/link/content 等），按次计费。
 * 仅官方智谱接入地址；Managed Agents 的 agent_toolset 为另一 API，不混用。
 * 纯 JVM + org.json，容错解析。
 */
internal object GlmWebSearch {

    fun supports(profile: ModelProfile?): Boolean =
        profile != null &&
            ModelChannel.match(profile.address)?.channel == ModelChannel.GLM &&
            profile.model.trim().lowercase().startsWith("glm-")

    fun applyRequest(functionTools: JSONArray?): JSONArray {
        val tools = JSONArray()
        if (functionTools != null) {
            for (i in 0 until functionTools.length()) tools.put(functionTools.get(i))
        }
        tools.put(
            JSONObject()
                .put("type", "web_search")
                .put("web_search", JSONObject().put("enable", true).put("search_result", true)),
        )
        return tools
    }

    fun references(toolCallsJson: String?): List<HostedWebReference> {
        val result = LinkedHashMap<String, HostedWebReference>()
        if (toolCallsJson.isNullOrBlank()) return emptyList()
        runCatching {
            val calls = JSONArray(toolCallsJson)
            for (i in 0 until calls.length()) {
                val function = calls.optJSONObject(i)?.optJSONObject("function") ?: continue
                val arr = function.optJSONArray("web_search") ?: continue
                for (j in 0 until arr.length()) {
                    val item = arr.optJSONObject(j) ?: continue
                    collectHostedReference(result, item, "link")
                    collectHostedReference(result, item)
                }
            }
        }
        return result.values.toList()
    }
}