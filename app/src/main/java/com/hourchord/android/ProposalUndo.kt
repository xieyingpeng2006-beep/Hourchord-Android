package com.hourchord.android

/**
 * Phase 5A 助手确认写入 30 秒写前快照限时撤销纯规则引擎（仅内存态，重启自动失效）。
 * 严守已删私人记忆不可恢复红线（FORBIDDEN_MEMORY_DELETE）与并发编辑防覆盖（CONCURRENT_MODIFIED）。
 */
internal const val PROPOSAL_UNDO_WINDOW_MS: Long = 30_000L

internal data class NoticeBanner(
    val message: String,
    val actionLabel: String? = null,
    val undoTokenId: String? = null,
    val expiresAtMs: Long = 0L,
)

internal enum class ProposalUndoOp {
    CREATE,
    UPDATE,
    DELETE,
}

internal data class ProposalUndoItem(
    val kind: Kind,
    val entryId: String,
    val op: ProposalUndoOp,
    val before: Entry?,
    val after: Entry?,
    val spawnAfter: Entry? = null,
    val proposalId: String,
    val tombstone: SyncMeta? = null,
    val reminders: List<Entry> = emptyList(),
)

internal data class ProposalUndoToken(
    val id: String,
    val label: String,
    val items: List<ProposalUndoItem>,
    val createdAtMs: Long,
    val expiresAtMs: Long = createdAtMs + PROPOSAL_UNDO_WINDOW_MS,
    val irreversibleCount: Int = 0,
) {
    fun isExpired(nowMs: Long): Boolean = nowMs < createdAtMs || nowMs >= expiresAtMs

    fun resultMessage(): String = "已撤销 ${items.size} 项" +
        if (irreversibleCount > 0) "，另有 $irreversibleCount 项不可撤销，仍然生效" else ""
}

internal enum class ProposalUndoValidation {
    VALID,
    EXPIRED,
    CONCURRENT_MODIFIED,
    FORBIDDEN_MEMORY_DELETE,
}

internal fun validateProposalUndo(
    token: ProposalUndoToken,
    currentById: Map<String, Entry>,
    nowMs: Long,
    tombstones: Map<String, SyncMeta> = emptyMap(),
): ProposalUndoValidation {
    if (token.items.isEmpty() || token.isExpired(nowMs)) return ProposalUndoValidation.EXPIRED
    if (token.items.any { it.op == ProposalUndoOp.DELETE && it.kind == Kind.MEMORY }) {
        return ProposalUndoValidation.FORBIDDEN_MEMORY_DELETE
    }
    for (item in token.items) {
        val ok = when (item.op) {
            ProposalUndoOp.CREATE ->
                item.after != null && currentById[item.entryId] == item.after
            ProposalUndoOp.UPDATE ->
                item.before != null &&
                    item.after != null &&
                    currentById[item.entryId] == item.after &&
                    (item.spawnAfter == null || currentById[item.spawnAfter.id] == item.spawnAfter)
            ProposalUndoOp.DELETE ->
                item.before != null && item.entryId !in currentById &&
                    item.reminders.all { it.id !in currentById && it.parent == item.entryId && it.kind == Kind.REMINDER } &&
                    (SyncScope.forKind(item.kind) == null ||
                        (item.tombstone?.deleted == true && item.tombstone.entryId == item.entryId &&
                            item.tombstone.kind == item.kind && tombstones[item.entryId] == item.tombstone))
        }
        if (!ok) return ProposalUndoValidation.CONCURRENT_MODIFIED
    }
    return ProposalUndoValidation.VALID
}
