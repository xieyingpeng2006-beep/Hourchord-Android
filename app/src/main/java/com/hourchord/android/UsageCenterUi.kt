package com.hourchord.android

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.navigation.NavController
import java.time.LocalDate
import kotlinx.coroutines.delay

internal enum class UsageCenterTab(val label: String, val description: String) {
    LOCAL("本地用量", "查看会话、验证与测试返回并已记账的 Token 用量。"),
    PROVIDERS("服务商额度", "查看官方余额、套餐窗口和各渠道本机 API 用量。"),
    HISTORY("额度历史", "比较最近 31 天本机采集的余额变化与额度消耗趋势。"),
    ALERTS("提醒规则", "设置 API 可用余额与订阅可用额度提醒（30 分钟冷却）。"),
    SETTINGS("凭据管理", "管理共用 API 密钥与智谱 GLM / 百炼账单附加凭据。"),
}

@Composable
internal fun UsageCenterScreen(snapshot: Snapshot, model: WorkbenchModel, nav: NavController) {
    val refreshing by model.refreshingQuotaProviders.collectAsState()
    var activeTabName by rememberSaveable { mutableStateOf(UsageCenterTab.LOCAL.name) }
    val activeTab = UsageCenterTab.entries.firstOrNull { it.name == activeTabName } ?: UsageCenterTab.LOCAL
    val listState = rememberLazyListState()

    var periodDays by rememberSaveable { mutableIntStateOf(30) }
    val initialRange = remember { defaultUsageRange(30) }
    var customFrom by rememberSaveable { mutableStateOf(initialRange.first) }
    var customTo by rememberSaveable { mutableStateOf(initialRange.second) }
    var filterProviderId by rememberSaveable { mutableStateOf("") }
    var filterModelId by rememberSaveable { mutableStateOf("") }
    var ledgerRefreshTick by rememberSaveable { mutableIntStateOf(0) }

    var selectedProviderId by rememberSaveable { mutableStateOf(UsageProviderId.DEEPSEEK.id) }
    val selectedProvider = UsageProviderId.fromId(selectedProviderId) ?: UsageProviderId.DEEPSEEK
    var historyProviderId by rememberSaveable { mutableStateOf(UsageProviderId.DEEPSEEK.id) }
    val historyProvider = UsageProviderId.fromId(historyProviderId)
        ?.takeIf { it.supportsRemoteQuota } ?: UsageProviderId.DEEPSEEK

    var showAllCallsDialog by rememberSaveable { mutableStateOf(false) }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    LifecycleResumeEffect(Unit) {
        nowMs = System.currentTimeMillis()
        model.runDueQuotaMonitors()
        onPauseOrDispose { }
    }

    LaunchedEffect(activeTab) {
        listState.scrollToItem(0)
    }

    LaunchedEffect(activeTab) {
        while (true) {
            nowMs = System.currentTimeMillis()
            if (activeTab != UsageCenterTab.LOCAL) {
                model.runDueQuotaMonitors()
            }
            delay(60_000L)
        }
    }

    val (effectiveFrom, effectiveTo) = remember(periodDays, customFrom, customTo, ledgerRefreshTick) {
        if (periodDays == 0) customFrom to customTo else defaultUsageRange(periodDays)
    }
    val rangeError = remember(effectiveFrom, effectiveTo) { validateUsageRange(effectiveFrom, effectiveTo) }
    val ledgerFilter = remember(effectiveFrom, effectiveTo, filterProviderId, filterModelId, rangeError) {
        val valid = if (rangeError == null) effectiveFrom to effectiveTo else defaultUsageRange(30)
        UsageLedgerFilter(
            from = valid.first,
            to = valid.second,
            provider = UsageProviderId.fromId(filterProviderId),
            modelId = filterModelId,
        )
    }
    val ledgerReport = remember(snapshot, ledgerFilter, ledgerRefreshTick) {
        snapshot.buildUsageLedgerReport(ledgerFilter)
    }

    val snapshotsMap = remember(snapshot.options) { decodeQuotaSnapshots(snapshot.option(USAGE_SNAPSHOTS_OPTION)) }
    val monitorsMap = remember(snapshot.options) { decodeQuotaMonitors(snapshot.option(USAGE_MONITORS_OPTION)) }
    val rules = remember(snapshot.options) { decodeQuotaAlertRules(snapshot.option(USAGE_RULES_OPTION)) }
    val events = remember(snapshot.options) { decodeQuotaAlertEvents(snapshot.option(USAGE_EVENTS_OPTION)) }

    ListPage(
        title = "用量中心",
        back = { nav.popBackStack() },
        state = listState,
    ) {
        item(key = "uc-tabs") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ScrollChips(
                    labels = UsageCenterTab.entries.map { it.label },
                    selected = activeTab.label,
                ) { picked ->
                    activeTabName = UsageCenterTab.entries.first { it.label == picked }.name
                }
                Muted(activeTab.description, small = true)
            }
        }

        when (activeTab) {
            UsageCenterTab.LOCAL -> {
                item(key = "uc-local") {
                    LocalUsageSection(
                        periodDays = periodDays,
                        from = effectiveFrom,
                        to = effectiveTo,
                        rangeError = rangeError,
                        filterProvider = UsageProviderId.fromId(filterProviderId),
                        filterModelId = filterModelId,
                        report = ledgerReport,
                        onSelectPeriod = { days ->
                            periodDays = days
                            if (days > 0) {
                                val (f, t) = defaultUsageRange(days)
                                customFrom = f
                                customTo = t
                            }
                            filterModelId = ""
                        },
                        onChangeFrom = {
                            periodDays = 0
                            customFrom = it
                            filterModelId = ""
                        },
                        onChangeTo = {
                            periodDays = 0
                            customTo = it
                            filterModelId = ""
                        },
                        onSelectProvider = { next ->
                            filterProviderId = next?.id.orEmpty()
                            filterModelId = ""
                        },
                        onSelectModel = { filterModelId = it },
                        onRefresh = {
                            ledgerRefreshTick++
                            model.notify("已刷新本地用量")
                        },
                        onExportCsv = { uri ->
                            val csv = buildUsageSummaryCsv(ledgerReport.filter.from, ledgerReport.filter.to, ledgerReport.models)
                            model.exportUsageCsv(uri, csv)
                        },
                        onOpenAllCalls = { showAllCallsDialog = true },
                    )
                }
            }

            UsageCenterTab.PROVIDERS -> {
                item(key = "uc-providers") {
                    ProviderQuotasSection(
                        snapshot = snapshot,
                        selectedProvider = selectedProvider,
                        snapshotsMap = snapshotsMap,
                        monitorsMap = monitorsMap,
                        refreshing = refreshing,
                        nowMs = nowMs,
                        onSelectProvider = { selectedProviderId = it.id },
                        onRefresh = { p -> model.refreshQuotaProvider(p, manual = true) },
                        onToggleMonitor = { p, en -> model.setQuotaMonitor(p, en) },
                        onManageCredentials = {
                            if (it.supportsRemoteQuota) {
                                activeTabName = UsageCenterTab.SETTINGS.name
                            } else {
                                nav.navigate("model")
                            }
                        },
                        onJumpLedger = { p ->
                            filterProviderId = p.id
                            filterModelId = ""
                            activeTabName = UsageCenterTab.LOCAL.name
                        },
                        onNotify = model::notify,
                    )
                }
            }

            UsageCenterTab.HISTORY -> {
                item(key = "uc-history") {
                    QuotaHistorySection(
                        snapshot = snapshot,
                        selectedProvider = historyProvider,
                        nowMs = nowMs,
                        onSelectProvider = { historyProviderId = it.id },
                    )
                }
            }

            UsageCenterTab.ALERTS -> {
                item(key = "uc-alerts") {
                    QuotaAlertsSection(
                        rules = rules,
                        events = events,
                        onSaveRule = { id, th, en -> model.saveQuotaAlertRule(id, th, en) },
                        onClearEvents = { model.clearQuotaAlertEvents() },
                        onNotify = model::notify,
                    )
                }
            }

            UsageCenterTab.SETTINGS -> {
                item(key = "uc-settings") {
                    QuotaCredentialsSection(
                        snapshot = snapshot,
                        model = model,
                        nav = nav,
                    )
                }
            }
        }
    }

    if (showAllCallsDialog) {
        UsageAllCallsDialog(
            report = ledgerReport,
            onDismiss = { showAllCallsDialog = false },
        )
    }
}

// =====================================================================
// 子页 1：本地用量
// =====================================================================

@Composable
private fun LocalUsageSection(
    periodDays: Int,
    from: String,
    to: String,
    rangeError: String?,
    filterProvider: UsageProviderId?,
    filterModelId: String,
    report: UsageLedgerReport,
    onSelectPeriod: (Int) -> Unit,
    onChangeFrom: (String) -> Unit,
    onChangeTo: (String) -> Unit,
    onSelectProvider: (UsageProviderId?) -> Unit,
    onSelectModel: (String) -> Unit,
    onRefresh: () -> Unit,
    onExportCsv: (Uri) -> Unit,
    onOpenAllCalls: () -> Unit,
) {
    val hc = hcColors
    val dark = LocalDark.current
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) onExportCsv(uri)
    }
    var providerMenuOpen by remember { mutableStateOf(false) }
    var modelMenuOpen by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Panel {
            val rangeChoices = listOf(7 to "近 7 天", 30 to "近 30 天", 90 to "近 90 天", 0 to "自定义")
            val activeRangeLabel = rangeChoices.firstOrNull { it.first == periodDays }?.second ?: "近 30 天"
            ScrollChips(
                labels = rangeChoices.map { it.second },
                selected = activeRangeLabel,
            ) { label ->
                val chosen = rangeChoices.first { it.second == label }.first
                onSelectPeriod(chosen)
            }

            if (periodDays == 0) {
                val parsedFrom = runCatching { LocalDate.parse(from) }.getOrNull()
                val parsedTo = runCatching { LocalDate.parse(to) }.getOrNull()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Muted("起始日期", small = true)
                        DateButton(parsedFrom) { onChangeFrom(it.toString()) }
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Muted("结束日期", small = true)
                        DateButton(parsedTo) { onChangeTo(it.toString()) }
                    }
                }
            }

            if (rangeError != null) {
                Text(rangeError, fontSize = 12.sp, color = hc.error)
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(Modifier.weight(1f)) {
                    OutlineButton(
                        onClick = { providerMenuOpen = true },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            filterProvider?.displayName ?: "全部服务商",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Icon(AppIcons.ArrowDropDown, null, Modifier.size(16.dp))
                    }
                    DropdownMenu(providerMenuOpen, { providerMenuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text("全部服务商") },
                            onClick = { providerMenuOpen = false; onSelectProvider(null) },
                        )
                        UsageProviderId.entries.forEach { p ->
                            DropdownMenuItem(
                                text = { Text(p.displayName) },
                                onClick = { providerMenuOpen = false; onSelectProvider(p) },
                            )
                        }
                    }
                }

                Box(Modifier.weight(1f)) {
                    val selectedModelLabel = if (filterModelId.isEmpty()) {
                        "全部模型"
                    } else {
                        val p = report.catalogModels.firstOrNull { it.second == filterModelId }?.first
                            ?: filterProvider ?: UsageProviderId.CUSTOM
                        usageModelDisplayName(p, filterModelId)
                    }
                    OutlineButton(
                        onClick = { modelMenuOpen = true },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            selectedModelLabel,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Icon(AppIcons.ArrowDropDown, null, Modifier.size(16.dp))
                    }
                    DropdownMenu(modelMenuOpen, { modelMenuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text("全部模型") },
                            onClick = { modelMenuOpen = false; onSelectModel("") },
                        )
                        report.catalogModels.forEach { (p, modelId) ->
                            DropdownMenuItem(
                                text = { Text("${p.displayName} · ${usageModelDisplayName(p, modelId)}") },
                                onClick = { modelMenuOpen = false; onSelectModel(modelId) },
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlineButton(
                    onClick = onRefresh,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(AppIcons.Refresh, null, Modifier.size(15.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("刷新用量", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                OutlineButton(
                    onClick = { exportLauncher.launch("Token用量_${report.filter.from}_${report.filter.to}.csv") },
                    enabled = rangeError == null && report.models.isNotEmpty(),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(AppIcons.FileDownload, null, Modifier.size(15.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("导出 CSV", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }

            val noteTail = if (report.unreportedCalls > 0) " · 另有 ${report.unreportedCalls} 次未返回 Token" else ""
            Muted("${report.filter.from} 至 ${report.filter.to} · 官网版和未返回用量的调用不计入$noteTail", small = true)
        }

        // 2×2 核心指标卡
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                UsageMetricCard(
                    title = "总 Token",
                    value = formatUsageNumber(report.totals.totalTokens, 0),
                    icon = AppIcons.BarChart,
                    modifier = Modifier.weight(1f),
                )
                UsageMetricCard(
                    title = "输入 Token",
                    value = formatUsageNumber(report.totals.tokenIn, 0),
                    icon = AppIcons.ArrowUpward,
                    modifier = Modifier.weight(1f),
                )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                UsageMetricCard(
                    title = "输出 Token",
                    value = formatUsageNumber(report.totals.tokenOut, 0),
                    icon = AppIcons.ArrowDownward,
                    modifier = Modifier.weight(1f),
                )
                UsageMetricCard(
                    title = "已记录调用",
                    value = "${formatUsageNumber(report.totals.calls, 0)} 次",
                    icon = AppIcons.ChatBubbleOutline,
                    modifier = Modifier.weight(1f),
                )
            }
            if (report.totals.legacyWithoutBreakdownCalls > 0) {
                Muted(
                    "注：包含 ${report.totals.legacyWithoutBreakdownCalls} 条升级前的历史记录，仅统计总 Token，未拆分输入与输出。",
                    small = true,
                )
            }
        }

        // 每日 Token 堆叠柱状图
        if (report.days.isNotEmpty()) {
            DailyTokenTrendPanel(days = report.days, hc = hc, dark = dark)
        }

        // 模型用量汇总表
        Panel {
            SectionTitle("模型用量汇总")
            if (report.models.isEmpty()) {
                Muted("此范围内还没有已返回 Token 的调用记录。")
            } else {
                val hScroll = rememberScrollState()
                Column(Modifier.horizontalScroll(hScroll)) {
                    Row(
                        Modifier.padding(vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TableHeadCell("服务商 / 模型", 148)
                        TableHeadCell("调用", 52, TextAlign.End)
                        TableHeadCell("输入", 72, TextAlign.End)
                        TableHeadCell("输出", 72, TextAlign.End)
                        TableHeadCell("总 Token", 84, TextAlign.End)
                    }
                    HcInsetDivider()
                    report.models.forEachIndexed { idx, row ->
                        Row(
                            Modifier.padding(vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.width(148.dp)) {
                                Text(row.provider.displayName, fontSize = 11.sp, color = hc.secondaryLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(row.displayName, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = hc.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            TableNumCell(formatUsageNumber(row.calls, 0), 52, hc.secondaryLabel)
                            TableNumCell(formatUsageNumber(row.tokenIn, 0), 72, hc.secondaryLabel)
                            TableNumCell(formatUsageNumber(row.tokenOut, 0), 72, hc.secondaryLabel)
                            TableNumCell(formatUsageNumber(row.totalTokens, 0), 84, hc.label, FontWeight.SemiBold)
                        }
                        if (idx < report.models.lastIndex) HcInsetDivider()
                    }
                }
            }
        }

        // 最近调用预览（最多 6 条）+ 查看全部（25 条/页）
        Panel {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    SectionTitle("最近调用")
                    if (report.allEntries.isNotEmpty()) {
                        Muted("显示 ${report.recentEntries.size} 条 · 共 ${formatUsageNumber(report.totals.calls, 0)} 条", small = true)
                    }
                }
                if (report.allEntries.size > report.recentEntries.size || report.allEntries.isNotEmpty()) {
                    LinkButton(onClick = onOpenAllCalls) {
                        Text("查看全部 (${report.allEntries.size})")
                    }
                }
            }
            if (report.recentEntries.isEmpty()) {
                Muted("向已配置的模型发送消息或测试连接后，明细会记录在这里。")
            } else {
                report.recentEntries.forEachIndexed { idx, row ->
                    UsageCallRowCard(row = row, hc = hc)
                    if (idx < report.recentEntries.lastIndex) HcInsetDivider()
                }
            }
        }
    }
}

@Composable
private fun UsageMetricCard(
    title: String,
    value: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    modifier: Modifier = Modifier,
) {
    val hc = hcColors
    Panel(modifier = modifier) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(icon, null, Modifier.size(14.dp), tint = hc.secondaryLabel)
            Text(title, fontSize = 12.sp, color = hc.secondaryLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Text(
            text = value,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            color = hc.label,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = LocalTextStyle.current.copy(fontFeatureSettings = HcTabularNums),
        )
    }
}

@Composable
private fun DailyTokenTrendPanel(days: List<UsageDayPoint>, hc: HcColors, dark: Boolean) {
    var selectedIdx by remember(days) { mutableIntStateOf(days.lastIndex.coerceAtLeast(0)) }
    val safeIdx = selectedIdx.coerceIn(0, days.lastIndex.coerceAtLeast(0))
    val current = days[safeIdx]
    val maxVal = remember(days) { days.maxOfOrNull { it.totalTokens }?.coerceAtLeast(1L) ?: 1L }
    val inputColor = hc.brand
    val outputColor = hc.warm

    Panel {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SectionTitle("每日 Token")
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(inputColor))
                    Text("输入", fontSize = 11.sp, color = hc.secondaryLabel)
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(outputColor))
                    Text("输出", fontSize = 11.sp, color = hc.secondaryLabel)
                }
            }
        }

        Row(
            Modifier.fillMaxWidth().height(140.dp),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Column(
                Modifier.fillMaxHeight(),
                verticalArrangement = Arrangement.SpaceBetween,
                horizontalAlignment = Alignment.End,
            ) {
                Text(formatCompactUsageNumber(maxVal), fontSize = 10.sp, color = hc.tertiaryLabel, style = LocalTextStyle.current.copy(fontFeatureSettings = HcTabularNums))
                Text(formatCompactUsageNumber(maxVal / 2), fontSize = 10.sp, color = hc.tertiaryLabel, style = LocalTextStyle.current.copy(fontFeatureSettings = HcTabularNums))
                Text("0", fontSize = 10.sp, color = hc.tertiaryLabel, style = LocalTextStyle.current.copy(fontFeatureSettings = HcTabularNums))
            }
            Canvas(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .pointerInput(days) {
                        detectTapGestures { offset ->
                            if (days.isNotEmpty() && size.width > 0) {
                                val idx = ((offset.x / size.width) * days.size).toInt().coerceIn(0, days.lastIndex)
                                selectedIdx = idx
                            }
                        }
                    },
            ) {
                val h = size.height
                val w = size.width
                val gridColor = hc.separator.copy(alpha = if (dark) 0.40f else 0.35f)
                drawLine(gridColor, Offset(0f, 1f), Offset(w, 1f), strokeWidth = 0.5.dp.toPx())
                drawLine(gridColor, Offset(0f, h / 2f), Offset(w, h / 2f), strokeWidth = 0.5.dp.toPx())
                drawLine(gridColor, Offset(0f, h - 1f), Offset(w, h - 1f), strokeWidth = 0.5.dp.toPx())

                val count = days.size.coerceAtLeast(1)
                val step = w / count
                val barW = (step * 0.62f).coerceIn(2f, 22f)
                days.forEachIndexed { idx, day ->
                    val cx = step * idx + step / 2f
                    val left = cx - barW / 2f
                    if (idx == safeIdx) {
                        drawRoundRect(
                            color = hc.fillSecondary,
                            topLeft = Offset(step * idx, 0f),
                            size = Size(step, h),
                            cornerRadius = CornerRadius(4f, 4f),
                        )
                    }
                    val total = day.totalTokens
                    if (total > 0L) {
                        val totalH = (total.toFloat() / maxVal.toFloat() * (h - 4f)).coerceAtLeast(3f)
                        val splitSum = (day.tokenIn + day.tokenOut).coerceAtLeast(0L)
                        val outH = if (splitSum > 0L) (totalH * day.tokenOut / splitSum).coerceAtLeast(0f) else 0f
                        val inH = (totalH - outH).coerceAtLeast(0f)
                        val bottomY = h - 1f
                        if (inH > 0f) {
                            drawRoundRect(
                                color = inputColor,
                                topLeft = Offset(left, bottomY - inH),
                                size = Size(barW, inH),
                                cornerRadius = CornerRadius(2f, 2f),
                            )
                        }
                        if (outH > 0f) {
                            drawRoundRect(
                                color = outputColor,
                                topLeft = Offset(left, bottomY - inH - outH),
                                size = Size(barW, outH),
                                cornerRadius = CornerRadius(2f, 2f),
                            )
                        }
                    }
                }
            }
        }

        Row(Modifier.fillMaxWidth().padding(start = 34.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(days.first().day, fontSize = 10.sp, color = hc.tertiaryLabel, style = LocalTextStyle.current.copy(fontFeatureSettings = HcTabularNums))
            Text(days.last().day, fontSize = 10.sp, color = hc.tertiaryLabel, style = LocalTextStyle.current.copy(fontFeatureSettings = HcTabularNums))
        }

        if (days.size > 1) {
            Slider(
                value = safeIdx.toFloat(),
                onValueChange = { selectedIdx = it.toInt().coerceIn(0, days.lastIndex) },
                valueRange = 0f..days.lastIndex.toFloat(),
                colors = SliderDefaults.colors(
                    thumbColor = hc.accent,
                    activeTrackColor = hc.accent,
                    inactiveTrackColor = hc.fill,
                ),
            )
        }
        Text(
            text = "${current.day} · 输入 ${formatUsageNumber(current.tokenIn, 0)} · 输出 ${formatUsageNumber(current.tokenOut, 0)} · 总 ${formatUsageNumber(current.totalTokens, 0)} · ${current.calls} 次",
            fontSize = 12.sp,
            color = hc.label,
            style = LocalTextStyle.current.copy(fontFeatureSettings = HcTabularNums),
        )
    }
}

@Composable
private fun TableHeadCell(label: String, widthDp: Int, align: TextAlign = TextAlign.Start) {
    Text(
        text = label,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        color = hcColors.secondaryLabel,
        textAlign = align,
        maxLines = 1,
        modifier = Modifier.width(widthDp.dp),
    )
}

@Composable
private fun TableNumCell(
    text: String,
    widthDp: Int,
    color: Color,
    weight: FontWeight = FontWeight.Normal,
) {
    Text(
        text = text,
        fontSize = 12.sp,
        fontWeight = weight,
        color = color,
        textAlign = TextAlign.End,
        maxLines = 1,
        style = LocalTextStyle.current.copy(fontFeatureSettings = HcTabularNums),
        modifier = Modifier.width(widthDp.dp),
    )
}

@Composable
private fun UsageCallRowCard(row: UsageCallRow, hc: HcColors) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "${row.provider.displayName} · ${row.displayName}",
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = hc.label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = "${formatUsageNumber(row.totalTokens, 0)} Token",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = hc.label,
                style = LocalTextStyle.current.copy(fontFeatureSettings = HcTabularNums),
            )
        }
        val effort = when (row.reasoningEffort) {
            "" -> ""
            "none" -> "思考:默认"
            else -> "思考:${reasoningLabel(row.reasoningEffort)}"
        }
        val ioPart = if (row.tokenIn != null || row.tokenOut != null) {
            "入 ${formatUsageNumber(row.tokenIn ?: 0, 0)} / 出 ${formatUsageNumber(row.tokenOut ?: 0, 0)}"
        } else {
            "总计（未拆分）"
        }
        val latencyPart = if (row.latencyMs > 0L) "${formatUsageNumber(row.latencyMs, 0)} ms" else ""
        Muted(
            listOf(row.operation, ioPart, effort, latencyPart, formatUsageDateTime(row.createdAt))
                .filter(String::isNotEmpty)
                .joinToString(" · "),
            small = true,
        )
    }
}

@Composable
private fun UsageAllCallsDialog(
    report: UsageLedgerReport,
    onDismiss: () -> Unit,
) {
    val hc = hcColors
    val dark = LocalDark.current
    var page by remember(report.filter) { mutableIntStateOf(0) }
    val total = report.allEntries.size
    val pageCount = ((total + USAGE_PAGE_SIZE - 1) / USAGE_PAGE_SIZE).coerceAtLeast(1)
    val safePage = page.coerceIn(0, pageCount - 1)
    val rows = remember(report, safePage) { report.pageSlice(safePage, USAGE_PAGE_SIZE) }
    val vScroll = rememberScrollState()
    LaunchedEffect(safePage) { vScroll.scrollTo(0) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .fillMaxHeight(0.86f),
            shape = ContinuousRoundedShape(24.dp),
            color = if (dark) Color(0xFF1C1C1E) else hc.surface,
            border = BorderStroke(0.5.dp, hc.separator),
        ) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("全部调用明细", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = hc.label)
                        Muted(
                            "${report.filter.from} 至 ${report.filter.to} · ${report.filter.provider?.displayName ?: "全部服务商"} · ${if (report.filter.modelId.isEmpty()) "全部模型" else report.filter.modelId}",
                            small = true,
                        )
                    }
                    ActionIcon(onClick = onDismiss) {
                        Icon(AppIcons.Close, "关闭调用明细", tint = hc.secondaryLabel)
                    }
                }
                HcInsetDivider()

                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(vScroll)
                        .padding(horizontal = 18.dp, vertical = 8.dp),
                ) {
                    if (rows.isEmpty()) {
                        Empty(AppIcons.BarChart, "暂无记录", "当前筛选条件下没有调用明细。")
                    } else {
                        Column {
                            rows.forEachIndexed { idx, row ->
                                UsageCallRowCard(row = row, hc = hc)
                                if (idx < rows.lastIndex) HcInsetDivider()
                            }
                        }
                    }
                }

                HcInsetDivider()
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val startNum = if (rows.isEmpty()) 0 else safePage * USAGE_PAGE_SIZE + 1
                    val endNum = safePage * USAGE_PAGE_SIZE + rows.size
                    Muted(
                        if (rows.isEmpty()) "共 0 条" else "第 $startNum–$endNum 条 / 共 $total 条",
                        small = true,
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlineButton(
                            onClick = { page = (safePage - 1).coerceAtLeast(0) },
                            enabled = safePage > 0,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) { Text("上一页", fontSize = 12.sp) }
                        Text(
                            "${safePage + 1} / $pageCount",
                            fontSize = 12.sp,
                            color = hc.label,
                            style = LocalTextStyle.current.copy(fontFeatureSettings = HcTabularNums),
                        )
                        OutlineButton(
                            onClick = { page = (safePage + 1).coerceAtMost(pageCount - 1) },
                            enabled = safePage + 1 < pageCount,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) { Text("下一页", fontSize = 12.sp) }
                    }
                }
            }
        }
    }
}

// =====================================================================
// 子页 2：服务商额度
// =====================================================================

@Composable
private fun ProviderQuotasSection(
    snapshot: Snapshot,
    selectedProvider: UsageProviderId,
    snapshotsMap: Map<UsageProviderId, ProviderQuotaSnapshot>,
    monitorsMap: Map<UsageProviderId, QuotaMonitorState>,
    refreshing: Set<UsageProviderId>,
    nowMs: Long,
    onSelectProvider: (UsageProviderId) -> Unit,
    onRefresh: (UsageProviderId) -> Unit,
    onToggleMonitor: (UsageProviderId, Boolean) -> Unit,
    onManageCredentials: (UsageProviderId) -> Unit,
    onJumpLedger: (UsageProviderId) -> Unit,
    onNotify: (String) -> Unit,
) {
    val context = LocalContext.current
    val hc = hcColors
    val dark = LocalDark.current
    val allProviders = UsageProviderId.entries

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        // 2 列概览网格
        allProviders.chunked(2).forEach { pair ->
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                pair.forEach { p ->
                    val isSelected = p == selectedProvider
                    if (p.supportsRemoteQuota) {
                        val snap = snapshotsMap[p] ?: ProviderQuotaSnapshot.notConfigured(p)
                        val mon = monitorsMap[p] ?: QuotaMonitorState()
                        OfficialProviderOverviewCard(
                            provider = p,
                            snap = snap,
                            monitor = mon,
                            selected = isSelected,
                            onClick = { onSelectProvider(p) },
                            modifier = Modifier.weight(1f),
                        )
                    } else {
                        val summary30d = remember(snapshot, p) { snapshot.buildProviderLocal30dSummary(p) }
                        LedgerProviderOverviewCard(
                            provider = p,
                            summary = summary30d,
                            selected = isSelected,
                            onClick = { onSelectProvider(p) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }

        // 选中详情面板
        if (selectedProvider.supportsRemoteQuota) {
            val snap = snapshotsMap[selectedProvider] ?: ProviderQuotaSnapshot.notConfigured(selectedProvider)
            val mon = monitorsMap[selectedProvider] ?: QuotaMonitorState()
            val isRefreshing = selectedProvider in refreshing
            val subscription = usageSubscriptionLinks[selectedProvider]
            val apiBalances = snap.monetaryBalances.filter { it.countsAsWallet }
            val links = usageBillingLinks[selectedProvider].orEmpty()

            Panel {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("${selectedProvider.displayName} 额度详情", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = hc.label)
                            snap.membershipBadge()?.let { badge -> GoldMembershipPill(badge) }
                        }
                        val sampled = if (snap.lastUpdatedMs != null) formatUsageDateTime(snap.lastUpdatedMs) else "尚未查询"
                        Muted("${snap.source.label} · 最近采样 $sampled", small = true)
                    }
                }

                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PrimaryButton(
                        onClick = { onRefresh(selectedProvider) },
                        enabled = !isRefreshing,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(AppIcons.Refresh, null, Modifier.size(15.dp))
                        Spacer(Modifier.width(5.dp))
                        Text(if (isRefreshing) "查询中..." else "刷新此服务商", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    OutlineButton(
                        onClick = { onManageCredentials(selectedProvider) },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            if (selectedProvider == UsageProviderId.QWEN) "管理百炼凭据" else "管理凭据",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                // 自动监测开关与退避状态
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("自动监测", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = hc.label)
                        val monDetail = when {
                            !mon.enabled -> "仅在点击或切页时手动刷新"
                            mon.paused -> "因认证或格式异常已暂停，可修正凭据后手动重试"
                            mon.nextRefreshMs != null -> {
                                val prefix = if (mon.networkBackoff) "网络异常已放缓重试 · " else ""
                                "${prefix}下次检查 ${formatUsageDateTime(mon.nextRefreshMs)}"
                            }
                            else -> "页面停留时每 10 分钟检查（偏低时 5 分钟）"
                        }
                        Muted(monDetail, small = true)
                    }
                    HcSwitch(checked = mon.enabled, onCheckedChange = { onToggleMonitor(selectedProvider, it) })
                }

                snap.errorMessage?.let { errMsg ->
                    Surface(
                        shape = ContinuousRoundedShape(12.dp),
                        color = hc.error.copy(alpha = if (dark) 0.16f else 0.08f),
                        border = BorderStroke(0.5.dp, hc.error.copy(alpha = 0.35f)),
                    ) {
                        Text(
                            errMsg,
                            fontSize = 12.sp,
                            color = hc.error,
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                        )
                    }
                }
                if (snap.debugNote != null && snap.errorMessage == null) {
                    Muted(snap.debugNote, small = true)
                }

                // API 钱包余额区
                HcInsetDivider()
                Text(
                    if (selectedProvider == UsageProviderId.QWEN) "阿里云账户可用额度" else "API 可用余额",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = hc.label,
                )
                if (apiBalances.isEmpty()) {
                    Muted(
                        if (selectedProvider == UsageProviderId.QWEN) {
                            "暂无阿里云账户余额，请在「凭据管理」保存阿里云 AccessKey 后刷新。"
                        } else {
                            "暂无按量账户余额数据，可点击「刷新此服务商」读取。"
                        },
                    )
                } else {
                    apiBalances.forEach { bal ->
                        Surface(
                            shape = ContinuousRoundedShape(12.dp),
                            color = hc.fillSecondary,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("可用余额", fontSize = 11.sp, color = hc.secondaryLabel)
                                Text(
                                    "${formatUsageNumber(bal.available)} ${bal.currency}",
                                    fontSize = 20.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = hc.label,
                                    style = LocalTextStyle.current.copy(fontFeatureSettings = HcTabularNums),
                                )
                                val parts = listOfNotNull(
                                    bal.cash?.let { "现金 ${formatUsageNumber(it)}" },
                                    bal.granted?.let { "赠送 ${formatUsageNumber(it)}" },
                                    bal.voucher?.let { "代金券 ${formatUsageNumber(it)}" },
                                )
                                if (parts.isNotEmpty()) {
                                    Muted(parts.joinToString(" · "), small = true)
                                }
                            }
                        }
                    }
                }

                // 套餐窗口 / 资源包三色进度条
                if (snap.quotaWindows.isNotEmpty()) {
                    HcInsetDivider()
                    Text(
                        when (selectedProvider) {
                            UsageProviderId.GLM -> "Coding Plan 与资源包"
                            UsageProviderId.QWEN -> "百炼资源包"
                            else -> "额度窗口"
                        },
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = hc.label,
                    )
                    snap.quotaWindows.sortedBy { it.windowMinutes ?: Long.MAX_VALUE }.forEach { w ->
                        QuotaWindowProgressCard(window = w, nowMs = nowMs)
                    }
                }

                // 订阅独立说明与外部官方入口
                if (subscription != null) {
                    HcInsetDivider()
                    Text("订阅控制台", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = hc.label)
                    Muted(subscription.detail, small = true)
                    ExternalLinkRow(listOf(subscription), context, onNotify)
                }

                if (links.isNotEmpty()) {
                    HcInsetDivider()
                    ExternalLinkRow(links, context, onNotify)
                }
            }
        } else {
            // 本机账本渠道详情卡（ChatGPT / Grok / Gemini / MiniMax / 混元 HY / 第三方 API）
            val summary30d = remember(snapshot, selectedProvider) { snapshot.buildProviderLocal30dSummary(selectedProvider) }
            val subscription = usageSubscriptionLinks[selectedProvider]
            val links = usageBillingLinks[selectedProvider].orEmpty()

            Panel {
                Text("${selectedProvider.displayName} 用量", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = hc.label)
                Muted("近 30 天 · 本机账本（统计工作台内返回 Token 的调用）", small = true)

                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    UsageMetricCard("已记账调用", "${formatUsageNumber(summary30d.calls, 0)} 次", AppIcons.ChatBubbleOutline, Modifier.weight(1f))
                    UsageMetricCard("总 Token", formatUsageNumber(summary30d.totalTokens, 0), AppIcons.BarChart, Modifier.weight(1f))
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    UsageMetricCard("输入 Token", formatUsageNumber(summary30d.tokenIn, 0), AppIcons.ArrowUpward, Modifier.weight(1f))
                    UsageMetricCard("输出 Token", formatUsageNumber(summary30d.tokenOut, 0), AppIcons.ArrowDownward, Modifier.weight(1f))
                }

                if (selectedProvider == UsageProviderId.CUSTOM) {
                    val hostText = summary30d.gatewayHost.ifEmpty { "待配置" }
                    Muted("网关主机：$hostText · 已配渠道：${summary30d.profileCount} 个 · 服务商余额与限额请在网关控制台查看。", small = true)
                } else if (subscription != null) {
                    Muted(subscription.detail, small = true)
                } else {
                    Muted("该渠道当前在手机端通过本机账本统计调用 Token，账户余额与账单请在官方控制台查看。", small = true)
                }

                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PrimaryButton(
                        onClick = { onJumpLedger(selectedProvider) },
                        modifier = Modifier.weight(1f),
                    ) { Text("查看本地用量", maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    OutlineButton(
                        onClick = { onManageCredentials(selectedProvider) },
                        modifier = Modifier.weight(1f),
                    ) { Text("管理模型", maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }

                val allExternal = buildList {
                    subscription?.let { add(it) }
                    addAll(links)
                }
                if (allExternal.isNotEmpty()) {
                    HcInsetDivider()
                    ExternalLinkRow(allExternal, context, onNotify)
                }
            }
        }
    }
}

@Composable
private fun ProviderOverviewHeader(
    title: String,
    badge: @Composable () -> Unit,
) {
    val largeFont = LocalDensity.current.fontScale > 1.15f
    if (largeFont) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                title,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                color = hcColors.label,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
            )
            badge()
        }
    } else {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                title,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                color = hcColors.label,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(4.dp))
            badge()
        }
    }
}

@Composable
private fun OfficialProviderOverviewCard(
    provider: UsageProviderId,
    snap: ProviderQuotaSnapshot,
    monitor: QuotaMonitorState,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val hc = hcColors
    val dark = LocalDark.current
    val health = snap.health()
    val wallets = snap.monetaryBalances.filter { it.countsAsWallet }
    val worstWindow = snap.quotaWindows
        .filter { it.id != "credits" && it.usedPercentResolved() != null }
        .maxByOrNull { it.usedPercentResolved() ?: 0.0 }
    val summaryValue = when {
        wallets.size == 1 -> "${formatUsageNumber(wallets[0].available)} ${wallets[0].currency}"
        wallets.size > 1 -> "${wallets.size} 项余额"
        worstWindow != null -> "${worstWindow.periodLabel() ?: "额度"}已用 ${formatUsageNumber(worstWindow.usedPercentResolved(), 1)}%"
        else -> "—"
    }

    val borderStroke = if (selected) {
        BorderStroke(1.5.dp, hc.label)
    } else {
        BorderStroke(0.5.dp, hc.separator)
    }
    Surface(
        onClick = onClick,
        shape = ContinuousRoundedShape(18.dp),
        color = hc.surface.copy(alpha = if (dark) 0.72f else 0.90f),
        border = borderStroke,
        modifier = modifier,
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            ProviderOverviewHeader(title = provider.displayName) {
                QuotaHealthBadge(label = snap.status.label, health = health)
            }
            snap.membershipBadge()?.let { badge -> GoldMembershipPill(badge) }
            Text(
                summaryValue,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                color = hc.label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = LocalTextStyle.current.copy(fontFeatureSettings = HcTabularNums),
            )
            val footer = buildString {
                append(if (snap.source == QuotaSource.LOCAL_CACHE && snap.lastUpdatedMs != null) "上次缓存" else "官方接口")
                if (monitor.enabled) append(" · 自动监测")
            }
            Text(footer, fontSize = 11.sp, color = hc.secondaryLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun LedgerProviderOverviewCard(
    provider: UsageProviderId,
    summary: ProviderLocal30dSummary,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val hc = hcColors
    val dark = LocalDark.current
    val borderStroke = if (selected) {
        BorderStroke(1.5.dp, hc.label)
    } else {
        BorderStroke(0.5.dp, hc.separator)
    }
    Surface(
        onClick = onClick,
        shape = ContinuousRoundedShape(18.dp),
        color = hc.surface.copy(alpha = if (dark) 0.72f else 0.90f),
        border = borderStroke,
        modifier = modifier,
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            ProviderOverviewHeader(title = provider.displayName) {
                QuotaHealthBadge(
                    label = if (summary.configured) "已配置" else "待配置",
                    health = if (summary.configured) QuotaHealth.NORMAL else QuotaHealth.OFFLINE,
                )
            }
            Text(
                "${formatUsageNumber(summary.totalTokens, 0)} Token",
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                color = hc.label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = LocalTextStyle.current.copy(fontFeatureSettings = HcTabularNums),
            )
            Text(
                "近 30 天 · ${summary.calls} 次",
                fontSize = 11.sp,
                color = hc.secondaryLabel,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun GoldMembershipPill(text: String) {
    val dark = LocalDark.current
    Surface(
        shape = CircleShape,
        color = if (dark) Color(0x38D99B26) else Color(0xFFFFF4D6),
        border = BorderStroke(0.5.dp, Color(0xFFD99B26).copy(alpha = 0.55f)),
    ) {
        Text(
            text = text,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (dark) Color(0xFFF6C65B) else Color(0xFF9A6700),
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun QuotaHealthBadge(label: String, health: QuotaHealth) {
    val hc = hcColors
    val dark = LocalDark.current
    val fg = when (health) {
        QuotaHealth.NORMAL -> hc.success
        QuotaHealth.WARNING -> hc.warning
        QuotaHealth.CRITICAL, QuotaHealth.ERROR -> hc.error
        QuotaHealth.OFFLINE -> hc.secondaryLabel
    }
    val bg = when (health) {
        QuotaHealth.OFFLINE -> hc.fillSecondary
        else -> fg.copy(alpha = if (dark) 0.18f else 0.11f)
    }
    Surface(shape = CircleShape, color = bg) {
        Text(
            text = label,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            color = fg,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun QuotaWindowProgressCard(window: QuotaWindow, nowMs: Long) {
    val hc = hcColors
    val used = window.usedPercentResolved()
    val period = window.periodLabel()
    val barColor = when {
        used == null -> hc.tertiaryLabel
        used >= 90.0 -> hc.error
        used >= 70.0 -> hc.warning
        else -> hc.success
    }
    val isPackage = window.id.startsWith("pkg-")
    val resetMs = parseIsoEpochMs(window.resetAt)
    val resetHint = if (resetMs != null) {
        val diffMin = kotlin.math.ceil((resetMs - nowMs) / 60_000.0).toLong()
        when {
            diffMin <= 0L -> if (isPackage) "已到期 · 刷新确认" else "已到重置时间 · 刷新确认"
            diffMin >= 1440L -> "约 ${diffMin / 1440L} 天 ${(diffMin % 1440L) / 60L} 小时后"
            diffMin >= 60L -> "约 ${diffMin / 60L} 小时 ${diffMin % 60L} 分钟后"
            else -> "约 $diffMin 分钟后"
        }
    } else null

    Surface(
        shape = ContinuousRoundedShape(12.dp),
        color = hc.fillSecondary,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        window.label,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = hc.label,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (period != null && period != window.label) {
                        Surface(shape = CircleShape, color = hc.fill) {
                            Text(period, fontSize = 10.sp, color = hc.secondaryLabel, modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp))
                        }
                    }
                }
                Text(
                    text = if (used == null) "用量未返回" else "已用 ${formatUsageNumber(used, 1)}%",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = barColor,
                    style = LocalTextStyle.current.copy(fontFeatureSettings = HcTabularNums),
                )
            }

            if (used != null) {
                LinearProgressIndicator(
                    progress = { (used / 100.0).toFloat().coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(5.dp).clip(CircleShape),
                    color = barColor,
                    trackColor = hc.fill,
                    gapSize = 0.dp,
                    drawStopIndicator = {},
                )
            }

            if (window.used != null || window.limit != null) {
                val unitLabel = when (window.unit) {
                    "tokens" -> " Token"
                    "times" -> " 次"
                    null -> ""
                    else -> " ${window.unit}"
                }
                Muted(
                    "已用 ${formatUsageNumber(window.used, 0)} / ${formatUsageNumber(window.limit, 0)}$unitLabel",
                    small = true,
                )
            }

            val timeLabel = if (resetMs != null) {
                "${if (isPackage) "到期" else "重置"} ${formatUsageIsoDateTime(window.resetAt)} · $resetHint"
            } else {
                if (isPackage) "到期时间未返回" else "重置时间未返回"
            }
            Muted(timeLabel, small = true)
        }
    }
}

@Composable
private fun ExternalLinkRow(
    links: List<UsageExternalLink>,
    context: Context,
    onNotify: (String) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        links.forEach { item ->
            OutlineButton(
                onClick = {
                    val uri = runCatching { Uri.parse(item.url) }.getOrNull()
                    if (uri == null || !uri.scheme.equals("https", ignoreCase = true)) {
                        onNotify("无效的外部链接")
                    } else {
                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                            .onFailure { onNotify("未找到可打开网页的浏览器") }
                    }
                },
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Text(item.label, fontSize = 12.sp)
                Spacer(Modifier.width(4.dp))
                Icon(AppIcons.NorthEast, null, Modifier.size(13.dp))
            }
        }
    }
}

// =====================================================================
// 子页 3：额度历史
// =====================================================================

@Composable
private fun QuotaHistorySection(
    snapshot: Snapshot,
    selectedProvider: UsageProviderId,
    nowMs: Long,
    onSelectProvider: (UsageProviderId) -> Unit,
) {
    val hc = hcColors
    val dark = LocalDark.current
    val samples = remember(snapshot.options, selectedProvider) {
        decodeQuotaHistorySamples(snapshot.option(USAGE_HISTORY_OPTION_PREFIX + selectedProvider.id))
    }
    val report = remember(selectedProvider, samples, nowMs) {
        buildQuotaHistoryReport(selectedProvider, samples, nowMs)
    }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Panel {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                SectionTitle("${selectedProvider.displayName} 历史趋势")
                Muted("最近 $USAGE_HISTORY_RETENTION_DAYS 天 · 本机采样", small = true)
            }
            ScrollChips(
                labels = UsageProviderId.officialProviders.map { it.displayName },
                selected = selectedProvider.displayName,
            ) { picked ->
                UsageProviderId.officialProviders.firstOrNull { it.displayName == picked }?.let(onSelectProvider)
            }
        }

        if (report.series.isEmpty()) {
            Panel {
                SectionTitle("可用余额历史")
                Muted("暂无余额采样。前往「服务商额度」刷新后会自动沉淀本机走势。")
            }
        } else {
            val cur = report.currency.orEmpty()
            fun fmtAmt(v: Double?): String = if (v == null) "—" else "${formatUsageNumber(v)} $cur"

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(report.day, report.week, report.month).forEach { r ->
                    Panel(modifier = Modifier.weight(1f)) {
                        Text(r.label, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = hc.label)
                        Text("变化 ${fmtAmt(r.delta)}", fontSize = 11.sp, color = hc.secondaryLabel, style = LocalTextStyle.current.copy(fontFeatureSettings = HcTabularNums))
                        Text("减少 ${fmtAmt(r.spend)}", fontSize = 11.sp, color = hc.secondaryLabel, style = LocalTextStyle.current.copy(fontFeatureSettings = HcTabularNums))
                        Text(
                            "日均 ${fmtAmt(r.averageDailySpend)}",
                            fontSize = 10.sp,
                            color = hc.tertiaryLabel,
                            style = LocalTextStyle.current.copy(fontFeatureSettings = HcTabularNums),
                        )
                        Text(
                            "耗尽 ${r.estimatedExhaustion ?: "—"}",
                            fontSize = 10.sp,
                            color = hc.tertiaryLabel,
                        )
                    }
                }
            }

            if (report.series.size > 1) {
                val points = remember(report.series) {
                    val step = (report.series.size + 359) / 360
                    report.series.filterIndexed { i, _ -> i % step.coerceAtLeast(1) == 0 || i == report.series.lastIndex }
                }
                val high = points.maxOf { it.available }.coerceAtLeast(1.0)
                val low = minOf(0.0, points.minOf { it.available })
                val spanVals = (high - low).coerceAtLeast(1e-6)
                val tStart = points.first().recordedAtMs
                val tSpan = (points.last().recordedAtMs - tStart).coerceAtLeast(1L)
                val lineColor = hc.brand

                Panel {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        SectionTitle("可用余额走势（$cur）")
                        Muted("首 ${fmtAmt(points.first().available)} → 末 ${fmtAmt(points.last().available)}", small = true)
                    }
                    Canvas(Modifier.fillMaxWidth().height(132.dp)) {
                        val gridColor = hc.separator.copy(alpha = if (dark) 0.4f else 0.35f)
                        drawLine(gridColor, Offset(0f, 8f), Offset(size.width, 8f), 0.5.dp.toPx())
                        drawLine(gridColor, Offset(0f, size.height / 2f), Offset(size.width, size.height / 2f), 0.5.dp.toPx())
                        drawLine(gridColor, Offset(0f, size.height - 8f), Offset(size.width, size.height - 8f), 0.5.dp.toPx())

                        val path = Path()
                        points.forEachIndexed { idx, pt ->
                            val x = ((pt.recordedAtMs - tStart).toFloat() / tSpan.toFloat()) * size.width
                            val y = (size.height - 8f) - ((pt.available - low) / spanVals).toFloat() * (size.height - 16f)
                            if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
                        }
                        drawPath(
                            path = path,
                            color = lineColor,
                            style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                        )
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Muted(formatUsageDateTime(tStart), small = true)
                        Muted(formatUsageDateTime(points.last().recordedAtMs), small = true)
                    }
                }
            }
        }

        if (report.quotas.isNotEmpty()) {
            Panel {
                SectionTitle("当前套餐与资源包消耗估计")
                report.quotas.forEach { q ->
                    QuotaWindowProgressCard(
                        window = QuotaWindow(
                            id = q.windowId,
                            label = q.label,
                            remainingPercent = q.remainingPercent,
                            resetAt = q.resetAt,
                        ),
                        nowMs = nowMs,
                    )
                    val burnText = buildString {
                        q.burnPercentPerDay?.let { append("日均消耗 ${formatUsageNumber(it, 1)}%/天") }
                        if (q.estimatedExhaustion != null) {
                            if (isNotEmpty()) append(" · ")
                            append("预计用尽 ${q.estimatedExhaustion}")
                        }
                    }
                    if (burnText.isNotEmpty()) Muted(burnText, small = true)
                }
            }
        }
    }
}

// =====================================================================
// 子页 4：提醒规则
// =====================================================================

@Composable
private fun QuotaAlertsSection(
    rules: List<QuotaAlertRule>,
    events: List<QuotaAlertEvent>,
    onSaveRule: (String, Double, Boolean) -> Unit,
    onClearEvents: () -> Unit,
    onNotify: (String) -> Unit,
) {
    val context = LocalContext.current
    val hc = hcColors
    var confirmingClear by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Panel {
            SectionTitle("阈值规则")
            Muted("刷新服务商额度后自动校验。中国区余额比较 CNY，国际区比较 USD，订阅比较百分比；同类提醒 30 分钟冷却。")
        }

        UsageProviderId.entries.forEach { provider ->
            val pRules = rules.filter { it.provider == provider }
            val subscriptionLink = usageSubscriptionLinks[provider]
            val billingLink = usageBillingLinks[provider]?.firstOrNull()
            var selectedRuleGroup by rememberSaveable(provider.id) {
                mutableStateOf(
                    if (pRules.none { !it.isSubscriptionPercent } && pRules.any { it.isSubscriptionPercent }) {
                        "SUBSCRIPTION"
                    } else {
                        "API"
                    },
                )
            }
            val visibleRules = pRules.filter {
                if (selectedRuleGroup == "SUBSCRIPTION") it.isSubscriptionPercent else !it.isSubscriptionPercent
            }
            Panel {
                Text(provider.displayName, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = hc.label)
                HcSegmentedControl(
                    labels = listOf("API · 可用余额", "订阅 · 可用额度"),
                    selected = if (selectedRuleGroup == "SUBSCRIPTION") "订阅 · 可用额度" else "API · 可用余额",
                    onSelect = { label -> selectedRuleGroup = if (label.startsWith("订阅")) "SUBSCRIPTION" else "API" },
                )
                if (visibleRules.isNotEmpty()) {
                    visibleRules.forEachIndexed { idx, rule ->
                        QuotaRuleEditorRow(rule = rule, onSave = onSaveRule)
                        if (idx < visibleRules.lastIndex) HcInsetDivider()
                    }
                } else {
                    val isSubscription = selectedRuleGroup == "SUBSCRIPTION"
                    Muted(
                        if (isSubscription) {
                            "当前通过服务商控制台查看订阅额度，移动端暂不提供该服务商的自动订阅提醒规则。"
                        } else {
                            "当前通过服务商控制台查看余额，移动端暂不提供该服务商的自动余额提醒规则。"
                        },
                        small = true,
                    )
                    val link = if (isSubscription) subscriptionLink else billingLink
                    if (link != null) ExternalLinkRow(listOf(link), context, onNotify)
                }
            }
        }

        Panel {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    SectionTitle("最近提醒（最多 $USAGE_ALERT_EVENTS_MAX 条）")
                }
                if (events.isNotEmpty()) {
                    LinkButton(onClick = { confirmingClear = true }) {
                        Text("清空", color = hc.error)
                    }
                }
            }
            if (events.isEmpty()) {
                Muted("暂无触发的额度或网络提醒。")
            } else {
                events.forEachIndexed { idx, ev ->
                    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(ev.message, fontSize = 13.sp, color = hc.label)
                        Muted(formatUsageDateTime(ev.createdAtMs), small = true)
                    }
                    if (idx < events.lastIndex) HcInsetDivider()
                }
            }
        }
    }

    if (confirmingClear) {
        AlertDialog(
            onDismissRequest = { confirmingClear = false },
            title = { Text("清空提醒历史？") },
            text = { Text("将清除最近记录的额度告警事件，不影响已保存的阈值规则。") },
            confirmButton = {
                LinkButton(onClick = { confirmingClear = false; onClearEvents() }) {
                    Text("清空", color = hc.error)
                }
            },
            dismissButton = {
                LinkButton(onClick = { confirmingClear = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun QuotaRuleEditorRow(
    rule: QuotaAlertRule,
    onSave: (String, Double, Boolean) -> Unit,
) {
    val hc = hcColors
    var thresholdText by remember(rule) { mutableStateOf(formatUsageNumber(rule.threshold, 2).replace(",", "")) }
    var enabled by remember(rule) { mutableStateOf(rule.enabled) }
    val parsed = thresholdText.trim().toDoubleOrNull()
    val valid = parsed != null && parsed >= 0.0 && (!rule.isSubscriptionPercent || parsed <= 100.0)
    val changed = valid && (parsed != rule.threshold || enabled != rule.enabled)
    val title = when (rule.metric) {
        "balance.available.CNY" -> "中国区可用余额（CNY）"
        "balance.available.USD" -> "国际区可用余额（USD）"
        "quota.weekly.remaining_percent" -> "每周可用额度（%）"
        else -> rule.metric
    }

    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = hc.label)
                Muted("< 阈值时通知 · 冷却 ${rule.cooldownMinutes} 分钟", small = true)
            }
            HcSwitch(checked = enabled, onCheckedChange = { enabled = it })
        }
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = thresholdText,
                onValueChange = { thresholdText = it },
                modifier = Modifier.weight(1f),
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                label = { Text(if (rule.isSubscriptionPercent) "百分比阈值 (%)" else "余额阈值") },
                isError = !valid,
            )
            OutlineButton(
                onClick = { if (parsed != null) onSave(rule.id, parsed, enabled) },
                enabled = changed,
            ) { Text("保存") }
        }
    }
}

// =====================================================================
// 子页 5：凭据管理
// =====================================================================

@Composable
private fun QuotaCredentialsSection(
    snapshot: Snapshot,
    model: WorkbenchModel,
    nav: NavController,
) {
    val hc = hcColors
    val profiles = remember(snapshot.options) { snapshot.modelProfiles() }
    val activeProfile = remember(snapshot.options) { snapshot.activeModelProfile() }

    val glmCodingConfigured = snapshot.option(USAGE_CRED_GLM_CODING_ENC_OPTION).isNotBlank()
    val savedGlmRegion = remember(snapshot.options) {
        GlmQuotaRegion.fromCode(snapshot.option(USAGE_CRED_GLM_CODING_REGION_OPTION))
    }
    var glmRegion by rememberSaveable(savedGlmRegion) { mutableStateOf(savedGlmRegion.code) }
    var glmCodingKey by rememberSaveable { mutableStateOf("") }
    var confirmingClearGlm by remember { mutableStateOf(false) }

    val qwenAkConfigured = snapshot.option(USAGE_CRED_QWEN_AK_ID_ENC_OPTION).isNotBlank() &&
        snapshot.option(USAGE_CRED_QWEN_AK_SECRET_ENC_OPTION).isNotBlank()
    var qwenAkId by rememberSaveable { mutableStateOf("") }
    var qwenAkSecret by rememberSaveable { mutableStateOf("") }
    var confirmingClearQwen by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        // 1. 共用 Chat / 助手 模型凭据
        Panel {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    SectionTitle("共用模型 API 凭据")
                }
                LinkButton(onClick = { nav.navigate("model") }) { Text("模型管理") }
            }
            Muted("DeepSeek、Kimi、智谱普通 API、千问模型等直接复用「模型管理」中的 Android Keystore 加密密钥。", small = true)
            if (profiles.isEmpty()) {
                Muted("尚未配置任何远程模型，可前往「模型管理」添加。")
            } else {
                profiles.forEachIndexed { idx, prof ->
                    val provider = resolveUsageProviderId(prof.address, prof.name, prof.model)
                    val isActive = prof.id == activeProfile?.id
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { nav.navigate("model-config/${prof.id}") }
                            .padding(vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "${prof.name}${if (isActive) "（当前启用）" else ""}",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = hc.label,
                            )
                            Muted("${provider.displayName} · ${prof.model}", small = true)
                        }
                        Icon(AppIcons.ChevronRight, null, Modifier.size(16.dp), tint = hc.tertiaryLabel)
                    }
                    if (idx < profiles.lastIndex) HcInsetDivider()
                }
            }
        }

        // 2. 智谱 GLM · Coding Plan 附加凭据
        Panel {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    SectionTitle("智谱 GLM · Coding Plan")
                }
                QuotaHealthBadge(
                    label = if (glmCodingConfigured) "已配置" else "待配置",
                    health = if (glmCodingConfigured) QuotaHealth.NORMAL else QuotaHealth.OFFLINE,
                )
            }
            Muted("使用独立的 Coding Plan Key 读取套餐 5 小时/每周限额，按所选地域请求 open.bigmodel.cn 或 api.z.ai。", small = true)
            HcSegmentedControl(
                labels = listOf("中国（CN）", "国际（Z.ai）"),
                selected = if (glmRegion == "global") "国际（Z.ai）" else "中国（CN）",
                onSelect = { label ->
                    glmRegion = if (label.contains("Z.ai")) "global" else "cn"
                },
            )
            OutlinedTextField(
                value = glmCodingKey,
                onValueChange = { glmCodingKey = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                label = { Text("Coding Plan Key") },
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PrimaryButton(
                    onClick = {
                        model.saveGlmCodingCredential(glmRegion, glmCodingKey) { ok ->
                            if (ok) glmCodingKey = ""
                        }
                    },
                    enabled = glmCodingKey.isNotBlank(),
                    modifier = Modifier.weight(1f),
                ) { Text("加密保存") }
                OutlineButton(
                    onClick = { confirmingClearGlm = true },
                    enabled = glmCodingConfigured,
                    modifier = Modifier.weight(1f),
                ) { Text("删除凭据") }
            }
        }

        // 3. 千问Qwen · 阿里云百炼账单 AccessKey
        Panel {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    SectionTitle("千问Qwen · 阿里云账单凭据")
                }
                QuotaHealthBadge(
                    label = if (qwenAkConfigured) "已配置" else "待配置",
                    health = if (qwenAkConfigured) QuotaHealth.NORMAL else QuotaHealth.OFFLINE,
                )
            }
            Muted("使用与百炼 API Key 同一账户下具备费用中心只读权限的阿里云 AccessKey，查询账户余额及百炼资源包。", small = true)
            OutlinedTextField(
                value = qwenAkId,
                onValueChange = { qwenAkId = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                label = { Text("AccessKey ID") },
            )
            OutlinedTextField(
                value = qwenAkSecret,
                onValueChange = { qwenAkSecret = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                label = { Text("AccessKey Secret") },
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PrimaryButton(
                    onClick = {
                        model.saveQwenBillingCredential(qwenAkId, qwenAkSecret) { ok ->
                            if (ok) {
                                qwenAkId = ""
                                qwenAkSecret = ""
                            }
                        }
                    },
                    enabled = qwenAkId.isNotBlank() && qwenAkSecret.isNotBlank(),
                    modifier = Modifier.weight(1f),
                ) { Text("加密保存") }
                OutlineButton(
                    onClick = { confirmingClearQwen = true },
                    enabled = qwenAkConfigured,
                    modifier = Modifier.weight(1f),
                ) { Text("删除凭据") }
            }
        }

        // 4. 桌面端 CLI 订阅额度说明
        Panel {
            SectionTitle("关于 ChatGPT / Grok 订阅 CLI")
            Muted(
                "Windows / macOS 版时弦可读取本机 `codex login` 与 `grok login` 终端登录后的订阅周期窗口。Android 端当前通过 API Key 记录工作台本地账本，并提供官网订阅用量页直达。",
                small = true,
            )
        }
    }

    if (confirmingClearGlm) {
        AlertDialog(
            onDismissRequest = { confirmingClearGlm = false },
            title = { Text("删除 GLM Coding Plan 凭据？") },
            text = { Text("删除后将清除本机加密保存的 Coding Plan Key。") },
            confirmButton = {
                LinkButton(onClick = { confirmingClearGlm = false; model.clearGlmCodingCredential() }) {
                    Text("删除", color = hc.error)
                }
            },
            dismissButton = {
                LinkButton(onClick = { confirmingClearGlm = false }) { Text("取消") }
            },
        )
    }

    if (confirmingClearQwen) {
        AlertDialog(
            onDismissRequest = { confirmingClearQwen = false },
            title = { Text("删除阿里云账单 AccessKey？") },
            text = { Text("删除后将无法自动刷新千问阿里云费用中心余额与百炼资源包。") },
            confirmButton = {
                LinkButton(onClick = { confirmingClearQwen = false; model.clearQwenBillingCredential() }) {
                    Text("删除", color = hc.error)
                }
            },
            dismissButton = {
                LinkButton(onClick = { confirmingClearQwen = false }) { Text("取消") }
            },
        )
    }
}
