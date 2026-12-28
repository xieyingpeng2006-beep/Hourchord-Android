package com.hourchord.android

import android.net.Uri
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
import androidx.navigation.NavController
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

private val briefItemDayFormat = DateTimeFormatter.ofPattern("M月d日", Locale.SIMPLIFIED_CHINESE)

fun NavController.openBriefReport(id: String) = navigate("brief-report/${Uri.encode(id)}") { launchSingleTop = true }

private fun Snapshot.briefSource(report: Entry): String {
    val run = find(report.parent)
    return when {
        report.parent.isEmpty() -> "手动保存"
        run?.day?.isNotEmpty() == true -> "自动生成"
        else -> "任务手动运行"
    }
}

@Composable
fun BriefHistoryScreen(snapshot: Snapshot, nav: NavController) {
    val today = remember { LocalDate.now() }
    var selected by rememberSaveable { mutableStateOf("全部") }
    var dateRangeName by rememberSaveable { mutableStateOf(BriefDateRange.ALL.name) }
    var customDayText by rememberSaveable { mutableStateOf(today.toString()) }
    val dateRange = BriefDateRange.entries.firstOrNull { it.name == dateRangeName } ?: BriefDateRange.ALL
    val customDay = remember(customDayText) { runCatching { LocalDate.parse(customDayText) }.getOrNull() }
    val briefings = snapshot[Kind.BRIEF]
    val visible = remember(briefings, selected, dateRange, customDay, today) {
        filterBriefings(briefings, selected, dateRange, customDay, today)
    }
    val hasActiveFilter = selected != "全部" || dateRange != BriefDateRange.ALL

    ListPage("简报历史", back = { nav.popBackStack() }) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ScrollChips(listOf("全部") + BriefPeriod.entries.map { it.label }, selected) { selected = it }
                ScrollChips(BriefDateRange.entries.map { it.label }, dateRange.label) { label ->
                    val picked = BriefDateRange.entries.first { it.label == label }
                    dateRangeName = picked.name
                }
                if (dateRange == BriefDateRange.CUSTOM) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(Modifier.weight(1f)) {
                            DateButton(customDay, onChange = { customDayText = it.toString() })
                        }
                        LinkButton(onClick = { dateRangeName = BriefDateRange.ALL.name }) { Text("清除日期") }
                    }
                }
                if (briefings.isNotEmpty()) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Muted("共 ${visible.size} 份简报", small = true)
                        if (hasActiveFilter) {
                            LinkButton(onClick = {
                                selected = "全部"
                                dateRangeName = BriefDateRange.ALL.name
                            }) { Text("重置筛选") }
                        }
                    }
                }
            }
        }
        if (visible.isEmpty()) item {
            if (briefings.isEmpty()) {
                Empty(
                    AppIcons.History,
                    "还没有保存的简报",
                    "可手动保存早晚简报，也可用定时任务生成。",
                )
            } else {
                Empty(
                    AppIcons.FilterListOff,
                    "当前筛选下暂无简报",
                    "可切换早晚类型或日期范围查看其他已保存简报。",
                    "重置筛选",
                ) {
                    selected = "全部"
                    dateRangeName = BriefDateRange.ALL.name
                }
            }
        }
        items(visible, key = { it.id }) { report ->
            Panel {
                MenuRow(AppIcons.Description, report.briefLabel(),
                    "${snapshot.briefSource(report)} · ${formatTime(report.createdAt)}") { nav.openBriefReport(report.id) }
            }
        }
    }
}

@Composable
fun BriefReportScreen(report: Entry?, snapshot: Snapshot, model: WorkbenchModel, nav: NavController) {
    var deleting by rememberSaveable { mutableStateOf(false) }
    Page("简报记录", back = { nav.popBackStack() }, trailing = {
        if (report != null) ActionIcon(onClick = { deleting = true }) { Icon(AppIcons.DeleteOutline, "删除简报") }
    }) {
        if (report == null) Empty(AppIcons.History, "这份简报已不可用", "可返回历史查看其他简报。")
        else {
            val reportDay = remember(report.day) { runCatching { LocalDate.parse(report.day) }.getOrNull() }
            val related = remember(snapshot, reportDay, report.tag, report.title) {
                reportDay?.let { briefRelatedItems(snapshot, it, report.briefPeriodOrDefault()) }
            }
            Panel {
                Text(report.briefLabel(), fontWeight = FontWeight.Bold)
                Muted("${snapshot.briefSource(report)} · ${formatTime(report.createdAt)}", small = true)
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Text(report.body, lineHeight = 25.sp)
            }
            PrimaryButton(onClick = { model.pinBrief(report.id, nav::showAssistantHome) }, modifier = Modifier.fillMaxWidth()) {
                Text("在助手中追问")
            }
            Muted("追问使用这份简报，并留在本机。", small = true)
            if (related != null) {
                BriefRelatedPanel(items = related, isHistory = true, nav = nav)
            }
        }
    }
    if (deleting && report != null) ConfirmDelete(report, dismiss = { deleting = false }) {
        model.delete(report)
        deleting = false
        nav.popBackStack()
    }
}

@Composable
internal fun BriefRelatedPanel(items: BriefRelatedItems, isHistory: Boolean, nav: NavController) {
    Panel {
        SectionTitle(if (items.isEmpty) "关联原事项" else "关联原事项 · ${items.totalCount} 项")
        if (isHistory) {
            Muted("按当前本机数据匹配该简报日期的原事项（已删条目不显示，上方正文保留生成时快照）。", small = true)
        }
        if (items.isEmpty) {
            Muted("当前简报偏好下暂无可直达的原事项。", small = true)
        } else {
            val scheduleDateLabel = items.scheduleDay.format(briefItemDayFormat)
            items.events.forEach { event ->
                val detail = listOf(scheduleDateLabel, event.tag.ifEmpty { "全天" }).joinToString(" · ")
                MenuRow(AppIcons.Schedule, event.title, detail) { nav.edit(Kind.EVENT, event) }
            }
            items.todos.forEach { todo ->
                val detail = if (todo.day.isNotBlank()) "待办 · 截止 ${todo.day}" else "待办"
                MenuRow(AppIcons.CheckCircleOutline, todo.title, detail) { nav.edit(Kind.TODO, todo) }
            }
            items.proposals.forEach { proposal ->
                val kindTitle = runCatching { Kind.valueOf(proposal.day).title }.getOrDefault("建议")
                MenuRow(AppIcons.AutoAwesome, proposal.title, "待确认$kindTitle") { nav.navigate("activity") }
            }
        }
    }
}
