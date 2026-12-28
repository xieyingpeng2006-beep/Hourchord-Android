package com.hourchord.android

import androidx.annotation.DrawableRes

internal data class OfficialModelSpec(
    val id: String,
    val displayName: String,
)

internal enum class ModelChannel(
    val title: String,
    val modelId: String,
    val address: String,
    val keyPage: String,
    val keySteps: String,
    @param:DrawableRes val iconRes: Int,
) {
    DEEPSEEK(
        "DeepSeek", "deepseek-flash", "https://api.deepseek.com",
        "https://platform.deepseek.com/api_keys",
        "登录 DeepSeek 开放平台，在 API Keys 页面创建并复制密钥。",
        R.drawable.channel_deepseek,
    ),
    MINIMAX(
        "MiniMax", "MiniMax-M3.1-Flash", "https://api.minimaxi.com/v1",
        "https://platform.minimaxi.com/user-center/basic-information/interface-key",
        "登录 MiniMax 开放平台（中国站），在接口密钥页面创建并复制 API Key。",
        R.drawable.channel_minimax,
    ),
    GLM(
        "智谱 GLM", "glm-5.3-flash", "https://open.bigmodel.cn/api/paas/v4",
        "https://bigmodel.cn/usercenter/proj-mgmt/apikeys",
        "登录智谱开放平台，在 API Keys 中创建并复制中国站的标准 API 密钥。",
        R.drawable.channel_glm,
    ),
    QWEN(
        "千问Qwen", "qwen3.8-flash", "https://dashscope.aliyuncs.com/compatible-mode/v1",
        "https://bailian.console.aliyun.com/cn-beijing/model/settings/api-key",
        "登录百炼或千问 AI 平台，选择对应地域，创建并复制按量计费 API Key。",
        R.drawable.channel_qwen,
    ),
    HUNYUAN(
        "腾讯混元 HY", "hy4-flash", "https://api.hunyuan.cloud.tencent.com/v1",
        "https://console.cloud.tencent.com/hunyuan/api-key",
        "登录腾讯云混元控制台，开通大模型服务并在 API Key 管理中创建并复制密钥。",
        R.drawable.channel_hunyuan,
    ),
    KIMI(
        "月之暗面 Kimi", "kimi-k3.1-pro", "https://api.moonshot.cn/v1",
        "https://platform.kimi.com/console/api-keys",
        "登录 Kimi API 开放平台，在中国站的 API Keys 页面创建并复制密钥。",
        R.drawable.channel_kimi,
    ),
    OPENAI(
        "OpenAI ChatGPT", "gpt-6-luna", "https://api.openai.com/v1",
        "https://platform.openai.com/api-keys",
        "登录 OpenAI API 平台，选择可调用模型的项目，在 API Keys 页面创建并复制密钥。",
        R.drawable.channel_openai,
    ),
    XAI(
        "Grok", "grok-4.7", "https://api.x.ai/v1",
        "https://console.x.ai/team/default/api-keys",
        "登录 xAI 控制台，选择团队，在 API Keys 页面创建并复制密钥。",
        R.drawable.channel_grok,
    ),
    GEMINI(
        "Google Gemini", "gemini-3.8-flash", "https://generativelanguage.googleapis.com/v1beta/openai",
        "https://aistudio.google.com/apikey",
        "登录 Google AI Studio，选择项目，在 API Keys 页面创建并复制 Gemini API Key。",
        R.drawable.channel_gemini,
    );

    /**
     * 各官方供应商内置模型清单：同一型号系列仅保留最新正式款，均标出官方详细型号名称。
     * 旧款或其他变体可由用户手动添加并持久管理。
     */
    val officialModels: List<OfficialModelSpec> by lazy {
        when (this) {
            DEEPSEEK -> listOf(
                OfficialModelSpec("deepseek-flash", "DeepSeek V4.1 Flash"),
                OfficialModelSpec("deepseek-v4-pro", "DeepSeek V4 Pro"),
            )
            MINIMAX -> listOf(
                OfficialModelSpec("MiniMax-M3.1-Flash", "MiniMax M3.1 Flash"),
                OfficialModelSpec("MiniMax-M3", "MiniMax M3"),
            )
            GLM -> listOf(
                OfficialModelSpec("glm-5.3-flash", "GLM 5.3 Flash"),
                OfficialModelSpec("glm-5.3-flashx", "GLM 5.3 FlashX"),
                OfficialModelSpec("glm-5.4", "GLM 5.4"),
            )
            QWEN -> listOf(
                OfficialModelSpec("qwen3.8-flash", "Qwen3.8 Flash"),
                OfficialModelSpec("qwen3.7-plus", "Qwen3.7 Plus"),
                OfficialModelSpec("qwen4-max", "Qwen4 Max"),
            )
            HUNYUAN -> listOf(
                OfficialModelSpec("hy4-flash", "混元 HY4 Flash"),
                OfficialModelSpec("hy4", "混元 HY4"),
            )
            KIMI -> listOf(
                OfficialModelSpec("kimi-k3.1-pro", "Kimi K3.1 Pro"),
                OfficialModelSpec("kimi-k3.1-pro-highspeed", "Kimi K3.1 Pro Highspeed"),
                OfficialModelSpec("kimi-k2.7-code", "Kimi K2.7 Code"),
                OfficialModelSpec("kimi-k2.7-code-highspeed", "Kimi K2.7 Code Highspeed"),
            )
            OPENAI -> listOf(
                OfficialModelSpec("gpt-6-luna", "GPT-6 Luna"),
                OfficialModelSpec("gpt-6.1-terra", "GPT-6.1 Terra"),
                OfficialModelSpec("gpt-6.2-sol", "GPT-6.2 Sol"),
                OfficialModelSpec("gpt-6.2-astra", "GPT-6.2 Astra"),
            )
            XAI -> listOf(
                OfficialModelSpec("grok-4.7", "Grok 4.7"),
            )
            GEMINI -> listOf(
                OfficialModelSpec("gemini-3.8-flash", "Gemini 3.8 Flash"),
                OfficialModelSpec("gemini-4-hydrogen", "Gemini 4 Hydrogen"),
                OfficialModelSpec("gemini-3.5-flash-lite", "Gemini 3.5 Flash Lite"),
                OfficialModelSpec("gemini-4-neon", "Gemini 4 Neon"),
                OfficialModelSpec("gemini-4-argon", "Gemini 4 Argon"),
                OfficialModelSpec("gemini-4-carbon", "Gemini 4 Carbon"),
            )
        }
    }

    val models: List<String> by lazy { officialModels.map { it.id } }

    val routes: List<ModelRoute> by lazy {
        when (this) {
            MINIMAX -> listOf(
                ModelRoute("中国站", address, keyPage, keySteps),
                ModelRoute(
                    "国际站", "https://api.minimax.io/v1", "https://platform.minimax.io/user-center/basic-information/interface-key",
                    "登录 MiniMax 国际站（minimax.io），创建并使用该站签发的 API Key。",
                ),
            )
            KIMI -> listOf(
                ModelRoute("中国站", address, keyPage, keySteps),
                ModelRoute(
                    "国际站", "https://api.moonshot.ai/v1", "https://platform.kimi.ai/console/api-keys",
                    "登录 Kimi 国际站，创建并使用该站签发的 API Key。",
                ),
            )
            GLM -> listOf(
                ModelRoute("中国站", address, keyPage, keySteps),
                ModelRoute(
                    "国际站", "https://api.z.ai/api/paas/v4", "https://z.ai/manage-apikey/apikey-list",
                    "登录 Z.ai 国际站，创建并使用该站签发的标准 API Key。",
                ),
            )
            QWEN -> listOf(
                bailianRoute("百炼 · 北京", "cn-beijing", address),
                bailianRoute("百炼 · 新加坡", "ap-southeast-1", "https://dashscope-intl.aliyuncs.com/compatible-mode/v1"),
                bailianRoute("百炼 · 弗吉尼亚", "us-east-1"),
                bailianRoute("百炼 · 东京", "ap-northeast-1"),
                ModelRoute(
                    "千问 AI 平台", "https://maas.qianwenaiapi.com/compatible-mode/v1",
                    "https://platform.qianwenai.com/docs/api-reference/preparation/api-key",
                    "在千问 AI 平台创建按量付费 API Key，并核对该账号可用的模型 ID。",
                ),
            )
            else -> listOf(ModelRoute(title, address, keyPage, keySteps))
        }
    }

    fun displayNameFor(id: String): String {
        val clean = id.trim()
        if (clean.isEmpty()) return ""
        officialModels.firstOrNull { it.id.equals(clean, ignoreCase = true) }?.let { return it.displayName }
        knownLegacyDisplayNames[clean.lowercase()]?.let { return it }
        return formatOfficialModelDisplayName(this, clean)
    }

    /**
     * 相同型号系列仅保留最新正式款：合并内置清单与在线刷新结果时，按家族版本号保留最新项，
     * 不降级捆绑最新款，且排除 preview/beta/日期快照覆盖正式系列。
     */
    fun collapseLatestOfficialIds(liveIds: List<String>): List<String> {
        val bestByFamily = linkedMapOf<String, String>()
        val ungrouped = linkedSetOf<String>()

        fun consider(rawId: String, allowNewFamily: Boolean) {
            val id = rawId.trim()
            if (id.isEmpty()) return
            val lower = id.lowercase()
            if (isPreviewOrDatedSnapshot(lower)) return
            val family = modelFamily(lower)
            if (family == null) {
                if (allowNewFamily) ungrouped += id
                return
            }
            val existing = bestByFamily[family]
            if (existing == null) {
                if (allowNewFamily || !isRetiredFamilyCandidate(lower)) {
                    bestByFamily[family] = id
                }
            } else if (isNewerInFamily(id, existing)) {
                bestByFamily[family] = id
            }
        }

        models.forEach { consider(it, allowNewFamily = true) }
        liveIds.forEach { consider(it, allowNewFamily = false) }
        return (bestByFamily.values + ungrouped).distinct()
    }

    private fun isRetiredFamilyCandidate(lower: String): Boolean = when (this) {
        OPENAI -> Regex("^gpt-[345](?:\\.|-)").containsMatchIn(lower)
        GLM -> lower.startsWith("glm-4")
        QWEN -> Regex("^qwen(?:[12]|3\\.[0-6])").containsMatchIn(lower)
        GEMINI -> Regex("^gemini-[12](?:\\.|-)").containsMatchIn(lower)
        XAI -> Regex("^grok-[123](?:\\.|-)").containsMatchIn(lower)
        KIMI -> Regex("^kimi-k[12](?:\\.[0-6])?(?:-|$)").containsMatchIn(lower)
        MINIMAX -> Regex("^minimax-m[12](?:\\.|-)").containsMatchIn(lower) || lower == "minimax-m2"
        HUNYUAN -> lower.startsWith("hunyuan-") || Regex("^hy[123](?:\\.|-)").containsMatchIn(lower) || lower == "hy3"
        DEEPSEEK -> false
    }

    private fun modelFamily(lower: String): String? = when (this) {
        DEEPSEEK -> when {
            lower == "deepseek-flash" || Regex("^deepseek-v[0-9]+(?:\\.[0-9]+)?-flash$").matches(lower) -> "flash"
            Regex("^deepseek-v[0-9]+(?:\\.[0-9]+)?-pro$").matches(lower) -> "pro"
            else -> null
        }
        MINIMAX -> when {
            Regex("^minimax-m[0-9]+(?:\\.[0-9]+)?-flash$").matches(lower) -> "flash"
            Regex("^minimax-m[0-9]+(?:\\.[0-9]+)?$").matches(lower) -> "main"
            else -> null
        }
        HUNYUAN -> when {
            Regex("^(?:hunyuan-)?hy-?[0-9]+(?:\\.[0-9]+)?-flash$").matches(lower) -> "flash"
            Regex("^(?:hunyuan-)?hy-?[0-9]+(?:\\.[0-9]+)?$").matches(lower) -> "main"
            else -> null
        }
        KIMI -> when {
            Regex("^kimi-k[0-9]+(?:\\.[0-9]+)?-pro-highspeed$").matches(lower) -> "pro-highspeed"
            Regex("^kimi-k[0-9]+(?:\\.[0-9]+)?(?:-pro)?$").matches(lower) -> "pro"
            Regex("^kimi-k[0-9]+(?:\\.[0-9]+)?-code-highspeed$").matches(lower) -> "code-highspeed"
            Regex("^kimi-k[0-9]+(?:\\.[0-9]+)?-code$").matches(lower) -> "code"
            else -> null
        }
        GLM -> Regex("^glm-[0-9]+(?:\\.[0-9]+)?(?:-(flash|flashx))?$").matchEntire(lower)?.let {
            it.groupValues[1].ifEmpty { "main" }
        }
        QWEN -> Regex("^qwen(?:[0-9]+(?:\\.[0-9]+)?)?-(flash|plus|max|coder-plus|coder-flash)$").matchEntire(lower)
            ?.groupValues?.get(1)
        OPENAI -> when {
            Regex("^gpt-[0-9]+(?:\\.[0-9]+)?-luna$").matches(lower) -> "luna"
            Regex("^gpt-[0-9]+(?:\\.[0-9]+)?-terra$").matches(lower) -> "terra"
            Regex("^gpt-[0-9]+(?:\\.[0-9]+)?-sol$").matches(lower) -> "sol"
            Regex("^gpt-[0-9]+(?:\\.[0-9]+)?-astra$").matches(lower) -> "astra"
            Regex("^gpt-[0-9]+(?:\\.[0-9]+)?-mini$").matches(lower) -> "mini"
            Regex("^gpt-[0-9]+(?:\\.[0-9]+)?-nano$").matches(lower) -> "nano"
            Regex("^gpt-[0-9]+(?:\\.[0-9]+)?$").matches(lower) -> "base"
            else -> null
        }
        XAI -> when {
            Regex("^grok-[0-9]+(?:\\.[0-9]+)?-fast$").matches(lower) -> "fast"
            Regex("^grok-[0-9]+(?:\\.[0-9]+)?-mini$").matches(lower) -> "mini"
            Regex("^grok-[0-9]+(?:\\.[0-9]+)?$").matches(lower) -> "main"
            else -> null
        }
        GEMINI -> Regex("^gemini-[0-9]+(?:\\.[0-9]+)?-(hydrogen|flash-lite|flash|neon|argon|carbon|pro)$")
            .matchEntire(lower)?.groupValues?.get(1)
    }

    private fun isNewerInFamily(candidate: String, current: String): Boolean {
        val cLower = candidate.lowercase()
        val curLower = current.lowercase()
        if (this == DEEPSEEK) {
            // deepseek-flash 为官方 V4.1 稳定别名；仅当出现 v5 及以上正式 flash 时升级
            val cVer = versionTuple(cLower, deepSeekAlias = true)
            val curVer = versionTuple(curLower, deepSeekAlias = true)
            return compareVersionTuple(cVer, curVer) > 0
        }
        val verCmp = compareVersionTuple(versionTuple(cLower), versionTuple(curLower))
        if (verCmp != 0) return verCmp > 0
        return cLower.contains("-pro") && !curLower.contains("-pro")
    }

    /**
     * 获取模型支持的思考强度档位：
     * - 已知官方模型返回精确官方档位；
     * - 改名后的官方模型、新版本模型或手动添加模型均回退到该渠道标准思考档位，避免无法保存设置。
     */
    fun reasoningEfforts(model: String): List<String> {
        val lower = model.trim().lowercase()
        if (lower.isEmpty()) return emptyList()
        return when (this) {
            DEEPSEEK -> listOf("none", "low", "high", "max")
            MINIMAX -> listOf("low", "medium", "high", "xhigh", "max")
            HUNYUAN -> when (lower) {
                "hy4-flash", "hy4", "hy4-preview" -> listOf("none", "high")
                "hy3" -> listOf("none", "low", "high")
                else -> emptyList()
            }
            KIMI -> if (lower.contains("-code") || lower == "kimi-k2.6") emptyList() else lowHighMax
            GLM -> when {
                lower == "glm-4.7-flash" -> emptyList()
                lower == "glm-5.2" -> listOf("high", "max")
                lower == "glm-5.3" || lower.startsWith("glm-5.3-flash") -> lowHighMax
                else -> listOf("none", "low", "high", "max")
            }
            QWEN -> when {
                lower.startsWith("qwen3.7-") -> emptyList()
                lower.startsWith("qwen3.8-") -> listOf("none", "low", "medium", "xhigh")
                lower.startsWith("qwen4") -> listOf("none", "low", "high", "xhigh")
                else -> listOf("none", "low", "medium", "high", "xhigh")
            }
            OPENAI -> when (lower) {
                "gpt-5.4-mini", "gpt-5.4" -> listOf("none", "low", "medium", "high", "xhigh")
                "gpt-6.2-sol", "gpt-6.2-astra" -> listOf("low", "medium", "high", "xhigh", "max")
                "gpt-6-luna", "gpt-6.1-terra" -> listOf("none", "low", "medium", "high", "xhigh", "max")
                else -> listOf("none", "low", "medium", "high", "xhigh", "max")
            }
            XAI -> when (lower) {
                "grok-4.5" -> listOf("low", "medium", "high")
                else -> listOf("low", "medium", "high", "xhigh")
            }
            GEMINI -> when (lower) {
                "gemini-3.8-flash", "gemini-4-argon", "gemini-4-carbon", "gemini-3.5-flash-lite" ->
                    listOf("low", "medium", "high")
                else -> listOf("low", "medium", "high", "xhigh")
            }
        }
    }

    fun latestFlash(ids: List<String>): String {
        val collapsed = collapseLatestOfficialIds(ids)
        val defaultFamily = modelFamily(modelId.lowercase()) ?: return modelId
        return collapsed.firstOrNull { modelFamily(it.lowercase()) == defaultFamily } ?: modelId
    }

    companion object {
        private val lowHighMax = listOf("low", "high", "max")
        internal val genericEfforts = listOf("none", "low", "medium", "high", "xhigh", "max")

        private val knownLegacyDisplayNames = mapOf(
            "kimi-k3" to "Kimi K3",
            "kimi-k2.6" to "Kimi K2.6",
            "glm-5.3" to "GLM 5.3",
            "glm-5.2" to "GLM 5.2",
            "glm-4.7-flash" to "GLM 4.7 Flash",
            "qwen3.8-max" to "Qwen3.8 Max",
            "qwen3.7-max" to "Qwen3.7 Max",
            "qwen3.7-flash" to "Qwen3.7 Flash",
            "gpt-5.4" to "GPT-5.4",
            "gpt-5.4-mini" to "GPT-5.4 Mini",
            "grok-4.6" to "Grok 4.6",
            "grok-4.5" to "Grok 4.5",
        )

        fun match(address: String): ModelChannelMatch? {
            val endpoint = ModelEndpoint.url(address) ?: return null
            for (channel in entries) {
                channel.routes.forEachIndexed { index, route ->
                    val workspace = route.workspaceRegion?.takeIf { endpoint.host.endsWith(".$it.maas.aliyuncs.com") }
                        ?.let { endpoint.host.substringBefore('.') }.orEmpty()
                    val candidate = route.addressFor(workspace)?.let { ModelEndpoint.url(it) }
                    if (candidate == endpoint) return ModelChannelMatch(channel, index, workspace)
                }
            }
            return null
        }
    }
}

private fun isPreviewOrDatedSnapshot(lower: String): Boolean =
    Regex("(?:^|[-_.])(preview|exp|beta|alpha|latest|[0-9]{4,8})(?:$|[-_.])").containsMatchIn(lower)

private fun versionTuple(lower: String, deepSeekAlias: Boolean = false): Pair<Int, Int> {
    if (deepSeekAlias && lower == "deepseek-flash") return 4 to 1
    val m = Regex("([0-9]{1,3})(?:\\.([0-9]{1,3}))?").find(lower) ?: return 0 to 0
    return (m.groupValues[1].toIntOrNull() ?: 0) to (m.groupValues[2].toIntOrNull() ?: 0)
}

private fun compareVersionTuple(a: Pair<Int, Int>, b: Pair<Int, Int>): Int =
    if (a.first != b.first) a.first.compareTo(b.first) else a.second.compareTo(b.second)

private fun formatOfficialModelDisplayName(channel: ModelChannel, id: String): String {
    val tokens = id.split('-').filter(String::isNotBlank)
    if (tokens.isEmpty()) return id
    return when (channel) {
        ModelChannel.DEEPSEEK -> tokens.mapIndexed { idx, part ->
            when {
                idx == 0 && part.equals("deepseek", true) -> "DeepSeek"
                Regex("^[vV][0-9].*").matches(part) -> "V" + part.substring(1)
                else -> titleToken(part)
            }
        }.joinToString(" ")
        ModelChannel.MINIMAX -> tokens.mapIndexed { idx, part ->
            when {
                idx == 0 && part.equals("minimax", true) -> "MiniMax"
                Regex("^[mM][0-9].*").matches(part) -> "M" + part.substring(1)
                else -> titleToken(part)
            }
        }.joinToString(" ")
        ModelChannel.HUNYUAN -> {
            val cleanTokens = if (tokens.firstOrNull().equals("hunyuan", true)) tokens.drop(1) else tokens
            val formatted = cleanTokens.map { part ->
                if (Regex("^hy[0-9].*", RegexOption.IGNORE_CASE).matches(part)) "HY" + part.substring(2)
                else titleToken(part)
            }.joinToString(" ")
            if (formatted.isBlank()) id else "混元 $formatted"
        }
        ModelChannel.KIMI -> tokens.mapIndexed { idx, part ->
            when {
                idx == 0 && part.equals("kimi", true) -> "Kimi"
                Regex("^[kK][0-9].*").matches(part) -> "K" + part.substring(1)
                else -> titleToken(part)
            }
        }.joinToString(" ")
        ModelChannel.GLM -> tokens.mapIndexed { idx, part ->
            when {
                idx == 0 && part.equals("glm", true) -> "GLM"
                part.equals("flashx", true) -> "FlashX"
                else -> titleToken(part)
            }
        }.joinToString(" ")
        ModelChannel.QWEN -> tokens.mapIndexed { idx, part ->
            when {
                idx == 0 && part.lowercase().startsWith("qwen") -> "Qwen" + part.substring(4)
                else -> titleToken(part)
            }
        }.joinToString(" ")
        ModelChannel.OPENAI -> {
            if (tokens.size >= 2 && tokens[0].equals("gpt", true)) {
                val head = "GPT-${tokens[1]}"
                val tail = tokens.drop(2).map(::titleToken)
                (listOf(head) + tail).joinToString(" ")
            } else tokens.map(::titleToken).joinToString(" ")
        }
        ModelChannel.XAI -> tokens.mapIndexed { idx, part ->
            if (idx == 0 && part.equals("grok", true)) "Grok" else titleToken(part)
        }.joinToString(" ")
        ModelChannel.GEMINI -> tokens.mapIndexed { idx, part ->
            if (idx == 0 && part.equals("gemini", true)) "Gemini" else titleToken(part)
        }.joinToString(" ")
    }
}

private fun titleToken(token: String): String =
    token.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }

internal data class ModelRoute(
    val label: String,
    val baseAddress: String?,
    val keyPage: String,
    val keySteps: String,
    val workspaceRegion: String? = null,
) {
    fun addressFor(workspace: String): String? {
        val id = workspace.trim()
        if (id.isEmpty()) return baseAddress
        val region = workspaceRegion ?: return null
        if (!workspacePattern.matches(id)) return null
        return "https://$id.$region.maas.aliyuncs.com/compatible-mode/v1"
    }

    private companion object {
        val workspacePattern = Regex("[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?")
    }
}

internal data class ModelChannelMatch(val channel: ModelChannel, val routeIndex: Int, val workspace: String)

private val kimiPreservedModels = setOf("kimi-k3.1-pro", "kimi-k3.1-pro-highspeed", "kimi-k3")

internal fun preservesAssistantMessage(address: String, model: String): Boolean =
    model in kimiPreservedModels && ModelChannel.match(address)?.channel == ModelChannel.KIMI

private fun bailianRoute(label: String, region: String, baseAddress: String? = null) = ModelRoute(
    label, baseAddress, "https://bailian.console.aliyun.com/$region/model/settings/api-key",
    "在对应地域的百炼控制台创建按量计费 API Key。可在业务空间中查看专属域名及可用模型。", region,
)

internal fun reasoningEffortsFor(address: String, model: String): List<String> {
    if (model.isBlank()) return emptyList()
    val channel = ModelChannel.match(address)?.channel
    return channel?.reasoningEfforts(model) ?: ModelChannel.genericEfforts
}

internal fun compatibleReasoningEffort(address: String, model: String, requested: String): String? =
    requested.trim().takeIf { it.isNotEmpty() && it in reasoningEffortsFor(address, model) }

internal fun modelReasoningParameters(address: String, model: String, requested: String): Map<String, Any> {
    val effort = compatibleReasoningEffort(address, model, requested)
    val channel = ModelChannel.match(address)?.channel
    if (channel == null) {
        return if (effort != null) mapOf("reasoning_effort" to effort) else emptyMap()
    }
    return buildMap {
        if (effort != null && (channel != ModelChannel.DEEPSEEK || effort != "none")) {
            if ((channel != ModelChannel.QWEN && channel != ModelChannel.GLM && channel != ModelChannel.HUNYUAN) || effort != "none") {
                put("reasoning_effort", effort)
            }
        }
        if (effort != null && (channel == ModelChannel.DEEPSEEK || channel == ModelChannel.GLM)) {
            put("thinking", mapOf("type" to if (effort == "none") "disabled" else "enabled"))
        }
        if (channel == ModelChannel.HUNYUAN && effort == "none") put("thinking", mapOf("type" to "disabled"))
        if (channel == ModelChannel.QWEN) {
            val lower = model.trim().lowercase()
            if (lower.startsWith("qwen3.8-") || lower.startsWith("qwen4") || effort != null) {
                put("preserve_thinking", false)
                if (effort != null) put("enable_thinking", effort != "none")
            }
        }
    }
}
