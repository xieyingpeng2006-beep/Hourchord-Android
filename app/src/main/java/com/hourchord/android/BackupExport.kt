package com.hourchord.android

import java.io.ByteArrayOutputStream
import java.io.InputStream

// Keep parent records and their direct children in the same selection.
internal enum class BackupGroup(val label: String) {
    PLANS("日程、待办、任务与项目"),
    CHAT("会话、消息与操作建议"),
    MEMORIES("私人记忆"),
    MONEY("账户与收支"),
    WRITING("日记与简报"),
    HISTORY("执行记录、提醒与用量"),
    MUSIC("音乐记录");

    companion object {
        fun of(entry: Entry) = when (entry.kind) {
            Kind.TODO, Kind.EVENT, Kind.TASK, Kind.PROJECT, Kind.AUTOMATION, Kind.AUTOMATION_RUN -> PLANS
            Kind.SESSION, Kind.MESSAGE, Kind.PROPOSAL -> CHAT
            Kind.MEMORY -> MEMORIES
            Kind.FINANCE, Kind.ACCOUNT, Kind.FINANCE_IMPORT -> MONEY
            Kind.JOURNAL, Kind.BRIEF -> WRITING
            Kind.AUDIT, Kind.REMINDER, Kind.USAGE -> HISTORY
            Kind.TRACK -> MUSIC
        }
    }
}

internal class PreparedBackup(val records: List<Entry>, val bytes: ByteArray) {
    fun verify(input: InputStream) {
        if (readBackup(input) != records) throw BackupFormatException("回读的记录与导出内容不一致。")
    }
}

internal fun Snapshot.prepareBackup(groups: Set<BackupGroup>): PreparedBackup {
    val records = entries.filter { BackupGroup.of(it) in groups }
    if (records.isEmpty()) throw BackupFormatException("请选择需要导出的记录。")
    if (records.size > BACKUP_LIMIT_RECORDS) throw BackupFormatException("超过 20,000 条，请减少勾选的类别，分次导出。")
    val output = ByteArrayOutputStream()
    fun append(part: String) {
        val bytes = part.toByteArray(Charsets.UTF_8)
        if (bytes.size > BACKUP_LIMIT_BYTES - output.size()) {
            throw BackupFormatException("超过 16 MiB，请减少勾选的类别，分次导出。")
        }
        output.write(bytes)
    }
    append("""{"version":1,"profile":{"name":${MiniJson.encode(option("name"))}},"records":[""")
    records.forEachIndexed { index, entry ->
        if (index > 0) append(",")
        append(MiniJson.encodeObject(mapOf(
            "id" to entry.id, "kind" to entry.kind.name, "title" to entry.title,
            "body" to entry.body, "tag" to entry.tag, "day" to entry.day, "parent" to entry.parent,
            "amount" to entry.amount, "flag" to entry.flag, "created_at" to entry.createdAt,
            "updated_at" to entry.updatedAt, "reminder" to entry.reminder, "reminder_set_at" to entry.reminderSetAt,
        )))
    }
    append("]}")
    // Use the actual importer before asking the provider to create a file.
    return PreparedBackup(records, output.toByteArray()).also { it.verify(it.bytes.inputStream()) }
}
