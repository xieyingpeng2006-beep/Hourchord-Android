package com.hourchord.android

import java.time.LocalDate
import java.time.LocalTime
import java.util.UUID

const val LOCAL_DEVICE_ID_OPTION = "sync.local_device_id"
const val SYNC_OP_UPSERT = "UPSERT"
const val SYNC_OP_DELETE = "DELETE"
const val FINANCE_TYPE_EXPENSE = "EXPENSE"
const val FINANCE_TYPE_INCOME = "INCOME"
internal const val FINANCE_MAX_AMOUNT_CENTS = 99_999_999_999L

enum class SyncScope(val code: String, val label: String, val kind: Kind) {
    TODO("TODO", "待办", Kind.TODO),
    EVENT("EVENT", "本机日程", Kind.EVENT),
    TASK("TASK", "任务", Kind.TASK),
    MEMORY("MEMORY", "私人记忆", Kind.MEMORY),
    ACCOUNT("ACCOUNT", "资金账户", Kind.ACCOUNT),
    FINANCE("FINANCE", "收支", Kind.FINANCE);

    val isSinglePeer: Boolean get() = this != TODO

    companion object {
        fun forKind(kind: Kind): SyncScope? = entries.firstOrNull { it.kind == kind }

        fun decodeSet(raw: String): Set<SyncScope> =
            raw.split(',').mapNotNull { token ->
                val clean = token.trim().uppercase()
                entries.firstOrNull { it.code == clean }
            }.toSet()

        fun encodeSet(scopes: Set<SyncScope>): String =
            scopes.sortedBy { it.ordinal }.joinToString(",") { it.code }
    }
}

fun normalizeFinanceSyncType(raw: String): String? = when (raw.trim().uppercase()) {
    FINANCE_TYPE_EXPENSE, "支出" -> FINANCE_TYPE_EXPENSE
    FINANCE_TYPE_INCOME, "收入" -> FINANCE_TYPE_INCOME
    else -> null
}

fun financeSyncTypeToEntryTag(type: String): String =
    if (type == FINANCE_TYPE_INCOME) "收入" else "支出"

fun entryTagToFinanceSyncType(tag: String): String =
    if (tag == "收入") FINANCE_TYPE_INCOME else FINANCE_TYPE_EXPENSE

const val EVENT_SYNC_PEER_OPTION = "sync.event_peer"
fun eventCursorOption(deviceId: String) = "sync.event_cursor.$deviceId"
fun scopePeerOption(scope: SyncScope): String = "sync.${scope.code.lowercase()}_peer"
fun scopeCursorOption(scope: SyncScope, deviceId: String): String = "sync.${scope.code.lowercase()}_cursor.$deviceId"

enum class SyncDeviceStatus(val code: String, val label: String) {
    ACTIVE("active", "已连接"),
    AUTH_REVOKED("auth_revoked", "凭据已失效"),
    REVOKED("revoked", "已撤销");

    companion object {
        fun decode(raw: String): SyncDeviceStatus =
            entries.firstOrNull { it.code == raw } ?: REVOKED
    }
}

data class SyncDevice(
    val id: String,
    val name: String,
    val endpointUrl: String,
    val encryptedToken: String,
    val scopes: Set<SyncScope>,
    val status: SyncDeviceStatus,
    val cursor: String = "",
    val pairedAt: Long = 0L,
    val lastSyncAt: Long = 0L,
    val lastError: String = "",
) {
    val isActive: Boolean get() = status == SyncDeviceStatus.ACTIVE && encryptedToken.isNotBlank()
    fun supports(kind: Kind): Boolean = isActive && scopes.any { it.kind == kind }
    fun matchesAuthorization(expected: SyncDevice, kind: Kind): Boolean =
        isActive && id == expected.id && pairedAt == expected.pairedAt &&
            encryptedToken == expected.encryptedToken && supports(kind)
}

internal const val SYNC_OFFLINE_REVOKE_UNCONFIRMED_NOTE =
    "已在本地清除凭据，但未联系到对端，对端撤销尚未确认。请在对端手动吊销或在联网后核验旧凭据已失效。"

internal fun canKeepBothForConflict(local: Entry?): Boolean = local != null

internal fun tombstoneBaseJson(kind: Kind, deleted: Boolean, candidate: String): String =
    if (kind == Kind.MEMORY && deleted) "" else candidate

data class SyncMeta(
    val entryId: String,
    val kind: Kind,
    val version: Long,
    val baseJson: String,
    val originDeviceId: String,
    val deleted: Boolean,
    val deletedAt: Long,
    val dirty: Boolean,
    val updatedAt: Long,
) {
    fun basePayload(): SyncPayload? =
        if (baseJson.isBlank()) null else SyncPayload.fromJson(baseJson, kind)
}

data class SyncOutboxOp(
    val opId: String,
    val deviceId: String,
    val entryId: String,
    val kind: Kind,
    val opType: String,
    val payloadJson: String,
    val baseVersion: Long,
    val attempts: Int = 0,
    val lastError: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = createdAt,
)

data class SyncConflict(
    val id: String,
    val deviceId: String,
    val entryId: String,
    val kind: Kind,
    val baseJson: String,
    val localJson: String,
    val localDeleted: Boolean,
    val remoteJson: String,
    val remoteDeleted: Boolean,
    val remoteVersion: Long,
    val detectedAt: Long,
    val resolved: Boolean = false,
) {
    fun basePayload(): SyncPayload? = if (baseJson.isBlank()) null else SyncPayload.fromJson(baseJson, kind)
    fun localPayload(): SyncPayload? = if (localDeleted || localJson.isBlank()) null else SyncPayload.fromJson(localJson, kind)
    fun remotePayload(): SyncPayload? = if (remoteDeleted || remoteJson.isBlank()) null else SyncPayload.fromJson(remoteJson, kind)
}

enum class ConflictResolution {
    KEEP_LOCAL,
    USE_REMOTE,
    KEEP_BOTH,
}

data class SyncPayload(
    val title: String,
    val body: String = "",
    val day: String = "",
    val flag: Boolean = false,
    val reminder: String = "",
    val startTime: String? = null,
    val status: String? = null,
    val category: String? = null,
    val financeType: String? = null,
    val amount: Long? = null,
    val financeCategory: String? = null,
    val accountId: String? = null,
    val accountType: String? = null,
    val archived: Boolean = false,
    val todoDetails: String? = null,
) {
    val kind: Kind get() = when {
        financeType != null -> Kind.FINANCE
        accountType != null -> Kind.ACCOUNT
        startTime != null -> Kind.EVENT
        status != null -> Kind.TASK
        category != null -> Kind.MEMORY
        else -> Kind.TODO
    }

    fun normalized(): SyncPayload {
        val currentKind = kind
        val cleanDay = if (currentKind == Kind.MEMORY || currentKind == Kind.ACCOUNT) "" else {
            day.trim().takeIf { it.isNotEmpty() && runCatching { LocalDate.parse(it) }.isSuccess }.orEmpty()
        }
        val cleanReminder = if (currentKind != Kind.TODO || cleanDay.isEmpty()) "" else reminder.trim().takeIf {
            todoReminderLead(it) != null ||
                it.matches(Regex("\\d{2}:\\d{2}")) && runCatching { LocalTime.parse(it) }.isSuccess
        }.orEmpty()
        val cleanStatus = if (currentKind == Kind.TASK) status?.let { TaskStatus.read(it.trim().uppercase()).name } else null
        val cleanCategory = if (currentKind == Kind.MEMORY) {
            category?.let { raw ->
                MemoryType.entries.firstOrNull { it.name == raw.trim().uppercase() }?.name ?: MemoryType.PROFILE.name
            }
        } else null
        val cleanFinanceType = if (currentKind == Kind.FINANCE) {
            normalizeFinanceSyncType(financeType.orEmpty()) ?: FINANCE_TYPE_EXPENSE
        } else null
        val cleanAmount = when (currentKind) {
            Kind.FINANCE -> (amount ?: 1L).coerceIn(1L, FINANCE_MAX_AMOUNT_CENTS)
            Kind.ACCOUNT -> amount ?: 0L
            else -> null
        }
        val cleanFinanceCategory = if (currentKind == Kind.FINANCE) {
            financeCategory.orEmpty().trim().take(40).ifEmpty { "其他" }
        } else null
        val cleanAccountId = if (currentKind == Kind.FINANCE) {
            accountId.orEmpty().trim().take(256)
        } else null
        val cleanAccountType = if (currentKind == Kind.ACCOUNT) {
            accountType.orEmpty().trim().takeIf { it in financeAccountTypes } ?: "其他"
        } else null
        val titleLimit = if (currentKind == Kind.ACCOUNT) 40 else 120
        val bodyLimit = if (currentKind == Kind.ACCOUNT) 200 else CHAT_TEXT_MAX_CHARS
        return SyncPayload(
            title = title.trim().take(titleLimit),
            body = body.trim().take(bodyLimit),
            day = cleanDay,
            flag = currentKind == Kind.TODO && flag,
            reminder = cleanReminder,
            startTime = if (currentKind == Kind.EVENT) startTime?.trim() else null,
            status = cleanStatus,
            category = cleanCategory,
            financeType = cleanFinanceType,
            amount = cleanAmount,
            financeCategory = cleanFinanceCategory,
            accountId = cleanAccountId,
            accountType = cleanAccountType,
            archived = currentKind == Kind.ACCOUNT && archived,
            todoDetails = todoDetails?.takeIf { currentKind == Kind.TODO }?.let {
                val details = TodoDetails.decode(it)
                if (cleanDay.isEmpty()) details.withoutDateSchedule().encode() else details.encode()
            },
        )
    }

    fun toJson(): String = MiniJson.encodeObject(
        linkedMapOf<String, Any?>(
            "title" to title,
            "body" to body,
        ).apply {
            when (kind) {
                Kind.TODO -> {
                    put("day", day)
                    put("flag", flag)
                    put("reminder", reminder)
                    todoDetails?.let { put("todoDetails", it) }
                }
                Kind.EVENT -> {
                    put("day", day)
                    put("startTime", startTime.orEmpty())
                }
                Kind.TASK -> {
                    put("day", day)
                    put("status", status ?: TaskStatus.OPEN.name)
                }
                Kind.MEMORY -> {
                    put("category", category ?: MemoryType.PROFILE.name)
                }
                Kind.ACCOUNT -> {
                    put("accountType", accountType ?: "其他")
                    put("openingBalance", amount ?: 0L)
                    put("archived", archived)
                }
                Kind.FINANCE -> {
                    put("day", day)
                    put("type", financeType ?: FINANCE_TYPE_EXPENSE)
                    put("amount", amount ?: 1L)
                    put("category", financeCategory ?: "其他")
                    put("accountId", accountId.orEmpty())
                }
                else -> Unit
            }
        }
    )

    fun toEntry(id: String, existing: Entry?, now: Long, syncFinanceAccount: Boolean = true): Entry {
        val clean = normalized()
        val fallbackTitle = when (kind) {
            Kind.EVENT -> "未命名日程"
            Kind.TASK -> "未命名任务"
            Kind.MEMORY -> "未命名记忆"
            Kind.ACCOUNT -> "未命名账户"
            Kind.FINANCE -> clean.financeCategory ?: "其他"
            else -> "未命名待办"
        }
        val title = clean.title.ifEmpty { fallbackTitle }
        val base = existing ?: Entry(
            kind = kind,
            title = title,
            id = id,
            createdAt = now,
            updatedAt = now,
        )
        val updated = when (kind) {
            Kind.TODO -> base.copy(
                title = title,
                body = clean.body,
                day = clean.day,
                flag = clean.flag,
                reminder = clean.reminder,
                tag = clean.todoDetails ?: base.tag,
                updatedAt = now,
            )
            Kind.EVENT -> base.copy(
                title = title,
                body = clean.body,
                day = clean.day,
                flag = if (clean.startTime.isNullOrEmpty()) (existing?.flag ?: false) else false,
                tag = clean.startTime.orEmpty(),
                reminder = if (clean.startTime.isNullOrEmpty()) "" else existing?.reminder.orEmpty(),
                updatedAt = now,
            )
            Kind.TASK -> base.copy(
                title = title,
                body = clean.body,
                day = clean.day,
                flag = false,
                tag = clean.status ?: TaskStatus.OPEN.name,
                reminder = if (clean.day.isEmpty()) "" else existing?.reminder.orEmpty(),
                updatedAt = now,
            )
            Kind.MEMORY -> base.copy(
                title = title,
                body = clean.body,
                day = "",
                // 更改了内容的远端记忆需要重新获得本机的 API 共享授权。
                flag = existing?.let { it.flag && fromEntry(it) == clean } ?: false,
                tag = clean.category ?: MemoryType.PROFILE.name,
                reminder = "",
                reminderSetAt = 0L,
                updatedAt = now,
            )
            Kind.ACCOUNT -> base.copy(
                title = title,
                body = clean.body,
                day = "",
                tag = clean.accountType ?: "其他",
                parent = "",
                amount = clean.amount ?: 0L,
                flag = clean.archived,
                reminder = "",
                reminderSetAt = 0L,
                updatedAt = now,
            )
            Kind.FINANCE -> base.copy(
                title = title,
                body = clean.body,
                day = clean.day.ifEmpty { existing?.day.orEmpty() },
                tag = financeSyncTypeToEntryTag(clean.financeType ?: FINANCE_TYPE_EXPENSE),
                parent = if (syncFinanceAccount) clean.accountId.orEmpty() else existing?.parent.orEmpty(),
                amount = clean.amount ?: 1L,
                flag = false,
                reminder = clean.financeCategory ?: "其他",
                reminderSetAt = 0L,
                updatedAt = now,
            )
            else -> base
        }
        return if (kind.supportsReminders()) updated.withReminderTimestamp(existing, now) else updated
    }

    companion object {
        fun fromEntry(entry: Entry): SyncPayload = when (entry.kind) {
            Kind.EVENT -> SyncPayload(
                title = entry.title,
                body = entry.body,
                day = entry.day,
                startTime = entry.tag,
            )
            Kind.TASK -> SyncPayload(
                title = entry.title,
                body = entry.body,
                day = entry.day,
                status = TaskStatus.read(entry.tag).name,
            )
            Kind.MEMORY -> SyncPayload(
                title = entry.title,
                body = entry.body,
                category = MemoryType.entries.firstOrNull { it.name == entry.tag }?.name ?: MemoryType.PROFILE.name,
            )
            Kind.ACCOUNT -> SyncPayload(
                title = entry.title,
                body = entry.body,
                amount = entry.amount,
                accountType = entry.tag.takeIf { it in financeAccountTypes } ?: "其他",
                archived = entry.flag,
            )
            Kind.FINANCE -> SyncPayload(
                title = entry.title,
                body = entry.body,
                day = entry.day,
                financeType = entryTagToFinanceSyncType(entry.tag),
                amount = entry.amount,
                financeCategory = entry.financeCategory(),
                accountId = entry.parent,
            )
            else -> SyncPayload(
                title = entry.title,
                body = entry.body,
                day = entry.day,
                flag = entry.flag,
                reminder = entry.reminder,
                todoDetails = entry.tag.takeIf { entry.kind == Kind.TODO && it.startsWith("todo.v1:") },
            )
        }.normalized()

        fun fromMap(map: Map<String, Any?>, kind: Kind = Kind.TODO): SyncPayload? {
            val title = map["title"] as? String ?: return null
            val body = (map["body"] as? String).orEmpty()
            val day = (map["day"] as? String).orEmpty()
            return when (kind) {
                Kind.EVENT -> {
                    if (map.containsKey("status") || map.containsKey("category") ||
                        map.containsKey("type") || map.containsKey("amount") ||
                        map.containsKey("accountType") || map.containsKey("openingBalance") ||
                        map.containsKey("archived") || map.containsKey("accountId")
                    ) return null
                    val time = map["startTime"] as? String ?: return null
                    if (runCatching { LocalDate.parse(day) }.isFailure ||
                        time.isNotEmpty() && (!time.matches(Regex("\\d{2}:\\d{2}")) ||
                            runCatching { LocalTime.parse(time) }.isFailure)
                    ) return null
                    SyncPayload(title, body, day, startTime = time).normalized()
                }
                Kind.TASK -> {
                    if (map.containsKey("startTime") || map.containsKey("category") ||
                        map.containsKey("type") || map.containsKey("amount") ||
                        map.containsKey("accountType") || map.containsKey("openingBalance") ||
                        map.containsKey("archived") || map.containsKey("accountId")
                    ) return null
                    val rawStatus = (map["status"] as? String)?.trim()?.uppercase() ?: return null
                    if (TaskStatus.entries.none { it.name == rawStatus }) return null
                    if (day.isNotEmpty() && runCatching { LocalDate.parse(day) }.isFailure) return null
                    SyncPayload(title, body, day, status = rawStatus).normalized()
                }
                Kind.MEMORY -> {
                    if (map.containsKey("startTime") || map.containsKey("status") ||
                        map.containsKey("type") || map.containsKey("amount") ||
                        map.containsKey("accountType") || map.containsKey("openingBalance") ||
                        map.containsKey("archived") || map.containsKey("accountId")
                    ) return null
                    val rawCategory = (map["category"] as? String)?.trim()?.uppercase() ?: return null
                    if (MemoryType.entries.none { it.name == rawCategory }) return null
                    SyncPayload(title, body, category = rawCategory).normalized()
                }
                Kind.ACCOUNT -> {
                    if (map.containsKey("startTime") || map.containsKey("status") ||
                        map.containsKey("category") || map.containsKey("type") ||
                        map.containsKey("amount") || map.containsKey("accountId")
                    ) return null
                    val rawAccountType = (map["accountType"] as? String)?.trim() ?: return null
                    if (rawAccountType !in financeAccountTypes) return null
                    val openingBalance = map["openingBalance"] as? Long ?: return null
                    val archived = if (map.containsKey("archived")) map["archived"] as? Boolean ?: return null else false
                    SyncPayload(
                        title = title,
                        body = body,
                        amount = openingBalance,
                        accountType = rawAccountType,
                        archived = archived,
                    ).normalized()
                }
                Kind.FINANCE -> {
                    if (map.containsKey("startTime") || map.containsKey("status") ||
                        map.containsKey("accountType") || map.containsKey("openingBalance") ||
                        map.containsKey("archived")
                    ) return null
                    if (runCatching { LocalDate.parse(day) }.isFailure) return null
                    val rawType = map["type"] as? String ?: return null
                    val normalizedType = normalizeFinanceSyncType(rawType) ?: return null
                    val amount = map["amount"] as? Long ?: return null
                    if (amount !in 1L..FINANCE_MAX_AMOUNT_CENTS) return null
                    val rawCategory = if (map.containsKey("category")) map["category"] as? String ?: return null else "其他"
                    val rawAccountId = if (map.containsKey("accountId")) map["accountId"] as? String ?: return null else ""
                    if (rawAccountId.length > 256 || rawAccountId.any(Char::isISOControl)) return null
                    SyncPayload(
                        title = title,
                        body = body,
                        day = day,
                        financeType = normalizedType,
                        amount = amount,
                        financeCategory = rawCategory,
                        accountId = rawAccountId,
                    ).normalized()
                }
                Kind.TODO -> {
                    if (map.containsKey("startTime") || map.containsKey("status") ||
                        map.containsKey("category") || map.containsKey("type") ||
                        map.containsKey("amount") || map.containsKey("accountType") ||
                        map.containsKey("openingBalance") || map.containsKey("archived") ||
                        map.containsKey("accountId")
                    ) return null
                    val flag = map["flag"] as? Boolean ?: false
                    val reminder = (map["reminder"] as? String).orEmpty()
                    SyncPayload(title, body, day, flag, reminder, todoDetails = map["todoDetails"] as? String).normalized()
                }
                else -> null
            }
        }

        fun fromJson(raw: String, kind: Kind = Kind.TODO): SyncPayload? {
            val parsed = runCatching { MiniJson.parseObject(raw) }.getOrNull() ?: return null
            return fromMap(parsed, kind)
        }
    }
}

fun SyncPayload.withoutFinanceAccount(): SyncPayload =
    if (kind == Kind.FINANCE) copy(accountId = "") else this

fun SyncOutboxOp.forFinanceScope(syncFinanceAccount: Boolean, hasAccount: (String) -> Boolean): SyncOutboxOp {
    if (kind != Kind.FINANCE || opType != SYNC_OP_UPSERT) return this
    val payload = requireNotNull(SyncPayload.fromJson(payloadJson, kind))
    val accountId = payload.accountId?.takeIf { it.isNotEmpty() } ?: return this
    if (syncFinanceAccount && hasAccount(accountId)) return this
    return copy(payloadJson = payload.withoutFinanceAccount().toJson())
}

data class RemoteSyncRecord(
    val entryId: String,
    val version: Long,
    val deleted: Boolean,
    val payload: SyncPayload?,
    val updatedAt: Long,
    val originDeviceId: String = "",
    val kind: Kind = Kind.TODO,
)

sealed interface SyncMergeOutcome {
    /** 无需修改本机数据，仅推进同步版本号。 */
    data class NoOp(val version: Long) : SyncMergeOutcome

    /** 直接接受远端新增或更新（无冲突）。 */
    data class ApplyRemote(val payload: SyncPayload, val version: Long) : SyncMergeOutcome

    /** 接受远端墓碑删除（无冲突）。 */
    data class ApplyRemoteDelete(val version: Long, val deletedAt: Long) : SyncMergeOutcome

    /** 本机与远端不相交字段自动三方合并，合并结果需要回推到远端。 */
    data class AutoMerged(
        val merged: SyncPayload,
        val baseFromRemote: SyncPayload,
        val version: Long,
    ) : SyncMergeOutcome

    /** 双端同时收敛为完全一致的状态（例如改成了相同值或双方都已删除）。 */
    data class Converged(
        val payload: SyncPayload?,
        val deleted: Boolean,
        val version: Long,
    ) : SyncMergeOutcome

    /** 存在不可自动消解的冲突，必须保留双方版本供用户选择。 */
    data class Conflict(
        val base: SyncPayload?,
        val local: SyncPayload?,
        val localDeleted: Boolean,
        val remote: SyncPayload?,
        val remoteDeleted: Boolean,
        val remoteVersion: Long,
    ) : SyncMergeOutcome
}

/**
 * 针对单条待办执行确定性的三方合并与冲突检测。
 * 规则：
 * 1. 本机干净时直接接受远端更新或墓碑删除；
 * 2. 双端改动结果完全一致时自动收敛；
 * 3. 双端均未删除且存在共同基线时，不相交字段自动合并，同字段改出不同值则进入冲突；
 * 4. 修改/删除冲突或无共同基线且内容不同时，一律保留两版进入冲突队列，不静默覆盖。
 */
fun reconcileSyncRecord(
    localEntry: Entry?,
    meta: SyncMeta?,
    remote: RemoteSyncRecord,
    syncFinanceAccount: Boolean = true,
): SyncMergeOutcome {
    fun SyncPayload.project() = if (syncFinanceAccount) this else withoutFinanceAccount()
    val localPayload = localEntry?.let { SyncPayload.fromEntry(it).project() }
    val localDeleted = localEntry == null && meta?.deleted == true
    val localDirty = when {
        meta != null -> meta.dirty
        localPayload != null -> true
        else -> false
    }
    val knownVersion = meta?.version ?: 0L
    val basePayload = meta?.basePayload()?.project()
    val remotePayload = if (remote.deleted) null else remote.payload?.normalized()?.project()

    if (remote.version <= knownVersion) {
        return SyncMergeOutcome.NoOp(knownVersion)
    }

    // 已经同步的记忆删除也必须生效。更高版本可能是离线设备的迟到写入，
    // 只有明确选择远端版本才能恢复。旧版本在上方幂等丢弃。
    if (remote.kind == Kind.MEMORY && !remote.deleted) {
        require(remotePayload?.kind == Kind.MEMORY) { "Missing or mismatched memory payload" }
        if (localDeleted) {
            return SyncMergeOutcome.Conflict(
                base = null, local = null, localDeleted = true,
                remote = remotePayload, remoteDeleted = false, remoteVersion = remote.version,
            )
        }
    }
    if (!localDirty) {
        return if (remote.deleted || remotePayload == null) {
            SyncMergeOutcome.ApplyRemoteDelete(remote.version, remote.updatedAt)
        } else {
            SyncMergeOutcome.ApplyRemote(remotePayload, remote.version)
        }
    }

    // 本机处于 dirty 状态，先检查双端是否已经收敛到相同终态
    if (remote.deleted && localPayload == null) {
        return SyncMergeOutcome.Converged(payload = null, deleted = true, version = remote.version)
    }
    if (!remote.deleted && remotePayload != null && localPayload == remotePayload) {
        return SyncMergeOutcome.Converged(payload = remotePayload, deleted = false, version = remote.version)
    }

    // 修改/删除冲突：一方删除、另一方仍有内容
    if (remote.deleted || remotePayload == null || localPayload == null) {
        return SyncMergeOutcome.Conflict(
            base = basePayload,
            local = localPayload,
            localDeleted = localDeleted || localPayload == null,
            remote = remotePayload,
            remoteDeleted = remote.deleted || remotePayload == null,
            remoteVersion = remote.version,
        )
    }

    // 双方都有内容：仅有共同基线时才允许不相交字段自动合并
    if (basePayload == null) {
        return SyncMergeOutcome.Conflict(
            base = null,
            local = localPayload,
            localDeleted = false,
            remote = remotePayload,
            remoteDeleted = false,
            remoteVersion = remote.version,
        )
    }

    val mergedTitle = mergeField(basePayload.title, localPayload.title, remotePayload.title)
    val mergedBody = mergeField(basePayload.body, localPayload.body, remotePayload.body)
    val mergedSchedule = when (remote.kind) {
        Kind.EVENT -> mergeField(
            basePayload.day to basePayload.startTime,
            localPayload.day to localPayload.startTime,
            remotePayload.day to remotePayload.startTime,
        )
        Kind.MEMORY, Kind.ACCOUNT -> MergedField("" to null)
        else -> mergeField(basePayload.day, localPayload.day, remotePayload.day)?.let { MergedField(it.value to null) }
    }
    val mergedFlag = mergeField(basePayload.flag, localPayload.flag, remotePayload.flag)
    val mergedReminder = mergeField(basePayload.reminder, localPayload.reminder, remotePayload.reminder)
    val mergedStatus = mergeField(basePayload.status, localPayload.status, remotePayload.status)
    val mergedCategory = mergeField(basePayload.category, localPayload.category, remotePayload.category)
    // 财务收支方向与金额作为原子组合比较，避免金额与收支方向并发修改造成静默失真；账户期初余额亦严格防静默覆盖
    val mergedMoney = if (remote.kind == Kind.FINANCE) {
        mergeField(
            basePayload.financeType to basePayload.amount,
            localPayload.financeType to localPayload.amount,
            remotePayload.financeType to remotePayload.amount,
        )
    } else {
        mergeField(basePayload.amount, localPayload.amount, remotePayload.amount)?.let { MergedField(null to it.value) }
    }
    val mergedFinanceCategory = mergeField(basePayload.financeCategory, localPayload.financeCategory, remotePayload.financeCategory)
    val mergedAccountId = mergeField(basePayload.accountId, localPayload.accountId, remotePayload.accountId)
    val mergedAccountType = mergeField(basePayload.accountType, localPayload.accountType, remotePayload.accountType)
    val mergedArchived = mergeField(basePayload.archived, localPayload.archived, remotePayload.archived)
    val mergedTodoDetails = mergeField(basePayload.todoDetails, localPayload.todoDetails, remotePayload.todoDetails)

    if (mergedTitle == null || mergedBody == null || mergedSchedule == null ||
        mergedFlag == null || mergedReminder == null || mergedStatus == null || mergedCategory == null ||
        mergedMoney == null || mergedFinanceCategory == null || mergedAccountId == null ||
        mergedAccountType == null || mergedArchived == null || mergedTodoDetails == null
    ) {
        return SyncMergeOutcome.Conflict(
            base = basePayload,
            local = localPayload,
            localDeleted = false,
            remote = remotePayload,
            remoteDeleted = false,
            remoteVersion = remote.version,
        )
    }

    val merged = SyncPayload(
        title = mergedTitle.value,
        body = mergedBody.value,
        day = mergedSchedule.value.first,
        flag = mergedFlag.value,
        reminder = mergedReminder.value,
        startTime = mergedSchedule.value.second,
        status = mergedStatus.value,
        category = mergedCategory.value,
        financeType = mergedMoney.value.first,
        amount = mergedMoney.value.second,
        financeCategory = mergedFinanceCategory.value,
        accountId = mergedAccountId.value,
        accountType = mergedAccountType.value,
        archived = mergedArchived.value,
        todoDetails = mergedTodoDetails.value,
    ).normalized()

    // 本机仍需落下远端的改动，即使合并结果无需再回推。
    return if (merged == remotePayload) {
        SyncMergeOutcome.ApplyRemote(remotePayload, remote.version)
    } else {
        SyncMergeOutcome.AutoMerged(merged = merged, baseFromRemote = remotePayload, version = remote.version)
    }
}

private data class MergedField<T>(val value: T)

private fun <T> mergeField(base: T, local: T, remote: T): MergedField<T>? = when {
    local == remote -> MergedField(local)
    local == base -> MergedField(remote)
    remote == base -> MergedField(local)
    else -> null
}

fun Snapshot.openSyncConflicts(deviceId: String? = null): List<SyncConflict> =
    syncConflicts.filter { !it.resolved && (deviceId == null || it.deviceId == deviceId) }

fun Snapshot.pendingOutboxCount(deviceId: String): Int =
    syncOutbox.count { it.deviceId == deviceId }

fun Snapshot.activeSyncDevices(kind: Kind = Kind.TODO): List<SyncDevice> =
    syncDevices.filter { it.supports(kind) }

fun newSyncId(): String = UUID.randomUUID().toString()

/**
 * 零外部依赖的轻量 RFC 8259 JSON 编解码器。
 * 避免依赖 Android stub 版 org.json，使同步引擎与 HTTP 客户端测试可在纯 JVM 单元测试完整运行。
 */
object MiniJson {
    fun encode(value: Any?): String = buildString { appendValue(this, value) }

    fun encodeObject(map: Map<String, Any?>): String = encode(map)

    @Suppress("UNCHECKED_CAST")
    fun parseObject(text: String, rejectDuplicateKeys: Boolean = false): Map<String, Any?> {
        val value = Parser(text, rejectDuplicateKeys).parseRoot()
        return value as? Map<String, Any?> ?: error("Expected JSON object")
    }

    internal fun parseFactArray(text: String): List<*> {
        require(text.length <= 32_768)
        return Parser(text, rejectDuplicateKeys = true, decimalNumbers = true).parseRoot() as? List<*>
            ?: error("Expected JSON array")
    }

    private fun appendValue(out: StringBuilder, value: Any?) {
        when (value) {
            null -> out.append("null")
            is Boolean -> out.append(if (value) "true" else "false")
            is Int, is Long, is Short, is Byte -> out.append(value.toString())
            is Double, is Float -> {
                val d = (value as Number).toDouble()
                require(d.isFinite()) { "Non-finite number in JSON" }
                out.append(value.toString())
            }
            is String -> appendString(out, value)
            is Map<*, *> -> {
                out.append('{')
                var first = true
                for ((k, v) in value) {
                    if (!first) out.append(',')
                    first = false
                    appendString(out, k.toString())
                    out.append(':')
                    appendValue(out, v)
                }
                out.append('}')
            }
            is Iterable<*> -> {
                out.append('[')
                var first = true
                for (item in value) {
                    if (!first) out.append(',')
                    first = false
                    appendValue(out, item)
                }
                out.append(']')
            }
            else -> appendString(out, value.toString())
        }
    }

    private fun appendString(out: StringBuilder, text: String) {
        out.append('"')
        for (ch in text) {
            when (ch) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\b' -> out.append("\\b")
                '\u000C' -> out.append("\\f")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                else -> if (ch.code < 0x20) {
                    out.append("\\u%04x".format(ch.code))
                } else {
                    out.append(ch)
                }
            }
        }
        out.append('"')
    }

    private class Parser(
        private val src: String,
        private val rejectDuplicateKeys: Boolean,
        private val decimalNumbers: Boolean = false,
    ) {
        private var pos = 0

        fun parseRoot(): Any? {
            skipWhitespace()
            val v = parseValue(0)
            skipWhitespace()
            if (pos != src.length) error("Trailing characters at $pos")
            return v
        }

        private fun parseValue(depth: Int): Any? {
            if (depth > 32) error("JSON nesting too deep")
            skipWhitespace()
            if (pos >= src.length) error("Unexpected end of JSON")
            return when (src[pos]) {
                '{' -> parseObject(depth + 1)
                '[' -> parseArray(depth + 1)
                '"' -> parseString()
                't' -> expectLiteral("true", true)
                'f' -> expectLiteral("false", false)
                'n' -> expectLiteral("null", null)
                '-', in '0'..'9' -> parseNumber()
                else -> error("Unexpected char '${src[pos]}' at $pos")
            }
        }

        private fun parseObject(depth: Int): Map<String, Any?> {
            pos++ // '{'
            val result = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (pos < src.length && src[pos] == '}') {
                pos++
                return result
            }
            while (true) {
                skipWhitespace()
                if (pos >= src.length || src[pos] != '"') error("Expected string key at $pos")
                val key = parseString()
                if (rejectDuplicateKeys && key in result) error("Duplicate JSON key")
                skipWhitespace()
                if (pos >= src.length || src[pos] != ':') error("Expected ':' at $pos")
                pos++
                result[key] = parseValue(depth)
                skipWhitespace()
                if (pos >= src.length) error("Unterminated object")
                when (src[pos]) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return result
                    }
                    else -> error("Expected ',' or '}' at $pos")
                }
            }
        }

        private fun parseArray(depth: Int): List<Any?> {
            pos++ // '['
            val result = ArrayList<Any?>()
            skipWhitespace()
            if (pos < src.length && src[pos] == ']') {
                pos++
                return result
            }
            while (true) {
                result.add(parseValue(depth))
                skipWhitespace()
                if (pos >= src.length) error("Unterminated array")
                when (src[pos]) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return result
                    }
                    else -> error("Expected ',' or ']' at $pos")
                }
            }
        }

        private fun parseString(): String {
            pos++ // '"'
            val out = StringBuilder()
            while (pos < src.length) {
                val ch = src[pos++]
                when (ch) {
                    '"' -> return out.toString()
                    '\\' -> {
                        if (pos >= src.length) error("Unterminated escape")
                        when (val esc = src[pos++]) {
                            '"' -> out.append('"')
                            '\\' -> out.append('\\')
                            '/' -> out.append('/')
                            'b' -> out.append('\b')
                            'f' -> out.append('\u000C')
                            'n' -> out.append('\n')
                            'r' -> out.append('\r')
                            't' -> out.append('\t')
                            'u' -> {
                                if (pos + 4 > src.length) error("Invalid unicode escape")
                                val hex = src.substring(pos, pos + 4)
                                require(hex.all { it in "0123456789abcdefABCDEF" })
                                out.append(hex.toInt(16).toChar())
                                pos += 4
                            }
                            else -> error("Unknown escape '\\$esc'")
                        }
                    }
                    else -> {
                        if (ch.code < 0x20) error("Unescaped control character in string")
                        out.append(ch)
                    }
                }
            }
            error("Unterminated string")
        }

        private fun parseNumber(): Number {
            val start = pos
            if (src[pos] == '-') pos++
            if (pos >= src.length) error("Invalid number")
            if (src[pos] == '0') {
                pos++
            } else if (src[pos] in '1'..'9') {
                while (pos < src.length && src[pos] in '0'..'9') pos++
            } else {
                error("Invalid number at $pos")
            }
            var isFloat = false
            if (pos < src.length && src[pos] == '.') {
                isFloat = true
                pos++
                if (pos >= src.length || src[pos] !in '0'..'9') error("Invalid fraction")
                while (pos < src.length && src[pos] in '0'..'9') pos++
            }
            if (pos < src.length && (src[pos] == 'e' || src[pos] == 'E')) {
                isFloat = true
                pos++
                if (pos < src.length && (src[pos] == '+' || src[pos] == '-')) pos++
                if (pos >= src.length || src[pos] !in '0'..'9') error("Invalid exponent")
                while (pos < src.length && src[pos] in '0'..'9') pos++
            }
            val token = src.substring(start, pos)
            if (decimalNumbers) return token.toBigDecimal()
            return if (isFloat) token.toDouble() else token.toLong()
        }

        private fun <T> expectLiteral(literal: String, value: T): T {
            if (!src.startsWith(literal, pos)) error("Expected $literal at $pos")
            pos += literal.length
            return value
        }

        private fun skipWhitespace() {
            while (pos < src.length && src[pos] in " \t\r\n") pos++
        }
    }
}
