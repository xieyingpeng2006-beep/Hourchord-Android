package com.hourchord.android

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.navigation.NavController
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

private val reminderTimeFormat = DateTimeFormatter.ofPattern("M月d日 HH:mm")

fun formatReminderTime(value: String): String = LocalDateTime.parse(value).format(reminderTimeFormat)

private enum class ReminderPermissionModal {
    NOTIFICATION_REQUEST,
    NOTIFICATION_SETTINGS,
    EXACT_ALARM_SETTINGS,
}

@Composable
fun ReminderEditor(item: Entry, enabled: Boolean, change: (String) -> Unit, openSettings: () -> Unit) {
    val context = LocalContext.current
    var expanded by remember { mutableStateOf(false) }
    var showNoticePermissionModal by remember { mutableStateOf(false) }
    val event = item.kind == Kind.EVENT
    val plan = reminderPlan(item)
    Panel {
        SectionTitle("本机提醒")
        when {
            item.day.isEmpty() -> Muted("选择日期后可以设置提醒。")
            event && item.tag.isEmpty() -> Muted("选择日程开始时间后可以设置提前提醒。")
            event -> Box {
                OutlineButton(onClick = { expanded = true }, enabled = enabled) {
                    Text(reminderLabel(item) ?: "不提醒")
                }
                DropdownMenu(expanded, { expanded = false }) {
                    DropdownMenuItem(text = { Text("不提醒") }, onClick = { change(""); expanded = false })
                    reminderLeads.forEach { minutes ->
                        val value = minutes.toString()
                        DropdownMenuItem(text = { Text(checkNotNull(reminderLabel(item.copy(reminder = value)))) }, onClick = {
                            change(value); expanded = false
                        })
                    }
                }
            }
            item.kind == Kind.TODO -> {
                val lead = todoReminderLead(item.reminder)
                val details = item.todoDetails()
                val isRange = details.hasTimeRange
                TimeButton(item.reminder.takeIf { lead == null }.orEmpty(), change,
                    emptyLabel = "指定提醒时间", clearLabel = "不提醒", enabled = enabled)
                if (details.cleanDueTime.isNotEmpty()) Box {
                    OutlineButton(onClick = { expanded = true }, enabled = enabled) {
                        Text(lead?.let { todoReminderLeadLabel(it, isRange) } ?: if (isRange) "相对开始时间" else "相对截止时间")
                    }
                    DropdownMenu(expanded, { expanded = false }) {
                        DropdownMenuItem(text = { Text("不提醒") }, onClick = { change(""); expanded = false })
                        reminderLeads.forEach { minutes ->
                            DropdownMenuItem(text = { Text(todoReminderLeadLabel(minutes, isRange)) }, onClick = {
                                change("due:$minutes")
                                expanded = false
                            })
                        }
                    }
                }
            }
            else -> TimeButton(item.reminder, change, emptyLabel = "选择提醒时间", clearLabel = "不提醒", enabled = enabled)
        }
        if (plan != null) {
            if (plan.atMillis > System.currentTimeMillis()) Muted("提醒时间 · ${formatReminderTime(plan.localTime.toString())}", small = true)
            else Muted("这个提醒时间已过。", small = true)
        } else if (item.reminder.isNotEmpty() && item.day.isNotEmpty() && !event) {
            Muted("完成、取消或暂停的事项不再推送提醒。", small = true)
        }
        if (!context.notificationsAvailable()) {
            LinkButton(
                onClick = { showNoticePermissionModal = true },
                contentPadding = PaddingValues(start = 0.dp, end = 8.dp, top = 2.dp, bottom = 2.dp),
            ) { Text("开启系统通知权限") }
        }
    }
    if (showNoticePermissionModal) {
        PermissionModalDialog(
            spec = AppPermissionModals.notifications(forSettings = true),
            onConfirm = {
                showNoticePermissionModal = false
                openSettings()
            },
            onDismiss = { showNoticePermissionModal = false },
        )
    }
}

@Composable
fun ReminderSettingsScreen(snapshot: Snapshot, model: WorkbenchModel, nav: NavController) {
    val context = LocalContext.current
    var permission by remember { mutableStateOf(context.notificationsAvailable()) }
    var exact by remember { mutableStateOf(context.exactAlarmsAvailable()) }
    var activeModal by remember { mutableStateOf<ReminderPermissionModal?>(null) }

    val openSystemNotificationSettings = {
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        runCatching { context.startActivity(intent) }.onFailure { model.notify("无法打开系统通知设置") }
        Unit
    }
    val openExactAlarmSettings = {
        if (Build.VERSION.SDK_INT >= 31) {
            val intent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${context.packageName}"))
            runCatching { context.startActivity(intent) }.onFailure { model.notify("无法打开系统提醒权限设置") }
        }
        Unit
    }
    val permissionRequest = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permission = context.notificationsAvailable()
        model.refreshReminders()
        if (!granted && !permission) {
            activeModal = ReminderPermissionModal.NOTIFICATION_SETTINGS
        }
    }
    LifecycleResumeEffect(Unit) {
        permission = context.notificationsAvailable()
        exact = context.exactAlarmsAvailable()
        onPauseOrDispose { }
    }
    val enabled = snapshot.option("system_reminders") != "off"
    Page("提醒设置", back = { nav.popBackStack() }) {
        Panel {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Glyph(AppIcons.NotificationsActive)
                Column(Modifier.weight(1f)) {
                    Text("系统提醒", fontWeight = FontWeight.SemiBold)
                    Muted("提醒保存在应用内。开启系统提醒后，到点也可收到系统通知。", small = true)
                }
                HcSwitch(
                    checked = enabled,
                    onCheckedChange = { value ->
                        if (!value || permission) {
                            model.setting("system_reminders", if (value) "on" else "off")
                        } else {
                            activeModal = if (Build.VERSION.SDK_INT >= 33) ReminderPermissionModal.NOTIFICATION_REQUEST
                            else ReminderPermissionModal.NOTIFICATION_SETTINGS
                        }
                    },
                )
            }
            if (enabled && !permission) {
                Muted("系统通知当前未授权。")
                if (Build.VERSION.SDK_INT >= 33) {
                    OutlineButton(onClick = { activeModal = ReminderPermissionModal.NOTIFICATION_REQUEST }) { Text("允许通知") }
                }
                LinkButton(
                    onClick = { activeModal = ReminderPermissionModal.NOTIFICATION_SETTINGS },
                    contentPadding = PaddingValues(start = 0.dp, end = 8.dp, top = 2.dp, bottom = 2.dp),
                ) { Text("打开系统通知设置") }
            }
        }
        Panel {
            SectionTitle(if (exact) "准时提醒已可用" else "准时提醒")
            Muted(if (exact) "本机提醒会按你设置的时间安排。系统省电策略可能影响送达。"
                else "授予闹钟和提醒权限后可准时安排。当前使用系统安排的近似时间。")
            if (!exact && Build.VERSION.SDK_INT >= 31) {
                LinkButton(
                    onClick = { activeModal = ReminderPermissionModal.EXACT_ALARM_SETTINGS },
                    contentPadding = PaddingValues(start = 0.dp, end = 8.dp, top = 2.dp, bottom = 2.dp),
                ) { Text("允许准时提醒") }
            }
        }
    }

    when (activeModal) {
        ReminderPermissionModal.NOTIFICATION_REQUEST -> PermissionModalDialog(
            spec = AppPermissionModals.notifications(forSettings = false),
            onConfirm = {
                activeModal = null
                model.setting("system_reminders", "on")
                if (Build.VERSION.SDK_INT >= 33) permissionRequest.launch(Manifest.permission.POST_NOTIFICATIONS)
                else openSystemNotificationSettings()
            },
            onDismiss = { activeModal = null },
        )
        ReminderPermissionModal.NOTIFICATION_SETTINGS -> PermissionModalDialog(
            spec = AppPermissionModals.notifications(forSettings = true),
            onConfirm = {
                activeModal = null
                model.setting("system_reminders", "on")
                openSystemNotificationSettings()
            },
            onDismiss = { activeModal = null },
        )
        ReminderPermissionModal.EXACT_ALARM_SETTINGS -> PermissionModalDialog(
            spec = AppPermissionModals.exactAlarm(),
            onConfirm = {
                activeModal = null
                openExactAlarmSettings()
            },
            onDismiss = { activeModal = null },
        )
        null -> Unit
    }
}
