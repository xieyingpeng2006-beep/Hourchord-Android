package com.hourchord.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController

internal const val WEB_SEARCH_SETTINGS_ROUTE = "web-search-settings"

@Composable
internal fun WebSearchSettingsScreen(snapshot: Snapshot, model: WorkbenchModel, nav: NavController) {
    val engine = snapshot.option(WEB_SEARCH_ENGINE_OPTION).ifBlank { "auto" }
    val keys = model.webSearchKeys()
    var bochaInput by remember { mutableStateOf("") }
    var tavilyInput by remember { mutableStateOf("") }
    var serperInput by remember { mutableStateOf("") }
    var kimiInput by remember { mutableStateOf("") }
    var confirmingClear by remember { mutableStateOf<String?>(null) }
    val zeroKeyLabels = listOf("自动", "DuckDuckGo", "Bing")
    val paidLabels = listOf("不使用", "博查", "Tavily", "Serper", "Kimi")
    val paidSelected = when (engine) {
        "bocha" -> "博查"
        "tavily" -> "Tavily"
        "serper" -> "Serper"
        "kimi" -> "Kimi"
        else -> "不使用"
    }
    val zeroSelected = when (engine) {
        "ddg" -> "DuckDuckGo"
        "bing" -> "Bing"
        else -> "自动"
    }
    Page("联网搜索", back = { nav.popBackStack() }) {
        GroupedPanel {
            Muted(
                "联网搜索与网页读取默认关闭。开启后助手可按需搜索公开网页并读取正文：严格 HTTPS、拒绝内网与元数据地址、响应体有上限；遇验证码或反爬拦截会如实告知，绝不绕过。",
                small = true,
            )
            Muted(
                "计费说明：公共零 Key 为系统默认、免费（仅流量）；输入条开启「智能搜索」时按供应商搜索次数另行计费。引擎分段与付费密钥仅作用于公共路径（本机搜索与工具回传）。",
                small = true,
            )
            MenuRow(AppIcons.Lock, "助手权限", "开启「联网搜索与网页读取」并管理远程共享") {
                nav.navigate(AGENT_PERMISSIONS_ROUTE)
            }
        }
        SectionTitle("零 Key 公开搜索")
        GroupedPanel {
            Muted("无需密钥，直接读取公开搜索页结果；自动模式优先 DuckDuckGo，失败回退 Bing。", small = true)
            HcSegmentedControl(
                labels = zeroKeyLabels,
                selected = zeroSelected,
                onSelect = { label ->
                    model.setWebSearchEngine(
                        when (label) {
                            "DuckDuckGo" -> "ddg"
                            "Bing" -> "bing"
                            else -> "auto"
                        },
                    )
                },
            )
        }
        SectionTitle("付费接口（可选）")
        GroupedPanel {
            Muted("配置密钥后优先使用对应接口；失败自动回退零 Key 公开搜索。密钥经 Android Keystore 加密仅存本机，不入备份与日志。", small = true)
            HcSegmentedControl(
                labels = paidLabels,
                selected = paidSelected,
                onSelect = { label ->
                    model.setWebSearchEngine(
                        when (label) {
                            "博查" -> "bocha"
                            "Tavily" -> "tavily"
                            "Serper" -> "serper"
                            "Kimi" -> "kimi"
                            else -> "auto"
                        },
                    )
                },
            )
        }
        SearchKeyPanel(
            title = "博查 Bocha",
            hint = "api.bochaai.com · Web Search API",
            masked = model.webSearchKeyMasked("bocha"),
            input = bochaInput,
            onInput = { bochaInput = it },
            onSave = { model.saveWebSearchKey("bocha", bochaInput) { ok -> if (ok) bochaInput = "" } },
            onClear = { confirmingClear = "bocha" },
        )
        SearchKeyPanel(
            title = "Tavily",
            hint = "api.tavily.com · Search API",
            masked = model.webSearchKeyMasked("tavily"),
            input = tavilyInput,
            onInput = { tavilyInput = it },
            onSave = { model.saveWebSearchKey("tavily", tavilyInput) { ok -> if (ok) tavilyInput = "" } },
            onClear = { confirmingClear = "tavily" },
        )
        SearchKeyPanel(
            title = "Serper",
            hint = "google.serper.dev · Google Search API",
            masked = model.webSearchKeyMasked("serper"),
            input = serperInput,
            onInput = { serperInput = it },
            onSave = { model.saveWebSearchKey("serper", serperInput) { ok -> if (ok) serperInput = "" } },
            onClear = { confirmingClear = "serper" },
        )
        SearchKeyPanel(
            title = "Kimi 搜索",
            hint = "api.moonshot.cn · /v1/tools/search（本机调用；官方 \$web_search 已退役）",
            masked = model.webSearchKeyMasked("kimi"),
            input = kimiInput,
            onInput = { kimiInput = it },
            onSave = { model.saveWebSearchKey("kimi", kimiInput) { ok -> if (ok) kimiInput = "" } },
            onClear = { confirmingClear = "kimi" },
        )
    }
    confirmingClear?.let { provider ->
        AlertDialog(
            onDismissRequest = { confirmingClear = null },
            title = { Text("删除搜索密钥？") },
            text = { Text("删除后该接口不再被使用，可随时重新保存。") },
            confirmButton = {
                TextButton(onClick = {
                    model.clearWebSearchKey(provider)
                    confirmingClear = null
                }) { Text("删除") }
            },
            dismissButton = {
                TextButton(onClick = { confirmingClear = null }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun SearchKeyPanel(
    title: String,
    hint: String,
    masked: String,
    input: String,
    onInput: (String) -> Unit,
    onSave: () -> Unit,
    onClear: () -> Unit,
) {
    GroupedPanel {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) { SectionTitle(title) }
            Muted(if (masked.isEmpty()) "待配置" else masked, small = true)
        }
        Muted(hint, small = true)
        OutlinedTextField(
            value = input,
            onValueChange = onInput,
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            label = { Text("API Key") },
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PrimaryButton(
                onClick = onSave,
                enabled = input.isNotBlank(),
                modifier = Modifier.weight(1f),
            ) { Text("加密保存") }
            OutlineButton(
                onClick = onClear,
                enabled = masked.isNotEmpty(),
                modifier = Modifier.weight(1f),
            ) { Text("删除密钥") }
        }
    }
}
