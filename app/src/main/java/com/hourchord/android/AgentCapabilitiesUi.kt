package com.hourchord.android

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController

internal const val AGENT_CAPABILITIES_ROUTE = "agent-capabilities"

internal enum class CapabilityGroup(val title: String) {
    ALL("全部"),
    SCHEDULE("日程与提醒"),
    MEMORY_BRIEF("记忆与简报"),
    DOCS_MEDIA("文档与媒体"),
    NETWORK("联网与社交"),
    DEVICE("设备能力"),
    FINANCE_MUSIC("财务与音乐"),
    BOUNDARY("能力边界"),
}

internal enum class CapabilityLayerStatus(val label: String) {
    READY_LOCAL("本机可用"),
    READY_HYBRID("本机+远程"),
    READY_REMOTE("远程可用"),
    REMOTE_SHARE_OFF("仅本机"),
    NEED_PERMISSION("需授权"),
    NEED_MODEL("需配模型"),
    OFFLINE("离线不可用"),
    UNSUPPORTED("暂不支持"),
}

internal data class CapabilitySystemPermState(
    val locationGranted: Boolean = true,
    val contactsReadGranted: Boolean = true,
    val contactsWriteGranted: Boolean = true,
    val smsReadGranted: Boolean = true,
    val callLogGranted: Boolean = true,
    val phoneStateGranted: Boolean = true,
    val calendarWriteGranted: Boolean = true,
    val alarmAvailable: Boolean = true,
    val dndGranted: Boolean = true,
    val notificationGranted: Boolean = true,
    val usageGranted: Boolean = true,
    val filesGranted: Boolean = true,
)

internal fun readCapabilitySystemPermState(context: Context, snapshot: Snapshot): CapabilitySystemPermState =
    CapabilitySystemPermState(
        locationGranted = snapshot.locationPrecisionMode() != LocationPrecisionMode.OFF &&
            context.hasCoarseLocationPermission(),
        contactsReadGranted = context.isDevicePermissionEnabled(
            PERM_KEY_CONTACTS_READ, DeviceContactsAccess.grantedRead(context), snapshot,
        ),
        contactsWriteGranted = context.isDevicePermissionEnabled(
            PERM_KEY_CONTACTS_WRITE, DeviceContactsAccess.grantedWrite(context), snapshot,
        ),
        smsReadGranted = context.isDevicePermissionEnabled(
            PERM_KEY_SMS_READ, DeviceSmsAccess.granted(context), snapshot,
        ),
        callLogGranted = context.isDevicePermissionEnabled(
            PERM_KEY_CALL_LOG_READ, DeviceCallLogAccess.granted(context), snapshot,
        ),
        phoneStateGranted = context.isDevicePermissionEnabled(
            PERM_KEY_PHONE_STATE_READ, DevicePhoneStateAccess.granted(context), snapshot,
        ),
        calendarWriteGranted = context.isDevicePermissionEnabled(
            PERM_KEY_CALENDAR_WRITE, SystemCalendarWriter.granted(context), snapshot,
        ),
        alarmAvailable = SystemClockActions.isAvailable(context) &&
            !snapshot.isAppPermissionLocallyDisabled(PERM_KEY_SET_ALARM),
        dndGranted = context.isDevicePermissionEnabled(
            PERM_KEY_DND_POLICY, DndAccess.granted(context), snapshot,
        ),
        notificationGranted = context.isDevicePermissionEnabled(
            PERM_KEY_NOTIFICATION_LISTENER, NotificationListenerAccess.granted(context), snapshot,
        ),
        usageGranted = context.isDevicePermissionEnabled(
            PERM_KEY_USAGE_STATS, UsageStatsAccess.granted(context), snapshot,
        ),
        filesGranted = context.isDevicePermissionEnabled(
            PERM_KEY_MANAGE_STORAGE, SharedStorageAccess.granted(context), snapshot,
        ),
    )

internal data class AgentCapabilityItem(
    val id: String,
    val group: CapabilityGroup,
    val title: String,
    val summary: String,
    val status: CapabilityLayerStatus,
    val prereqHint: String,
    val examples: List<String> = emptyList(),
    val targetRoute: String? = null,
)

private fun remoteChatStatus(
    hasModel: Boolean,
    isOnline: Boolean,
): CapabilityLayerStatus = when {
    !hasModel -> CapabilityLayerStatus.NEED_MODEL
    !isOnline -> CapabilityLayerStatus.OFFLINE
    else -> CapabilityLayerStatus.READY_REMOTE
}

private fun deviceCapStatus(
    snapshot: Snapshot,
    scope: AgentScope,
    systemGranted: Boolean,
): Pair<CapabilityLayerStatus, String> {
    val agentOn = snapshot.allowsAgent(scope)
    return when {
        !agentOn -> CapabilityLayerStatus.NEED_PERMISSION to "需要在「助手权限」开启「${scope.title}」"
        !systemGranted -> CapabilityLayerStatus.NEED_PERMISSION to "需要在「应用权限」授予对应系统权限"
        else -> CapabilityLayerStatus.READY_LOCAL to "已在助手与系统层授权，点卡片确认后执行"
    }
}

internal fun evaluateAgentCapabilities(
    snapshot: Snapshot,
    isOnline: Boolean,
    systemPerms: CapabilitySystemPermState,
): List<AgentCapabilityItem> {
    val activeProfile = snapshot.activeModelProfile()
    val hasModel = activeProfile != null
    val toolsBlocked = activeProfile != null && snapshot.option(MODEL_NO_TOOLS_OPTION_PREFIX + activeProfile.context) == "1"
    val remoteReady = hasModel && isOnline && !toolsBlocked

    val workReadLocal = snapshot.allowsAgent(AgentScope.WORK_READ)
    val workReadRemote = snapshot.allowsAgentRemote(AgentScope.WORK_READ)
    val workWrite = snapshot.allowsAgent(AgentScope.WORK_WRITE)
    val memLocal = snapshot.option("local_memory") != "off"
    val memWrite = snapshot.allowsAgent(AgentScope.MEMORY_WRITE)
    val memRemote = snapshot.option("remote_memory") == "on"

    val scheduleReadStatus = when {
        !workReadLocal -> CapabilityLayerStatus.NEED_PERMISSION
        remoteReady && workReadRemote -> CapabilityLayerStatus.READY_HYBRID
        hasModel && !workReadRemote -> CapabilityLayerStatus.REMOTE_SHARE_OFF
        else -> CapabilityLayerStatus.READY_LOCAL
    }
    val scheduleWriteStatus = when {
        !workWrite -> CapabilityLayerStatus.NEED_PERMISSION
        remoteReady -> CapabilityLayerStatus.READY_HYBRID
        else -> CapabilityLayerStatus.READY_LOCAL
    }
    val automationStatus = when {
        !workWrite || !workReadLocal -> CapabilityLayerStatus.NEED_PERMISSION
        remoteReady && workReadRemote -> CapabilityLayerStatus.READY_HYBRID
        hasModel && !workReadRemote -> CapabilityLayerStatus.REMOTE_SHARE_OFF
        else -> CapabilityLayerStatus.READY_LOCAL
    }
    val memStatus = when {
        !memLocal && !memWrite -> CapabilityLayerStatus.NEED_PERMISSION
        remoteReady && memRemote && memWrite -> CapabilityLayerStatus.READY_HYBRID
        hasModel && !memRemote -> CapabilityLayerStatus.REMOTE_SHARE_OFF
        else -> CapabilityLayerStatus.READY_LOCAL
    }
    val alarmState = deviceCapStatus(snapshot, AgentScope.ALARM_SET, systemPerms.alarmAvailable)
    val alarmStatus = when {
        alarmState.first != CapabilityLayerStatus.READY_LOCAL -> alarmState.first
        remoteReady -> CapabilityLayerStatus.READY_HYBRID
        else -> CapabilityLayerStatus.READY_LOCAL
    }
    val locationState = deviceCapStatus(snapshot, AgentScope.LOCATION_READ, systemPerms.locationGranted)
    val contactsReadState = deviceCapStatus(snapshot, AgentScope.CONTACTS_READ, systemPerms.contactsReadGranted)
    val contactsWriteState = deviceCapStatus(snapshot, AgentScope.CONTACTS_WRITE, systemPerms.contactsWriteGranted)
    val smsState = deviceCapStatus(snapshot, AgentScope.SMS_READ, systemPerms.smsReadGranted)
    val callLogState = deviceCapStatus(snapshot, AgentScope.CALL_LOG_READ, systemPerms.callLogGranted)
    val phoneState = deviceCapStatus(snapshot, AgentScope.PHONE_STATE_READ, systemPerms.phoneStateGranted)
    val calWriteState = deviceCapStatus(snapshot, AgentScope.CALENDAR_WRITE, systemPerms.calendarWriteGranted)
    val dndState = deviceCapStatus(snapshot, AgentScope.DND_CONTROL, systemPerms.dndGranted)
    val notifState = deviceCapStatus(snapshot, AgentScope.NOTIFICATION_READ, systemPerms.notificationGranted)
    val usageState = deviceCapStatus(snapshot, AgentScope.USAGE_READ, systemPerms.usageGranted)
    val filesState = deviceCapStatus(snapshot, AgentScope.FILES_READ, systemPerms.filesGranted)

    val webLocal = snapshot.allowsAgent(AgentScope.WEB_SEARCH)
    val webRemote = snapshot.allowsAgentRemote(AgentScope.WEB_SEARCH)
    val webStatus = when {
        !webLocal -> CapabilityLayerStatus.NEED_PERMISSION
        !isOnline -> CapabilityLayerStatus.OFFLINE
        remoteReady && webRemote -> CapabilityLayerStatus.READY_HYBRID
        hasModel && !webRemote -> CapabilityLayerStatus.REMOTE_SHARE_OFF
        else -> CapabilityLayerStatus.READY_LOCAL
    }
    val socialReadState = deviceCapStatus(snapshot, AgentScope.SOCIAL_READ, systemPerms.notificationGranted)
    val socialReadStatus = when {
        socialReadState.first != CapabilityLayerStatus.READY_LOCAL -> socialReadState.first
        remoteReady && snapshot.allowsAgentRemote(AgentScope.SOCIAL_READ) -> CapabilityLayerStatus.READY_HYBRID
        hasModel && !snapshot.allowsAgentRemote(AgentScope.SOCIAL_READ) -> CapabilityLayerStatus.REMOTE_SHARE_OFF
        else -> CapabilityLayerStatus.READY_LOCAL
    }
    val socialWriteStatus = when {
        !snapshot.allowsAgent(AgentScope.SOCIAL_WRITE) -> CapabilityLayerStatus.NEED_PERMISSION
        remoteReady -> CapabilityLayerStatus.READY_HYBRID
        else -> CapabilityLayerStatus.READY_LOCAL
    }

    val financeStatus = if (snapshot.allowsAgent(AgentScope.FINANCE_READ)) {
        CapabilityLayerStatus.READY_LOCAL
    } else CapabilityLayerStatus.NEED_PERMISSION
    val musicStatus = if (snapshot.allowsAgent(AgentScope.MUSIC_CONTROL)) {
        CapabilityLayerStatus.READY_LOCAL
    } else CapabilityLayerStatus.NEED_PERMISSION

    return listOf(
        AgentCapabilityItem(
            id = "todo_create",
            group = CapabilityGroup.SCHEDULE,
            title = "自然语言新建待办、日程与任务",
            summary = "解析明天/下周/几号、时间段、地点、重复与提前提醒，并支持识别图片或对话后一次批量出卡",
            status = scheduleWriteStatus,
            prereqHint = if (!workWrite) "请在「助手权限」开启「新增和更新工作记录」" else "写入前生成确认卡片，支持「全部确认」",
            examples = listOf(
                "明天下午三点加一个项目评审，提前十分钟提醒",
                "今晚八点提醒我交水电费",
                "把妈妈生日设成每年重复，提前一周提醒",
            ),
            targetRoute = AGENT_PERMISSIONS_ROUTE,
        ),
        AgentCapabilityItem(
            id = "todo_manage",
            group = CapabilityGroup.SCHEDULE,
            title = "查看安排、空档检查、完成与删除待办",
            summary = "查看今日/明日待办与日程，计算某天或这周可用空档，完成、重开或删除指定待办",
            status = scheduleReadStatus,
            prereqHint = when (scheduleReadStatus) {
                CapabilityLayerStatus.NEED_PERMISSION -> "请在「助手权限」开启「查看日程、待办与任务」"
                CapabilityLayerStatus.REMOTE_SHARE_OFF -> "本机已可用；若要让远程模型读取空闲档期，可在「助手权限」开启远程摘要"
                else -> "写入与删除均先出确认卡片"
            },
            examples = listOf(
                "这周哪天下午有空，帮我约半小时",
                "完成待办：交报告",
                "删除待办：测试事项",
            ),
            targetRoute = AGENT_PERMISSIONS_ROUTE,
        ),
        AgentCapabilityItem(
            id = "automation_manage",
            group = CapabilityGroup.SCHEDULE,
            title = "对话创建与管理定时任务",
            summary = "自然语言创建单次/每日/每周规则，查询、暂停、启用或删除；支持早晚简报、截止检查、七日回顾和自定义文案提醒",
            status = automationStatus,
            prereqHint = when (automationStatus) {
                CapabilityLayerStatus.NEED_PERMISSION -> "请在「助手权限」开启工作记录查看与写入权限"
                CapabilityLayerStatus.REMOTE_SHARE_OFF -> "本机已可用；远程模型管理已有规则前需开启工作摘要共享"
                else -> "创建、启停和删除均先出确认卡片，沿用现有定时调度"
            },
            examples = listOf(
                "每天早上 8 点提醒我喝水",
                "新建定时任务：明天 09:00 生成早间简报",
                "查看定时任务",
            ),
            targetRoute = AGENT_PERMISSIONS_ROUTE,
        ),
        AgentCapabilityItem(
            id = "alarm_timer",
            group = CapabilityGroup.SCHEDULE,
            title = "设置系统闹钟与倒计时",
            summary = "识别自然时间（如明早七点）与计时时长，甚至在同一句同时准备闹钟与倒计时卡片",
            status = alarmStatus,
            prereqHint = alarmState.second,
            examples = listOf(
                "明早七点设个闹钟，再定一个 25 分钟计时",
                "倒计时半小时",
            ),
            targetRoute = if (!snapshot.allowsAgent(AgentScope.ALARM_SET)) AGENT_PERMISSIONS_ROUTE else APP_PERMISSIONS_ROUTE,
        ),
        AgentCapabilityItem(
            id = "memory_ops",
            group = CapabilityGroup.MEMORY_BRIEF,
            title = "私人记忆管理",
            summary = "记住偏好与习惯、查看已记事项、发起删除记忆确认卡片，自动拦截密码和证件号",
            status = memStatus,
            prereqHint = when (memStatus) {
                CapabilityLayerStatus.REMOTE_SHARE_OFF -> "本机记忆可用；在「数据与隐私」开启 API 共享并勾选单条即可供远程检索"
                CapabilityLayerStatus.NEED_PERMISSION -> "请在「助手权限」或「数据与隐私」开启记忆相关权限"
                else -> "记住与删除均需点击卡片确认"
            },
            examples = listOf(
                "记住：我早上只想看三条重点，不要一上来给长报告",
                "你记得我什么",
            ),
            targetRoute = if (memStatus == CapabilityLayerStatus.REMOTE_SHARE_OFF) "privacy" else AGENT_PERMISSIONS_ROUTE,
        ),
        AgentCapabilityItem(
            id = "briefs",
            group = CapabilityGroup.MEMORY_BRIEF,
            title = "早晚简报与简报追问",
            summary = "查看今日或晚间本机简报，或在简报记录中引用全文进入助手本机追问",
            status = if (workReadLocal) CapabilityLayerStatus.READY_LOCAL else CapabilityLayerStatus.NEED_PERMISSION,
            prereqHint = if (workReadLocal) "本机离线直接生成，不上传远程" else "请在「助手权限」开启「查看日程、待办与任务」",
            examples = listOf("今日简报", "晚间简报"),
            targetRoute = AGENT_PERMISSIONS_ROUTE,
        ),
        AgentCapabilityItem(
            id = "writing_qa",
            group = CapabilityGroup.DOCS_MEDIA,
            title = "概念解释、翻译改写与文案撰写",
            summary = "围绕发来的文字进行总结、润色、翻译、对比分析或生成可导出产物（.md / .txt）",
            status = remoteChatStatus(hasModel, isOnline),
            prereqHint = when (remoteChatStatus(hasModel, isOnline)) {
                CapabilityLayerStatus.NEED_MODEL -> "请在「模型管理」启用一个远程对话模型"
                CapabilityLayerStatus.OFFLINE -> "需要网络连接到当前远程模型"
                else -> "当前模型「${activeProfile?.name.orEmpty()}」已就绪"
            },
            examples = listOf(
                "用大白话解释 RAG 和微调的区别，各举一个适用场景",
                "把这封英文邮件翻成中文，语气改得更客气一些",
            ),
            targetRoute = "model",
        ),
        AgentCapabilityItem(
            id = "multi_attachments",
            group = CapabilityGroup.DOCS_MEDIA,
            title = "多图片、视频与文档发送（单条最多 10 个）",
            summary = "一次选取多张图片、视频、纯文本，或解析 PDF、DOCX、XLSX、PPTX 正文；低文本 PDF 页可生成页图供授权识图",
            status = if (hasModel && isOnline) CapabilityLayerStatus.READY_HYBRID else CapabilityLayerStatus.READY_LOCAL,
            prereqHint = "正文提取始终在本机完成；视频/旧版 Office/未识别二进制仅保存本机，PDF 页图与其他图片须手动开启上传开关",
            examples = listOf("总结这份 PDF 的重点并整理成待办", "把图片里的考试时间和地点都整理成待办"),
            targetRoute = if (!hasModel) "model" else null,
        ),
        AgentCapabilityItem(
            id = "web_search",
            group = CapabilityGroup.NETWORK,
            title = "联网搜索公开网页",
            summary = "零 Key 公开搜索（DuckDuckGo/Bing）或可选博查/Tavily/Serper 加密密钥；严格 HTTPS、拒绝内网、响应体上限，遇反爬或验证码如实告知",
            status = webStatus,
            prereqHint = when (webStatus) {
                CapabilityLayerStatus.NEED_PERMISSION -> "请在「助手权限」开启「联网搜索与网页读取」"
                CapabilityLayerStatus.REMOTE_SHARE_OFF -> "本机已可用；远程模型调用前需开启远程共享"
                CapabilityLayerStatus.OFFLINE -> "需要网络连接"
                else -> "搜索结果随对话提供，引用须附来源链接"
            },
            examples = listOf("搜索：明天北京天气", "搜一下 2026 年新能源汽车补贴"),
            targetRoute = WEB_SEARCH_SETTINGS_ROUTE,
        ),
        AgentCapabilityItem(
            id = "web_fetch",
            group = CapabilityGroup.NETWORK,
            title = "读取网页正文",
            summary = "读取公开 HTTPS 网页正文供总结与追问；内网/本机/非 HTTPS 拒绝，超体积或字数上限截断",
            status = webStatus,
            prereqHint = "与联网搜索共用同一权限；正文仅在本次对话使用",
            examples = listOf("读取网页：https://example.com/article"),
            targetRoute = WEB_SEARCH_SETTINGS_ROUTE,
        ),
        AgentCapabilityItem(
            id = "hosted_research",
            group = CapabilityGroup.NETWORK,
            title = "供应商服务端联网搜索",
            summary = "DeepSeek/Qwen/GLM/OpenAI 官方服务端搜索与引用回传；Kimi 搜索密钥接入本机搜索源；不支持时如实回退公共零 Key",
            status = when {
                !hostedSupported(hostedKind(activeProfile), activeProfile) -> CapabilityLayerStatus.NEED_MODEL
                !snapshot.allowsAgent(AgentScope.WEB_SEARCH) -> CapabilityLayerStatus.NEED_PERMISSION
                remoteReady -> CapabilityLayerStatus.READY_HYBRID
                else -> CapabilityLayerStatus.READY_REMOTE
            },
            prereqHint = when {
                activeProfile == null -> "请在「模型管理」连接 API 模型后，在输入条选择「服务端」"
                !hostedSupported(hostedKind(activeProfile), activeProfile) ->
                    hostedUnsupportedHint(hostedKind(activeProfile), activeProfile)
                !snapshot.allowsAgent(AgentScope.WEB_SEARCH) -> "请在「助手权限」开启「联网搜索与网页读取」"
                else -> "输入条开启「智能搜索」由当前供应商服务端搜索，引用来源随回复展示；关闭即公共默认（本机零 Key 工具回传）"
            },
            examples = listOf("搜索：冰岛人口有多少（服务端）"),
            targetRoute = "model",
        ),
        AgentCapabilityItem(
            id = "social_read",
            group = CapabilityGroup.NETWORK,
            title = "聚合社交会话消息",
            summary = "通知监听聚合微信/QQ/抖音等会话消息，验证码默认脱敏，仅内存缓存、不入备份",
            status = socialReadStatus,
            prereqHint = socialReadState.second,
            examples = listOf("查看微信消息", "最近社交消息"),
            targetRoute = if (!snapshot.allowsAgent(AgentScope.SOCIAL_READ)) AGENT_PERMISSIONS_ROUTE else APP_PERMISSIONS_ROUTE,
        ),
        AgentCapabilityItem(
            id = "social_write",
            group = CapabilityGroup.NETWORK,
            title = "回复与分享社交消息",
            summary = "经官方 RemoteInput 确认直回通知；无回复入口时复制正文调起定向分享，均由你确认或完成发送，绝不自动代发",
            status = socialWriteStatus,
            prereqHint = "回复需通知监听权限；分享仅复制正文并打开应用，发送由你本人完成",
            examples = listOf("回复微信张三：收到，明天见", "给微信发条消息：明天上午十点开会"),
            targetRoute = AGENT_PERMISSIONS_ROUTE,
        ),
        AgentCapabilityItem(
            id = "device_contacts_comm",
            group = CapabilityGroup.DEVICE,
            title = "联系人、只读短信、通话记录与设备状态",
            summary = "查联系人、新建联系人确认、读短信（默认遮蔽验证码）、查未接来电与 SIM/网络状态",
            status = when {
                contactsReadState.first == CapabilityLayerStatus.READY_LOCAL ||
                    smsState.first == CapabilityLayerStatus.READY_LOCAL ||
                    callLogState.first == CapabilityLayerStatus.READY_LOCAL -> CapabilityLayerStatus.READY_LOCAL
                else -> CapabilityLayerStatus.NEED_PERMISSION
            },
            prereqHint = "各项均为默认关闭，需分别在「助手权限」和「应用权限」启用后可用；绝不发送短信",
            examples = listOf("最近短信", "未接来电", "设备状态"),
            targetRoute = AGENT_PERMISSIONS_ROUTE,
        ),
        AgentCapabilityItem(
            id = "device_system",
            group = CapabilityGroup.DEVICE,
            title = "定位、写系统日历、勿扰、通知、屏幕时长与搜文件",
            summary = "查询当前位置、将待办写入系统日历、开关勿扰、查看或清除内存通知、查应用使用时长与按文件名搜索",
            status = when {
                locationState.first == CapabilityLayerStatus.READY_LOCAL ||
                    calWriteState.first == CapabilityLayerStatus.READY_LOCAL ||
                    dndState.first == CapabilityLayerStatus.READY_LOCAL ||
                    notifState.first == CapabilityLayerStatus.READY_LOCAL ||
                    usageState.first == CapabilityLayerStatus.READY_LOCAL ||
                    filesState.first == CapabilityLayerStatus.READY_LOCAL ||
                    contactsWriteState.first == CapabilityLayerStatus.READY_LOCAL ||
                    phoneState.first == CapabilityLayerStatus.READY_LOCAL -> CapabilityLayerStatus.READY_LOCAL
                else -> CapabilityLayerStatus.NEED_PERMISSION
            },
            prereqHint = "敏感操作（写入日历/联系人、开启勿扰、清通知）均需点击确认卡片",
            examples = listOf("我现在在哪？", "今天屏幕使用时间", "最近通知"),
            targetRoute = AGENT_PERMISSIONS_ROUTE,
        ),
        AgentCapabilityItem(
            id = "finance_music",
            group = CapabilityGroup.FINANCE_MUSIC,
            title = "本月收支汇总与本地音乐控制",
            summary = "查询本月收支净额，或直接点播本地曲库歌曲及控制暂停、继续、上下首",
            status = if (financeStatus == CapabilityLayerStatus.READY_LOCAL && musicStatus == CapabilityLayerStatus.READY_LOCAL) {
                CapabilityLayerStatus.READY_LOCAL
            } else CapabilityLayerStatus.NEED_PERMISSION,
            prereqHint = "默认关闭，可在「助手权限」按需开启「查看本月收支」或「音乐播放控制」",
            examples = listOf("查看本月收支", "现在在听什么"),
            targetRoute = AGENT_PERMISSIONS_ROUTE,
        ),
        AgentCapabilityItem(
            id = "unsupported_cloud_services",
            group = CapabilityGroup.BOUNDARY,
            title = "浏览器代办、出行比价、购物比价与健康数据",
            summary = "浏览器扩展操控、深度链接比价与外部服务授权尚未集成，询问时会如实告知；联网搜索与网页读取已在「联网与社交」分组提供",
            status = CapabilityLayerStatus.UNSUPPORTED,
            prereqHint = "当前产品边界，不编造实时结果",
        ),
        AgentCapabilityItem(
            id = "unsupported_actions",
            group = CapabilityGroup.BOUNDARY,
            title = "代打电话、代付款、发短信与生成图片/视频",
            summary = "不支持直接生成插画/GIF/视频、拨打电话、输入密码验证码、代付转账或代发短信",
            status = CapabilityLayerStatus.UNSUPPORTED,
            prereqHint = "可先请助手写提示词、整理通话要点或建待办提醒本人处理",
        ),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AgentCapabilitiesScreen(snapshot: Snapshot, model: WorkbenchModel, nav: NavController) {
    val context = LocalContext.current
    val hc = hcColors
    val dark = LocalDark.current
    var selectedGroup by rememberSaveable { mutableStateOf(CapabilityGroup.ALL) }
    val isOnline = remember(snapshot.options) { isNetworkConnected(context) }
    val systemPerms = remember(snapshot.options) { readCapabilitySystemPermState(context, snapshot) }
    val allItems = remember(snapshot, isOnline, systemPerms) {
        evaluateAgentCapabilities(snapshot, isOnline, systemPerms)
    }
    val visibleItems = remember(allItems, selectedGroup) {
        if (selectedGroup == CapabilityGroup.ALL) allItems else allItems.filter { it.group == selectedGroup }
    }
    val activeProfile = remember(snapshot.options) { snapshot.activeModelProfile() }
    val toolsBlocked = activeProfile != null && snapshot.option(MODEL_NO_TOOLS_OPTION_PREFIX + activeProfile.context) == "1"

    Page("助手能力", back = { nav.popBackStack() }) {
        Panel {
            SectionTitle("先分清三层：支持 · 授权 · 可用")
            Muted("产品支持的能力需要对应开关和系统权限都就绪才能直接执行；未连接远程模型时，本机规则和离线工具仍可直接使用。")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatusSummaryChip(
                    label = "远程模型",
                    value = activeProfile?.name?.ifBlank { "已配置" } ?: "本机离线",
                    highlight = activeProfile != null,
                    modifier = Modifier.weight(1f),
                )
                StatusSummaryChip(
                    label = "工具调用",
                    value = when {
                        activeProfile == null -> "本机路由"
                        toolsBlocked -> "仅聊天(降级)"
                        !isOnline -> "离线待联网"
                        else -> "已启用"
                    },
                    highlight = activeProfile != null && !toolsBlocked && isOnline,
                    modifier = Modifier.weight(1f),
                )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlineButton(onClick = { nav.navigate(AGENT_PERMISSIONS_ROUTE) }, modifier = Modifier.weight(1f)) {
                    Text("助手权限")
                }
                OutlineButton(onClick = { nav.navigate("model") }, modifier = Modifier.weight(1f)) {
                    Text("模型管理")
                }
            }
        }

        ScrollChips(
            labels = CapabilityGroup.entries.map { it.title },
            selected = selectedGroup.title,
        ) { picked ->
            selectedGroup = CapabilityGroup.entries.first { it.title == picked }
        }

        GroupedPanel {
            visibleItems.forEachIndexed { idx, item ->
                if (idx > 0) HcInsetDivider()
                CapabilityRowCard(
                    item = item,
                    hc = hc,
                    dark = dark,
                    onClickStatus = {
                        item.targetRoute?.let { route -> nav.navigate(route) }
                    },
                    onPickExample = { example ->
                        model.prefillChatPrompt(example)
                        nav.showAssistantHome()
                    },
                )
            }
        }
    }
}

@Composable
private fun StatusSummaryChip(
    label: String,
    value: String,
    highlight: Boolean,
    modifier: Modifier = Modifier,
) {
    val hc = hcColors
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(hc.fillSecondary)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Muted(label, small = true)
        Text(
            text = value,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (highlight) hc.brand else hc.label,
            maxLines = 1,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CapabilityRowCard(
    item: AgentCapabilityItem,
    hc: HcColors,
    dark: Boolean,
    onClickStatus: () -> Unit,
    onPickExample: (String) -> Unit,
) {
    val (badgeFg, badgeBg) = when (item.status) {
        CapabilityLayerStatus.READY_LOCAL, CapabilityLayerStatus.READY_HYBRID, CapabilityLayerStatus.READY_REMOTE ->
            hc.success to hc.success.copy(alpha = if (dark) 0.18f else 0.12f)
        CapabilityLayerStatus.REMOTE_SHARE_OFF ->
            hc.warning to hc.warning.copy(alpha = if (dark) 0.18f else 0.12f)
        CapabilityLayerStatus.NEED_PERMISSION, CapabilityLayerStatus.NEED_MODEL, CapabilityLayerStatus.OFFLINE ->
            hc.brand to hc.brand.copy(alpha = if (dark) 0.20f else 0.11f)
        CapabilityLayerStatus.UNSUPPORTED ->
            hc.secondaryLabel to hc.fillSecondary
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = item.title,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = hc.label,
                modifier = Modifier.weight(1f).padding(end = 8.dp),
            )
            val clickableModifier = if (item.targetRoute != null) {
                Modifier
                    .clip(CircleShape)
                    .background(badgeBg)
                    .border(0.5.dp, badgeFg.copy(alpha = 0.35f), CircleShape)
                    .actionFeedback(label = item.status.label, action = onClickStatus)
                    .padding(horizontal = 9.dp, vertical = 4.dp)
            } else {
                Modifier
                    .clip(CircleShape)
                    .background(badgeBg)
                    .padding(horizontal = 9.dp, vertical = 4.dp)
            }
            Text(
                text = item.status.label,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                color = badgeFg,
                modifier = clickableModifier,
            )
        }
        Text(
            text = item.summary,
            fontSize = 13.sp,
            lineHeight = 19.sp,
            color = hc.secondaryLabel,
        )
        Muted(item.prereqHint, small = true)
        if (item.examples.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                item.examples.forEach { example ->
                    PromptChip(onClick = { onPickExample(example) }) {
                        Text(example, fontSize = 12.sp)
                    }
                }
            }
        }
    }
}
