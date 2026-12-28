package com.hourchord.android

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.time.LocalDate
import java.time.YearMonth
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun FinanceScreen(snapshot: Snapshot, model: WorkbenchModel, nav: NavController) {
    val currentMonth = YearMonth.now()
    var monthText by rememberSaveable { mutableStateOf(currentMonth.toString()) }
    var typeFilter by rememberSaveable { mutableStateOf("全部") }
    var categoryFilter by rememberSaveable { mutableStateOf("全部") }
    var accountFilter by rememberSaveable { mutableStateOf("") }
    var editingBudget by remember { mutableStateOf(false) }

    val selectedMonth = runCatching { YearMonth.parse(monthText) }.getOrDefault(currentMonth)
    val summary = remember(snapshot, selectedMonth) { snapshot.monthFinanceSummary(selectedMonth) }
    val accountSummaries = remember(snapshot) { snapshot.accountSummaries() }
    val activeAccounts = remember(accountSummaries) { accountSummaries.filterNot { it.account.flag } }
    val accountNames = remember(accountSummaries) {
        accountSummaries.associate {
            it.account.id to if (it.account.flag) "${it.account.title}（已归档）" else it.account.title
        }
    }

    val availableCategories = remember(typeFilter, summary.transactions) {
        when (typeFilter) {
            "支出" -> financeExpenseCategories
            "收入" -> financeIncomeCategories
            else -> (financeExpenseCategories + financeIncomeCategories + summary.transactions.map { it.financeCategory() }).distinct()
        }
    }
    LaunchedEffect(availableCategories) {
        if (categoryFilter != "全部" && categoryFilter !in availableCategories) categoryFilter = "全部"
    }
    LaunchedEffect(accountSummaries) {
        if (accountFilter.isNotEmpty() && accountFilter != "__none__" && accountFilter !in accountNames) accountFilter = ""
    }

    val filtered = remember(summary.transactions, typeFilter, categoryFilter, accountFilter) {
        summary.transactions.filter { item ->
            (typeFilter == "全部" || item.tag == typeFilter) &&
                (categoryFilter == "全部" || item.financeCategory() == categoryFilter) &&
                when (accountFilter) {
                    "" -> true
                    "__none__" -> item.parent.isEmpty() || item.parent !in accountNames
                    else -> item.parent == accountFilter
                }
        }
    }

    ListPage("资金", back = { nav.popBackStack() }, trailing = {
        ActionIcon(onClick = { nav.navigate("finance-import") }) { Icon(AppIcons.FileUpload, "导入账单") }
        ActionIcon(onClick = { nav.edit(Kind.FINANCE) }) { Icon(AppIcons.Add, "新建收支") }
    }) {
        item {
            MonthFinanceOverviewCard(
                summary = summary,
                isCurrentMonth = selectedMonth == currentMonth,
                onPrevMonth = { monthText = selectedMonth.minusMonths(1).toString() },
                onNextMonth = { monthText = selectedMonth.plusMonths(1).toString() },
                onResetMonth = { monthText = currentMonth.toString() },
                onEditBudget = { editingBudget = true },
            )
        }
        item {
            Panel {
                val detail = if (activeAccounts.isEmpty()) "尚未添加账户 · 点击设置现金、银行卡或电子钱包"
                else "${activeAccounts.size} 个使用中账户 · 合计 ${formatMoney(activeAccounts.sumOf { it.balance })}"
                MenuRow(AppIcons.AccountBalance, "账户汇总", detail) { nav.navigate("finance-accounts") }
            }
        }
        if (typeFilter != "收入" && summary.expenseShares.isNotEmpty()) {
            item { ExpenseBreakdownCard(summary.expenseShares) }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ScrollChips(listOf("全部", "支出", "收入"), typeFilter) { typeFilter = it }
                ScrollChips(listOf("全部") + availableCategories, categoryFilter) { categoryFilter = it }
                if (accountSummaries.isNotEmpty()) {
                    var menuOpen by remember { mutableStateOf(false) }
                    val selectedLabel = when (accountFilter) {
                        "" -> "账户：全部"
                        "__none__" -> "账户：未指定"
                        else -> "账户：${accountNames[accountFilter] ?: "未知"}"
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Box {
                            OutlineButton(onClick = { menuOpen = true }) { Text(selectedLabel) }
                            DropdownMenu(menuOpen, { menuOpen = false }) {
                                DropdownMenuItem(text = { Text("全部账户") }, onClick = { accountFilter = ""; menuOpen = false })
                                DropdownMenuItem(text = { Text("未指定账户") }, onClick = { accountFilter = "__none__"; menuOpen = false })
                                accountSummaries.forEach { summaryItem ->
                                    val label = accountNames[summaryItem.account.id] ?: summaryItem.account.title
                                    DropdownMenuItem(text = { Text(label) }, onClick = {
                                        accountFilter = summaryItem.account.id
                                        menuOpen = false
                                    })
                                }
                            }
                        }
                        Muted("共 ${filtered.size} 笔", small = true)
                    }
                }
            }
        }
        if (filtered.isEmpty()) {
            item {
                if (summary.transactions.isEmpty()) {
                    Panel {
                        Glyph(AppIcons.AccountBalanceWallet)
                        Text("${selectedMonth.monthValue}月暂无收支", fontWeight = FontWeight.SemiBold)
                        Muted("支持手动记账、分类统计与 CSV 账单导入。")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            PrimaryButton(onClick = { nav.edit(Kind.FINANCE) }) { Text("新建收支") }
                            OutlineButton(onClick = { nav.navigate("finance-import") }) { Text("导入账单") }
                        }
                    }
                } else {
                    Empty(AppIcons.FilterListOff, "没有符合筛选的流水", "试试调整类型、分类或账户筛选。", "重置筛选") {
                        typeFilter = "全部"
                        categoryFilter = "全部"
                        accountFilter = ""
                    }
                }
            }
        }
        items(filtered, key = { it.id }) { item ->
            val isIncome = item.tag == "收入"
            val accountLabel = item.parent.takeIf { it.isNotEmpty() }?.let { accountNames[it] } ?: "未指定账户"
            val signedAmount = formatMoney(if (isIncome) item.amount else -item.amount, showPlus = true)
            val detail = "$signedAmount · ${item.financeCategory()} · $accountLabel · ${item.day}"
            val hc = hcColors
            Panel {
                CompositionLocalProvider(LocalTextStyle provides LocalTextStyle.current.copy(fontFeatureSettings = HcTabularNums)) {
                    MenuRow(
                        title = item.title,
                        detail = detail,
                        leading = {
                            Icon(
                                if (isIncome) AppIcons.SouthWest else AppIcons.NorthEast,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                                tint = if (isIncome) hc.success else hc.secondaryLabel,
                            )
                        },
                    ) {
                        nav.edit(Kind.FINANCE, item)
                    }
                }
            }
        }
    }

    if (editingBudget) {
        BudgetDialog(
            currentLimit = summary.budget.limit,
            dismiss = { editingBudget = false },
            confirm = { cents ->
                model.saveMonthlyBudget(cents)
                editingBudget = false
            },
        )
    }
}

@Composable
private fun MonthFinanceOverviewCard(
    summary: MonthFinanceSummary,
    isCurrentMonth: Boolean,
    onPrevMonth: () -> Unit,
    onNextMonth: () -> Unit,
    onResetMonth: () -> Unit,
    onEditBudget: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val hc = hcColors
    val budget = summary.budget
    val statusColor = when (budget.status) {
        BudgetStatus.EXCEEDED, BudgetStatus.EXHAUSTED -> hc.error
        BudgetStatus.WARNING -> hc.warm
        BudgetStatus.NORMAL -> hc.accentFill
        BudgetStatus.UNSET -> hc.secondaryLabel
    }
    Panel {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            ActionIcon(onClick = onPrevMonth) { Icon(AppIcons.ChevronLeft, "上一月") }
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                LinkButton(onClick = onResetMonth, enabled = !isCurrentMonth) {
                    Text("${summary.month.year}年${summary.month.monthValue}月" + if (isCurrentMonth) "" else " · 回本月")
                }
            }
            ActionIcon(onClick = onNextMonth) { Icon(AppIcons.ChevronRight, "下一月") }
        }
        CompositionLocalProvider(LocalTextStyle provides LocalTextStyle.current.copy(fontFeatureSettings = HcTabularNums)) {
            Muted(if (isCurrentMonth) "本月净收支" else "${summary.month.monthValue}月净收支")
            Text(
                formatMoney(summary.net, showPlus = summary.net > 0),
                color = if (summary.net < 0) hc.error else hc.label,
                fontSize = 30.sp,
                fontWeight = FontWeight.Bold,
            )
            Muted("收入 ${formatMoney(summary.income)}   ·   支出 ${formatMoney(summary.expense)}")
            HcInsetDivider()
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("月度预算", fontWeight = FontWeight.SemiBold)
                    if (budget.status != BudgetStatus.UNSET) {
                        Text(budget.status.label, color = statusColor, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                LinkButton(
                    onClick = onEditBudget,
                    contentPadding = PaddingValues(start = 8.dp, end = 0.dp, top = 4.dp, bottom = 4.dp),
                ) {
                    Text(if (budget.limit > 0L) "调整预算" else "设置预算")
                }
            }
            if (budget.limit <= 0L) {
                Muted("未设置月度预算，可设定支出上限以便接近超支时提示。", small = true)
            } else {
                LinearProgressIndicator(
                    progress = { budget.progress },
                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape),
                    color = statusColor,
                    trackColor = hc.fill,
                    drawStopIndicator = {},
                )
                val balanceText = if (budget.remaining >= 0) "剩余 ${formatMoney(budget.remaining)}"
                else "超支 ${formatMoney(-budget.remaining)}"
                Muted("${budget.percent}% · 已支出 ${formatMoney(budget.spent)} / ${formatMoney(budget.limit)} · $balanceText", small = true)
            }
        }
    }
}

@Composable
private fun ExpenseBreakdownCard(shares: List<CategoryShare>) {
    val hc = hcColors
    val displayed = remember(shares) {
        if (shares.size <= 5) shares
        else {
            val top = shares.take(4)
            val restAmount = shares.drop(4).sumOf { it.amount }
            val restRatio = shares.drop(4).sumOf { it.ratio.toDouble() }.toFloat().coerceIn(0f, 1f)
            top + CategoryShare("其余分类", restAmount, restRatio)
        }
    }
    Panel {
        SectionTitle("支出分类占比")
        CompositionLocalProvider(LocalTextStyle provides LocalTextStyle.current.copy(fontFeatureSettings = HcTabularNums)) {
            displayed.forEach { share ->
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(share.category, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        Muted("${(share.ratio * 100).roundToInt()}% · ${formatMoney(share.amount)}", small = true)
                    }
                    LinearProgressIndicator(
                        progress = { share.ratio },
                        modifier = Modifier.fillMaxWidth().height(5.dp).clip(CircleShape),
                        color = hc.accentFill,
                        trackColor = hc.fill,
                        drawStopIndicator = {},
                    )
                }
            }
        }
    }
}

@Composable
private fun BudgetDialog(currentLimit: Long, dismiss: () -> Unit, confirm: (Long?) -> Unit) {
    var input by remember { mutableStateOf(if (currentLimit > 0L) centsToEditable(currentLimit) else "") }
    val trimmed = input.trim()
    val parsed = if (trimmed.isEmpty()) null else parseCents(trimmed)
    val valid = trimmed.isEmpty() || parsed != null
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("设置月度预算") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it.take(12) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("预算金额（元）") },
                    singleLine = true,
                    isError = !valid,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                )
                Muted(if (!valid) "请输入大于 0 的有效金额（最多两位小数），或留空取消预算。" else "留空保存可取消月度预算。", small = true)
            }
        },
        confirmButton = {
            LinkButton(onClick = { confirm(parsed) }, enabled = valid) {
                Text(if (trimmed.isEmpty()) "取消预算" else "保存")
            }
        },
        dismissButton = { LinkButton(onClick = dismiss) { Text("关闭") } },
    )
}

@Composable
fun FinanceAccountsScreen(snapshot: Snapshot, model: WorkbenchModel, nav: NavController) {
    val summaries = remember(snapshot) { snapshot.accountSummaries() }
    val active = remember(summaries) { summaries.filterNot { it.account.flag } }
    val archived = remember(summaries) { summaries.filter { it.account.flag } }
    var editing by remember { mutableStateOf<AccountSummary?>(null) }
    var creating by remember { mutableStateOf(false) }

    ListPage("账户管理", back = { nav.popBackStack() }, trailing = {
        ActionIcon(onClick = { creating = true }) { Icon(AppIcons.Add, "新建账户") }
    }) {
        item {
            Panel {
                CompositionLocalProvider(LocalTextStyle provides LocalTextStyle.current.copy(fontFeatureSettings = HcTabularNums)) {
                    val hc = hcColors
                    Muted("使用中账户总余额")
                    val total = active.sumOf { it.balance }
                    Text(
                        formatMoney(total),
                        fontSize = 30.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (total.signum() < 0) hc.error else hc.label,
                    )
                    Muted("使用中 ${active.size} 个 · 已归档 ${archived.size} 个")
                }
            }
        }
        if (summaries.isEmpty()) {
            item {
                Panel {
                    Glyph(AppIcons.AccountBalance)
                    Text("还没有资金账户", fontWeight = FontWeight.SemiBold)
                    Muted("添加现金、借记卡、微信或支付宝账户，实时统计各账户余额。")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PrimaryButton(onClick = { model.seedDefaultAccounts() }) { Text("一键添加常用账户") }
                        OutlineButton(onClick = { creating = true }) { Text("新建账户") }
                    }
                }
            }
        }
        items(active, key = { it.account.id }) { item ->
            Panel {
                MenuRow(
                    AppIcons.AccountBalanceWallet,
                    item.account.title,
                    "${item.account.tag.ifEmpty { "其他" }} · 当前 ${formatMoney(item.balance)} · ${item.transactionCount} 笔流水",
                ) { editing = item }
            }
        }
        if (archived.isNotEmpty()) {
            item { SectionTitle("已归档账户") }
            items(archived, key = { it.account.id }) { item ->
                Panel {
                    MenuRow(
                        AppIcons.Inventory2,
                        item.account.title,
                        "已归档 · 当前 ${formatMoney(item.balance)} · ${item.transactionCount} 笔流水",
                    ) { editing = item }
                }
            }
        }
    }

    if (creating) {
        AccountEditorDialog(
            existing = null,
            model = model,
            dismiss = { creating = false },
        )
    }
    editing?.let { target ->
        AccountEditorDialog(
            existing = target,
            model = model,
            dismiss = { editing = null },
        )
    }
}

@Composable
private fun AccountEditorDialog(existing: AccountSummary?, model: WorkbenchModel, dismiss: () -> Unit) {
    val accountKey = existing?.account?.id
    var name by remember(accountKey) { mutableStateOf(existing?.account?.title.orEmpty()) }
    var type by remember(accountKey) { mutableStateOf(existing?.account?.tag?.takeIf { it in financeAccountTypes } ?: financeAccountTypes.first()) }
    val initialBalance = existing?.balance ?: BigInteger.ZERO
    val initialBalanceText = centsToEditable(initialBalance)
    var balanceInput by remember(accountKey) { mutableStateOf(initialBalanceText) }
    var note by remember(accountKey) { mutableStateOf(existing?.account?.body.orEmpty()) }
    var saving by remember(accountKey) { mutableStateOf(false) }
    var confirmDelete by remember(accountKey) { mutableStateOf(false) }

    val parsedBalance = parseSignedCents(balanceInput)
    val balanceUnchanged = existing != null && (balanceInput.trim() == initialBalanceText ||
        parsedBalance?.let(BigInteger::valueOf) == initialBalance)
    val balanceValid = balanceUnchanged || parsedBalance != null
    val valid = !saving && name.trim().isNotEmpty() && balanceValid

    AlertDialog(
        onDismissRequest = { if (!saving) dismiss() },
        title = { Text(if (existing == null) "新建账户" else "账户详情") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(name, { name = it.take(40) }, Modifier.fillMaxWidth(), label = { Text("账户名称") }, singleLine = true)
                ScrollChips(financeAccountTypes, type) { type = it }
                OutlinedTextField(
                    balanceInput,
                    { balanceInput = it.take(14) },
                    Modifier.fillMaxWidth(),
                    label = { Text(if (existing == null) "期初余额（元）" else "当前余额（元）") },
                    singleLine = true,
                    isError = !balanceValid,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    trailingIcon = {
                        TextButton(onClick = {
                            val trimmed = balanceInput.trim()
                            balanceInput = when {
                                trimmed.startsWith("-") -> trimmed.removePrefix("-")
                                trimmed.startsWith("+") -> "-${trimmed.removePrefix("+")}"
                                trimmed.isEmpty() || trimmed == "0" -> "-"
                                else -> "-$trimmed"
                            }.take(14)
                        }) { Text("±") }
                    },
                )
                if (existing != null) {
                    Muted("原期初余额 ${formatMoney(existing.account.amount)} · 调整当前余额后将自动校准期初余额。", small = true)
                }
                OutlinedTextField(note, { note = it.take(200) }, Modifier.fillMaxWidth(), label = { Text("备注（可选）") }, singleLine = true)
                if (existing != null) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        LinkButton(onClick = { model.toggleArchiveAccount(existing.account.id); dismiss() }) {
                            Text(if (existing.account.flag) "恢复启用" else "归档账户")
                        }
                        LinkButton(onClick = { confirmDelete = true }) {
                            Text("删除账户", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        },
        confirmButton = {
            LinkButton(enabled = valid, onClick = {
                saving = true
                model.saveAccount(
                    existing = existing?.account,
                    name = name,
                    type = type,
                    targetBalanceCents = if (balanceUnchanged) null else parsedBalance,
                    note = note,
                ) { ok ->
                    saving = false
                    if (ok) dismiss()
                }
            }) { Text("保存") }
        },
        dismissButton = { LinkButton(onClick = dismiss, enabled = !saving) { Text("取消") } },
    )

    if (confirmDelete && existing != null) {
        val warn = if (existing.transactionCount > 0) {
            "「${existing.account.title}」关联有 ${existing.transactionCount} 笔账单。删除后账单会保留并转为未指定账户，若想保留归属建议优先归档。"
        } else {
            "确定要删除账户「${existing.account.title}」？"
        }
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("删除账户？") },
            text = { Text(warn) },
            confirmButton = {
                LinkButton(onClick = {
                    model.delete(existing.account)
                    confirmDelete = false
                    dismiss()
                }) { Text("确认删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { LinkButton(onClick = { confirmDelete = false }) { Text("取消") } },
        )
    }
}

@Composable
fun FinanceImportScreen(snapshot: Snapshot, model: WorkbenchModel, nav: NavController) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val activeAccounts = remember(snapshot) { snapshot.selectableAccounts().filterNot { it.flag } }
    val batches = snapshot[Kind.FINANCE_IMPORT]

    var showPaste by rememberSaveable { mutableStateOf(false) }
    var pasteText by rememberSaveable { mutableStateOf("") }
    var preview by remember { mutableStateOf<FinanceImportPreview?>(null) }
    var skipDuplicates by rememberSaveable { mutableStateOf(true) }
    var fallbackAccountId by rememberSaveable { mutableStateOf("") }
    var importing by remember { mutableStateOf(false) }
    var revertingBatch by remember { mutableStateOf<Entry?>(null) }

    LaunchedEffect(activeAccounts) {
        if (fallbackAccountId.isNotEmpty() && activeAccounts.none { it.id == fallbackAccountId }) {
            fallbackAccountId = ""
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val loaded = withContext(Dispatchers.IO) { readCsvFromUri(context.contentResolver, uri) }
            loaded.onSuccess { (name, text) ->
                preview = parseFinanceCsv(text, name, snapshot)
            }.onFailure { err ->
                model.notify(err.message ?: "无法读取所选 CSV 文件")
            }
        }
    }

    Page("导入账单", back = { nav.popBackStack() }) {
        Panel {
            SectionTitle("选择账单来源")
            Muted("支持标准 CSV 列：日期、类型、分类、金额、账户、标题、备注。单次最多导入 $FINANCE_IMPORT_MAX_ROWS 笔。", small = true)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PrimaryButton(onClick = {
                    picker.launch(arrayOf("text/csv", "text/comma-separated-values", "text/plain", "application/csv"))
                }, enabled = !importing) { Text("选择 CSV 文件") }
                OutlineButton(onClick = { showPaste = !showPaste }, enabled = !importing) {
                    Text(if (showPaste) "收起文本" else "粘贴 CSV 文本")
                }
            }
            if (showPaste) {
                OutlinedTextField(
                    value = pasteText,
                    onValueChange = { pasteText = it.take(FINANCE_IMPORT_MAX_BYTES / 2) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("粘贴 CSV 内容") },
                    minLines = 5,
                    maxLines = 10,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LinkButton(onClick = { pasteText = financeSampleCsv(LocalDate.now()) }) { Text("填入格式示例") }
                    PrimaryButton(
                        onClick = { preview = parseFinanceCsv(pasteText, "粘贴文本导入", snapshot) },
                        enabled = pasteText.isNotBlank() && !importing,
                    ) { Text("生成预览") }
                }
            }
        }

        preview?.let { current ->
            var shownRows by remember(current) { mutableStateOf(20) }
            var shownIssues by remember(current) { mutableStateOf(5) }
            val reviewedRows = remember(current, snapshot, fallbackAccountId) {
                snapshot.reviewFinanceImport(current.validRows, fallbackAccountId)
            }
            val duplicateCount = reviewedRows.count { it.duplicate }
            val effectiveRows = reviewedRows.filter { !skipDuplicates || !it.duplicate }
            val hasUnmatchedAccount = reviewedRows.any { it.matchedAccountId.isEmpty() }

            Panel {
                SectionTitle("导入预览 · ${current.sourceName}")
                Muted("扫描 ${current.totalDataRows} 行 · 可导入 ${current.validRows.size} 笔 · 跳过异常 ${current.issues.size} 行 · 疑似重复 $duplicateCount 笔")
                if (current.truncated) {
                    Text("文件内容超过 $FINANCE_IMPORT_MAX_ROWS 行上限，已仅解析前 $FINANCE_IMPORT_MAX_ROWS 行。",
                        color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                }
                if (duplicateCount > 0) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("跳过疑似重复账单", fontWeight = FontWeight.SemiBold)
                            Muted("账户、日期、类型、金额和标题均相同的条目会标记为疑似重复。", small = true)
                        }
                        HcSwitch(checked = skipDuplicates, onCheckedChange = { skipDuplicates = it })
                    }
                }
                if (hasUnmatchedAccount && activeAccounts.isNotEmpty()) {
                    SectionTitle("未匹配账户时默认归入")
                    val labels = listOf("不指定") + activeAccounts.map { it.title }
                    val selectedName = activeAccounts.firstOrNull { it.id == fallbackAccountId }?.title ?: "不指定"
                    ScrollChips(labels, selectedName) { chosen ->
                        fallbackAccountId = activeAccounts.firstOrNull { it.title == chosen }?.id.orEmpty()
                    }
                }
                if (current.validRows.isNotEmpty()) {
                    HcInsetDivider()
                    reviewedRows.take(shownRows).forEach { row ->
                        val accountTag = when {
                            row.matchedAccountId.isNotEmpty() -> row.accountName
                            fallbackAccountId.isNotEmpty() -> activeAccounts.firstOrNull { it.id == fallbackAccountId }?.title ?: "不指定"
                            row.accountName.isNotEmpty() -> "${row.accountName}(未匹配)"
                            else -> "未指定账户"
                        }
                        val dupLabel = if (row.duplicate) " · 疑似重复" else ""
                        Muted(
                            "第${row.lineNumber}行 · ${row.day} · ${row.type} ${formatMoney(row.amount)} · ${row.category} · ${row.title} · $accountTag$dupLabel",
                            small = true,
                        )
                    }
                    if (reviewedRows.size > shownRows) {
                        LinkButton(onClick = { shownRows += 20 }) {
                            Text("继续查看，剩余 ${reviewedRows.size - shownRows} 笔")
                        }
                    }
                }
                if (current.issues.isNotEmpty()) {
                    HcInsetDivider()
                    Text("异常跳过详情（共 ${current.issues.size} 条）", fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.error)
                    current.issues.take(shownIssues).forEach { issue ->
                        Muted("第${issue.lineNumber}行 · ${issue.reason}", small = true)
                    }
                    if (current.issues.size > shownIssues) {
                        LinkButton(onClick = { shownIssues += 20 }) { Text("查看更多异常") }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PrimaryButton(
                        onClick = {
                            importing = true
                            model.commitFinanceImport(current.copy(validRows = reviewedRows), skipDuplicates, fallbackAccountId) { imported ->
                                importing = false
                                if (imported > 0) {
                                    preview = null
                                    pasteText = ""
                                }
                            }
                        },
                        enabled = effectiveRows.isNotEmpty() && !importing,
                    ) { Text(if (importing) "导入中…" else "确认导入（${effectiveRows.size} 笔）") }
                    OutlineButton(onClick = { preview = null }, enabled = !importing) { Text("清除预览") }
                }
            }
        }

        SectionTitle("导入批次记录")
        if (batches.isEmpty()) {
            Empty(AppIcons.History, "暂无导入记录", "确认导入 CSV 账单后，可在此核对或整批撤销。")
        } else {
            batches.take(30).forEach { batch ->
                val active = batch.tag == "active"
                Panel {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(batch.title, fontWeight = FontWeight.SemiBold)
                            Muted("${batch.day} · 共 ${batch.amount} 笔 · ${if (active) "已导入" else "已撤销"} · ${formatTime(batch.createdAt)}", small = true)
                        }
                        if (active) {
                            OutlineButton(onClick = { revertingBatch = batch }) { Text("撤销导入") }
                        }
                    }
                }
            }
        }
    }

    revertingBatch?.let { batch ->
        AlertDialog(
            onDismissRequest = { revertingBatch = null },
            title = { Text("撤销这次导入？") },
            text = { Text("将从本机账本中删除「${batch.title}」本次导入的 ${batch.amount} 笔收支记录。如有记录已修改或缺失，整批都将保留。") },
            confirmButton = {
                LinkButton(onClick = {
                    model.revertFinanceImport(batch.id)
                    revertingBatch = null
                }) { Text("确认撤销", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { LinkButton(onClick = { revertingBatch = null }) { Text("取消") } },
        )
    }
}

private fun readCsvFromUri(resolver: android.content.ContentResolver, uri: Uri): Result<Pair<String, String>> = runCatching {
    val displayName = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0) else null
    } ?: "导入账单.csv"
    val bytes = resolver.openInputStream(uri)?.use { stream ->
        val buffer = ByteArray(8192)
        val out = ByteArrayOutputStream()
        while (true) {
            val read = stream.read(buffer)
            if (read <= 0) break
            out.write(buffer, 0, read)
            if (out.size() > FINANCE_IMPORT_MAX_BYTES) error("文件超过 512 KB 上限，请拆分后导入")
        }
        out.toByteArray()
    } ?: error("无法打开所选文件")
    val text = decodeTextSmart(bytes)
    if (text.isBlank()) error("所选文件内容为空")
    displayName to text
}
