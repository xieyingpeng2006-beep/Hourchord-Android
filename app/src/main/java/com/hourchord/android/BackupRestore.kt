package com.hourchord.android

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.time.LocalDate

internal const val BACKUP_LIMIT_BYTES = 16 * 1024 * 1024
internal const val BACKUP_LIMIT_RECORDS = 20_000

internal class BackupFormatException(message: String) : IllegalArgumentException(message)

internal fun readBackup(input: InputStream): List<Entry> {
    val bytes = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        if (bytes.size() + read > BACKUP_LIMIT_BYTES) {
            throw BackupFormatException("备份文件超过 16 MiB，请选择较小的备份。")
        }
        bytes.write(buffer, 0, read)
    }
    val text = try {
        Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toByteArray())).toString().removePrefix("\uFEFF")
    } catch (_: CharacterCodingException) {
        throw BackupFormatException("备份文件需要使用 UTF-8 编码。")
    }
    return parseBackup(text)
}

internal fun parseBackup(text: String): List<Entry> {
    val root = try {
        MiniJson.parseObject(text, rejectDuplicateKeys = true)
    } catch (_: IllegalStateException) {
        throw BackupFormatException("备份 JSON 无效或包含重复字段。")
    } catch (_: NumberFormatException) {
        throw BackupFormatException("备份 JSON 含无效数字。")
    }
    if (root["version"] != 1L) throw BackupFormatException("仅支持时弦 Android 的第 1 版 JSON 备份。")
    val records = root["records"] as? List<*> ?: throw BackupFormatException("备份缺少记录列表。")
    if (records.size > BACKUP_LIMIT_RECORDS) throw BackupFormatException("单份备份最多可恢复 20,000 条记录。")

    val seen = HashSet<String>()
    return records.mapIndexed { index, raw ->
        fun invalid(field: String): Nothing = throw BackupFormatException("第 ${index + 1} 条记录的${field}无效。")
        val row = raw as? Map<*, *> ?: invalid("结构")
        fun string(key: String, label: String, max: Int, optional: Boolean = false): String {
            if (optional && !row.containsKey(key)) return ""
            val value = row[key] as? String ?: invalid(label)
            return value.takeIf { it.length <= max && '\u0000' !in it } ?: invalid(label)
        }
        fun number(key: String, label: String, optional: Boolean = false): Long {
            if (optional && !row.containsKey(key)) return 0
            return row[key] as? Long ?: invalid(label)
        }
        val id = string("id", "标识", 256)
        if (id.isBlank() || id.any(Char::isISOControl)) invalid("标识")
        if (!seen.add(id)) throw BackupFormatException("第 ${index + 1} 条记录与前面的记录使用了同一标识。")
        val kind = Kind.entries.firstOrNull { it.name == row["kind"] } ?: invalid("类型")
        val day = string("day", "日期", 100)
        if ((kind == Kind.EVENT || kind == Kind.FINANCE || kind == Kind.JOURNAL ||
                (kind in setOf(Kind.TODO, Kind.TASK, Kind.BRIEF) && day.isNotEmpty())) &&
            runCatching { LocalDate.parse(day) }.isFailure
        ) invalid("日期")
        val createdAt = number("created_at", "创建时间").takeIf { it >= 0 } ?: invalid("创建时间")
        val updatedAt = number("updated_at", "更新时间").takeIf { it >= 0 } ?: invalid("更新时间")
        Entry(
            kind = kind,
            title = string("title", "标题", 4096),
            body = string("body", "正文", 1024 * 1024),
            tag = string("tag", "标签", if (kind == Kind.TODO) 8192 else 4096),
            day = day,
            parent = string("parent", "关联标识", 256),
            amount = number("amount", "数值").also { cents ->
                if (kind == Kind.FINANCE && cents !in 1L..FINANCE_MAX_AMOUNT_CENTS) invalid("收支金额")
                if (kind == Kind.ACCOUNT && cents !in -FINANCE_MAX_AMOUNT_CENTS..FINANCE_MAX_AMOUNT_CENTS) invalid("期初余额")
            },
            flag = row["flag"] as? Boolean ?: invalid("状态"),
            createdAt = createdAt,
            updatedAt = updatedAt,
            id = id,
            reminder = string("reminder", "提醒", 4096, optional = true),
            reminderSetAt = number("reminder_set_at", "提醒时间", optional = true)
                .takeIf { it >= 0 } ?: invalid("提醒时间"),
        )
    }
}

internal enum class RestoreStatus(val label: String) {
    ADD("可恢复"), IDENTICAL("已存在"), CONFLICT("冲突"), RELATED("关联不可用"), UNSUPPORTED("跳过"),
}

internal data class RestoreRow(val entry: Entry, val status: RestoreStatus)

internal data class BackupReview(val records: List<Entry>, val rows: List<RestoreRow>) {
    val additions: List<Entry> get() = rows.filter { it.status == RestoreStatus.ADD }.map { it.entry }
    fun count(status: RestoreStatus) = rows.count { it.status == status }
}

internal fun reviewBackup(records: List<Entry>, local: List<Entry>, deletedSyncIds: Set<String>): BackupReview {
    val localById = local.associateBy(Entry::id)
    val localAccounts = local.asSequence().filter { it.kind == Kind.ACCOUNT && !it.flag }
        .map { it.title.trim().lowercase() }.toHashSet()
    val backupAccountNames = records.filter { it.kind == Kind.ACCOUNT && !it.flag && it.id !in localById }
        .groupingBy { it.title.trim().lowercase() }.eachCount()
    // 已删记忆的旧审计和独占来源也不能随旧备份重新进入当前库。
    val removedSources = records.asSequence()
        .filter { it.kind == Kind.MEMORY && it.id in deletedSyncIds && it.parent.isNotBlank() }
        .mapTo(hashSetOf()) { it.parent }
    for (item in records + local) {
        if (item.kind == Kind.MEMORY && item.id !in deletedSyncIds) removedSources.remove(item.parent)
    }
    val removedReplies = hashSetOf<Pair<String, String>>()
    val keptReplies = hashSetOf<Pair<String, String>>()
    for (proposal in records) {
        if (proposal.kind != Kind.PROPOSAL) continue
        val message = proposalMessageId(proposal.id)?.first ?: continue
        val key = proposal.parent to message
        if (proposal.id in removedSources && proposal.tag == "accepted" && proposal.day == Kind.MEMORY.name) {
            removedReplies.add(key)
        } else keptReplies.add(key)
    }
    removedReplies.removeAll(keptReplies)
    val rows = records.map { original ->
        val restored = when {
            original.kind.supportsReminders() -> original.copy(reminder = "", reminderSetAt = 0)
            original.kind == Kind.MESSAGE && original.tag in setOf("user_remote", "remote") ->
                original.copy(title = "", tag = if (original.tag == "remote") "agent" else "user", reminder = "")
            original.kind == Kind.MEMORY || original.kind == Kind.AUTOMATION -> original.copy(flag = false)
            else -> original
        }
        val existing = localById[original.id]
        val status = when {
            existing == original || existing == restored -> RestoreStatus.IDENTICAL
            existing != null || original.id in deletedSyncIds -> RestoreStatus.CONFLICT
            restored.kind == Kind.MESSAGE && restored.tag == "agent" &&
                (original.parent to original.id) in removedReplies -> RestoreStatus.RELATED
            original.kind == Kind.AUDIT && original.parent in deletedSyncIds -> RestoreStatus.RELATED
            original.kind == Kind.PROPOSAL && original.day == Kind.MEMORY.name &&
                original.tag == "accepted" && original.id in removedSources -> RestoreStatus.RELATED
            original.kind == Kind.TRACK || original.kind == Kind.FINANCE_IMPORT ||
                (original.kind == Kind.MESSAGE && original.tag in CHAT_MEDIA_MESSAGE_TAGS) ||
                (original.kind == Kind.PROPOSAL && original.tag in setOf("pending", "executing")) -> RestoreStatus.UNSUPPORTED
            original.kind == Kind.ACCOUNT && !original.flag -> {
                val name = original.title.trim().lowercase()
                if (name in localAccounts || backupAccountNames.getValue(name) > 1) RestoreStatus.CONFLICT
                else RestoreStatus.ADD
            }
            else -> RestoreStatus.ADD
        }
        RestoreRow(restored, status)
    }
    val backupById = rows.associateBy { it.entry.id }
    return BackupReview(records, rows.map { row ->
        val requiredKind = when (row.entry.kind) {
            Kind.MESSAGE, Kind.PROPOSAL -> Kind.SESSION
            Kind.FINANCE -> Kind.ACCOUNT.takeIf { row.entry.parent.isNotEmpty() }
            Kind.AUTOMATION_RUN -> Kind.AUTOMATION
            else -> null
        }
        if (row.status != RestoreStatus.ADD || requiredKind == null) row else {
            val parent = backupById[row.entry.parent]
            val available = if (parent == null) localById[row.entry.parent]?.kind == requiredKind
            else parent.entry.kind == requiredKind && parent.status in setOf(RestoreStatus.ADD, RestoreStatus.IDENTICAL)
            if (available) row else row.copy(status = RestoreStatus.RELATED)
        }
    })
}
