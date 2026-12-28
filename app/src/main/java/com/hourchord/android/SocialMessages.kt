package com.hourchord.android

/**
 * 社交流媒体消息聚合 · 纯域模块（0.32.0-dev）。
 *
 * 产品方案（官方安全接发，只读聚合）：
 * - 基于系统通知监听聚合微信/QQ/抖音等会话消息，只读，不改动通知；
 * - 回复走官方 RemoteInput 确认卡片；发新消息走复制正文 + 定向 ACTION_SEND 确认卡片；
 * - 绝不使用无障碍自动点屏，绝不自动代发，一切发送均需用户确认。
 *
 * 本文件只包含纯 Kotlin 域逻辑，不 import android.*，可直接被 JVM 单测覆盖。
 * 验证码遮蔽与摘要截断复用 DeviceAccess.kt 的纯函数 maskVerificationCodes / snippet。
 */

/** 聚合出的一条会话消息（时间戳为毫秒，保持通知原始时序）。 */
internal data class SocialMessage(val sender: String, val text: String, val time: Long)

internal const val NOTIFICATION_PREVIEW_TAG = "notification_preview"

internal fun Entry.withoutNotificationContent(): Entry =
    copy(tag = NOTIFICATION_PREVIEW_TAG, body = "通知摘要仅临时显示。请检查通知监听权限后重新查询。")

/**
 * 一个社交会话（通常对应一条聚合通知）。
 * [replyResultKey] / [replyActionIndex] 来自官方 RemoteInput 动作；
 * 二者齐备时 [canReply] 为 true，可弹确认卡片直回，否则走复制 + ACTION_SEND 兜底。
 */
internal data class SocialConversation(
    val notificationKey: String,
    val packageName: String,
    val appLabel: String,
    val title: String,
    val messages: List<SocialMessage>,
    val postTime: Long,
    val replyResultKey: String = "",
    val replyActionIndex: Int = -1,
) {
    val canReply: Boolean get() = replyResultKey.isNotEmpty() && replyActionIndex >= 0
}

internal fun SocialConversation.replyProposal(text: String) = DeviceProposal(
    action = "social_reply",
    title = "回复「$appLabel · $title」",
    args = mapOf(
        "app" to appLabel, "conversation" to title, "text" to text, "key" to notificationKey,
        "package" to packageName, "postTime" to postTime.toString(),
        "actionIndex" to replyActionIndex.toString(), "resultKey" to replyResultKey,
    ),
)

// 同一通知键可被应用复用。旧版草稿缺少包名与时间，必须重新确认。
internal fun SocialConversation.matchesReply(args: Map<String, String>): Boolean =
    canReply && args["key"] == notificationKey && args["package"] == packageName &&
        args["postTime"] == postTime.toString() && args["conversation"] == title &&
        args["actionIndex"] == replyActionIndex.toString() && args["resultKey"] == replyResultKey

/** 已知社交应用目录：包名 → 简体中文标签，以及引用匹配用别名。 */
internal object SocialApps {

    val LABELS: Map<String, String> = linkedMapOf(
        "com.tencent.mm" to "微信",
        "com.tencent.mobileqq" to "QQ",
        "com.ss.android.ugc.aweme" to "抖音",
        "com.xingin.xhs" to "小红书",
        "tv.danmaku.bili" to "哔哩哔哩",
        "com.sina.weibo" to "微博",
        "com.smile.gifmaker" to "快手",
        "com.ss.android.lark" to "飞书",
        "com.alibaba.android.rimet" to "钉钉",
        "com.tencent.wework" to "企业微信",
        "org.telegram.messenger" to "Telegram",
    )

    fun label(packageName: String, fallback: String): String =
        LABELS[packageName] ?: fallback.ifBlank { packageName }

    fun isKnown(packageName: String): Boolean = LABELS.containsKey(packageName)

    /**
     * reference 与会话的 appLabel / 已知别名忽略大小写互相 contains。
     * 别名按应用绑定（见文件内 SOCIAL_ALIASES），避免「tg」等短别名误匹配其它应用；
     * 未知包名但标签可识别（如应用分身）时按标签补充别名。
     */
    fun appMatches(reference: String, conversation: SocialConversation): Boolean {
        val ref = reference.trim()
        return matchTerms(conversation).any { term ->
            term.isNotBlank() &&
                (ref.contains(term, ignoreCase = true) || term.contains(ref, ignoreCase = true))
        }
    }

    private fun matchTerms(conversation: SocialConversation): List<String> {
        val terms = mutableListOf<String>()
        val label = conversation.appLabel.trim()
        if (label.isNotEmpty()) terms.add(label)
        val canonical = LABELS[conversation.packageName]
        if (canonical != null) {
            terms.add(canonical)
            SOCIAL_ALIASES[conversation.packageName]?.let { terms.addAll(it) }
        } else {
            val entry = LABELS.entries.firstOrNull { it.value.equals(label, ignoreCase = true) }
            if (entry != null) {
                terms.add(entry.value)
                SOCIAL_ALIASES[entry.key]?.let { terms.addAll(it) }
            }
        }
        return terms
    }
}

/** 已知别名，按包名绑定；与产品方案中的引用别名表一致。 */
private val SOCIAL_ALIASES: Map<String, List<String>> = mapOf(
    "com.tencent.mm" to listOf("微信", "wechat", "weixin"),
    "com.tencent.mobileqq" to listOf("QQ", "qq"),
    "com.ss.android.ugc.aweme" to listOf("抖音", "douyin"),
    "com.xingin.xhs" to listOf("小红书", "xhs"),
    "tv.danmaku.bili" to listOf("B站", "bili", "哔哩哔哩"),
    "com.sina.weibo" to listOf("微博", "weibo"),
    "com.smile.gifmaker" to listOf("快手", "kuaishou"),
    "com.ss.android.lark" to listOf("飞书", "lark", "feishu"),
    "com.alibaba.android.rimet" to listOf("钉钉", "dingtalk"),
    "com.tencent.wework" to listOf("企微", "企业微信", "wework"),
    "org.telegram.messenger" to listOf("Telegram", "tg"),
)

/** 引用开头可识别的应用名（规范标签 + 别名），按长度降序做最长匹配。 */
private val socialAppNames: List<String> =
    (SocialApps.LABELS.values + SOCIAL_ALIASES.values.flatten())
        .distinctBy { it.lowercase() }
        .sortedByDescending { it.length }

/** 应用名与联系人之间允许的分隔符：空格 / ： / : / ， / , / 的。 */
private const val SOCIAL_REFERENCE_SEPARATORS = " ：:，,的"

/**
 * 清洗聚合消息：遮蔽 4~8 位验证码、正文 trim 后截断 200 字、
 * 发送者 trim 后截断 40 字（空白回落「对方」），丢弃正文空白者，保留最后 max 条。
 */
internal fun normalizeSocialMessages(raw: List<SocialMessage>, max: Int = 6): List<SocialMessage> {
    val cleaned = raw.mapNotNull { message ->
        val text = maskVerificationCodes(message.text).trim().take(200)
        if (text.isBlank()) return@mapNotNull null
        val sender = maskVerificationCodes(message.sender).trim().take(40).ifBlank { "对方" }
        message.copy(sender = sender, text = text)
    }
    return cleaned.takeLast(max.coerceAtLeast(0))
}

/**
 * 拆分用户引用为「应用部分 + 联系人部分」。
 * 开头识别应用名（LABELS 值或别名，最长匹配，忽略大小写），返回输入中实际出现的应用名写法；
 * 剩余部分去掉前导分隔符（空格/：/:/，/,/的）并 trim；无应用名则返回 ("", raw.trim())。
 */
internal fun splitSocialReference(raw: String): Pair<String, String> {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return "" to ""
    val name = socialAppNames.firstOrNull { trimmed.startsWith(it, ignoreCase = true) }
        ?: return "" to trimmed
    val app = trimmed.substring(0, name.length)
    val rest = trimmed.substring(name.length)
        .trimStart { it in SOCIAL_REFERENCE_SEPARATORS }
        .trim()
    return app to rest
}

/**
 * 候选会话过滤：reference 空白返回全部；否则先按应用部分 appMatches 过滤（非空时），
 * 再按联系人部分忽略大小写 contains 匹配 title 或任一 sender；联系人部分空则仅应用过滤。
 */
internal fun socialCandidates(
    conversations: List<SocialConversation>,
    reference: String,
): List<SocialConversation> {
    if (reference.isBlank()) return conversations
    val (appPart, contactPart) = splitSocialReference(reference)
    var result = conversations
    if (appPart.isNotBlank()) {
        result = result.filter { SocialApps.appMatches(appPart, it) }
    }
    if (contactPart.isNotBlank()) {
        result = result.filter { conversation ->
            conversation.title.contains(contactPart, ignoreCase = true) ||
                conversation.messages.any { it.sender.contains(contactPart, ignoreCase = true) }
        }
    }
    return result
}

/** 候选恰好 1 条时返回该会话（可弹确认卡片），歧义或无匹配返回 null。 */
internal fun findSocialTarget(
    conversations: List<SocialConversation>,
    reference: String,
): SocialConversation? = socialCandidates(conversations, reference).singleOrNull()

/**
 * 只读摘要：每会话一行「appLabel · title（N 条消息）」，
 * 附最近最多 3 条「sender：snippet(text,60)」缩进两空格；
 * 会话数超过 max 时附「共 N 个会话。」；空列表返回固定空态文案。
 */
internal fun formatSocialSummary(conversations: List<SocialConversation>, max: Int = 5): String {
    if (conversations.isEmpty()) return "当前没有捕获到社交会话消息。"
    val limit = max.coerceAtLeast(0)
    val lines = mutableListOf<String>()
    for (conversation in conversations.take(limit)) {
        lines.add("${conversation.appLabel} · ${conversation.title}（${conversation.messages.size} 条消息）")
        for (message in conversation.messages.takeLast(3)) {
            lines.add("  ${message.sender}：${snippet(message.text, 60)}")
        }
    }
    if (conversations.size > limit) lines.add("共 ${conversations.size} 个会话。")
    return lines.joinToString("\n")
}