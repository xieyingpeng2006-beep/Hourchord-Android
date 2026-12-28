package com.hourchord.android

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.time.LocalDate
import java.time.ZoneId
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class Kind(val title: String) {
    TODO("待办"), EVENT("日程"), TASK("任务"), MEMORY("私人记忆"),
    PROPOSAL("待确认操作"), SESSION("会话"), MESSAGE("消息"),
    FINANCE("收支"), ACCOUNT("账户"), FINANCE_IMPORT("账单导入"),
    PROJECT("项目"), TRACK("音乐"), USAGE("模型用量"), AUDIT("执行记录"), REMINDER("提醒"),
    AUTOMATION("定时任务"), AUTOMATION_RUN("执行结果"), JOURNAL("日记"), BRIEF("简报"),
}

enum class MemoryType(val label: String) {
    PROFILE("个人画像"), GOAL("目标与计划"), PROJECT("项目与工作"),
    EVENT("经历与事件"), HABIT("行为与执行")
}

enum class TaskStatus(val label: String) {
    OPEN("待处理"), RUNNING("进行中"), PAUSED("已暂停"), DONE("已完成"), CANCELED("已取消");

    companion object {
        fun read(value: String) = entries.firstOrNull { it.name == value } ?: OPEN
    }
}

data class Entry(
    val kind: Kind,
    val title: String,
    val body: String = "",
    val tag: String = "",
    val day: String = "",
    val parent: String = "",
    val amount: Long = 0,
    val flag: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = createdAt,
    val id: String = UUID.randomUUID().toString(),
    val reminder: String = "",
    val reminderSetAt: Long = 0,
) {
    fun columns() = ContentValues().apply {
        put("id", id)
        put("kind", kind.name)
        put("title", title)
        put("body", body)
        put("tag", tag)
        put("day", day)
        put("parent", parent)
        put("amount", amount)
        put("flag", flag)
        put("created_at", createdAt)
        put("updated_at", updatedAt)
        put("reminder", reminder)
        put("reminder_set_at", reminderSetAt)
    }
}

data class Snapshot(
    val entries: List<Entry> = emptyList(),
    val options: Map<String, String> = emptyMap(),
    val syncDevices: List<SyncDevice> = emptyList(),
    val syncOutbox: List<SyncOutboxOp> = emptyList(),
    val syncConflicts: List<SyncConflict> = emptyList(),
) {
    private val byKind by lazy(LazyThreadSafetyMode.PUBLICATION) { entries.groupBy { it.kind } }
    private val byId by lazy(LazyThreadSafetyMode.PUBLICATION) { entries.associateBy { it.id } }
    operator fun get(kind: Kind) = byKind[kind].orEmpty()
    internal val removedMemorySources by lazy(LazyThreadSafetyMode.PUBLICATION) {
        get(Kind.AUDIT).filter { it.tag == MEMORY_SOURCE_REMOVED }.mapTo(hashSetOf()) { it.parent }
    }
    fun find(id: String) = byId[id]
    fun option(key: String) = options[key].orEmpty()
    fun agenda(today: LocalDate) = get(Kind.EVENT).filter { it.day == today.toString() }.sortedBy { it.tag }
    fun todayTodos(today: LocalDate) = get(Kind.TODO).filter { it.day.isEmpty() || it.day <= today.toString() }
    fun pending() = get(Kind.PROPOSAL).filter { it.tag == "pending" }
}

const val STORE_DB_VERSION = 3

val SYNC_V3_MIGRATION_STATEMENTS: List<String> = listOf(
    """CREATE TABLE IF NOT EXISTS sync_devices (
        id TEXT PRIMARY KEY NOT NULL,
        name TEXT NOT NULL,
        endpoint_url TEXT NOT NULL,
        encrypted_token TEXT NOT NULL,
        scopes TEXT NOT NULL,
        status TEXT NOT NULL,
        cursor TEXT NOT NULL DEFAULT '',
        paired_at INTEGER NOT NULL,
        last_sync_at INTEGER NOT NULL DEFAULT 0,
        last_error TEXT NOT NULL DEFAULT ''
    )""",
    """CREATE TABLE IF NOT EXISTS sync_meta (
        entry_id TEXT PRIMARY KEY NOT NULL,
        kind TEXT NOT NULL,
        version INTEGER NOT NULL DEFAULT 0,
        base_json TEXT NOT NULL DEFAULT '',
        origin_device_id TEXT NOT NULL DEFAULT '',
        deleted INTEGER NOT NULL DEFAULT 0,
        deleted_at INTEGER NOT NULL DEFAULT 0,
        dirty INTEGER NOT NULL DEFAULT 0,
        updated_at INTEGER NOT NULL DEFAULT 0
    )""",
    "CREATE INDEX IF NOT EXISTS sync_meta_kind_dirty ON sync_meta(kind, dirty)",
    """CREATE TABLE IF NOT EXISTS sync_outbox (
        op_id TEXT PRIMARY KEY NOT NULL,
        device_id TEXT NOT NULL,
        entry_id TEXT NOT NULL,
        kind TEXT NOT NULL,
        op_type TEXT NOT NULL,
        payload_json TEXT NOT NULL,
        base_version INTEGER NOT NULL DEFAULT 0,
        attempts INTEGER NOT NULL DEFAULT 0,
        last_error TEXT NOT NULL DEFAULT '',
        created_at INTEGER NOT NULL,
        updated_at INTEGER NOT NULL
    )""",
    "CREATE UNIQUE INDEX IF NOT EXISTS sync_outbox_device_entry ON sync_outbox(device_id, entry_id)",
    """CREATE TABLE IF NOT EXISTS sync_conflicts (
        id TEXT PRIMARY KEY NOT NULL,
        device_id TEXT NOT NULL,
        entry_id TEXT NOT NULL,
        kind TEXT NOT NULL,
        base_json TEXT NOT NULL,
        local_json TEXT NOT NULL,
        local_deleted INTEGER NOT NULL DEFAULT 0,
        remote_json TEXT NOT NULL,
        remote_deleted INTEGER NOT NULL DEFAULT 0,
        remote_version INTEGER NOT NULL DEFAULT 0,
        detected_at INTEGER NOT NULL,
        resolved INTEGER NOT NULL DEFAULT 0
    )""",
    "CREATE INDEX IF NOT EXISTS sync_conflicts_open ON sync_conflicts(resolved, device_id)",
)

// Must be called under Store.mutex. Never substitute a snapshot after an intervening publication.
internal inline fun snapshotForReminderCheck(initial: Snapshot?, current: Snapshot?, read: () -> Snapshot): Snapshot =
    initial?.takeIf { it === current } ?: read()

class Store private constructor(context: Context) : SQLiteOpenHelper(context, "hourchord.db", null, STORE_DB_VERSION) {
    companion object {
        @Volatile private var instance: Store? = null

        fun get(context: Context): Store = instance ?: synchronized(this) {
            instance ?: Store(context.applicationContext).also { instance = it }
        }
    }

    private val reminders = ReminderScheduler(context)
    private val mutex = Mutex()
    private val mutableState = MutableStateFlow<Snapshot?>(null)
    val state = mutableState.asStateFlow()

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE entries (
            id TEXT PRIMARY KEY NOT NULL, kind TEXT NOT NULL, title TEXT NOT NULL,
            body TEXT NOT NULL, tag TEXT NOT NULL, day TEXT NOT NULL, parent TEXT NOT NULL,
            amount INTEGER NOT NULL, flag INTEGER NOT NULL, created_at INTEGER NOT NULL,
            updated_at INTEGER NOT NULL,
            reminder TEXT NOT NULL DEFAULT '', reminder_set_at INTEGER NOT NULL DEFAULT 0
        )""")
        db.execSQL("CREATE INDEX entries_kind_parent ON entries(kind, parent, created_at)")
        db.execSQL("CREATE TABLE options (key TEXT PRIMARY KEY NOT NULL, value TEXT NOT NULL)")
        SYNC_V3_MIGRATION_STATEMENTS.forEach(db::execSQL)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        check(oldVersion in 1 until STORE_DB_VERSION && newVersion == STORE_DB_VERSION) {
            "Missing database migration $oldVersion to $newVersion"
        }
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE entries ADD COLUMN reminder TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE entries ADD COLUMN reminder_set_at INTEGER NOT NULL DEFAULT 0")
        }
        if (oldVersion < 3) {
            SYNC_V3_MIGRATION_STATEMENTS.forEach(db::execSQL)
        }
    }

    suspend fun load(): Snapshot = withContext(Dispatchers.IO) {
        mutex.withLock {
            val db = writableDatabase
            db.transaction { ensureLocalDeviceId() }
            publish(db)
        }
    }

    suspend fun writeOption(key: String, value: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val db = writableDatabase
            db.transaction { option(key, value) }
            val current = mutableState.value
            if (current == null) {
                publish(db)
            } else if (current.options[key] != value) {
                mutableState.value = current.copy(options = current.options + (key to value))
            }
        }
    }

    suspend fun write(scheduledWorkChanged: Boolean = false, block: SQLiteDatabase.() -> Unit) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val db = writableDatabase
            db.transaction(block)
            val snapshot = publish(db)
            if (scheduledWorkChanged) reminders.schedule(snapshot)
        }
    }

    internal suspend fun reviewBackup(records: List<Entry>): BackupReview = withContext(Dispatchers.IO) {
        mutex.withLock { writableDatabase.inspectBackup(records) }
    }

    internal suspend fun restoreBackup(review: BackupReview): BackupReview = withContext(Dispatchers.IO) {
        mutex.withLock {
            val db = writableDatabase
            var restored: Snapshot? = null
            val current = db.applyReviewedBackup(review) {
                val after = read(db)
                review.additions.forEach { expected ->
                    val actual = after.find(expected.id)
                    // 来源不可验证时，恢复事务会主动解除关联并写入审计。
                    val detached = expected.kind == Kind.MEMORY && expected.parent.isNotBlank() &&
                        expected.id in after.removedMemorySources && actual == expected.copy(parent = "")
                    check(actual == expected || detached) { "恢复记录核对失败" }
                }
                restored = after
            }
            restored?.let { mutableState.value = it }
            current
        }
    }

    suspend fun refreshScheduledWork(initial: Snapshot? = null) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val db = writableDatabase
            val snapshot = snapshotForReminderCheck(initial, mutableState.value) { read(db) }
            val now = System.currentTimeMillis()
            val zone = ZoneId.systemDefault()
            val day = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
            val due = pendingReminders(snapshot, now, zone).takeWhile { it.atMillis <= now }
            val runs = snapshot.automationsDueOrNext(now, zone).takeWhile { it.atMillis <= now }.map { slot ->
                slot.rule to automationResult(slot.rule, snapshot, now, slot.slot, zone)
            }
            if (due.isNotEmpty() || runs.isNotEmpty()) {
                db.transaction {
                    due.forEach { save(it.receipt(now)) }
                    runs.forEach { (rule, run) ->
                        save(run)
                        automationBrief(rule.template, run, day)?.let { save(it) }
                    }
                }
            }
            // 无到期事项时沿用刚读出的快照，避免前台补检重复加载整库。
            val updated = if (due.isEmpty() && runs.isEmpty()) snapshot.also { mutableState.value = it } else publish(db)
            reminders.schedule(updated)
            if (snapshot.option("system_reminders") != "off" &&
                !snapshot.isAppPermissionLocallyDisabled(PERM_KEY_NOTIFICATIONS)
            ) {
                due.forEach { reminders.post(it.id, "你有一项${it.item.kind.title}提醒") }
                runs.filter { it.first.notifyWhenDone }.forEach { (_, run) ->
                    reminders.post(run.id, "有一条新的定时任务执行结果")
                }
            }
        }
    }

    suspend fun runAutomation(id: String): Entry? = withContext(Dispatchers.IO) {
        mutex.withLock {
            val db = writableDatabase
            val snapshot = read(db)
            val rule = snapshot.find(id)?.let(AutomationRule::from) ?: return@withLock null
            val zone = ZoneId.systemDefault()
            val now = System.currentTimeMillis()
            val day = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
            val result = automationResult(rule, snapshot, now, zone = zone)
            db.transaction {
                save(result)
                automationBrief(rule.template, result, day)?.let { save(it) }
            }
            publish(db)
            result
        }
    }

    suspend fun captureBrief(period: BriefPeriod): Entry = withContext(Dispatchers.IO) {
        mutex.withLock {
            val db = writableDatabase
            val snapshot = read(db)
            val now = System.currentTimeMillis()
            val day = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDate()
            val report = manualBrief(snapshot, day, period, now)
            if (snapshot.find(report.id) == null) {
                db.transaction { save(report) }
                publish(db)
            }
            report
        }
    }

    private fun publish(db: SQLiteDatabase) = read(db).also { mutableState.value = it }

    private fun read(db: SQLiteDatabase): Snapshot = db.readSnapshot()
}

internal fun SQLiteDatabase.readSnapshot(): Snapshot {
    val entries = readEntries()
    val options = query("options", null, null, null, null, null, null).use { cursor ->
        buildMap { while (cursor.moveToNext()) put(cursor.getString(0), cursor.getString(1)) }
    }
    val devices = allSyncDevices()
    val outbox = query("sync_outbox", null, null, null, null, null, "created_at ASC").use { cursor ->
        buildList { while (cursor.moveToNext()) add(cursor.syncOutboxOp()) }
    }
    val conflicts = query("sync_conflicts", null, "resolved = 0", null, null, null, "detected_at DESC").use { cursor ->
        buildList { while (cursor.moveToNext()) add(cursor.syncConflict()) }
    }
    return Snapshot(entries, options, devices, outbox, conflicts)
}

internal data class RemoteTurnCommitResult(
    val committed: Boolean,
    val droppedStaleReply: Boolean = false,
)

/**
 * 远程回复落库的最终原子门禁：
 * 在 SQLite 写事务内复核当前模型、会话、原消息及全部授权范围；
 * 若在途期间发生撤权、换模型或删会话，则彻底丢弃迟到的回复/提案/用量，并复位待上传图片标记。
 */
internal fun SQLiteDatabase.commitRemoteModelTurn(
    initialScope: Snapshot,
    profile: ModelProfile?,
    source: String?,
    sessionId: String,
    turn: Entry,
    replyId: String,
    result: ModelResult,
    uploadedPhotos: List<Entry>,
    hasImageUploads: Boolean,
    proposals: List<Proposal>,
    deviceProposals: List<DeviceProposal>,
    hostedRequest: HostedWebRequest?,
    usageEntry: Entry?,
    extraScopeValid: Boolean = true,
): RemoteTurnCommitResult {
    fun clearPendingPhotoFlags() {
        uploadedPhotos.forEach { photo ->
            val currentPhoto = entry(photo.id)
            if (currentPhoto != null && currentPhoto.kind == Kind.MESSAGE && currentPhoto.tag == "image" && currentPhoto.flag) {
                save(currentPhoto.copy(flag = false))
            }
        }
    }

    val current = readSnapshot()
    val scopeStillValid = extraScopeValid && initialScope.remoteReplyScopeValid(current, profile, sessionId, turn)
    return when (result) {
        is ModelResult.Reply -> {
            if (!scopeStillValid || profile == null || source == null) {
                clearPendingPhotoFlags()
                return RemoteTurnCommitResult(committed = false, droppedStaleReply = true)
            }
            save(turn.copy(title = source))
            val webMeta = if (hostedRequest != null && (
                    result.serverToolCallsJson != null || result.annotationsJson != null ||
                        result.toolCallsJson != null || result.searchInfoJson != null
                )
            ) {
                encodeWebMeta(
                    hostedRequest.mode,
                    result.serverToolCallsJson.orEmpty(),
                    hostedRequest.kind,
                    result.annotationsJson,
                    result.toolCallsJson,
                    result.searchInfoJson,
                )
            } else ""
            save(Entry(Kind.MESSAGE, source, result.text, "remote", parent = sessionId, id = replyId, reminder = webMeta))
            usageEntry?.let(::save)
            if (result.toolsUnsupported) {
                option(MODEL_NO_TOOLS_OPTION_PREFIX + profile.context, "1")
            }
            if (hasImageUploads && uploadedPhotos.isNotEmpty()) {
                uploadedPhotos.forEach { photo ->
                    val currentPhoto = entry(photo.id)
                    if (currentPhoto != null && currentPhoto.kind == Kind.MESSAGE && currentPhoto.tag == "image") {
                        save(currentPhoto.copy(flag = false, reminder = profile.name))
                    }
                }
            }
            var idx = 0
            proposals.forEach { draft ->
                save(
                    Entry(
                        Kind.PROPOSAL,
                        draft.title,
                        draft.encodeForApproval(),
                        "pending",
                        draft.kind.name,
                        sessionId,
                        id = proposalIdFor(replyId, idx++),
                    ),
                )
            }
            deviceProposals.forEach { dp ->
                save(
                    Entry(
                        Kind.PROPOSAL,
                        dp.title,
                        dp.encodeForApproval(),
                        "pending",
                        DEVICE_PROPOSAL_DAY,
                        sessionId,
                        id = proposalIdFor(replyId, idx++),
                    ),
                )
            }
            RemoteTurnCommitResult(committed = true, droppedStaleReply = false)
        }
        is ModelResult.Failure -> {
            clearPendingPhotoFlags()
            val canAttachError = current.find(sessionId)?.kind == Kind.SESSION &&
                current.find(turn.id) == turn &&
                (profile == null || current.activeModelProfile() == profile)
            if (canAttachError) {
                save(Entry(Kind.MESSAGE, "", result.reason, "error", parent = sessionId))
            }
            RemoteTurnCommitResult(committed = false, droppedStaleReply = !scopeStillValid)
        }
    }
}

private fun SQLiteDatabase.readEntries(): List<Entry> =
    query("entries", null, null, null, null, null, "created_at DESC, rowid DESC").use { cursor ->
        buildList { while (cursor.moveToNext()) add(cursor.entry()) }
    }

internal fun SQLiteDatabase.inspectBackup(records: List<Entry>): BackupReview {
    val syncKinds = SyncScope.entries.map { it.kind.name }
    val placeholders = syncKinds.joinToString(", ") { "?" }
    val deletedEntries = query(
        "sync_meta", arrayOf("entry_id"), "kind IN ($placeholders) AND deleted = 1", syncKinds.toTypedArray(),
        null, null, null,
    ).use { cursor -> buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) } }
    return reviewBackup(records, readEntries(), deletedEntries)
}

@JvmOverloads
internal fun SQLiteDatabase.applyReviewedBackup(review: BackupReview, beforeCommit: () -> Unit = {}): BackupReview {
    var current = review
    transaction {
        current = inspectBackup(review.records)
        if (current.rows != review.rows) return@transaction
        val additions = current.additions
        if (additions.isEmpty()) return@transaction
        val now = System.currentTimeMillis()
        additions.forEach { item ->
            insertOrThrow("entries", null, item.columns())
            recordLocalSyncChange(item, deleted = false, now = now)
        }
        // 只认同一份备份中可核对的建议及会话。仅本机存在的同 ID 会话可能已被复用。
        val imported = current.rows.associateBy { it.entry.id }
        fun verified(id: String) = imported[id]?.takeIf {
            it.status == RestoreStatus.ADD || it.status == RestoreStatus.IDENTICAL
        }?.entry
        for (memory in additions) {
            if (memory.kind != Kind.MEMORY || memory.parent.isBlank()) continue
            val source = verified(memory.parent)
            if (source == null || !source.isMemorySourceFor(memory) || verified(source.parent)?.kind != Kind.SESSION) {
                detachMemorySource(memory.id, memory.parent)
            }
        }
        beforeCommit()
    }
    return current
}

data class RemoteApplyStats(
    val applied: Int = 0,
    val deleted: Int = 0,
    val autoMerged: Int = 0,
    val conflicts: Int = 0,
    val dismissedReminderIds: List<String> = emptyList(),
)

private fun SQLiteDatabase.transaction(block: SQLiteDatabase.() -> Unit) {
    beginTransaction()
    try {
        block()
        setTransactionSuccessful()
    } finally {
        endTransaction()
    }
}

fun SQLiteDatabase.save(entry: Entry) {
    val values = entry.columns()
    if (update("entries", values, "id = ?", arrayOf(entry.id)) == 0) insertOrThrow("entries", null, values)
}

internal fun SQLiteDatabase.recordFavoriteOrderAdded(
    keys: List<String>,
    nowMillis: Long = System.currentTimeMillis(),
    reverseBatchOrder: Boolean = false,
) {
    if (keys.isEmpty()) return
    val current = parseFavoriteOrder(readOption(MUSIC_COMBINED_FAVORITES_ORDER_OPTION))
    val next = prependFavoriteOrderKeys(current, keys, nowMillis = nowMillis, reverseBatchOrder = reverseBatchOrder)
    option(MUSIC_COMBINED_FAVORITES_ORDER_OPTION, encodeFavoriteOrder(next))
}

internal fun SQLiteDatabase.recordFavoriteOrderRemoved(removedKeys: Set<String>) {
    if (removedKeys.isEmpty()) return
    val raw = readOption(MUSIC_COMBINED_FAVORITES_ORDER_OPTION)
    if (raw.isBlank()) return
    val current = parseFavoriteOrder(raw)
    val kept = current.filterNot { it.first in removedKeys }
    if (kept.size != current.size) {
        option(MUSIC_COMBINED_FAVORITES_ORDER_OPTION, encodeFavoriteOrder(kept))
    }
}

internal fun SQLiteDatabase.incrementMusicPlayCount(compositeKey: String) {
    val clean = compositeKey.trim()
    if (clean.isEmpty()) return
    val counts = parseMusicPlayCounts(readOption(MUSIC_PLAY_COUNTS_OPTION)).toMutableMap()
    counts[clean] = (counts[clean] ?: 0).coerceAtMost(Int.MAX_VALUE - 1) + 1
    option(MUSIC_PLAY_COUNTS_OPTION, encodeMusicPlayCounts(counts))
}

internal fun SQLiteDatabase.updateOnlineFavorites(
    added: List<OnlineMusicTrack> = emptyList(),
    removed: Set<String> = emptySet(),
    reverseBatchOrder: Boolean = false,
    updateOrder: Boolean = true,
) {
    val existingList = parseOnlineFavoriteKeys(readOption(MUSIC_ONLINE_FAVORITES_OPTION)).filterNot { it in removed }
    val existingSet = existingList.toHashSet()
    val newlyAdded = ArrayList<String>()
    val tracks = parseOnlineFavoriteTracks(readOption(MUSIC_FAVORITE_TRACKS_OPTION))
        .filterKeys { it in existingSet }.toMutableMap()
    added.filter { it.source != MusicTrackSource.LOCAL }.forEach { track ->
        val key = track.compositeKey
        if (key !in existingSet && key !in newlyAdded) {
            newlyAdded.add(key)
        }
        tracks[key] = track
    }
    val orderedNew = if (reverseBatchOrder) newlyAdded.asReversed() else newlyAdded
    val nextKeys = orderedNew + existingList
    option(MUSIC_ONLINE_FAVORITES_OPTION, nextKeys.joinToString("\n"))
    option(MUSIC_FAVORITE_TRACKS_OPTION, MiniJson.encode(tracks.values.map { it.toJsonMap() }))
    if (updateOrder) {
        if (removed.isNotEmpty()) recordFavoriteOrderRemoved(removed)
        if (newlyAdded.isNotEmpty()) {
            recordFavoriteOrderAdded(newlyAdded, reverseBatchOrder = reverseBatchOrder)
        }
    }
}

fun SQLiteDatabase.option(key: String, value: String) {
    val values = ContentValues().apply {
        put("key", key)
        put("value", value)
    }
    insertWithOnConflict("options", null, values, SQLiteDatabase.CONFLICT_REPLACE)
}

fun SQLiteDatabase.readOption(key: String): String =
    query("options", arrayOf("value"), "key = ?", arrayOf(key), null, null, null).use {
        if (it.moveToFirst()) it.getString(0) else ""
    }

fun SQLiteDatabase.ensureLocalDeviceId(): String {
    val existing = readOption(LOCAL_DEVICE_ID_OPTION)
    if (existing.isNotBlank()) return existing
    val created = UUID.randomUUID().toString()
    option(LOCAL_DEVICE_ID_OPTION, created)
    return created
}

fun SQLiteDatabase.entry(id: String): Entry? =
    query("entries", null, "id = ?", arrayOf(id), null, null, null).use { if (it.moveToFirst()) it.entry() else null }

fun SQLiteDatabase.allSyncDevices(): List<SyncDevice> =
    query("sync_devices", null, null, null, null, null, "paired_at DESC").use { cursor ->
        buildList { while (cursor.moveToNext()) add(cursor.syncDevice()) }
    }

fun SQLiteDatabase.syncDevice(id: String): SyncDevice? =
    query("sync_devices", null, "id = ?", arrayOf(id), null, null, null).use {
        if (it.moveToFirst()) it.syncDevice() else null
    }

fun SQLiteDatabase.saveSyncDevice(device: SyncDevice) {
    val values = ContentValues().apply {
        put("id", device.id)
        put("name", device.name)
        put("endpoint_url", device.endpointUrl)
        put("encrypted_token", device.encryptedToken)
        put("scopes", SyncScope.encodeSet(device.scopes))
        put("status", device.status.code)
        put("cursor", device.cursor)
        put("paired_at", device.pairedAt)
        put("last_sync_at", device.lastSyncAt)
        put("last_error", device.lastError)
    }
    insertWithOnConflict("sync_devices", null, values, SQLiteDatabase.CONFLICT_REPLACE)
}

fun SQLiteDatabase.deleteSyncDevice(id: String) {
    delete("sync_outbox", "device_id = ?", arrayOf(id))
    delete("sync_conflicts", "device_id = ?", arrayOf(id))
    delete("sync_devices", "id = ?", arrayOf(id))
}

fun SQLiteDatabase.syncMeta(entryId: String): SyncMeta? =
    query("sync_meta", null, "entry_id = ?", arrayOf(entryId), null, null, null).use {
        if (it.moveToFirst()) it.syncMeta() else null
    }

fun SQLiteDatabase.saveSyncMeta(meta: SyncMeta) {
    val values = ContentValues().apply {
        put("entry_id", meta.entryId)
        put("kind", meta.kind.name)
        put("version", meta.version)
        put("base_json", meta.baseJson)
        put("origin_device_id", meta.originDeviceId)
        put("deleted", if (meta.deleted) 1 else 0)
        put("deleted_at", meta.deletedAt)
        put("dirty", if (meta.dirty) 1 else 0)
        put("updated_at", meta.updatedAt)
    }
    insertWithOnConflict("sync_meta", null, values, SQLiteDatabase.CONFLICT_REPLACE)
}

fun SQLiteDatabase.outboxOpsForDevice(deviceId: String): List<SyncOutboxOp> =
    query("sync_outbox", null, "device_id = ?", arrayOf(deviceId), null, null, "created_at ASC").use { cursor ->
        buildList { while (cursor.moveToNext()) add(cursor.syncOutboxOp()) }
    }

fun SQLiteDatabase.outboxOpForEntry(deviceId: String, entryId: String): SyncOutboxOp? =
    query("sync_outbox", null, "device_id = ? AND entry_id = ?", arrayOf(deviceId, entryId), null, null, null).use {
        if (it.moveToFirst()) it.syncOutboxOp() else null
    }

fun SQLiteDatabase.saveOutboxOp(op: SyncOutboxOp) {
    delete("sync_outbox", "device_id = ? AND entry_id = ?", arrayOf(op.deviceId, op.entryId))
    val values = ContentValues().apply {
        put("op_id", op.opId)
        put("device_id", op.deviceId)
        put("entry_id", op.entryId)
        put("kind", op.kind.name)
        put("op_type", op.opType)
        put("payload_json", op.payloadJson)
        put("base_version", op.baseVersion)
        put("attempts", op.attempts)
        put("last_error", op.lastError)
        put("created_at", op.createdAt)
        put("updated_at", op.updatedAt)
    }
    insertOrThrow("sync_outbox", null, values)
}

fun SQLiteDatabase.deleteOutboxOp(opId: String) {
    delete("sync_outbox", "op_id = ?", arrayOf(opId))
}

fun SQLiteDatabase.syncConflict(id: String): SyncConflict? =
    query("sync_conflicts", null, "id = ?", arrayOf(id), null, null, null).use {
        if (it.moveToFirst()) it.syncConflict() else null
    }

fun SQLiteDatabase.saveSyncConflict(conflict: SyncConflict) {
    val values = ContentValues().apply {
        put("id", conflict.id)
        put("device_id", conflict.deviceId)
        put("entry_id", conflict.entryId)
        put("kind", conflict.kind.name)
        put("base_json", conflict.baseJson)
        put("local_json", conflict.localJson)
        put("local_deleted", if (conflict.localDeleted) 1 else 0)
        put("remote_json", conflict.remoteJson)
        put("remote_deleted", if (conflict.remoteDeleted) 1 else 0)
        put("remote_version", conflict.remoteVersion)
        put("detected_at", conflict.detectedAt)
        put("resolved", if (conflict.resolved) 1 else 0)
    }
    insertWithOnConflict("sync_conflicts", null, values, SQLiteDatabase.CONFLICT_REPLACE)
}

fun SQLiteDatabase.closeConflictsForEntry(deviceId: String, entryId: String, kind: Kind? = null) {
    if (kind == Kind.MEMORY) {
        delete("sync_conflicts", "device_id = ? AND entry_id = ? AND kind = ?", arrayOf(deviceId, entryId, kind.name))
        return
    }
    val values = ContentValues().apply { put("resolved", 1) }
    update("sync_conflicts", values, "device_id = ? AND entry_id = ? AND resolved = 0", arrayOf(deviceId, entryId))
}

fun SQLiteDatabase.moveFinanceAccountLinks(accountId: String, now: Long, destination: String = "") {
    val transactions = query(
        "entries", null, "kind = ? AND parent = ?", arrayOf(Kind.FINANCE.name, accountId), null, null, null,
    ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.entry()) } }
    transactions.forEach { item ->
        val updated = item.copy(parent = destination, updatedAt = now)
        save(updated)
        recordLocalSyncChange(updated, deleted = false, now = now)
    }
}

fun SQLiteDatabase.withLiveFinanceAccount(payload: SyncPayload): SyncPayload {
    val accountId = payload.accountId?.takeIf { it.isNotEmpty() } ?: return payload
    val account = entry(accountId)
    val accountMeta = syncMeta(accountId)
    return if (account?.let { it.kind != Kind.ACCOUNT } == true ||
        (account == null && accountMeta?.kind == Kind.ACCOUNT && accountMeta.deleted)
    ) payload.withoutFinanceAccount() else payload
}

fun SQLiteDatabase.recordLocalSyncChange(
    item: Entry,
    deleted: Boolean,
    now: Long,
) {
    val kind = item.kind
    if (SyncScope.forKind(kind) == null) return
    val entryId = item.id
    val localDeviceId = ensureLocalDeviceId()
    val previous = syncMeta(entryId)
    val baseVersion = previous?.version ?: 0L
    val nextMeta = SyncMeta(
        entryId = entryId,
        kind = kind,
        version = baseVersion,
        baseJson = tombstoneBaseJson(kind, deleted, previous?.baseJson.orEmpty()),
        originDeviceId = localDeviceId,
        deleted = deleted,
        deletedAt = if (deleted) now else 0L,
        dirty = true,
        updatedAt = now,
    )
    saveSyncMeta(nextMeta)
    val opType = if (deleted) SYNC_OP_DELETE else SYNC_OP_UPSERT
    val payloadJson = if (deleted) "" else SyncPayload.fromEntry(item).toJson()
    allSyncDevices().filter { it.supports(kind) }.forEach { device ->
        saveOutboxOp(
            SyncOutboxOp(
                opId = newSyncId(),
                deviceId = device.id,
                entryId = entryId,
                kind = kind,
                opType = opType,
                payloadJson = payloadJson,
                baseVersion = baseVersion,
                attempts = 0,
                lastError = "",
                createdAt = now,
                updatedAt = now,
            ),
        )
    }
}

fun SQLiteDatabase.seedDeviceSyncOutbox(deviceId: String, kind: Kind, now: Long) {
    val localDeviceId = ensureLocalDeviceId()
    val entries = query("entries", null, "kind = ?", arrayOf(kind.name), null, null, "created_at ASC").use { cursor ->
        buildList { while (cursor.moveToNext()) add(cursor.entry()) }
    }
    entries.forEach { item ->
        val meta = syncMeta(item.id) ?: SyncMeta(
            entryId = item.id,
            kind = kind,
            version = 0L,
            baseJson = "",
            originDeviceId = localDeviceId,
            deleted = false,
            deletedAt = 0L,
            dirty = true,
            updatedAt = now,
        ).also(::saveSyncMeta)
        saveOutboxOp(
            SyncOutboxOp(
                opId = newSyncId(),
                deviceId = deviceId,
                entryId = item.id,
                kind = kind,
                opType = SYNC_OP_UPSERT,
                payloadJson = SyncPayload.fromEntry(item).toJson(),
                baseVersion = meta.version,
                attempts = 0,
                lastError = "",
                createdAt = now,
                updatedAt = now,
            ),
        )
    }
    val tombstones = query(
        "sync_meta",
        null,
        "kind = ? AND deleted = 1 AND dirty = 1",
        arrayOf(kind.name),
        null,
        null,
        null,
    ).use { cursor ->
        buildList { while (cursor.moveToNext()) add(cursor.syncMeta()) }
    }
    tombstones.forEach { meta ->
        saveOutboxOp(
            SyncOutboxOp(
                opId = newSyncId(),
                deviceId = deviceId,
                entryId = meta.entryId,
                kind = kind,
                opType = SYNC_OP_DELETE,
                payloadJson = "",
                baseVersion = meta.version,
                attempts = 0,
                lastError = "",
                createdAt = now,
                updatedAt = now,
            ),
        )
    }
}

// 来源只在本机保存。删除对话不等于用户要求删除已确认的独立记忆。
private const val MEMORY_SOURCE_REMOVED = "memory-source-removed"

// 与 removeChatProposals 使用相同的关联范围，失效或旧格式建议也会解除关联。
internal fun Snapshot.sessionMemories(sessionId: String): List<Entry> {
    if (find(sessionId)?.kind != Kind.SESSION) return emptyList()
    return get(Kind.MEMORY).filter { memory ->
        memory.parent.isNotBlank() && find(memory.parent)?.let {
            it.kind == Kind.PROPOSAL && it.parent == sessionId
        } == true
    }
}

internal fun Snapshot.memorySourceLabel(memory: Entry): String = when {
    memory.parent.isNotBlank() -> if (find(memory.parent)?.isMemorySourceFor(memory) == true)
        "已确认建议" else "原建议不可用"
    memory.id in removedMemorySources -> "原建议不可用"
    else -> "手动录入"
}

private fun SQLiteDatabase.detachMemorySource(memoryId: String, sourceId: String) {
    val changed = update("entries", ContentValues().apply { put("parent", "") },
        "id = ? AND kind = ? AND parent = ?", arrayOf(memoryId, Kind.MEMORY.name, sourceId))
    if (changed != 0) {
        save(Entry(Kind.AUDIT, "原建议不可用，保留记忆", tag = MEMORY_SOURCE_REMOVED, parent = memoryId))
    }
}

// 整个操作在调用方的写事务内。按消息 ID 精确匹配，避免导入的 % 或 _ 被当成通配符。
internal fun SQLiteDatabase.removeChatProposals(sessionId: String, messageIds: Set<String>? = null) {
    val sourceIds = query("entries", arrayOf("id"), "kind = ? AND parent = ?",
        arrayOf(Kind.PROPOSAL.name, sessionId), null, null, null).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                val id = cursor.getString(0)
                if (messageIds == null || proposalMessageId(id)?.first in messageIds) add(id)
            }
        }
    }
    for (batch in sourceIds.chunked(400)) {
        val slots = batch.joinToString(",") { "?" }
        val linked = query("entries", arrayOf("id", "parent"), "kind = ? AND parent IN ($slots)",
            (listOf(Kind.MEMORY.name) + batch).toTypedArray(), null, null, null).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getString(0) to cursor.getString(1)) }
        }
        for ((id, source) in linked) detachMemorySource(id, source)
        delete("entries", "kind = ? AND parent = ? AND id IN ($slots)",
            (listOf(Kind.PROPOSAL.name, sessionId) + batch).toTypedArray())
    }
}

// 手动删除、助手确认、同步墓碑和冲突处理共用清理路径。保留用户原话及可能包含其他内容的模型回答。
internal fun SQLiteDatabase.clearMemoryRelations(memory: Entry?, id: String = requireNotNull(memory).id) {
    delete("entries", "parent = ? AND kind = ?", arrayOf(id, Kind.AUDIT.name))
    delete("sync_conflicts", "entry_id = ? AND kind = ?", arrayOf(id, Kind.MEMORY.name))
    val sourceId = memory?.parent?.takeIf(String::isNotBlank) ?: return
    val source = entry(sourceId) ?: return
    if (!source.isMemorySourceFor(memory)) return
    if (query("entries", arrayOf("id"), "parent = ? AND kind = ?", arrayOf(sourceId, Kind.MEMORY.name),
            null, null, null, "1").use { it.moveToFirst() }) return
    delete("entries", "id = ? AND kind = ?", arrayOf(sourceId, Kind.PROPOSAL.name))
    val messageId = proposalMessageId(sourceId)?.first ?: return
    val message = entry(messageId) ?: return
    if (message.kind != Kind.MESSAGE || message.tag != "agent" || message.parent != source.parent) return
    val siblings = query("entries", arrayOf("id"), "parent = ? AND kind = ?",
        arrayOf(source.parent, Kind.PROPOSAL.name), null, null, null).use { cursor ->
        var found = false
        while (!found && cursor.moveToNext()) found = proposalMessageId(cursor.getString(0))?.first == messageId
        found
    }
    if (!siblings) delete("entries", "id = ?", arrayOf(messageId))
}

internal fun Entry.isMemorySourceFor(memory: Entry): Boolean =
    memory.kind == Kind.MEMORY && memory.parent == id && kind == Kind.PROPOSAL &&
        tag == "accepted" && day == Kind.MEMORY.name && readAgentProposal()?.delete == false

fun SQLiteDatabase.applyRemoteSyncOutcome(
    device: SyncDevice,
    remote: RemoteSyncRecord,
    now: Long,
): RemoteApplyStats {
    val deviceId = device.id
    val kind = remote.kind
    val localEntry = entry(remote.entryId)
    val meta = syncMeta(remote.entryId)
    require(localEntry == null || localEntry.kind == kind) { "Sync entry kind mismatch" }
    require(meta == null || meta.kind == kind) { "Sync metadata kind mismatch" }
    val hasBlockingConflict = query(
        "sync_conflicts", arrayOf("id"), "device_id = ? AND entry_id = ? AND resolved = 0 AND remote_version >= ?",
        arrayOf(deviceId, remote.entryId, remote.version.toString()), null, null, null, "1",
    ).use { it.moveToFirst() }
    if (hasBlockingConflict) return RemoteApplyStats()
    val syncFinanceAccount = device.supports(Kind.ACCOUNT)
    val applicable = remote.copy(payload = remote.payload?.let(::withLiveFinanceAccount))
    return when (val outcome = reconcileSyncRecord(localEntry, meta, applicable, syncFinanceAccount)) {
        is SyncMergeOutcome.NoOp -> {
            if (meta != null && outcome.version > meta.version) {
                saveSyncMeta(meta.copy(version = outcome.version, updatedAt = now))
            }
            RemoteApplyStats()
        }
        is SyncMergeOutcome.ApplyRemote -> {
            val saved = outcome.payload.toEntry(remote.entryId, localEntry, now, syncFinanceAccount)
            save(saved)
            when (kind) {
                Kind.TASK -> save(Entry(Kind.AUDIT, if (localEntry == null) "同步创建任务" else "同步更新任务",
                    "状态：${TaskStatus.read(saved.tag).label}", tag = kind.name, parent = saved.id, createdAt = now, updatedAt = now))
                Kind.MEMORY -> save(Entry(Kind.AUDIT, if (localEntry == null) "同步登记记忆" else "同步更新记忆",
                    "", tag = kind.name, parent = saved.id, createdAt = now, updatedAt = now))
                Kind.ACCOUNT -> save(Entry(Kind.AUDIT, if (localEntry == null) "同步创建账户" else "同步更新账户",
                    "${saved.tag} · 期初 ${formatMoney(saved.amount)}", tag = kind.name, parent = saved.id, createdAt = now, updatedAt = now))
                else -> Unit
            }
            saveSyncMeta(
                SyncMeta(
                    entryId = remote.entryId,
                    kind = kind,
                    version = outcome.version,
                    baseJson = outcome.payload.toJson(),
                    originDeviceId = remote.originDeviceId.ifBlank { deviceId },
                    deleted = false,
                    deletedAt = 0L,
                    dirty = false,
                    updatedAt = now,
                ),
            )
            delete("sync_outbox", "device_id = ? AND entry_id = ?", arrayOf(deviceId, remote.entryId))
            closeConflictsForEntry(deviceId, remote.entryId, kind)
            RemoteApplyStats(applied = 1)
        }
        is SyncMergeOutcome.ApplyRemoteDelete -> {
            val reminderIds = query(
                "entries",
                arrayOf("id"),
                "parent = ? AND kind = ?",
                arrayOf(remote.entryId, Kind.REMINDER.name),
                null,
                null,
                null,
            ).use { cursor ->
                buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
            }
            delete("entries", "id = ? AND kind = ?", arrayOf(remote.entryId, kind.name))
            delete("entries", "parent = ? AND kind = ?", arrayOf(remote.entryId, Kind.REMINDER.name))
            when (kind) {
                Kind.MEMORY -> {
                    clearMemoryRelations(localEntry, remote.entryId)
                    delete("sync_conflicts", "entry_id = ? AND kind = ?", arrayOf(remote.entryId, kind.name))
                }
                Kind.TASK -> if (localEntry != null) {
                    save(Entry(Kind.AUDIT, "同步删除任务", "", tag = kind.name, parent = remote.entryId, createdAt = now, updatedAt = now))
                }
                Kind.ACCOUNT -> {
                    moveFinanceAccountLinks(remote.entryId, now)
                    if (localEntry != null) {
                        save(Entry(Kind.AUDIT, "同步删除账户", "", tag = kind.name, parent = remote.entryId, createdAt = now, updatedAt = now))
                    }
                }
                else -> Unit
            }
            saveSyncMeta(
                SyncMeta(
                    entryId = remote.entryId,
                    kind = kind,
                    version = outcome.version,
                    baseJson = "",
                    originDeviceId = remote.originDeviceId.ifBlank { deviceId },
                    deleted = true,
                    deletedAt = outcome.deletedAt,
                    dirty = false,
                    updatedAt = now,
                ),
            )
            delete("sync_outbox", "device_id = ? AND entry_id = ?", arrayOf(deviceId, remote.entryId))
            closeConflictsForEntry(deviceId, remote.entryId, kind)
            RemoteApplyStats(deleted = if (localEntry != null) 1 else 0, dismissedReminderIds = reminderIds)
        }
        is SyncMergeOutcome.Converged -> {
            saveSyncMeta(
                SyncMeta(
                    entryId = remote.entryId,
                    kind = kind,
                    version = outcome.version,
                    baseJson = outcome.payload?.toJson().orEmpty(),
                    originDeviceId = remote.originDeviceId.ifBlank { deviceId },
                    deleted = outcome.deleted,
                    deletedAt = if (outcome.deleted) now else 0L,
                    dirty = false,
                    updatedAt = now,
                ),
            )
            delete("sync_outbox", "device_id = ? AND entry_id = ?", arrayOf(deviceId, remote.entryId))
            if (kind == Kind.MEMORY && outcome.deleted) {
                delete("sync_conflicts", "entry_id = ? AND kind = ?", arrayOf(remote.entryId, kind.name))
            } else {
                closeConflictsForEntry(deviceId, remote.entryId, kind)
            }
            RemoteApplyStats()
        }
        is SyncMergeOutcome.AutoMerged -> {
            val mergedEntry = outcome.merged.toEntry(remote.entryId, localEntry, now, syncFinanceAccount)
            save(mergedEntry)
            when (kind) {
                Kind.TASK -> save(Entry(Kind.AUDIT, "同步合并任务",
                    "状态：${TaskStatus.read(mergedEntry.tag).label}", tag = kind.name, parent = mergedEntry.id, createdAt = now, updatedAt = now))
                Kind.MEMORY -> save(Entry(Kind.AUDIT, "同步合并记忆",
                    "", tag = kind.name, parent = mergedEntry.id, createdAt = now, updatedAt = now))
                Kind.ACCOUNT -> save(Entry(Kind.AUDIT, "同步合并账户",
                    "${mergedEntry.tag} · 期初 ${formatMoney(mergedEntry.amount)}", tag = kind.name, parent = mergedEntry.id, createdAt = now, updatedAt = now))
                else -> Unit
            }
            saveSyncMeta(
                SyncMeta(
                    entryId = remote.entryId,
                    kind = kind,
                    version = outcome.version,
                    baseJson = outcome.baseFromRemote.toJson(),
                    originDeviceId = ensureLocalDeviceId(),
                    deleted = false,
                    deletedAt = 0L,
                    dirty = true,
                    updatedAt = now,
                ),
            )
            saveOutboxOp(
                SyncOutboxOp(
                    opId = newSyncId(),
                    deviceId = deviceId,
                    entryId = remote.entryId,
                    kind = kind,
                    opType = SYNC_OP_UPSERT,
                    payloadJson = outcome.merged.toJson(),
                    baseVersion = outcome.version,
                    attempts = 0,
                    lastError = "",
                    createdAt = now,
                    updatedAt = now,
                ),
            )
            closeConflictsForEntry(deviceId, remote.entryId, kind)
            RemoteApplyStats(autoMerged = 1)
        }
        is SyncMergeOutcome.Conflict -> {
            closeConflictsForEntry(deviceId, remote.entryId, kind)
            saveSyncConflict(
                SyncConflict(
                    id = newSyncId(),
                    deviceId = deviceId,
                    entryId = remote.entryId,
                    kind = kind,
                    baseJson = outcome.base?.toJson().orEmpty(),
                    localJson = outcome.local?.toJson().orEmpty(),
                    localDeleted = outcome.localDeleted,
                    remoteJson = outcome.remote?.toJson().orEmpty(),
                    remoteDeleted = outcome.remoteDeleted,
                    remoteVersion = outcome.remoteVersion,
                    detectedAt = now,
                    resolved = false,
                ),
            )
            // 暂停该条目对当前设备的过时自动推送，待用户明确解决冲突后以新基线重新入队
            delete("sync_outbox", "device_id = ? AND entry_id = ?", arrayOf(deviceId, remote.entryId))
            RemoteApplyStats(conflicts = 1)
        }
    }
}

internal data class PushAckApplyResult(
    val applied: Boolean,
    val pushed: Int = 0,
    val remoteApplied: Int = 0,
    val deleted: Int = 0,
    val merged: Int = 0,
    val conflictEntryIds: Set<String> = emptySet(),
    val dismissedReminderIds: List<String> = emptyList(),
)

internal fun SQLiteDatabase.applyPushAcks(
    expectedDevice: SyncDevice,
    scope: SyncScope,
    localDeviceId: String,
    sentOps: List<SyncOutboxOp>,
    acks: List<PushOpAck>,
    now: Long,
): PushAckApplyResult {
    val latestDevice = syncDevice(expectedDevice.id)?.takeIf { it.matchesAuthorization(expectedDevice, scope.kind) }
        ?: return PushAckApplyResult(applied = false)
    val opById = sentOps.associateBy { it.opId }
    var pushed = 0
    var remoteApplied = 0
    var deleted = 0
    var merged = 0
    val conflictEntryIds = linkedSetOf<String>()
    val dismissedReminderIds = mutableListOf<String>()
    acks.forEach { ack ->
        val sent = opById[ack.opId] ?: return@forEach
        val currentOutbox = outboxOpForEntry(expectedDevice.id, ack.entryId)
        when (ack.status) {
            "applied", "duplicate" -> {
                pushed++
                val isDelete = sent.opType == SYNC_OP_DELETE
                if (currentOutbox != null && currentOutbox.opId == ack.opId) {
                    deleteOutboxOp(ack.opId)
                    saveSyncMeta(
                        SyncMeta(
                            entryId = ack.entryId,
                            kind = scope.kind,
                            version = ack.version,
                            baseJson = tombstoneBaseJson(scope.kind, isDelete, if (isDelete) "" else sent.payloadJson),
                            originDeviceId = localDeviceId,
                            deleted = isDelete,
                            deletedAt = if (isDelete) now else 0L,
                            dirty = false,
                            updatedAt = now,
                        ),
                    )
                } else if (currentOutbox != null) {
                    // 推送途中用户再次编辑或删除了该条目：保留最新队列项并推进其基线版本，已删记忆墓碑绝不保留正文
                    val nextDeleted = currentOutbox.opType == SYNC_OP_DELETE
                    saveOutboxOp(currentOutbox.copy(baseVersion = ack.version))
                    saveSyncMeta(
                        SyncMeta(
                            entryId = ack.entryId,
                            kind = scope.kind,
                            version = ack.version,
                            baseJson = tombstoneBaseJson(scope.kind, nextDeleted, if (isDelete) "" else sent.payloadJson),
                            originDeviceId = localDeviceId,
                            deleted = nextDeleted,
                            deletedAt = if (nextDeleted) now else 0L,
                            dirty = true,
                            updatedAt = now,
                        ),
                    )
                } else {
                    val prev = syncMeta(ack.entryId)
                    if (prev != null && ack.version > prev.version) {
                        saveSyncMeta(
                            prev.copy(
                                version = ack.version,
                                baseJson = tombstoneBaseJson(scope.kind, prev.deleted, prev.baseJson),
                                updatedAt = now,
                            ),
                        )
                    }
                }
            }
            "conflict" -> {
                val stats = applyRemoteSyncOutcome(latestDevice, checkNotNull(ack.serverRecord), now)
                remoteApplied += stats.applied
                deleted += stats.deleted
                merged += stats.autoMerged
                if (stats.conflicts > 0) conflictEntryIds.add(ack.entryId)
                dismissedReminderIds.addAll(stats.dismissedReminderIds)
            }
        }
    }
    saveSyncDevice(latestDevice.copy(lastError = ""))
    return PushAckApplyResult(
        applied = true,
        pushed = pushed,
        remoteApplied = remoteApplied,
        deleted = deleted,
        merged = merged,
        conflictEntryIds = conflictEntryIds,
        dismissedReminderIds = dismissedReminderIds,
    )
}

internal sealed interface PullPageApplyResult {
    data object StaleAuth : PullPageApplyResult
    data class KindConflict(val entryId: String) : PullPageApplyResult
    data class Applied(
        val applied: Int,
        val deleted: Int,
        val merged: Int,
        val conflictEntryIds: Set<String>,
        val dismissedReminderIds: List<String>,
    ) : PullPageApplyResult
}

internal fun SQLiteDatabase.applyPullPage(
    expectedDevice: SyncDevice,
    scope: SyncScope,
    pull: PullSyncResponse,
    now: Long,
): PullPageApplyResult {
    val latestDevice = syncDevice(expectedDevice.id)?.takeIf { it.matchesAuthorization(expectedDevice, scope.kind) }
        ?: return PullPageApplyResult.StaleAuth
    // 整批预检跨类型 ID 碰撞，发现即不写入任何记录也不推进游标
    pull.records.forEach { remote ->
        val existingKind = entry(remote.entryId)?.kind
        val metaKind = syncMeta(remote.entryId)?.kind
        if ((existingKind != null && existingKind != remote.kind) ||
            (metaKind != null && metaKind != remote.kind)
        ) {
            return PullPageApplyResult.KindConflict(remote.entryId)
        }
    }
    var applied = 0
    var deleted = 0
    var merged = 0
    val conflictEntryIds = linkedSetOf<String>()
    val dismissedReminderIds = mutableListOf<String>()
    pull.records.forEach { remote ->
        val stats = applyRemoteSyncOutcome(latestDevice, remote, now)
        applied += stats.applied
        deleted += stats.deleted
        merged += stats.autoMerged
        if (stats.conflicts > 0) conflictEntryIds.add(remote.entryId)
        dismissedReminderIds.addAll(stats.dismissedReminderIds)
    }
    if (scope != SyncScope.TODO) option(scopeCursorOption(scope, latestDevice.id), pull.nextCursor)
    saveSyncDevice(
        latestDevice.copy(
            cursor = if (scope == SyncScope.TODO) pull.nextCursor else latestDevice.cursor,
            lastSyncAt = now,
            lastError = "",
        ),
    )
    return PullPageApplyResult.Applied(applied, deleted, merged, conflictEntryIds, dismissedReminderIds)
}

internal data class ConflictResolveResult(
    val resolved: Boolean,
    val keptCopy: Boolean = false,
    val keptDeleted: Boolean = false,
    val dismissedReminderIds: List<String> = emptyList(),
)

internal fun SQLiteDatabase.resolveSyncConflictRecord(
    conflictId: String,
    resolution: ConflictResolution,
    now: Long,
): ConflictResolveResult {
    val conflict = syncConflict(conflictId)?.takeIf { !it.resolved } ?: return ConflictResolveResult(false)
    val kind = conflict.kind
    val device = syncDevice(conflict.deviceId)?.takeIf { it.supports(kind) } ?: return ConflictResolveResult(false)
    if (entry(conflict.entryId)?.kind?.let { it != kind } == true) return ConflictResolveResult(false)
    val existing = entry(conflict.entryId)
    if (resolution == ConflictResolution.KEEP_BOTH && !canKeepBothForConflict(existing)) {
        return ConflictResolveResult(false)
    }
    val syncFinanceAccount = device.supports(Kind.ACCOUNT)
    val remotePayload = if (conflict.remoteDeleted) null else {
        conflict.remotePayload()?.let(::withLiveFinanceAccount)
            ?.let { if (syncFinanceAccount) it else it.withoutFinanceAccount() } ?: return ConflictResolveResult(false)
    }
    val keepLocal = resolution == ConflictResolution.KEEP_LOCAL
    val deleted = if (keepLocal) existing == null else conflict.remoteDeleted
    var localCopy: Entry? = null
    var keptCopy = false
    var dismissed = emptyList<String>()
    if (resolution == ConflictResolution.KEEP_BOTH && existing != null) {
        val suffix = "（本机副本）"
        val titleLimit = if (kind == Kind.ACCOUNT) 40 else 120
        val copyTitle = existing.title.take(titleLimit - suffix.length) + suffix
        val payload = SyncPayload.fromEntry(existing).copy(title = copyTitle)
        localCopy = payload.toEntry(newSyncId(), null, now + 1)
        save(localCopy)
        recordLocalSyncChange(localCopy, deleted = false, now = now + 1)
        keptCopy = true
    }
    if (!keepLocal) {
        if (deleted) {
            dismissed = query(
                "entries", arrayOf("id"), "parent = ? AND kind = ?",
                arrayOf(conflict.entryId, Kind.REMINDER.name), null, null, null,
            ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getString(0)) } }
            delete("entries", "id = ? AND kind = ?", arrayOf(conflict.entryId, kind.name))
            delete("entries", "parent = ? AND kind = ?", arrayOf(conflict.entryId, Kind.REMINDER.name))
            if (kind == Kind.MEMORY) {
                clearMemoryRelations(existing, conflict.entryId)
            } else if (kind == Kind.ACCOUNT) {
                moveFinanceAccountLinks(conflict.entryId, now, localCopy?.id.orEmpty())
            }
        } else {
            save(checkNotNull(remotePayload).toEntry(conflict.entryId, existing, now, syncFinanceAccount))
        }
        delete("sync_outbox", "device_id = ? AND entry_id = ?", arrayOf(device.id, conflict.entryId))
    }
    saveSyncMeta(
        SyncMeta(
            entryId = conflict.entryId,
            kind = kind,
            version = conflict.remoteVersion,
            baseJson = tombstoneBaseJson(kind, deleted, remotePayload?.toJson().orEmpty()),
            originDeviceId = if (keepLocal) ensureLocalDeviceId() else device.id,
            deleted = deleted,
            deletedAt = if (deleted) now else 0L,
            dirty = keepLocal,
            updatedAt = now,
        ),
    )
    if (keepLocal) {
        saveOutboxOp(
            SyncOutboxOp(
                opId = newSyncId(),
                deviceId = device.id,
                entryId = conflict.entryId,
                kind = kind,
                opType = if (deleted) SYNC_OP_DELETE else SYNC_OP_UPSERT,
                payloadJson = existing?.let { SyncPayload.fromEntry(it).toJson() }.orEmpty(),
                baseVersion = conflict.remoteVersion,
                createdAt = now,
                updatedAt = now,
            ),
        )
    }
    if (kind == Kind.MEMORY) {
        delete("sync_conflicts", "entry_id = ? AND kind = ?", arrayOf(conflict.entryId, kind.name))
    } else {
        saveSyncConflict(conflict.copy(resolved = true))
    }
    if (kind in setOf(Kind.TASK, Kind.ACCOUNT, Kind.FINANCE)) {
        val action = when (resolution) {
            ConflictResolution.KEEP_LOCAL -> "保留本机"
            ConflictResolution.USE_REMOTE -> "采用远端"
            ConflictResolution.KEEP_BOTH -> "保留两版"
        }
        save(
            Entry(
                Kind.AUDIT, "冲突处理：$action", tag = kind.name, parent = conflict.entryId,
                createdAt = now, updatedAt = now,
            ),
        )
    }
    return ConflictResolveResult(
        resolved = true,
        keptCopy = keptCopy,
        keptDeleted = keepLocal && deleted,
        dismissedReminderIds = dismissed,
    )
}

internal fun SQLiteDatabase.revokeSyncDeviceRecord(deviceId: String, remoteNotified: Boolean): SyncDevice? {
    val current = syncDevice(deviceId) ?: return null
    val updated = current.copy(
        encryptedToken = "",
        status = SyncDeviceStatus.REVOKED,
        lastError = if (remoteNotified) "" else SYNC_OFFLINE_REVOKE_UNCONFIRMED_NOTE,
    )
    saveSyncDevice(updated)
    delete("sync_outbox", "device_id = ?", arrayOf(deviceId))
    delete("sync_conflicts", "device_id = ?", arrayOf(deviceId))
    return updated
}

private fun Cursor.entry() = Entry(
    id = getString(0), kind = Kind.valueOf(getString(1)), title = getString(2),
    body = getString(3), tag = getString(4), day = getString(5), parent = getString(6),
    amount = getLong(7), flag = getInt(8) != 0, createdAt = getLong(9), updatedAt = getLong(10),
    reminder = getString(11), reminderSetAt = getLong(12),
)

private fun Cursor.syncDevice() = SyncDevice(
    id = getString(0),
    name = getString(1),
    endpointUrl = getString(2),
    encryptedToken = getString(3),
    scopes = SyncScope.decodeSet(getString(4)),
    status = SyncDeviceStatus.decode(getString(5)),
    cursor = getString(6),
    pairedAt = getLong(7),
    lastSyncAt = getLong(8),
    lastError = getString(9),
)

private fun Cursor.syncMeta() = SyncMeta(
    entryId = getString(0),
    kind = Kind.valueOf(getString(1)),
    version = getLong(2),
    baseJson = getString(3),
    originDeviceId = getString(4),
    deleted = getInt(5) != 0,
    deletedAt = getLong(6),
    dirty = getInt(7) != 0,
    updatedAt = getLong(8),
)

private fun Cursor.syncOutboxOp() = SyncOutboxOp(
    opId = getString(0),
    deviceId = getString(1),
    entryId = getString(2),
    kind = Kind.valueOf(getString(3)),
    opType = getString(4),
    payloadJson = getString(5),
    baseVersion = getLong(6),
    attempts = getInt(7),
    lastError = getString(8),
    createdAt = getLong(9),
    updatedAt = getLong(10),
)

private fun Cursor.syncConflict() = SyncConflict(
    id = getString(0),
    deviceId = getString(1),
    entryId = getString(2),
    kind = Kind.valueOf(getString(3)),
    baseJson = getString(4),
    localJson = getString(5),
    localDeleted = getInt(6) != 0,
    remoteJson = getString(7),
    remoteDeleted = getInt(8) != 0,
    remoteVersion = getLong(9),
    detectedAt = getLong(10),
    resolved = getInt(11) != 0,
)

fun Entry.capturedMemory(): String = if (body.isBlank()) title else "$title：$body"
