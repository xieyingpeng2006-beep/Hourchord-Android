package com.hourchord.android

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.navigation.NavController
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun MeScreen(snapshot: Snapshot, model: WorkbenchModel, nav: NavController) {
    val calendarLink = snapshot.option(SYSTEM_CALENDAR_OPTION)
    val calendarConnected = calendarLink == SYSTEM_CALENDAR_ALL || SystemCalendarKey.decode(calendarLink) != null
    val calendarSubtitle = when {
        !calendarConnected -> "连接 Android 系统日历"
        snapshot.systemCalendarReadAll() -> "已连接 · 全部日程与待办"
        else -> "已连接 · 前后 6 个月日程与待办"
    }
    val motionCount = remember(snapshot.options) { snapshot.whaleMotionPrefs().enabledMotions().size }
    val modelSummary = remember(snapshot.options) { snapshot.activeModelSummaryLine() }
    val deviceSummary = remember(snapshot.syncDevices, snapshot.syncOutbox, snapshot.syncConflicts) {
        snapshot.deviceSummarySubtitle()
    }
    val memoryCount = remember(snapshot.entries) { snapshot[Kind.MEMORY].size }
    val journalCount = remember(snapshot.entries) { snapshot[Kind.JOURNAL].size }
    val audioJournalCount = remember(snapshot.entries) {
        snapshot[Kind.JOURNAL].count { it.tag.startsWith(AUDIO_JOURNAL_TAG_PREFIX) }
    }
    val weatherEnabled = snapshot.calendarWeatherEnabled()
    val weatherCity = remember(snapshot.options) { snapshot.weatherCity() }
    val locationPrecision = remember(snapshot.options) { snapshot.locationPrecisionMode() }
    val weatherSubtitle = if (!weatherEnabled) {
        "未开启 · 手动选城或按需定位"
    } else {
        "${weatherCity?.displayLabel() ?: "未设城市"} · 定位${locationPrecision.label}"
    }
    var showWeatherSettingsDialog by rememberSaveable { mutableStateOf(false) }
    val userName = snapshot.option("name").ifEmpty { "本机用户" }

    ListPage("我的", trailing = { Avatar(false, 34, onClick = { nav.navigate("settings") }, description = "个人资料与头像设置") }) {
        item(key = "me-profile") {
            GroupedPanel {
                MenuRow(
                    title = userName,
                    detail = "个人资料与头像设置",
                    leading = { Avatar(false, 44) },
                ) { nav.navigate("settings") }
            }
        }
        item(key = "me-appearance-title") { SectionTitle("外观与播放") }
        item(key = "me-appearance") { SystemAppearanceSettings(snapshot, model, nav) }
        item(key = "me-reminders-title") { SectionTitle("提醒与连接") }
        item(key = "me-reminders") {
            GroupedPanel {
                MenuRow(AppIcons.NotificationsActive, "提醒设置", "系统通知与准时提醒") { nav.navigate("reminder-settings") }
                HcInsetDivider(startIndent = 34.dp)
                MenuRow(AppIcons.CalendarSync, "系统日历", calendarSubtitle) { nav.navigate(SYSTEM_CALENDAR_ROUTE) }
                HcInsetDivider(startIndent = 34.dp)
                MenuRow(AppIcons.CloudSun, "日程天气与位置", weatherSubtitle) { showWeatherSettingsDialog = true }
                HcInsetDivider(startIndent = 34.dp)
                MenuRow(AppIcons.VerifiedUser, "应用权限", "分类一次授权 · 支持单项取消") { nav.navigate(APP_PERMISSIONS_ROUTE) }
                HcInsetDivider(startIndent = 34.dp)
                MenuRow(AppIcons.Devices, "设备与同步", deviceSummary) { nav.navigate("devices") }
            }
        }
        item(key = "me-assistant-title") { SectionTitle("私人助理") }
        item(key = "me-assistant") {
            GroupedPanel {
                MenuRow(AppIcons.Psychology, "记忆管理", "$memoryCount 条私人记忆") { nav.navigate("memory") }
                HcInsetDivider(startIndent = 34.dp)
                MenuRow(AppIcons.EditNote, "日记", "$journalCount 篇本机记录") { nav.navigate("list/JOURNAL") }
                HcInsetDivider(startIndent = 34.dp)
                MenuRow(AppIcons.Mic, "录音笔记", "$audioJournalCount 条录音 · 支持悬浮控制条") { nav.navigate(AUDIO_JOURNAL_ROUTE) }
                HcInsetDivider(startIndent = 34.dp)
                MenuRow(AppIcons.AutoAwesome, "助手能力", "支持范围、三层状态与示例") { nav.navigate(AGENT_CAPABILITIES_ROUTE) }
                HcInsetDivider(startIndent = 34.dp)
                MenuRow(AppIcons.Lock, "助手权限", "本机工具与操作确认") { nav.navigate(AGENT_PERMISSIONS_ROUTE) }
                MenuRow(AppIcons.Search, "联网搜索", "公开搜索与网页读取 · 可选加密密钥") { nav.navigate(WEB_SEARCH_SETTINGS_ROUTE) }
                HcInsetDivider(startIndent = 34.dp)
                MenuRow(AppIcons.Tune, "模型管理", modelSummary) { nav.navigate("model") }
                HcInsetDivider(startIndent = 34.dp)
                MenuRow(AppIcons.BarChart, "用量中心", "Token 账本、服务商额度与提醒") { nav.navigate("usage") }
                HcInsetDivider(startIndent = 34.dp)
                MenuRow(AppIcons.Face, "鲸鱼娘动作", "已选 $motionCount 组随机动作 · 自定义与排序") { nav.navigate("whale") }
            }
        }
        item(key = "me-chat-display-title") { SectionTitle("对话显示") }
        item(key = "me-chat-display") { ChatTimestampSettingCard(snapshot, model) }
        item(key = "me-voice-title") { SectionTitle("离线语音与朗读") }
        item(key = "me-voice") { OfflineVoiceSettingCard(snapshot, model) }
        item(key = "me-data-title") { SectionTitle("数据与关于") }
        item(key = "me-data") {
            GroupedPanel {
                MenuRow(AppIcons.Lock, "数据与隐私", "记忆授权、本机备份与恢复") { nav.navigate("privacy") }
            }
        }
        item(key = "me-credits") { AppCredits() }
    }
    if (showWeatherSettingsDialog) {
        CalendarWeatherSettingsDialog(
            snapshot = snapshot,
            model = model,
            onDismiss = { showWeatherSettingsDialog = false },
        )
    }
}

@Composable
fun MemoryScreen(snapshot: Snapshot, nav: NavController) {
    var query by rememberSaveable { mutableStateOf("") }
    var category by rememberSaveable { mutableStateOf("全部") }
    val memories = snapshot[Kind.MEMORY]
    var authorizedOnly by rememberSaveable { mutableStateOf(false) }
    val authorized = remember(memories) { memories.count(Entry::canShareMemory) }
    val sharing = snapshot.option("remote_memory") == "on"
    val visible = memories.filter { item ->
        (!authorizedOnly || item.canShareMemory()) &&
            (category == "全部" || MemoryType.entries.find { it.name == item.tag }?.label == category) &&
            (item.title.contains(query.trim(), ignoreCase = true) || item.body.contains(query.trim(), ignoreCase = true))
    }.sortedByDescending { it.updatedAt }
    val suggested = snapshot.pending().count { it.day == Kind.MEMORY.name }
    Page("私人记忆", "记下希望鲸鱼娘了解的偏好、目标和经历。", back = { nav.popBackStack() }, trailing = {
        ActionIcon(onClick = { nav.navigate("privacy") }) { Icon(AppIcons.Lock, "记忆授权") }
        ActionIcon(onClick = { nav.edit(Kind.MEMORY) }) { Icon(AppIcons.Add, "添加记忆") }
    }) {
        if (suggested > 0) Panel {
            MenuRow(AppIcons.AutoAwesome, "$suggested 条记忆建议", "确认后才会加入私人记忆") { nav.navigate("activity") }
        }
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("搜索记忆") },
            leadingIcon = { Icon(AppIcons.Search, null) })
        if (authorized > 0 || authorizedOnly) {
            LinkButton(onClick = { authorizedOnly = !authorizedOnly }) {
                Icon(AppIcons.VerifiedUser, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(if (authorizedOnly) "查看全部记忆" else "只看 API 已授权（$authorized）")
            }
        }
        ScrollChips(listOf("全部") + MemoryType.entries.map { it.label }, category) { category = it }
        if (visible.isEmpty()) Empty(AppIcons.Psychology, if (memories.isEmpty()) "还没有私人记忆" else "未找到记忆",
            if (memories.isEmpty()) "添加一条记忆，或在助手里说「记住：我习惯周日做周计划」。" else "试试其他关键词或类别。",
            if (memories.isEmpty()) "添加记忆" else null) { nav.edit(Kind.MEMORY) }
        visible.forEach { item ->
            Panel {
                MenuRow(AppIcons.Psychology, item.title,
                    listOfNotNull(
                        MemoryType.entries.find { it.name == item.tag }?.label,
                        snapshot.memorySourceLabel(item),
                        when {
                            !item.canShareMemory() -> "API 未授权"
                            !sharing -> "API 已授权（已暂停）"
                            else -> "API 已授权"
                        },
                    ).joinToString(" · ")) {
                    nav.edit(Kind.MEMORY, item)
                }
            }
        }
    }
}

private sealed interface PrivacyConfirmModal {
    data class LocalBrief(val enable: Boolean) : PrivacyConfirmModal
    data class RemoteMemory(val enable: Boolean, val expected: Snapshot) : PrivacyConfirmModal
    data object RevokeMemories : PrivacyConfirmModal
    data object Export : PrivacyConfirmModal
    data object Restore : PrivacyConfirmModal
}

@Composable
fun PrivacyScreen(snapshot: Snapshot, model: WorkbenchModel, nav: NavController) {
    var pendingModal by remember { mutableStateOf<PrivacyConfirmModal?>(null) }
    val localBriefEnabled = snapshot.option("local_memory") != "off"
    val remoteMemoryEnabled = snapshot.option("remote_memory") == "on"
    val authorizedMemories = remember(snapshot) { snapshot.authorizedMemories().size }
    val activeModelLabel = remember(snapshot.options) {
        snapshot.activeModelProfile()?.name?.ifBlank { null } ?: "未启用远程模型（本机模式）"
    }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        model.finishBackupExport(uri)
    }
    val appLock = LocalAppLock.current
    Page("数据与隐私", back = { nav.popBackStack() }) {
        Panel {
            SettingsSwitch("应用锁", "启动或从后台返回时验证系统锁屏凭据。开启后限制截屏，通知和后台播放不受影响。", appLock.enabled) {
                appLock.challenge()
            }
        }
        Panel {
            SettingsSwitch("用于本机简报", "允许本机助手把已保存的目标加入简报。", localBriefEnabled) { next ->
                pendingModal = PrivacyConfirmModal.LocalBrief(next)
            }
            HcInsetDivider()
            SettingsSwitch("共享已授权的记忆", "API 对话时，只附带你逐条允许共享的记忆（当前 $authorizedMemories 条已授权）。", remoteMemoryEnabled) { next ->
                pendingModal = PrivacyConfirmModal.RemoteMemory(next, snapshot)
            }
            if (snapshot[Kind.MEMORY].any { it.flag }) {
                HcInsetDivider()
                MenuRow(AppIcons.Lock, "撤销全部记忆授权", "关闭 API 共享并清除单条授权，保留本机记忆") {
                    pendingModal = PrivacyConfirmModal.RevokeMemories
                }
            }
        }
        GroupedPanel {
            MenuRow(AppIcons.FileDownload, "导出本机记录", "日程、任务、聊天、记忆等 · JSON") {
                pendingModal = PrivacyConfirmModal.Export
            }
            HcInsetDivider(startIndent = 34.dp)
            MenuRow(AppIcons.FileUpload, "从 JSON 恢复", "选择备份，预览新增与冲突记录") {
                pendingModal = PrivacyConfirmModal.Restore
            }
        }
    }
    when (val modal = pendingModal) {
        is PrivacyConfirmModal.LocalBrief -> PermissionModalDialog(
            spec = AppPermissionModals.localBriefMemory(modal.enable),
            onConfirm = {
                pendingModal = null
                model.setting("local_memory", if (modal.enable) "on" else "off")
                model.notify(if (modal.enable) "已允许目标用于本机简报" else "已关闭目标用于本机简报")
            },
            onDismiss = { pendingModal = null },
        )
        is PrivacyConfirmModal.RemoteMemory -> PermissionModalDialog(
            spec = AppPermissionModals.remoteMemoryShare(modal.enable, authorizedMemories, activeModelLabel),
            onConfirm = {
                pendingModal = null
                model.setMemorySharing(modal.enable, modal.expected)
            },
            onDismiss = { pendingModal = null },
        )
        PrivacyConfirmModal.RevokeMemories -> PermissionModalDialog(
            spec = PermissionModalSpec(
                icon = AppIcons.Lock,
                title = "撤销全部记忆授权？",
                badge = "API 记忆共享",
                description = "总开关和每条记忆的 API 授权都会关闭。以后重新开启总开关时，仍需逐条授权。",
                privacyNote = "不删除记忆，不改变设备同步或手动备份设置。已经发出的内容无法追回。",
                confirmLabel = "全部撤销",
                dismissLabel = "取消",
            ),
            onConfirm = {
                pendingModal = null
                model.revokeMemorySharing()
            },
            onDismiss = { pendingModal = null },
        )
        PrivacyConfirmModal.Export -> BackupExportDialog(snapshot, dismiss = { pendingModal = null }) { backup ->
            pendingModal = null
            model.selectBackupDestination(backup)
            runCatching { export.launch("Hourchord-${LocalDate.now()}.json") }.onFailure {
                model.finishBackupExport(null)
                model.notify("无法打开系统文件选择器。")
            }
        }
        PrivacyConfirmModal.Restore -> PermissionModalDialog(
            spec = AppPermissionModals.backupRestoreEntry(),
            onConfirm = {
                pendingModal = null
                model.resetBackupRestore()
                nav.navigate("backup-restore")
            },
            onDismiss = { pendingModal = null },
        )
        null -> Unit
    }
}

@Composable
internal fun SettingsSwitch(title: String, detail: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, fontSize = 16.sp, fontWeight = FontWeight.Medium, color = hcColors.label)
            Muted(detail, small = true)
        }
        HcSwitch(checked = checked, onCheckedChange = change)
    }
}

@Composable
private fun SystemAppearanceSettings(snapshot: Snapshot, model: WorkbenchModel, nav: NavController) {
    val themes = remember { linkedMapOf("system" to "跟随系统", "light" to "浅色", "dark" to "深色") }
    val themeLabels = remember { themes.values.toList() }
    val rhythmLabels = remember { MusicRhythmMode.entries.map { it.label } }
    Column(verticalArrangement = Arrangement.spacedBy(PageSpacing)) {
        ScrollChips(themeLabels, themes[snapshot.option("theme")] ?: "跟随系统") { value ->
            model.setting("theme", themes.entries.first { it.value == value }.key)
        }
        Panel {
            MenuRow(AppIcons.Image, "背景与显示", "主界面、音乐页、全屏播放器") { nav.navigate(APPEARANCE_ROUTE) }
        }
        val rhythmMode = snapshot.musicRhythmMode()
        Panel {
            Text("音乐律动光效", fontWeight = FontWeight.SemiBold)
            ScrollChips(rhythmLabels, rhythmMode.label) { picked ->
                val target = MusicRhythmMode.entries.first { it.label == picked }
                model.saveMusicRhythmMode(target)
            }
            Muted(rhythmMode.detail, small = true)
        }
    }
}

@Composable
private fun ChatTimestampSettingCard(snapshot: Snapshot, model: WorkbenchModel) {
    val timestampMode = snapshot.chatTimestampMode()
    val everyTurnTime = timestampMode == ChatTimestampMode.EVERY_TURN
    var showTimestampBubble by rememberSaveable { mutableStateOf(false) }
    Panel {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("每轮对话都显示时间", fontWeight = FontWeight.SemiBold)
                    Box {
                        ActionIcon(onClick = { showTimestampBubble = true }) {
                            Icon(
                                AppIcons.Info,
                                "对话时间显示说明",
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        AnchorBubbleTooltip(
                            expanded = showTimestampBubble,
                            title = if (everyTurnTime) "当前为每轮都显示时间" else "改为每轮对话都显示时间？",
                            message = if (everyTurnTime) {
                                "每发出一轮消息都会在上方居中显示时间（支持今天、昨天与星期格式）。如果想让连续聊天更紧凑，可恢复默认的 5 分钟聚合。"
                            } else {
                                "默认间隔 5 分钟或跨自然日显示一次（如「今天 09:04」「昨天 21:51」），连续聊天更清爽。开启后每轮消息上方都会居中展示时间。"
                            },
                            onDismiss = { showTimestampBubble = false },
                            actionLabel = if (everyTurnTime) "恢复 5 分钟聚合" else "确认开启",
                            onAction = {
                                val next = if (everyTurnTime) ChatTimestampMode.SMART else ChatTimestampMode.EVERY_TURN
                                model.setting(CHAT_TIMESTAMP_MODE_OPTION, next.optionValue)
                                showTimestampBubble = false
                                model.notify(if (next == ChatTimestampMode.EVERY_TURN) "已开启每轮对话都显示时间" else "已恢复默认 5 分钟聚合显示")
                            },
                        )
                    }
                }
                Muted(timestampMode.detail, small = true)
            }
            HcSwitch(
                checked = everyTurnTime,
                onCheckedChange = { checked ->
                    if (checked) {
                        showTimestampBubble = true
                    } else {
                        showTimestampBubble = false
                        model.setting(CHAT_TIMESTAMP_MODE_OPTION, ChatTimestampMode.SMART.optionValue)
                        model.notify("已恢复默认 5 分钟聚合显示")
                    }
                },
            )
        }
    }
}

@Composable
private fun OfflineVoiceSettingCard(snapshot: Snapshot, model: WorkbenchModel) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val voiceCaps by produceState(peekCachedSystemVoiceCapabilities(), context) {
        if (value == null) {
            value = withContext(Dispatchers.IO) { detectSystemVoiceCapabilities(context) }
        }
    }
    val voiceLang = snapshot.voiceLanguageMode()
    val voiceLangLabels = remember { VoiceLanguageMode.entries.map { it.label } }
    val voiceAutoSend = snapshot.voiceAutoSendEnabled()
    Panel {
        Text("内置开源离线模型 · 不依赖供应商", fontWeight = FontWeight.SemiBold)
        Muted("在助手输入栏点击右侧声波图标切至「按住说话」，按下即刻离线收音、松手自动标点识别、上滑取消；回复朗读调用 Android 系统语音引擎。", small = true)
        Muted("语音输入：${voiceCaps?.sttLabel ?: "正在检测本机语音能力…"}", small = true)
        Muted("回复朗读：${voiceCaps?.ttsLabel ?: "正在检测系统朗读引擎…"}", small = true)
        HcInsetDivider()
        Text("识别语言模式", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = hcColors.label)
        ScrollChips(voiceLangLabels, voiceLang.label) { picked ->
            val selectedMode = VoiceLanguageMode.entries.first { it.label == picked }
            model.setting(VOICE_LANGUAGE_OPTION, selectedMode.optionValue)
        }
        Muted(voiceLang.detail, small = true)
        HcInsetDivider()
        SettingsSwitch(
            title = "按住说话松手后直接发送",
            detail = "开启后松手识别完成将自动发出（发后仍可随时编辑/撤回修改）；关闭则先填入输入框由你核对后再发送。",
            checked = voiceAutoSend,
        ) { enabled ->
            model.setting(VOICE_AUTO_SEND_OPTION, if (enabled) "on" else "off")
        }
        LinkButton(onClick = {
            if (!openSystemTtsSettings(context)) model.notify("当前设备未能打开系统文字转语音设置。")
        }) { Text("管理设备系统语音引擎") }
    }
}

@Composable
private fun AppCredits() {
    var showCredits by rememberSaveable { mutableStateOf(false) }
    Panel {
        Text("时弦 Hourchord", fontWeight = FontWeight.Bold)
        Muted("Android · ${BuildConfig.VERSION_NAME}", small = true)
        MenuRow(
            AppIcons.Info,
            "素材署名",
            if (showCredits) "点按收起" else "角色、动效、开源图标与离线语音",
        ) { showCredits = !showCredits }
        if (showCredits) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Muted("原型「溟月」由上善无形创作，女仆鲸鱼娘由 ZipZipPipe 设计。动效来自 MerZlin 的移植版，由时弦桌面项目转码为透明 WebP。", small = true)
            Muted("形象与衍生素材 · CC BY-NC-SA 4.0", small = true)
            Muted("界面及通知图标 · Lucide（ISC，部分 Feather 图标为 MIT）\n图标形变 · Morphicons（MIT）", small = true)
            Muted("内置离线语音引擎 · sherpa-onnx（Apache-2.0）、SenseVoiceSmall（阿里巴巴集团 FunAudioLLM / FunASR，FunASR 模型许可 v1.1）、Silero VAD（MIT）", small = true)
            Muted("本机推理运行时（arm64-v8a）· llama.cpp b12675（MIT）、KleidiAI v1.32.0（Apache-2.0 / BSD-3-Clause）", small = true)
            SelectionText("https://lucide.dev/license\nhttps://www.morphicons.com/")
            SelectionText("https://github.com/k2-fsa/sherpa-onnx\nhttps://huggingface.co/FunAudioLLM/SenseVoiceSmall\nhttps://github.com/QwenAudio/SenseVoice/blob/main/MODEL_LICENSE.md\nhttps://github.com/snakers4/silero-vad")
            SelectionText("https://github.com/ggml-org/llama.cpp\nhttps://gitlab.arm.com/kleidi/kleidiai")
            SelectionText("https://creativecommons.org/licenses/by-nc-sa/4.0/\nhttps://github.com/MerZlin/dsh-pet-indesktop\nhttps://github.com/PC2005-cloud/dsh-pet")
        }
    }
}

@Composable
fun SettingsScreen(snapshot: Snapshot, model: WorkbenchModel, nav: NavController) {
    val savedName = snapshot.option("name")
    val customAvatar = snapshot.option(USER_AVATAR_OPTION)
    val hasCustomAvatar = isValidUserAvatarName(customAvatar)
    var name by rememberSaveable(savedName) { mutableStateOf(savedName) }
    var pendingCropUriString by rememberSaveable { mutableStateOf("") }
    var savingAvatar by remember { mutableStateOf(false) }
    val pickAvatar = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) pendingCropUriString = uri.toString()
    }
    Page("个人资料", back = { nav.popBackStack() }) {
        Panel {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Avatar(false, 68, onClick = { pickAvatar.launch(arrayOf("image/*")) }, description = "点击更换个人头像")
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(if (hasCustomAvatar) "已使用自定义头像" else "默认鲸鱼头像", fontWeight = FontWeight.SemiBold)
                    Muted("支持选图后自定义框定范围，实时同步至「今日」「我的」与助手对话。", small = true)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                if (hasCustomAvatar) {
                    LinkButton(onClick = { model.resetUserAvatar() }) { Text("恢复默认") }
                }
                OutlineButton(onClick = { pickAvatar.launch(arrayOf("image/*")) }) { Text("更换头像") }
            }
        }
        OutlinedTextField(name, { name = it.take(30) }, Modifier.fillMaxWidth(), label = { Text("昵称") }, singleLine = true)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            PrimaryButton(
                onClick = {
                    model.setting("name", name.trim())
                    model.notify("昵称已保存")
                },
                enabled = name.trim() != savedName,
            ) { Text("保存昵称") }
        }
    }
    if (pendingCropUriString.isNotEmpty()) {
        AvatarCropDialog(
            uri = pendingCropUriString.toUri(),
            saving = savingAvatar,
            onConfirm = { spec ->
                savingAvatar = true
                model.updateUserAvatar(pendingCropUriString.toUri(), spec) { ok ->
                    savingAvatar = false
                    if (ok) pendingCropUriString = ""
                }
            },
            onDismiss = {
                if (!savingAvatar) pendingCropUriString = ""
            },
        )
    }
}

@Composable
private fun SelectionText(value: String) {
    androidx.compose.foundation.text.selection.SelectionContainer { Muted(value, small = true) }
}
