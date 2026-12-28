package com.hourchord.android

import android.Manifest
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal const val DEVICE_DATA_ROUTE = "device-data"
internal const val DEVICE_DATA_ROUTE_PATTERN = "device-data/{tab}"

internal enum class DeviceDataTab(val key: String, val label: String, val permKey: String) {
    CONTACTS("contacts", "联系人", PERM_KEY_CONTACTS_READ),
    SMS("sms", "短信", PERM_KEY_SMS_READ),
    CALLS("calls", "通话", PERM_KEY_CALL_LOG_READ),
    PHONE("phone", "设备", PERM_KEY_PHONE_STATE_READ),
    NOTIFICATIONS("notifications", "通知", PERM_KEY_NOTIFICATION_LISTENER),
    USAGE("usage", "屏幕时长", PERM_KEY_USAGE_STATS),
    FILES("files", "文件", PERM_KEY_MANAGE_STORAGE);

    companion object {
        fun fromKey(raw: String?): DeviceDataTab =
            entries.firstOrNull { it.key.equals(raw?.trim(), ignoreCase = true) } ?: CONTACTS
    }
}

private val deviceTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.ROOT)
private val clockShortFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)

private fun formatEpoch(millis: Long): String = runCatching {
    Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).format(deviceTimeFormatter)
}.getOrDefault("")

private fun formatClockShort(millis: Long): String = runCatching {
    Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).format(clockShortFormatter)
}.getOrDefault("")

@Composable
internal fun DeviceDataScreen(
    initialTabKey: String,
    snapshot: Snapshot,
    model: WorkbenchModel,
    nav: NavController,
) {
    val context = LocalContext.current
    val hc = hcColors
    val scope = rememberCoroutineScope()
    var selectedTabKey by rememberSaveable(initialTabKey) { mutableStateOf(DeviceDataTab.fromKey(initialTabKey).key) }
    val activeTab = DeviceDataTab.fromKey(selectedTabKey)

    var resumeTick by remember { mutableIntStateOf(0) }
    var refreshTick by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        resumeTick++
        onPauseOrDispose {}
    }

    val permStates = rememberDevicePermissionStates(resumeTick)
    val tabEnabled = permStates[activeTab.permKey] == true && !snapshot.isAppPermissionLocallyDisabled(activeTab.permKey)
    val writeContactsEnabled = permStates[PERM_KEY_CONTACTS_WRITE] == true &&
        !snapshot.isAppPermissionLocallyDisabled(PERM_KEY_CONTACTS_WRITE)

    // 联系人状态
    var contactQuery by rememberSaveable { mutableStateOf("") }
    var debouncedContactQuery by remember { mutableStateOf("") }
    LaunchedEffect(contactQuery) {
        delay(300L)
        debouncedContactQuery = contactQuery.trim()
    }
    var showNewContactDialog by remember { mutableStateOf(false) }
    var pendingContactPermModal by remember { mutableStateOf(false) }
    var pendingContactConfirm by remember { mutableStateOf<Triple<String, String, String>?>(null) }

    val writeContactLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        resumeTick++
        if (granted) {
            model.setAppPermissionEnabled(PERM_KEY_CONTACTS_WRITE, true)
            showNewContactDialog = true
        } else {
            model.notify("未授予写入联系人权限")
        }
    }

    // 短信状态
    var smsBox by rememberSaveable { mutableStateOf(SmsBox.ALL) }
    var smsQuery by rememberSaveable { mutableStateOf("") }
    var debouncedSmsQuery by remember { mutableStateOf("") }
    LaunchedEffect(smsQuery) {
        delay(300L)
        debouncedSmsQuery = smsQuery.trim()
    }
    var expandedSmsIdx by remember { mutableStateOf<Int?>(null) }

    // 通话状态
    var missedOnly by rememberSaveable { mutableStateOf(false) }

    // 通知状态
    val notifications by NotificationStore.notifications.collectAsStateWithLifecycle()
    val socialConversations by SocialMessageStore.conversations.collectAsStateWithLifecycle()
    var pendingClearKey by remember { mutableStateOf<String?>(null) }
    var pendingClearAllCount by remember { mutableStateOf<Int?>(null) }

    // 屏幕时长状态
    var usageDays by rememberSaveable { mutableIntStateOf(1) }

    // 文件状态
    val rootDir = remember { SharedStorageAccess.rootDirectory() }
    var currentPath by rememberSaveable { mutableStateOf(rootDir.absolutePath) }
    var fileQuery by rememberSaveable { mutableStateOf("") }
    var debouncedFileQuery by remember { mutableStateOf("") }
    LaunchedEffect(fileQuery) {
        delay(350L)
        debouncedFileQuery = fileQuery.trim()
    }
    var previewFileTitle by remember { mutableStateOf<String?>(null) }
    var previewFileContent by remember { mutableStateOf<String?>(null) }

    // 数据加载（IO 线程）
    val contactsResult by produceState<Result<List<DeviceContact>>?>(
        initialValue = null,
        key1 = activeTab,
        key2 = tabEnabled,
        key3 = "$debouncedContactQuery|$refreshTick|$resumeTick",
    ) {
        value = if (activeTab == DeviceDataTab.CONTACTS && tabEnabled) {
            withContext(Dispatchers.IO) {
                DeviceContactsAccess.search(context, debouncedContactQuery, limit = 50, snapshot = snapshot)
            }
        } else null
    }

    val smsResult by produceState<Result<List<DeviceSms>>?>(
        initialValue = null,
        key1 = activeTab,
        key2 = tabEnabled,
        key3 = "${smsBox.name}|$debouncedSmsQuery|$refreshTick|$resumeTick",
    ) {
        value = if (activeTab == DeviceDataTab.SMS && tabEnabled) {
            withContext(Dispatchers.IO) {
                DeviceSmsAccess.read(context, smsBox, debouncedSmsQuery, limit = 50, snapshot = snapshot)
            }
        } else null
    }

    val callsResult by produceState<Result<List<DeviceCall>>?>(
        initialValue = null,
        key1 = activeTab,
        key2 = tabEnabled,
        key3 = "$missedOnly|$refreshTick|$resumeTick",
    ) {
        value = if (activeTab == DeviceDataTab.CALLS && tabEnabled) {
            withContext(Dispatchers.IO) {
                DeviceCallLogAccess.read(context, missedOnly = missedOnly, limit = 50, snapshot = snapshot)
            }
        } else null
    }

    val phoneStatusResult by produceState<Result<DevicePhoneStatus>?>(
        initialValue = null,
        key1 = activeTab,
        key2 = tabEnabled,
        key3 = "$refreshTick|$resumeTick",
    ) {
        value = if (activeTab == DeviceDataTab.PHONE && tabEnabled) {
            withContext(Dispatchers.IO) {
                DevicePhoneStateAccess.read(context, snapshot = snapshot)
            }
        } else null
    }

    val mediaSessions by produceState<List<MediaSessionInfo>>(
        initialValue = emptyList(),
        key1 = activeTab,
        key2 = tabEnabled,
        key3 = "$refreshTick|$resumeTick|${notifications.size}",
    ) {
        value = if (activeTab == DeviceDataTab.NOTIFICATIONS && tabEnabled) {
            withContext(Dispatchers.IO) {
                NotificationListenerAccess.mediaSessions(context, snapshot = snapshot)
            }
        } else emptyList()
    }

    val usageResult by produceState<Result<UsageSummary>?>(
        initialValue = null,
        key1 = activeTab,
        key2 = tabEnabled,
        key3 = "$usageDays|$refreshTick|$resumeTick",
    ) {
        value = if (activeTab == DeviceDataTab.USAGE && tabEnabled) {
            withContext(Dispatchers.IO) {
                UsageStatsAccess.todaySummary(context, days = usageDays, snapshot = snapshot)
            }
        } else null
    }

    val filesResult by produceState<Result<List<File>>?>(
        initialValue = null,
        key1 = activeTab,
        key2 = tabEnabled,
        key3 = "$currentPath|$debouncedFileQuery|$refreshTick|$resumeTick",
    ) {
        value = if (activeTab == DeviceDataTab.FILES && tabEnabled) {
            withContext(Dispatchers.IO) {
                val targetDir = File(currentPath).takeIf { it.exists() && it.isDirectory } ?: rootDir
                if (debouncedFileQuery.isNotEmpty()) {
                    SharedStorageAccess.search(context, targetDir, debouncedFileQuery, snapshot = snapshot)
                } else {
                    SharedStorageAccess.list(context, targetDir, snapshot = snapshot)
                }
            }
        } else null
    }

    ListPage(
        title = "设备数据",
        subtitle = "本机离线查看 · 遵循应用权限开关",
        back = { nav.popBackStack() },
        trailing = {
            if (activeTab == DeviceDataTab.CONTACTS && tabEnabled) {
                ActionIcon(onClick = {
                    when {
                        !DeviceContactsAccess.grantedWrite(context) -> pendingContactPermModal = true
                        snapshot.isAppPermissionLocallyDisabled(PERM_KEY_CONTACTS_WRITE) -> {
                            model.setAppPermissionEnabled(PERM_KEY_CONTACTS_WRITE, true)
                            showNewContactDialog = true
                        }
                        else -> showNewContactDialog = true
                    }
                }) {
                    Icon(AppIcons.Add, "新建联系人")
                }
            } else if (tabEnabled) {
                ActionIcon(onClick = { refreshTick++ }) {
                    Icon(AppIcons.Refresh, "刷新")
                }
            }
        },
    ) {
        item(key = "device-tabs") {
            ScrollChips(
                labels = DeviceDataTab.entries.map { it.label },
                selected = activeTab.label,
                select = { label ->
                    selectedTabKey = DeviceDataTab.entries.first { it.label == label }.key
                },
            )
        }

        if (!tabEnabled) {
            item(key = "permission-empty-${activeTab.key}") {
                Empty(
                    icon = AppIcons.Lock,
                    title = "「${activeTab.label}」权限未启用",
                    detail = if (permStates[activeTab.permKey] == true) {
                        "你已在「我的 → 应用权限」单独停用此功能，可随时前往重新开启。"
                    } else {
                        "尚未获得对应 Android 系统权限，请前往「应用权限」查看说明并授权。"
                    },
                    action = "前往应用权限",
                ) {
                    nav.navigate(APP_PERMISSIONS_ROUTE)
                }
            }
            return@ListPage
        }

        when (activeTab) {
            DeviceDataTab.CONTACTS -> {
                item(key = "contacts-search") {
                    OutlinedTextField(
                        value = contactQuery,
                        onValueChange = { contactQuery = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        leadingIcon = { Icon(AppIcons.Search, null, Modifier.size(18.dp)) },
                        placeholder = { Text("按联系人姓名搜索") },
                    )
                }
                val list = contactsResult?.getOrNull()
                val err = contactsResult?.exceptionOrNull()?.message
                when {
                    err != null -> item(key = "contacts-err") { Empty(AppIcons.WarningAmber, "读取失败", err) }
                    list == null -> item(key = "contacts-loading") {
                        Panel { Muted("正在读取联系人…") }
                    }
                    list.isEmpty() -> item(key = "contacts-empty") {
                        Empty(
                            icon = AppIcons.PersonOutline,
                            title = if (debouncedContactQuery.isEmpty()) "通讯录暂无联系人" else "没有匹配的联系人",
                            detail = if (writeContactsEnabled) "点击右上角 + 可新建系统联系人" else "",
                        )
                    }
                    else -> items(list, key = { "c-${it.id}" }) { contact ->
                        Panel {
                            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(contact.name, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = hc.label)
                                if (contact.phones.isNotEmpty()) {
                                    Text(contact.phones.joinToString(" · "), fontSize = 13.sp, color = hc.label)
                                }
                                if (contact.emails.isNotEmpty()) {
                                    Muted(contact.emails.joinToString(" · "), small = true)
                                }
                                if (contact.phones.isEmpty() && contact.emails.isEmpty()) {
                                    Muted("无电话或邮箱记录", small = true)
                                }
                            }
                        }
                    }
                }
            }

            DeviceDataTab.SMS -> {
                item(key = "sms-controls") {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        HcSegmentedControl(
                            labels = SmsBox.entries.map { it.label },
                            selected = smsBox.label,
                            onSelect = { label ->
                                smsBox = SmsBox.entries.first { it.label == label }
                                expandedSmsIdx = null
                            },
                        )
                        OutlinedTextField(
                            value = smsQuery,
                            onValueChange = { smsQuery = it },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            leadingIcon = { Icon(AppIcons.Search, null, Modifier.size(18.dp)) },
                            placeholder = { Text("按号码或短信正文关键词过滤") },
                        )
                    }
                }
                val list = smsResult?.getOrNull()
                val err = smsResult?.exceptionOrNull()?.message
                when {
                    err != null -> item(key = "sms-err") { Empty(AppIcons.WarningAmber, "读取短信失败", err) }
                    list == null -> item(key = "sms-loading") { Panel { Muted("正在读取短信…") } }
                    list.isEmpty() -> item(key = "sms-empty") {
                        Empty(AppIcons.ChatBubbleOutline, "没有符合条件的短信", "应用仅支持只读查看与搜索，绝不发送短信。")
                    }
                    else -> items(list.indices.toList(), key = { idx -> "sms-$idx-${list[idx].dateMillis}" }) { idx ->
                        val sms = list[idx]
                        val expanded = expandedSmsIdx == idx
                        val maskedSummary = remember(sms.body) { snippet(maskVerificationCodes(sms.body), 80) }
                        Panel(
                            modifier = Modifier.clickable {
                                expandedSmsIdx = if (expanded) null else idx
                            },
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(sms.address, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = hc.label)
                                    Muted("${smsTypeLabel(sms.type)} · ${formatEpoch(sms.dateMillis)}", small = true)
                                }
                                Text(
                                    text = if (expanded) sms.body else maskedSummary,
                                    fontSize = 13.sp,
                                    lineHeight = 19.sp,
                                    color = hc.secondaryLabel,
                                )
                                Muted(if (expanded) "点击收起全文" else "列表已对验证码打码 · 点击查看原文", small = true)
                            }
                        }
                    }
                }
            }

            DeviceDataTab.CALLS -> {
                item(key = "calls-filter") {
                    HcSegmentedControl(
                        labels = listOf("全部记录", "未接来电"),
                        selected = if (missedOnly) "未接来电" else "全部记录",
                        onSelect = { label -> missedOnly = label == "未接来电" },
                    )
                }
                val list = callsResult?.getOrNull()
                val err = callsResult?.exceptionOrNull()?.message
                when {
                    err != null -> item(key = "calls-err") { Empty(AppIcons.WarningAmber, "读取通话记录失败", err) }
                    list == null -> item(key = "calls-loading") { Panel { Muted("正在读取通话记录…") } }
                    list.isEmpty() -> item(key = "calls-empty") {
                        Empty(AppIcons.PhoneAndroid, if (missedOnly) "暂无未接来电" else "暂无通话记录")
                    }
                    else -> items(list.indices.toList(), key = { idx -> "call-$idx-${list[idx].dateMillis}" }) { idx ->
                        val call = list[idx]
                        val primaryName = call.cachedName.ifBlank { call.number }
                        Panel {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(primaryName, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = hc.label)
                                    val sub = buildList {
                                        if (call.cachedName.isNotBlank()) add(call.number)
                                        add(callTypeLabel(call.type))
                                        add(formatCallDuration(call.durationSec))
                                    }.joinToString(" · ")
                                    Muted(sub, small = true)
                                }
                                Muted(formatEpoch(call.dateMillis), small = true)
                            }
                        }
                    }
                }
            }

            DeviceDataTab.PHONE -> {
                val status = phoneStatusResult?.getOrNull()
                val err = phoneStatusResult?.exceptionOrNull()?.message
                when {
                    err != null -> item(key = "phone-err") { Empty(AppIcons.WarningAmber, "读取设备状态失败", err) }
                    status == null -> item(key = "phone-loading") { Panel { Muted("正在读取设备状态…") } }
                    else -> {
                        item(key = "phone-card") {
                            GroupedPanel {
                                PhoneFieldRow("SIM 状态", status.simStateLabel)
                                HcInsetDivider()
                                PhoneFieldRow("SIM 运营商", status.simOperator)
                                HcInsetDivider()
                                PhoneFieldRow("网络运营商", status.networkOperator)
                                HcInsetDivider()
                                PhoneFieldRow("电话制式", status.phoneTypeLabel)
                                HcInsetDivider()
                                PhoneFieldRow("蜂窝网络类型", status.networkTypeLabel)
                                HcInsetDivider()
                                PhoneFieldRow(
                                    "移动数据开关",
                                    when (status.dataEnabled) {
                                        true -> "已开启"
                                        false -> "已关闭"
                                        null -> "系统未提供状态"
                                    },
                                )
                            }
                        }
                        item(key = "phone-privacy-note") {
                            Panel {
                                Muted("隐私说明：严格遵守最小读取原则，绝不获取 IMEI、IMSI 或本机手机号码。", small = true)
                            }
                        }
                    }
                }
            }

            DeviceDataTab.NOTIFICATIONS -> {
                if (mediaSessions.isNotEmpty()) {
                    item(key = "media-sessions-title") { SectionTitle("活动媒体会话（${mediaSessions.size}）") }
                    items(mediaSessions, key = { "media-${it.packageName}" }) { session ->
                        Panel {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(session.title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = hc.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Muted(listOf(session.appLabel, session.artist).filter(String::isNotBlank).joinToString(" · "), small = true)
                                }
                                ActionIcon(onClick = {
                                    NotificationListenerAccess.controlMedia(context, session.packageName, DeviceMediaAction.PREVIOUS, snapshot)
                                        .onSuccess { refreshTick++ }
                                        .onFailure { model.notify(it.message) }
                                }) { Icon(AppIcons.SkipPrevious, "上一首") }
                                ActionIcon(onClick = {
                                    val act = if (session.isPlaying) DeviceMediaAction.PAUSE else DeviceMediaAction.PLAY
                                    NotificationListenerAccess.controlMedia(context, session.packageName, act, snapshot)
                                        .onSuccess { refreshTick++ }
                                        .onFailure { model.notify(it.message) }
                                }) { Icon(if (session.isPlaying) AppIcons.Pause else AppIcons.PlayArrow, if (session.isPlaying) "暂停" else "播放") }
                                ActionIcon(onClick = {
                                    NotificationListenerAccess.controlMedia(context, session.packageName, DeviceMediaAction.NEXT, snapshot)
                                        .onSuccess { refreshTick++ }
                                        .onFailure { model.notify(it.message) }
                                }) { Icon(AppIcons.SkipNext, "下一首") }
                            }
                        }
                    }
                }

                val clearableCount = notifications.count { it.clearable }
                item(key = "notif-header") {
                    SectionTitle(
                        title = "状态栏通知（仅内存 · ${notifications.size}/200）",
                        action = if (clearableCount > 0) "全部清除" else null,
                        onClick = { pendingClearAllCount = clearableCount },
                    )
                }

                if (notifications.isEmpty()) {
                    item(key = "notif-empty") {
                        Empty(
                            icon = AppIcons.NotificationsActive,
                            title = "当前没有已捕获的通知",
                            detail = "通知仅保存在内存中，新通知到达后会实时显示在此处；关闭权限即清空。",
                        )
                    }
                } else {
                    items(notifications, key = { it.key }) { n ->
                        Panel {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text("${n.appLabel} · ${n.title}", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = hc.label, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Muted(formatClockShort(n.postTime), small = true)
                                }
                                if (n.text.isNotBlank()) {
                                    Text(n.text, fontSize = 13.sp, lineHeight = 18.sp, color = hc.secondaryLabel)
                                }
                                if (n.clearable) {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                        LinkButton(
                                            onClick = { pendingClearKey = n.key },
                                            contentPadding = PaddingValues(start = 8.dp, end = 0.dp, top = 2.dp, bottom = 2.dp),
                                        ) { Text("清除", fontSize = 12.sp) }
                                    }
                                }
                            }
                        }
                    }
                }

                item(key = "social-header") {
                    SectionTitle(title = "社交会话消息（仅内存 · ${socialConversations.size}）")
                }
                if (socialConversations.isEmpty()) {
                    item(key = "social-empty") {
                        Empty(
                            icon = AppIcons.NotificationsActive,
                            title = "当前没有社交会话消息",
                            detail = "开启通知监听后，微信/QQ 等应用的会话通知会聚合在此；验证码默认脱敏，关闭权限即清空。",
                        )
                    }
                } else {
                    items(socialConversations, key = { it.notificationKey }) { c ->
                        Panel {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        "${c.appLabel} · ${c.title}",
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = hc.label,
                                        modifier = Modifier.weight(1f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Muted(formatClockShort(c.postTime), small = true)
                                }
                                c.messages.takeLast(3).forEach { m ->
                                    Text(
                                        "${m.sender.ifBlank { "对方" }}：${m.text}",
                                        fontSize = 13.sp,
                                        lineHeight = 18.sp,
                                        color = hc.secondaryLabel,
                                    )
                                }
                                Muted(
                                    if (c.canReply) "可在助手说「回复${c.appLabel}${c.title}：…」经确认卡片直回"
                                    else "该通知无官方回复入口，可在助手分享文案",
                                    small = true,
                                )
                            }
                        }
                    }
                }
            }

            DeviceDataTab.USAGE -> {
                item(key = "usage-range") {
                    HcSegmentedControl(
                        labels = listOf("今日", "近 7 天"),
                        selected = if (usageDays == 1) "今日" else "近 7 天",
                        onSelect = { usageDays = if (it == "今日") 1 else 7 },
                    )
                }
                val summary = usageResult?.getOrNull()
                val err = usageResult?.exceptionOrNull()?.message
                when {
                    err != null -> item(key = "usage-err") { Empty(AppIcons.WarningAmber, "读取使用统计失败", err) }
                    summary == null -> item(key = "usage-loading") { Panel { Muted("正在汇总应用使用统计…") } }
                    else -> {
                        item(key = "usage-total") {
                            Panel {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Muted(if (usageDays == 1) "今日屏幕使用总时长" else "近 7 天累计屏幕使用时长", small = true)
                                    Text(
                                        text = formatDurationCompact(summary.totalMs),
                                        fontSize = 24.sp,
                                        fontWeight = FontWeight.Bold,
                                        style = LocalTextStyle.current.copy(fontFeatureSettings = HcTabularNums),
                                        color = hc.label,
                                    )
                                }
                            }
                        }
                        if (summary.topApps.isEmpty()) {
                            item(key = "usage-empty") {
                                Empty(AppIcons.BarChart, "暂无前台应用记录", "使用手机其他应用后再返回查看。")
                            }
                        } else {
                            item(key = "usage-top-title") { SectionTitle("高频使用应用（前 10）") }
                            item(key = "usage-top-list") {
                                val topList = summary.topApps.take(10)
                                val maxDur = topList.maxOfOrNull { it.durationMs }?.coerceAtLeast(1L) ?: 1L
                                GroupedPanel {
                                    topList.forEachIndexed { idx, app ->
                                        if (idx > 0) HcInsetDivider()
                                        Column(
                                            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                                            verticalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                                Text(app.appLabel, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = hc.label, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                Text(
                                                    text = formatDurationCompact(app.durationMs),
                                                    fontSize = 13.sp,
                                                    style = LocalTextStyle.current.copy(fontFeatureSettings = HcTabularNums),
                                                    color = hc.secondaryLabel,
                                                )
                                            }
                                            Box(
                                                Modifier
                                                    .fillMaxWidth()
                                                    .height(4.dp)
                                                    .clip(RoundedCornerShape(999.dp))
                                                    .background(hc.fill),
                                            ) {
                                                Box(
                                                    Modifier
                                                        .fillMaxWidth((app.durationMs.toFloat() / maxDur.toFloat()).coerceIn(0.03f, 1f))
                                                        .fillMaxHeight()
                                                        .clip(RoundedCornerShape(999.dp))
                                                        .background(hc.brand),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        if (summary.sessions.isNotEmpty()) {
                            item(key = "usage-sessions-title") { SectionTitle("最近使用时间线（前 20）") }
                            items(summary.sessions.take(20), key = { "sess-${it.packageName}-${it.startMillis}" }) { sess ->
                                Panel {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Text(sess.appLabel, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = hc.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Muted("${formatClockShort(sess.startMillis)} – ${formatClockShort(sess.endMillis)}", small = true)
                                        }
                                        Text(formatDurationCompact(sess.endMillis - sess.startMillis), fontSize = 12.sp, style = LocalTextStyle.current.copy(fontFeatureSettings = HcTabularNums), color = hc.secondaryLabel)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            DeviceDataTab.FILES -> {
                item(key = "files-nav") {
                    val curDir = remember(currentPath) { File(currentPath) }
                    val rootAbs = remember { rootDir.absolutePath.trimEnd(File.separatorChar) }
                    val relParts = remember(currentPath) {
                        val abs = curDir.absolutePath.trimEnd(File.separatorChar)
                        if (abs == rootAbs) emptyList()
                        else abs.removePrefix(rootAbs).trimStart(File.separatorChar).split(File.separatorChar).filter { it.isNotEmpty() }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            ChoiceChip(
                                selected = relParts.isEmpty(),
                                onClick = { currentPath = rootDir.absolutePath },
                                label = { Text("内部存储") },
                            )
                            relParts.forEachIndexed { idx, segment ->
                                Icon(AppIcons.ChevronRight, null, Modifier.size(14.dp), tint = hc.tertiaryLabel)
                                val target = File(rootDir, relParts.take(idx + 1).joinToString(File.separator))
                                ChoiceChip(
                                    selected = idx == relParts.lastIndex,
                                    onClick = { currentPath = target.absolutePath },
                                    label = { Text(segment) },
                                )
                            }
                        }
                        OutlinedTextField(
                            value = fileQuery,
                            onValueChange = { fileQuery = it },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            leadingIcon = { Icon(AppIcons.Search, null, Modifier.size(18.dp)) },
                            placeholder = { Text("按文件名搜索（当前目录起，仅只读）") },
                        )
                    }
                }
                val fileList = filesResult?.getOrNull()
                val err = filesResult?.exceptionOrNull()?.message
                when {
                    err != null -> item(key = "files-err") { Empty(AppIcons.WarningAmber, "读取文件失败", err) }
                    fileList == null -> item(key = "files-loading") { Panel { Muted("正在读取目录…") } }
                    fileList.isEmpty() -> item(key = "files-empty") {
                        Empty(AppIcons.FolderOpen, if (debouncedFileQuery.isEmpty()) "该目录为空" else "未找到匹配文件")
                    }
                    else -> items(fileList, key = { "f-${it.absolutePath}" }) { f ->
                        val sizeText = if (f.isDirectory) "文件夹" else Formatter.formatShortFileSize(context, f.length())
                        Panel(
                            modifier = Modifier
                                .clip(MaterialTheme.shapes.large)
                                .clickable {
                                    if (f.isDirectory) {
                                    fileQuery = ""
                                    debouncedFileQuery = ""
                                    currentPath = f.absolutePath
                                } else if (SharedStorageAccess.isTextPreviewSupported(f)) {
                                    scope.launch {
                                        val res = withContext(Dispatchers.IO) {
                                            SharedStorageAccess.readTextPreview(context, f, snapshot = snapshot)
                                        }
                                        res.onSuccess { txt ->
                                            previewFileTitle = f.name
                                            previewFileContent = txt
                                        }.onFailure { model.notify(it.message ?: "无法预览该文件") }
                                    }
                                } else {
                                    model.notify("${f.name} · $sizeText（仅支持预览纯文本文件）")
                                }
                            },
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(
                                    imageVector = if (f.isDirectory) AppIcons.FolderOpen else AppIcons.Description,
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp),
                                    tint = if (f.isDirectory) hc.brand else hc.secondaryLabel,
                                )
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(f.name, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = hc.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Muted("$sizeText · ${formatEpoch(f.lastModified())}", small = true)
                                }
                                if (f.isDirectory || SharedStorageAccess.isTextPreviewSupported(f)) {
                                    Icon(AppIcons.ChevronRight, null, Modifier.size(16.dp), tint = hc.tertiaryLabel)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (pendingContactPermModal) {
        PermissionModalDialog(
            spec = AppPermissionModals.contactsWrite(forSettings = false),
            onConfirm = {
                pendingContactPermModal = false
                writeContactLauncher.launch(Manifest.permission.WRITE_CONTACTS)
            },
            onDismiss = { pendingContactPermModal = false },
        )
    }

    if (showNewContactDialog) {
        NewContactFormDialog(
            onDismiss = { showNewContactDialog = false },
            onSubmit = { name, phone, email ->
                showNewContactDialog = false
                pendingContactConfirm = Triple(name, phone, email)
            },
        )
    }

    pendingContactConfirm?.let { (name, phone, email) ->
        PermissionModalDialog(
            spec = AppPermissionModals.contactWriteConfirm(name, phone),
            onConfirm = {
                pendingContactConfirm = null
                scope.launch {
                    val res = withContext(Dispatchers.IO) {
                        DeviceContactsAccess.insert(context, name, phone, email, snapshot)
                    }
                    res.onSuccess {
                        model.recordDeviceAudit("新建系统联系人", name)
                        model.notify("已保存联系人「$name」")
                        refreshTick++
                    }.onFailure { model.notify(it.message ?: "保存联系人失败") }
                }
            },
            onDismiss = { pendingContactConfirm = null },
        )
    }

    pendingClearKey?.let { key ->
        PermissionModalDialog(
            spec = AppPermissionModals.notificationClearConfirm(1),
            onConfirm = {
                pendingClearKey = null
                NotificationListenerAccess.clearOne(context, key, snapshot)
                    .onSuccess { model.notify("已清除通知") }
                    .onFailure { model.notify(it.message ?: "清除失败") }
            },
            onDismiss = { pendingClearKey = null },
        )
    }

    pendingClearAllCount?.let { count ->
        PermissionModalDialog(
            spec = AppPermissionModals.notificationClearConfirm(count),
            onConfirm = {
                pendingClearAllCount = null
                NotificationListenerAccess.clearAll(context, snapshot)
                    .onSuccess { model.notify("已清除可清除通知") }
                    .onFailure { model.notify(it.message ?: "清除失败") }
            },
            onDismiss = { pendingClearAllCount = null },
        )
    }

    if (previewFileTitle != null && previewFileContent != null) {
        AlertDialog(
            onDismissRequest = {
                previewFileTitle = null
                previewFileContent = null
            },
            title = { Text(previewFileTitle.orEmpty()) },
            text = {
                SelectionContainer {
                    Column(Modifier.fillMaxWidth().heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                        Text(
                            text = previewFileContent.orEmpty(),
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace,
                            lineHeight = 18.sp,
                        )
                    }
                }
            },
            confirmButton = {
                LinkButton(onClick = {
                    previewFileTitle = null
                    previewFileContent = null
                }) { Text("关闭") }
            },
        )
    }
}

@Composable
private fun PhoneFieldRow(label: String, value: String) {
    val hc = hcColors
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, fontSize = 14.sp, color = hc.secondaryLabel)
        Text(value, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = hc.label)
    }
}

@Composable
private fun NewContactFormDialog(
    onDismiss: () -> Unit,
    onSubmit: (String, String, String) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("新建系统联系人") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(60) },
                    label = { Text("姓名（必填）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = phone,
                    onValueChange = { phone = it.take(40) },
                    label = { Text("电话号码（选填）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = email,
                    onValueChange = { email = it.take(80) },
                    label = { Text("电子邮箱（选填）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            PrimaryButton(
                onClick = { onSubmit(name.trim(), phone.trim(), email.trim()) },
                enabled = name.trim().isNotEmpty(),
            ) { Text("下一步") }
        },
        dismissButton = {
            LinkButton(onClick = onDismiss) { Text("取消") }
        },
    )
}
