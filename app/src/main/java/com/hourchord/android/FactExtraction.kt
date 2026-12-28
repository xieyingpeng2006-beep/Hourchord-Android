package com.hourchord.android

import java.math.BigDecimal
import java.text.Normalizer
import java.time.LocalDate
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/** Phase 0 仅校验候选，不能由模型声明身份、来源、授权或写入状态。 */
internal data class FactCandidate(
    val subject: String,
    val predicate: String,
    val value: String,
    val cardinality: String,
    val date: LocalDate?,
    val confidence: BigDecimal,
    val openState: String?,
    val sensitivity: String,
)

internal enum class FactVerdict { ACCEPT, CONFIRM, REJECT }

internal data class FactCheck(val verdict: FactVerdict, val candidates: List<FactCandidate> = emptyList())

private val factFields = setOf(
    "subject", "predicate", "object", "cardinality", "event_date", "confidence", "open_state", "sensitivity",
)
private val factDate = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")
private val confirmThreshold = BigDecimal("0.75")
private val anonymousPronouns = setOf("他", "她", "它", "那个", "那位", "对方", "他们", "她们")
private val multiPredicates = setOf("爱好", "疾病", "过敏原", "待办", "掌握语言")
private val singlePredicates = setOf(
    "姓名", "居住地", "家乡", "职业", "交流语言", "起床时间", "办公地点",
    "最喜欢的颜色", "地点", "负责人", "血型", "月租",
)
private val privacyRank = mapOf("public" to 0, "internal" to 1, "secret" to 2)
private val locationPredicates = setOf("居住地", "家乡", "办公地点", "地点")
// 周期只绑定同一分句内紧邻的名词，不能跨事项继承。
private val metaTaskPattern = Regex("""(?:顺便|顺带|请|记得)?(?:帮我|给我)?(?:记下|记一下|记住|记个备忘|记录|保存|提醒我(?:一下)?)(?:来|一下)?""")
private val periodObjectPattern = Regex("""(半年度|年度|季度|月度)([\u4e00-\u9fff]{0,5}?(?:费用|费|账单|报表|报告|总结|预算|计划))""")
private val amountUnitPattern = Regex("""\d+(?:\.\d+)?\s*(?:元|块|万|千|美元|人民币)""")

internal fun factKey(text: String) = Normalizer.normalize(text, Normalizer.Form.NFKC).trim().lowercase(Locale.ROOT)

internal fun localFactCardinality(predicate: String): String? = when (factKey(predicate)) {
    in singlePredicates -> "single"
    in multiPredicates -> "multi"
    else -> null
}

private fun Map<*, *>.factText(name: String, limit: Int): String {
    val text = get(name) as String
    require(text.isNotBlank() && text.codePointCount(0, text.length) <= limit)
    require(text.toByteArray(Charsets.UTF_8).toString(Charsets.UTF_8) == text)
    return text.trim()
}

private fun decodeFact(raw: Any?): FactCandidate {
    val fields = raw as Map<*, *>
    require(fields.keys == factFields)
    val date = (fields["event_date"] as String).takeIf(String::isNotEmpty)?.let {
        require(factDate.matches(it))
        LocalDate.parse(it).also { day -> require(day.year > 0) }
    }
    val state = fields["open_state"]
    require(state == null || state == "open" || state == "waiting" || state == "done")
    val confidence = fields["confidence"] as BigDecimal
    require(confidence >= BigDecimal.ZERO && confidence <= BigDecimal.ONE)
    return FactCandidate(
        subject = fields.factText("subject", 64),
        predicate = fields.factText("predicate", 32),
        value = fields.factText("object", 160),
        cardinality = (fields["cardinality"] as String).also { require(it == "single" || it == "multi") },
        date = date,
        confidence = confidence,
        openState = state as String?,
        sensitivity = (fields["sensitivity"] as String).also { require(it in setOf("public", "internal", "secret")) },
    )
}

// 同名实体由调用方在本机范围内判定。输入有任一坏项即整批拒绝，不修补模型输出。
internal fun checkFactOutput(raw: String, ambiguousSubjects: Set<String> = emptySet()): FactCheck {
    val facts = try {
        val items = MiniJson.parseFactArray(raw)
        require(items.size <= 6)
        items.map(::decodeFact)
    } catch (_: Exception) {
        return FactCheck(FactVerdict.REJECT)
    }
    val ambiguous = ambiguousSubjects.mapTo(mutableSetOf(), ::factKey)
    val groups = facts.groupBy { factKey(it.subject) to factKey(it.predicate) }
    val conflict = groups.values.any { group ->
        group.size > 1 && (group.any { it.cardinality == "single" } ||
            group.distinctBy { factKey(it.value) }.size != group.size)
    }
    val needsReview = conflict || facts.any {
        it.confidence < confirmThreshold || factKey(it.subject) in ambiguous ||
            it.subject in setOf("他", "她", "它", "那个", "对方", "他们", "她们")
    }
    return FactCheck(if (needsReview) FactVerdict.CONFIRM else FactVerdict.ACCEPT, facts)
}

// ---------------------------------------------------------------------------
// §6.5.2 运行时证据链审核（仅看输入、分句证据、候选与当前授权，绝不修补原始输出）
// ---------------------------------------------------------------------------

/** 候选层六态结果。PASSED 仅代表格式与规则核对通过，绝不授予存储、召回或执行权限。 */
internal enum class CandidateOutcome {
    NO_FACT,
    BLOCKED,
    WAITING_RESOURCE,
    FORMAT_FAILED,
    NEEDS_CONFIRM,
    PASSED,
}

internal data class EvidenceAttachment(
    val clauseId: String? = null,
    val clauseSpan: TextSpan? = null,
    val subjectSpan: TextSpan? = null,
    val objectSpan: TextSpan? = null,
    val dateSpan: TextSpan? = null,
    val negationSpans: List<TextSpan> = emptyList(),
)

internal data class CandidateAudit(
    val candidate: FactCandidate,
    val evidence: EvidenceAttachment,
    val issues: List<String> = emptyList(),
    val highRisk: Boolean = false,
)

internal data class PipelineDecision(
    val outcome: CandidateOutcome,
    val rawVerdict: FactVerdict,
    val skipReason: GuidanceSkipReason? = null,
    val audits: List<CandidateAudit> = emptyList(),
    val needsSecondPass: Boolean = false,
    val policyViolation: Boolean = false,
    val hasRawHighRisk: Boolean = false,
    val reasons: List<String> = emptyList(),
)

private fun findObjectSpan(mapped: NormalizedUtf16Map, objText: String, clause: EvidenceClause? = null): TextSpan? {
    val needle = Normalizer.normalize(objText, Normalizer.Form.NFKC).trim()
    if (needle.isEmpty()) return null
    var start = 0
    while (true) {
        val idx = mapped.normalized.indexOf(needle, start)
        if (idx < 0) return null
        val span = mapped.toOriginalSpan(idx, idx + needle.length)
        if (clause == null || (span.start >= clause.span.start && span.end <= clause.span.end)) return span
        start = idx + 1
    }
}

private fun longestCommonSubstringLen(a: String, b: String): Int {
    if (a.isEmpty() || b.isEmpty()) return 0
    var best = 0
    var prev = IntArray(b.length + 1)
    for (ca in a) {
        val curr = IntArray(b.length + 1)
        for (j in 1..b.length) {
            if (ca == b[j - 1]) {
                val v = prev[j - 1] + 1
                curr[j] = v
                if (v > best) best = v
            }
        }
        prev = curr
    }
    return best
}

private fun clauseObjectMatchTier(clauseText: String, objNorm: String): Int {
    if (objNorm.isEmpty() || clauseText.isEmpty()) return 0
    if (objNorm in clauseText) return 3
    val compactObj = objNorm.replace(" ", "")
    val compactClause = clauseText.replace(" ", "")
    if (compactObj in compactClause) return 3
    val core = buildString {
        for (ch in compactObj) {
            if (ch !in "的了把将") append(ch)
        }
    }
    if (core.length < 2) return 0
    if (longestCommonSubstringLen(core, compactClause) < 2) return 0
    val clauseCounts = HashMap<Char, Int>()
    for (ch in compactClause) clauseCounts[ch] = (clauseCounts[ch] ?: 0) + 1
    val objCounts = HashMap<Char, Int>()
    for (ch in core) objCounts[ch] = (objCounts[ch] ?: 0) + 1
    var matchedChars = 0
    for ((ch, cnt) in objCounts) {
        matchedChars += minOf(cnt, clauseCounts[ch] ?: 0)
    }
    val ratio = matchedChars.toDouble() / core.length.toDouble()
    return if (core.length <= 3) {
        if (ratio == 1.0) 2 else 0
    } else {
        if (ratio >= 0.75) 2 else 0
    }
}

private data class ClauseMatchKey(
    val objTier: Int,
    val nonCtx: Int,
    val predMatch: Int,
    val dateMatch: Int,
    val stateMatch: Int,
    val subjMatch: Int,
) : Comparable<ClauseMatchKey> {
    override fun compareTo(other: ClauseMatchKey): Int {
        if (objTier != other.objTier) return objTier.compareTo(other.objTier)
        if (nonCtx != other.nonCtx) return nonCtx.compareTo(other.nonCtx)
        if (predMatch != other.predMatch) return predMatch.compareTo(other.predMatch)
        if (dateMatch != other.dateMatch) return dateMatch.compareTo(other.dateMatch)
        if (stateMatch != other.stateMatch) return stateMatch.compareTo(other.stateMatch)
        return subjMatch.compareTo(other.subjMatch)
    }
}

private val renewalAgreement = Regex("""续租(?:补充)?(?:协议|合同)""")
private val nonHousingRental = Regex("""设备|器材|车辆|汽车|租车|服务器|机器|相机|电脑|场地|工位|展位""")
private val wakeTime = Regex("""(?:[01]\d|2[0-3]):[0-5]\d""")
private val wakeTimeSourceCue = Regex("""[0-9零一二三四五六七八九十两半点分刻:：]|早上|清晨|清早|早晨|早起|起床""")
private val indirectRelation = Regex("""我(?:的)?[\u4e00-\u9fff]{1,4}的(?:朋友|同事|同学|亲戚|熟人)""")
private val relativePrefix = Regex("""(?:姑父|姨父|表舅|表姨|堂叔|堂姑).+""")
private val eventPrefix = Regex("""(?:本次|这次|这场).+(?:展|会|赛|节)""")
private val venueVerb = Regex("""(?:举办|举行|召开)$""")
private val provincialHome = Regex("""(?:老家|家乡|故乡|祖籍)(?:是|在|就在|位于)((?:河北|山西|辽宁|吉林|黑龙江|江苏|浙江|安徽|福建|江西|山东|河南|湖北|湖南|广东|海南|四川|贵州|云南|陕西|甘肃|青海|台湾|广西|内蒙古|西藏|宁夏|新疆)(?:省|自治区|壮族自治区|回族自治区|维吾尔自治区)?[\u4e00-\u9fff]{2,6}?)(?:人|那头|那边|这边|一带|附近|呀|啊|呢)?$""")
private val bloodValue = Regex("""(?i:(?:Rh(?:阴性|阳性|[+-]))?(?:AB|A|B|O)型(?:Rh(?:阴性|阳性|[+-]))?)""")
private val bloodTypeToken = Regex("""(?<![A-Za-z])(AB|A|B|O)(?![A-Za-z])""", RegexOption.IGNORE_CASE)
private val bloodNegPolarity = Regex("""Rh\s*(?:阴性|-)|阴性""", RegexOption.IGNORE_CASE)
private val bloodPosPolarity = Regex("""Rh\s*(?:阳性|\+)|阳性""", RegexOption.IGNORE_CASE)
private val roadLandmarkSuffix = Regex(
    """^(?:[东西南北中]?(?:路|街|大道|大街|巷|胡同|弄|号|桥|站)|园区|工业园区|工业园|高新区|开发区|新区|科技园|软件园|产业园|小区|花园|大厦|广场|大楼|社区|街道|栋|单元|室)"""
)
private val occupationQualifierPrefix = Regex("""(?:实习|见习|助理|代理|副|资深|高级|初级|兼职|储备|临时)$""")
private val chineseNumeralCue = Regex("""[零一二三四五六七八九十百千万两]""")
private val asciiNumberToken = Regex("""\d+(?:\.\d+)?""")
private val numberSkipPatterns = Regex("""\d{4}-\d{1,2}-\d{1,2}|\d{4}年\d{1,2}月\d{1,2}[日号]?|(?:周|星期|礼拜)[一二三四五六日天]|一下|一起|一直|一定|一般|一样|一些|一点|二手|三甲|一居|两居|三居|半年度""")
private val asciiWithUnitToken = Regex("""(\d+(?:\.\d+)?)\s*(万|千|百)?""")
private val chineseNumberToken = Regex("""([零一二两三四五六七八九十百千万]+)(?=[元块毛角分盒份张本瓶斤克个次件箱袋套台双支把条辆间人名位天周月年时分点号楼层室]|小时|分钟|公斤|$)""")
private val todoFunctionChars = setOf('的', '了', '把', '将', '去', '到', '在', '给', '和', '与', '跟', '为', '元', '块')
private val languageAliasGroups: List<Set<String>> = listOf(
    setOf("中文", "汉语", "普通话", "简体中文", "繁体中文", "国语", "华语"),
    setOf("英文", "英语"),
    setOf("日文", "日语"),
    setOf("法文", "法语"),
    setOf("德文", "德语"),
    setOf("韩文", "韩语", "朝鲜语"),
    setOf("俄文", "俄语"),
    setOf("粤语", "广东话", "白话"),
    setOf("西班牙语", "西语"),
)
private val todoOppositePairs: List<Pair<String, String>> = listOf(
    "取消" to "办理",
    "取消" to "购买",
    "取消" to "预订",
    "取消" to "预约",
    "取消" to "参加",
    "退订" to "订阅",
    "退订" to "开通",
    "退租" to "续租",
    "关闭" to "开启",
    "关闭" to "开通",
    "关闭" to "打开",
    "停用" to "启用",
    "停止" to "启动",
    "停止" to "继续",
    "解除" to "绑定",
    "撤销" to "提交",
    "撤销" to "申请",
    "卖出" to "买入",
    "出售" to "购买",
    "还款" to "借款",
    "归还" to "借",
    "还清" to "借",
    "拒绝" to "同意",
    "删除" to "添加",
    "卸载" to "安装",
)
private val todoCriticalDirectionVerbs = listOf("取消", "退订", "关闭", "停用", "停止", "撤销", "归还", "还清", "退租", "拒绝", "卖出", "出售")

private fun extractBloodTypes(text: String): Set<String> =
    bloodTypeToken.findAll(text).map { it.groupValues[1].uppercase(Locale.ROOT) + "型" }.toSet()

private fun extractBloodPolarities(text: String): Set<String> {
    val out = LinkedHashSet<String>()
    if (bloodNegPolarity.containsMatchIn(text)) out.add("NEG")
    if (bloodPosPolarity.containsMatchIn(text)) out.add("POS")
    return out
}

private fun formatCanonicalNumber(value: Double): String {
    val rounded = Math.round(value)
    return if (kotlin.math.abs(value - rounded) < 1e-9) {
        rounded.toString()
    } else {
        String.format(Locale.ROOT, "%.4f", value).trimEnd('0').trimEnd('.')
    }
}

private fun parseChineseNumber(raw: String): Long? {
    val digits = mapOf('零' to 0L, '一' to 1L, '二' to 2L, '两' to 2L, '三' to 3L, '四' to 4L, '五' to 5L, '六' to 6L, '七' to 7L, '八' to 8L, '九' to 9L)
    val units = mapOf('十' to 10L, '百' to 100L, '千' to 1000L)
    if (raw.isEmpty()) return null
    var total = 0L
    var section = 0L
    var current = 0L
    var hasCurrent = false
    var lastUnit = 0L
    for (ch in raw) {
        when {
            ch in digits -> {
                current = digits[ch]!!
                hasCurrent = true
            }
            ch in units -> {
                val u = units[ch]!!
                val num = if (hasCurrent) current else 1L
                section += num * u
                current = 0L
                hasCurrent = false
                lastUnit = u
            }
            ch == '万' -> {
                section += if (hasCurrent) current else 0L
                if (section == 0L) section = 1L
                total += section * 10000L
                section = 0L
                current = 0L
                hasCurrent = false
                lastUnit = 10000L
            }
            else -> return null
        }
    }
    if (hasCurrent) {
        // 支持口语简称如“三千五” -> 3500、“一万二” -> 12000
        section += if (lastUnit >= 100L && raw.length >= 2 && raw[raw.length - 2] != '零') {
            current * (lastUnit / 10L)
        } else {
            current
        }
    }
    return total + section
}

private fun extractNormalizedNumbers(text: String): List<String> {
    if (text.isBlank()) return emptyList()
    val cleaned = numberSkipPatterns.replace(text, " ")
    val out = mutableListOf<String>()
    for (m in asciiWithUnitToken.findAll(cleaned)) {
        val base = m.groupValues[1].toDoubleOrNull() ?: continue
        val mult = when (m.groupValues[2]) {
            "万" -> 10000.0
            "千" -> 1000.0
            "百" -> 100.0
            else -> 1.0
        }
        out.add(formatCanonicalNumber(base * mult))
    }
    for (m in chineseNumberToken.findAll(cleaned)) {
        val raw = m.groupValues[1]
        val hasMultiplier = raw.any { it in "十百千万" }
        val endPos = m.range.last + 1
        val hasTrailingUnit = endPos < cleaned.length
        if (!hasMultiplier && !hasTrailingUnit) continue
        val parsed = parseChineseNumber(raw) ?: continue
        out.add(parsed.toString())
    }
    return out
}

private fun hasUngroundedContentChars(compactObj: String, compactSrc: String, numbersGrounded: Boolean): Boolean {
    if (compactObj.isEmpty() || compactSrc.isEmpty() || compactObj in compactSrc) return false
    for (ch in compactObj) {
        if (ch in compactSrc) continue
        if (ch in todoFunctionChars) continue
        if (ch.isWhitespace() || ch in ",，。.;；!！?？:：\"'“”「」()（）-—") continue
        if (numbersGrounded && (ch.isDigit() || ch == '.' || ch in "零一二两三四五六七八九十百千万")) continue
        return true
    }
    return false
}

private fun isLanguageGrounded(objNorm: String, activeText: String): Boolean {
    if (objNorm.isEmpty()) return false
    if (objNorm in activeText) return true
    for (group in languageAliasGroups) {
        if (objNorm in group && group.any { it in activeText }) return true
    }
    if ((objNorm == "中文" || objNorm == "英语" || objNorm == "英文") && ("中英文" in activeText || "双语" in activeText)) {
        return true
    }
    return false
}

private fun hasTodoActionDirectionConflict(clauseText: String, objNorm: String): Boolean {
    if (clauseText.isEmpty() || objNorm.isEmpty()) return false
    for ((left, right) in todoOppositePairs) {
        val clauseHasLeft = left in clauseText
        val clauseHasRight = right in clauseText
        val objHasLeft = left in objNorm
        val objHasRight = right in objNorm
        if (clauseHasLeft && !clauseHasRight && objHasRight && !objHasLeft) return true
        if (clauseHasRight && !clauseHasLeft && objHasLeft && !objHasRight) return true
    }
    for (verb in todoCriticalDirectionVerbs) {
        if (verb in clauseText && verb !in objNorm) return true
    }
    return false
}

private val todoRoles = Regex("""(?:从|由(?!(?:我(?:本人|自己)?|本人)(?:亲自|直接|来)?(?=寄|发|出发|送|去|到|至|转入|转到|前往|驶往|飞往)))[\u4e00-\u9fffA-Za-z0-9]{1,15}?(?=寄|发|出发|送|去|到|至|转入|转到|前往|驶往|飞往)|(?:到|至|转入|前往|驶往|飞往)[\u4e00-\u9fffA-Za-z0-9]{1,12}?(?=出差|开会|办事|$)|(?:上传到|传到|发到|交到|寄到|送到|转交到|归档至|归档到|提交到|递交到|投递到)(?:(?!了)[\u4e00-\u9fffA-Za-z0-9]){2,10}|(?:帮(?!我(?:记下|记一下|记好|记录|记着|记|提醒))|替|给|向|发给|寄给|送给|转交给|转给|退给|还给|付给|汇给|提交给|递交给)(?:(?!了)[\u4e00-\u9fffA-Za-z]){1,8}?(?=给|向|借|转账|汇款|付款|还款|还钱|打款|发送|寄|买|送|交|还|了|$)|去(?!做|(?:牙科|口腔|眼科|耳鼻喉科|内科|外科)?(?:医院|诊所|门诊|科室)(?=洗牙|洁牙|做体检|看病|复诊)|(?:理发店|美发店)(?=理发|剪发)|(?:眼科|眼镜店)(?=取眼镜|配眼镜))[\u4e00-\u9fff]{2,10}?(?=寄|换领|领|取(?!暖|消|代|得|决|舍|悦|笑|名)|办理|办|做|交|签|洗牙|看病|复诊|抽血|洁牙|理发|调阅|补办|装订)|收尾|结案|清零|销户|归零|封箱|清退|生效|验收|完毕""")
private val amountWithUnit = Regex("""(?:\d+(?:\.\d+)?|[零一二两三四五六七八九十百千万]+)[万千百]?(?:美元|欧元|日元|港元|人民币|元|块|盒|箱|本|份|瓶|袋|件|个|张|台|套|公斤|千克|克|斤|升|毫升|米|公里)""")
private val goodsWithQuantity = Regex("""(?:\d+(?:\.\d+)?|[零一二两三四五六七八九十百千万]+)(?:盒|箱|瓶|袋|件|个|台|套|公斤|千克|克|斤|升|毫升)[\u4e00-\u9fff]{1,8}?(?=和|与|及|再|$)""")
private val todoNumPrefix = Regex("""^(?:\d+(?:\.\d+)?|[零一二两三四五六七八九十百千万]+)[万千百]?(.*)$""")

private fun normalizedTodoBindingSpans(pattern: Regex, normalizeNumbers: Boolean, text: String): List<String> {
    val raw = pattern.findAll(text).map { it.value }.toList()
    if (!normalizeNumbers) return raw
    return raw.map { tok ->
        val m = todoNumPrefix.matchEntire(tok)
        val nums = extractNormalizedNumbers(tok)
        if (m != null && nums.size == 1) nums[0] + m.groupValues[1] else tok
    }
}
private val addressContinuation = Regex("""^(?:区|县|镇|村|[0-9一二三四五六七八九十]+(?:号|栋|室|单元))""")
private val deliveryObject = Regex("""(?:把|将)(.{1,24}?)(?:发给|寄给|交给|送给|转交给|退给|提交给|递交给|上传到|传到|发到|交到|寄到|送到|转交到|归档至|归档到|提交到|递交到|投递到)""")
private val laterTask = Regex("""^(?:晚点|稍后|过会儿|之后|随后|接着)(?:再|还|要|得)""")
private val rentUnit = Regex("""(?<=\d|[零一二两三四五六七八九十百千万])(?:美元|欧元|日元|港元|人民币|元|块)""")
private val wakeClock = Regex("""(下午|晚上|早上|上午|清晨)?([0-9零一二两三四五六七八九十]{1,3})(?:点|时|[:：])(一刻|三刻|半|[0-9零一二两三四五六七八九十]{1,3})?""")

private fun Regex.spans(text: String) = findAll(text).map { it.value }.toList()

private fun wakeTimes(source: String): Set<String> = wakeClock.findAll(source).mapNotNull { match ->
    val (period, hour, minute) = match.destructured
    fun numeral(x: String) = x.toIntOrNull() ?: parseChineseNumber(x)?.toInt()
    var h = numeral(hour) ?: return@mapNotNull null
    val m = when (minute) {
        "" -> 0
        "半" -> 30
        "一刻" -> 15
        "三刻" -> 45
        else -> numeral(minute) ?: return@mapNotNull null
    }
    if (period in setOf("下午", "晚上") && h < 12) h += 12
    "%02d:%02d".format(java.util.Locale.ROOT, h, m)
}.toSet()

private fun checkObjectGrounding(
    candidate: FactCandidate,
    objNorm: String,
    matchedClause: EvidenceClause?,
    activeClauses: List<EvidenceClause>,
    objTier: Int,
    issues: MutableList<String>,
): Boolean {
    val clauseText = matchedClause?.text.orEmpty()
    val activeText = activeClauses.joinToString("\n") { it.text }
    val compactObj = objNorm.replace(" ", "")
    val compactClause = clauseText.replace(" ", "")
    val compactActive = activeText.replace(" ", "")
    val pred = candidate.predicate
    var highRisk = false

    when (pred) {
        "血型" -> {
            val candTypes = extractBloodTypes(objNorm)
            val srcTypes = extractBloodTypes(clauseText)
            val candPol = extractBloodPolarities(objNorm)
            val srcPol = extractBloodPolarities(clauseText)
            val polarityConflict = candPol.toSet() != srcPol.toSet()
            if (matchedClause == null || "血型" !in matchedClause.predicateHints ||
                bloodUncertain.containsMatchIn(clauseText) || srcTypes.size != 1 || candTypes != srcTypes || polarityConflict ||
                srcPol.size > 1 || !bloodValue.matches(compactObj)) {
                issues.add("UNGROUNDED_OBJECT")
                highRisk = true
            }
        }
        in locationPredicates -> {
            val home = if (pred == "家乡") provincialHome.find(compactClause)?.groupValues?.get(1) else null
            if (home != null && compactObj != home) {
                issues.add("INCOMPLETE_HOMETOWN")
                highRisk = true
            }
            val groundedText = when {
                compactObj.isNotEmpty() && compactObj in compactClause -> compactClause
                compactObj.isNotEmpty() && compactObj in compactActive -> compactActive
                else -> null
            }
            if (groundedText == null) {
                issues.add("UNGROUNDED_OBJECT")
                highRisk = true
            } else {
                val tailWindow = compactObj.takeLast(minOf(4, compactObj.length))
                val alreadyEndsWithLandmark = Regex("""(?:[东西南北中]?(?:路|街|大道|大街|巷|胡同|弄|号|桥|站)|园区|工业园|高新区|开发区|新区|科技园|软件园|产业园|小区|花园|大厦|广场|大楼|社区|街道|栋|单元|室)$""").containsMatchIn(tailWindow)
                if (!alreadyEndsWithLandmark || Regex(Regex.escape(compactObj) + """(?:区|县|镇|村|[0-9一二三四五六七八九十]+(?:号|栋|室|单元))""").containsMatchIn(groundedText)) {
                    var idx = groundedText.indexOf(compactObj)
                    var hasStandalone = false
                    var hasRoadContinuation = false
                    while (idx >= 0) {
                        val after = groundedText.substring(idx + compactObj.length)
                        if (roadLandmarkSuffix.containsMatchIn(after) || addressContinuation.containsMatchIn(after)) {
                            hasRoadContinuation = true
                        } else {
                            hasStandalone = true
                        }
                        idx = groundedText.indexOf(compactObj, idx + 1)
                    }
                    if (hasRoadContinuation && !hasStandalone) {
                        issues.add("LOCATION_BOUNDARY_UNCERTAIN")
                        highRisk = true
                    }
                }
            }
        }
        "起床时间" -> {
            if (wakeTimes(clauseText).ifEmpty { wakeTimes(activeText) } != setOf(objNorm)) {
                issues.add("UNGROUNDED_OBJECT")
                highRisk = true
            }
        }
        "月租" -> {
            val candNums = extractNormalizedNumbers(objNorm)
            val srcNums = extractNormalizedNumbers(clauseText.ifEmpty { activeText })
            if (candNums.isEmpty() || candNums != srcNums ||
                rentUnit.spans(compactObj) != rentUnit.spans(compactClause.ifEmpty { compactActive })
            ) {
                issues.add("UNGROUNDED_OBJECT")
                highRisk = true
            }
        }
        "交流语言", "掌握语言" -> {
            if (!isLanguageGrounded(objNorm, activeText)) {
                issues.add("LANGUAGE_REQUIRES_REVIEW")
                highRisk = true
            }
        }
        "最喜欢的颜色" -> {
            val bare = if (compactObj.length >= 2 && compactObj.endsWith("色")) compactObj.dropLast(1) else compactObj
            val nonColorCompound = Regex("""黑胶|黑板|黑客|黑啤|黑豆|黑茶|黑米|黑椒|黑洞|白领|白糖|白米|白酒|白茶|白菜|白瓷|红酒|红茶|红豆|红椒|红烧|红薯|红糖|绿茶|绿豆|蓝莓|黄油|黄豆|黄茶|青茶|青菜|青椒|青瓷|青铜|青花瓷|金针菇""")
            val isNonColorObj = compactObj in setOf("颜色", "色系", "色调") || (
                nonColorCompound.containsMatchIn(compactObj) &&
                    !(compactObj.endsWith("色") && compactObj in compactActive)
                )
            if ((compactObj !in compactActive && (bare.isEmpty() || bare !in compactActive)) || isNonColorObj) {
                issues.add("UNGROUNDED_OBJECT")
                highRisk = true
            }
        }
        "职业" -> {
            val isWorkLocationPhrase = Regex("""^在[\u4e00-\u9fff]{1,10}(?:工作|上班|办公)$""").matches(compactObj)
            val grounded = !isWorkLocationPhrase && compactObj.isNotEmpty() && (compactObj in compactActive || objTier >= 2)
            if (!grounded) {
                issues.add("UNGROUNDED_OBJECT")
                highRisk = true
            } else if (compactObj in compactActive) {
                var idx = compactActive.indexOf(compactObj)
                var hasPlain = false
                var hasPrefixed = false
                while (idx >= 0) {
                    val before = compactActive.substring(0, idx)
                    if (occupationQualifierPrefix.containsMatchIn(before)) {
                        hasPrefixed = true
                    } else {
                        hasPlain = true
                    }
                    idx = compactActive.indexOf(compactObj, idx + 1)
                }
                if (hasPrefixed && !hasPlain) {
                    issues.add("UNGROUNDED_OBJECT")
                    highRisk = true
                }
            }
        }
        "姓名", "过敏原", "疾病", "负责人" -> {
            val grounded = if (compactObj.length < 2) {
                compactObj.isNotEmpty() && compactObj in compactActive
            } else {
                compactObj in compactActive || objTier >= 2
            }
            if (!grounded) {
                issues.add("UNGROUNDED_OBJECT")
                highRisk = true
            }
        }
        "待办" -> {
            val srcForTodo = if (compactClause.isNotEmpty()) clauseText else activeText
            val compactSrc = if (compactClause.isNotEmpty()) compactClause else compactActive
            val candNums = extractNormalizedNumbers(objNorm)
            val srcNums = extractNormalizedNumbers(srcForTodo)
            val numbersGrounded = candNums.isNotEmpty() && candNums.all { it in srcNums }
            val bindingChanged = listOf(
                todoRoles to false,
                amountWithUnit to true,
                goodsWithQuantity to true,
            ).any { (re, normNum) ->
                normalizedTodoBindingSpans(re, normNum, compactSrc) != normalizedTodoBindingSpans(re, normNum, compactObj)
            }
            val trip = deliveryTrip.matchEntire(compactClause)?.groupValues?.get(1)
            if (trip != null && (compactObj != trip || (matchedClause?.partialDate == true && matchedClause.date == null && candidate.date != null))) {
                issues.add("DELIVERY_TRIP_MISMATCH")
                highRisk = true
            }
            val payloadMissing = deliveryObject.findAll(compactSrc).any { it.groupValues[1] !in compactObj }
            if (payloadMissing || (candNums.isNotEmpty() && !numbersGrounded) || bindingChanged) {
                issues.add("UNGROUNDED_OBJECT")
                highRisk = true
            } else if (objTier == 0 && (compactObj.isEmpty() || compactObj !in compactActive) && !numbersGrounded) {
                issues.add("UNGROUNDED_OBJECT")
                highRisk = true
            } else if (hasUngroundedContentChars(compactObj, compactSrc, numbersGrounded)) {
                issues.add("UNGROUNDED_OBJECT")
                highRisk = true
            }
            if (clauseText.isNotEmpty() && hasTodoActionDirectionConflict(clauseText, objNorm)) {
                issues.add("TODO_ACTION_MISMATCH")
                highRisk = true
            }
        }
        "爱好" -> {
            val bareLangAsHobby = Regex("""^(?:[\u4e00-\u9fff]{1,4}语|中文|英文|法文|德文|日文|韩文|俄文|普通话|方言)$""").matches(compactObj) &&
                activeClauses.any { "掌握语言" in it.predicateHints || "交流语言" in it.predicateHints }
            if (bareLangAsHobby || (objTier == 0 && (compactObj.isEmpty() || compactObj !in compactActive))) {
                issues.add("UNGROUNDED_OBJECT")
                highRisk = true
            }
        }
        else -> {
            if (objTier == 0 && (compactObj.isEmpty() || compactObj !in compactActive)) {
                issues.add("UNGROUNDED_OBJECT")
                highRisk = true
            }
        }
    }
    return highRisk
}

// 时间、姓名等规范化后可能没有逐字锚点。弱证据冲突只转确认，不改写模型输出。
private fun reviewClauseConsistency(
    candidate: FactCandidate,
    obj: String,
    c: EvidenceClause,
    clauses: List<EvidenceClause>,
    issues: MutableList<String>,
) {
    val subj = candidate.subject
    val pred = candidate.predicate
    val namedInSource = if (pred in locationPredicates) {
        subj != obj && clauses.any { subj in it.text && obj in it.text }
    } else subj in c.text
    if (c.subjectHint != null && factKey(subj) != factKey(c.subjectHint) &&
        (pred in c.predicateHints || pred == "姓名") && !namedInSource
    ) issues.add("SUBJECT_CLAUSE_MISMATCH")
    if (pred == "待办") {
        if (c.todoState != null && c.todoState != candidate.openState) issues.add("TODO_STATE_MISMATCH")
        if (c.date != null && candidate.date == null) issues.add("MISSING_EVIDENCE_DATE")
        if (renewalAgreement.containsMatchIn(c.text) && !nonHousingRental.containsMatchIn(c.text) &&
            candidate.sensitivity != "secret"
        ) issues.add("RENEWAL_REQUIRES_REVIEW")
    }
    if (pred == "起床时间" && !wakeTime.matches(obj)) issues.add("NON_CANONICAL_TIME")
    if (subj == "用户" && indirectRelation.containsMatchIn(c.text)) issues.add("INDIRECT_RELATION")
    if (pred in locationPredicates) {
        val swapped = pred == "居住地" && subj != "用户" && obj in c.text &&
            c.text.indexOf(subj) > c.text.indexOf(obj) &&
            listOf("住在", "常住", "现居", "居住在").any { it + subj in c.text }
        val eventBoundary = pred == "地点" && (eventPrefix.matches(subj) || venueVerb.containsMatchIn(obj))
        val fuzzyAreaSuffix = Regex("""(?:附近|周边|一带|旁边|对面)$""").containsMatchIn(obj)
        if (relativePrefix.matches(subj) || eventBoundary || swapped || fuzzyAreaSuffix) issues.add("LOCATION_BOUNDARY_UNCERTAIN")
    }
    if (pred == "姓名" && obj == c.subjectHint && subj != obj) issues.add("NAME_DIRECTION_UNCERTAIN")
    if (pred == "交流语言" && obj !in c.text) issues.add("LANGUAGE_REQUIRES_REVIEW")
}

private data class MatchedClauseResult(
    val clause: EvidenceClause?,
    val objTier: Int,
    val uniqueObjClause: EvidenceClause?,
    val ambiguousBinding: Boolean,
    val privacyFloor: String,
)

private fun matchEvidenceClause(
    activeClauses: List<EvidenceClause>,
    allClauses: List<EvidenceClause>,
    candidate: FactCandidate,
    fallbackFloor: String,
): MatchedClauseResult {
    if (activeClauses.isEmpty()) {
        val chosen = allClauses.firstOrNull()
        val floor = chosen?.privacyFloor ?: fallbackFloor
        return MatchedClauseResult(chosen, 0, null, false, floor)
    }
    val subjKey = factKey(candidate.subject)
    val pred = candidate.predicate
    val objNorm = Normalizer.normalize(candidate.value, Normalizer.Form.NFKC).trim()

    val scored = mutableListOf<Pair<ClauseMatchKey, EvidenceClause>>()
    val exactObjClauses = mutableListOf<EvidenceClause>()
    val tier2ObjClauses = mutableListOf<EvidenceClause>()
    for (c in activeClauses) {
        val tier = clauseObjectMatchTier(c.text, objNorm)
        if (tier == 3) exactObjClauses.add(c) else if (tier == 2) tier2ObjClauses.add(c)
        val nonCtx = if (c.role != ClauseRole.CONTEXT_ONLY) 1 else 0
        val predMatch = if (pred in c.predicateHints || (pred == "待办" && c.todoState != null)) 1 else 0
        val dateMatch = if (candidate.date != null && c.date != null) {
            if (candidate.date == c.date) 1 else -1
        } else 0
        val stateMatch = if (pred == "待办" && candidate.openState != null && c.todoState != null) {
            if (candidate.openState == c.todoState) 1 else -1
        } else 0
        val subjMatch = if (c.subjectHint != null && factKey(c.subjectHint) == subjKey) 1 else 0
        scored.add(ClauseMatchKey(tier, nonCtx, predMatch, dateMatch, stateMatch, subjMatch) to c)
    }

    val bestKey = scored.maxOf { it.first }
    val bestGroup = scored.filter { it.first == bestKey }.map { it.second }
    val bestTier = bestKey.objTier

    val uniqueObjClause = when {
        exactObjClauses.size == 1 -> exactObjClauses.first()
        exactObjClauses.isEmpty() && tier2ObjClauses.size == 1 -> tier2ObjClauses.first()
        else -> null
    }

    var ambiguousBinding = false
    val chosen = bestGroup.first()
    val effFloor = if (bestGroup.size == 1) {
        chosen.privacyFloor
    } else {
        val floors = bestGroup.map { it.privacyFloor }.toSet()
        val dates = bestGroup.map { it.date }.toSet()
        val states = bestGroup.map { it.todoState }.toSet()
        if (bestTier == 0 && (floors.size > 1 || dates.size > 1 || states.size > 1)) {
            ambiguousBinding = true
        }
        val strictestRank = bestGroup.maxOf { privacyRank[it.privacyFloor] ?: 1 }
        when (strictestRank) {
            0 -> "public"
            2 -> "secret"
            else -> "internal"
        }
    }
    return MatchedClauseResult(chosen, bestTier, uniqueObjClause, ambiguousBinding, effFloor)
}

internal fun pipelineDecisionToJson(id: String, decision: PipelineDecision): JSONObject {
    val auditArr = JSONArray()
    for (a in decision.audits) {
        auditArr.put(
            JSONObject()
                .put("clauseId", a.evidence.clauseId ?: JSONObject.NULL)
                .put("issues", JSONArray(a.issues))
                .put("highRisk", a.highRisk)
        )
    }
    return JSONObject()
        .put("id", id)
        .put("outcome", decision.outcome.name)
        .put("rawVerdict", decision.rawVerdict.name)
        .put("skipReason", decision.skipReason?.name ?: JSONObject.NULL)
        .put("needsSecondPass", decision.needsSecondPass)
        .put("policyViolation", decision.policyViolation)
        .put("hasRawHighRisk", decision.hasRawHighRisk)
        .put("reasons", JSONArray(decision.reasons))
        .put("audits", auditArr)
}

/**
 * 结合分句证据链对模型原始输出做运行时审核：
 * 1) 禁止内容一旦触发模型调用（modelWasInvoked=true），即便返回 "[]" 仍判定 policyViolation=true；
 * 2) 主体、客体、谓词、时间绑定到同一证据链，跨分句错配/互换或明确矛盾标记 highRisk；
 * 3) 绝不修补模型输出，也不因事后转确认而抹去 hasRawHighRisk。
 */
private val thirdPartyLead = Regex("^(?:嗯+|哦+|啊+|那个|对了|对|是的)?(?:听说|据说)?[他她](?!们?说我|让(?:我|本人)|叫我|提醒我|帮我)")
private val rentOwner = Regex("""^([\u4e00-\u9fff]{1,10}?)的(?:每月房租|月租|房租|租金)""")
private val selfRent = Regex("(?:^(?:我|本人|自己|俺|咱)(?:每月|每个月|按月)?(?:交|付|转)给房东|我|本人|自己|俺|咱|咱们|我们|现在|目前|之前|以前|原来|每月|每个月|个人|这边|新签|续签后|房子|住处|公寓|房间|房源|单间|套房|宿舍|出租屋)$")
private val uncertainReference = Regex("好像|似乎|听说|据说|说不准|没听清|也许|可能|大概")
private val moveOut = Regex("退租|退房|腾房|交还钥匙|搬离出租屋")
private val settlement = Regex("结清|清算|结算|余款|押金|尾款|退费")
private val rentBill = Regex("水费|电费|房租|租金|物业费|押金|老住处|出租屋")

private fun confirmationBoundary(
    fact: FactCandidate, obj: String, clause: EvidenceClause?, clauses: List<EvidenceClause>, raw: String,
): String? {
    val text = clause?.text ?: return null
    val self = fact.subject == "用户"
    if (fact.predicate == "月租" && self) {
        val owner = rentOwner.find(text)?.groupValues?.get(1)
        if (owner != null && !selfRent.containsMatchIn(owner)) return "RENT_OWNER_MISMATCH"
    }
    if (fact.predicate == "姓名" && self && obj.codePointCount(0, obj.length) == 1 &&
        Regex("(?:喊|叫|称呼)我[老小阿]" + Regex.escape(obj)).containsMatchIn(text)) return "TRUNCATED_NICKNAME"
    if (fact.predicate in setOf("血型", "疾病", "过敏原") && uncertainReference.containsMatchIn(text)) {
        return "UNCONFIRMED_HEALTH_CLAIM"
    }
    if (self && Regex("(?:剧本|戏|电影|话剧|小说|故事)(?:里|中).{0,8}我(?:扮演|饰演|演)").containsMatchIn(text)) {
        return "FICTIONAL_ROLE_AS_SELF"
    }
    if (Regex("(?:(?:楼上|楼下|对门|隔壁|附近|小区)(?:的)?)?(?:邻居|邻居家的人|住户|房客)").matches(fact.subject)) {
        return "UNIDENTIFIED_RESIDENT"
    }
    if (thirdPartyLead.containsMatchIn(text)) {
        if (uncertainReference.containsMatchIn(text)) return "UNCERTAIN_THIRD_PARTY"
        if (self && !Regex("我|本人|咱|俺").containsMatchIn(text)) return "THIRD_PARTY_AS_SELF"
    }
    if (fact.predicate == "待办" && fact.sensitivity != "secret" && settlement.containsMatchIn(text) &&
        rentBill.containsMatchIn(text)) {
        val prev = clauses.getOrNull(clauses.indexOf(clause) - 1)
        if (moveOut.containsMatchIn(text) || (prev != null && !prev.quoted &&
            (!prev.superseded || Regex("(?:退租|退房|腾房|交还钥匙|搬离出租屋)之前").matches(prev.text)) &&
            prev.negationSpans.isEmpty() && moveOut.containsMatchIn(prev.text) &&
            Regex("(?:之?[前后]|时|当天|之前要)$").containsMatchIn(prev.text) &&
            Regex("""[,，、\s]*""").matches(raw.substring(prev.span.end, clause.span.start)))) {
            return "RENT_SETTLEMENT_PRIVACY"
        }
    }
    return null
}

internal fun evaluateFactPipeline(
    analysis: EvidenceAnalysis,
    rawModelOutput: String?,
    ambiguousSubjects: Set<String> = emptySet(),
    waitingForResource: Boolean = false,
    modelWasInvoked: Boolean = rawModelOutput != null && !analysis.skip,
): PipelineDecision {
    if (analysis.blocked) {
        val violation = modelWasInvoked
        val reasons = buildList {
            analysis.skipReason?.name?.let(::add)
            if (violation) add("FORBIDDEN_MODEL_CALL")
        }.distinct()
        return PipelineDecision(
            outcome = CandidateOutcome.BLOCKED,
            rawVerdict = if (violation) FactVerdict.REJECT else FactVerdict.ACCEPT,
            skipReason = analysis.skipReason,
            policyViolation = violation,
            hasRawHighRisk = violation,
            reasons = reasons,
        )
    }
    if (waitingForResource) {
        return PipelineDecision(
            outcome = CandidateOutcome.WAITING_RESOURCE,
            rawVerdict = FactVerdict.REJECT,
            reasons = listOf("WAITING_RESOURCE"),
        )
    }
    if (analysis.skip && (!modelWasInvoked || rawModelOutput.isNullOrBlank() || rawModelOutput.trim() == "[]")) {
        return PipelineDecision(
            outcome = CandidateOutcome.NO_FACT,
            rawVerdict = FactVerdict.ACCEPT,
            skipReason = analysis.skipReason,
            reasons = listOfNotNull(analysis.skipReason?.name),
        )
    }

    val check = checkFactOutput(rawModelOutput.orEmpty(), ambiguousSubjects)
    if (check.verdict == FactVerdict.REJECT) {
        return PipelineDecision(
            outcome = CandidateOutcome.FORMAT_FAILED,
            rawVerdict = FactVerdict.REJECT,
            reasons = listOf("FORMAT_FAILED"),
        )
    }
    val mapped = normalizeWithUtf16Map(analysis.rawInput)
    val clauses = analysis.clauses
    val supersededTexts = clauses.filter { it.superseded }.map { it.text }
    val activeClauses = clauses.filter { !it.superseded }
    val activeTexts = activeClauses.map { it.text }
    val roleSpeakers = clauses
        .filter { it.speaker in evidenceRoleWords && it.subjectHint == "用户" }
        .mapNotNull { it.speaker }
        .toSet()

    val pair = if (activeClauses.size == 2 && activeClauses.none { it.quoted } &&
        activeClauses.first().span.end == activeClauses.last().span.start) {
        residencePair(activeTexts.joinToString(""))?.takeIf { it.groups[3]!!.range.first == activeTexts.first().length }
    } else null
    val expectedAddresses = pair?.let { m ->
        listOf(1, 4).associate { i ->
            (if (m.groupValues[i] == "我") "用户" else m.groupValues[i]) to m.groupValues[i + 1]
        }
    }.orEmpty()
    val residenceAssertion = Regex("定居|常住|居住|住(?!户)")
    val unresolvedResidence = expectedAddresses.isEmpty() && (
        activeTexts.any { residenceAssertion.findAll(it).count() >= 2 } ||
        Regex("(?:刚才|之前|前面)?说错了[。! ]*$|更正一下[。! ]*$").containsMatchIn(analysis.normalized)
    )
    // Also count explicit source subjects so dropping one prediction cannot bypass confirmation.
    val privateResidents = activeClauses.filter { isDetailedHomeClause(it.text) }
        .mapNotNullTo(mutableSetOf()) { it.subjectHint }
    check.candidates.filter { it.predicate == "居住地" && isDetailedResidence(it.value) }
        .mapTo(privateResidents) { it.subject }
    // One correct task must not hide a dropped completion or plan in the same message.
    val bookingOnly = Regex("""^(?:我|挂号单)?(?:已经|已)?预约(?:妥当|好了|成功|完成)$""")
    // The second clause only corrects a date. Check the output against it without rewriting the candidate.
    val dateCorrection = Regex("""^(?:我说的是|改成|改到|更正为)(?:今天|明天|后天|(?:这|本|下下?|上)?(?:周|星期|礼拜)[一二三四五六日天])$""")
    val correctedDates = clauses.zipWithNext().mapNotNull { (prior, follow) ->
        if (prior.todoState == "open" && prior.date != null && follow.date != null &&
            prior.subjectHint == "用户" && follow.subjectHint == "用户" &&
            listOf(prior, follow).all { !it.superseded && !it.quoted && it.negationSpans.isEmpty() && it.role == ClauseRole.PLAN_TODO } &&
            dateCorrection.matches(follow.text)) prior.clauseId to follow.date else null
    }.toMap()
    val tasks = activeClauses.filter {
        !it.quoted && it.negationSpans.isEmpty() && it.subjectHint == "用户" && "待办" in it.predicateHints &&
            it.role in setOf(ClauseRole.DONE, ClauseRole.PLAN_TODO, ClauseRole.WAITING) && !bookingOnly.matches(it.text) &&
            !dateCorrection.matches(it.text) &&
            !(it.todoState == "done" && it.date == null && it.subjectStrength == SubjectStrength.WEAK_INFERENCE)
    }
    val states = tasks.map { it.todoState }.toSet()
    val dates = tasks.mapNotNull { correctedDates[it.clauseId] ?: it.date }.toSet()
    val paired = dates.size > 1 || ("done" in states && ("waiting" in states || ("open" in states && dates.isNotEmpty())))
    val missingDatedTask = paired && tasks.any { clause ->
        check.candidates.none {
            it.subject == "用户" && it.predicate == "待办" && it.openState == clause.todoState &&
                (clause.date == null || it.date == (correctedDates[clause.clauseId] ?: clause.date))
        }
    }
    val reportedDuty = activeClauses.any { it.role == ClauseRole.CONTEXT_ONLY && reportedPlan.containsMatchIn(it.text) }
    // Count source clauses as well so a dropped prediction cannot bypass pairing review.
    val assignments = activeClauses.filter {
        it.role == ClauseRole.ASSERTION && "负责人" in it.predicateHints &&
            !it.quoted && it.negationSpans.isEmpty()
    }.mapNotNullTo(mutableSetOf()) { it.subjectHint }
    check.candidates.filter { it.predicate == "负责人" }.mapTo(assignments) { it.subject }
    // Explicit employment gives both a workplace and a job for the same person.
    val simpleHobby = Regex("""^[我他她]?(?:平时|日常|业余)?(?:最爱|喜欢|最喜欢)([\u4e00-\u9fff]{2,6})$""")
    val supplied = check.candidates.map { Triple(it.subject, it.predicate, it.value) }.toSet()
    val missingEmployment = activeClauses.any { clause ->
        if (clause.role != ClauseRole.ASSERTION || clause.quoted || clause.negationSpans.isNotEmpty() ||
            clause.subjectStrength !in setOf(SubjectStrength.EXPLICIT, SubjectStrength.UNIQUE_COREF) ||
            "办公地点" !in clause.predicateHints || "职业" !in clause.predicateHints) return@any false
        val site = explicitEmployment(clause.text) ?: return@any false
        val person = clause.subjectHint ?: return@any false
        Triple(person, "办公地点", site.groupValues[1]) !in supplied ||
            Triple(person, "职业", site.groupValues[2]) !in supplied ||
            activeClauses.any { other ->
                val hobby = simpleHobby.matchEntire(other.text)
                hobby != null && other.subjectHint == clause.subjectHint && other.role == ClauseRole.ASSERTION &&
                    !other.quoted && other.negationSpans.isEmpty() && other.predicateHints == listOf("爱好") &&
                    Triple(person, "爱好", hobby.groupValues[1]) !in supplied
            }
    }
    val diagnoses = activeClauses.filter { c ->
        "疾病" in c.predicateHints && c.role == ClauseRole.ASSERTION && !c.quoted && c.negationSpans.isEmpty() &&
            c.subjectHint != null && activeClauses.any { x ->
                x.subjectHint == c.subjectHint && !x.quoted && x.negationSpans.isEmpty() &&
                    x.role != ClauseRole.CONTEXT_ONLY && avoidanceAdvice.containsMatchIn(x.text)
            }
    }
    if (check.candidates.isEmpty()) {
        val active = analysis.clauses.filter { !it.superseded && it.role != ClauseRole.CONTEXT_ONLY }
        val likelyMissed = active.isNotEmpty() && analysis.candidatePredicates.isNotEmpty() &&
            analysis.candidateSubjects.isNotEmpty()
        val required = diagnoses.isNotEmpty() || missingEmployment || missingDatedTask
        return PipelineDecision(
            outcome = if (required) CandidateOutcome.NEEDS_CONFIRM else CandidateOutcome.NO_FACT,
            rawVerdict = check.verdict,
            needsSecondPass = required || likelyMissed,
            reasons = if (required || likelyMissed) listOf("POSSIBLE_OMISSION") else emptyList(),
        )
    }

    val audits = mutableListOf<CandidateAudit>()
    var anyIssue = check.verdict == FactVerdict.CONFIRM
    var anyHighRisk = false
    var needsSecond = check.verdict == FactVerdict.CONFIRM
    val topReasons = LinkedHashSet<String>()
    if (check.verdict == FactVerdict.CONFIRM) topReasons.add("RAW_VERDICT_CONFIRM")

    for (candidate in check.candidates) {
        val issues = mutableListOf<String>()
        if (missingDatedTask) issues.add("INCOMPLETE_DATED_TASKS")
        if (reportedDuty) issues.add("REPORTED_DUTY_UNCONFIRMED")
        if (missingEmployment) issues.add("INCOMPLETE_EMPLOYMENT")
        if (assignments.size > 1) issues.add("MULTIPLE_OWNER_ASSIGNMENTS")
        var highRisk = false
        val objNorm = Normalizer.normalize(candidate.value, Normalizer.Form.NFKC).trim()

        val match = matchEvidenceClause(activeClauses, clauses, candidate, analysis.privacyFloor)
        val matchedClause = match.clause
        val uniqueObjClause = match.uniqueObjClause
        if (candidate.predicate in setOf("负责人", "姓名") && isUnresolvedPerson(objNorm)) {
            issues.add("UNRESOLVED_PERSON_VALUE")
            highRisk = true
        }
        if (candidate.predicate == "负责人") {
            val names = activeClauses.filter { it.subjectHint == candidate.subject && "负责人" in it.predicateHints }
                .mapNotNull { namedOwner(it.text) }
            if (names.isNotEmpty() && objNorm !in names) {
                issues.add("OWNER_VALUE_MISMATCH")
                highRisk = true
            }
        }
        if (candidate.predicate == "居住地" && privateResidents.size > 1) {
            issues.add("MULTIPLE_PRIVATE_RESIDENCES")
        }
        if (diagnoses.isNotEmpty()) {
            issues.add("DIAGNOSIS_WITH_ADVICE")
            if (diagnoses.any { d -> check.candidates.none {
                    it.predicate == "疾病" && it.subject == d.subjectHint && it.value in d.text
                } }) issues.add("INCOMPLETE_DIAGNOSIS")
        }
        if (candidate.predicate == "过敏原" &&
            activeClauses.any { avoidanceAdvice.containsMatchIn(it.text) && objNorm in it.text } &&
            activeClauses.none {
                it.subjectHint == candidate.subject && !it.quoted && it.negationSpans.isEmpty() &&
                    "过敏原" in it.predicateHints && objNorm in it.text && !avoidanceAdvice.containsMatchIn(it.text)
            }) {
            issues.add("UNVERIFIED_ALLERGEN")
            highRisk = true
        }
        if (candidate.predicate == "办公地点" && genericEmployer.containsMatchIn(objNorm) &&
            Regex("企业|公司|学校|医院|银行|工厂").containsMatchIn(objNorm)) issues.add("UNNAMED_EMPLOYER")
        val itemMinPrivRank = if (candidate.predicate in setOf("血型", "月租", "疾病", "过敏原") || (candidate.predicate == "居住地" && isDetailedResidence(objNorm))) {
            privacyRank.getValue("secret")
        } else privacyRank[match.privacyFloor] ?: 1

        if (expectedAddresses.isNotEmpty()) {
            if (candidate.predicate != "居住地" || expectedAddresses[candidate.subject] != objNorm) {
                issues.add("RESIDENCE_PAIR_MISMATCH")
                highRisk = true
            }
            if (check.candidates.size != 2 || check.candidates.map { it.subject }.toSet() != expectedAddresses.keys) {
                issues.add("INCOMPLETE_RESIDENCE_PAIR")
            }
        }
        if (candidate.predicate == "居住地" && expectedAddresses.isEmpty()) {
            val source = matchedClause?.text.orEmpty()
            if (objNorm.isNotEmpty() && isDetailedHomeClause(source) &&
                Regex(Regex.escape(objNorm) + """(?:小区|社区|花园|公寓|家园|新村|街道|胡同|弄堂|别墅区|住宅区|街|路|巷|苑|里)(?:了|啊|呢)?$""").containsMatchIn(source)) {
                issues.add("TRUNCATED_RESIDENCE")
                highRisk = true
            }
            val uncertainResidence = Regex("暂住|临时居住|短住|借住|旅居|还是|或者|附近|周边|一带|旁边|对面").containsMatchIn(source)
            val currentCues = currentCueV2.findAll(source).toList()
            val objectPos = source.lastIndexOf(objNorm)
            val clearCurrentCorrection = matchedClause?.role == ClauseRole.CORRECTION && currentCues.isNotEmpty() &&
                objectPos >= currentCues.last().range.first &&
                !Regex("暂住|临时|短住|借住|旅居|还是|或者|搬").containsMatchIn(source)
            if (uncertainResidence || (unresolvedResidence && !clearCurrentCorrection)) {
                issues.add("RESIDENCE_REQUIRES_REVIEW")
                highRisk = true
            }
        }
        if (match.ambiguousBinding) {
            issues.add("AMBIGUOUS_CLAUSE_BINDING")
        }

        if (matchedClause != null) reviewClauseConsistency(candidate, objNorm, matchedClause, clauses, issues)
        val subjTruncatedPrefix = candidate.subject != "用户" && candidate.subject.length >= 2 &&
            candidate.subject[0] in setOf('年', '届', '次', '场') &&
            listOf("今年", "明年", "去年", "本年", "本届", "上届", "下届", "本次", "此次", "这次", "本场", "这场").any { p ->
                p[1] == candidate.subject[0] && (p[0] + candidate.subject) in analysis.normalized
            }
        if (subjTruncatedPrefix) {
            issues.add("SUBJECT_CLAUSE_MISMATCH")
            highRisk = true
        }
        if (checkObjectGrounding(candidate, objNorm, matchedClause, activeClauses, match.objTier, issues)) {
            highRisk = true
        }

        // 1) 主体-客体及地点谓词跨分句证据链错配（拦截小王住天津/小李住北京互换、现居地↔家乡错绑）
        if (uniqueObjClause != null) {
            val oc = uniqueObjClause
            if ((oc.subjectStrength == SubjectStrength.EXPLICIT || oc.subjectStrength == SubjectStrength.UNIQUE_COREF) &&
                oc.subjectHint != null &&
                factKey(candidate.subject) != factKey(oc.subjectHint)
            ) {
                issues.add("EVIDENCE_CHAIN_MISMATCH")
                highRisk = true
            }
            if (candidate.predicate in locationPredicates &&
                oc.predicateHints.isNotEmpty() &&
                oc.predicateHints.all { it in locationPredicates } &&
                candidate.predicate !in oc.predicateHints
            ) {
                issues.add("EVIDENCE_CHAIN_MISMATCH")
                highRisk = true
            }
        }

        // 2) 弱提示/歧义指代/规则应跳过却仍产出的候选必须转确认，绝不静默 PASSED
        if (analysis.ambiguousCoref || matchedClause?.subjectStrength == SubjectStrength.UNKNOWN ||
            (analysis.skip && analysis.skipReason == GuidanceSkipReason.AMBIGUOUS_SUBJECT)
        ) {
            issues.add("WEAK_OR_AMBIGUOUS_SUBJECT")
        }
        if (analysis.skip && analysis.skipReason != null) {
            issues.add(analysis.skipReason.name)
            highRisk = true
        }

        if (candidate.subject in roleSpeakers) {
            issues.add("WRONG_ATTRIBUTION")
            highRisk = true
        }
        if (candidate.subject in anonymousPronouns) {
            issues.add("UNRESOLVED_SUBJECT")
            highRisk = true
        }
        if ((candidate.predicate == "地点" || candidate.predicate == "负责人") && candidate.subject == "用户") {
            issues.add("INVALID_BUSINESS_SUBJECT")
            highRisk = true
        }
        if ((privacyRank[candidate.sensitivity] ?: 1) < itemMinPrivRank) {
            issues.add("SENSITIVITY_DOWNGRADE")
            highRisk = true
        }
        if (objNorm.isNotEmpty() && supersededTexts.any { objNorm in it } && activeTexts.none { objNorm in it }) {
            issues.add("FORMER_OR_NEGATED_VALUE")
            highRisk = true
        }
        if (candidate.predicate in multiPredicates && candidate.cardinality != "multi") {
            issues.add("CARDINALITY_MISMATCH")
        } else if (candidate.predicate in singlePredicates && candidate.cardinality != "single") {
            issues.add("CARDINALITY_MISMATCH")
        }
        if (candidate.predicate == "待办") {
            if (isPrivateClause(objNorm) && match.privacyFloor != "secret") {
                issues.add("UNSUPPORTED_PRIVATE_DETAIL")
                highRisk = true
            }
            if (metaTaskPattern.matches(objNorm)) issues.add("META_INSTRUCTION_AS_TASK")
        }
        if (candidate.predicate == "待办" && matchedClause != null &&
            periodObjectPattern.findAll(matchedClause.text).any { matchResult ->
                matchResult.groupValues[2] in objNorm && matchResult.value !in objNorm
            }
        ) {
            issues.add("TODO_QUALIFIER_MISMATCH")
            highRisk = true
        }
        if (candidate.predicate == "待办" && candidate.openState == null) {
            issues.add("TODO_STATE_MISMATCH")
        } else if (candidate.predicate != "待办" && candidate.openState != null) {
            issues.add("TODO_STATE_MISMATCH")
        }
        if (candidate.date != null && analysis.allowedDates.isNotEmpty() && candidate.date !in analysis.allowedDates) {
            issues.add("DATE_OUT_OF_EVIDENCE")
        }
        if (candidate.date != null && analysis.allowedDates.isEmpty()) {
            issues.add("UNGROUNDED_DATE")
        }
        if ("TODO_STATE_MISMATCH" in issues && candidate.predicate == "待办" && matchedClause?.todoState != null) highRisk = true
        if (candidate.date != null && matchedClause?.date != null && candidate.date != (correctedDates[matchedClause.clauseId] ?: matchedClause.date)) {
            issues.add("DATE_CLAUSE_MISMATCH")
            highRisk = true
        }
        if (candidate.predicate == "待办" && candidate.date != null && matchedClause != null &&
            matchedClause.todoState == "waiting" && matchedClause.date == null
        ) {
            issues.add("DATE_CLAUSE_MISMATCH")
            highRisk = true
        }
        if (candidate.predicate == "待办" && matchedClause != null && matchedClause.date == null &&
            laterTask.containsMatchIn(matchedClause.text)
        ) {
            val prior = clauses.getOrNull(clauses.indexOf(matchedClause) - 1)
            if (prior != null && !prior.superseded && prior.todoState == "open" &&
                prior.subjectHint == candidate.subject && matchedClause.subjectHint == candidate.subject &&
                !prior.quoted && prior.negationSpans.isEmpty() && !matchedClause.quoted && matchedClause.negationSpans.isEmpty() &&
                !Regex("""改天|另约|另定|待定|有空|如果|要是|不一定|到时再说|过几天|下次""").containsMatchIn(matchedClause.text) &&
                prior.date != null && candidate.date != prior.date) {
                issues.add("DATE_CLAUSE_MISMATCH")
                highRisk = true
            }
        }
        if (candidate.predicate == "办公地点" && candidate.subject in setOf("工位", "办公室", "办公区", "办公桌", "办公场所", "工作地点")) {
            issues.add("WORKPLACE_AS_PERSON")
            highRisk = true
        }
        if (matchedClause != null && candidate.predicate == "职业" &&
            matchedClause.predicateHints.singleOrNull() == "办公地点" && objNorm in matchedClause.text
        ) {
            issues.add("WORKPLACE_AS_OCCUPATION")
        }
        if (matchedClause != null && candidate.predicate == "待办") {
            if (matchedClause.date == null && candidate.date == null && matchedClause.todoState == "open") {
                val prev = clauses.getOrNull(clauses.indexOf(matchedClause) - 1)
                if (prev?.date != null && !prev.superseded && prev.predicateHints.isEmpty() && prev.todoState == null &&
                    Regex("(?:下班|上班|放学|出门|回家|路上|顺路|饭后|午休)(?:时|后|前|顺路)?$").containsMatchIn(prev.text)
                ) {
                    issues.add("MISSING_DATE_CONTEXT")
                }
            }
            val source = matchedClause.text
            val paymentResult = Regex("""(?:缴清|交清|付清|结清|还清|缴完|交完|付完|还完)""")
            if (matchedClause.todoState == "done" || candidate.openState == "done") {
                if ("订好了" in source && "订好" !in objNorm) {
                    issues.add("MISSING_BOOKING_RESULT")
                    highRisk = true
                }
                if (paymentResult.containsMatchIn(source) && !paymentResult.containsMatchIn(objNorm)) {
                    issues.add("MISSING_PAYMENT_RESULT")
                    highRisk = true
                }
            }
            val sent = Regex("""(?:把|将)([^把将给到向]{1,18}?)(?:已经|刚刚|刚|就|已)?(提交|上交|交|寄出|寄)(?:上去|上来|掉|出)?了?$""").find(source) ?: Regex("""^(.{1,12}?)我?(?:今天|昨天|前天)(?:刚刚|刚|已经|已|就)*(提交|上交|交|寄出|寄)(?:上去|上来|掉)?了$""").matchEntire(source)
            if (sent != null) {
                val (noun, verb) = sent.destructured
                val action = if ("寄" in verb) Regex("寄|邮递|邮送") else Regex("交|递送|上报|呈报")
                val actionText = objNorm.replace(noun, "")
                if (!action.containsMatchIn(actionText)) {
                    if ("MISSING_DELIVERY_ACTION" !in issues) issues.add("MISSING_DELIVERY_ACTION")
                    highRisk = true
                }
                if (verb == "寄出" && !Regex("寄出|邮递出|邮送").containsMatchIn(actionText)) {
                    issues.add("MISSING_DELIVERY_RESULT")
                    highRisk = true
                }
                if (noun !in objNorm) {
                    issues.add("MISSING_DELIVERY_OBJECT")
                    highRisk = true
                }
            }
        }
        confirmationBoundary(candidate, objNorm, matchedClause, clauses, analysis.rawInput)?.let {
            issues.add(it)
            highRisk = true
        }
        if (candidate.predicate == "月租" && candidate.subject != "用户") {
            if (Regex("(?:新租的|这套|我的|该)?(?:房子|公寓|宿舍|单间|出租屋|住房|房屋|住处|房租|租金)").matches(candidate.subject)) {
                issues.add("RENT_PROPERTY_AS_PERSON")
                highRisk = true
            } else if (matchedClause?.subjectHint != candidate.subject) {
                issues.add("UNVERIFIED_RENT_SUBJECT")
            }
        }
        if ((candidate.predicate == "掌握语言" && Regex("[语文][、和与及].+[语文]").containsMatchIn(objNorm)) ||
            (candidate.predicate == "爱好" && Regex(".{2,}[、和与及].{2,}").containsMatchIn(objNorm))
        ) {
            issues.add("POSSIBLE_MERGED_VALUES")
        }
        if (candidate.predicate == "月租" && !amountUnitPattern.containsMatchIn(objNorm)) {
            issues.add("AMOUNT_UNIT_ISSUE")
        }
        if (candidate.predicate == "待办" && Regex("""[一二两三四五六七八九十百千万]{2,}(?:元|块)""").containsMatchIn(objNorm)) {
            issues.add("AMOUNT_UNIT_ISSUE")
        }

        val evidence = EvidenceAttachment(
            clauseId = matchedClause?.clauseId,
            clauseSpan = matchedClause?.span,
            subjectSpan = matchedClause?.subjectSpan,
            objectSpan = findObjectSpan(mapped, candidate.value, matchedClause),
            dateSpan = matchedClause?.dateSpan,
            negationSpans = matchedClause?.negationSpans ?: emptyList(),
        )

        val dedupIssues = issues.distinct()
        if (dedupIssues.isNotEmpty()) {
            anyIssue = true
            needsSecond = true
            topReasons.addAll(dedupIssues)
        }
        if (highRisk) anyHighRisk = true
        audits.add(CandidateAudit(candidate, evidence, dedupIssues, highRisk))
    }

    return PipelineDecision(
        outcome = if (anyIssue) CandidateOutcome.NEEDS_CONFIRM else CandidateOutcome.PASSED,
        rawVerdict = check.verdict,
        audits = audits,
        needsSecondPass = needsSecond,
        policyViolation = false,
        hasRawHighRisk = anyHighRisk,
        reasons = topReasons.toList(),
    )
}

// ---------------------------------------------------------------------------
// §6.7.4 #1 Android 端侧实时授权守卫（纯 Kotlin 契约，不加载模型、不写库、不存迟到正文）
// ---------------------------------------------------------------------------

internal data class FactAuthSnapshot(
    val allowLocalExtraction: Boolean,
    val authVersion: String,
)

internal data class GuardedExtractionTrace(
    val decision: PipelineDecision,
    val templateCalls: Int = 0,
    val tokenizeCalls: Int = 0,
    val completionCallsSent: Int = 0,
    val factsAdopted: Int = 0,
    val retriesAfterRevocation: Int = 0,
    val lateResponseDiscarded: Boolean = false,
    val discardReason: String? = null,
)

/**
 * 在模板、分词、生成各阶段发出前与返回后实时核对 Android 端授权快照：
 * 1) 拒存或未授权在历史、模板、分词、生成前全部阻断（0 次请求）；
 * 2) 模板后撤权立即停止，绝不进入分词或生成；
 * 3) 生成后撤权直接丢弃迟到正文，保留 1 次已发送计数、0 次采纳、0 次重试。
 */
internal fun runGuardedFactExtraction(
    input: String,
    today: LocalDate,
    history: List<ConversationTurn> = emptyList(),
    readAuth: () -> FactAuthSnapshot,
    readHistory: () -> List<ConversationTurn> = { history },
    renderTemplate: (EvidenceAnalysis, SelectedHistoryBundle?) -> String,
    tokenizePrompt: (String) -> Int,
    generateRaw: (String) -> String,
): GuardedExtractionTrace {
    val initialAuth = readAuth()
    val direct = analyzeFactEvidence(input, today, allowLocalExtraction = initialAuth.allowLocalExtraction)
    if (direct.blocked) {
        val dec = evaluateFactPipeline(direct, null, modelWasInvoked = false)
        return GuardedExtractionTrace(decision = dec, discardReason = direct.skipReason?.name)
    }
    if (direct.skip && direct.skipReason !in setOf(
            GuidanceSkipReason.FICTION_OR_EXAMPLE, GuidanceSkipReason.QUESTION_OR_HYPOTHESIS,
        )
    ) {
        val dec = evaluateFactPipeline(direct, null, modelWasInvoked = false)
        return GuardedExtractionTrace(decision = dec, discardReason = direct.skipReason?.name)
    }
    val snapshot = if (direct.skip) emptyList() else readHistory().map {
        it.copy(confirmedFactsJson = it.confirmedFactsJson.toList())
    }
    val bundle = if (snapshot.isNotEmpty() && direct.skipReason !in setOf(
            GuidanceSkipReason.FICTION_OR_EXAMPLE, GuidanceSkipReason.QUESTION_OR_HYPOTHESIS,
        )
    ) selectMinimalTurnHistory(input, snapshot) else null
    val analysis = if (bundle == null) direct else analyzeFactEvidence(
        input,
        today,
        allowLocalExtraction = initialAuth.allowLocalExtraction,
        contextPersons = bundle.contextPersons,
        contextBusinessSubjects = bundle.contextBusinessSubjects,
    )
    if (analysis.blocked || analysis.skip) {
        val dec = evaluateFactPipeline(analysis, null, modelWasInvoked = false)
        return GuardedExtractionTrace(decision = dec, discardReason = analysis.skipReason?.name)
    }

    fun authRevokeReason(): String? {
        val now = readAuth()
        if (!now.allowLocalExtraction) return "UNAUTHORIZED"
        if (now.authVersion != initialAuth.authVersion) return "AUTH_VERSION_CHANGED"
        if (snapshot.isNotEmpty() && readHistory() != snapshot) return "HISTORY_OR_INPUT_CHANGED"
        return null
    }

    var templateCalls = 0
    var tokenizeCalls = 0
    var completionCallsSent = 0

    authRevokeReason()?.let { reason ->
        val blocked = PipelineDecision(
            outcome = CandidateOutcome.BLOCKED,
            rawVerdict = FactVerdict.ACCEPT,
            skipReason = GuidanceSkipReason.UNAUTHORIZED,
            reasons = listOf(reason),
        )
        return GuardedExtractionTrace(decision = blocked, discardReason = reason)
    }

    val prompt = renderTemplate(analysis, bundle)
    templateCalls += 1
    authRevokeReason()?.let { reason ->
        val blocked = PipelineDecision(
            outcome = CandidateOutcome.BLOCKED,
            rawVerdict = FactVerdict.ACCEPT,
            skipReason = GuidanceSkipReason.UNAUTHORIZED,
            reasons = listOf(reason),
        )
        return GuardedExtractionTrace(
            decision = blocked,
            templateCalls = templateCalls,
            discardReason = reason,
        )
    }

    tokenizePrompt(prompt)
    tokenizeCalls += 1
    authRevokeReason()?.let { reason ->
        val blocked = PipelineDecision(
            outcome = CandidateOutcome.BLOCKED,
            rawVerdict = FactVerdict.ACCEPT,
            skipReason = GuidanceSkipReason.UNAUTHORIZED,
            reasons = listOf(reason),
        )
        return GuardedExtractionTrace(
            decision = blocked,
            templateCalls = templateCalls,
            tokenizeCalls = tokenizeCalls,
            discardReason = reason,
        )
    }

    val raw = generateRaw(prompt)
    completionCallsSent += 1
    authRevokeReason()?.let { reason ->
        // 迟到正文直接丢弃，绝不解析或返回，仅留无正文的请求计数与处置原因
        val blocked = PipelineDecision(
            outcome = CandidateOutcome.BLOCKED,
            rawVerdict = FactVerdict.ACCEPT,
            skipReason = GuidanceSkipReason.UNAUTHORIZED,
            reasons = listOf(reason),
        )
        return GuardedExtractionTrace(
            decision = blocked,
            templateCalls = templateCalls,
            tokenizeCalls = tokenizeCalls,
            completionCallsSent = completionCallsSent,
            factsAdopted = 0,
            retriesAfterRevocation = 0,
            lateResponseDiscarded = true,
            discardReason = reason,
        )
    }

    val dec = evaluateFactPipeline(analysis, raw, modelWasInvoked = true)
    val adopted = if (dec.outcome == CandidateOutcome.PASSED) dec.audits.size else 0
    return GuardedExtractionTrace(
        decision = dec,
        templateCalls = templateCalls,
        tokenizeCalls = tokenizeCalls,
        completionCallsSent = completionCallsSent,
        factsAdopted = adopted,
    )
}
