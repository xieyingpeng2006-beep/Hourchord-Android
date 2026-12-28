package com.hourchord.android

import android.database.sqlite.SQLiteDatabase
import java.text.Normalizer
import java.util.UUID

// 只管理 API 记忆共享。与用户主动输入、设备同步、手动导出分开。
internal const val MEMORY_SHARE_REVISION = "memory.share_revision"

// 仅作用于远程 API 记忆外发保护，覆盖常见密钥凭据与末位带 X 的 18 位身份证号。
private val remoteCredentialSharePattern = Regex(
    "(?:\\bsk-[A-Za-z0-9_-]{16,}\\b|\\bgh[pousr]_[A-Za-z0-9]{20,}\\b|\\bBearer\\s+[A-Za-z0-9._-]{16,}|-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----|\\b\\d{17}[Xx]\\b)",
    RegexOption.IGNORE_CASE,
)

internal fun memoryShareRestricted(title: String, body: String): Boolean {
    val normalized = Normalizer.normalize(title + "\n" + body, Normalizer.Form.NFKC)
    return sensitivePattern.containsMatchIn(normalized) || remoteCredentialSharePattern.containsMatchIn(normalized)
}

internal fun Entry.canShareMemory(): Boolean =
    kind == Kind.MEMORY && flag && !memoryShareRestricted(title, body)

internal fun Snapshot.authorizedMemories(): List<Entry> =
    get(Kind.MEMORY).filter(Entry::canShareMemory)

internal fun Snapshot.shareableMemories(): List<Entry> =
    if (option("remote_memory") == "on") authorizedMemories() else emptyList()

// 与确认时的内容、授权版本和模型绑定。仅在编辑器内存中保存。
internal data class MemoryConsent(
    val id: String,
    val title: String,
    val body: String,
    val category: String,
    val revision: String,
    val profile: ModelProfile?,
) {
    fun matches(entry: Entry, current: Snapshot): Boolean =
        entry.kind == Kind.MEMORY && entry.id == id && title == entry.title.trim() &&
            body == entry.body.trim() && category == entry.tag &&
            revision == current.option(MEMORY_SHARE_REVISION) && profile == current.activeModelProfile() &&
            !memoryShareRestricted(title, body)
}

internal fun Snapshot.memoryConsent(entry: Entry) = MemoryConsent(
    entry.id, entry.title.trim(), entry.body.trim(), entry.tag, option(MEMORY_SHARE_REVISION), activeModelProfile(),
)

internal fun Snapshot.canSaveMemory(
    draft: Entry,
    original: Entry?,
    stored: Entry?,
    consent: MemoryConsent?,
): Boolean = draft.kind == Kind.MEMORY && stored == original &&
    (original == null || original.id == draft.id && original.kind == Kind.MEMORY) &&
    (!draft.flag || consent?.matches(draft, this) == true)

internal fun SQLiteDatabase.bumpMemoryShareRevision() {
    option(MEMORY_SHARE_REVISION, UUID.randomUUID().toString())
}

internal fun SQLiteDatabase.resetMemorySharing(clearIndividual: Boolean) {
    option("remote_memory", "off")
    bumpMemoryShareRevision()
    if (clearIndividual) {
        // 标记仅在本机生效，不产生新的同步操作、不改写业务时间戳。
        execSQL("UPDATE entries SET flag = 0 WHERE kind = ? AND flag <> 0", arrayOf(Kind.MEMORY.name))
    }
}
