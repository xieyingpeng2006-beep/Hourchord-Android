package com.hourchord.android

import android.Manifest
import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.navigation.NavController
import java.time.LocalTime
import java.util.Locale

internal const val APP_PERMISSIONS_ROUTE = "app-permissions"
internal const val APP_PERMISSION_DISABLED_PREFIX = "permission.app_disabled."
internal const val PERM_KEY_MICROPHONE = "microphone"
internal const val PERM_KEY_CAMERA = "camera"
internal const val PERM_KEY_NOTIFICATIONS = "notifications"
internal const val PERM_KEY_STORAGE_LEGACY = "storage_legacy"

internal fun Snapshot.isAppPermissionLocallyDisabled(key: String): Boolean =
    option("$APP_PERMISSION_DISABLED_PREFIX$key") == "off"

internal enum class AppPermissionCategory(val title: String, val detail: String) {
    LOCATION("位置与天气", "城市与区县级天气预报及经授权的位置查询"),
    SCHEDULE("日程与提醒", "系统日历读写、提醒推送、准时调度与时钟闹钟"),
    MEDIA("语音与媒体", "离线语音输入、相机扫码、旧版相册存储与悬浮录音"),
    COMMUNICATION("通讯与消息", "通讯录、只读短信、通话记录与设备网络状态"),
    FOCUS("通知与专注", "通知读取与媒体会话控制、勿扰模式、屏幕使用统计"),
    SYSTEM("文件、后台与更新", "共享存储目录检索、忽略电池优化与本地 APK 安装"),
}

internal enum class PermissionRolloutStage(val label: String) {
    ACTIVE("已接入"),
    BATCH_2("第 2 批规划"),
    BATCH_3("第 3 批规划"),
}

internal enum class PermissionGrantKind {
    RUNTIME,
    SPECIAL,
    NORMAL,
}

internal data class AppPermissionCatalogItem(
    val id: String,
    val category: AppPermissionCategory,
    val manifestPermissions: List<String>,
    val title: String,
    val summary: String,
    val usageScene: String,
    val stage: PermissionRolloutStage = PermissionRolloutStage.ACTIVE,
    val grantKind: PermissionGrantKind = PermissionGrantKind.RUNTIME,
)

internal val AppPermissionCatalog: List<AppPermissionCatalogItem> = listOf(
    // 1. 位置与天气
    AppPermissionCatalogItem(
        id = "location",
        category = AppPermissionCategory.LOCATION,
        manifestPermissions = listOf(
            "android.permission.ACCESS_COARSE_LOCATION",
            "android.permission.ACCESS_FINE_LOCATION",
        ),
        title = "位置权限（大致 / 精确）",
        summary = "获取大致位置或精确位置",
        usageScene = "用于日程天气预报定位及经单独授权的助手位置查询，支持关闭 / 大致 / 精确切换。",
        stage = PermissionRolloutStage.ACTIVE,
        grantKind = PermissionGrantKind.RUNTIME,
    ),
    // 2. 日程与提醒
    AppPermissionCatalogItem(
        id = "calendar_read",
        category = AppPermissionCategory.SCHEDULE,
        manifestPermissions = listOf("android.permission.READ_CALENDAR"),
        title = "读取系统日历",
        summary = "读取系统日历与日程、待办",
        usageScene = "在工作台日历与待办列表只读汇总系统日历，并在应用回到前台时按授权范围同步显示。",
        stage = PermissionRolloutStage.ACTIVE,
        grantKind = PermissionGrantKind.RUNTIME,
    ),
    AppPermissionCatalogItem(
        id = PERM_KEY_NOTIFICATIONS,
        category = AppPermissionCategory.SCHEDULE,
        manifestPermissions = listOf("android.permission.POST_NOTIFICATIONS"),
        title = "应用通知",
        summary = "向用户展示日程提醒与播放状态通知",
        usageScene = "用于定时日程待办提醒、简报生成结果与后台音乐播放控制栏（Android 13+ 需要授权）。",
        stage = PermissionRolloutStage.ACTIVE,
        grantKind = PermissionGrantKind.RUNTIME,
    ),
    AppPermissionCatalogItem(
        id = "exact_alarm",
        category = AppPermissionCategory.SCHEDULE,
        manifestPermissions = listOf("android.permission.SCHEDULE_EXACT_ALARM"),
        title = "准时提醒调度",
        summary = "在指定分钟准时触发本机闹钟与提醒",
        usageScene = "保障定时自动化与日程到期提醒准时送达；未授权时自动降级为系统近似调度。",
        stage = PermissionRolloutStage.ACTIVE,
        grantKind = PermissionGrantKind.SPECIAL,
    ),
    AppPermissionCatalogItem(
        id = PERM_KEY_CALENDAR_WRITE,
        category = AppPermissionCategory.SCHEDULE,
        manifestPermissions = listOf("android.permission.WRITE_CALENDAR"),
        title = "写入系统日历",
        summary = "添加、修改、删除系统日历日程及提醒",
        usageScene = "经你弹窗确认后，可将本机待办或日程写入手机系统日历，或在系统日历详情移除条目。",
        stage = PermissionRolloutStage.ACTIVE,
        grantKind = PermissionGrantKind.RUNTIME,
    ),
    AppPermissionCatalogItem(
        id = PERM_KEY_SET_ALARM,
        category = AppPermissionCategory.SCHEDULE,
        manifestPermissions = listOf("com.android.alarm.permission.SET_ALARM"),
        title = "系统时钟闹钟与计时器",
        summary = "通过系统时钟应用设置闹钟、计时器",
        usageScene = "用于确认后调起手机系统时钟设置闹钟或倒计时（不等同于后台精确提醒调度）。",
        stage = PermissionRolloutStage.ACTIVE,
        grantKind = PermissionGrantKind.NORMAL,
    ),
    // 3. 语音与媒体
    AppPermissionCatalogItem(
        id = PERM_KEY_MICROPHONE,
        category = AppPermissionCategory.MEDIA,
        manifestPermissions = listOf("android.permission.RECORD_AUDIO"),
        title = "麦克风录音",
        summary = "使用麦克风录制音频",
        usageScene = "用于助手按住说话离线语音转文字（内置 SenseVoice 模型）与本机录音笔记。",
        stage = PermissionRolloutStage.ACTIVE,
        grantKind = PermissionGrantKind.RUNTIME,
    ),
    AppPermissionCatalogItem(
        id = PERM_KEY_CAMERA,
        category = AppPermissionCategory.MEDIA,
        manifestPermissions = listOf("android.permission.CAMERA"),
        title = "相机扫码",
        summary = "使用相机扫描二维码",
        usageScene = "仅用于在本地实时扫描桌面端生成的加密音乐账号转移二维码，不拍照或上传画面。",
        stage = PermissionRolloutStage.ACTIVE,
        grantKind = PermissionGrantKind.RUNTIME,
    ),
    AppPermissionCatalogItem(
        id = PERM_KEY_STORAGE_LEGACY,
        category = AppPermissionCategory.MEDIA,
        manifestPermissions = listOf("android.permission.WRITE_EXTERNAL_STORAGE"),
        title = "相册存储写入（Android 9）",
        summary = "将音乐登录二维码图片保存至相册",
        usageScene = "仅 Android 9 需要此权限；Android 10 及以上系统使用分区存储，无需申请。",
        stage = PermissionRolloutStage.ACTIVE,
        grantKind = PermissionGrantKind.RUNTIME,
    ),
    AppPermissionCatalogItem(
        id = PERM_KEY_OVERLAY_WINDOW,
        category = AppPermissionCategory.MEDIA,
        manifestPermissions = listOf("android.permission.SYSTEM_ALERT_WINDOW"),
        title = "悬浮录音控件",
        summary = "在其他应用上方显示最小化录音控制条",
        usageScene = "录音笔记进行中可展示可拖动的计时与停止悬浮条，不开启也可在页内正常录音。",
        stage = PermissionRolloutStage.ACTIVE,
        grantKind = PermissionGrantKind.SPECIAL,
    ),
    // 4. 通讯与消息
    AppPermissionCatalogItem(
        id = PERM_KEY_CONTACTS_READ,
        category = AppPermissionCategory.COMMUNICATION,
        manifestPermissions = listOf("android.permission.READ_CONTACTS"),
        title = "读取联系人",
        summary = "读取联系人姓名、电话、邮箱等信息",
        usageScene = "支持在「设备数据 → 联系人」与助手按姓名、号码搜索本机通讯录（默认仅留本机）。",
        stage = PermissionRolloutStage.ACTIVE,
        grantKind = PermissionGrantKind.RUNTIME,
    ),
    AppPermissionCatalogItem(
        id = PERM_KEY_CONTACTS_WRITE,
        category = AppPermissionCategory.COMMUNICATION,
        manifestPermissions = listOf("android.permission.WRITE_CONTACTS"),
        title = "写入联系人",
        summary = "新增、更新系统联系人",
        usageScene = "经你明确弹窗或审批确认后向本机通讯录保存新联系人或追加号码。",
        stage = PermissionRolloutStage.ACTIVE,
        grantKind = PermissionGrantKind.RUNTIME,
    ),
    AppPermissionCatalogItem(
        id = PERM_KEY_SMS_READ,
        category = AppPermissionCategory.COMMUNICATION,
        manifestPermissions = listOf("android.permission.READ_SMS"),
        title = "只读短信",
        summary = "读取短信内容、号码、时间和类型（绝不发送短信）",
        usageScene = "授权后可检索收件箱/已发送列表，摘要自动遮蔽 4~8 位验证码（绝不发短信）。",
        stage = PermissionRolloutStage.ACTIVE,
        grantKind = PermissionGrantKind.RUNTIME,
    ),
    AppPermissionCatalogItem(
        id = PERM_KEY_CALL_LOG_READ,
        category = AppPermissionCategory.COMMUNICATION,
        manifestPermissions = listOf("android.permission.READ_CALL_LOG"),
        title = "读取通话记录",
        summary = "读取通话号码、缓存联系人名、时间、类型和时长",
        usageScene = "授权后支持在设备数据页及助手查询近期来去电、未接来电与通话时长。",
        stage = PermissionRolloutStage.ACTIVE,
        grantKind = PermissionGrantKind.RUNTIME,
    ),
    AppPermissionCatalogItem(
        id = PERM_KEY_PHONE_STATE_READ,
        category = AppPermissionCategory.COMMUNICATION,
        manifestPermissions = listOf("android.permission.READ_PHONE_STATE"),
        title = "设备与 SIM 状态",
        summary = "读取 SIM 状态、运营商、网络类型及数据开关状态",
        usageScene = "查询 SIM、运营商与蜂窝网络状态，严格不读取 IMEI、IMSI 或本机号码。",
        stage = PermissionRolloutStage.ACTIVE,
        grantKind = PermissionGrantKind.RUNTIME,
    ),
    // 5. 通知与专注
    AppPermissionCatalogItem(
        id = PERM_KEY_DND_POLICY,
        category = AppPermissionCategory.FOCUS,
        manifestPermissions = listOf("android.permission.ACCESS_NOTIFICATION_POLICY"),
        title = "系统勿扰模式控制",
        summary = "调整系统勿扰模式开关",
        usageScene = "经你每次确认后在应用内或助手对话中开启/关闭手机勿扰模式。",
        stage = PermissionRolloutStage.ACTIVE,
        grantKind = PermissionGrantKind.SPECIAL,
    ),
    AppPermissionCatalogItem(
        id = PERM_KEY_NOTIFICATION_LISTENER,
        category = AppPermissionCategory.FOCUS,
        manifestPermissions = listOf("android.permission.BIND_NOTIFICATION_LISTENER_SERVICE"),
        title = "通知监听与媒体控制",
        summary = "读取、清除系统通知，并访问活动媒体会话",
        usageScene = "仅在内存中保留最近最多 200 条通知与媒体控制，永不落盘，关闭开关即清空。",
        stage = PermissionRolloutStage.ACTIVE,
        grantKind = PermissionGrantKind.SPECIAL,
    ),
    AppPermissionCatalogItem(
        id = PERM_KEY_USAGE_STATS,
        category = AppPermissionCategory.FOCUS,
        manifestPermissions = listOf("android.permission.PACKAGE_USAGE_STATS"),
        title = "应用使用统计",
        summary = "读取屏幕使用时长、前台应用及使用时间线",
        usageScene = "开启系统「使用情况访问权限」后展示今日及近 7 天的屏幕使用时长与时间线。",
        stage = PermissionRolloutStage.ACTIVE,
        grantKind = PermissionGrantKind.SPECIAL,
    ),
    // 6. 文件、后台与更新
    AppPermissionCatalogItem(
        id = PERM_KEY_IGNORE_BATTERY,
        category = AppPermissionCategory.SYSTEM,
        manifestPermissions = listOf("android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS"),
        title = "忽略电池优化",
        summary = "请求系统允许应用不受部分电池优化限制",
        usageScene = "帮助维持本机定时任务、后台录音与媒体播放的稳定性。",
        stage = PermissionRolloutStage.ACTIVE,
        grantKind = PermissionGrantKind.SPECIAL,
    ),
    AppPermissionCatalogItem(
        id = PERM_KEY_MANAGE_STORAGE,
        category = AppPermissionCategory.SYSTEM,
        manifestPermissions = listOf(
            "android.permission.MANAGE_EXTERNAL_STORAGE",
            "android.permission.READ_EXTERNAL_STORAGE",
        ),
        title = "所有文件访问",
        summary = "访问共享存储中的文件与目录",
        usageScene = "只读列举共享存储目录、搜索文件名称与预览纯文本文件，不做修改或删除。",
        stage = PermissionRolloutStage.ACTIVE,
        grantKind = PermissionGrantKind.SPECIAL,
    ),
    AppPermissionCatalogItem(
        id = PERM_KEY_INSTALL_PACKAGES,
        category = AppPermissionCategory.SYSTEM,
        manifestPermissions = listOf("android.permission.REQUEST_INSTALL_PACKAGES"),
        title = "应用安装权限",
        summary = "调起系统安装器安装本地 APK",
        usageScene = "手动选取本地 APK 文件后，经确认弹窗调起 Android 系统安装器完成安装。",
        stage = PermissionRolloutStage.ACTIVE,
        grantKind = PermissionGrantKind.SPECIAL,
    ),
)

internal fun permissionItemStatus(
    applicable: Boolean,
    systemGranted: Boolean,
    locallyDisabled: Boolean,
): Pair<Boolean, String> = when {
    !applicable -> true to "当前系统版本无需此权限"
    !systemGranted -> false to "未授权"
    locallyDisabled -> false to "已授权系统权限 · 应用内已停用"
    else -> true to "已启用"
}

internal fun requiredRuntimePermissions(itemId: String, sdkInt: Int): List<String> = when (itemId) {
    "location" -> listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
    "calendar_read" -> listOf(Manifest.permission.READ_CALENDAR)
    PERM_KEY_CALENDAR_WRITE -> listOf(Manifest.permission.WRITE_CALENDAR)
    PERM_KEY_NOTIFICATIONS -> if (sdkInt >= 33) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList()
    PERM_KEY_MICROPHONE -> listOf(Manifest.permission.RECORD_AUDIO)
    PERM_KEY_CAMERA -> listOf(Manifest.permission.CAMERA)
    PERM_KEY_STORAGE_LEGACY -> if (sdkInt <= 28) listOf(Manifest.permission.WRITE_EXTERNAL_STORAGE) else emptyList()
    PERM_KEY_CONTACTS_READ -> listOf(Manifest.permission.READ_CONTACTS)
    PERM_KEY_CONTACTS_WRITE -> listOf(Manifest.permission.WRITE_CONTACTS)
    PERM_KEY_SMS_READ -> listOf(Manifest.permission.READ_SMS)
    PERM_KEY_CALL_LOG_READ -> listOf(Manifest.permission.READ_CALL_LOG)
    PERM_KEY_PHONE_STATE_READ -> listOf(Manifest.permission.READ_PHONE_STATE)
    PERM_KEY_MANAGE_STORAGE -> if (sdkInt < 30) listOf(Manifest.permission.READ_EXTERNAL_STORAGE) else emptyList()
    else -> emptyList()
}

@Composable
internal fun rememberDevicePermissionStates(resumeTick: Int): Map<String, Boolean> {
    val context = LocalContext.current
    return remember(resumeTick) {
        mapOf(
            "location" to context.hasCoarseLocationPermission(),
            "calendar_read" to context.hasCalendarReadPermission(),
            PERM_KEY_NOTIFICATIONS to (Build.VERSION.SDK_INT < 33 ||
                context.hasRuntimePermission(Manifest.permission.POST_NOTIFICATIONS)),
            "exact_alarm" to context.exactAlarmGrantedCompat(),
            PERM_KEY_CALENDAR_WRITE to SystemCalendarWriter.granted(context),
            PERM_KEY_SET_ALARM to SystemClockActions.isAvailable(context),
            PERM_KEY_MICROPHONE to context.hasRuntimePermission(Manifest.permission.RECORD_AUDIO),
            PERM_KEY_CAMERA to context.hasRuntimePermission(Manifest.permission.CAMERA),
            PERM_KEY_STORAGE_LEGACY to (Build.VERSION.SDK_INT > 28 ||
                context.hasRuntimePermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)),
            PERM_KEY_OVERLAY_WINDOW to OverlayAccess.granted(context),
            PERM_KEY_CONTACTS_READ to DeviceContactsAccess.grantedRead(context),
            PERM_KEY_CONTACTS_WRITE to DeviceContactsAccess.grantedWrite(context),
            PERM_KEY_SMS_READ to DeviceSmsAccess.granted(context),
            PERM_KEY_CALL_LOG_READ to DeviceCallLogAccess.granted(context),
            PERM_KEY_PHONE_STATE_READ to DevicePhoneStateAccess.granted(context),
            PERM_KEY_DND_POLICY to DndAccess.granted(context),
            PERM_KEY_NOTIFICATION_LISTENER to NotificationListenerAccess.granted(context),
            PERM_KEY_USAGE_STATS to UsageStatsAccess.granted(context),
            PERM_KEY_IGNORE_BATTERY to BatteryOptAccess.ignoring(context),
            PERM_KEY_MANAGE_STORAGE to SharedStorageAccess.granted(context),
            PERM_KEY_INSTALL_PACKAGES to InstallPackagesAccess.granted(context),
        )
    }
}

private fun AppPermissionCategory.icon(): ImageVector = when (this) {
    AppPermissionCategory.LOCATION -> AppIcons.LocationOn
    AppPermissionCategory.SCHEDULE -> AppIcons.CalendarToday
    AppPermissionCategory.MEDIA -> AppIcons.Mic
    AppPermissionCategory.COMMUNICATION -> AppIcons.PhoneAndroid
    AppPermissionCategory.FOCUS -> AppIcons.NotificationsActive
    AppPermissionCategory.SYSTEM -> AppIcons.FolderOpen
}

private fun singleModalSpecFor(itemId: String, forSettings: Boolean = false): PermissionModalSpec? = when (itemId) {
    PERM_KEY_CALENDAR_WRITE -> AppPermissionModals.calendarWrite(forSettings)
    PERM_KEY_CONTACTS_READ -> AppPermissionModals.contactsRead(forSettings)
    PERM_KEY_CONTACTS_WRITE -> AppPermissionModals.contactsWrite(forSettings)
    PERM_KEY_SMS_READ -> AppPermissionModals.smsRead(forSettings)
    PERM_KEY_CALL_LOG_READ -> AppPermissionModals.callLogRead(forSettings)
    PERM_KEY_PHONE_STATE_READ -> AppPermissionModals.phoneState(forSettings)
    PERM_KEY_DND_POLICY -> AppPermissionModals.dndAccess()
    PERM_KEY_IGNORE_BATTERY -> AppPermissionModals.batteryOptimization()
    PERM_KEY_NOTIFICATION_LISTENER -> AppPermissionModals.notificationListener()
    PERM_KEY_USAGE_STATS -> AppPermissionModals.usageStats()
    PERM_KEY_MANAGE_STORAGE -> AppPermissionModals.allFilesAccess(isLegacyRuntime = Build.VERSION.SDK_INT < 30)
    PERM_KEY_OVERLAY_WINDOW -> AppPermissionModals.overlayWindow()
    PERM_KEY_INSTALL_PACKAGES -> AppPermissionModals.installPackages()
    "exact_alarm" -> AppPermissionModals.exactAlarm()
    else -> null
}

private fun specialSettingsIntent(context: Context, itemId: String): Intent? = when (itemId) {
    PERM_KEY_DND_POLICY -> DndAccess.settingsIntent()
    PERM_KEY_IGNORE_BATTERY -> BatteryOptAccess.requestIntent(context)
    PERM_KEY_NOTIFICATION_LISTENER -> NotificationListenerAccess.settingsIntent(context)
    PERM_KEY_USAGE_STATS -> UsageStatsAccess.settingsIntent(context)
    PERM_KEY_MANAGE_STORAGE -> if (Build.VERSION.SDK_INT >= 30) SharedStorageAccess.settingsIntent(context) else null
    PERM_KEY_OVERLAY_WINDOW -> OverlayAccess.settingsIntent(context)
    PERM_KEY_INSTALL_PACKAGES -> InstallPackagesAccess.settingsIntent(context)
    "exact_alarm" -> if (Build.VERSION.SDK_INT >= 31) {
        Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${context.packageName}"))
    } else null
    else -> null
}

@Composable
internal fun AppPermissionsScreen(snapshot: Snapshot, model: WorkbenchModel, nav: NavController) {
    val context = LocalContext.current
    val hc = hcColors
    var resumeTick by remember { mutableIntStateOf(0) }

    val permissionStates = rememberDevicePermissionStates(resumeTick)
    val fineLocGranted = remember(resumeTick) { context.hasFineLocationPermission() }
    val coarseLocGranted = permissionStates["location"] == true
    val calendarGranted = permissionStates["calendar_read"] == true
    val notificationGranted = permissionStates[PERM_KEY_NOTIFICATIONS] == true
    val exactAlarmGranted = permissionStates["exact_alarm"] == true
    val micGranted = permissionStates[PERM_KEY_MICROPHONE] == true
    val cameraGranted = permissionStates[PERM_KEY_CAMERA] == true
    val legacyStorageNeeded = Build.VERSION.SDK_INT <= 28
    val legacyStorageGranted = permissionStates[PERM_KEY_STORAGE_LEGACY] == true

    val locationPrecision = snapshot.locationPrecisionMode()
    val savedCalOpt = snapshot.option(SYSTEM_CALENDAR_OPTION)
    val calendarLinked = savedCalOpt == SYSTEM_CALENDAR_ALL || SystemCalendarKey.decode(savedCalOpt) != null
    val micEnabled = micGranted && !snapshot.isAppPermissionLocallyDisabled(PERM_KEY_MICROPHONE)
    val cameraEnabled = cameraGranted && !snapshot.isAppPermissionLocallyDisabled(PERM_KEY_CAMERA)
    val notificationEnabled = notificationGranted && !snapshot.isAppPermissionLocallyDisabled(PERM_KEY_NOTIFICATIONS)

    var pendingEnableAfterResume by remember { mutableStateOf(setOf<String>()) }
    var pendingGroupModal by remember { mutableStateOf<Triple<AppPermissionCategory, List<String>, List<String>>?>(null) }
    var deferredSpecialQueue by remember { mutableStateOf<List<String>>(emptyList()) }
    var pendingSpecialQueue by remember { mutableStateOf<List<String>>(emptyList()) }
    var pendingSingleModal by remember { mutableStateOf<Pair<PermissionModalSpec, Array<String>>?>(null) }
    var pendingSpecialSingle by remember { mutableStateOf<Pair<String, PermissionModalSpec>?>(null) }
    var pendingReEnableLocal by remember { mutableStateOf<Pair<AppPermissionCatalogItem, () -> Unit>?>(null) }
    var pendingRevokeGuide by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    var pendingDndConfirm by remember { mutableStateOf<Boolean?>(null) }
    var pendingAlarmConfirm by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var pendingApkInstall by remember { mutableStateOf<Pair<Uri, String>?>(null) }
    var showWeatherDialog by rememberSaveable { mutableStateOf(false) }

    LifecycleResumeEffect(Unit) {
        resumeTick++
        val fresh = pendingEnableAfterResume
        if (fresh.isNotEmpty()) {
            val remaining = LinkedHashSet<String>()
            fresh.forEach { key ->
                val granted = when (key) {
                    PERM_KEY_DND_POLICY -> DndAccess.granted(context)
                    PERM_KEY_IGNORE_BATTERY -> BatteryOptAccess.ignoring(context)
                    PERM_KEY_NOTIFICATION_LISTENER -> NotificationListenerAccess.granted(context)
                    PERM_KEY_USAGE_STATS -> UsageStatsAccess.granted(context)
                    PERM_KEY_MANAGE_STORAGE -> SharedStorageAccess.granted(context)
                    PERM_KEY_OVERLAY_WINDOW -> OverlayAccess.granted(context)
                    PERM_KEY_INSTALL_PACKAGES -> InstallPackagesAccess.granted(context)
                    else -> false
                }
                if (granted) {
                    model.setAppPermissionEnabled(key, true)
                    if (key == PERM_KEY_NOTIFICATION_LISTENER) {
                        NotificationListenerAccess.setCollecting(true)
                    }
                } else {
                    remaining += key
                }
            }
            pendingEnableAfterResume = remaining
        }
        onPauseOrDispose {}
    }

    val openSystemAppSettings: () -> Unit = {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.fromParts("package", context.packageName, null)
                },
            )
        }
    }

    val apkPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val name = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull().orEmpty().ifBlank { uri.lastPathSegment ?: "安装包.apk" }
        pendingApkInstall = uri to name
    }

    val multiLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
        resumeTick++
        if (results.containsKey(Manifest.permission.ACCESS_FINE_LOCATION) ||
            results.containsKey(Manifest.permission.ACCESS_COARSE_LOCATION)
        ) {
            when {
                context.hasFineLocationPermission() -> model.saveLocationPrecision(LocationPrecisionMode.PRECISE)
                context.hasCoarseLocationPermission() -> model.saveLocationPrecision(LocationPrecisionMode.COARSE)
            }
        }
        if (results.containsKey(Manifest.permission.READ_CALENDAR) && context.hasCalendarReadPermission()) {
            model.setSystemCalendar(true) {}
        }
        val permToKey = mapOf(
            Manifest.permission.POST_NOTIFICATIONS to PERM_KEY_NOTIFICATIONS,
            Manifest.permission.RECORD_AUDIO to PERM_KEY_MICROPHONE,
            Manifest.permission.CAMERA to PERM_KEY_CAMERA,
            Manifest.permission.WRITE_EXTERNAL_STORAGE to PERM_KEY_STORAGE_LEGACY,
            Manifest.permission.WRITE_CALENDAR to PERM_KEY_CALENDAR_WRITE,
            Manifest.permission.READ_CONTACTS to PERM_KEY_CONTACTS_READ,
            Manifest.permission.WRITE_CONTACTS to PERM_KEY_CONTACTS_WRITE,
            Manifest.permission.READ_SMS to PERM_KEY_SMS_READ,
            Manifest.permission.READ_CALL_LOG to PERM_KEY_CALL_LOG_READ,
            Manifest.permission.READ_PHONE_STATE to PERM_KEY_PHONE_STATE_READ,
            Manifest.permission.READ_EXTERNAL_STORAGE to PERM_KEY_MANAGE_STORAGE,
        )
        permToKey.forEach { (perm, key) ->
            if (results.containsKey(perm) && context.hasRuntimePermission(perm)) {
                model.setAppPermissionEnabled(key, true)
            }
        }
        if (deferredSpecialQueue.isNotEmpty()) {
            pendingSpecialQueue = deferredSpecialQueue
            deferredSpecialQueue = emptyList()
        }
    }

    val groupedCatalog = remember { AppPermissionCatalog.groupBy { it.category } }

    fun itemEnabledAndStatus(item: AppPermissionCatalogItem): Triple<Boolean, String, Boolean> {
        val sysGranted = permissionStates[item.id] == true
        val locallyDisabled = snapshot.isAppPermissionLocallyDisabled(item.id)
        return when (item.id) {
            "location" -> {
                val active = coarseLocGranted && locationPrecision != LocationPrecisionMode.OFF
                val label = when {
                    locationPrecision == LocationPrecisionMode.OFF -> "已停用（系统：${context.currentLocationGrantLabel()}）"
                    fineLocGranted && locationPrecision == LocationPrecisionMode.PRECISE -> "精确位置已启用"
                    coarseLocGranted -> "大致位置已启用"
                    else -> "未授权"
                }
                Triple(active, label, true)
            }
            "calendar_read" -> {
                val active = calendarGranted && calendarLinked
                val label = when {
                    active -> "已连接并授权"
                    calendarGranted -> "已授权系统权限 · 应用内已断开"
                    else -> "未授权"
                }
                Triple(active, label, true)
            }
            PERM_KEY_NOTIFICATIONS -> {
                val label = when {
                    notificationEnabled -> "已启用"
                    notificationGranted -> "已在应用内停用"
                    else -> "未授权"
                }
                Triple(notificationEnabled, label, true)
            }
            "exact_alarm" -> Triple(
                exactAlarmGranted,
                if (exactAlarmGranted) "已授予准时调度" else "未授权（当前为近似调度）",
                true,
            )
            PERM_KEY_MICROPHONE -> {
                val label = when {
                    micEnabled -> "已启用"
                    micGranted -> "已在应用内停用"
                    else -> "未授权"
                }
                Triple(micEnabled, label, true)
            }
            PERM_KEY_CAMERA -> {
                val label = when {
                    cameraEnabled -> "已启用"
                    cameraGranted -> "已在应用内停用"
                    else -> "未授权"
                }
                Triple(cameraEnabled, label, true)
            }
            PERM_KEY_STORAGE_LEGACY -> {
                if (!legacyStorageNeeded) Triple(true, "Android 10+ 无需此权限", false)
                else {
                    val (enabled, label) = permissionItemStatus(true, legacyStorageGranted, locallyDisabled)
                    Triple(enabled, label, true)
                }
            }
            PERM_KEY_SET_ALARM -> {
                if (!sysGranted) Triple(false, "未找到系统时钟", false)
                else {
                    val (enabled, label) = permissionItemStatus(true, true, locallyDisabled)
                    Triple(enabled, label, true)
                }
            }
            else -> {
                val (enabled, label) = permissionItemStatus(true, sysGranted, locallyDisabled)
                Triple(enabled, label, true)
            }
        }
    }

    Page("应用权限", "分类一次授权 · 支持单项取消", back = { nav.popBackStack() }) {
        Panel {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("应用权限申请与使用原则", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = hc.label)
                Muted(
                    "• 全部系统权限按需经弹窗确认后才会请求。\n" +
                        "• 可按功能分类「一次授权」，也可通过每项开关随时单独停用，或一键直达系统设置收回系统级授权。\n" +
                        "• 新增敏感设备能力默认关闭，远程 API 共享需在「助手权限」逐项单独授权。",
                    small = true,
                )
            }
        }

        AppPermissionCategory.entries.forEach { category ->
            val items = groupedCatalog[category].orEmpty()
            val statesForGroup = items.map { it to itemEnabledAndStatus(it) }

            val groupSummaryState: Pair<Boolean, String> = if (category == AppPermissionCategory.LOCATION) {
                val active = coarseLocGranted && locationPrecision != LocationPrecisionMode.OFF
                active to if (fineLocGranted && locationPrecision == LocationPrecisionMode.PRECISE) {
                    "已启用精确位置"
                } else if (active) {
                    "已启用大致位置"
                } else if (locationPrecision == LocationPrecisionMode.OFF) {
                    "已在应用内关闭"
                } else {
                    "尚未授权"
                }
            } else {
                val applicable = statesForGroup.filter { it.second.third }
                val readyCount = applicable.count { it.second.first }
                (applicable.isNotEmpty() && readyCount == applicable.size) to "已就绪 $readyCount/${applicable.size} 项"
            }

            GroupedPanel {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(ContinuousRoundedShape(10.dp))
                            .background(hc.fillSecondary),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(category.icon(), null, Modifier.size(18.dp), tint = if (groupSummaryState.first) hc.brand else hc.label)
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(category.title, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = hc.label)
                        Muted(groupSummaryState.second, small = true)
                    }
                    if (groupSummaryState.first) {
                        LinkButton(
                            onClick = {
                                when (category) {
                                    AppPermissionCategory.LOCATION -> model.saveLocationPrecision(LocationPrecisionMode.OFF)
                                    AppPermissionCategory.SCHEDULE -> {
                                        model.setSystemCalendar(false) {}
                                        model.setAppPermissionEnabled(PERM_KEY_NOTIFICATIONS, false)
                                        model.setAppPermissionEnabled(PERM_KEY_CALENDAR_WRITE, false)
                                        model.setAppPermissionEnabled(PERM_KEY_SET_ALARM, false)
                                    }
                                    AppPermissionCategory.MEDIA -> {
                                        model.setAppPermissionEnabled(PERM_KEY_MICROPHONE, false)
                                        model.setAppPermissionEnabled(PERM_KEY_CAMERA, false)
                                        if (legacyStorageNeeded) model.setAppPermissionEnabled(PERM_KEY_STORAGE_LEGACY, false)
                                        model.setAppPermissionEnabled(PERM_KEY_OVERLAY_WINDOW, false)
                                    }
                                    else -> {
                                        items.forEach { item ->
                                            model.setAppPermissionEnabled(item.id, false)
                                        }
                                        if (category == AppPermissionCategory.FOCUS) {
                                            NotificationListenerAccess.setCollecting(false)
                                        }
                                    }
                                }
                                model.notify("已在应用内停用「${category.title}」相关授权")
                            },
                            contentPadding = PaddingValues(start = 8.dp, end = 0.dp, top = 4.dp, bottom = 4.dp),
                        ) { Text("停用本组", fontSize = 12.sp) }
                    } else {
                        TonalButton(
                            onClick = {
                                val missingRuntime = LinkedHashSet<String>()
                                val missingSpecial = ArrayList<String>()
                                items.forEach { item ->
                                    val runtimePerms = requiredRuntimePermissions(item.id, Build.VERSION.SDK_INT)
                                    runtimePerms.forEach { perm ->
                                        if (!context.hasRuntimePermission(perm)) {
                                            missingRuntime += perm
                                        }
                                    }
                                    val sysGranted = permissionStates[item.id] == true
                                    val isSpecialNow = item.grantKind == PermissionGrantKind.SPECIAL &&
                                        !(item.id == PERM_KEY_MANAGE_STORAGE && Build.VERSION.SDK_INT < 30)
                                    if (isSpecialNow && !sysGranted && specialSettingsIntent(context, item.id) != null) {
                                        missingSpecial += item.id
                                    }
                                    if (sysGranted) {
                                        when (item.id) {
                                            "location" -> model.saveLocationPrecision(
                                                if (fineLocGranted) LocationPrecisionMode.PRECISE else LocationPrecisionMode.COARSE,
                                            )
                                            "calendar_read" -> model.setSystemCalendar(true) {}
                                            "exact_alarm" -> Unit
                                            else -> model.setAppPermissionEnabled(item.id, true)
                                        }
                                        if (item.id == PERM_KEY_NOTIFICATION_LISTENER) {
                                            NotificationListenerAccess.setCollecting(true)
                                        }
                                    }
                                }
                                if (missingRuntime.isEmpty() && missingSpecial.isEmpty()) {
                                    model.notify("已恢复「${category.title}」本组授权")
                                } else if (missingRuntime.isNotEmpty()) {
                                    pendingGroupModal = Triple(category, missingRuntime.toList(), missingSpecial)
                                } else {
                                    pendingSpecialQueue = missingSpecial
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        ) {
                            Text("一次授权", fontSize = 12.sp, maxLines = 1)
                        }
                    }
                }

                items.forEach { item ->
                    HcInsetDivider()
                    val (checked, statusLabel, switchEnabled) = itemEnabledAndStatus(item)
                    val statusColor = if (checked && switchEnabled) hc.success else hc.secondaryLabel

                    val extraAction: Pair<String, () -> Unit>? = when (item.id) {
                        "location" -> "天气与位置设置" to { showWeatherDialog = true }
                        "calendar_read" -> "系统日历连接" to { nav.navigate(SYSTEM_CALENDAR_ROUTE) }
                        "exact_alarm", PERM_KEY_NOTIFICATIONS -> "提醒设置" to { nav.navigate("reminder-settings") }
                        PERM_KEY_CALENDAR_WRITE -> "系统日历" to { nav.navigate(SYSTEM_CALENDAR_ROUTE) }
                        PERM_KEY_CONTACTS_READ, PERM_KEY_CONTACTS_WRITE -> "查看联系人" to { nav.navigate("device-data/contacts") }
                        PERM_KEY_SMS_READ -> "查看短信" to { nav.navigate("device-data/sms") }
                        PERM_KEY_CALL_LOG_READ -> "查看通话" to { nav.navigate("device-data/calls") }
                        PERM_KEY_PHONE_STATE_READ -> "设备状态" to { nav.navigate("device-data/phone") }
                        PERM_KEY_NOTIFICATION_LISTENER -> "查看通知" to { nav.navigate("device-data/notifications") }
                        PERM_KEY_USAGE_STATS -> "屏幕时长" to { nav.navigate("device-data/usage") }
                        PERM_KEY_MANAGE_STORAGE -> "浏览文件" to { nav.navigate("device-data/files") }
                        PERM_KEY_MICROPHONE, PERM_KEY_OVERLAY_WINDOW -> "录音笔记" to { nav.navigate(AUDIO_JOURNAL_ROUTE) }
                        PERM_KEY_DND_POLICY -> {
                            val dndOn = DndAccess.isDndOn(context)
                            (if (dndOn) "关闭勿扰" else "开启勿扰") to {
                                when {
                                    !DndAccess.granted(context) -> {
                                        pendingSpecialSingle = PERM_KEY_DND_POLICY to AppPermissionModals.dndAccess()
                                    }
                                    snapshot.isAppPermissionLocallyDisabled(PERM_KEY_DND_POLICY) -> {
                                        pendingReEnableLocal = item to { pendingDndConfirm = !dndOn }
                                    }
                                    else -> pendingDndConfirm = !dndOn
                                }
                            }
                        }
                        PERM_KEY_SET_ALARM -> "设个闹钟" to {
                            val triggerAlarmPicker = {
                                if (!SystemClockActions.isAvailable(context)) {
                                    model.notify("未找到可用的系统时钟应用")
                                } else {
                                    val now = LocalTime.now().plusMinutes(30)
                                    TimePickerDialog(
                                        context,
                                        { _, h, m -> pendingAlarmConfirm = h to m },
                                        now.hour,
                                        now.minute,
                                        true,
                                    ).show()
                                }
                            }
                            if (snapshot.isAppPermissionLocallyDisabled(PERM_KEY_SET_ALARM)) {
                                pendingReEnableLocal = item to triggerAlarmPicker
                            } else {
                                triggerAlarmPicker()
                            }
                        }
                        PERM_KEY_INSTALL_PACKAGES -> "选择 APK 安装" to {
                            when {
                                !InstallPackagesAccess.granted(context) -> {
                                    pendingSpecialSingle = PERM_KEY_INSTALL_PACKAGES to AppPermissionModals.installPackages()
                                }
                                snapshot.isAppPermissionLocallyDisabled(PERM_KEY_INSTALL_PACKAGES) -> {
                                    pendingReEnableLocal = item to {
                                        apkPicker.launch(arrayOf("application/vnd.android.package-archive"))
                                    }
                                }
                                else -> apkPicker.launch(arrayOf("application/vnd.android.package-archive"))
                            }
                        }
                        else -> null
                    }

                    ActivePermissionRow(
                        item = item,
                        checked = checked,
                        statusLabel = statusLabel,
                        statusColor = statusColor,
                        switchEnabled = switchEnabled,
                        onToggle = { next ->
                            when (item.id) {
                                "location" -> {
                                    if (!next) {
                                        model.saveLocationPrecision(LocationPrecisionMode.OFF)
                                    } else if (coarseLocGranted) {
                                        model.saveLocationPrecision(
                                            if (fineLocGranted) LocationPrecisionMode.PRECISE else LocationPrecisionMode.COARSE,
                                        )
                                    } else {
                                        pendingSingleModal = AppPermissionModals.weatherLocation(precise = true) to
                                            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
                                    }
                                }
                                "calendar_read" -> {
                                    if (!next) {
                                        model.setSystemCalendar(false) {}
                                    } else if (calendarGranted) {
                                        model.setSystemCalendar(true) {}
                                    } else {
                                        pendingSingleModal = AppPermissionModals.calendarRead(forSettings = false) to
                                            arrayOf(Manifest.permission.READ_CALENDAR)
                                    }
                                }
                                PERM_KEY_NOTIFICATIONS -> {
                                    if (!next) {
                                        model.setAppPermissionEnabled(PERM_KEY_NOTIFICATIONS, false)
                                    } else if (notificationGranted) {
                                        model.setAppPermissionEnabled(PERM_KEY_NOTIFICATIONS, true)
                                    } else if (Build.VERSION.SDK_INT >= 33) {
                                        pendingSingleModal = AppPermissionModals.notifications(forSettings = false) to
                                            arrayOf(Manifest.permission.POST_NOTIFICATIONS)
                                    }
                                }
                                "exact_alarm" -> nav.navigate("reminder-settings")
                                PERM_KEY_MICROPHONE -> {
                                    if (!next) {
                                        model.setAppPermissionEnabled(PERM_KEY_MICROPHONE, false)
                                    } else if (micGranted) {
                                        model.setAppPermissionEnabled(PERM_KEY_MICROPHONE, true)
                                    } else {
                                        pendingSingleModal = AppPermissionModals.microphone(forSettings = false) to
                                            arrayOf(Manifest.permission.RECORD_AUDIO)
                                    }
                                }
                                PERM_KEY_CAMERA -> {
                                    if (!next) {
                                        model.setAppPermissionEnabled(PERM_KEY_CAMERA, false)
                                    } else if (cameraGranted) {
                                        model.setAppPermissionEnabled(PERM_KEY_CAMERA, true)
                                    } else {
                                        pendingSingleModal = AppPermissionModals.camera(forSettings = false) to
                                            arrayOf(Manifest.permission.CAMERA)
                                    }
                                }
                                PERM_KEY_STORAGE_LEGACY -> {
                                    if (!next) {
                                        model.setAppPermissionEnabled(PERM_KEY_STORAGE_LEGACY, false)
                                    } else if (legacyStorageGranted) {
                                        model.setAppPermissionEnabled(PERM_KEY_STORAGE_LEGACY, true)
                                    } else {
                                        pendingSingleModal = AppPermissionModals.galleryStorageWrite() to
                                            arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                                    }
                                }
                                else -> {
                                    val sysGranted = permissionStates[item.id] == true
                                    if (!next) {
                                        model.setAppPermissionEnabled(item.id, false)
                                        if (item.id == PERM_KEY_NOTIFICATION_LISTENER) {
                                            NotificationListenerAccess.setCollecting(false)
                                        }
                                    } else if (sysGranted) {
                                        model.setAppPermissionEnabled(item.id, true)
                                        if (item.id == PERM_KEY_NOTIFICATION_LISTENER) {
                                            NotificationListenerAccess.setCollecting(true)
                                        }
                                    } else {
                                        val runtimePerms = requiredRuntimePermissions(item.id, Build.VERSION.SDK_INT)
                                        val modal = singleModalSpecFor(item.id, forSettings = false)
                                        if (runtimePerms.isNotEmpty() && modal != null) {
                                            pendingSingleModal = modal to runtimePerms.toTypedArray()
                                        } else if (modal != null) {
                                            pendingSpecialSingle = item.id to modal
                                        }
                                    }
                                }
                            }
                        },
                        onSystemManage = {
                            if (item.id == "exact_alarm") {
                                nav.navigate("reminder-settings")
                            } else {
                                val special = specialSettingsIntent(context, item.id)
                                if (special != null) {
                                    runCatching { context.startActivity(special) }.onFailure { openSystemAppSettings() }
                                } else {
                                    pendingRevokeGuide = item.title to true
                                }
                            }
                        },
                        extraActionLabel = extraAction?.first,
                        onExtraAction = extraAction?.second,
                    )

                    if (item.id == "location") {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            HcSegmentedControl(
                                labels = LocationPrecisionMode.entries.map { it.label },
                                selected = locationPrecision.label,
                                onSelect = { label ->
                                    val picked = LocationPrecisionMode.entries.first { it.label == label }
                                    when (picked) {
                                        LocationPrecisionMode.OFF -> model.saveLocationPrecision(LocationPrecisionMode.OFF)
                                        LocationPrecisionMode.COARSE -> {
                                            model.saveLocationPrecision(LocationPrecisionMode.COARSE)
                                            if (!coarseLocGranted) {
                                                pendingSingleModal = AppPermissionModals.weatherLocation(precise = false) to
                                                    arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION)
                                            }
                                        }
                                        LocationPrecisionMode.PRECISE -> {
                                            if (fineLocGranted) {
                                                model.saveLocationPrecision(LocationPrecisionMode.PRECISE)
                                            } else {
                                                pendingSingleModal = AppPermissionModals.weatherLocation(precise = true) to
                                                    arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
                                            }
                                        }
                                    }
                                },
                            )
                            Muted(locationPrecision.summary, small = true)
                        }
                    }
                }
            }
        }
    }

    pendingGroupModal?.let { (category, missingPerms, missingSpecial) ->
        val labels = AppPermissionCatalog
            .filter { it.category == category }
            .map { it.title }
        PermissionModalDialog(
            spec = AppPermissionModals.permissionGroupBatch(
                groupTitle = category.title,
                permissionLabels = labels,
                summary = category.detail,
                privacyNote = "授权仅作用于本组功能；完成后你仍可随时在下方逐项关闭或到系统设置单独撤销。",
            ),
            onConfirm = {
                pendingGroupModal = null
                if (missingPerms.isNotEmpty()) {
                    deferredSpecialQueue = missingSpecial
                    multiLauncher.launch(missingPerms.toTypedArray())
                } else if (missingSpecial.isNotEmpty()) {
                    pendingSpecialQueue = missingSpecial
                }
            },
            onDismiss = { pendingGroupModal = null },
        )
    }

    val currentSpecialId = pendingSpecialQueue.firstOrNull()
    if (pendingGroupModal == null && currentSpecialId != null) {
        val spec = singleModalSpecFor(currentSpecialId, forSettings = false)
        if (spec == null) {
            pendingSpecialQueue = pendingSpecialQueue.drop(1)
        } else {
            PermissionModalDialog(
                spec = spec.copy(dismissLabel = if (pendingSpecialQueue.size > 1) "跳过此项" else spec.dismissLabel),
                onConfirm = {
                    pendingSpecialQueue = pendingSpecialQueue.drop(1)
                    pendingEnableAfterResume = pendingEnableAfterResume + currentSpecialId
                    val target = specialSettingsIntent(context, currentSpecialId)
                    if (target != null) {
                        runCatching { context.startActivity(target) }.onFailure { openSystemAppSettings() }
                    } else {
                        openSystemAppSettings()
                    }
                },
                onDismiss = { pendingSpecialQueue = pendingSpecialQueue.drop(1) },
            )
        }
    }

    pendingSpecialSingle?.let { (itemId, spec) ->
        PermissionModalDialog(
            spec = spec,
            onConfirm = {
                pendingSpecialSingle = null
                pendingEnableAfterResume = pendingEnableAfterResume + itemId
                val target = specialSettingsIntent(context, itemId)
                if (target != null) {
                    runCatching { context.startActivity(target) }.onFailure { openSystemAppSettings() }
                } else {
                    openSystemAppSettings()
                }
            },
            onDismiss = { pendingSpecialSingle = null },
        )
    }

    pendingReEnableLocal?.let { (item, afterEnable) ->
        PermissionModalDialog(
            spec = AppPermissionModals.appPermissionLocallyDisabled(item.title, item.usageScene),
            onConfirm = {
                pendingReEnableLocal = null
                model.setAppPermissionEnabled(item.id, true)
                afterEnable()
            },
            onDismiss = { pendingReEnableLocal = null },
        )
    }

    pendingSingleModal?.let { (spec, perms) ->
        PermissionModalDialog(
            spec = spec,
            onConfirm = {
                pendingSingleModal = null
                multiLauncher.launch(perms)
            },
            onDismiss = { pendingSingleModal = null },
        )
    }

    pendingRevokeGuide?.let { (title, hasLocal) ->
        PermissionModalDialog(
            spec = AppPermissionModals.revokePermissionGuide(title, hasLocal),
            onConfirm = {
                pendingRevokeGuide = null
                openSystemAppSettings()
            },
            onDismiss = { pendingRevokeGuide = null },
        )
    }

    pendingDndConfirm?.let { enableDnd ->
        PermissionModalDialog(
            spec = AppPermissionModals.dndToggleConfirm(enableDnd),
            onConfirm = {
                pendingDndConfirm = null
                DndAccess.setDnd(context, enableDnd, snapshot)
                    .onSuccess {
                        resumeTick++
                        model.notify(if (enableDnd) "已开启系统勿扰模式" else "已关闭系统勿扰模式")
                    }
                    .onFailure { model.notify(it.message ?: "切换勿扰模式失败") }
            },
            onDismiss = { pendingDndConfirm = null },
        )
    }

    pendingAlarmConfirm?.let { (h, m) ->
        val timeText = String.format(Locale.ROOT, "%02d:%02d", h, m)
        PermissionModalDialog(
            spec = AppPermissionModals.setAlarmConfirm(timeText, "时弦闹钟"),
            onConfirm = {
                pendingAlarmConfirm = null
                SystemClockActions.setAlarm(context, h, m, "时弦闹钟", snapshot)
                    .onSuccess { model.notify("已调起系统时钟设置 $timeText 闹钟") }
                    .onFailure { model.notify(it.message ?: "无法调起系统时钟") }
            },
            onDismiss = { pendingAlarmConfirm = null },
        )
    }

    pendingApkInstall?.let { (uri, name) ->
        PermissionModalDialog(
            spec = AppPermissionModals.installApkConfirm(name),
            onConfirm = {
                pendingApkInstall = null
                InstallPackagesAccess.installFromUri(context, uri, snapshot)
                    .onFailure { model.notify(it.message ?: "无法调起系统安装器") }
            },
            onDismiss = { pendingApkInstall = null },
        )
    }

    if (showWeatherDialog) {
        CalendarWeatherSettingsDialog(
            snapshot = snapshot,
            model = model,
            onDismiss = { showWeatherDialog = false },
        )
    }
}

@Composable
private fun ActivePermissionRow(
    item: AppPermissionCatalogItem,
    checked: Boolean,
    statusLabel: String,
    statusColor: Color,
    switchEnabled: Boolean,
    onToggle: (Boolean) -> Unit,
    onSystemManage: () -> Unit,
    extraActionLabel: String?,
    onExtraAction: (() -> Unit)?,
) {
    val hc = hcColors
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(item.title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = hc.label)
                Text(
                    text = item.manifestPermissions.joinToString(" / "),
                    fontSize = 10.5.sp,
                    fontFamily = FontFamily.Monospace,
                    color = hc.tertiaryLabel,
                )
            }
            HcSwitch(
                checked = checked,
                onCheckedChange = if (switchEnabled) onToggle else null,
                enabled = switchEnabled,
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(Modifier.size(6.dp).clip(CircleShape).background(statusColor))
            Text(statusLabel, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = statusColor)
        }
        Muted("${item.summary} · ${item.usageScene}", small = true)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LinkButton(
                onClick = onSystemManage,
                contentPadding = PaddingValues(start = 0.dp, end = 8.dp, top = 2.dp, bottom = 2.dp),
            ) {
                Text("系统权限设置", fontSize = 12.sp)
            }
            if (extraActionLabel != null && onExtraAction != null) {
                LinkButton(
                    onClick = onExtraAction,
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text(extraActionLabel, fontSize = 12.sp)
                }
            }
        }
    }
}
