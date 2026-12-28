package com.hourchord.android

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import java.time.LocalDate

fun Snapshot.briefIncludes(section: String) = option("brief.$section") != "off"

fun eveningBrief(snapshot: Snapshot, today: LocalDate): String {
    val tomorrow = today.plusDays(1)
    val appointments = snapshot.agenda(tomorrow)
    val open = snapshot.todayTodos(today).filterNot { it.flag }
    val waiting = snapshot.pending().size
    return buildList {
        if (snapshot.briefIncludes("schedule")) {
            add(if (appointments.isEmpty()) "明天暂无日程。" else "明天有 ${appointments.size} 项日程：${appointments.take(3).joinToString("、") { it.title }}。")
        }
        if (snapshot.briefIncludes("todo")) {
            add(if (open.isEmpty()) "今天的待办已清理。" else "还有 ${open.size} 项待办：${open.take(3).joinToString("、") { it.title }}。")
        }
        if (snapshot.briefIncludes("approval") && waiting > 0) add("还有 $waiting 项建议等待确认。")
    }.joinToString("\n").ifEmpty { "可在简报设置中选取你想关注的内容。" }
}

@Composable
fun BriefSettingsScreen(snapshot: Snapshot, model: WorkbenchModel, nav: NavController) {
    val briefSections = listOf("schedule" to "日程", "todo" to "待办", "approval" to "待确认建议")
    val cardItems = listOf(
        Triple(TODAY_CARD_FINANCE_OPTION, "资金快览", "在今日页显示本月收支、预算预警与记一笔入口"),
        Triple(TODAY_CARD_MUSIC_OPTION, "音乐快览", "在今日页显示本地曲库与当前播放控制"),
    )
    Page("简报与今日卡片", back = { nav.popBackStack() }) {
        SectionTitle("简报包含内容")
        GroupedPanel {
            briefSections.forEachIndexed { index, (key, title) ->
                if (index > 0) HcInsetDivider()
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(title, Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                    HcSwitch(
                        checked = snapshot.briefIncludes(key),
                        onCheckedChange = { model.setting("brief.$key", if (it) "on" else "off") },
                        modifier = Modifier.semantics { contentDescription = "简报包含$title" },
                    )
                }
            }
        }
        SectionTitle("今日快捷卡片")
        GroupedPanel {
            cardItems.forEachIndexed { index, (key, title, desc) ->
                if (index > 0) HcInsetDivider()
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(title, fontWeight = FontWeight.SemiBold)
                        Muted(desc, small = true)
                    }
                    HcSwitch(
                        checked = snapshot.todayCardEnabled(key),
                        onCheckedChange = { model.setting(key, if (it) "on" else "off") },
                        modifier = Modifier.semantics { contentDescription = "今日页显示$title" },
                    )
                }
            }
        }
        SectionTitle("自动简报计划")
        GroupedPanel {
            MenuRow(AppIcons.Schedule, "定时生成早间简报", "安排本机自动运行") { nav.editAutomation(template = AutomationTemplate.BRIEF) }
            HcInsetDivider(startIndent = 34.dp)
            MenuRow(AppIcons.NightsStay, "定时生成晚间简报") { nav.editAutomation(template = AutomationTemplate.EVENING_BRIEF) }
        }
    }
}
