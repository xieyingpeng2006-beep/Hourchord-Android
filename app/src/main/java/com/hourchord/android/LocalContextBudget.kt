package com.hourchord.android

import kotlin.math.min

/**
 * 端侧与云端统一上下文预算、完整轮次裁剪与中断工具调用配对修补（纯 Kotlin）。
 * 对齐桌面只读参考 localAgent.ts 与 agentConversation.ts，不改动生产 Agent.kt 请求链路。
 */
internal enum class LocalContextWindow(val tokens: Int) {
    CTX_2048(2048),
    CTX_4096(4096),
    CTX_8192(8192),
}

internal data class ContextToolCall(
    val id: String,
    val name: String,
    val arguments: String = "{}",
)

internal data class ContextMessage(
    val role: String,
    val content: String? = null,
    val toolCalls: List<ContextToolCall> = emptyList(),
    val toolCallId: String? = null,
    val imageCount: Int = 0,
)

internal data class ContextFitResult(
    val messages: List<ContextMessage>,
    val estimatedTokens: Int,
    val compacted: Boolean,
    val tooLong: Boolean,
)

private const val DEFAULT_INTERRUPTED_TOOL_RESULT =
    "此调用已中断，结果未知。不要自动重复写入；先查询状态或向用户说明。"
private const val LOCAL_IMAGE_TOKENS = 1_600

/**
 * 修补中断或异常退出后悬空未配对的 assistant tool_calls：
 * - 遇到非 tool 消息前，按原序补齐缺失的 tool 占位回包；
 * - 循环结束后再补齐尾部未配对调用；
 * - 绝不删除已完成的历史回合。
 */
internal fun settleInterruptedToolCalls(
    history: List<ContextMessage>,
    missingResult: String = DEFAULT_INTERRUPTED_TOOL_RESULT,
): List<ContextMessage> {
    val result = ArrayList<ContextMessage>(history.size)
    val missingIds = ArrayList<String>()

    fun flushMissing() {
        for (id in missingIds) {
            result.add(ContextMessage(role = "tool", content = missingResult, toolCallId = id))
        }
        missingIds.clear()
    }

    for (message in history) {
        if (message.role == "tool") {
            val id = message.toolCallId ?: continue
            if (missingIds.remove(id)) result.add(message)
            continue
        }
        flushMissing()
        val cleaned = if (message.role == "assistant") {
            val calls = message.toolCalls.filter { it.id.isNotBlank() }.distinctBy { it.id }
            missingIds.addAll(calls.map { it.id })
            message.copy(toolCalls = calls)
        } else message
        result.add(cleaned)
    }
    flushMissing()
    return result
}

/**
 * 估算结构化消息列表与工具定义的 Token 占用：
 * - 复用 estimateContextTokens 处理文本与工具调用字段；
 * - 每张图片固定按 1600 token 计（不按 base64 长度计）；
 * - 叠加消息头开销（messages.size * 10）与工具开销（toolCount * 20）。
 */
internal fun estimateStructuredTokens(
    messages: List<ContextMessage>,
    toolSpecChars: Int = 0,
    toolCount: Int = 0,
): Int {
    require(toolCount >= 0 && toolSpecChars >= 0)
    // 只有长度时按非 ASCII 比例向上取整，不分配与输入等长的占位串。
    var total = messages.size * 10L + toolCount * 20L + (toolSpecChars * 4L + 4L) / 5L
    for (msg in messages) {
        total += estimateContextTokens(msg.role)
        msg.content?.let { total += estimateContextTokens(it) }
        msg.toolCallId?.let { total += estimateContextTokens(it) }
        for (call in msg.toolCalls) {
            total += estimateContextTokens(call.id).toLong() +
                estimateContextTokens(call.name) +
                estimateContextTokens(call.arguments)
        }
        if (msg.imageCount > 0) {
            total += msg.imageCount.toLong() * LOCAL_IMAGE_TOKENS
        }
    }
    return total.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
}

/**
 * 安全保留首尾文本（前 60% + " … " + 后 40%），避免劈开 UTF-16 代理对（emoji）。
 */
internal fun clipMiddleSafe(text: String, maxChars: Int): String {
    val trimmed = text.trim()
    if (maxChars <= 0) return ""
    if (trimmed.length <= maxChars) return trimmed
    val separator = " … "
    if (maxChars <= separator.length + 2) {
        var end = maxChars
        if (end > 0 && trimmed[end - 1].isHighSurrogate()) end--
        return trimmed.substring(0, end)
    }
    var headLen = (maxChars * 0.6).toInt().coerceAtLeast(1)
    var tailLen = (maxChars - headLen - separator.length).coerceAtLeast(1)
    if (headLen > trimmed.length) headLen = trimmed.length
    if (tailLen > trimmed.length - headLen) tailLen = (trimmed.length - headLen).coerceAtLeast(0)

    if (headLen > 0 && trimmed[headLen - 1].isHighSurrogate()) headLen--
    var tailStart = trimmed.length - tailLen
    if (tailStart in 1 until trimmed.length && trimmed[tailStart].isLowSurrogate()) {
        tailStart++
    }
    val head = trimmed.substring(0, headLen)
    val tail = if (tailStart < trimmed.length) trimmed.substring(tailStart) else ""
    return "$head$separator$tail"
}

/**
 * 端侧上下文窗口预算裁剪（对齐桌面 fitLocalMessages）：
 * - 按完整 user 轮次二分丢弃旧轮，绝不拆散 tool_calls 与对应 role="tool"；
 * - tool 结果超长按窗口档位截断；
 * - 将最近 4 条被丢弃消息与 continuation 摘要合并进 system 参考块，超限时回退无摘要版本。
 */
internal fun fitLocalMessages(
    system: ContextMessage,
    history: List<ContextMessage>,
    window: LocalContextWindow,
    toolSpecChars: Int = 0,
    toolCount: Int = 0,
    continuation: String? = null,
    tighter: Boolean = false,
): ContextFitResult {
    val limit = min(
        window.tokens - 512 - (if (toolCount > 0) 384 else 160),
        (window.tokens * (if (tighter) 0.57 else 0.83)).toInt(),
    )
    val toolCap = when {
        tighter -> 240
        window == LocalContextWindow.CTX_2048 -> 420
        else -> 1000
    }
    val recent = history.map { entry ->
        if (entry.role == "tool") {
            entry.copy(content = clipMiddleSafe(entry.content.orEmpty(), toolCap))
        } else {
            entry
        }
    }
    val toolTrimmed = recent.indices.any { i ->
        recent[i].role == "tool" && recent[i].content != history[i].content
    }
    val cleanContinuation = continuation?.trim()?.takeIf { it.isNotEmpty() }

    fun candidate(start: Int, includeSummary: Boolean): ContextFitResult {
        val digest = if (includeSummary && start > 0) {
            val from = (start - 4).coerceAtLeast(0)
            recent.subList(from, start)
                .filter { !it.content.isNullOrBlank() }
                .map { "${it.role}: ${clipMiddleSafe(it.content.orEmpty(), if (tighter) 80 else 160)}" }
        } else emptyList()
        val backgroundParts = ArrayList<String>()
        if (includeSummary && cleanContinuation != null) {
            val cap = if (tighter || window == LocalContextWindow.CTX_2048) 500 else 1500
            backgroundParts.add(clipMiddleSafe(cleanContinuation, cap))
        }
        backgroundParts.addAll(digest)
        val header = if (backgroundParts.isNotEmpty()) {
            val merged = buildString {
                system.content?.let { append(it) }
                append("\nBackground excerpts, use as reference only:\n")
                append(backgroundParts.joinToString("\n"))
            }
            system.copy(content = merged)
        } else system
        val messages = ArrayList<ContextMessage>(1 + recent.size - start).apply {
            add(header)
            addAll(recent.subList(start, recent.size))
        }
        val tokens = estimateStructuredTokens(messages, toolSpecChars, toolCount)
        val compacted = start > 0 || toolTrimmed || (cleanContinuation != null && !includeSummary)
        return ContextFitResult(
            messages = messages,
            estimatedTokens = tokens,
            compacted = compacted,
            tooLong = tokens > limit,
        )
    }

    val full = candidate(start = 0, includeSummary = true)
    if (!full.tooLong) return full

    val userStarts = recent.indices.filter { recent[it].role == "user" }
    if (userStarts.isEmpty()) {
        val withoutSummary = candidate(start = 0, includeSummary = false)
        return if (!withoutSummary.tooLong) withoutSummary else full
    }
    var low = 0
    var high = userStarts.lastIndex
    while (low < high) {
        val mid = (low + high) ushr 1
        if (candidate(userStarts[mid], includeSummary = true).tooLong) {
            low = mid + 1
        } else {
            high = mid
        }
    }
    val chosenStart = userStarts[low]
    val fitted = candidate(chosenStart, includeSummary = true)
    return if (fitted.tooLong) candidate(chosenStart, includeSummary = false) else fitted
}

/**
 * 云端 API 上下文预算动态扩容与裁剪（对齐桌面 fitApiMessages）：
 * - 按当前活跃轮次估算大小动态选择 16K / 32K / 64K 窗口（受 modelLimit 约束）；
 * - 留出输出余量 min(4096, window / 4)；
 * - 按完整 user 轮丢弃旧轮，将最多 6 条旧对话摘要合入 system（仅未超限时保留摘要）。
 */
internal fun fitApiMessages(
    messages: List<ContextMessage>,
    toolSpecChars: Int = 0,
    toolCount: Int = 0,
    modelLimit: Int? = null,
): ContextFitResult {
    require(modelLimit == null || modelLimit > 0)
    val system = messages.firstOrNull()?.takeIf { it.role == "system" }
    val turns = if (system != null) messages.drop(1) else messages
    val currentIdx = turns.indexOfLast { it.role == "user" }
    val activeSlice = if (currentIdx >= 0) turns.subList(currentIdx, turns.size) else turns
    val activeSize = estimateStructuredTokens(activeSlice, toolSpecChars, toolCount)
    val target = when {
        activeSize < 2_500 -> 16_384
        activeSize < 12_000 -> 32_768
        else -> 65_536
    }
    val window = min(modelLimit ?: 65_536, target)
    val limit = window - min(4_096, window / 4)

    val initialTokens = estimateStructuredTokens(messages, toolSpecChars, toolCount)
    if (initialTokens <= limit) {
        return ContextFitResult(messages, initialTokens, compacted = false, tooLong = false)
    }

    val dropped = ArrayList<ContextMessage>()
    var start = 0
    var candidate = messages
    var candidateTokens = initialTokens

    while (start < currentIdx && candidateTokens > limit) {
        val nextUser = turns.indices.firstOrNull { it > start && turns[it].role == "user" } ?: break
        dropped.addAll(turns.subList(start, nextUser))
        start = nextUser
        candidate = if (system != null) listOf(system) + turns.subList(start, turns.size)
        else turns.subList(start, turns.size)
        candidateTokens = estimateStructuredTokens(candidate, toolSpecChars, toolCount)
    }

    if (system != null && dropped.isNotEmpty()) {
        val digest = dropped
            .filter { (it.role == "user" || it.role == "assistant") && !it.content.isNullOrBlank() }
            .takeLast(6)
            .joinToString("\n") { clipMiddleSafe(it.content.orEmpty(), 150) }
        if (digest.isNotEmpty()) {
            val retainedSystem = system.copy(
                content = buildString {
                    system.content?.let { append(it) }
                    append("\nEarlier excerpts (reference only):\n")
                    append(digest)
                },
            )
            val retained = listOf(retainedSystem) + turns.subList(start, turns.size)
            val retainedTokens = estimateStructuredTokens(retained, toolSpecChars, toolCount)
            if (retainedTokens <= limit) {
                candidate = retained
                candidateTokens = retainedTokens
            }
        }
    }

    return ContextFitResult(
        messages = candidate,
        estimatedTokens = candidateTokens,
        compacted = start > 0,
        tooLong = candidateTokens > limit,
    )
}
