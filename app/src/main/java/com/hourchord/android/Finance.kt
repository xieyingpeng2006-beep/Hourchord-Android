package com.hourchord.android

import java.math.BigDecimal
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.time.LocalDate
import java.time.YearMonth

const val FINANCE_BUDGET_OPTION = "finance.budget"
const val FINANCE_IMPORT_MAX_ROWS = 500
const val FINANCE_IMPORT_MAX_BYTES = 512 * 1024

val financeExpenseCategories = listOf("吃饭", "交通", "购物", "娱乐", "房租", "看病", "学习", "其他")
val financeIncomeCategories = listOf("工资", "奖金", "兼职", "理财", "其他")
val financeAccountTypes = listOf("现金", "借记卡", "信用卡", "电子钱包", "其他")
val defaultAccountPresets = listOf("现金" to "现金", "借记卡" to "借记卡", "微信" to "电子钱包", "支付宝" to "电子钱包")

fun financeCategoriesFor(type: String): List<String> =
    if (type == "收入") financeIncomeCategories else financeExpenseCategories

fun Entry.financeCategory(): String = reminder.ifBlank { "其他" }

/** 解析带符号且精确到分的金额（允许 0、正数、负数，最多 9 位整数和 2 位小数）。 */
fun parseSignedCents(value: String): Long? {
    val trimmed = value.trim()
    if (!trimmed.matches(Regex("^[+-]?\\d{1,9}(?:\\.\\d{1,2})?$"))) return null
    return runCatching { BigDecimal(trimmed).movePointRight(2).longValueExact() }.getOrNull()
}

/** 规范格式化金额：负号始终置于货币符号之前（如 -¥12.34）。 */
fun formatMoney(cents: Long, showPlus: Boolean = false): String = formatMoney(BigInteger.valueOf(cents), showPlus)

fun formatMoney(cents: BigInteger, showPlus: Boolean = false): String {
    val plain = BigDecimal(cents, 2).abs().toPlainString()
    return when {
        cents.signum() < 0 -> "-¥$plain"
        cents.signum() > 0 && showPlus -> "+¥$plain"
        else -> "¥$plain"
    }
}

/** 将分值转换为适合回填输入框的简洁十进制字符串。 */
fun centsToEditable(cents: Long): String =
    if (cents == 0L) "0" else BigDecimal.valueOf(cents, 2).stripTrailingZeros().toPlainString()

fun centsToEditable(cents: BigInteger): String = BigDecimal(cents, 2).stripTrailingZeros().toPlainString()

data class AccountSummary(
    val account: Entry,
    val balance: BigInteger,
    val transactionCount: Int,
)

/** 汇总各账户的实时余额（期初余额 + 关联收入 - 关联支出）及关联流水笔数。 */
fun Snapshot.accountSummaries(): List<AccountSummary> {
    val stats = HashMap<String, Pair<BigInteger, Int>>()
    get(Kind.FINANCE).forEach { txn ->
        if (txn.parent.isEmpty()) return@forEach
        val amount = BigInteger.valueOf(txn.amount)
        val delta = if (txn.tag == "收入") amount else amount.negate()
        val current = stats[txn.parent] ?: (BigInteger.ZERO to 0)
        stats[txn.parent] = (current.first + delta) to (current.second + 1)
    }
    return get(Kind.ACCOUNT)
        .sortedWith(compareBy<Entry> { it.flag }.thenBy { it.createdAt })
        .map { account ->
            val (delta, count) = stats[account.id] ?: (BigInteger.ZERO to 0)
            AccountSummary(account, BigInteger.valueOf(account.amount) + delta, count)
        }
}

/** 获取可选账户列表：活跃账户在前；编辑旧账单时追加其关联的已归档账户以防丢失选择。 */
fun Snapshot.selectableAccounts(historicalAccountId: String = ""): List<Entry> {
    val accounts = get(Kind.ACCOUNT).sortedBy { it.createdAt }
    val active = accounts.filterNot { it.flag }
    val historical = historicalAccountId.takeIf { it.isNotEmpty() }
        ?.let { id -> accounts.firstOrNull { it.id == id && it.flag } }
    return if (historical != null) active + historical else active
}

/** 根据用户校准的目标当前余额反算期初余额，避免破坏历史流水核算。 */
fun adjustedOpeningBalance(currentOpening: Long, currentBalance: BigInteger, targetBalance: Long): Long? {
    val opening = BigInteger.valueOf(currentOpening) + BigInteger.valueOf(targetBalance) - currentBalance
    return if (opening.bitLength() <= 63) opening.toLong() else null
}

enum class BudgetStatus(val label: String) {
    UNSET("未设置预算"),
    NORMAL("预算内"),
    WARNING("接近上限"),
    EXHAUSTED("已用完"),
    EXCEEDED("已超支"),
}

data class BudgetUsage(
    val limit: Long,
    val spent: Long,
    val remaining: Long,
    val percent: Int,
    val progress: Float,
    val status: BudgetStatus,
)

/** 使用整数分精确评估预算使用进度与预警状态。 */
fun evaluateBudget(spent: Long, limit: Long): BudgetUsage {
    if (limit <= 0L) return BudgetUsage(0L, spent, 0L, 0, 0f, BudgetStatus.UNSET)
    val used = BigInteger.valueOf(spent.coerceAtLeast(0L))
    val cap = BigInteger.valueOf(limit)
    val percent = ((used * BigInteger.valueOf(100L) + cap.shiftRight(1)) / cap)
        .min(BigInteger.valueOf(9999L)).toInt()
    val status = when {
        spent > limit -> BudgetStatus.EXCEEDED
        spent == limit -> BudgetStatus.EXHAUSTED
        used * BigInteger.valueOf(5L) >= cap.shiftLeft(2) -> BudgetStatus.WARNING
        else -> BudgetStatus.NORMAL
    }
    return BudgetUsage(
        limit = limit,
        spent = spent,
        remaining = limit - spent,
        percent = percent,
        progress = percent.coerceIn(0, 100) / 100f,
        status = status,
    )
}

fun Snapshot.monthlyBudget(): Long =
    option(FINANCE_BUDGET_OPTION).toLongOrNull()?.takeIf { it > 0L } ?: 0L

data class CategoryShare(val category: String, val amount: Long, val ratio: Float)

data class MonthFinanceSummary(
    val month: YearMonth,
    val income: Long,
    val expense: Long,
    val net: Long,
    val budget: BudgetUsage,
    val expenseShares: List<CategoryShare>,
    val transactions: List<Entry>,
)

/** 统计指定月份的收支总额、净收支、预算状态、支出分类占比及倒序流水。 */
fun Snapshot.monthFinanceSummary(month: YearMonth): MonthFinanceSummary {
    val prefix = month.toString()
    val monthly = get(Kind.FINANCE)
        .filter { it.day.startsWith(prefix) }
        .sortedWith(compareByDescending<Entry> { it.day }.thenByDescending { it.createdAt })
    var income = 0L
    var expense = 0L
    val categoryTotals = LinkedHashMap<String, Long>()
    monthly.forEach { txn ->
        if (txn.tag == "收入") {
            income += txn.amount
        } else {
            expense += txn.amount
            val category = txn.financeCategory()
            categoryTotals[category] = (categoryTotals[category] ?: 0L) + txn.amount
        }
    }
    val shares = if (expense <= 0L) emptyList() else {
        categoryTotals.entries
            .sortedByDescending { it.value }
            .map { (category, amount) ->
                CategoryShare(category, amount, (amount.toDouble() / expense.toDouble()).toFloat().coerceIn(0f, 1f))
            }
    }
    return MonthFinanceSummary(
        month = month,
        income = income,
        expense = expense,
        net = income - expense,
        budget = evaluateBudget(expense, monthlyBudget()),
        expenseShares = shares,
        transactions = monthly,
    )
}

data class FinanceImportRow(
    val lineNumber: Int,
    val day: String,
    val type: String,
    val category: String,
    val amount: Long,
    val title: String,
    val body: String,
    val accountName: String,
    val matchedAccountId: String,
    val duplicate: Boolean,
    val effectiveAccountId: String = matchedAccountId,
)

data class FinanceImportIssue(val lineNumber: Int, val reason: String)

data class FinanceImportPreview(
    val sourceName: String,
    val totalDataRows: Int,
    val validRows: List<FinanceImportRow>,
    val issues: List<FinanceImportIssue>,
    val truncated: Boolean,
)

/** 智能解码文本字节流：优先识别 BOM（UTF-8/UTF-16），无 BOM 时严格尝试 UTF-8，失败自动回退 GB18030。 */
fun decodeTextSmart(bytes: ByteArray): String {
    if (bytes.isEmpty()) return ""
    if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
        return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
    }
    if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
        return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
    }
    if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
        return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
    }
    return try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    } catch (_: CharacterCodingException) {
        val gb = runCatching { Charset.forName("GB18030") }.getOrElse { Charsets.UTF_8 }
        String(bytes, gb)
    }
}

private val dateLinePattern = Regex("^(\\d{4})[-/.](\\d{1,2})[-/.](\\d{1,2})(?:[ T]\\d{1,2}:\\d{2}(?::\\d{2})?)?$")

private fun normalizeImportDate(raw: String): String? {
    val match = dateLinePattern.matchEntire(raw.trim()) ?: return null
    val year = match.groupValues[1].toIntOrNull() ?: return null
    val month = match.groupValues[2].toIntOrNull() ?: return null
    val day = match.groupValues[3].toIntOrNull() ?: return null
    val time = raw.trim().dropWhile { it != ' ' && it != 'T' }.drop(1)
    if (time.isNotEmpty()) {
        val parts = time.split(':').map { it.toInt() }
        if (parts[0] !in 0..23 || parts[1] !in 0..59 || (parts.getOrNull(2) ?: 0) !in 0..59) return null
    }
    return runCatching { LocalDate.of(year, month, day).toString() }.getOrNull()
}

private fun normalizeImportType(raw: String): String? = when (raw.trim().lowercase()) {
    "支出", "expense", "out", "spend" -> "支出"
    "收入", "income", "in", "earn" -> "收入"
    else -> null
}

private val importAmountPattern = Regex(
    """(?:RMB|CNY|[¥￥])?[ \t]*\+?([0-9]{1,9}|[0-9]{1,3}(?:,[0-9]{3}){1,2})(?:\.([0-9]{1,2}))?""",
    RegexOption.IGNORE_CASE,
)

private fun normalizeImportAmount(raw: String): Long? {
    val match = importAmountPattern.matchEntire(raw.trim()) ?: return null
    val whole = match.groupValues[1].replace(",", "")
    val fraction = match.groupValues[2]
    return parseCents(if (fraction.isEmpty()) whole else "$whole.$fraction")
}

private val completedImportStatuses = setOf(
    "支付成功", "交易成功", "交易完成", "收款成功", "已收款", "已支付", "已完成", "已到账", "已入账",
    "对方已收钱", "已转账", "已存入零钱", "success", "completed", "paid", "settled",
)

private val expenseAliases = mapOf(
    "餐饮" to "吃饭", "饮食" to "吃饭", "美食" to "吃饭", "三餐" to "吃饭", "外卖" to "吃饭",
    "出行" to "交通", "打车" to "交通", "公交" to "交通", "地铁" to "交通", "高铁" to "交通", "加油" to "交通",
    "网购" to "购物", "日用" to "购物", "服饰" to "购物",
    "电影" to "娱乐", "游戏" to "娱乐", "旅游" to "娱乐", "聚会" to "娱乐",
    "住房" to "房租", "租房" to "房租", "水电" to "房租", "物业" to "房租",
    "医疗" to "看病", "买药" to "看病", "体检" to "看病",
    "教育" to "学习", "书籍" to "学习", "培训" to "学习", "课程" to "学习",
)

private val incomeAliases = mapOf(
    "薪资" to "工资", "月薪" to "工资", "发薪" to "工资",
    "年终奖" to "奖金", "绩效" to "奖金",
    "外快" to "兼职", "副业" to "兼职",
    "基金" to "理财", "利息" to "理财", "分红" to "理财", "股票" to "理财",
)

private fun resolveCategoryAndNote(rawCategory: String, type: String, rawNote: String): Pair<String, String> {
    val trimmed = rawCategory.trim()
    val allowed = financeCategoriesFor(type)
    val alias = if (type == "收入") incomeAliases[trimmed] else expenseAliases[trimmed]
    val resolved = when {
        trimmed in allowed -> trimmed
        alias != null -> alias
        else -> "其他"
    }
    val extraNote = if (trimmed.isNotEmpty() && resolved == "其他" && trimmed != "其他") {
        "[原分类:$trimmed]"
    } else ""
    val mergedNote = listOf(extraNote, rawNote.trim()).filter { it.isNotEmpty() }.joinToString(" · ").take(600)
    return resolved to mergedNote
}

/** 按 RFC-4180 规则解析单行 CSV（支持双引号包围与双引号转义）。 */
fun parseCsvLine(line: String): List<String> {
    val cells = ArrayList<String>()
    val current = StringBuilder()
    var inQuotes = false
    var i = 0
    while (i < line.length) {
        val ch = line[i]
        if (inQuotes) {
            if (ch == '"') {
                if (i + 1 < line.length && line[i + 1] == '"') {
                    current.append('"')
                    i++
                } else {
                    inQuotes = false
                }
            } else {
                current.append(ch)
            }
        } else {
            when (ch) {
                '"' -> inQuotes = true
                ',' -> {
                    cells.add(current.toString().trim())
                    current.setLength(0)
                }
                else -> current.append(ch)
            }
        }
        i++
    }
    cells.add(current.toString().trim())
    return cells
}

/** RFC-4180 完整多行记录结构（startLine 为 1-based 物理起始行号）。 */
internal data class CsvParsedRecord(
    val startLine: Int,
    val cells: List<String>,
    val malformed: Boolean = false,
)

private fun trimCsvCell(raw: String): String =
    raw.trim { it == ' ' || it == '\t' || it == '\n' }

/**
 * 按 RFC-4180 解析完整多行 CSV 文本：
 * - 统一把 CRLF / CR 规整为 LF；
 * - 引号内保留真实换行，双写引号还原为单个双引号；
 * - 忽略全空行；
 * - 未闭合引号或闭合引号后出现非法残缺字符时整条标记 malformed = true，绝不误当作完整有效行。
 */
internal fun parseCsvRecords(rawText: String): List<CsvParsedRecord> {
    val text = rawText.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
    val records = ArrayList<CsvParsedRecord>()
    val n = text.length
    var i = 0
    var lineNo = 1

    while (i < n) {
        val recordStartLine = lineNo
        val cells = ArrayList<String>()
        val cell = StringBuilder()
        var inQuotes = false
        var sawQuote = false
        var afterClosingQuote = false
        var malformed = false
        var recordEnded = false

        while (i < n && !recordEnded) {
            val ch = text[i]
            if (inQuotes) {
                when (ch) {
                    '"' -> {
                        if (i + 1 < n && text[i + 1] == '"') {
                            cell.append('"')
                            i += 2
                        } else {
                            inQuotes = false
                            afterClosingQuote = true
                            i++
                        }
                    }
                    '\n' -> {
                        cell.append('\n')
                        lineNo++
                        i++
                    }
                    else -> {
                        cell.append(ch)
                        i++
                    }
                }
            } else if (afterClosingQuote) {
                when (ch) {
                    ' ', '\t' -> i++
                    ',' -> {
                        cells.add(trimCsvCell(cell.toString()))
                        cell.setLength(0)
                        sawQuote = false
                        afterClosingQuote = false
                        i++
                    }
                    '\n' -> {
                        cells.add(trimCsvCell(cell.toString()))
                        lineNo++
                        i++
                        recordEnded = true
                    }
                    else -> {
                        malformed = true
                        // 跳过当前异常记录直至下一换行，避免污染后续行
                        while (i < n && text[i] != '\n') i++
                        if (i < n && text[i] == '\n') {
                            lineNo++
                            i++
                        }
                        recordEnded = true
                    }
                }
            } else {
                when (ch) {
                    '"' -> {
                        if (cell.all { it == ' ' || it == '\t' } && !sawQuote) {
                            cell.setLength(0)
                            inQuotes = true
                            sawQuote = true
                            i++
                        } else {
                            malformed = true
                            while (i < n && text[i] != '\n') i++
                            if (i < n && text[i] == '\n') {
                                lineNo++
                                i++
                            }
                            recordEnded = true
                        }
                    }
                    ',' -> {
                        cells.add(trimCsvCell(cell.toString()))
                        cell.setLength(0)
                        sawQuote = false
                        i++
                    }
                    '\n' -> {
                        cells.add(trimCsvCell(cell.toString()))
                        lineNo++
                        i++
                        recordEnded = true
                    }
                    else -> {
                        cell.append(ch)
                        i++
                    }
                }
            }
        }

        if (!recordEnded) {
            if (inQuotes) {
                malformed = true
            }
            cells.add(trimCsvCell(cell.toString()))
        }

        if (malformed) {
            records.add(CsvParsedRecord(recordStartLine, cells, malformed = true))
        } else if (cells.any { it.isNotEmpty() }) {
            records.add(CsvParsedRecord(recordStartLine, cells, malformed = false))
        }
    }
    return records
}

private data class CsvColumnMap(
    val day: Int,
    val type: Int,
    val category: Int,
    val amount: Int,
    val account: Int,
    val title: Int,
    val body: Int,
    val statuses: List<Int> = emptyList(),
)

private fun normalizeCsvHeader(raw: String): String =
    raw.trim().lowercase()
        .replace(" ", "")
        .replace("\t", "")
        .replace("（", "(")
        .replace("）", ")")

private fun detectCsvColumns(headerCells: List<String>, requireDayAndAmount: Boolean = false): CsvColumnMap? {
    val normalized = headerCells.map(::normalizeCsvHeader)
    val dayIdx = normalized.indexOfFirst {
        it in setOf("日期", "date", "时间", "交易时间", "交易日期", "记账时间", "记账日期", "创建时间", "付款时间")
    }
    val typeIdx = normalized.indexOfFirst {
        it in setOf("类型", "type", "收支", "收/支", "收支类型", "交易方向", "资金流向")
    }
    val amountIdx = normalized.indexOfFirst {
        it in setOf("金额", "amount", "金额(元)", "交易金额", "金额/元")
    }
    val categoryIdx = normalized.indexOfFirst {
        it in setOf("分类", "category", "类别", "交易类型", "交易分类", "消费分类", "账单分类")
    }
    val accountIdx = normalized.indexOfFirst {
        it in setOf("账户", "account", "支付方式", "收/付款方式", "收付款方式", "资金渠道")
    }
    val primaryTitleIdx = normalized.indexOfFirst {
        it in setOf("标题", "title", "名称", "摘要", "商品", "商品说明", "商品名称")
    }
    val titleIdx = if (primaryTitleIdx >= 0) primaryTitleIdx else normalized.indexOfFirst { it == "交易对方" }
    val bodyIdx = normalized.indexOfFirst {
        it in setOf("备注", "note", "body", "说明", "交易备注", "附言")
    }
    if (requireDayAndAmount && (dayIdx < 0 || amountIdx < 0)) return null
    val hasKeyColumn = dayIdx >= 0 || typeIdx >= 0 || amountIdx >= 0
    val hits = listOf(dayIdx, typeIdx, amountIdx, categoryIdx, accountIdx, titleIdx, bodyIdx).count { it >= 0 }
    if (!hasKeyColumn || hits < 2) return null
    val statuses = normalized.indices.filter {
        normalized[it] in setOf("当前状态", "交易状态", "支付状态", "订单状态", "状态", "status", "transactionstatus", "paymentstatus")
    }
    return CsvColumnMap(dayIdx, typeIdx, categoryIdx, amountIdx, accountIdx, titleIdx, bodyIdx, statuses)
}

private val defaultCsvColumns = CsvColumnMap(day = 0, type = 1, category = 2, amount = 3, account = 4, title = 5, body = 6)

/** Bind the ordered IDs to exactly the rows that the user approved, without duplicating bill text. */
internal fun financeBatchBody(rows: List<Entry>): String {
    val hash = java.security.MessageDigest.getInstance("SHA-256")
    fun field(value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        hash.update(ByteBuffer.allocate(4).putInt(bytes.size).array())
        hash.update(bytes)
    }
    for (row in rows) {
        field(row.id)
        field(row.title)
        field(row.body)
        field(row.tag)
        field(row.day)
        field(row.parent)
        field(row.amount.toString())
        field(row.flag.toString())
        field(row.createdAt.toString())
        field(row.updatedAt.toString())
        field(row.reminder)
        field(row.reminderSetAt.toString())
    }
    val digest = java.util.Base64.getEncoder().encodeToString(hash.digest())
    return "v2:$digest\n" + rows.joinToString("\n") { it.id }
}

internal fun financeBatchForUndo(batch: Entry, lookup: (String) -> Entry?): List<Entry>? {
    if (batch.kind != Kind.FINANCE_IMPORT || batch.tag != "active" ||
        batch.amount !in 1L..FINANCE_IMPORT_MAX_ROWS.toLong()) return null
    val signed = batch.body.startsWith("v2:")
    val ids = (if (signed) batch.body.substringAfter('\n', "") else batch.body).lines()
    if (ids.size.toLong() != batch.amount || ids.any { it.isBlank() } || ids.distinct().size != ids.size) return null
    val rows = ids.mapIndexed { index, id ->
        val row = lookup(id)?.takeIf { it.kind == Kind.FINANCE && it.id == id } ?: return null
        // Legacy batches only saved IDs. Both timestamps must match the original insertion order.
        val insertedAt = batch.createdAt - batch.amount + index
        if (row.createdAt != insertedAt || row.updatedAt != insertedAt) return null
        row
    }
    return rows.takeIf { !signed || financeBatchBody(it) == batch.body }
}

private data class FinanceDuplicateKey(val day: String, val type: String, val amount: Long, val title: String, val accountId: String)

fun Snapshot.reviewFinanceImport(rows: List<FinanceImportRow>, fallbackAccountId: String = ""): List<FinanceImportRow> {
    val seen = get(Kind.FINANCE).mapTo(HashSet()) {
        FinanceDuplicateKey(it.day, it.tag, it.amount, it.title, it.parent)
    }
    val accounts = get(Kind.ACCOUNT).sortedWith(compareBy<Entry> { it.flag }.thenBy { it.createdAt })
    val byName = accounts.asReversed().associateBy { it.title.trim() }
    val fallback = accounts.firstOrNull { it.id == fallbackAccountId && !it.flag }?.id.orEmpty()
    return rows.map { row ->
        val matched = byName[row.accountName]?.id.orEmpty()
        val target = matched.ifEmpty { fallback }
        val key = FinanceDuplicateKey(row.day, row.type, row.amount, row.title, target)
        row.copy(matchedAccountId = matched, effectiveAccountId = target, duplicate = !seen.add(key))
    }
}

/** 解析 CSV 账单文本为预览结构，执行完整 RFC-4180 多行解析、多表头识别、校验、分类映射及去重。 */
fun parseFinanceCsv(rawText: String, sourceName: String, snapshot: Snapshot): FinanceImportPreview {
    val records = parseCsvRecords(rawText)
    if (records.isEmpty()) {
        return FinanceImportPreview(sourceName, 0, emptyList(), listOf(FinanceImportIssue(1, "内容为空")), false)
    }

    // 优先找完整表头，避免前言中的“日期,类型”等字样抢占映射。
    val headerIdx = records.take(20).indexOfFirst {
        !it.malformed && detectCsvColumns(it.cells, requireDayAndAmount = true) != null
    }
    val header = records.getOrNull(headerIdx)?.cells
    val columns = header?.let { detectCsvColumns(it, requireDayAndAmount = true) } ?: defaultCsvColumns
    val dataRecords = records.drop(headerIdx + 1)
    val width = header?.size
    val possibleThousandsTail = Regex("""[0-9]{3}(?:\.[0-9]{1,2})?""")

    val validRows = ArrayList<FinanceImportRow>()
    val issues = ArrayList<FinanceImportIssue>()
    var truncated = false
    var processed = 0

    for (record in dataRecords) {
        if (processed >= FINANCE_IMPORT_MAX_ROWS) {
            truncated = true
            break
        }
        processed++
        val lineNo = record.startLine
        if (record.malformed) {
            issues.add(FinanceImportIssue(lineNo, "引号未闭合或 CSV 格式异常"))
            continue
        }
        val cells = record.cells
        fun cell(index: Int): String = if (index in cells.indices) cells[index] else ""

        // 无表头模板允许省略尾部可选字段，但数字拆进账户列时不能猜测。
        val shifted = width == null && possibleThousandsTail.matches(cell(columns.account)) &&
            cell(columns.amount).lastOrNull()?.isDigit() == true
        if (if (width == null) cells.size !in 4..7 || shifted else cells.size != width) {
            issues.add(FinanceImportIssue(lineNo, "列数异常，请核对分隔符和金额中的千分位逗号"))
            continue
        }
        val unsettled = columns.statuses.map { cell(it).trim() }.firstOrNull {
            it.lowercase() !in completedImportStatuses
        }
        if (unsettled != null) {
            val reason = when {
                unsettled.contains("退款") || unsettled.contains("退回") -> "退款需单独核对"
                unsettled.contains("关闭") || unsettled.contains("失败") || unsettled.contains("取消") -> "交易未完成"
                else -> "交易状态需核对"
            }
            issues.add(FinanceImportIssue(lineNo, "$reason「${unsettled.take(40)}」"))
            continue
        }
        val rawDay = cell(columns.day)
        val rawType = cell(columns.type)
        val rawAmount = cell(columns.amount)
        if (rawDay.isEmpty() && rawType.isEmpty() && rawAmount.isEmpty()) {
            issues.add(FinanceImportIssue(lineNo, "关键列缺失"))
            continue
        }
        val day = normalizeImportDate(rawDay)
        if (day == null) {
            issues.add(FinanceImportIssue(lineNo, "日期格式无效「$rawDay」"))
            continue
        }
        val type = normalizeImportType(rawType)
        if (type == null) {
            issues.add(FinanceImportIssue(lineNo, "收支类型无效「$rawType」"))
            continue
        }
        val amount = normalizeImportAmount(rawAmount)
        if (amount == null) {
            issues.add(FinanceImportIssue(lineNo, "金额无效「$rawAmount」"))
            continue
        }

        val rawCategory = cell(columns.category)
        val rawNote = cell(columns.body)
        val (category, body) = resolveCategoryAndNote(rawCategory, type, rawNote)
        val title = cell(columns.title).replace('\n', ' ').trim().ifBlank { category }.take(120)
        val accountName = cell(columns.account).replace('\n', ' ').trim()
        validRows.add(
            FinanceImportRow(
                lineNumber = lineNo,
                day = day,
                type = type,
                category = category,
                amount = amount,
                title = title,
                body = body,
                accountName = accountName,
                matchedAccountId = "",
                duplicate = false,
            )
        )
    }

    return FinanceImportPreview(
        sourceName = sourceName,
        totalDataRows = processed,
        validRows = snapshot.reviewFinanceImport(validRows),
        issues = issues,
        truncated = truncated,
    )
}

fun financeSampleCsv(today: LocalDate): String = buildString {
    appendLine("日期,类型,分类,金额,账户,标题,备注")
    appendLine("$today,支出,吃饭,36.50,微信,工作午餐,公司食堂")
    appendLine("$today,支出,交通,12.00,支付宝,地铁通勤,")
    append("$today,收入,奖金,200.00,借记卡,项目激励,阶段达标")
}
