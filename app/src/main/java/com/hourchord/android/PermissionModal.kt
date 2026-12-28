package com.hourchord.android

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties

internal data class PermissionModalSpec(
    val icon: ImageVector,
    val title: String,
    val badge: String,
    val description: String,
    val privacyNote: String,
    val confirmLabel: String,
    val dismissLabel: String = "暂不授权",
)

internal object AppPermissionModals {
    fun calendarRead(forSettings: Boolean = false): PermissionModalSpec = PermissionModalSpec(
        icon = AppIcons.CalendarToday,
        title = if (forSettings) "开启系统日历权限" else "需要读取系统日历权限",
        badge = "只读授权 · 仅留本机",
        description = if (forSettings) {
            "当前尚未授予系统日历读取权限，无法汇总系统中的日程与待办。请前往系统应用权限页开启「日历」读取权限。"
        } else {
            "用于在本机只读汇总手机系统日历中的日程与待办（默认仅读取今天起前后各 6 个月，也可按需切换为全部读取），并在工作台联动查看。"
        },
        privacyNote = "仅读取可见日历与待办用于本机展示，不会修改系统日历，也不会自动上传云端；可随时在应用内断开或系统设置撤销。",
        confirmLabel = if (forSettings) "前往系统设置" else "同意并授权",
        dismissLabel = if (forSettings) "取消" else "暂不授权",
    )

    fun weatherLocation(forSettings: Boolean = false, precise: Boolean = false): PermissionModalSpec = PermissionModalSpec(
        icon = AppIcons.LocationOn,
        title = when {
            forSettings && precise -> "开启精确位置权限"
            forSettings -> "开启位置权限"
            precise -> "需要精确位置权限"
            else -> "需要大致位置权限"
        },
        badge = if (precise) "精确至区县街道 · 单次获取" else "城市级粗略定位 · 单次获取",
        description = when {
            forSettings && precise ->
                "当前未获得精确位置权限，仅可读取城市级大致位置。前往系统应用权限页开启「精确位置」后，可精准定位所在区县与街道。"
            forSettings ->
                "当前尚未授予位置权限，无法自动识别所在位置。你可前往系统设置开启位置权限，或直接在弹窗内手动选择城市。"
            precise ->
                "用于精准识别当前所在区县与街道（同时包含大致位置），提升日程天气预报与经授权的助手位置查询准确度。"
            else ->
                "仅在你点击自动定位时单次读取城市级大致位置，用于向所选天气服务拉取未来 15~16 天日程天气预报。"
        },
        privacyNote = "仅在前台按需单次获取位置，不在后台持续追踪；可随时在「我的 → 应用权限」单独取消或改为手动选城市。",
        confirmLabel = if (forSettings) "前往系统设置" else "同意定位",
        dismissLabel = if (forSettings) "取消" else "暂不定位",
    )

    fun microphone(forSettings: Boolean = false): PermissionModalSpec = PermissionModalSpec(
        icon = AppIcons.Mic,
        title = if (forSettings) "开启麦克风权限" else "需要麦克风录音权限",
        badge = "内置离线识别 · 仅留本机",
        description = if (forSettings) {
            "当前未获得麦克风权限，无法进行离线语音输入。请前往系统应用权限页开启「麦克风」权限，或直接输入文字。"
        } else {
            "用于在助手对话中按住说话，由内置开源 SenseVoice 离线模型在本机完成语音转文字（支持自动标点与上滑取消）。"
        },
        privacyNote = "录音完全在本机离线识别，不会上传到任何服务器；仅在你按住说话时采集麦克风，松手或切出前台自动停止。",
        confirmLabel = if (forSettings) "前往系统设置" else "同意并授权",
        dismissLabel = if (forSettings) "取消" else "暂不授权",
    )

    fun voiceServiceConsent(): PermissionModalSpec = PermissionModalSpec(
        icon = AppIcons.Mic,
        title = "使用系统语音转写服务",
        badge = "系统语音服务说明",
        description = "当前设备没有可用的本机离线语音转写服务，继续使用语音输入将调用系统语音识别服务，录音可能由系统语音服务商处理。",
        privacyNote = "识别后的文字只会先填入输入框草稿，不会自动发送，你可随时取消录音或改用键盘输入。",
        confirmLabel = "允许并开始",
        dismissLabel = "取消",
    )

    fun notifications(forSettings: Boolean = false): PermissionModalSpec = PermissionModalSpec(
        icon = AppIcons.NotificationsActive,
        title = if (forSettings) "开启系统通知权限" else "需要系统通知权限",
        badge = "本机提醒推送",
        description = if (forSettings) {
            "系统通知权限当前处于关闭状态，开启后日程提前提醒、待办提醒和定时任务结果才能在通知栏及时送达。"
        } else {
            "用于在你设定的时间推送本机日程提醒、待办与任务到期通知，以及定时简报完成提示。"
        },
        privacyNote = "通知内容默认仅使用不含隐私正文的概括提示，全部提醒均由本机调度，可随时关闭。",
        confirmLabel = if (forSettings) "打开通知设置" else "同意并授权",
        dismissLabel = if (forSettings) "取消" else "暂不开启",
    )

    fun exactAlarm(): PermissionModalSpec = PermissionModalSpec(
        icon = AppIcons.Schedule,
        title = "需要准时提醒（闹钟与提醒）权限",
        badge = "系统精确调度授权",
        description = "用于按你设定的具体分钟准时触发本机日程与定时任务提醒。未开启时系统将使用近似时间延迟送达。",
        privacyNote = "接下来将跳转至系统「闹钟和提醒」授权页，仅用于你主动开启的本机提醒，可随时关闭。",
        confirmLabel = "前往系统授权",
        dismissLabel = "暂不设置",
    )

    fun camera(forSettings: Boolean = false): PermissionModalSpec = PermissionModalSpec(
        icon = AppIcons.Face,
        title = if (forSettings) "开启相机权限" else "需要相机权限以扫描二维码",
        badge = "离线本地识别 · 不上传画面",
        description = if (forSettings) {
            "当前未获得相机权限，无法直接扫码导入桌面端音乐账号。你可前往系统设置开启相机权限，或直接在弹窗内改用「从相册选图」或「粘贴转移码」。"
        } else {
            "仅用于扫描桌面端时弦生成的一次性加密二维码（hc-music://v1/），配合 6 位确认码在手机本地完成离线解密导入。"
        },
        privacyNote = "相机画面仅在手机内存中实时识别二维码，不拍照留存，也不会上传任何图像或凭据到第三方服务器。",
        confirmLabel = if (forSettings) "前往系统设置" else "同意并扫码",
        dismissLabel = "改用相册或粘贴",
    )

    fun galleryStorageWrite(): PermissionModalSpec = PermissionModalSpec(
        icon = AppIcons.FileDownload,
        title = "需要存储权限以保存二维码",
        badge = "相册写入 · 仅存所选图片",
        description = "Android 9 保存登录二维码图片到系统相册需要存储写入权限，以便你在对应官方 App 扫一扫中选取。",
        privacyNote = "仅写入你主动保存的登录二维码图片，不扫描或上传相册中的其他照片。",
        confirmLabel = "同意并授权",
        dismissLabel = "暂不保存",
    )

    fun localBriefMemory(enable: Boolean): PermissionModalSpec = PermissionModalSpec(
        icon = AppIcons.Psychology,
        title = if (enable) "允许将目标用于本机简报？" else "关闭目标用于本机简报？",
        badge = "数据与隐私 · 仅留本机",
        description = if (enable) {
            "开启后，本机助手在生成早晚简报时可引用你已保存的「目标与计划」类记录，帮助你回顾推进进度。"
        } else {
            "关闭后，后续生成的早晚简报将不再包含私人目标内容；已保存的历史简报快照保持不变。"
        },
        privacyNote = "本机简报完全在设备本地生成，不会因本开关将私人记忆发送到外部服务器。",
        confirmLabel = if (enable) "确认开启" else "确认关闭",
        dismissLabel = "取消",
    )

    fun remoteMemoryShare(enable: Boolean, authorizedCount: Int, modelLabel: String): PermissionModalSpec = PermissionModalSpec(
        icon = AppIcons.CloudUpload,
        title = if (enable) "开启 API 记忆共享总开关？" else "关闭 API 记忆共享总开关？",
        badge = if (enable) "非本地权限 · 外部 API" else "撤回外部共享",
        description = if (enable) {
            "当前渠道：$modelLabel。共 $authorizedCount 条记忆可供 API 使用。对话会附带最多 8 条摘要，模型也可检索其他已授权记忆。"
        } else {
            "关闭后，后续所有远程模型 API 对话都将停止附带任何私人记忆；单条记忆的标记保留以便你日后管理。"
        },
        privacyNote = if (enable) {
            "记忆内容将离开本机并按所选模型服务商的隐私政策处理；切换供应商或切换本机与 API 时会清除单条授权。"
        } else {
            "不会删除本机记忆，已发出的内容无法追回。"
        },
        confirmLabel = if (enable) "同意并开启" else "确认关闭",
        dismissLabel = "取消",
    )

    fun backupRestoreEntry(): PermissionModalSpec = PermissionModalSpec(
        icon = AppIcons.FileUpload,
        title = "从外部 JSON 备份恢复？",
        badge = "数据导入 · 预览后提交",
        description = "接下来将进入备份恢复页，由系统文件选择器读取一份 Hourchord JSON 备份，并先展示新增、重复与冲突条目预览。",
        privacyNote = "恢复采用添加式合并，需你二次确认才会写入数据库；恢复的提醒、定时任务与 API 记忆共享均默认关闭。",
        confirmLabel = "继续前往",
        dismissLabel = "取消",
    )

    fun singleMemoryApiShare(title: String): PermissionModalSpec = PermissionModalSpec(
        icon = AppIcons.CloudUpload,
        title = "允许该条记忆共享给 API 模型？",
        badge = "非本地权限 · 单条授权",
        description = "开启并保存后，当「数据与隐私 → 共享已授权的记忆」总开关同为开启时，记忆「${title.ifBlank { "未命名记忆" }}」将随远程 API 对话发往外部模型。",
        privacyNote = "请勿将密码、证件号或高敏感隐私授权给外部模型；可随时关闭本开关或总开关撤销。",
        confirmLabel = "同意共享",
        dismissLabel = "暂不共享",
    )

    fun chatImageUpload(modelName: String, imageCount: Int = 1): PermissionModalSpec = PermissionModalSpec(
        icon = AppIcons.CloudUpload,
        title = if (imageCount > 1) "将 $imageCount 张图片上传给远程模型？" else "将图片附件上传给远程模型？",
        badge = "非本地权限 · 外部 API",
        description = if (imageCount > 1) {
            "开启后，发送本次消息时会将所选 $imageCount 张图片（单次最多上传 $CHAT_MAX_REMOTE_IMAGES 张）压缩为 JPEG 并上传至远程模型「$modelName」进行理解。"
        } else {
            "开启后，发送本次消息时会将所选图片压缩为 JPEG（≤ 800 KB）并上传至远程模型「$modelName」进行理解。"
        },
        privacyNote = "图片将离开本机并由所选模型服务商处理；仅作用于当前草稿，发出或移除附件后会自动复位为仅留本机。",
        confirmLabel = "同意上传",
        dismissLabel = "仅留本机",
    )

    fun syncSensitiveScope(scopeLabel: String, detail: String, isReservedMusic: Boolean = false): PermissionModalSpec = PermissionModalSpec(
        icon = AppIcons.Sync,
        title = "授权跨设备同步「$scopeLabel」？",
        badge = if (isReservedMusic) "预留非本地权限 · 端到端加密" else "非本地权限 · 跨设备同步",
        description = detail,
        privacyNote = if (isReservedMusic) {
            "开启仅保存本机预留开关，当前阶段不会把音乐 Cookie 写入普通同步表或自动外发，可随时关闭。"
        } else {
            "配对成功后该范围的数据将经由你指定的同步地址在已授权设备间传输，可随时在「设备与同步」撤销配对。"
        },
        confirmLabel = "确认授权",
        dismissLabel = "暂不开启",
    )

    fun syncPairConfirm(address: String, scopeSummary: String): PermissionModalSpec = PermissionModalSpec(
        icon = AppIcons.Devices,
        title = "确认配对并同步至外部节点？",
        badge = "非本地连接 · 双向同步",
        description = "即将向「${address.trim()}」提交配对码，并授权双向同步以下数据范围：$scopeSummary。",
        privacyNote = "请确认该地址为你本人信任的桌面端或同步服务。凭据以 Keystore 加密存储，随时可主动撤销配对。",
        confirmLabel = "验证并配对",
        dismissLabel = "取消",
    )

    fun agentSensitiveCapability(scope: AgentScope): PermissionModalSpec = PermissionModalSpec(
        icon = AppIcons.Lock,
        title = "开启「${scope.title}」？",
        badge = "敏感权限 · 本机工具",
        description = scope.detail,
        privacyNote = when (scope) {
            AgentScope.WEB_SEARCH -> "公共路径：搜索词与网页读取请求发往公开搜索服务或目标网站；仅访问公开 HTTPS 地址，拒绝内网与元数据地址，遇验证码或反爬拦截如实告知。服务端路径：开启「智能搜索」时查询词发往所选供应商服务器按其计费搜索，不支持时如实回退公共默认。可选密钥经 Keystore 加密仅存本机。"
            AgentScope.SOCIAL_READ -> "会话消息仅来自本机通知监听的内存缓存，验证码默认脱敏、不入备份；只有在单独开启远程共享后，摘要才会发往所选模型。"
            else -> "该工具仅在本机响应你的明确指令，不会自动向外部上传数据；若后续不再需要，可随时在此关闭。"
        },
        confirmLabel = "确认开启",
        dismissLabel = "暂不开启",
    )

    fun agentRemoteDeviceShare(
        scopeTitle: String,
        detail: String,
        modelLabel: String,
        enable: Boolean,
    ): PermissionModalSpec = PermissionModalSpec(
        icon = AppIcons.CloudUpload,
        title = if (enable) "允许向远程模型共享「$scopeTitle」？" else "停止共享「$scopeTitle」给远程模型？",
        badge = if (enable) "非本地权限 · 外部 API" else "撤回外部共享",
        description = if (enable) {
            "开启后，向远程模型（当前：$modelLabel）提问时可附带「$scopeTitle」的查询摘要：$detail"
        } else {
            "关闭后，远程模型对话将不再附带「$scopeTitle」数据摘要，但本机助手工具仍可正常使用。"
        },
        privacyNote = if (enable) {
            "查询摘要将发往所选外部模型服务商；切换、修改或删除不同模型配置时会自动关闭本开关，可随时撤销。"
        } else {
            "撤销立即生效，历史对话已发出的内容不受影响。"
        },
        confirmLabel = if (enable) "同意共享" else "确认关闭",
        dismissLabel = "取消",
    )

    fun permissionGroupBatch(
        groupTitle: String,
        permissionLabels: List<String>,
        summary: String,
        privacyNote: String,
    ): PermissionModalSpec = PermissionModalSpec(
        icon = AppIcons.VerifiedUser,
        title = "一次授权「$groupTitle」权限？",
        badge = "分类批量授权 · 可单项取消",
        description = "$summary\n\n本次包含：${permissionLabels.joinToString("、")}。",
        privacyNote = privacyNote,
        confirmLabel = "一次授权",
        dismissLabel = "取消",
    )

    fun revokePermissionGuide(
        permissionTitle: String,
        hasLocalToggle: Boolean,
    ): PermissionModalSpec = PermissionModalSpec(
        icon = AppIcons.Lock,
        title = "管理或撤销「$permissionTitle」",
        badge = "单项权限撤销说明",
        description = if (hasLocalToggle) {
            "关闭卡片上的开关即可在应用内立即停用「$permissionTitle」；如需彻底收回 Android 系统级授权，可前往系统应用权限页关闭。"
        } else {
            "该权限由 Android 系统管理，点击下方按钮可前往系统权限页单独关闭「$permissionTitle」。"
        },
        privacyNote = "停用或撤销后，对应功能会安全降级为提示或手动模式，不影响本机日程、待办、音乐等基础数据。",
        confirmLabel = "前往系统设置",
        dismissLabel = "知道了",
    )

    fun appPermissionLocallyDisabled(
        permissionTitle: String,
        usageScene: String,
    ): PermissionModalSpec = PermissionModalSpec(
        icon = AppIcons.Lock,
        title = "「$permissionTitle」已在应用内停用",
        badge = "单项权限已关闭",
        description = "你此前在「我的 → 应用权限」单独停用了该能力。\n\n用途：$usageScene",
        privacyNote = "重新开启仅恢复应用内使用开关；随时可在「我的 → 应用权限」或系统设置中再次取消。",
        confirmLabel = "重新开启",
        dismissLabel = "保持停用",
    )

    fun externalMusicConnect(platform: MusicPlatform): PermissionModalSpec = PermissionModalSpec(
        icon = AppIcons.Link,
        title = "连接外部服务：${platform.label}",
        badge = "第三方官方登录 · 联网权限",
        description = "即将打开${platform.label}官方无痕网页窗口完成账号登录，登录后将联网验证会话、读取会员状态并同步你的个人歌单与在线曲库。",
        privacyNote = "仅允许访问${platform.label}官方白名单域名；登录凭据立即以 Android Keystore AES-256-GCM 加密保存在本机并清空 WebView 缓存，可随时退出清除。",
        confirmLabel = "前往登录",
        dismissLabel = "取消",
    )

    fun calendarWrite(forSettings: Boolean = false): PermissionModalSpec = PermissionModalSpec(
        icon = AppIcons.CalendarSync,
        title = if (forSettings) "开启写入系统日历权限" else "需要写入系统日历权限",
        badge = "仅在确认后写入或删除",
        description = if (forSettings) {
            "当前未授予系统日历写入权限，无法将待办写入手机日历或移除系统日程，请前往系统权限页开启。"
        } else {
            "用于在你点击确认后，将本机待办/日程写入手机系统日历，或从可写日历删除指定条目。"
        },
        privacyNote = "不会擅自修改系统日历；每次写入或删除都会先弹出二次确认。",
        confirmLabel = if (forSettings) "前往系统设置" else "同意并授权",
        dismissLabel = if (forSettings) "取消" else "暂不授权",
    )

    fun calendarWriteConfirm(title: String, calendarName: String, whenText: String): PermissionModalSpec = PermissionModalSpec(
        icon = AppIcons.CalendarSync,
        title = "写入系统日历？",
        badge = "系统日历写操作确认",
        description = "即将把「${title.ifBlank { "未命名事项" }}」（$whenText）写入系统日历「$calendarName」。",
        privacyNote = "写入后将在手机系统日历可见，不会自动同步未授权的私人笔记或密码。",
        confirmLabel = "确认写入",
        dismissLabel = "取消",
    )

    fun calendarDeleteConfirm(title: String): PermissionModalSpec = PermissionModalSpec(
        icon = AppIcons.WarningAmber,
        title = "从系统日历删除？",
        badge = "不可逆操作确认",
        description = "即将从手机系统日历删除「${title.ifBlank { "未命名日程" }}」。本机待办或日程记录不会被删除。",
        privacyNote = "删除由系统日历提供方直接执行，部分同步账户也会同步移除对应事件。",
        confirmLabel = "确认删除",
        dismissLabel = "取消",
    )

    fun setAlarmConfirm(timeText: String, label: String): PermissionModalSpec = PermissionModalSpec(
        icon = AppIcons.Schedule,
        title = "设置系统闹钟？",
        badge = "调起系统时钟",
        description = "即将在系统时钟中新建 $timeText 闹钟" + if (label.isNotBlank()) "（备注：$label）" else "",
        privacyNote = "仅发送闹钟参数至系统时钟界面，由你检查确认后生效。",
        confirmLabel = "调起时钟",
        dismissLabel = "取消",
    )

    fun setTimerConfirm(durationText: String): PermissionModalSpec = PermissionModalSpec(
        icon = AppIcons.Schedule,
        title = "设置系统计时器？",
        badge = "调起系统时钟",
        description = "即将在系统时钟中启动 $durationText 倒计时。",
        privacyNote = "仅向系统时钟发起一次计时请求，可随时在系统时钟关闭。",
        confirmLabel = "调起计时",
        dismissLabel = "取消",
    )

    fun contactsRead(forSettings: Boolean = false): PermissionModalSpec = PermissionModalSpec(
        icon = AppIcons.PersonOutline,
        title = if (forSettings) "开启读取联系人权限" else "需要读取联系人权限",
        badge = "本机只读 · 默认不外发",
        description = if (forSettings) {
            "当前未获得联系人读取权限，请前往系统应用权限页开启后再查询通讯录。"
        } else {
            "用于在「设备数据 → 联系人」或本机助手中按姓名、号码和邮箱搜索本机通讯录。"
        },
        privacyNote = "默认仅在本机离线读取；只有你在「助手权限」另行开启后才会附带给远程模型。",
        confirmLabel = if (forSettings) "前往系统设置" else "同意并授权",
        dismissLabel = if (forSettings) "取消" else "暂不授权",
    )

    fun contactsWrite(forSettings: Boolean = false): PermissionModalSpec = PermissionModalSpec(
        icon = AppIcons.PersonOutline,
        title = if (forSettings) "开启写入联系人权限" else "需要写入联系人权限",
        badge = "确认后新建或更新",
        description = if (forSettings) {
            "当前未授予联系人写入权限，无法保存新联系人。请前往系统权限页开启。"
        } else {
            "用于在你确认后向手机通讯录新建联系人或补充电话号码。"
        },
        privacyNote = "每次写入联系人都会先弹窗确认姓名与号码，不会私自增改通讯录。",
        confirmLabel = if (forSettings) "前往系统设置" else "同意并授权",
        dismissLabel = if (forSettings) "取消" else "暂不授权",
    )

    fun contactWriteConfirm(name: String, phone: String): PermissionModalSpec = PermissionModalSpec(
        icon = AppIcons.PersonOutline,
        title = "保存到系统通讯录？",
        badge = "通讯录写操作确认",
        description = "即将新建联系人「$name」" + if (phone.isNotBlank()) "（电话：$phone）" else "",
        privacyNote = "该联系人将保存在本机系统通讯录中。",
        confirmLabel = "确认保存",
        dismissLabel = "取消",
    )

    fun smsRead(forSettings: Boolean = false): PermissionModalSpec = PermissionModalSpec(
        icon = AppIcons.ChatBubbleOutline,
        title = if (forSettings) "开启只读短信权限" else "需要读取短信权限",
        badge = "只读 · 不发送短信",
        description = if (forSettings) {
            "当前未获得短信读取权限，请前往系统应用权限页开启后查看收件箱或已发送短信。"
        } else {
            "用于在本机查看、检索短信列表或经助手查最近短信（应用绝不声明、也不具备发送短信权限）。"
        },
        privacyNote = "列表摘要默认对 4~8 位验证码打码遮蔽，且默认仅留本机，不自动发送给远程模型。",
        confirmLabel = if (forSettings) "前往系统设置" else "同意并授权",
        dismissLabel = if (forSettings) "取消" else "暂不授权",
    )

    fun callLogRead(forSettings: Boolean = false): PermissionModalSpec = PermissionModalSpec(
        icon = AppIcons.PhoneAndroid,
        title = if (forSettings) "开启通话记录权限" else "需要读取通话记录权限",
        badge = "本机只读 · 默认不外发",
        description = if (forSettings) {
            "当前未获得通话记录权限，请前往系统应用权限页开启后查看近期来去电与未接来电。"
        } else {
            "用于在本机查看近期来电、去电、未接记录与通话时长。"
        },
        privacyNote = "仅读取通话号码、缓存名称、时间与时长，默认仅留本机。",
        confirmLabel = if (forSettings) "前往系统设置" else "同意并授权",
        dismissLabel = if (forSettings) "取消" else "暂不授权",
    )

    fun phoneState(forSettings: Boolean = false): PermissionModalSpec = PermissionModalSpec(
        icon = AppIcons.PhoneAndroid,
        title = if (forSettings) "开启电话状态权限" else "需要设备与 SIM 状态权限",
        badge = "不读 IMEI / IMSI / 本机号",
        description = if (forSettings) {
            "当前未授予电话状态权限，请前往系统应用权限页开启。"
        } else {
            "用于读取 SIM 卡状态、运营商名称、蜂窝网络类型与移动数据开关状态。"
        },
        privacyNote = "严格承诺不读取 IMEI、设备序列号、IMSI 或本机手机号码，可随时停用。",
        confirmLabel = if (forSettings) "前往系统设置" else "同意并授权",
        dismissLabel = if (forSettings) "取消" else "暂不授权",
    )

    fun dndAccess(): PermissionModalSpec = PermissionModalSpec(
        icon = AppIcons.NotificationsNone,
        title = "需要系统勿扰访问权限",
        badge = "系统特别权限 · 确认切换",
        description = "开启后，经你每次确认可在应用内或助手对话中快速开启或关闭手机勿扰模式。",
        privacyNote = "接下来将打开系统「勿扰权限」设置页，授权后仅响应你的明确指令。",
        confirmLabel = "前往设置",
        dismissLabel = "暂不开启",
    )

    fun dndToggleConfirm(on: Boolean): PermissionModalSpec = PermissionModalSpec(
        icon = AppIcons.NotificationsNone,
        title = if (on) "开启系统勿扰模式？" else "关闭系统勿扰模式？",
        badge = "系统专注状态变更",
        description = if (on) {
            "确认后将系统勿扰切换为「仅限重要打扰」，减少无关通知声音与弹窗。"
        } else {
            "确认后将恢复接收系统全部正常通知。"
        },
        privacyNote = "你随时可以在系统控制中心或应用权限页再次切换。",
        confirmLabel = if (on) "开启勿扰" else "关闭勿扰",
        dismissLabel = "取消",
    )

    fun batteryOptimization(): PermissionModalSpec = PermissionModalSpec(
        icon = AppIcons.VerifiedUser,
        title = "允许忽略电池优化？",
        badge = "提升后台提醒与播放稳定性",
        description = "加入系统电池优化白名单后，本机定时提醒、简报归档与后台音乐播放更不易被系统休眠中断。",
        privacyNote = "仅用于提高本机已启用提醒和前台播放任务的可靠性，不收集任何数据。",
        confirmLabel = "前往设置",
        dismissLabel = "暂不设置",
    )

    fun notificationListener(): PermissionModalSpec = PermissionModalSpec(
        icon = AppIcons.NotificationsActive,
        title = "开启通知监听与媒体会话权限",
        badge = "仅内存保留 ≤200 条 · 永不落盘",
        description = "允许读取活跃状态栏通知（供检索或一键清除）并查看、控制当前正在播放的系统媒体会话。",
        privacyNote = "通知仅在内存中保留最近最多 200 条，关闭开关或退出进程立即清空，绝不写入数据库或上传。",
        confirmLabel = "前往授权",
        dismissLabel = "暂不授权",
    )

    fun notificationClearConfirm(count: Int): PermissionModalSpec = PermissionModalSpec(
        icon = AppIcons.WarningAmber,
        title = if (count <= 1) "清除该条系统通知？" else "清除全部 $count 条可清除通知？",
        badge = "系统通知栏操作",
        description = if (count <= 1) {
            "确认后将从手机系统通知栏移除此条通知。"
        } else {
            "确认后将向系统请求清除当前通知栏中的所有可清除通知。"
        },
        privacyNote = "系统常驻通知（如前台服务或系统不可清除通知）不受影响。",
        confirmLabel = "确认清除",
        dismissLabel = "取消",
    )

    fun usageStats(): PermissionModalSpec = PermissionModalSpec(
        icon = AppIcons.BarChart,
        title = "开启应用使用统计权限",
        badge = "屏幕时长统计 · 仅留本机",
        description = "开启后可在「设备数据 → 屏幕时长」或本机助手中查看今日及近 7 天的应用使用时长与时间线。",
        privacyNote = "接下来将跳转至系统「使用情况访问权限」，统计数据实时向系统读取，默认仅留本机。",
        confirmLabel = "前往设置",
        dismissLabel = "暂不开启",
    )

    fun allFilesAccess(isLegacyRuntime: Boolean = false): PermissionModalSpec = PermissionModalSpec(
        icon = AppIcons.FolderOpen,
        title = if (isLegacyRuntime) "需要共享存储读取权限" else "需要所有文件访问权限",
        badge = "只读浏览与检索 · 不增删修改",
        description = if (isLegacyRuntime) {
            "用于浏览手机共享存储目录、搜索文件名称并只读预览常见文本文件。"
        } else {
            "用于浏览手机共享存储目录、按关键词检索文件，并只读预览常见纯文本文件（txt/md/json/csv 等）。"
        },
        privacyNote = "仅做只读列举、文件名搜索和文本预览，不会修改、删除或上传你的文件。",
        confirmLabel = if (isLegacyRuntime) "同意并授权" else "前往授权",
        dismissLabel = "暂不授权",
    )

    fun overlayWindow(): PermissionModalSpec = PermissionModalSpec(
        icon = AppIcons.Mic,
        title = "允许悬浮窗显示录音控制条？",
        badge = "可随时关闭 · 仅录音期间显示",
        description = "授权后，当你在「录音笔记」页点击开始录音并切往其他应用时，可在屏幕上方显示可拖动的小型计时与停止悬浮条。",
        privacyNote = "悬浮条仅在主动录音期间出现，不拦截其他应用输入，停止录音即刻销毁。",
        confirmLabel = "前往授权",
        dismissLabel = "仅页内录音",
    )

    fun installPackages(): PermissionModalSpec = PermissionModalSpec(
        icon = AppIcons.FileDownload,
        title = "开启应用安装权限",
        badge = "手动选包 · 系统二次确认",
        description = "开启后可在「应用权限」手动选择本地 APK 文件并调起 Android 系统安装器。",
        privacyNote = "不会自动下载或静默安装任何软件，所有安装操作均交由系统安装界面由你确认。",
        confirmLabel = "前往设置",
        dismissLabel = "暂不开启",
    )

    fun installApkConfirm(fileName: String): PermissionModalSpec = PermissionModalSpec(
        icon = AppIcons.FileDownload,
        title = "调起系统安装器安装 APK？",
        badge = "外部安装包确认",
        description = "即将把所选安装包「${fileName.ifBlank { "未知.apk" }}」交给系统安装器处理。",
        privacyNote = "请仅安装来自可信来源的 APK；最终权限与安装由系统界面再次确认。",
        confirmLabel = "调起安装",
        dismissLabel = "取消",
    )
}

/**
 * 全局统一的居中圆角权限说明 Modal 窗口。
 * 所有涉及系统权限请求或拒权跳设置的场景均先通过此 Modal 清晰告知用途与隐私边界。
 */
@Composable
internal fun PermissionModalDialog(
    spec: PermissionModalSpec,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val hc = hcColors
    val dark = LocalDark.current
    val modalShape = ContinuousRoundedShape(22.dp)
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 28.dp)
                .widthIn(max = 356.dp)
                .shadow(
                    elevation = if (dark) 0.dp else 16.dp,
                    shape = modalShape,
                    ambientColor = Color.Black.copy(alpha = 0.10f),
                    spotColor = Color.Black.copy(alpha = 0.14f),
                )
                .clip(modalShape)
                .background(hc.surfaceElevated.copy(alpha = if (dark) 0.96f else 0.98f))
                .border(0.5.dp, if (dark) Color.White.copy(alpha = 0.14f) else hc.separator, modalShape),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(hc.accentSoft),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = spec.icon,
                        contentDescription = null,
                        tint = hc.accent,
                        modifier = Modifier.size(24.dp),
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(hc.fill)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = spec.badge,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = hc.secondaryLabel,
                    )
                }
                Text(
                    text = spec.title,
                    fontSize = 18.sp,
                    lineHeight = 24.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = hc.label,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = spec.description,
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    color = hc.secondaryLabel,
                    textAlign = TextAlign.Start,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(ContinuousRoundedShape(12.dp))
                        .background(hc.fillSecondary)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Icon(
                        imageVector = AppIcons.VerifiedUser,
                        contentDescription = null,
                        tint = hc.accent,
                        modifier = Modifier.padding(top = 2.dp).size(15.dp),
                    )
                    Text(
                        text = spec.privacyNote,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = hc.secondaryLabel,
                    )
                }
            }
            HcInsetDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min),
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .actionFeedback(label = spec.dismissLabel, action = onDismiss)
                        .padding(horizontal = 8.dp, vertical = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = spec.dismissLabel,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Normal,
                        color = hc.secondaryLabel,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Box(
                    modifier = Modifier
                        .width(0.5.dp)
                        .fillMaxHeight()
                        .background(hc.separator),
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .actionFeedback(label = spec.confirmLabel, action = onConfirm)
                        .padding(horizontal = 8.dp, vertical = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = spec.confirmLabel,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = hc.accent,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/**
 * 锚点指向型气泡提示框（带三角形小尖角），自动适配锚点下方/上方及屏幕左右边界。
 */
@Composable
internal fun AnchorBubbleTooltip(
    expanded: Boolean,
    title: String,
    message: String,
    onDismiss: () -> Unit,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    if (!expanded) return
    val colors = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val marginPx = with(density) { 16.dp.roundToPx() }
    val gapPx = with(density) { 6.dp.roundToPx() }
    var arrowCenterFraction by remember { mutableFloatStateOf(0.5f) }
    var placedAbove by remember { mutableStateOf(false) }

    val positionProvider = remember(marginPx, gapPx) {
        object : PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: IntRect,
                windowSize: IntSize,
                layoutDirection: LayoutDirection,
                popupContentSize: IntSize,
            ): IntOffset {
                val anchorCenterX = (anchorBounds.left + anchorBounds.right) / 2
                val maxX = (windowSize.width - popupContentSize.width - marginPx).coerceAtLeast(marginPx)
                val x = (anchorCenterX - popupContentSize.width / 2).coerceIn(marginPx, maxX)
                val spaceBelow = windowSize.height - anchorBounds.bottom - marginPx
                val showAbove = spaceBelow < popupContentSize.height + gapPx && anchorBounds.top > popupContentSize.height + gapPx
                val y = if (showAbove) {
                    (anchorBounds.top - popupContentSize.height - gapPx).coerceAtLeast(marginPx)
                } else {
                    (anchorBounds.bottom + gapPx).coerceAtMost((windowSize.height - popupContentSize.height - marginPx).coerceAtLeast(marginPx))
                }
                placedAbove = showAbove
                arrowCenterFraction = if (popupContentSize.width > 0) {
                    ((anchorCenterX - x).toFloat() / popupContentSize.width.toFloat()).coerceIn(0.12f, 0.88f)
                } else 0.5f
                return IntOffset(x, y)
            }
        }
    }

    Popup(
        popupPositionProvider = positionProvider,
        onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = true, dismissOnBackPress = true, dismissOnClickOutside = true),
    ) {
        val bubbleBg = colors.surface
        val bubbleBorder = colors.primary.copy(alpha = 0.35f)
        Column(modifier = Modifier.widthIn(min = 220.dp, max = 310.dp)) {
            if (!placedAbove) {
                BubblePointerArrow(
                    pointingUp = true,
                    centerFraction = arrowCenterFraction,
                    fillColor = bubbleBg,
                    borderColor = bubbleBorder,
                )
            }
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = bubbleBg,
                shadowElevation = 10.dp,
                tonalElevation = 4.dp,
                border = BorderStroke(1.dp, bubbleBorder),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(AppIcons.Info, null, Modifier.size(16.dp), tint = colors.primary)
                        Text(
                            text = title,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = colors.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Text(
                        text = message,
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        color = colors.onSurfaceVariant,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (actionLabel != null && onAction != null) {
                            LinkButton(
                                onClick = {
                                    onDismiss()
                                    onAction()
                                },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                            ) { Text(actionLabel, fontSize = 12.sp) }
                        }
                        LinkButton(
                            onClick = onDismiss,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                        ) { Text("知道了", fontSize = 12.sp) }
                    }
                }
            }
            if (placedAbove) {
                BubblePointerArrow(
                    pointingUp = false,
                    centerFraction = arrowCenterFraction,
                    fillColor = bubbleBg,
                    borderColor = bubbleBorder,
                )
            }
        }
    }
}

@Composable
private fun BubblePointerArrow(
    pointingUp: Boolean,
    centerFraction: Float,
    fillColor: androidx.compose.ui.graphics.Color,
    borderColor: androidx.compose.ui.graphics.Color,
) {
    Canvas(modifier = Modifier.fillMaxWidth().height(8.dp)) {
        val tipX = (size.width * centerFraction).coerceIn(22.dp.toPx(), (size.width - 22.dp.toPx()).coerceAtLeast(22.dp.toPx()))
        val halfWidth = 7.dp.toPx()
        val tipY = if (pointingUp) 0f else size.height
        val baseY = if (pointingUp) size.height + 1.5f else -1.5f
        val fillPath = Path().apply {
            moveTo(tipX - halfWidth, baseY)
            lineTo(tipX, tipY)
            lineTo(tipX + halfWidth, baseY)
            close()
        }
        drawPath(fillPath, color = fillColor)
        val strokePath = Path().apply {
            moveTo(tipX - halfWidth, if (pointingUp) size.height else 0f)
            lineTo(tipX, tipY)
            lineTo(tipX + halfWidth, if (pointingUp) size.height else 0f)
        }
        drawPath(
            path = strokePath,
            color = borderColor,
            style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.dp.toPx()),
        )
    }
}
