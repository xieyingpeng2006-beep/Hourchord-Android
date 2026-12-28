package com.hourchord.android

import android.net.Uri
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController

const val SYNC_PAIR_ROUTE = "sync-pair"
const val SYNC_CONFLICTS_ROUTE = "sync-conflicts"

fun NavController.openSyncPair(initialAddress: String = "") {
    val encoded = Uri.encode(initialAddress)
    navigate(if (encoded.isEmpty()) SYNC_PAIR_ROUTE else "$SYNC_PAIR_ROUTE?address=$encoded")
}

fun Snapshot.deviceSummarySubtitle(): String {
    val active = syncDevices.count { it.isActive }
    val conflicts = openSyncConflicts().size
    val pending = syncOutbox.size
    return when {
        conflicts > 0 -> "$active 台已配对 · $conflicts 项冲突待确认"
        active > 0 && pending > 0 -> "$active 台已配对 · $pending 项待同步"
        active > 0 -> "$active 台已配对"
        syncDevices.any { it.status == SyncDeviceStatus.AUTH_REVOKED } -> "设备凭据已失效"
        else -> "本机设备"
    }
}

@Composable
fun DevicesScreen(snapshot: Snapshot, model: WorkbenchModel, nav: NavController) {
    val syncing by model.syncing.collectAsStateWithLifecycle()
    val localId = snapshot.option(LOCAL_DEVICE_ID_OPTION)
    val openConflicts = remember(snapshot.syncConflicts) { snapshot.openSyncConflicts() }
    var revoking by remember { mutableStateOf<SyncDevice?>(null) }

    ListPage(
        title = "设备与同步",
        subtitle = "同步已授权的待办、本机日程、任务、私人记忆与财务",
        back = { nav.popBackStack() },
        trailing = {
            ActionIcon(onClick = { nav.openSyncPair() }, enabled = syncing == null) {
                Icon(AppIcons.Add, "配对新设备")
            }
        },
    ) {
        item {
            Panel {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Glyph(AppIcons.PhoneAndroid, size = 40)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("${Build.MANUFACTURER} ${Build.MODEL}".trim(), fontWeight = FontWeight.Bold)
                        Muted("当前设备 · Android ${Build.VERSION.RELEASE}", small = true)
                        if (localId.isNotBlank()) {
                            Muted("设备标识 · ${localId.take(8)}", small = true)
                        }
                    }
                }
                Muted(
                    "配对凭据仅经 Android Keystore 加密保存于本机。离线修改已授权的记录会自动记录在待同步队列，重连后按幂等键回放。",
                    small = true,
                )
            }
        }

        if (openConflicts.isNotEmpty()) {
            item {
                Panel {
                    MenuRow(
                        AppIcons.WarningAmber,
                        "${openConflicts.size} 条同步冲突等待确认",
                        "不会静默覆盖，点击对比本机与远端版本",
                    ) { nav.navigate(SYNC_CONFLICTS_ROUTE) }
                }
            }
        }

        item {
            SectionTitle("已配对节点")
        }

        if (snapshot.syncDevices.isEmpty()) {
            item {
                Empty(
                    AppIcons.Devices,
                    "暂无已配对设备",
                    "可连接支持时弦同步协议的桌面或自托管节点，按授权范围同步待办、本机日程、任务、私人记忆与财务。配对可随时撤销。",
                    "配对新设备",
                ) { nav.openSyncPair() }
            }
        }

        items(snapshot.syncDevices, key = { it.id }) { device ->
            val pendingCount = snapshot.pendingOutboxCount(device.id)
            val deviceConflicts = openConflicts.count { it.deviceId == device.id }
            val busy = syncing == device.id
            DeviceCard(
                device = device,
                pendingCount = pendingCount,
                conflictCount = deviceConflicts,
                busy = busy,
                anyBusy = syncing != null,
                onSync = { model.syncDeviceNow(device.id) },
                onConflicts = { nav.navigate(SYNC_CONFLICTS_ROUTE) },
                onRevoke = { revoking = device },
                onRepair = { nav.openSyncPair(device.endpointUrl) },
                onRemove = { model.removeRevokedDevice(device.id) },
            )
        }
    }

    revoking?.let { target ->
        AlertDialog(
            onDismissRequest = { revoking = null },
            title = { Text("撤销与「${target.name}」的配对？") },
            text = {
                Text("撤销后会立即清除本机加密凭据与待同步队列，并通知对端吊销老凭据。本机数据会保留。")
            },
            confirmButton = {
                LinkButton(onClick = {
                    val id = target.id
                    revoking = null
                    model.revokeSyncDevice(id)
                }) { Text("确认撤销", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                LinkButton(onClick = { revoking = null }) { Text("取消") }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DeviceCard(
    device: SyncDevice,
    pendingCount: Int,
    conflictCount: Int,
    busy: Boolean,
    anyBusy: Boolean,
    onSync: () -> Unit,
    onConflicts: () -> Unit,
    onRevoke: () -> Unit,
    onRepair: () -> Unit,
    onRemove: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val statusBg = when (device.status) {
        SyncDeviceStatus.ACTIVE -> colors.primaryContainer
        SyncDeviceStatus.AUTH_REVOKED -> colors.errorContainer
        SyncDeviceStatus.REVOKED -> colors.surfaceVariant
    }
    val statusFg = when (device.status) {
        SyncDeviceStatus.ACTIVE -> colors.onPrimaryContainer
        SyncDeviceStatus.AUTH_REVOKED -> colors.onErrorContainer
        SyncDeviceStatus.REVOKED -> colors.onSurfaceVariant
    }

    Panel {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Glyph(if (device.isActive) AppIcons.Sync else AppIcons.LinkOff, size = 38)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(device.name, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Muted(device.endpointUrl, small = true)
            }
            Box(
                Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(statusBg)
                    .padding(horizontal = 9.dp, vertical = 4.dp),
            ) {
                Text(device.status.label, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = statusFg)
            }
        }

        val scopeLabel = device.scopes.joinToString("、") { it.label }.ifEmpty { "无" }
        val syncTimeLabel = if (device.lastSyncAt > 0L) formatTime(device.lastSyncAt) else "尚未同步"
        Muted("数据范围 · $scopeLabel · 上次同步 · $syncTimeLabel", small = true)

        if (device.isActive) {
            val queueText = buildList {
                add(if (pendingCount > 0) "待同步队列 · $pendingCount 项改动" else "待同步队列已清空")
                if (conflictCount > 0) add("$conflictCount 项冲突待确认")
            }.joinToString(" · ")
            Muted(queueText, small = true)
        }

        if (device.lastError.isNotBlank()) {
            Text(
                device.lastError,
                color = colors.error,
                fontSize = 12.sp,
                lineHeight = 18.sp,
            )
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (device.isActive) {
                PrimaryButton(onClick = onSync, enabled = !anyBusy) {
                    if (busy) {
                        CircularProgressIndicator(
                            Modifier.size(15.dp),
                            strokeWidth = 2.dp,
                            color = colors.onPrimary,
                        )
                        Spacer(Modifier.width(7.dp))
                        Text("同步中…")
                    } else {
                        Text("立即同步")
                    }
                }
                if (conflictCount > 0) {
                    OutlineButton(onClick = onConflicts, enabled = !anyBusy) {
                        Text("处理冲突 ($conflictCount)")
                    }
                }
                LinkButton(onClick = onRevoke, enabled = !anyBusy) {
                    Text("撤销配对", color = colors.error)
                }
            } else {
                OutlineButton(onClick = onRepair, enabled = !anyBusy) {
                    Text("重新配对")
                }
                LinkButton(onClick = onRemove, enabled = !anyBusy) {
                    Text("移除记录")
                }
            }
        }
    }
}

@Composable
fun SyncPairScreen(initialAddress: String, model: WorkbenchModel, nav: NavController) {
    val syncing by model.syncing.collectAsStateWithLifecycle()
    var address by rememberSaveable(initialAddress) { mutableStateOf(initialAddress) }
    var code by rememberSaveable { mutableStateOf("") }
    var showCode by rememberSaveable { mutableStateOf(false) }
    var todoEnabled by rememberSaveable { mutableStateOf(true) }
    var eventEnabled by rememberSaveable { mutableStateOf(false) }
    var taskEnabled by rememberSaveable { mutableStateOf(false) }
    var memoryEnabled by rememberSaveable { mutableStateOf(false) }
    var financeEnabled by rememberSaveable { mutableStateOf(false) }

    val parsedEndpoint = remember(address) { SyncEndpoint.parse(address) }
    val busy = syncing != null
    val valid = !busy && parsedEndpoint != null && code.trim().length >= 4 &&
        (todoEnabled || eventEnabled || taskEnabled || memoryEnabled || financeEnabled)

    Page("配对同步节点", "输入对端同步地址与一次性配对码", back = { nav.popBackStack() }) {
        OutlinedTextField(
            value = address,
            onValueChange = { address = it.take(300) },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("同步服务地址") },
            placeholder = { Text("https://sync.example.com 或 http://127.0.0.1:8765") },
            singleLine = true,
            isError = address.isNotBlank() && parsedEndpoint == null,
            supportingText = {
                if (address.isNotBlank() && parsedEndpoint == null) {
                    Text("仅支持 HTTPS 地址，或本机调试地址 http://127.0.0.1 / localhost")
                } else {
                    Text("跨源重定向不携带凭据，且不会向公网发送明文 HTTP 请求。")
                }
            },
        )

        OutlinedTextField(
            value = code,
            onValueChange = { code = it.take(128) },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("配对码") },
            placeholder = { Text("输入对端展示的配对码") },
            singleLine = true,
            visualTransformation = if (showCode) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                ActionIcon(onClick = { showCode = !showCode }) {
                    Icon(
                        if (showCode) AppIcons.VisibilityOff else AppIcons.Visibility,
                        if (showCode) "隐藏配对码" else "显示配对码",
                    )
                }
            },
        )

        var pendingSyncModal by remember { mutableStateOf<Pair<PermissionModalSpec, () -> Unit>?>(null) }
        SectionTitle("授权数据范围")
        GroupedPanel {
            Row(
                Modifier.fillMaxWidth().padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("待办", fontWeight = FontWeight.SemiBold)
                    Muted("同步标题、完成状态、日期、提醒时刻与备注，删除以墓碑传播。", small = true)
                }
                HcSwitch(checked = todoEnabled, onCheckedChange = { todoEnabled = it })
            }
            HcInsetDivider()
            Row(
                Modifier.fillMaxWidth().padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("本机日程", fontWeight = FontWeight.SemiBold)
                    Muted("同步标题、日期、开始时间与备注。系统日历和提醒留在本机，可配对一个节点。", small = true)
                }
                HcSwitch(checked = eventEnabled, onCheckedChange = { eventEnabled = it })
            }
            HcInsetDivider()
            Row(
                Modifier.fillMaxWidth().padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("任务", fontWeight = FontWeight.SemiBold)
                    Muted("同步标题、任务状态、日期与备注。状态冲突不静默覆盖，提醒留在本机，可配对一个节点。", small = true)
                }
                HcSwitch(checked = taskEnabled, onCheckedChange = { taskEnabled = it })
            }
            HcInsetDivider()
            Row(
                Modifier.fillMaxWidth().padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("私人记忆", fontWeight = FontWeight.SemiBold)
                    Muted("同步标题、正文与类别。远端新增或改写的记忆需要重新授权 API 共享，可配对一个节点。", small = true)
                }
                HcSwitch(
                    checked = memoryEnabled,
                    onCheckedChange = { next ->
                        if (next) {
                            pendingSyncModal = AppPermissionModals.syncSensitiveScope(
                                "私人记忆",
                                "开启后将向配对设备双向同步你的私人记忆标题、正文与类别（远端新增或改写后 API 共享默认关闭）。",
                            ) to { memoryEnabled = true }
                        } else memoryEnabled = false
                    },
                )
            }
            HcInsetDivider()
            Row(
                Modifier.fillMaxWidth().padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("财务（账户与收支）", fontWeight = FontWeight.SemiBold)
                    Muted("同步资金账户与收支流水。仅获得收支授权时，账户归属留在本机。金额冲突需要确认，可配对一个节点。", small = true)
                }
                HcSwitch(
                    checked = financeEnabled,
                    onCheckedChange = { next ->
                        if (next) {
                            pendingSyncModal = AppPermissionModals.syncSensitiveScope(
                                "财务（账户与收支）",
                                "开启后将向配对设备双向同步你的资金账户与收支流水；金额冲突需人工确认，不会静默覆盖。",
                            ) to { financeEnabled = true }
                        } else financeEnabled = false
                    },
                )
            }
            HcInsetDivider()
            val snap by model.data.collectAsStateWithLifecycle()
            val musicReservedEnabled = snap?.option(MUSIC_SYNC_ACCOUNTS_ENABLED_OPTION) == "on"
            Row(
                Modifier.fillMaxWidth().padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("音乐账号会话（预留）", fontWeight = FontWeight.SemiBold)
                    Muted(
                        "默认关闭且不混入普通增量记录表。开启后将在桌面端开放音乐会话同步端点时，经端到端加密自动续期同步；现阶段可在「音乐 → 账号」通过离线加密二维码单向导入。",
                        small = true,
                    )
                }
                HcSwitch(
                    checked = musicReservedEnabled,
                    onCheckedChange = { enabled ->
                        if (enabled) {
                            pendingSyncModal = AppPermissionModals.syncSensitiveScope(
                                "音乐账号会话（预留）",
                                "开启后将预留端到端加密的音乐账号会话跨设备同步授权（当前桌面端尚未开放同步端点，仅保存本机开关）。",
                                isReservedMusic = true,
                            ) to {
                                model.setting(MUSIC_SYNC_ACCOUNTS_ENABLED_OPTION, "on")
                                model.notify("已预留音乐账号会话同步授权（当前仅本机加密）")
                            }
                        } else {
                            model.setting(MUSIC_SYNC_ACCOUNTS_ENABLED_OPTION, "off")
                            model.notify("已关闭音乐账号会话同步预留")
                        }
                    },
                )
            }
        }

        PrimaryButton(
            onClick = {
                val editor = nav.currentBackStackEntry
                val scopes = buildSet {
                    if (todoEnabled) add(SyncScope.TODO)
                    if (eventEnabled) add(SyncScope.EVENT)
                    if (taskEnabled) add(SyncScope.TASK)
                    if (memoryEnabled) add(SyncScope.MEMORY)
                    if (financeEnabled) {
                        add(SyncScope.ACCOUNT)
                        add(SyncScope.FINANCE)
                    }
                }
                val scopeLabels = buildList {
                    if (todoEnabled) add("待办")
                    if (eventEnabled) add("本机日程")
                    if (taskEnabled) add("任务")
                    if (memoryEnabled) add("私人记忆")
                    if (financeEnabled) add("财务")
                }.joinToString("、")
                pendingSyncModal = AppPermissionModals.syncPairConfirm(address, scopeLabels) to {
                    model.pairSyncDevice(address, code, scopes) { ok ->
                        if (ok) {
                            code = ""
                            if (nav.currentBackStackEntry == editor) nav.popBackStack()
                        }
                    }
                }
            },
            enabled = valid,
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (busy) {
                CircularProgressIndicator(
                    Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary,
                )
                Spacer(Modifier.width(8.dp))
                Text("正在验证并配对…")
            } else {
                Text("验证并配对")
            }
        }
        pendingSyncModal?.let { (spec, onConfirmAction) ->
            PermissionModalDialog(
                spec = spec,
                onConfirm = {
                    pendingSyncModal = null
                    onConfirmAction()
                },
                onDismiss = { pendingSyncModal = null },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SyncConflictsScreen(snapshot: Snapshot, model: WorkbenchModel, nav: NavController) {
    val syncing by model.syncing.collectAsStateWithLifecycle()
    val conflicts = remember(snapshot.syncConflicts) { snapshot.openSyncConflicts() }
    val devicesById = remember(snapshot.syncDevices) { snapshot.syncDevices.associateBy { it.id } }
    val accountNames = remember(snapshot) { snapshot[Kind.ACCOUNT].associate { it.id to it.title } }

    ListPage("同步冲突处理", "逐条对比本机与远端版本，由你决定保留方案", back = { nav.popBackStack() }) {
        if (conflicts.isEmpty()) {
            item {
                Empty(
                    AppIcons.CheckCircleOutline,
                    "没有待处理的同步冲突",
                    "同步遇到需手动处理的版本时，会在这里显示。",
                )
            }
        }

        items(conflicts, key = { it.id }) { conflict ->
            val device = devicesById[conflict.deviceId]
            val peerName = device?.name ?: "已配对节点"
            val local = snapshot.find(conflict.entryId)?.takeIf { it.kind == conflict.kind }?.let { SyncPayload.fromEntry(it) }
            val remote = conflict.remotePayload()
            val base = conflict.basePayload()
            val isModifyDelete = local == null || conflict.remoteDeleted

            Panel {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Glyph(AppIcons.WarningAmber, size = 34)
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (isModifyDelete) "修改与删除冲突" else "双端内容冲突",
                            fontWeight = FontWeight.Bold,
                        )
                        Muted("${conflict.kind.title} · $peerName · ${formatTime(conflict.detectedAt)}", small = true)
                    }
                }

                if (base != null) {
                    val baseSummary = if (conflict.kind == Kind.FINANCE && base.amount != null) {
                        val sign = if (base.financeType == FINANCE_TYPE_INCOME) base.amount else -base.amount
                        "${base.title}（${formatMoney(sign, showPlus = true)}）"
                    } else base.title
                    Muted("上次共同版本 · $baseSummary", small = true)
                }

                ConflictVersionBox(
                    heading = "本机版本",
                    deleted = local == null,
                    payload = local,
                    kind = conflict.kind,
                    accountNames = accountNames,
                )
                ConflictVersionBox(
                    heading = "远端版本（v${conflict.remoteVersion}）",
                    deleted = conflict.remoteDeleted,
                    payload = remote,
                    kind = conflict.kind,
                    accountNames = accountNames,
                )

                if (conflict.kind == Kind.FINANCE) {
                    Muted("财务金额冲突建议「保留两版」，核对后再手动删除重复项。", small = true)
                    if (device?.supports(Kind.ACCOUNT) != true) {
                        Muted("当前节点仅获收支授权，本机账户归属独立保留。", small = true)
                    }
                }
                val deletedMemoryLateWrite = conflict.kind == Kind.MEMORY && local == null && !conflict.remoteDeleted
                if (deletedMemoryLateWrite) {
                    Muted("该私人记忆已在本机删除，不会自动恢复。若选择恢复远端版本，外部 API 共享默认保持关闭。", small = true)
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    OutlineButton(enabled = syncing == null, onClick = { model.resolveSyncConflict(conflict.id, ConflictResolution.KEEP_LOCAL) }) {
                        Text(if (deletedMemoryLateWrite) "保持删除" else "保留本机")
                    }
                    OutlineButton(enabled = syncing == null, onClick = { model.resolveSyncConflict(conflict.id, ConflictResolution.USE_REMOTE) }) {
                        Text(if (deletedMemoryLateWrite) "恢复远端版本" else "采用远端")
                    }
                    if (local != null) {
                        TonalButton(enabled = syncing == null, onClick = { model.resolveSyncConflict(conflict.id, ConflictResolution.KEEP_BOTH) }) {
                            Text("保留两版")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConflictVersionBox(
    heading: String,
    deleted: Boolean,
    payload: SyncPayload?,
    kind: Kind,
    accountNames: Map<String, String>,
) {
    val colors = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.small
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surfaceVariant.copy(alpha = 0.55f))
            .border(1.dp, colors.outlineVariant, shape)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(heading, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = colors.primary)
        if (deleted || payload == null) {
            Text("该${kind.title}在此端已被删除", fontWeight = FontWeight.Medium, color = colors.error)
        } else {
            Text(payload.title.ifBlank { "未命名${kind.title}" }, fontWeight = FontWeight.SemiBold)
            val meta = buildList {
                when (kind) {
                    Kind.EVENT -> add(payload.startTime.orEmpty().ifBlank { "全天" })
                    Kind.TASK -> add("状态 · ${TaskStatus.read(payload.status.orEmpty()).label}")
                    Kind.MEMORY -> {
                        val label = MemoryType.entries.firstOrNull { it.name == payload.category }?.label ?: MemoryType.PROFILE.label
                        add("类别 · $label")
                    }
                    Kind.ACCOUNT -> {
                        add(payload.accountType.orEmpty().ifBlank { "其他" })
                        add("期初 ${formatMoney(payload.amount ?: 0L)}")
                        add(if (payload.archived) "已归档" else "使用中")
                    }
                    Kind.FINANCE -> {
                        val isIncome = payload.financeType == FINANCE_TYPE_INCOME
                        val cents = payload.amount ?: 0L
                        add("${if (isIncome) "收入" else "支出"} ${formatMoney(if (isIncome) cents else -cents, showPlus = true)}")
                        add(payload.financeCategory.orEmpty().ifBlank { "其他" })
                        val accId = payload.accountId.orEmpty()
                        add(if (accId.isBlank()) "未指定账户" else accountNames[accId] ?: "账户 ${accId.take(6)}")
                    }
                    else -> add(if (payload.flag) "已完成" else "未完成")
                }
                if (payload.day.isNotBlank()) add("日期 ${payload.day}")
                if (payload.reminder.isNotBlank()) add("提醒 ${payload.reminder}")
            }.joinToString(" · ")
            Muted(meta, small = true)
            if (payload.body.isNotBlank()) {
                val prefix = if (kind == Kind.MEMORY) "内容" else "备注"
                Muted("$prefix · ${payload.body.take(160)}", small = true)
            }
        }
    }
}
