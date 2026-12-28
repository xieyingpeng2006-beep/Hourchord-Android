package com.hourchord.android

private val socialReadGenericCmd = Regex(
    "^(?:请)?(?:帮我)?(?:查看|查询|看看|列出)?(?:最近(?:的)?)?(?:社交|会话)(?:消息|会话)?[？?。 ]*$",
)
private val socialReadAppCmd = Regex(
    "^(?:请)?(?:帮我)?(?:查看|查询|看看|列出)?(?:最近(?:的)?)?(微信|QQ|抖音|小红书|B站|哔哩哔哩|微博|快手|飞书|钉钉|企微|企业微信|Telegram)(?:的)?(?:会话消息|会话|消息)[？?。 ]*$",
)
private val socialReplyCmd = Regex("^(?:请)?(?:帮我)?回复(?:一下)?(.+?)[：:，,\\s]+(.+)$")
private val socialShareCmd = Regex(
    "^(?:请)?(?:帮我)?(?:给|向)(.+?)(?:发|发送|分享)(?:一?[条个])?(?:消息|文案|内容)?[：:，,\\s]+(.+)$",
)
private val socialShareDirectCmd = Regex(
    "^(?:请)?(?:帮我)?发(微信|QQ|抖音|小红书|微博|飞书|钉钉)?(?:消息|文案)[：:，,\\s]+(.+)$",
)

internal fun socialAgentToolReply(text: String, snapshot: Snapshot): LocalReply? {
    val normalized = text.trim().trimEnd('？', '?', '。', ' ')
    val socialReadReference = when {
        socialReadGenericCmd.matchEntire(normalized) != null -> ""
        else -> socialReadAppCmd.matchEntire(normalized)?.groupValues?.get(1)
    }
    if (socialReadReference != null) {
        val scope = AgentScope.SOCIAL_READ
        if (!snapshot.allowsAgent(scope)) return scope.deniedReply()
        return LocalReply("", scope = scope, deviceQuery = DeviceQuery.Social(socialReadReference))
    }
    socialReplyCmd.matchEntire(normalized)?.let { match ->
        val scope = AgentScope.SOCIAL_WRITE
        if (!snapshot.allowsAgent(scope)) return scope.deniedReply()
        val reference = match.groupValues[1].trim()
        val body = match.groupValues[2].trim().take(500)
        if (body.isEmpty()) return LocalReply("请补上回复内容，例如「回复微信张三：收到，明天见」。", scope = scope)
        if (!snapshot.allowsAgent(AgentScope.SOCIAL_READ)) return AgentScope.SOCIAL_READ.deniedReply()
        val conversations = SocialMessageStore.conversations.value
        if (conversations.isEmpty()) {
            return LocalReply("当前没有捕获到可回复的社交会话通知。请先在系统通知设置开启时弦的通知监听，并等待对方消息到达。", scope = scope)
        }
        val candidates = socialCandidates(conversations, reference)
        val target = candidates.singleOrNull()
        if (target == null) {
            return LocalReply(
                if (candidates.isEmpty()) "找不到与「$reference」匹配的会话。可以说「查看社交消息」先看当前会话。"
                else "有 ${candidates.size} 个会话匹配「$reference」，请补上应用名或联系人，例如「回复微信张三：…」。",
                scope = scope,
            )
        }
        if (!target.canReply) {
            return LocalReply("「${target.appLabel} · ${target.title}」的通知没有官方回复入口，可改用「给${target.appLabel}发消息：…」复制正文并打开应用。", scope = scope)
        }
        val proposal = target.replyProposal(body)
        return LocalReply("我准备好了回复草稿。确认后经官方回复入口发送，不会自动代发。", scope = scope, deviceProposal = proposal)
    }
    val shareMatch = socialShareCmd.matchEntire(normalized)
    val directMatch = socialShareDirectCmd.matchEntire(normalized)
    if (shareMatch != null || directMatch != null) {
        val scope = AgentScope.SOCIAL_WRITE
        if (!snapshot.allowsAgent(scope)) return scope.deniedReply()
        val app = (shareMatch?.groupValues?.get(1) ?: directMatch?.groupValues?.get(1)).orEmpty().trim()
        val body = (shareMatch?.groupValues?.get(2) ?: directMatch?.groupValues?.get(2)).orEmpty().trim().take(500)
        if (body.isEmpty()) return LocalReply("请补上要分享的文案，例如「给微信发条消息：明天上午十点开会」。", scope = scope)
        val proposal = DeviceProposal(
            action = "social_share",
            title = if (app.isNotEmpty()) "分享文案到「$app」" else "分享文案到社交应用",
            args = mapOf("app" to app, "text" to body),
        )
        return LocalReply("我准备好了分享草稿。确认后复制正文并调起应用，由你本人完成发送。", scope = scope, deviceProposal = proposal)
    }
    return null
}
