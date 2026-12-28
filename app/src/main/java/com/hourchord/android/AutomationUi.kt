package com.hourchord.android

import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

private val localTime = DateTimeFormatter.ofPattern("HH:mm")
private val weekday = DateTimeFormatter.ofPattern("EEEE", Locale.SIMPLIFIED_CHINESE)

fun NavController.editAutomation(id: String? = null, template: AutomationTemplate? = null) =
    navigate("automation/${id ?: "new"}" + (template?.let { "?template=${it.name}" } ?: "")) { launchSingleTop = true }

fun NavController.openAutomationRun(id: String) = navigate("automation-run/${Uri.encode(id)}") { launchSingleTop = true }

@Composable
fun AutomationsScreen(snapshot: Snapshot, nav: NavController) {
    val rules = snapshot[Kind.AUTOMATION].mapNotNull(AutomationRule::from)
    val pending = snapshot.automationsDueOrNext(System.currentTimeMillis()).associateBy { it.rule.item.id }
    val recorded = snapshot[Kind.AUTOMATION_RUN].filter { it.day.isNotEmpty() }.groupBy { it.parent }
    Page("定时任务", back = { nav.popBackStack() }, trailing = {
        ActionIcon(onClick = { nav.editAutomation() }) { Icon(AppIcons.Add, "新建定时任务") }
    }) {
        Panel { MenuRow(AppIcons.History, "执行历史", "${snapshot[Kind.AUTOMATION_RUN].size} 次本机运行") { nav.navigate("automation-history") } }
        SectionTitle("我的定时任务")
        if (rules.isEmpty()) Empty(AppIcons.Schedule, "还没有定时任务", "选择一个模板，设定首次运行时间与重复频率。")
        rules.forEach { rule ->
            val next = pending[rule.item.id]
            val status = when {
                !rule.item.flag -> "已暂停"
                next != null -> "下次 · ${formatReminderTime(next.slot.toString())}"
                recorded[rule.item.id].orEmpty().any { it.day == rule.first.toString() } -> "已执行"
                else -> "已过期"
            }
            Panel { MenuRow(AppIcons.Schedule, rule.item.title, "${cadenceLabel(rule.cadence, rule.first)} · $status") { nav.editAutomation(rule.item.id) } }
        }
        SectionTitle("任务模板")
        Panel {
            AutomationTemplate.entries.forEach { template ->
                MenuRow(AppIcons.AutoAwesome, template.label, template.detail) { nav.editAutomation(template = template) }
            }
        }
    }
}

@Composable
fun AutomationEditor(item: Entry?, preset: AutomationTemplate?, snapshot: Snapshot, model: WorkbenchModel, nav: NavController) {
    val saved = item?.let(AutomationRule::from)
    val suggested = saved?.template ?: preset ?: AutomationTemplate.BRIEF
    val first = remember(item?.id) { saved?.first ?: LocalDateTime.now().plusHours(1).withMinute(0).withSecond(0).withNano(0) }
    val id = rememberSaveable(item?.id) { item?.id ?: java.util.UUID.randomUUID().toString() }
    var title by rememberSaveable(id) { mutableStateOf(item?.title ?: suggested.label) }
    var template by rememberSaveable(id) { mutableStateOf(suggested) }
    var cadence by rememberSaveable(id) { mutableStateOf(saved?.cadence ?: suggested.cadence) }
    var date by rememberSaveable(id) { mutableStateOf(first.toLocalDate().toString()) }
    var time by rememberSaveable(id) { mutableStateOf(first.format(localTime)) }
    var active by rememberSaveable(id) { mutableStateOf(item?.flag ?: true) }
    var sendNotice by rememberSaveable(id) { mutableStateOf(saved?.notifyWhenDone ?: false) }
    var customMessage by rememberSaveable(id) { mutableStateOf(saved?.customMessage.orEmpty()) }
    var expanded by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val scheduledAt = LocalDate.parse(date).atTime(LocalTime.parse(time))
    val draft = (item ?: Entry(Kind.AUTOMATION, "", id = id)).copy(title = title.trim(), tag = template.name, body = cadence.name,
        day = scheduledAt.toString(), parent = if (template == AutomationTemplate.CUSTOM) customMessage.trim() else "",
        flag = active, reminder = if (sendNotice) "notify" else "")
    val pastSingle = cadence == AutomationCadence.ONCE && active && scheduledAt <= LocalDateTime.now() &&
        (saved == null || saved.first != scheduledAt || saved.cadence != cadence || saved.template != template || !saved.item.flag)
    val changed = item != draft
    val save: () -> Unit = {
        val editor = nav.currentBackStackEntry
        busy = true
        model.saveAutomation(draft) { success ->
            busy = false
            if (success && nav.currentBackStackEntry == editor) nav.popBackStack()
        }
    }
    Page(if (item == null) "新建定时任务" else "定时任务详情", back = { nav.popBackStack() }, trailing = {
        if (item != null) ActionIcon(onClick = { deleting = true }, enabled = !busy) { Icon(AppIcons.DeleteOutline, "删除定时任务") }
        LinkButton(onClick = save, enabled = title.isNotBlank() &&
            (template != AutomationTemplate.CUSTOM || customMessage.isNotBlank()) && !busy && !pastSingle) { Text("保存") }
    }) {
        OutlinedTextField(title, { title = it.take(120) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("名称") })
        Panel {
            SectionTitle("运行内容")
            Box {
                OutlineButton(onClick = { expanded = true }) { Text(template.label) }
                DropdownMenu(expanded, { expanded = false }) {
                    AutomationTemplate.entries.forEach { option ->
                        DropdownMenuItem(text = { Text(option.label) }, onClick = {
                            if (title == template.label) title = option.label
                            if (item == null && cadence == template.cadence) cadence = option.cadence
                            template = option
                            expanded = false
                        })
                    }
                }
            }
            Muted(template.detail)
            if (template == AutomationTemplate.CUSTOM) {
                OutlinedTextField(
                    value = customMessage,
                    onValueChange = { customMessage = it.take(500) },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2,
                    maxLines = 4,
                    label = { Text("提醒文案") },
                    placeholder = { Text("例如：记得喝水，起来活动一下") },
                )
                Muted("文案保存在本机执行结果中；系统通知不会展示事项标题。", small = true)
            }
        }
        Panel {
            SectionTitle("运行时间")
            ScrollChips(AutomationCadence.entries.map { it.label }, cadence.label) { label ->
                cadence = AutomationCadence.entries.first { it.label == label }
            }
            DateButton(LocalDate.parse(date)) { date = it.toString() }
            TimeButton(time, { time = it }, clearLabel = null)
            if (pastSingle) Text("请为仅一次的任务选择未来时间。", color = MaterialTheme.colorScheme.error)
            else Muted("${cadenceLabel(cadence, scheduledAt)} ${scheduledAt.format(localTime)} · 首次 ${formatReminderTime(scheduledAt.toString())}", small = true)
        }
        Panel {
            AutomationSwitch("启用定时执行", "暂停后仍可手动运行。", active) { active = it }
            HcInsetDivider()
            AutomationSwitch("完成时通知", "系统通知使用通用提示，结果可在应用内查看。", sendNotice) { sendNotice = it }
            if (sendNotice) LinkButton(onClick = { nav.navigate("reminder-settings") }) { Text("提醒权限") }
        }
        if (item != null) Panel {
            SectionTitle("执行")
            OutlineButton(onClick = {
                val editor = nav.currentBackStackEntry
                busy = true
                model.runAutomation(item.id) { run ->
                    busy = false
                    if (run != null && nav.currentBackStackEntry == editor) nav.openAutomationRun(run.id)
                }
            }, enabled = !busy && !changed) { Text("立即运行") }
            if (changed) Muted("先保存修改，然后可以立即运行。", small = true)
            val latest = snapshot[Kind.AUTOMATION_RUN].firstOrNull { it.parent == item.id }
            if (latest != null) MenuRow(AppIcons.History, "最近一次运行", formatTime(latest.createdAt)) { nav.openAutomationRun(latest.id) }
        }
    }
    if (deleting && item != null) ConfirmDelete(item, { deleting = false }) {
        model.delete(item)
        deleting = false
        nav.popBackStack()
    }
}

@Composable
private fun AutomationSwitch(label: String, detail: String, checked: Boolean, select: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(checked, role = Role.Switch, onValueChange = select).padding(vertical = 6.dp)
        .semantics { contentDescription = label }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text(label, fontWeight = FontWeight.SemiBold)
            Muted(detail, small = true)
        }
        HcSwitch(checked = checked, onCheckedChange = null)
    }
}

private fun cadenceLabel(cadence: AutomationCadence, first: LocalDateTime) =
    if (cadence == AutomationCadence.WEEKLY) "每${first.format(weekday).replace("星期", "周")}" else cadence.label

@Composable
fun AutomationHistoryScreen(snapshot: Snapshot, nav: NavController) {
    val runs = snapshot[Kind.AUTOMATION_RUN]
    ListPage("执行历史", back = { nav.popBackStack() }) {
        if (runs.isEmpty()) item { Empty(AppIcons.History, "还没有执行记录", "定时运行后，结果会保存在这里。") }
        items(runs, key = { it.id }) { item ->
            Panel { MenuRow(AppIcons.History, item.title, runMetadata(item)) { nav.openAutomationRun(item.id) } }
        }
    }
}

@Composable
fun AutomationRunScreen(run: Entry?, snapshot: Snapshot, nav: NavController) {
    Page("执行结果", back = { nav.popBackStack() }) {
        if (run == null) Empty(AppIcons.History, "这条结果已不可用", "可返回执行历史查看其他记录。")
        else Panel {
            SectionTitle(run.title)
            Muted(runMetadata(run))
            if (run.day.isNotEmpty()) Muted("计划时间 · ${formatReminderTime(run.day)}", small = true)
            HcInsetDivider()
            Text(run.body, style = MaterialTheme.typography.bodyLarge)
            snapshot.find("brief:${run.id}")?.takeIf { it.kind == Kind.BRIEF }?.let { report ->
                MenuRow(AppIcons.Description, "打开简报记录") { nav.openBriefReport(report.id) }
            }
        }
    }
}

private fun runMetadata(run: Entry): String {
    val source = if (run.day.isEmpty()) "手动运行" else "定时运行"
    val status = if (run.tag == "success") "已完成" else "未完成"
    return "$source · $status · ${formatTime(run.createdAt)}"
}
