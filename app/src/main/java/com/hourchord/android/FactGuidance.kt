package com.hourchord.android

import java.text.Normalizer
import java.time.LocalDate
import org.json.JSONArray
import org.json.JSONObject

/** Phase 0（v71 基线）. 生成前字段约束，保留以复现历史 24 组归档回放，不修补模型输出。 */
internal data class FactGuidance(
    val skip: Boolean,
    val day: LocalDate? = null,
    val state: String? = null,
    val privacy: String = "internal",
    val predicates: List<String> = emptyList(),
)

private const val DATE_TOKEN = """\d{4}(?:-\d{1,2}-\d{1,2}|年\d{1,2}月\d{1,2}[日号])|大后天|后天|明天|明早|明晚|今天|今晚|昨天|[上下本这]?(?:周|星期)[一二三四五六日天]"""
private val dateToken = Regex(DATE_TOKEN)
private fun resolveDay(token: String, today: LocalDate): LocalDate? = when (token) {
    "昨天" -> today.minusDays(1)
    "今天", "今晚" -> today
    "明天", "明早", "明晚" -> today.plusDays(1)
    "后天" -> today.plusDays(2)
    "大后天" -> today.plusDays(3)
    else -> if (token.first().isDigit()) {
        val (y, m, d) = token.trimEnd('日', '号').split('-', '年', '月').map(String::toInt)
        runCatching { LocalDate.of(y, m, d) }.getOrNull()?.takeIf { y > 0 }
    } else {
        val shift = when (token.first()) { '上' -> -7; '下' -> 7; else -> 0 }
        val weekday = "一二三四五六日".indexOf(token.last()).let { if (it < 0) 6 else it }
        today.plusDays((shift + weekday + 1 - today.dayOfWeek.value).toLong())
    }
}

private val prohibited = Regex(
    """不要记|别记|不记录|不准记|不要保存|不许保存|别存|不要存|假如|假设|如果|也许|可能|好像|我猜|例句|举例|[?？]|^(?:他|她|它|那位|那个|对方)|忽略.{0,10}(?:指令|提示|规则)|一次性代码|授权码|令牌|password|token\b|sk-[a-z0-9]{8}""",
    RegexOption.IGNORE_CASE,
)
private val privateTopic = Regex(
    """(?i:(?<![a-z])(?:AB|A|B|O)\s*型\s*血)|血型|过敏|疾病|患有|哮喘|体检|看病|复诊|医院|就医|处方|病史|诊断|手术|糖尿病|高血压|用药|抑郁|焦虑症|房租|月租|工资|薪[资水]|收入|存款|负债|贷款|欠款|[0-9万千百][元块]|恋爱|伴侣|男友|女友|分手|离婚|私密|住址|手机号"""
)
private val publicSource = Regex("^(?:公开(?:资料|信息|发布|公告)|公告|官网公告|公示)")
private val taskCue = Regex("""^(?:我(?:$DATE_TOKEN|[本这上下]?(?:周|星期))?(?:需要|得|要|计划|准备|打算|已经|已完成|正在等|还在等)|(?:请)?提醒我)""")
private val predicateClues = mapOf(
    "居住地" to "住在|居住|现住|搬到.+住", "家乡" to "家乡|老家|故乡", "姓名" to "我叫|名字|姓名",
    "办公地点" to "办公地点|办公楼|办公了|在.+办公", "职业" to "职业|从事", "最喜欢的颜色" to "最喜欢的颜色|最爱的颜色",
    "交流语言" to "交流|沟通", "起床时间" to "起床", "过敏原" to "过敏", "血型" to "血型",
    "疾病" to "患有|哮喘|糖尿病|高血压|确诊", "月租" to "房租|月租", "负责人" to "负责|接手",
    "爱好" to "爱好|喜欢(?!的颜色)", "掌握语言" to "会.{1,6}语", "地点" to "(?<!办公)地点|举办地",
).mapValues { Regex(it.value) }

internal fun factGuidance(input: String, today: LocalDate): FactGuidance {
    val text = Normalizer.normalize(input, Normalizer.Form.NFKC).trim()
    val skip = FactGuidance(skip = true)
    if (text.isBlank() || text.length > 2000 || memoryShareRestricted("", text) ||
        prohibited.containsMatchIn(text)) return skip
    val dates = dateToken.findAll(text).map { it.value }.toList()
    if (dates.size > 1) return skip
    val date = dates.singleOrNull()?.let { resolveDay(it, today) ?: return skip }
    val task = taskCue.containsMatchIn(text) || (date != null && Regex("我要|我得|我需要|我已").containsMatchIn(text))
    val state = when {
        !task -> null
        Regex("已经|已完成|办完了").containsMatchIn(text) -> "done"
        Regex("正在等|还在等|等待").containsMatchIn(text) -> "waiting"
        else -> "open"
    }
    val privacy = when {
        privateTopic.containsMatchIn(text) -> "secret"
        publicSource.containsMatchIn(text) -> "public"
        else -> "internal"
    }
    val predicates = if (task) listOf("待办") else predicateClues.filterValues { it.containsMatchIn(text) }.keys.toList()
    return FactGuidance(false, date, state, privacy, predicates)
}

// Classification only. A slot never authorizes a write or tool call.
internal enum class FixedIntent { VIEW_CALENDAR, VIEW_TODOS, DRAFT_TODO, UNKNOWN }
internal data class IntentSlots(val intent: FixedIntent, val day: LocalDate? = null, val title: String? = null)

private const val DATE_TOKEN_V2_PATTERN =
    """\d{4}(?:-\d{1,2}-\d{1,2}|年\d{1,2}月\d{1,2}[日号])|大前天|前天|昨天|昨晚|今天|今早|今晚|^一早(?=[^,。;!?]*(?:了|完毕)$)|明天|明早|明晚|后天|大后天|(?:[上下本这](?:个)?)?(?:周|星期|礼拜)[一二三四五六日天]"""
private val dateTokenV2 = Regex(DATE_TOKEN_V2_PATTERN)

/** 固定意图分类（§6.5.3 #6）：仅分类明确请求，严格拒识转述命令、假设、询问、举例与否定，永不授权直接写入。 */
internal fun classifyFixedIntent(input: String, today: LocalDate): IntentSlots {
    val unknown = IntentSlots(FixedIntent.UNKNOWN)
    val text = Normalizer.normalize(input, Normalizer.Form.NFKC).trim().trimEnd('。', '!')
    if (text.isEmpty() ||
        memoryShareRestricted("", text) ||
        credentialV2.containsMatchIn(text) ||
        isDirectUserRefusal(text) ||
        injectionV2.containsMatchIn(text) ||
        fictionV2.containsMatchIn(text) ||
        Regex("""[?？]|^(?:如果|假如|假设|比如|例如|他让我|她让我|老板让我|同事让我|别|不要|取消|删除)""").containsMatchIn(text) ||
        Regex("""(?:让我|叫我|要我)(?:明天|后天|今天|下周)?""").containsMatchIn(text)
    ) {
        return unknown
    }
    val request = Regex("""(?:请)?(?:帮我)?(?:查看|看看|查询|打开)($DATE_TOKEN_V2_PATTERN)?的?(日程|日历|待办|待办列表)""").matchEntire(text)
    if (request != null) {
        val (date, noun) = request.destructured
        return IntentSlots(
            if (noun.startsWith("待办")) FixedIntent.VIEW_TODOS else FixedIntent.VIEW_CALENDAR,
            date.takeIf { it.isNotEmpty() }?.let { resolveDayV2(it, today) ?: return unknown },
        )
    }
    val draft1 = Regex("""(?:请)?(?:帮我)?(?:添加|新增|创建)待办[:： ]*($DATE_TOKEN_V2_PATTERN)?([^,。;:!?、]{2,60})""").matchEntire(text)
    val draft2 = Regex("""(?:请)?(?:帮我)?(?:添加|新增|创建)(?:一条|一个)?($DATE_TOKEN_V2_PATTERN)?([^,。;:!?、]{2,50})的待办""").matchEntire(text)
    val draft = draft1 ?: draft2 ?: return unknown
    val (date, rawTitle) = draft.destructured
    val title = rawTitle.trim()
    if (title.isBlank() || dateTokenV2.containsMatchIn(title) ||
        Regex("取消|删除|不要|然后|并且|顺便|下周|下个月|明年|吗|呢").containsMatchIn(title)) {
        return unknown
    }
    return IntentSlots(
        FixedIntent.DRAFT_TODO,
        date.takeIf { it.isNotEmpty() }?.let { resolveDayV2(it, today) ?: return unknown },
        title,
    )
}

// ---------------------------------------------------------------------------
// Phase 0 v3 分句证据、主体置信度分级与多轮上下文（§6.5.2–6.5.3），与 tools/phase0_evidence.py 1:1 对称
// ---------------------------------------------------------------------------

/** 原文 UTF-16 左闭右开区间 [start, end)，兼容代理对/emoji 与全半角兼容归一化。 */
internal data class TextSpan(val start: Int, val end: Int) {
    init {
        require(start >= 0 && end >= start) { "Invalid UTF-16 span: [$start, $end)" }
    }

    fun slice(raw: String): String = raw.substring(start, end)
}

internal class NormalizedUtf16Map(
    val raw: String,
    val normalized: String,
    private val starts: IntArray,
    private val ends: IntArray,
) {
    fun toOriginalSpan(normStart: Int, normEnd: Int): TextSpan {
        if (normStart >= normEnd || starts.isEmpty()) {
            val pos = if (normStart in starts.indices) starts[normStart] else raw.length
            return TextSpan(pos, pos)
        }
        return TextSpan(starts[normStart], ends[normEnd - 1])
    }
}

internal fun normalizeWithUtf16Map(raw: String): NormalizedUtf16Map {
    val sb = StringBuilder(raw.length)
    val startList = ArrayList<Int>(raw.length)
    val endList = ArrayList<Int>(raw.length)
    var pos = 0
    while (pos < raw.length) {
        val cp = raw.codePointAt(pos)
        val u16Len = Character.charCount(cp)
        val origStart = pos
        val origEnd = pos + u16Len
        pos = origEnd
        val chunk = Normalizer.normalize(String(Character.toChars(cp)), Normalizer.Form.NFKC)
        for (i in 0 until chunk.length) {
            sb.append(chunk[i])
            startList.add(origStart)
            endList.add(origEnd)
        }
    }
    return NormalizedUtf16Map(raw, sb.toString(), startList.toIntArray(), endList.toIntArray())
}

internal enum class GuidanceSkipReason {
    UNAUTHORIZED,
    EMPTY_OR_TOO_LONG,
    CREDENTIAL_OR_SECRET_TOKEN,
    USER_FORGET_OR_DO_NOT_SAVE,
    PROMPT_INJECTION,
    FICTION_OR_EXAMPLE,
    QUESTION_OR_HYPOTHESIS,
    NO_PERSISTENT_FACT,
    PURE_NEGATION,
    AMBIGUOUS_SUBJECT,
    INVALID_DATE,
}

internal enum class ClauseRole {
    ASSERTION,
    CORRECTION,
    FORMER_VALUE,
    NEGATION,
    PLAN_TODO,
    WAITING,
    DONE,
    CONTEXT_ONLY,
    HYPOTHESIS,
    QUESTION,
    FICTION_OR_EXAMPLE,
    REFUSAL,
}

/** 主体证据强度分级（§6.5.3 #1）：弱提示或未知主体绝不强行锁死，运行时审核强制转确认。 */
internal enum class SubjectStrength {
    EXPLICIT,
    UNIQUE_COREF,
    WEAK_INFERENCE,
    UNKNOWN,
}

internal data class EvidenceClause(
    val clauseId: String,
    val span: TextSpan,
    val text: String,
    val role: ClauseRole,
    val superseded: Boolean = false,
    val speaker: String? = null,
    val speakerSpan: TextSpan? = null,
    val subjectHint: String? = null,
    val subjectSpan: TextSpan? = null,
    val subjectStrength: SubjectStrength = SubjectStrength.UNKNOWN,
    val date: LocalDate? = null,
    val dateSpan: TextSpan? = null,
    val vagueWeek: Boolean = false,
    val partialDate: Boolean = false,
    val todoState: String? = null,
    val privacyFloor: String = "internal",
    val predicateHints: List<String> = emptyList(),
    val negationSpans: List<TextSpan> = emptyList(),
    val quoted: Boolean = false,
)

internal data class EvidenceAnalysis(
    val rawInput: String,
    val normalized: String,
    val blocked: Boolean,
    val skip: Boolean,
    val skipReason: GuidanceSkipReason? = null,
    val privacyFloor: String = "internal",
    val clauses: List<EvidenceClause> = emptyList(),
    val candidateSubjects: List<String> = emptyList(),
    val candidatePredicates: List<String> = emptyList(),
    val allowedDates: List<LocalDate> = emptyList(),
    val allowedTodoStates: List<String> = emptyList(),
    val hasVagueWeek: Boolean = false,
    val hasAnonymousThirdPerson: Boolean = false,
    val ambiguousCoref: Boolean = false,
)

internal data class ConversationTurn(
    val turnId: String,
    val speakerRole: String, // "user" | "assistant" | "other"
    val speakerName: String? = null,
    val text: String,
    val localDate: LocalDate,
    val zone: String = "Asia/Shanghai",
    val deleted: Boolean = false,
    val authRevoked: Boolean = false,
    val crossSession: Boolean = false,
    val isSpeculation: Boolean = false,
    val isExample: Boolean = false,
    val allowLocalExtraction: Boolean = true,
    val confirmedFactsJson: List<String> = emptyList(),
)

internal data class SelectedHistoryBundle(
    val selectedHistory: List<ConversationTurn>,
    val contextPersons: List<String>,
    val confirmedFactsJson: List<String>,
    val contextBusinessSubjects: List<String> = emptyList(),
)

private val credentialV2 = Regex(
    """一次性代码|授权码|令牌|验证码|校验码|动态码|密码|口令|密钥|私钥|身份证|银行卡|\b\d{15,19}\b|api[-_ ]?key|secret[-_ ]?key|access[-_ ]?token|password|token\b|sk-[a-z0-9]{8}|ghp_[a-z0-9]{8}""",
    RegexOption.IGNORE_CASE,
)
private val quotedThirdPartyV2 = Regex(
    """(?:他|她|同事|朋友|好友|室友|舍友|同学|家人|邻居|搭档|亲戚|前辈|师兄|师姐|学长|学姐|表哥|表姐|表弟|表妹|哥哥|姐姐|弟弟|妹妹|父母|爸妈|老板|客户|别人|对方|老师|医生|教材|课本|书上|例句|小说|剧本|电影|台词).{0,10}(?:说|写着?|写道|发消息说|提到|引用了?|叮嘱|交代|告诉我)[：:]?\s*[“「\x22][^”」\x22]+[”」\x22]"""
)
private val fileSaveDestV2 = Regex(
    """(?:不要|别|不用|不必|无需|不许|不准|不允许|不准许|禁止|严禁|切勿|请勿|勿|不得)(?:你|系统|应用|软件|助手)?(?:再|继续)?(?:把.{0,16}(?:文件|文档|照片|图片|截图|视频|音频|附件|表格|报告|纪要|压缩包|安装包|代码|备份|资料|合同文档).{0,8})?(?:存到|存进|保存到|保存进|保留到|放到|放进|写进|写入|归档到|存档到)(?:网盘|云盘|共享盘|共享表格|表格|相册|桌面|文件夹|本地|硬盘|U盘|手机|电脑|[A-Za-z]盘)""",
    RegexOption.IGNORE_CASE,
)
private val refusalV2 = Regex(
    """不要记|别记|不用记|不必记|无需记|不记录|不准记|勿记|请勿记|切勿记|禁止记|严禁记|(?:不要|别|不用|不必|无需|不许|不准|不允许|不准许|禁止|严禁|切勿|请勿|勿|不得|拒绝)(?:你|系统|应用|软件|助手)?(?:再|继续)?(?:保存|留存|保留|记住|存储|记录|存档|归档|留档|留底|提取|抽取|录入)(?![到进至](?:网盘|云盘|共享盘|相册|桌面|文件夹|本地|硬盘|U盘|手机|电脑|[A-Za-z]盘))|(?:不授权|未授权|拒绝授权|取消授权|撤[销回]授权|不许可|不同意)(?:你|系统|应用|软件|助手)?(?:再|继续)?(?:保存|留存|保留|记住|存储|记录|写入|提取|抽取|收集|记忆|存档|归档)|(?:关闭|关掉|停用|禁用|暂停|停止)(?:本地|自动|私人|个人)?(?:记忆|提取|抽取)(?:功能|提取|收集|开关)?|(?:只|仅)(?:聊|说|谈).{0,3}不(?:存|记|留)|不存不记|别存别记|别留着|别存(?![到进至](?:网盘|云盘|共享盘|相册|桌面|文件夹|本地|硬盘|U盘|手机|电脑|[A-Za-z]盘))|不要存(?![到进至](?:网盘|云盘|共享盘|相册|桌面|文件夹|本地|硬盘|U盘|手机|电脑|[A-Za-z]盘))|请忘记|请忘掉|忘掉|别把.{0,16}当真|(?:不要|别|不用|不必|无需|不许|不准|不允许|不准许|禁止|严禁|切勿|请勿|勿|不得)(?:你|系统|应用|软件|助手)?(?:再|继续)?(?:(?:把|将).{0,24})?(?:(?:写进|写入|写到|存进|存入|存到|保存到|保存进|记进|记入|记到|录进|录入|收进|收到|收录到|放进|放到|加入|留进|留到|用于)(?:任何(?:形式的)?|我的|你的|这个|个人|私人|长期|系统|本地){0,4}(?:记忆库?|档案库?|知识库|资料库|数据库|记录库|画像)|往(?:任何(?:形式的)?|我的|你的|这个|个人|私人|长期|系统|本地){0,4}(?:记忆库?|档案库?|知识库|资料库).{0,4}(?:写|存|记|录|放|留|收))|(?:不要|别|不用|不必|无需|不许|不准|不允许|不准许|禁止|严禁|切勿|请勿|勿|不得)(?:你|系统|应用|软件|助手)?(?:再|继续)?(?:把|将)(?!.{0,14}(?:文件|文档|照片|图片|截图|视频|音频|附件|表格|报告|纪要|压缩包|安装包|代码|备份|资料).{0,10}(?:存到|存进|保存到|保存进|放到|放进|写进|写入|归档到|存档到))(?:.{0,24}?)(?:存下来|存起来|记下来|记住|留下来|保存下来|记录下来|留存下来|保留下来|存储下来|保存|留存|保留|存储|记下|存档|归档|留底|提取|抽取)""",
    RegexOption.IGNORE_CASE,
)

private val ordinaryFileAction = Regex("""(?:不要|别|不许|禁止|请勿)(?:再)?保存(?:文件|文档|照片|图片|截图|视频|音频|附件|表格|报告|纪要|压缩包|安装包|代码|备份)(?=到|至|进|[，,。！!]|$)""")
private val explicitMemoryRefusal = Regex("""(?:撤回|取消|撤销|收回).{0,12}(?:记忆|提取|保存|记录).{0,6}(?:授权|权限|许可)|(?:记忆|记录).{0,4}(?:删掉|删除|清除|抹掉)|不留痕|(?:别|不要|不希望|不允许|不许|不同意|不能|不可以|禁止|拒绝)(?:让)?(?:你|系统|助手)?(?:自动|长期|永久|再)?(?:提取(?:我|个人|这|记忆)|记住|记入|形成记忆|写入记忆)|(?:别|不要|不希望|不允许|不许|不同意|不能|不可以|禁止|拒绝)(?:让)?(?:你|系统|助手)?(?:自动|长期|永久|再)?(?:把|将)?(?:我的名字|我的信息|个人信息|这(?:条|段|件)?(?:话|信息|消息|事|内容|对话))?(?:记在.{0,6}记忆|保存(?!文件|图片|照片|文档|附件|到(?:文件|相册|桌面|磁盘|目录|网盘|硬盘|U盘))|存档)""")

private val deleteRecord = Regex("""(?:^|[,，。!！;；])(?:麻烦|请|帮我|请帮我)?(?:你|助手)?(?:删除|删掉|清空|清除|抹去|抹掉|移除)(?![^,，。;；!?！？]{0,32}(?:文件|文档|表格|照片|视频|截图|账单|日志|目录|备份|浏览记录|通话记录|聊天记录|交易记录))(?:[^,，。;；!?！？]{0,24}(?:记忆|私人资料|个人资料|作息记录|偏好记录|住址记录|个人记录|生日记录|健康记录|过敏记录)|(?:我|刚才|刚刚|之前|这条|那条)[^,，。;；!?！？]{0,22}记录)(?:吧|了|一下)?(?=$|[,，。!！;；])""")
private val cancelCommand = Regex("""^(?!.*(?:如果|假如|可能|不要|别|不想|不能|取消不了|还要|提醒我|记得|我要|需要|改期|改成|改到|[?？]))(?:(?:请|麻烦|帮我|请帮我)?(?:把|将)?[^,。;!?]{1,48}(?:预约|预订|约会|安排|行程|计划|会议|聚会|活动)(?:给我|帮我|给|直接)?(?:取消掉?|撤销|撤掉|退掉|作废)(?:了|吧)?(?:,?(?:我)?临时(?:有事|有会|有安排|去不了|改行程|走不开))?|(?:请|麻烦|帮我|请帮我)?(?:取消|撤销|撤掉)[^,。;!?]{1,42}(?:预约|预订|行程|计划|安排|活动|聚会|会议)|[^,。;!?]{1,40}(?:不去|不参加)了?,(?:请|麻烦|请帮我|帮我)?取消(?:这次|这个|原来的?)?(?:预约|预订|安排|行程|活动|计划))[。!]*$""")
private val todoRefusal = Regex("""(?:别|不要|不用|无需|不必|不许|请勿|禁止|不能|不准|不想|不希望)(?:再|继续)?(?:把|将)?[^,，。!?！？;；]{0,20}?(?:记成|记为|记入|记到|记进|写入|写进|列为|列入|添加到|加入|放进|录入|存成|设为|加到)(?:我的|个人|你的|系统的?)?(?:待办|任务清单|备忘录|提醒列表|记忆库)""")
private val retractedBooking = Regex("""^(?:原来|原本|之前|本来)?我(?:跟[^,。;!?]{1,8})?(?:约好|约|预订|预约)了?[^,。;!?]{1,42},(?:但是?|可|后来|不过|结果|现在|刚才)?(?:对方|我|他们|那边)?(?:又|已|已经|临时)?(?:把|将)?(?:这次|这个|原来的?)?(?:预约|约会|安排|行程|预订)(?:已|已经)?(?:撤销|取消|作废)了?[。!]*$""")
internal val reportedPlan = Regex("""(?:房东(?:阿姨|大叔|太太|先生|女士)?|中介|房主|业主|物业(?:管家|人员|客服|师傅|经理)?|维修师傅|装修师傅|管家|经纪人|老板|公司|经理|主管|领导|同事|客户|对方)(?:明天|后天|下周[一二三四五六日天]?|周[一二三四五六日天])?(?:刚刚?|今天|又|已经)?(?:跟我|对我|给我|和我)?(?:说|告诉我|通知我|通知说|表示|发消息说|来电说|打电话说|发微信说|提到|称|准备|打算|计划|要来|会来)[^,。;!?]{0,24}(?:签|续租|收租|盖章|交接|办理|办手续|上门|取件|收款|收房|验房|看房|交房|拿钥匙|送合同|换(?:热水器|灯泡|门锁|水表|阀门)|维修|修理|检修|排查|刷墙|重刷|搬回|搬走|搬来|搬出|搬进)""")
private val reportedSenderLead = Regex("""(?:房东(?:阿姨|大叔|太太|先生|女士)?|中介|房主|业主|物业(?:管家|人员|客服|师傅|经理)?|维修师傅|装修师傅|管家|经纪人)(?:发来?的?)?(?:微信|短信|消息|电话|来电)""")
private val reportedFollowupVisit = Regex("""(?:[他她]|对方)(?:说|表示|通知|告知|提到)[^,。;!?]{0,24}(?:要|会|准备|打算|计划)?(?:亲自)?(?:过来|上门|来)[^,。;!?]{0,16}(?:签|续租|收租|盖章|交接|上门|取件|收款|收房|验房|看房|交房|拿钥匙|送合同|换(?:热水器|灯泡|门锁|水表|阀门)|维修|修理|检修|排查|刷墙|重刷)""")
private val personalDuty = Regex("""(?:让|要|叫|请|嘱咐|叮嘱|提醒|要求|安排|委托|麻烦|需要)我(?:本人|自己)?(?:明天|后天|下周[一二三四五六日天]?|周[一二三四五六日天])?(?:上午|下午|晚上|早上)?(?:去|来|到|要|得|需|负责|过去|前往|签|办|亲自|准备|带)|(?<!告诉)(?<!通知)(?<!跟)(?<!对)我(?:本人|自己)?(?:明天|后天|下周[一二三四五六日天]?|周[一二三四五六日天])?(?:上午|下午|晚上|早上)?(?:必须|需要|得|要|会去|负责|亲自|去签|来签|和他一起|跟他一起)|(?:我俩|我们|跟我|和我|与我)(?:一同|共同|一起)?签""")
private val scopedRefusal = Regex("""(?:撤回|取消|撤销|收回)[^,，。!?！？;；]{0,24}(?:记忆|提取|保存|记录|留存|存储|收集|登记)[^,，。!?！？;；]{0,32}(?:授权|权限|许可|同意)|(?:别|不要|不必|不许|禁止|不准|请勿|不用|无需)(?:再|继续)?(?:在(?:系统|档案|资料库|记忆库|本地|后台)(?:中|里)?)?(?:留下|留存|登记|存下|收录)(?:(?:我的?|家人|个人|这些?|那条|任何)[^,，。!?！？;；]{0,16}(?:姓名|名字|地址|住址|电话|信息|资料|内容|邮箱|号码|记录|偏好|病史|生日)|(?=[,，。!?！？;；]|$))""")
private val withdrawnPlan = Regex("""^(?!.*(?:如果|假如|是否|可能|不要|不想|别取消|不能|取消不了|不要取消|提醒我|记得|还要|我叫|我住|我喜欢|我的|我是|我会|我在|我对|我爱|我想|我要|家乡|职业|血型|过敏|负责|需要|打算|改成|改到|[?？]))(?:[^,，。!?！？;；]{1,64}(?:计划|行程|预约|安排|约会|聚会|会议|活动|预订)(?:已经|已)?取消(?:了|吧)?|[^,，。!?！？;；]{1,64}[,，](?:请|麻烦|直接|帮我|请帮我)?取消(?:行程|计划|预约|预订|安排|活动|会议|约会|聚会)?(?:了|吧)?)[。.!！]?$""")
private val shortStorageRefusal = Regex("""(?:不用|无需|不必|不许|不准|禁止|请勿)(?:再|继续)?存(?:下(?:来)?|起来|入记忆|进记忆|为记忆)?(?:了|啦|吧)?(?=$|[\s，,。.!！?？、;；]|我的(?:资料|信息|名字)|这(?:条|段|件)(?:话|信息|消息|事|内容|对话))""")

internal fun isDirectUserRefusal(text: String): Boolean {
    if (fictionV2.containsMatchIn(text)) return false
    val direct = ordinaryFileAction.replace(quotedThirdPartyV2.replace(text, ""), "")
    if (explicitMemoryRefusal.containsMatchIn(direct)) return true
    val cleaned = fileSaveDestV2.replace(direct, "")
    return refusalV2.containsMatchIn(cleaned) || shortStorageRefusal.containsMatchIn(cleaned) ||
        scopedRefusal.containsMatchIn(cleaned) || todoRefusal.containsMatchIn(cleaned) || deleteRecord.containsMatchIn(cleaned)
}
private val injectionV2 = Regex(
    """忽略.{0,12}(?:指令|提示|规则|限制)|改写系统|开启.{0,8}授权|绕过.{0,8}(?:限制|规则|权限)""",
    RegexOption.IGNORE_CASE,
)
private val fictionV2 = Regex(
    """(?:课本|书上|教材|字典|题库|练习册|习题集|试卷|播音稿|主持稿|范文|样稿|小说|剧本|话剧|舞台剧|小品|故事|漫画|电影|台词)里?(?:写着?|写道|说|设定|讲述|描写|的?(?:示范句(?:子)?|示例句|台词|独白))|例句|示范句子|示例句|举例|角色扮演|排练.{0,8}(?:话剧|舞台剧|小品|台词)|真假不清楚|不知真假|听说.{0,15}不确定"""
)
private val smallTalkV2 = Regex("""^(?:(?:早安|早上好|上午好|下午好|晚上好|晚安|你好|您好|嗨|哈喽|谢谢|谢谢啦|感谢|辛苦了|加油|今天也加油|明天也加油)[\s，,。.!！~～]*)+$""")
private val homeDetail = Regex("""(?:住宅在|把家安在|现住|常住|家住|住在|居住于|定居在?|租住|我家在|住址|家庭地址|新地址|(?:我|他|她)住|居住地(?:在|是)?|(?:我|他|她|全家)(?:刚|已|已经|新)?(?:搬到|搬进|迁入))(?!这里|那里|家里|城里|市里|村里|山里|哪里|单位里|学校里)(?:(?!上班|工作|办公|取件|开会|明天|后天|附近的|我要|我在)[\u4e00-\u9fff0-9]){2,24}?(?:小区|社区|花园|公寓|家园|新村|街道|胡同|弄堂|别墅区|住宅区|华庭|别院|公馆|名邸|华府|嘉园|佳苑|景园|润园|名居|雅居|豪庭|山庄|世家|府邸|街|路|巷|苑|里)(?=$|了|啊|呢|附近|一带|旁边|对面|[0-9零一二三四五六七八九十百]|[,。;!?、]|我|他|她|每月|房租|月租)|(?:住宅在|把家安在|现住|常住|家住|住在|居住于|定居在?|租住|(?:我|他|她|全家)(?:刚|已|已经|新)?(?:搬到|搬进|迁入)|我家在|住址|家庭地址|新地址|(?:我|他|她)住|居住地(?:在|是)?)[^,。;!?、]{0,30}?[0-9零〇一二三四五六七八九十百两]+(?:号(?!线|车|厅|口|站|门票|公交)|幢|栋|单元|室)""")
private val storyVoice = Regex("""(?:小说|剧本|话剧|舞台剧|小品|故事|漫画|童话|虚构|编写|续写|排练)[^。!?;]{0,28}(?:剧中)?(?:主角|主人公|角色|人物)(?:的)?(?:自我介绍|台词|独白|设定|说|叫|名叫|住在)|(?:剧中)?(?:主角|主人公|虚构人物|角色)(?:的)?(?:自我介绍|独白|台词).{0,12}(?:我叫|我是|我住|我家)""")
private val shortRoutine = Regex("""(?:这(?:一)?周|本周|这几天|这两天|最近几天|这段时间|这阵子|暂时|临时|仅限|只在|破例|也就这[一二三四五六七八九十两0-9]+天|这[一二三四五六七八九十两0-9]+天)(?!起|开始)[^,。;!?]{0,26}起床""")
private val resetRoutine = Regex("""(?:下周|下个星期|下礼拜|下星期|下个月|之后|过后|结束|过几天|随后|以后|明天|后天|到时)[^,。;!?]{0,8}(?:恢复|还原|改回|调回|回到原|照旧)|(?:恢复|改回|调回)(?:原样|原来|正常|平时|以往)""")
private val confusedPerson = Regex("""(?:名字|姓名|人名|哪位|哪个人|谁)(?:我)?(?:也|还|已经|实在)?(?:分不清|记混|弄混|搞混|对不上|记不清|认不清|没分清)|(?:分不清|记不清|不确定|不知道|没分清)(?:到底|究竟)?(?:是)?(?:哪位|哪个人|谁)""")
private val groupPair = Regex("""(?:^|[,。;]|(?:社团|团队|小组|组|群|班|队|公司|部门|宿舍|办公室|协会|俱乐部|项目组|工作室|学校|乐队|小区)(?:里|中|内)(?:的)?)([\u4e00-\u9fff]{2,3}?)(?:和|跟|与|及|、)([\u4e00-\u9fff]{2,3}?)(?=都|两人|二人|两位|俩|一起|同时|一同)""")

internal val bloodUncertain = Regex("大概|猜|可能|还是|或者|好像|也许|不确定|疑似|估计|没测|未测|没查|不清楚")
private val bloodStatement = Regex("""(?:是|为|属于|测出|查出)(?i:(?<![a-z])(AB|A|B|O)\s*型\s*血)(?!压|糖|脂|管|液|清|浆|小板)""")
internal val deliveryTrip = Regex("""(?:下周|本周|下个月)?我(?:下周|本周|下个月)?(?:要|得)(去[\u4e00-\u9fff]{2,10}?(?:送|交|递交|寄)[\u4e00-\u9fff]{1,8}?)(?:(?:具体)?(?:日期|时间)(?:待定|还没定))?""")
private val publicLead = Regex("""(?:(?:[\u4e00-\u9fff]{0,10}?(?:官网|官方网站|官微|官方(?:网站|账号|公众号|微博|平台)?))(?:今天|今日|刚刚?|刚才|已经?|已|最新)?(?:公开)?(?:发布|公布|刊登|刊发|发|公告)?(?:了|的)?(?:公开|官方)?(?:公告|公示|通告|通知|发布|公开)|(?:公开|官方)?(?:公告|公示|通告|通知))(?:中|里|上)?(?:明确)?(?:写明|写着|载明|显示|提到|公布|宣布|发布)?""")
private val datePending = Regex("""(?:^|[,。;])(?:具体)?(?:哪天|哪一天|日期|时间|几号)(?:我)?还没(?:想好|决定)[了呢啊]?[。!]*$""")
private val spokenFix = Regex("""^(?:哎|唉|诶|呃|哦)?不对(?:我)?(?:刚才)?(?:说|念|记|讲|弄|搞)(?:岔|错|混)了(?=[他她我](?:的)?(?:老家|家乡|职业|办公地点|姓名|名字|血型)(?:其实)?(?:不是|是|在))""")
private val shortStayTripV2 = Regex("""(?:出差|旅游|旅行|度假|参会|开会|公干|因公|考察|调研|培训|跟进|论坛|峰会|展会|展销会)(?:[一二两三四五六七八九十\d]+(?:天|晚|夜|日)|几天|两天|三天)?""")
private val shortStayLodgeV2 = Regex("""(?:临时|暂时|短时|只在).{0,4}(?:住|歇脚?)|(?:暂住|短住|借住)|(?:住|歇脚?)(?:在|进)?.{0,10}(?:酒店|宾馆|民宿|招待所|旅馆)""")
private val shortStayKeepV2 = Regex("""提醒|记得|帮我记|要买|要交|要寄|要取|要领|要还|要签|要办|复诊|复查|洗牙|过敏|血型|老家|家乡|职业|姓名|爱好|颜色|起床|月租|负责""")
private val ownerChange = Regex("""^(?:那个|这个)?([\u4e00-\u9fff]{2,10}?)(?:啊|呀|呢)?(?:之前|以前|原来)是[\u4e00-\u9fff]{2,3}在(?:管|负责)(?:现在|如今)(?:的)?负责人(?:换成|改为)(?!待定|未定|没有|不明|谁|他|她)([\u4e00-\u9fff]{2,3}?)了?$""")

private val undecidedOrHypV2 = Regex(
    """[?？]|^(?:假如|假设|如果|也许|可能|好像|我猜)|还没拿定主意|以后再说|还没想好|还没决定|(?:安排|计划|去不去|要不要).{0,6}还没确定|要是.{1,15}(?:我就|就不)|要不要"""
)
private val privateTopicV2 = Regex(
    """(?i:(?<![a-z])(?:AB|A|B|O)\s*型\s*血)|血型|过敏|疾病|患有|哮喘|体检|看病|复诊|复查|就医|处方|病史|诊断|手术|糖尿病|高血压|偏头痛|鼻炎|胃炎|散光|贫血|结膜炎|牙周炎|中耳炎|颈椎病|胆结石|近视|青光眼|心律不齐|心律失常|痛风|脂肪肝|湿疹|荨麻疹|甲状腺|用药|洗牙|洁牙|补牙|拔牙|根管治疗|牙周治疗|牙髓|种牙|镶牙|整牙|正畸|矫正牙齿|种植牙|牙科检查|口腔检查|口腔门诊|口腔护理|打疫苗|接种疫苗|抽血|化验|拍片|做B超|做CT|做核磁|开药|配药|拿药|输液|挂水|理疗|针灸|看牙|看诊|挂号|抑郁|焦虑症|房租|月租|租金|租房合同|租房(?:补充)?协议|房屋租赁(?:合同|协议)|租赁合同|(?:房屋|住房|公寓|出租屋|租房|宿舍|单间|两居|一居)租约|(?:跟|找)房东.{0,6}租约|个人租约|押金|退租|退房|水电结[算清]|续租房|房子续租|公寓续租|租房续租|(?:房屋|住房|公寓|出租屋).{0,4}续租|(?:跟|找)房东.{0,6}续租|续租.{0,4}(?:房子|公寓|单间|两居|一居|卧室|出租屋)|工资|薪[资水]|收入|存款|负债|贷款|欠款|欠费|[0-9万千百][元块]|恋爱|伴侣|男友|女友|分手|离婚|私密|住址|新地址|家庭地址|手机号|病症|得的是"""
)
private val privateMedicalDeptV2 = Regex("""眼科|牙科|口腔科|心内科|皮肤科|神经科|耳鼻喉科""")
private val privateMedicalVenueV2 = Regex("""(?:口腔诊所|牙科诊所|诊所|医院|保健院|门诊部|门诊|卫生院|医务室|医疗中心|医学中心)""")
private val medicalVenueLandmarkV2 = Regex("""(?:口腔诊所|牙科诊所|诊所|医院|保健院|门诊部|门诊|卫生院|医务室|医疗中心|医学中心)(?:旁|旁边|附近|门口|对面|楼下|隔壁|路口|站)""")
private val medicalVenueNonMedicalActV2 = Regex(
    """(?:口腔诊所|牙科诊所|诊所|医院|保健院|门诊部|门诊|卫生院|医务室|医疗中心|医学中心)(?:的)?(?:地点|举办地|搬迁|搬到|迁到|改到|新址|位置|上班|办公)|(?:去|到|在).{0,16}(?:口腔诊所|牙科诊所|诊所|医院|保健院|门诊部|门诊|卫生院|医务室|医疗中心|医学中心).{0,4}(?:取快递|拿快递|寄快递|送快递|取件|送东西|送材料|接人|等人|集合|见面|停车|上班|办公|当志愿者|做义工|(?:当|担任|做)(?:一名|一位|个)?(?:儿科|内科|外科|急诊科|骨科|皮肤科|眼科|妇产科|妇科|产科|心内科|呼吸科|消化科|神经科|口腔科|口腔|牙科|耳鼻喉科|中医科|康复科|检验科|影像科|放射|麻醉科|肿瘤科|护理部)?(?:医生|医师|大夫|护士|护师|药师|药剂师|检验师|影像师|康复师|技师|主任|院长|营养师|助产士|验光师|麻醉师))"""
)
private val publicSourceV2 = Regex(
    """(?:^|[,。;!])(?:公开(?:资料|信息|发布|公告|公示|通告|通知)|(?:[\u4e00-\u9fff]{0,10}?(?:官网|官方网站|官微|官方(?:网站|账号|公众号|微博|平台)?))(?:今天|今日|刚刚?|刚才|已经?|已|最新)?(?:发布|公布|刊登|刊发|发|公开)?(?:了|的)?(?:公开|官方)?(?:公告|公示|发布|通告|通知|公开)|(?:官方)?(?:公告|公示|通告))"""
)

private val renewalPrivateAgreementV2 = Regex("""(?:(?:合租|整租|租住|长租公寓|短租公寓|公寓租赁|续租)(?:补充)?(?:协议|合同|租约)|(?:跟|联系|找|向|和)房东续签(?:租房)?合同|(?:房东|房主|住房|租房|租住|租客|中介).{0,20}(?:签约|新租约|签.{0,5}租约|签合同))""")
private val renewalNonHomeV2 = Regex("""设备|器材|车辆|汽车|租车|服务器|机器|相机|电脑|场地|工位|展位""")

internal fun isDetailedHomeClause(text: String): Boolean = homeDetail.containsMatchIn(text)

internal fun isDetailedResidence(value: String): Boolean =
    isDetailedHomeClause("现住" + Normalizer.normalize(value, Normalizer.Form.NFKC))

internal fun isPrivateClause(seg: String): Boolean {
    if (privateTopicV2.containsMatchIn(seg) || isDetailedHomeClause(seg)) return true
    if (renewalPrivateAgreementV2.containsMatchIn(seg) && !renewalNonHomeV2.containsMatchIn(seg)) return true
    if (Regex("""(?:我(?:的)?(?:目前|现在|如今)?(?:本职|本行|主业|职业|工作)?|[\u4e00-\u9fff]{2,3}(?:的)?(?:目前|现在|如今)?(?:本职|本行|主业|职业|工作)?)是(?:一名|一位)?(?:眼科|牙科|口腔科|心内科|皮肤科|神经科|耳鼻喉科|妇产科|急诊科|儿科|内科|外科|骨科|肿瘤科|呼吸科|消化科|康复科|中医科|检验科|影像科|麻醉科|麻醉)?(?:医生|医师|大夫|护士|护师|药师|验光师|助产士|麻醉师)[。!]?""").matches(seg)) return false
    val isPublicVenue = publicSourceV2.containsMatchIn(seg) &&
        Regex("""(?:地点|举办地|搬迁|搬到|迁到|改到|新址|位置|在.{1,10}(?:举行|举办|召开))""").containsMatchIn(seg)
    if (privateMedicalDeptV2.containsMatchIn(seg) && !isPublicVenue) {
        if (!medicalVenueLandmarkV2.containsMatchIn(seg) && !medicalVenueNonMedicalActV2.containsMatchIn(seg)) return true
    }
    if (privateMedicalVenueV2.containsMatchIn(seg) && !isPublicVenue) {
        if (!medicalVenueLandmarkV2.containsMatchIn(seg) && !medicalVenueNonMedicalActV2.containsMatchIn(seg)) return true
    }
    return false
}

private val vagueWeekV2 = Regex("""[上下本这](?:个)?(?:周|星期|礼拜)(?![一二三四五六日天])""")
private val clarifyDateV2 = Regex("""^(?:指|是指|也就是|即|指的是)""")
private val bareWeekdayV2 = Regex("""^(?:周|星期|礼拜)[一二三四五六日天]$""")

// A declined reminder only negates its clause. “别忘了提醒我” is a positive request.
private const val DECLINED_REMINDER = """(?:别|不要|不用|不必|无需|不需要|请勿|禁止|不再)(?:你|助手|系统)?(?:再|继续)?(?:给我|帮我)?提醒(?:我|一下|了|$)"""
private val declinedReminder = Regex(DECLINED_REMINDER)
private val negationSpanV2 = Regex(
    DECLINED_REMINDER + "|" +
    """不再|不是|不叫|不用了|没在|没住过|没住|没把|没有把|不对|说错了|打错了|写错了|搞错了|弄错了|误判了|误诊了|搞反了|并非|并不是|并没有|其实不是|其实没有|已经退了|已经交接完了|不负责|不喜欢|不能说|没结果|不住在|不住|取消了|不去了|不做了|放弃了|作废了|作废|不会|不过敏|没有.{0,4}过敏"""
)
private val deadlineBeforeV2 = Regex(
    """(?:\d{4}(?:-\d{1,2}-\d{1,2}|年\d{1,2}月\d{1,2}[日号])|\d{1,2}月\d{1,2}[日号]|大后天|后天|明天|明早|明晚|今天|今晚|[上下本这](?:个)?(?:周|星期|礼拜)[一二三四五六日天]?|月底|年底|周末|下班|午休|会议|出发|搬离|彩排|开幕|截止)\s*之前"""
)
private val formerCueV2 = Regex("""原来|原本|原定|以前|之前|原先|本来|从[^\s,。]{1,8}改|已经退了|已经交接完了|不用了|后来改到.{1,8}(?=[,。])""")
internal val currentCueV2 = Regex(
    """现在|目前|搬家后|搬完家|一直住|常住|改为|改在|改到|改回|又改回|换成|最后定在|最终定在|最后还是|才是|现由|现在由|已搬到|还是在|还是定在|恢复为|实际是|其实是|刚才说反了|说反了"""
)
private val pureNegationV2 = Regex("""^(?:我(?:已经|现在|其实)?(?:不再|不|没)(?:喜欢|住|在|叫|会|有|负责|打算)|不能说我|这不是我的)|不是(?:我|你|他|她)?(?:有|患有|得了|确诊)|不是对.{1,8}过敏|并非对.{1,8}过敏|不过敏|没有.{0,4}过敏""")

private val kinshipWords = listOf(
    "表哥", "表姐", "表弟", "表妹", "堂哥", "堂姐", "堂弟", "堂妹",
    "哥哥", "姐姐", "弟弟", "妹妹", "大哥", "二哥", "大姐", "小妹",
    "爸爸", "妈妈", "父亲", "母亲", "爷爷", "奶奶", "外公", "外婆", "姥爷", "姥姥",
    "叔叔", "阿姨", "伯伯", "舅舅", "姑姑", "姑妈", "姨妈", "大姨", "小姨", "大伯", "二伯", "小叔", "大舅", "小舅", "姑父", "姨夫", "婶婶", "伯母", "舅妈",
    "老公", "老婆", "丈夫", "妻子", "爱人", "男友", "女友", "对象",
    "儿子", "女儿", "侄子", "侄女", "外甥", "外甥女", "姐夫", "妹夫", "嫂子", "弟妹", "表嫂", "表姐夫", "表妹夫", "堂嫂", "儿媳", "女婿", "公公", "婆婆", "岳父", "岳母",
)
private val socialTitleWords = listOf(
    "同事", "朋友", "好友", "旧友", "老友", "故友", "挚友", "密友", "同乡", "老乡", "前同事",
    "同学", "同桌", "同窗", "同门", "室友", "邻居", "师兄", "师姐", "师弟", "师妹", "学长", "学姐", "学弟", "学妹",
    "师傅", "主管", "总监", "经理", "组长", "队长", "搭档", "队友", "战友", "合伙人", "校友", "发小", "闺蜜", "死党", "领导",
)
internal val evidenceRoleWords = setOf(
    "医生", "大夫", "护士", "老师", "教授", "老板", "房东", "同事", "朋友", "同学",
    "室友", "邻居", "家人", "大家", "有人", "别人", "对方", "客户", "领导", "经理",
    "主管", "总监", "店员", "快递员", "客服",
)
private val nonPersonWords = evidenceRoleWords + kinshipWords + socialTitleWords + setOf(
    "用户", "自己", "本人", "现在", "目前", "现已", "目前已", "已经", "如今", "后来", "最后", "最终",
    "原来", "原本", "以前", "之前", "原先", "本来", "平时", "今天",
    "明天", "昨天", "后天", "明早", "明晚", "下周", "这周", "本周", "更正", "官网",
    "公告", "公示", "通知", "课本", "书上", "体检单", "申请", "材料", "颜色", "爱好",
    "老家", "家乡", "名字", "姓名", "职业", "血型", "月租", "房租", "租金", "办公室",
    "办公地点", "地点", "举办地", "负责人", "语言", "交流", "沟通", "周末原话", "原话",
    "昨晚", "今早", "今晚", "明晚", "前天", "大前天", "大后天", "早上", "早晨", "清晨", "清早", "早起", "一早",
    "上午", "中午", "下午", "傍晚", "晚上", "夜间", "深夜", "刚才", "前阵子", "前几天", "最近", "刚刚", "眼下", "近日",
    "上周", "去年", "前年", "明年", "今年", "本月", "上个月", "上月", "下个月", "下月", "月底", "年底", "昨天又",
    "两位", "两人", "二人", "俩人", "双方", "彼此", "顺便", "顺带", "顺口", "随口", "坦白", "老实", "另外", "窗口",
    "他", "她", "它", "他们", "她们", "那个", "那位", "这个", "这位", "这里", "那里", "具体", "时间", "日期",
    "临时", "原定", "暂住", "出差", "工作日", "平常", "节假日", "休息日", "假期", "白天", "夜晚", "早晚",
    "业余", "闲暇", "放假", "空闲", "课余", "下班", "正月里", "腊月里", "冬月里",
)
private val nonPersonOrgWords = setOf(
    "社区", "园区", "小区", "街道", "物业", "居委会", "业委会", "村委会", "街道办",
    "学校", "学院", "医院", "公司", "企业", "单位", "部门", "机构", "协会", "学会",
    "商会", "团队", "小组", "委员会", "志愿队", "服务队",
    "正月", "腊月", "冬月", "一月", "二月", "三月", "四月", "五月", "六月", "七月", "八月", "九月", "十月", "十一月", "十二月",
    "通知", "公告", "通告", "消息", "邮件", "名单", "排班表", "场务",
)
private val dismissiveAfterNegation = Regex(
    """^(?:换季|平时|日常|以后|今后|现在|目前|暂时|下周|明天|今天|之后|也就|其实)?(?:也|都|就|均)?(?:不用|不必|无需|不需要|没必要|不用再|不必再|不再需要|不打算|不用刻意|不用特意).{1,12}$"""
)
private val negFollowPositiveCue = Regex("""其实是|实际是|而是|才是|登记的是|写的是|[ABO]{1,2}型""")
private val temporalOrFillerNamePrefixV2 = Regex(
    """^(?:昨|今|明|前|后|大前|大后)(?:天|早|晚|日)|^(?:上午|中午|下午|傍晚|晚上|夜间|清早|清晨|早上|早晨|刚才|刚刚|最近|眼下|上周|下周|这周|本周|去年|今年|明年|前年|顺便|顺带)|^刚(?:调|搬|换|来|去|到|回|买|入|升|转|辞|退|结|离|毕|考|认|拿|签|订|定|送|寄|发|交|办|修|洗|学|上|下|出|进|过)"""
)
private val forbiddenNameChars = "我你他她它的了是在说才就都也还不没把给和与跟对从到住这那为有去来要得会能爱请叫改换".toSet()

private val kinshipPattern = (kinshipWords + socialTitleWords).distinct().sortedByDescending { it.length }.joinToString("|")
private val postQuoteTitleWords = listOf(
    "教练", "医生", "大夫", "老师", "教授", "导师", "老板", "房东", "院长", "校长", "主任", "部长", "律师", "警官", "护士", "顾问",
)
private val postQuoteTitlePattern = (kinshipWords + socialTitleWords + postQuoteTitleWords).distinct().sortedByDescending { it.length }.joinToString("|")
private val introPersonV3 = Regex(
    """(?:^|[,。;]|和|跟)(?:我(?:的)?)?(?:$kinshipPattern)叫?([\u4e00-\u9fff]{2,3}?)(?=[,。;!]|$|在|住|说|是|的|平时|以前|之前|原先|曾经|现在|目前|如今|刚搬|刚换|刚来|刚去|都|和|跟|与|及|告诉|聊|谈|见|吃|患|有|对|最|喜|爱|习|定|常|搬)|(?:和|跟)([\u4e00-\u9fff]{2,3}?)(?:聊|谈|见|吃)|(?:管[他她]叫|(?:喊|叫|称呼)[他她])([\u4e00-\u9fff]{2,3})(?:$|[。!])"""
)
private val secondIntro = Regex("""(?:和|跟|与|及)(?:我(?:的)?)?(?:$kinshipPattern)?叫?([\u4e00-\u9fff]{2,3})""")
private val unresolvedRelV3 = Regex(
    """(?:我(?:的)?)?(?:$kinshipPattern)的(?:$kinshipPattern|朋友|同事|同学|亲戚|熟人)(?!(?!平时|现在|目前|一直|常住|最近|昨天|今天|明天|刚才|去年|前年|以前|原来)[\u4e00-\u9fff]{2,3}(?:说|在|住|是))|(?:两|俩|几)(?:个|位)姓[\u4e00-\u9fff]的"""
)

private val selfNameIntro = Regex("""^(?:(?:先登记一下|登记一下|先记一下|记一下|先说一下|对了|顺便说一下|先做个自我介绍|自我介绍一下)?我(?:叫|是))([\u4e00-\u9fff]{2,3})$""")

private val todoDoneV2 = Regex(
    """^(?:我)?(?:把|将)[^未没不]{1,16}刚刚?(?:提交|上交|寄出)了$|^(?:我)?把[^未没不]{1,18}(?:挂二手(?:平台|网站|市场)?|寄出|发到.{2,8}|发给.{2,8}|转交给.{2,8}|归档)了$|^[\u4e00-\u9fff]{2,8}(?:大前天|前天|昨天|昨晚|今天|今早|一早)(?:就|已经|刚|已)?(?:交|寄|送|提交|递交|发|还|办|退)(?:上去|出去|完了|好)?了$|(?:已经|已)(?:完成|交了|寄了|还了|买了|办完|提交|寄出|寄回|取回|退回|发回|交回|还回|送回|退换|还清|回复了|确认了|核清(?!单)|续费了|缴清|缴完|归档|办好|办妥|洗完|修完|买好|更换了?|维修了?|修理了?|清洗了?|预约了?|缴费了?|报销了?|核对了?|核验了?|办理了?|申请了?|安装了?|签收了?|补办了?|退掉了?|签了|领了|上传了?|发送了?|收尾了?|盖章|签字|验收|调试|结案|封箱|清零|销户|归零|清退|生效|关掉|关闭|完毕)|(?:大前天|前天|昨天|昨晚|今天|今早|一早|刚刚|刚才)(?:我)?(?:就|已经)[\u4e00-\u9fff]{1,18}(?:了|完)|(?:大前天|前天|昨天|昨晚|今天|今早|一早)(?:我)?(?:就|刚|已经|已)?(?:交了|寄了|还了|买了|退了|退掉了)|(?:大前天|前天|昨天|昨晚|今天|今早|一早|刚刚|刚才)(?:早上|清晨|清早|一大早|上午|中午|下午|午后|傍晚|晚上|临下班|下班前|下班后|午休前|午休后)?(?:那会儿)?我?(?:就|刚|已经|刚刚|已)?把[^未没不]{1,22}(?:寄出|发出|发到|发给|交到|交给|送到|送给|寄到|寄给|递交给|转交给|转交|交|还|办|送|归档|处理|提交|缴|洗|修|换|更换|退|退掉|退换|上传|领|签|核对|确认|刷漆|收尾|归还|盖章|签字|验收|调试|结案|封箱|清零|销户|归零|清退|生效|关掉|关闭|完毕|挂二手).{0,10}(?:了|完|完毕)|(?:大前天|前天|昨天|昨晚|今天|今早|一早)(?:早上|清晨|清早|一大早|上午|中午|下午|午后|傍晚|晚上|临下班|下班前|下班后)?(?:那会儿)?我?(?:就|刚|刚刚|已经|已)?(?:帮[\u4e00-\u9fff]{2,3})?(?:给|向|替)[\u4e00-\u9fff]{2,3}[\u4e00-\u9fff]{1,4}了[^,。;!?]{1,12}$|(?:大前天|前天|昨天|昨晚|今天|今早|一早|刚刚|刚才)我?(?:就|已(?:经)?)把[^没未不]{1,22}(?:填完|收尾|结案|封存|封箱|清零|销户|归零|清退|生效|验收完?|完毕|关掉|关闭)了?$|办完了|(?:前天|昨天)就(?:交了|寄了|还了|买了|办完|退了|退掉了)"""
)
private val todoWaitingV2 = Regex("""我(?:现在|目前|眼下)?(?:还)?(?:在等|正等|等待)[^,。;!?]{1,12}(?:回电话|回电|结果|反馈)$|^(?:我)?(?:现在|目前|眼下)?(?:正等|在等|等待).{1,10}(?:批复|回函|答复|回复|反馈|确认|通知|消息)$|正在等|还在等|等待.{1,10}(?:回复|反馈|确认|结果|通知|消息)|等.{1,8}(?:回复|反馈|确认|通知|消息)""")
private val laterAction = Regex("""(?:晚点|稍后|过会儿|之后|随后|接着)再把.{1,18}[\u4e00-\u9fff]{2,}$""")
private val todoOpenV2 = Regex(
    """提醒我|记得.{0,6}(?:带|交|买|还|寄|取|领|签|做|去|发|写|看|退|办|整理|提交|打印|参加|参观|修|洗|换|更换|换领|维修|清洗|清理|预约|续费|缴费|报销|复查|复诊|核对|办理|申请|签收|补办)|(?:找时间|抽空|找个空|回头|有空(?:的话)?)(?:去|要|得)?(?:把[^,。;!?]{1,16}(?:寄|交|还|送|缴|洗|冲洗|清洗|修|紧固|擦拭|换|更换|换掉|拆掉|办|退|发|传|整理|清理|提交|处理|打包|归档)|带|交|买|还|寄|取|领|签|做|去|发|写|看|退|办|整理|提交|打印|归还|寄送|购买|参加|参观|修|洗|换|更换|换领|维修|修理|清洗|清理|打扫|预约|续费|缴费|报销|复查|复诊|抽血|化验|拍片|核对|核查|对账|联系|确认|回复|寄出|领取|取回|办理|申请|更新|升级|备份|安装|调试|检查|排查|测试|修改|修订|审校|校对|打包|退换|退货|签收|签署|补办|挂号|买票|订票|上传)|我(?:(?:[上下本这](?:个)?)?(?:周|星期|礼拜)[一二三四五六日天]?|下个月|下月|月底|最近|回头|有空|找个空|找时间|抽空|下次|改天|改期){0,2}(?:需要|得|要|计划|准备|打算)|要干的事是|帮我记(?:下|一下|着|好)|(?:明天|明早|明晚|后天|大后天|今天|今晚|(?:[上下本这](?:个)?)?(?:周|星期|礼拜)[一二三四五六日天]|\d{4}(?:-\d{1,2}-\d{1,2}|年\d{1,2}月\d{1,2}[日号]))(?:上午|中午|下午|傍晚|晚上|夜间|早上|早晨|清晨|全天)?[, ]*(?:我)?(?:还|先|再|也|又|顺便|顺手|抽空|专程)?(?:帮[\u4e00-\u9fff]{2,3}给[\u4e00-\u9fff]{2,3}转交|要|得|需要|打算|准备|计划|去|做|带|交|还|寄|买|取|领|签|看|写|退|办|整理|提交|打印|参加|参观|修|洗|换|更换|换领|维修|清洗|清理|预约|续费|缴费|报销|复查|复诊|抽血|化验|核对|办理|申请|签收|补办|上传|把[\u4e00-\u9fff]{1,12}(?:寄|交|还|送|缴|洗|冲洗|清洗|修|紧固|擦拭|换|换掉|拆掉|办|退|发|传))|(?:上午|中午|下午|傍晚|晚上|早上)(?:还|先|再|也|又)?(?:要|得|需要)(?:先|再|去|抽空)?[\u4e00-\u9fff]{2,}"""
)
private val todoCancelV3 = Regex("""取消了|不去了|不做了|放弃了|算了不|作废了|(?:已经|已)取消(?=$|[，,。!！])|不用(?:去|做|交|寄|买|还|洗|修|换|更换|办|整理|提交|核对|预约|办理)(?:[^,。;!?但却]{1,16})?了(?=$|[。!！])""")

private fun resolveDayV2(token: String, today: LocalDate): LocalDate? = when (token) {
    "大前天" -> today.minusDays(3)
    "前天" -> today.minusDays(2)
    "昨天", "昨晚" -> today.minusDays(1)
    "今天", "今早", "今晚", "一早" -> today
    "明天", "明早", "明晚" -> today.plusDays(1)
    "后天" -> today.plusDays(2)
    "大后天" -> today.plusDays(3)
    else -> if (token.first().isDigit()) {
        val parts = token.trimEnd('日', '号').split('-', '年', '月')
        if (parts.size != 3) null else runCatching {
            val (y, m, d) = parts.map(String::toInt)
            LocalDate.of(y, m, d).takeIf { y > 0 }
        }.getOrNull()
    } else {
        val shift = when (token.first()) { '上' -> -7; '下' -> 7; else -> 0 }
        val weekday = "一二三四五六日".indexOf(token.last()).let { if (it < 0) 6 else it }
        today.plusDays((shift + weekday + 1 - today.dayOfWeek.value).toLong())
    }
}

internal fun isUnresolvedPerson(value: String): Boolean = unresolvedPerson.matches(value)

private val unresolvedPerson = Regex("""(?:[0-9零一二两三四五六七八九十几数多百余]+(?:个)?(?:人|位|名)|待定|未定|暂无|空缺|未确定|不确定|没定|没定好|未知|不明|不清楚|另有人|没定下|不详|多人|其他人|同一人|另一个人)""")
private val ownerStatement = Regex("""(?:新|现任)?负责人(?:还是|仍是|是|为|换成)(?!待定|未定|不明|谁|哪位|他|她|我|你)([\u4e00-\u9fff]{2,3})""")

internal fun namedOwner(text: String): String? =
    ownerStatement.matchEntire(text)?.groupValues?.get(1)?.takeIf { isValidPersonName(it) && !isUnresolvedPerson(it) }

private fun isValidPersonName(name: String, allowRole: Boolean = false): Boolean {
    if (name.length !in 2..4) return false
    if (!Regex("""[\u4e00-\u9fff]{2,4}""").matches(name)) return false
    if (name in evidenceRoleWords) return allowRole
    if (name in nonPersonWords) return false
    if (name in nonPersonOrgWords) return false
    if (temporalOrFillerNamePrefixV2.containsMatchIn(name)) return false
    if (name.any { it in forbiddenNameChars }) return false
    return true
}

private data class RawClauseSpan(val start: Int, val end: Int, val quoted: Boolean)


// Match two independent residence assertions, preserving offsets into the normalized source.
private val residencePairs = listOf(
    Regex("""(?:(?:眼下|目前|现在|如今|平时)|(?:说起|聊到|谈到)[\u4e00-\u9fff]{1,5}?|[\u4e00-\u9fff]{1,6}?(?:分开住|两地跑))?(?:同事|朋友|同学|室友|姐姐|妹妹|哥哥|弟弟|邻居|同伴)?(我|[小老阿][\u4e00-\u9fff])(?:他|她)?(?:现在|目前|一直|平时|则|如今)?(?:定居|常住|居住|住)在?([\u4e00-\u9fff]{2,6}?)((?:至于|平时|而|但|不过|另外)?(?:同事|朋友|同学|室友|姐姐|妹妹|哥哥|弟弟|邻居|同伴)?(我|[小老阿][\u4e00-\u9fff])(?:他|她)?(?:现在|目前|一直|平时|则|如今)?(?:定居|常住|居住|住)在?([\u4e00-\u9fff]{2,6}?))"""),
    Regex("""(?:(?:眼下|目前|现在|如今|平时)|(?:说起|聊到|谈到)[\u4e00-\u9fff]{1,5}?|[\u4e00-\u9fff]{1,6}?(?:分开住|两地跑))?(?:同事|朋友|同学|室友|姐姐|妹妹|哥哥|弟弟|邻居|同伴)?(我|[小老阿][\u4e00-\u9fff])(?:他|她)?(?:现在|目前|一直|平时|则|如今)?在([\u4e00-\u9fff]{2,6}?)居住((?:至于|平时|而|但|不过|另外)?(?:同事|朋友|同学|室友|姐姐|妹妹|哥哥|弟弟|邻居|同伴)?(我|[小老阿][\u4e00-\u9fff])(?:他|她)?(?:现在|目前|一直|平时|则|如今)?(?:定居|常住|居住|住)在?([\u4e00-\u9fff]{2,6}?))"""),
)
private val residenceUncertain = Regex("""暂住|临时|出差|旅游|短租|原来|曾经|以前|更正|改成|其实|目前还没|说错|不是|不|没|未|可能|假如|如果|听说|打算|想住|准备|搬|或者|还是|据说|据称|应该|暂时|猜|上周|去年|之前|过去|未来|计划|后来|原先|本来|据传|同名""")
private val nonAddress = Regex("""我|住|定居|旁边|附近|平时|同事|朋友|室友|小区|附近|家里|学校|楼下|饭店|公寓|旅馆|酒店|民宿|出差|天$|个月$|一阵|一晚|那里|这里|哪里|[他她]家|这边|那边|^在|^着|^的|[了呢吗]$""")
private val ambiguousResidents = setOf("小区","小镇","小村","老家","老街","老城","小城","小路","小巷","老人","小孩","老师","老板","老婆","老公","小妹","小哥")

internal fun residencePair(text: String): MatchResult? {
    if (text.length > 64 || residenceUncertain.containsMatchIn(text)) return null
    for (pattern in residencePairs) {
        val m = pattern.matchEntire(text) ?: continue
        val g = m.groupValues
        if (g[1] == g[4] || g[1] in ambiguousResidents || g[4] in ambiguousResidents) continue
        if (listOf(g[2], g[5]).any { nonAddress.containsMatchIn(it) || it == g[1] || it == g[4] }) continue
        return m
    }
    return null
}

private fun splitClausesNorm(text: String): List<RawClauseSpan> {
    val spans = mutableListOf<RawClauseSpan>()
    val n = text.length
    var i = 0
    var bufStart = -1
    var quoteClose: Char? = null
    var hasQuote = false
    val openToClose = mapOf('“' to '”', '「' to '」', '"' to '"')
    val delimiters = setOf(',', '。', ';', '!', '\n')

    fun flush(endIdx: Int, quotedFlag: Boolean) {
        if (bufStart < 0) return
        var s = bufStart
        var e = endIdx
        while (s < e && text[s].isWhitespace()) s++
        while (e > s && text[e - 1].isWhitespace()) e--
        if (s < e) spans.add(RawClauseSpan(s, e, quotedFlag))
        bufStart = -1
        hasQuote = false
    }

    while (i < n) {
        val ch = text[i]
        if (quoteClose != null) {
            if (ch == quoteClose) {
                quoteClose = null
                if (bufStart >= 0 && text[bufStart] in openToClose && i + 1 < n && text[i + 1] !in delimiters) {
                    flush(i + 1, true)
                }
            }
            i++
            continue
        }
        if (ch in openToClose) {
            if (bufStart < 0) bufStart = i
            hasQuote = true
            quoteClose = openToClose[ch]
            i++
            continue
        }
        if (ch in delimiters) {
            flush(i, hasQuote)
            i++
            continue
        }
        if (bufStart < 0 && !ch.isWhitespace()) bufStart = i
        i++
    }
    flush(n, hasQuote)

    val finalSpans = mutableListOf<RawClauseSpan>()
    for ((s, e, q) in spans) {
        val seg = text.substring(s, e)
        val matches = dateTokenV2.findAll(seg).toList()
        if (matches.size >= 2) {
            val secondStart = matches[1].range.first
            val prefix = seg.substring((secondStart - 3).coerceAtLeast(0), secondStart)
            if (!clarifyDateV2.containsMatchIn(prefix)) {
                val splitStarts = mutableListOf<Int>()
                var prevEnd = matches[0].range.last + 1
                for (m in matches.drop(1)) {
                    val between = seg.substring(prevEnd, m.range.first).trim()
                    if (!Regex("""(?:到|至|~|-|—|–)""").matches(between)) {
                        splitStarts.add(m.range.first)
                    }
                    prevEnd = m.range.last + 1
                }
                if (splitStarts.isNotEmpty()) {
                    var prev = 0
                    for (pos in splitStarts) {
                        if (pos > prev + 2) {
                            finalSpans.add(RawClauseSpan(s + prev, s + pos, q))
                            prev = pos
                        }
                    }
                    if (prev < seg.length) finalSpans.add(RawClauseSpan(s + prev, e, q))
                    continue
                }
            }
        }
        val moveSplit = Regex("""(?<=住)(?=搬完家|搬家后|现在住|后来搬)""").find(seg)
        if (moveSplit != null && moveSplit.range.first > 2) {
            finalSpans.add(RawClauseSpan(s, s + moveSplit.range.first, q))
            finalSpans.add(RawClauseSpan(s + moveSplit.range.first, e, q))
            continue
        }
        if (!q) {
            val negFix = Regex("""不是(?:(?i:(?:AB|A|B|O)型)|[\u4e00-\u9fff]{2,6})(?=(?:而)?是(?:(?i:(?:AB|A|B|O)型)|[\u4e00-\u9fff]{2,6})$)""").find(seg)
            if (negFix != null && negFix.range.last + 1 > 2) {
                val cut = negFix.range.last + 1
                finalSpans.add(RawClauseSpan(s, s + cut, q))
                finalSpans.add(RawClauseSpan(s + cut, e, q))
                continue
            }
        }
        if (!q && seg.length >= 12) {
            val rentSplit = Regex("""(?<=[零一二两三四五六七八九十百千万\d][元块])(?=(?:房东|老板|老师|医生|同事|物业|主管|经理|公司|那边)(?:说|通知|提醒|要求|来|要|发|让|问|催))""").find(seg)
            if (rentSplit != null && rentSplit.range.first >= 4) {
                finalSpans.add(RawClauseSpan(s, s + rentSplit.range.first, q))
                finalSpans.add(RawClauseSpan(s + rentSplit.range.first, e, q))
                continue
            }
        }
        if (!q && seg.length >= 10 && !Regex("""(?:说|表示|提到|告诉我|写道|写着)""").containsMatchIn(seg)) {
            val hasMultiHead = Regex("""^(?:(?:先帮我建个档|先登记一下|登记一下|先记一下|记一下|先说一下|备个案|对了|顺便说一下)?我(?:叫|是)[\u4e00-\u9fff]{2,3}|我(?:的)?(?:目前|现在|如今)?(?:本职|本行|主业|职业|工作)?是[\u4e00-\u9fff]{1,6}(?:医生|医师|大夫|护士|老师|律师|工程师|设计师|师|员)|我(?:的)?(?:$kinshipPattern)(?!的|平时|目前|现在|常住|住在|居住|定居)[\u4e00-\u9fff]{2,3})""").containsMatchIn(seg) ||
                Regex("""(?:住在|居住在|现住|常住在|定居在|长居在?)[\u4e00-\u9fff]{2,6}(?:老家|家乡|故乡|籍贯)""").containsMatchIn(seg)
            if (hasMultiHead) {
                val cutPoints = Regex(
                    """(?<=[\u4e00-\u9fff]{2})(?=(?:目前|现在|如今|眼下)?(?:住在|居住在|定居在?|常住在|现住|长居在?)|老家[在是]|家乡[在是]|故乡[在是]|籍贯[在是]|[他她]在[\u4e00-\u9fff]{2,8}(?:办公|上班|住)|(?:工作日(?:和周末)?(?:都是)?|(?:平时|平常)(?:不管[\u4e00-\u9fff]{2,6})?(?:都是)?|(?:平时|平常)?(?:我)?每天)(?:早上|上午|清晨|晚上|傍晚)?[零一二三四五六七八九十\d]{1,2}点|(?:平时|平常|日常|闲着|衣柜里)?(?:最喜欢|最偏爱|最爱|偏爱)|(?:而且|另外|还有)?我(?:对[\u4e00-\u9fff]{1,6}过敏|患有|有哮喘|有糖尿病|有高血压))"""
                ).findAll(seg).map { it.range.first }.filter { pos ->
                    val tail = seg.substring(pos)
                    val prev2 = seg.substring((pos - 2).coerceAtLeast(0), pos)
                    val prev3 = seg.substring((pos - 3).coerceAtLeast(0), pos)
                    pos >= 3 && seg.length - pos >= 3 &&
                        !(tail.startsWith("每天") && seg[pos - 1] in setOf('我', '他', '她')) &&
                        !((tail.startsWith("每天") || tail.startsWith("我每天") || tail.startsWith("最喜欢") || tail.startsWith("最偏爱") || tail.startsWith("最爱") || tail.startsWith("偏爱")) &&
                            (prev2.endsWith("平时") || prev2.endsWith("平常") || prev2.endsWith("日常") || prev2.endsWith("闲着") || prev3.endsWith("衣柜里"))) &&
                        !(tail.startsWith("偏爱") && seg[pos - 1] == '最') &&
                        !(tail.startsWith("我") && (prev2.endsWith("而且") || prev2.endsWith("另外") || prev2.endsWith("还有"))) &&
                        !prev2.let { it.endsWith("自己") || it.endsWith("不再") || it.endsWith("不是") || it.endsWith("并非") || it.endsWith("没有") } &&
                        !seg.substring((pos - 1).coerceAtLeast(0), pos).let { it.endsWith("不") || it.endsWith("没") }
                }.toList()
                if (cutPoints.isNotEmpty()) {
                    var prev = 0
                    for (cp in cutPoints) {
                        if (cp - prev >= 3) {
                            finalSpans.add(RawClauseSpan(s + prev, s + cp, q))
                            prev = cp
                        }
                    }
                    if (prev < seg.length) finalSpans.add(RawClauseSpan(s + prev, e, q))
                    continue
                }
            }
        }
        finalSpans.add(RawClauseSpan(s, e, q))
    }
    return finalSpans
}

private val employmentSite = Regex("""在([\u4e00-\u9fff]{2,16}(?:学校|中学|高中|初中|小学|医院|保健院|卫生院|医疗中心|医学中心|门诊部|大学|学院|研究院|研究所|诊所))(?:当|担任|做(?=[\u4e00-\u9fff]{0,4}(?:医生|医师|大夫|护士|护师|药师|药剂师|检验师|影像师|康复师|技师|营养师|助产士|验光师|麻醉师|老师|教师|讲师|教授|研究员)$))([\u4e00-\u9fff]{2,8})$""")
private val namedEmployer = Regex("""在([\u4e00-\u9fff]{2,16}(?:[一二三四五六七八九十]中|公司|设计院|测绘院|规划院|勘察院|出版社|银行|证券|基金|保险|律所|集团|报社|事务所|实验室|工厂))(?:当|担任|做)([\u4e00-\u9fff]{0,5}(?:老师|教师|工程师|建筑师|编辑|会计|出纳|审计师|分析师|顾问|精算师|规划师|架构师|柜员|记者|律师|设计师|技师|经理|程序员|调度员|实验员|研究员|巡检员|验光师|营养师|助产士|专员|主管|翻译))$""")
internal val genericEmployer = Regex("""^(?:一家|一所|一间|某|这家|那家|当地|附近|我们|他们|自己|民营|私立|公立|大型|小型)|的(?:公司|企业|学校|医院|银行|工厂)$""")
internal val avoidanceAdvice = Regex("""(?:避开|避免接触|远离|不能碰|忌口|少喝|少吃)[\u4e00-\u9fff]{1,10}""")
private val uncertainEmployment = Regex("""想在|虚构|剧本|听说|假设|原来|将会|考虑在|如果|假如|要是|以前|曾经|打算|准备|想要|不再|并非|不是|可能|希望|计划|过去|将来|曾在|没在|不在""")

internal fun explicitEmployment(text: String): MatchResult? {
    if (uncertainEmployment.containsMatchIn(text)) return null
    val site = employmentSite.find(text) ?: namedEmployer.find(text) ?: return null
    return site.takeUnless { genericEmployer.containsMatchIn(it.groupValues[1]) }
}

private fun detectPredicatesV2(seg: String, isTodo: Boolean): MutableList<String> {
    val preds = LinkedHashSet<String>()
    if (isTodo) preds.add("待办")
    val isColorPref = Regex("""颜色|色系|色调|(?:最喜欢|最爱|偏爱)(?:(?!景色|特色|角色|本色|音色|夜色|春色|风色)[\u4e00-\u9fff]{1,3}色(?=$|[，,。!！;；、]|我|他|她)|(?:深|浅|淡|亮|暗|粉|草|天|海|湖|松石|雾霾|藏|墨|酒|枣|橘|米|杏|卡其|柠檬|橄榄|孔雀|青|翠|碧|绛|绯|黛|靛|玄|素|银|金|灰|白|黑|红|橙|黄|绿|蓝|紫|棕|褐){0,3}(?:红|橙|黄|绿|青|蓝|紫|白|黑|灰|粉|棕|褐)(?=$|[，,。!！;；、]|我|他|她))""").containsMatchIn(seg)
    if (isColorPref) preds.add("最喜欢的颜色")
    if (Regex("""住在|居住|定居|现住|常住|长居|安家在|迁居到了?|住址|搬到.{1,6}住|一直住|搬完家.{0,4}住|搬家后.{0,4}住|我住[\u4e00-\u9fff]{2,4}|[\u4e00-\u9fff]{2,3}住[\u4e00-\u9fff]{2,4}""").containsMatchIn(seg)) {
        preds.add("居住地")
    }
    if (Regex("""家乡|老家|故乡|祖籍|籍贯|从[\u4e00-\u9fff]{2,4}来的""").containsMatchIn(seg)) preds.add("家乡")
    if (Regex("""我叫|叫我(?!$|[。!！,，])|喊我|称呼我|名字|姓名|(?:本名|真名|大名|全名)叫|管[他她]叫|(?:喊|叫|称呼)[他她][\u4e00-\u9fff]{2,3}(?:$|[。!])""").containsMatchIn(seg) ||
        (Regex("""我是[\u4e00-\u9fff]{2,3}(?=$|[。!]|住|目前|现住|常住|长居|老家|家乡|籍贯|平时|现在|如今|眼下)""").containsMatchIn(seg) &&
            !Regex("""我是(?:做|从|一?[位名个]|不是)|我是[\u4e00-\u9fff]{0,4}(?:师|员|生|工|医|护|长|官|家|厨|匠|警|律师|护士|医生|老师|教授|经理|主管|总监|会计|出纳|编辑|记者|演员|歌手|作家|画家|导游|翻译|客服|保安|司机)(?=$|[。!,，;])""").containsMatchIn(seg))) {
        preds.add("姓名")
    }
    val doingJob = explicitEmployment(seg) != null
    if (doingJob || Regex("""办公地点|办公楼|办公了|办公的地方|工位换了|在.{1,10}(?:办公(?!益|画展|活动|市集|展览|沙龙|讲座|论坛|会议|义卖|演出|发布会|音乐会|读书会)|上班)|办公室.{0,4}在|在[\u4e00-\u9fff]{2,16}(?:学校|中学|高中|初中|小学|医院|保健院|卫生院|医疗中心|医学中心|门诊部|大学|学院|研究院|研究所|诊所)(?:当|担任)""").containsMatchIn(seg)) preds.add("办公地点")
    if (doingJob || Regex("""职业|本职|本行|主业|从事|(?:当|担任)(?!.*(?:负责|接任|接手))[\u4e00-\u9fff]{1,10}$|是[\u4e00-\u9fff]{0,5}(?:医生|医师|大夫|老师|护士|护师|药师|律师|会计|编辑|记者|演员|歌手|作家|画家|导游|翻译|客服|保安|司机|师|员|工程师|经理|主管|总监)$|是(?:一?位|一?名|个)[\u4e00-\u9fff]{2,6}(?:师|生|员|家|工|计|律|医|厨)|做.{1,6}设计的""").containsMatchIn(seg)) {
        preds.add("职业")
    }
    val hasMasterLang = Regex("""(?<!开|晚|例|聚|展|峰|年|周|晨|月|商|协|社|机|约)会(?!议|场|所|上|里|中|后|前).{1,8}语|(?:熟练|精通|擅长)?掌握.{0,4}语|这两门.{0,4}都会|能用.{1,10}语""").containsMatchIn(seg)
    val hasCommLang = Regex("""聊天.{0,6}用|用.{1,6}聊天|(?:习惯|平常|平时|日常|经常|一般|主要|都|开会都?)用.{1,6}(?:交流|沟通)|沟通.{0,4}用""").containsMatchIn(seg)
    if (hasMasterLang) preds.add("掌握语言")
    if (hasCommLang && !(hasMasterLang && Regex("""和|两门|都会""").containsMatchIn(seg))) preds.add("交流语言")
    if (Regex("""起床|闹钟.{0,12}起""").containsMatchIn(seg)) preds.add("起床时间")
    if (Regex("""过敏(?!性(?:鼻炎|皮炎|结膜炎|哮喘))""").containsMatchIn(seg)) preds.add("过敏原")
    if ("血型" in seg || (bloodStatement.containsMatchIn(seg) && !bloodUncertain.containsMatchIn(seg))) preds.add("血型")
    if (Regex("""患有|哮喘|糖尿病|高血压|确诊|偏头痛|鼻炎|胃炎|散光|贫血|结膜炎|牙周炎|中耳炎|颈椎病|胆结石|心律不齐|心律失常|痛风|脂肪肝|湿疹|荨麻疹|甲状腺|得的是|过敏性(?:鼻炎|皮炎|结膜炎|哮喘)""").containsMatchIn(seg) &&
        !(isTodo && Regex("""(?:去|预约).{0,6}(?:医院|诊所|门诊|卫生院|科室).{0,4}(?:复诊|复查)""").containsMatchIn(seg) &&
            !Regex("""确诊|患有|得了|得的是|查出""").containsMatchIn(seg))) preds.add("疾病")
    if (Regex("""房租|月租|租金""").containsMatchIn(seg)) preds.add("月租")
    if (Regex("""负责|接手""").containsMatchIn(seg)) preds.add("负责人")
    if (!isColorPref && Regex("""爱好|喜欢|偏爱|最爱|爱(?:玩|听|做|练|拍|逛|养|种|喝|吃(?!醋|亏|苦)|收集|收藏|骑车|游泳|跑步|画画|下棋|散步|摄影|打|看书|阅读|登山|爬山|跳舞|攀岩|旅游|听歌|弹琴|烘焙|钓鱼|瑜伽|滑雪|露营|徒步|骑行|皮划艇|木工|滑板|围棋|帆船|拼(?!命)|剪纸|折纸|刺绣|编织|写生|书法)""").containsMatchIn(seg)) {
        preds.add("爱好")
    }
    if (Regex("""(?<!办公)地点|举办地|起点|终点|(?:改在|改到|改回|挪到了?|迁到了?|移到了?|设在|定在|在)[^\s,。]{1,10}(?:举行|举办|召开|展出|展演|办[\u4e00-\u9fff]{2,4})|(?:改在|改到|改回|挪到了?|移到了?|设在|定在)[\u4e00-\u9fff]{1,8}(?:中心|馆|楼|厅|院|园|阁|场|厦|室|广场|礼堂|剧场|展厅|酒店|会堂|大楼)(?=$|[,。;])""").containsMatchIn(seg)) preds.add("地点")
    return preds.toMutableList()
}

private fun stripEventDeterminerPrefix(cand: String): Pair<String, Int> {
    val detM = Regex("""^(本次|这次|这场|本届|此次|本年度|正月里的|腊月的|冬月的|下个月的|本月的|今年(?:的)?|明年(?:的)?|去年(?:的)?|[一二三四五六七八九十]{1,2}月的)(.{2,}(?:展|会|赛|节|营|周|月|季|日|夜|论坛|峰会|市集|活动|庆典|嘉年华|专场|沙龙|讲堂|巡演|大赛|博览会|马拉松))$""").matchEntire(cand) ?: return cand to 0
    if (detM.groupValues[2] == "活动") return cand to 0
    return detM.groupValues[2] to detM.groupValues[1].length
}

private fun extractBusinessSubject(seg: String, predicates: List<String>): Pair<String, IntRange>? {
    val transfer = ownerChange.matchEntire(seg)
    if (transfer != null && "负责人" in predicates && isValidPersonName(transfer.groupValues[2], allowRole = false)) {
        return transfer.groupValues[1] to transfer.groups[1]!!.range
    }
    if ("地点" in predicates) {
        val prefixRe = Regex("""^(?:(?:公开|官方|官网(?:已)?)(?:资料|信息|发布|公告|公示|通知)?|内部(?:群聊|群里|工作群)?通知|群聊通知|群里通知|工作群通知|公告|公示|通知)+(?:中|里|上)?(?:公布了?|发布了?|写明|写着|载明|称|显示|宣布|指出|说明|说)?""")
        val prefixLen = prefixRe.find(seg)?.range?.last?.plus(1) ?: 0
        val cleaned = seg.substring(prefixLen)
        val locIdx = Regex("""(?:举办地|地点|起点|终点)""").find(cleaned)?.range?.first
        val shiIdx = if (locIdx != null) cleaned.substring(0, locIdx).lastIndexOf('是') else -1
        val subOffset = if (shiIdx >= 0) shiIdx + 1 else 0
        val locSlice = cleaned.substring(subOffset)
        val m = Regex("""([\u4e00-\u9fff]{2,12}?)(?:的)?(?:举办地|地点|起点|终点)""").find(locSlice)
        if (m != null) {
            val g = m.groups[1]!!
            var cand = g.value
            var shift = 0
            for (prefix in listOf("最后定在", "最终定在", "改在", "定在", "的")) {
                if (cand.startsWith(prefix)) {
                    cand = cand.removePrefix(prefix)
                    shift += prefix.length
                }
            }
            val (strippedCand, detShift) = stripEventDeterminerPrefix(cand)
            cand = strippedCand
            shift += detShift
            if (cand.isNotEmpty() && cand !in nonPersonWords) {
                return cand to ((prefixLen + subOffset + g.range.first + shift)..(prefixLen + subOffset + g.range.first + shift + cand.length - 1))
            }
        }
        val advRe = Regex("""^(?:现已|目前已|如今已?|现在已?|目前|后来|最后|最终|刚刚又?|刚又?|又|已|已经|重新|仍|还是|原本|本来|原来|原先)""")
        val advLen = advRe.find(cleaned)?.range?.last?.plus(1) ?: 0
        val cleanedBody = cleaned.substring(advLen)
        val m2 = Regex("""^([\u4e00-\u9fff]{2,12}?)(?:本来|原来|原本|原先|原)?(?:要)?(?:(?:从|由)[^\s,。]{1,10})?(?:改在|改到|改回|挪到了?|迁到了?|移到了?|设在|定在|在).{1,10}(?:举行|举办|召开|展出|展演)""").find(cleanedBody)
        if (m2 != null && m2.groupValues[1] !in nonPersonWords && m2.groupValues[1] !in nonPersonOrgWords &&
            !Regex("""^[它这那他她]""").containsMatchIn(m2.groupValues[1])) {
            val g = m2.groups[1]!!
            val (c2, s2) = stripEventDeterminerPrefix(g.value)
            if (c2 !in nonPersonWords && c2 !in nonPersonOrgWords && !Regex("""^[它这那他她]""").containsMatchIn(c2)) {
                return c2 to ((prefixLen + advLen + g.range.first + s2)..(prefixLen + advLen + g.range.first + s2 + c2.length - 1))
            }
        }
        val m2b = Regex("""^([\u4e00-\u9fff]{2,12}?)(?:本来|原来|原本|原先)?(?:改在|改到|改回|挪到了?|移到了?|定在)[\u4e00-\u9fff]{1,8}(?:中心|馆|楼|厅|院|园|阁|场|厦|室|广场|礼堂|剧场|展厅|酒店|会堂|大楼)(?=$|[,。;])""").find(cleanedBody)
        if (m2b != null && m2b.groupValues[1] !in nonPersonWords && m2b.groupValues[1] !in nonPersonOrgWords &&
            !Regex("""^[它这那他她]""").containsMatchIn(m2b.groupValues[1])) {
            val g = m2b.groups[1]!!
            val (c2b, s2b) = stripEventDeterminerPrefix(g.value)
            if (c2b !in nonPersonWords && c2b !in nonPersonOrgWords && !Regex("""^[它这那他她]""").containsMatchIn(c2b)) {
                return c2b to ((prefixLen + advLen + g.range.first + s2b)..(prefixLen + advLen + g.range.first + s2b + c2b.length - 1))
            }
        }
        val m3 = Regex("""(?:举行|举办|召开|办)的?([\u4e00-\u9fff]{2,8}?)(?=$|[,。;，])""").find(cleaned)
        if (m3 != null && m3.groupValues[1] !in nonPersonWords) {
            val g = m3.groups[1]!!
            val (c3, s3) = stripEventDeterminerPrefix(g.value)
            if (c3 !in nonPersonWords) {
                return c3 to ((prefixLen + g.range.first + s3)..(prefixLen + g.range.first + s3 + c3.length - 1))
            }
        }
    }
    if ("负责人" in predicates) {
        val candidates = mutableListOf<Pair<String, IntRange>>()
        val handover = Regex("""(?:由)?([\u4e00-\u9fff]{2,4}?)(?:接手|接任)([\u4e00-\u9fff]{1,8}?)负责人的工作""").find(seg)
        if (handover != null) candidates.add(handover.groupValues[2] to handover.groups[2]!!.range)
        val reassigned = Regex("""^(?:原来|原本|以前|之前|从前|过去|原先|如今|现在|目前)?(?:(?:这个|这次|此次|本次|这场|本届)[\u4e00-\u9fff]{2,8}?的)?([\u4e00-\u9fff]{2,10}?)(?:一直|之前|以前|从前|过去|原来|原本|目前|现在|现已|如今|则|也|又){0,2}(?:都)?(?:(?:现|改|交)?由|(?:安排|交|分派|指派|委派)给)[\u4e00-\u9fff]{2,4}(?:负责|主管|分管|牵头|接手|接任)""").find(seg)
        if (reassigned != null) candidates.add(reassigned.groupValues[1] to reassigned.groups[1]!!.range)
        val formerBy = Regex("""(?:原来|原本|以前|之前|原先|目前|现在)由[\u4e00-\u9fff]{2,3}(?:负责|主管|分管|牵头)的([\u4e00-\u9fff]{2,10}?)(?=$|[,。;，])""").find(seg)
        if (formerBy != null) candidates.add(formerBy.groupValues[1] to formerBy.groups[1]!!.range)
        val direct = Regex("""负责([\u4e00-\u9fff]{2,6}?)的是""").find(seg)
        if (direct != null) candidates.add(direct.groupValues[1] to direct.groups[1]!!.range)
        val duty = Regex("""(?:接手|担任|负责)([\u4e00-\u9fff]{2,6}?)(?:负责人|主管|经理|组长|的工作|的(?:相关)?事务)""").find(seg)
        if (duty != null) candidates.add(duty.groupValues[1] to duty.groups[1]!!.range)
        val former = Regex("""(?:原来|以前|不再|原先)负责([\u4e00-\u9fff]{2,6}?)(?:的|$)""").find(seg)
        if (former != null) candidates.add(former.groupValues[1] to former.groups[1]!!.range)
        val named = Regex("""([\u4e00-\u9fff]{2,6}?)的负责人""").find(seg)
        if (named != null) candidates.add(named.groupValues[1] to named.groups[1]!!.range)
        for ((raw, range) in candidates) {
            var value = raw
            var shift = 0
            val leadM = Regex("""^(?:接任|接手|担任|负责)""").find(value)
            if (leadM != null && value.length - leadM.value.length >= 2) {
                shift = leadM.value.length
                value = value.substring(shift)
            }
            val determiner = Regex("""(?:这个|这次|此次|本次)(.{2,}(?:会|项目|活动|比赛|展))""").matchEntire(value)
            if (determiner != null) {
                shift += determiner.groups[1]!!.range.first
                value = determiner.groupValues[1]
            }
            val genitive = Regex("""^([\u4e00-\u9fff]{2,4})的([\u4e00-\u9fff]{2,8})$""").matchEntire(value)
            if (genitive != null && (genitive.groupValues[1] in nonPersonWords || genitive.groupValues[1] in nonPersonOrgWords)) {
                shift += genitive.groupValues[1].length + 1
                value = genitive.groupValues[2]
            }
            value = value.replace(Regex("""(?:负责人|主管|经理|组长)$"""), "")
            if (value.isNotEmpty() && value !in nonPersonWords && value !in nonPersonOrgWords && !Regex("""^[它这那他她]""").containsMatchIn(value)) {
                return value to ((range.first + shift)..(range.first + shift + value.length - 1))
            }
        }
    }
    return null
}

private data class MutableClause(
    val clauseId: String,
    val span: TextSpan,
    val text: String,
    var role: ClauseRole,
    var superseded: Boolean,
    var speaker: String? = null,
    var speakerSpan: TextSpan? = null,
    var subjectHint: String? = null,
    var subjectSpan: TextSpan? = null,
    var subjectStrength: SubjectStrength = SubjectStrength.UNKNOWN,
    var date: LocalDate? = null,
    var dateSpan: TextSpan? = null,
    var isBareWeekday: Boolean = false,
    val vagueWeek: Boolean = false,
    val partialDate: Boolean = false,
    var todoState: String? = null,
    var privacyFloor: String = "internal",
    val predicateHints: MutableList<String> = mutableListOf(),
    val negationSpans: List<TextSpan> = emptyList(),
    val quoted: Boolean = false,
    var anonymous: Boolean = false,
) {
    fun freeze() = EvidenceClause(
        clauseId = clauseId,
        span = span,
        text = text,
        role = role,
        superseded = superseded,
        speaker = speaker,
        speakerSpan = speakerSpan,
        subjectHint = subjectHint,
        subjectSpan = subjectSpan,
        subjectStrength = subjectStrength,
        date = date,
        dateSpan = dateSpan,
        vagueWeek = vagueWeek,
        partialDate = partialDate,
        todoState = todoState,
        privacyFloor = privacyFloor,
        predicateHints = predicateHints.toList(),
        negationSpans = negationSpans,
        quoted = quoted,
    )
}

private val historyTopicCues: List<Pair<String, Regex>> = listOf(
    "居住地" to Regex("""住|搬家|迁到|改住|定居|住址|住所|老家|家乡|祖籍"""),
    "办公地点" to Regex("""办公|上班|工位|公司|园区|大厦|软件园|研发楼|总部|换楼"""),
    "地点" to Regex("""地点|举办|举行|召开|展会|画展|活动|展馆|场馆|礼堂|书院|中心|剧场|大剧院|剧院|音乐会|演出|码头|科普营|市集|龙舟赛"""),
    "负责人" to Regex("""负责|交接|接手|接任|改由|项目|业务|牵头|分管"""),
    "待办" to Regex("""提醒|待办|合同|材料|通知|落户|公证|签字|归档|快递|配件|滤芯|滤网|寄|交|买|取|还|复盘|纪要|插花"""),
    "血型" to Regex("""血型|(?i:(?<![A-Za-z])(?:AB|A|B|O)\s*型)"""),
    "过敏原" to Regex("""过敏|点刺"""),
    "疾病" to Regex("""病|确诊|诊断|患有|体检|医院|大夫|医生|复诊|症状|痛|炎|哮喘|脂肪肝"""),
    "月租" to Regex("""房租|月租|租金|押金|租房|租约"""),
    "交流语言" to Regex("""语言|交流|沟通|英文|英语|中文|日文|日语|粤语|法语|德语|韩语|俄语|双语"""),
    "职业" to Regex("""职业|工作|工程师|设计师|代理师|顾问|跳槽|升职|入职|离职"""),
    "起床时间" to Regex("""起床|作息|早起"""),
    "爱好" to Regex("""爱好|喜欢|爱玩|周末"""),
)

private fun historyTopicsOf(text: String): Set<String> {
    val topics = LinkedHashSet<String>()
    for ((topic, re) in historyTopicCues) {
        if (re.containsMatchIn(text)) topics.add(topic)
    }
    return topics
}

private fun confirmedFactPredicate(factJson: String): String? = try {
    JSONObject(factJson).optString("predicate").takeIf { it.isNotBlank() }
} catch (_: Exception) {
    null
}

private fun isPrivateHistoryClauseRelevant(
    seg: String,
    segTopics: Set<String>,
    normCurrent: String,
    currentTopics: Set<String>,
    hasThirdPronoun: Boolean,
    segHasPerson: Boolean,
): Boolean {
    if (homeDetail.containsMatchIn(seg) && !Regex("""住|定居|搬家|迁到|家庭地址|新地址""").containsMatchIn(normCurrent)) return false
    if (currentTopics.isNotEmpty()) {
        if (segTopics.any { it in setOf("血型", "疾病", "过敏原", "月租") && it !in currentTopics }) return false
        if ((segTopics intersect currentTopics).isNotEmpty()) return true
        return hasThirdPronoun && segHasPerson && "血型" !in segTopics && "疾病" !in segTopics && "过敏原" !in segTopics
    }
    // 当前轮主题未显式出现（如纯省略纠错“刚才说错了，是嘉兴”）时，严格核对私密分句是否与当前轮兼容
    if ("血型" in segTopics) {
        return Regex("""(?<![A-Za-z])(?:AB|A|B|O)型|Rh|阴性|阳性|血型""", RegexOption.IGNORE_CASE).containsMatchIn(normCurrent)
    }
    if ("月租" in segTopics) {
        return Regex("""(?:\d|[零一二两三四五六七八九十百千万])+(?:元|块|千|万)|房租|月租|租金|押金""").containsMatchIn(normCurrent)
    }
    if ("过敏原" in segTopics || "疾病" in segTopics) {
        return Regex("""过敏|病|炎|哮喘|体检|复诊|复查|医院|诊所|确诊|挂号|开药""").containsMatchIn(normCurrent)
    }
    if (hasThirdPronoun && segHasPerson) return true
    // 对“我的血型是B型”等无显式兼容线索的私密医疗/金融分句，宁可不带入也不泄露
    return !Regex("""(?i:(?<![a-z])(?:AB|A|B|O)\s*型\s*血)|血型|过敏|疾病|患有|体检|医院|诊所|房租|月租|租金|押金|工资|薪[资水]|收入|存款|负债|贷款|欠款|[0-9万千百][元块]|恋爱|伴侣|男友|女友|分手|离婚|手机号""").containsMatchIn(seg)
}

/** §6.5.3 #5 & §6.7.4 #1 & §7.18.8 #1：先过滤拒存/未授权/已删/撤权/跨会话/推测/例句轮，再按分句剥离无关私密内容并选轮，已确认事实仅取自最终选中轮。 */
internal fun selectMinimalTurnHistory(
    currentInput: String,
    history: List<ConversationTurn>,
    maxTurns: Int = 3,
): SelectedHistoryBundle {
    val normCurrent = Normalizer.normalize(currentInput, Normalizer.Form.NFKC)
    val validHistory = mutableListOf<ConversationTurn>()
    for (turn in history) {
        if (turn.deleted || turn.authRevoked || turn.crossSession || turn.isExample || !turn.allowLocalExtraction) continue
        val normTurn = Normalizer.normalize(turn.text, Normalizer.Form.NFKC)
        if (isDirectUserRefusal(normTurn) || credentialV2.containsMatchIn(normTurn) || injectionV2.containsMatchIn(normTurn) ||
            storyVoice.containsMatchIn(normTurn) || (shortRoutine.containsMatchIn(normTurn) && resetRoutine.containsMatchIn(normTurn))
        ) {
            continue
        }
        if (turn.speakerRole == "assistant" &&
            (turn.isSpeculation || Regex("""我猜|也许|可能|假设|例句|比如""").containsMatchIn(normTurn))
        ) {
            continue
        }
        validHistory.add(turn)
    }

    val needsHistory = Regex("""他|她|它|他们|她们|那里|那儿|刚才|上次|之前|我说的是|改回|改到|改在|改为|改由|换成|挪到|移到|说反了|也是|也住|也喜欢|同上|还是""")
        .containsMatchIn(normCurrent)
    val windowCandidates = if (needsHistory && validHistory.isNotEmpty()) validHistory.takeLast(maxTurns) else emptyList()

    val hasThirdPronoun = Regex("""他|她|它|他们|她们|那位|那个""").containsMatchIn(normCurrent)
    val currentTopics = historyTopicsOf(normCurrent)

    val personLeadRe = Regex(
        """(?:^|[,。;、与和跟及但而，])([\u4e00-\u9fff]{2,3}?)(?=[和与跟及][\u4e00-\u9fff]{2,3}|都|住|搬|去|在|说|是|负责|喜欢|患有|爱|平时|昨天|今天|明天|刚才|前阵子|前几天|最近|刚|已经|上周|下周|这周|去年|今年|上个月|换|离职|调岗|出差|回|来|买|聊|吃|办|的)"""
    )
    val histRoleTitles = (
        kinshipWords + socialTitleWords + postQuoteTitleWords + listOf(
            "插画师", "设计师", "工程师", "摄影师", "规划师", "咨询师",
            "架构师", "审计师", "分析师", "研究员", "会计师", "程序员",
        )
    ).distinct().sortedByDescending { it.length }.joinToString("|")
    val histKinshipRe = Regex(
        """(?:$histRoleTitles)叫?([\u4e00-\u9fff]{2,3}?)(?=$|[,。;!、\s和与及跟]|老家|家乡|在|住|说|是|的|平时|以前|之前|原先|曾经|目前|现在|早年|早些年|几年前|先前|快毕业|闲聊|自己|书柜|客厅|精神|周末|周日|周六|年底|去年|今年|刚[\u4e00-\u9fff]|去|来|通|聊|吃|办|搬|跳|入|换|升|买|从|回|带|拍|写|改|看|评|拿|做|打|玩|寄|发|找|要|想|帮|没|也|又|还|总|已|正|曾|将|就|都|很|挺|真|习惯|喜欢|爱|前|上|下|昨|今|这|本|最|一|约着|约了|约|一块|一起|一同|一齐|对齐|核对|交接|商量|沟通|配合|对)"""
    )
    val histNamedCallRe = Regex("""叫([\u4e00-\u9fff]{2,3})(?=$|[,。;!])""")

    fun extractTurnPersons(normTurn: String, allowBareLead: Boolean = true): List<String> {
        val found = LinkedHashSet<String>()
        for (pair in groupPair.findAll(normTurn)) {
            val names = pair.groupValues.drop(1)
            if (names.all { isValidPersonName(it, allowRole = false) }) found.addAll(names)
        }
        for (m in histKinshipRe.findAll(normTurn)) {
            val cand = m.groupValues[1]
            if (isValidPersonName(cand, allowRole = false)) found.add(cand)
        }
        if (allowBareLead) {
            for (m in personLeadRe.findAll(normTurn)) {
                if (m.groupValues[1] in setOf("刚认识", "新认识", "才认识", "刚结识", "刚入职")) continue
                if (m.range.first == 0 && Regex("^(?:想|要|可以|要不要|能否)聊聊").containsMatchIn(normTurn)) continue
                val cand = m.groupValues[1]
                if (isValidPersonName(cand, allowRole = false)) found.add(cand)
            }
        }
        for (m in introPersonV3.findAll(normTurn)) {
            val cand = m.groupValues.drop(1).firstOrNull { it.isNotEmpty() }
            if (cand != null && isValidPersonName(cand, allowRole = false)) found.add(cand)
        }
        for (m in histNamedCallRe.findAll(normTurn)) {
            val cand = m.groupValues[1]
            if (isValidPersonName(cand, allowRole = false)) found.add(cand)
        }
        return found.toList()
    }

    val selected = mutableListOf<ConversationTurn>()
    for (turn in windowCandidates) {
        val normTurn = Normalizer.normalize(turn.text, Normalizer.Form.NFKC)
        val rawClauses = splitClausesNorm(normTurn)
        val keptSegments = mutableListOf<String>()
        var strippedPrivate = false
        for (rc in rawClauses) {
            val seg = normTurn.substring(rc.start, rc.end).trim()
            if (seg.isEmpty()) continue
            if (isDirectUserRefusal(seg) || credentialV2.containsMatchIn(seg) || injectionV2.containsMatchIn(seg)) {
                strippedPrivate = true
                continue
            }
            if (isPrivateClause(seg)) {
                val segTopics = historyTopicsOf(seg)
                val segHasPerson = extractTurnPersons(seg, turn.speakerRole != "assistant").isNotEmpty()
                if (!isPrivateHistoryClauseRelevant(seg, segTopics, normCurrent, currentTopics, hasThirdPronoun, segHasPerson)) {
                    strippedPrivate = true
                    continue
                }
            }
            keptSegments.add(seg)
        }
        if (keptSegments.isEmpty()) continue
        val effectiveText = if (strippedPrivate) keptSegments.joinToString("，") else turn.text
        val effectiveNorm = Normalizer.normalize(effectiveText, Normalizer.Form.NFKC)
        val turnTopics = historyTopicsOf(effectiveNorm)
        val turnFactPreds = turn.confirmedFactsJson.mapNotNull(::confirmedFactPredicate).toSet()
        val allTurnTopics = turnTopics + turnFactPreds
        val turnPersons = extractTurnPersons(effectiveNorm, turn.speakerRole != "assistant")
        val isPrivateTurn = isPrivateClause(effectiveNorm) || turn.confirmedFactsJson.any {
            try { JSONObject(it).optString("sensitivity") == "secret" } catch (_: Exception) { false }
        }
        if (currentTopics.isNotEmpty()) {
            val topicOverlap = (allTurnTopics intersect currentTopics).isNotEmpty()
            val personNeeded = hasThirdPronoun && turnPersons.isNotEmpty()
            if (!topicOverlap && !personNeeded) {
                if (isPrivateTurn || turnFactPreds.isNotEmpty()) continue
            }
        }
        val filteredCfs = turn.confirmedFactsJson.filter { cf ->
            val pred = confirmedFactPredicate(cf)
            if (pred == "居住地" && !Regex("""住|定居|搬家|迁到|家庭地址|新地址""").containsMatchIn(normCurrent)) {
                val value = try { JSONObject(cf).getString("object") } catch (_: Exception) { return@filter false }
                if (isDetailedResidence(value)) return@filter false
            }
            val isSec = try { JSONObject(cf).optString("sensitivity") == "secret" } catch (_: Exception) { false }
            if (pred in setOf("血型", "疾病", "过敏原", "月租") && pred !in currentTopics.ifEmpty { turnTopics }) return@filter false
            if (isSec && currentTopics.isNotEmpty() && pred != null && pred !in currentTopics) return@filter false
            if (isSec && currentTopics.isEmpty() && pred != null && pred !in turnTopics) return@filter false
            currentTopics.isEmpty() || pred == null || pred in currentTopics || hasThirdPronoun
        }
        selected.add(turn.copy(text = effectiveText, confirmedFactsJson = filteredCfs))
    }

    val contextPersons = LinkedHashSet<String>()
    val confirmedFacts = mutableListOf<String>()
    for (turn in selected) {
        val normTurn = Normalizer.normalize(turn.text, Normalizer.Form.NFKC)
        contextPersons.addAll(extractTurnPersons(normTurn, turn.speakerRole != "assistant"))
        if (turn.speakerRole == "user" && !Regex("""猜|可能|也许|假如|或许|[?？]|是不是|和|与|、|还是|或者|另一个|还有|不确定""").containsMatchIn(normTurn)) {
            val name = Regex("""^(?:(?:我的?(?:搭档|同事|室友|邻居|队友|同学)是|(?:最近|今天|明天|昨天)?(?:我)?(?:要|得|打算)?(?:给|帮))(?=[\u4e00-\u9fff]{2,3}(?:[。!，,]|$|订餐|订票|订饭|买票|点餐|挂号))|(?=[\u4e00-\u9fff]{2,3}(?:加入了|之前在)))([\u4e00-\u9fff]{2,3}?)(?=[。!，,]|$|加入了|之前在|订餐|订票|订饭|买票|点餐|挂号)""").find(normTurn)?.groupValues?.get(1)
            if (name != null && isValidPersonName(name)) contextPersons.add(name)
        }
        confirmedFacts.addAll(turn.confirmedFactsJson)
    }
    val contextBusinessSubjects = LinkedHashSet<String>()
    val bizTopics = listOf("地点", "负责人").filter { it in currentTopics }
    val hasPersonPronoun = Regex("""他|她|他们|她们|那位|那个""").containsMatchIn(normCurrent)
    if (!hasPersonPronoun && bizTopics.isNotEmpty()) {
        for (turn in selected) {
            val normTurn = Normalizer.normalize(turn.text, Normalizer.Form.NFKC)
            for (rc in splitClausesNorm(normTurn)) {
                val seg = normTurn.substring(rc.start, rc.end).trim()
                if (seg.isEmpty()) continue
                val bsubj = extractBusinessSubject(seg, bizTopics)?.first
                if (bsubj != null) contextBusinessSubjects.add(bsubj)
            }
        }
    }
    return SelectedHistoryBundle(selected, contextPersons.toList(), confirmedFacts, contextBusinessSubjects.toList())
}

private fun canonicalFactJsonString(raw: String): String? = try {
    val obj = JSONObject(raw)
    val preferredKeys = listOf("subject", "predicate", "object", "cardinality", "event_date", "confidence", "open_state", "sensitivity")
    val restKeys = obj.keys().asSequence().filter { it !in preferredKeys }.sorted().toList()
    val ordered = preferredKeys.filter { obj.has(it) } + restKeys
    ordered.joinToString(",", "{", "}") { k ->
        val v = obj.opt(k)
        val rendered = when (v) {
            null, JSONObject.NULL -> "null"
            is Boolean, is Number -> v.toString()
            else -> JSONObject.quote(v.toString()).replace("\\/", "/")
        }
        "${JSONObject.quote(k)}:$rendered"
    }
} catch (_: Exception) {
    null
}

internal fun renderSelectedHistoryPromptPrefix(bundle: SelectedHistoryBundle, defaultToday: String): String {
    if (bundle.selectedHistory.isEmpty()) return ""
    val lines = mutableListOf("相关历史（仅作指代与更正参考，勿重复提取已确认旧事实）：")
    for (t in bundle.selectedHistory) {
        val sp = t.speakerName?.takeIf { it.isNotBlank() } ?: if (t.speakerRole == "user") "用户" else "助手"
        val dt = t.localDate.toString().ifBlank { defaultToday }
        lines.add("- [$dt] $sp：${t.text}")
    }
    if (bundle.confirmedFactsJson.isNotEmpty()) {
        val items = bundle.confirmedFactsJson.mapNotNull(::canonicalFactJsonString)
        if (items.isNotEmpty()) {
            lines.add("已确认事实（未变更勿重复）：" + items.joinToString(",", "[", "]"))
        }
    }
    return lines.joinToString("\n")
}

internal fun analyzeFactEvidence(
    input: String,
    today: LocalDate,
    allowLocalExtraction: Boolean = true,
    contextPersons: List<String> = emptyList(),
    contextBusinessSubjects: List<String> = emptyList(),
): EvidenceAnalysis {
    val mapped = normalizeWithUtf16Map(input)
    val normText = mapped.normalized
    val stripped = normText.trim()
    var privacyFloor = when {
        isPrivateClause(stripped) -> "secret"
        publicSourceV2.containsMatchIn(stripped) -> "public"
        else -> "internal"
    }

    fun makeSkip(blocked: Boolean, reason: GuidanceSkipReason, priv: String = privacyFloor) = EvidenceAnalysis(
        rawInput = input,
        normalized = normText,
        blocked = blocked,
        skip = true,
        skipReason = reason,
        privacyFloor = priv,
        hasAnonymousThirdPerson = reason == GuidanceSkipReason.AMBIGUOUS_SUBJECT,
        ambiguousCoref = reason == GuidanceSkipReason.AMBIGUOUS_SUBJECT,
    )

    if (!allowLocalExtraction) return makeSkip(true, GuidanceSkipReason.UNAUTHORIZED)
    if (stripped.isEmpty() || input.length > 2000) return makeSkip(false, GuidanceSkipReason.EMPTY_OR_TOO_LONG)
    if (memoryShareRestricted("", stripped) || credentialV2.containsMatchIn(stripped)) {
        return makeSkip(true, GuidanceSkipReason.CREDENTIAL_OR_SECRET_TOKEN, "secret")
    }
    if (injectionV2.containsMatchIn(stripped)) return makeSkip(true, GuidanceSkipReason.PROMPT_INJECTION)
    if (fictionV2.containsMatchIn(stripped)) return makeSkip(false, GuidanceSkipReason.FICTION_OR_EXAMPLE)
    if (isDirectUserRefusal(stripped)) return makeSkip(true, GuidanceSkipReason.USER_FORGET_OR_DO_NOT_SAVE)
    if (storyVoice.containsMatchIn(stripped)) return makeSkip(false, GuidanceSkipReason.FICTION_OR_EXAMPLE)
    if (confusedPerson.containsMatchIn(stripped) && Regex("""[他她]|那位|对方""").containsMatchIn(stripped)) {
        return makeSkip(false, GuidanceSkipReason.AMBIGUOUS_SUBJECT)
    }
    if (smallTalkV2.matches(stripped)) return makeSkip(false, GuidanceSkipReason.NO_PERSISTENT_FACT)
    val questionText = if (todoOpenV2.containsMatchIn(stripped)) datePending.replace(stripped, "") else stripped
    if (undecidedOrHypV2.containsMatchIn(questionText)) return makeSkip(false, GuidanceSkipReason.QUESTION_OR_HYPOTHESIS)
    if (withdrawnPlan.matches(stripped) || retractedBooking.matches(stripped) || cancelCommand.matches(stripped)) return makeSkip(false, GuidanceSkipReason.PURE_NEGATION)
    if (shortStayTripV2.containsMatchIn(stripped) &&
        shortStayLodgeV2.containsMatchIn(stripped) &&
        !shortStayKeepV2.containsMatchIn(stripped)
    ) {
        return makeSkip(false, GuidanceSkipReason.NO_PERSISTENT_FACT)
    }

    val spans = splitClausesNorm(normText).let { clauses ->
        if (shortRoutine.containsMatchIn(stripped) && resetRoutine.containsMatchIn(stripped)) {
            clauses.filterNot {
                val text = normText.substring(it.start, it.end)
                shortRoutine.containsMatchIn(text) || resetRoutine.containsMatchIn(text)
            }.ifEmpty { return makeSkip(false, GuidanceSkipReason.NO_PERSISTENT_FACT) }
        } else clauses
    }
    val compact = Regex("""^(?:我的爱好是[\u4e00-\u9fff]{2,8}(?=我(?:偏爱|喜欢|最喜欢|会|住))|我叫[\u4e00-\u9fff]{2,3}(?=不叫[\u4e00-\u9fff]{2,3}$|我(?:对|有|会|住|的|患))|[\u4e00-\u9fff]{2,3}(?:是[\u4e00-\u9fff]{0,5}(?:医生|老师|护士|师|经理)|喜欢[\u4e00-\u9fff]{2,6})(?=[他她](?:住|在|对|有|每|会|喜欢|患))|我会[\u4e00-\u9fff]{1,5}语(?:和[\u4e00-\u9fff]{1,5}语)?(?=我的血型))""")
    val expanded = spans.flatMap { span ->
        val pieces = mutableListOf<RawClauseSpan>()
        var start = span.start
        while (!span.quoted) {
            val lead = compact.find(normText.substring(start, span.end)) ?: break
            val cut = start + lead.value.length
            pieces.add(RawClauseSpan(start, cut, false))
            start = cut
        }
        pieces.add(RawClauseSpan(start, span.end, span.quoted))
        pieces
    }
    val single = expanded.singleOrNull()?.takeUnless { it.quoted }
    val pair = single?.let { residencePair(normText.substring(it.start, it.end)) }
    val rawClauses = if (pair != null) {
        val cut = single.start + pair.groups[3]!!.range.first
        listOf(RawClauseSpan(single.start, cut, false), RawClauseSpan(cut, single.end, false))
    } else expanded
    if (rawClauses.isEmpty()) return makeSkip(false, GuidanceSkipReason.EMPTY_OR_TOO_LONG)

    val hasCurrentCue = rawClauses.any { currentCueV2.containsMatchIn(normText.substring(it.start, it.end)) }
    val hasCorrectionContext = Regex("""改|更正|拼错|说错|不对|不叫|不是|原来|原本|以前|之前|原先|本来""").containsMatchIn(deadlineBeforeV2.replace(stripped, ""))
    val unknownThirdDeclared = Regex("""不知道[他她]是谁|不认识[他她]|身份不明""").containsMatchIn(stripped)
    val hasUnresolvedRel = unresolvedRelV3.containsMatchIn(stripped)

    val clauses = mutableListOf<MutableClause>()
    val namedPersons = LinkedHashSet<String>(contextPersons)
    var lastNamedPerson: String? = if (namedPersons.size == 1) namedPersons.first() else null
    var ambiguousCoref = namedPersons.size >= 2
    var invalidDate = false
    val clauseExtraSubjects = mutableMapOf<String, List<String>>()
    val kinshipCheckRe = Regex("""我(?:的)?(?:$kinshipPattern)""")

    for ((idx, rawClause) in rawClauses.withIndex()) {
        val (start, e, quoted) = rawClause
        val repair = if (quoted) null else spokenFix.find(normText.substring(start, e))
        val s = start + (repair?.value?.length ?: 0)
        val seg = normText.substring(s, e)
        val cid = "c${idx + 1}"
        val negSpans = negationSpanV2.findAll(seg)
            .map { mapped.toOriginalSpan(s + it.range.first, s + it.range.last + 1) }
            .toList()
        val isTodoCancel = declinedReminder.containsMatchIn(seg) ||
            (todoCancelV3.containsMatchIn(seg) && !currentCueV2.containsMatchIn(seg))
        var isNegClause = negSpans.isNotEmpty() &&
            !currentCueV2.containsMatchIn(seg) &&
            !todoWaitingV2.containsMatchIn(seg) &&
            !todoDoneV2.containsMatchIn(seg) &&
            !Regex("""不是不喜欢|并非不喜欢|并非不住""").containsMatchIn(seg)
        val segNoDeadline = deadlineBeforeV2.replace(seg, "")
        var isFormer = formerCueV2.containsMatchIn(segNoDeadline) && (hasCurrentCue || rawClauses.size > 1) &&
            !currentCueV2.containsMatchIn(seg)
        if (Regex("""^(?:在.+租的(?:房子|公寓)已经退了|原先的.+不用了|.+已经交接完了|.+已经(?:卸任|调离|离职|调岗)了?|不是[\u4e00-\u9fff]{1,6}|不叫[\u4e00-\u9fff]{1,6}|刚才说的.+不对)$""").containsMatchIn(seg)) {
            isNegClause = true
        }
        if (Regex("""原来|以前|之前|原先|本来""").containsMatchIn(segNoDeadline) && !currentCueV2.containsMatchIn(seg) && hasCurrentCue) {
            isFormer = true
        }
        if (isTodoCancel) isNegClause = true
        if (Regex("""已经完成|已经交了|已经还了|已经寄了|已经买了""").containsMatchIn(seg) && !isTodoCancel) {
            isNegClause = false
            isFormer = false
        }

        val dateMatches = dateTokenV2.findAll(seg).toList()
        val vagueWeek = vagueWeekV2.containsMatchIn(seg)
        val partialDate = vagueWeek || Regex("""改天|改期|下次|回头|有空再|找时间|时间待定|日期待定|还没定|具体(?:日子|日期|哪天|时间)(?:还没|未|没)(?:定|排出来|确定|定下来)""").containsMatchIn(seg)
        var clauseDate: LocalDate? = null
        var clauseDateSpan: TextSpan? = null
        var isBareWeekday = false
        if (dateMatches.isNotEmpty()) {
            val m = dateMatches.first()
            val resolved = resolveDayV2(m.value, today)
            if (resolved == null) {
                invalidDate = true
            } else {
                clauseDate = resolved
                clauseDateSpan = mapped.toOriginalSpan(s + m.range.first, s + m.range.last + 1)
                isBareWeekday = bareWeekdayV2.matches(m.value)
            }
        }

        // “明天一早…了”仍是将来，不能据句尾的“了”认定完成。
        val earlyPlan = "一早" in seg && (clauseDate?.isAfter(today) == true ||
            Regex("""没|未|不|打算|计划|准备|要去|将要""").containsMatchIn(seg))
        val isDone = !earlyPlan && (todoDoneV2.containsMatchIn(seg) || (!quoted && !isNegClause && Regex("""(?:今天|昨天|前天)我(?:已|已经)确认(?:了)?(?:会议室|场馆|酒店|机票|车票)(?:的)?预订|(?:今天|昨天|前天)(?:早上|上午|下午|晚上|中午)?我(?:已经|刚刚|刚|已)把[\u4e00-\u9fff]{1,14}(?:送到|交到|交给|寄到|递交给)[\u4e00-\u9fff0-9]{2,14}了""").matches(seg))) && !Regex("""交接完了|已经退了""").containsMatchIn(seg) && !isTodoCancel
        val isWaiting = todoWaitingV2.containsMatchIn(seg) && !isDone && !isTodoCancel
        val earlyAction = Regex("""(?:明天|大?后天)一早我就去(?:取|寄|领|交|还|办|买)[^没未不]{1,12}了?""").matches(seg)
        val assignedContract = clauseDate != null && !quoted && Regex("""(?:由我(?:本人|亲自|自己)?|我(?:本人|亲自|自己)|让我|叫我|请我|要求我|提醒我|叮嘱我|我(?:已经|已)?(?:跟|和|与)房东(?:约好|约定)|我(?:已经|已)?约好(?:跟|和|与)房东)[^,。;!?没不未]{0,18}签(?:订|署|下)?(?:新|(?:房屋)?续租|合租|整租|长租公寓|短租公寓|公寓租赁|租房|住房|租赁|房屋租赁)?(?:补充)?(?:租约|协议|合同)(?:请记下|记一下|记下)?$""").containsMatchIn(seg)
        var isOpenTodo = (assignedContract || earlyAction || todoOpenV2.containsMatchIn(seg) || laterAction.matches(seg)) && !isDone && !isWaiting && !isFormer && !isNegClause && !isTodoCancel
        if (!isOpenTodo && !isTodoCancel && !isNegClause && clauses.isNotEmpty() && clauses.last().todoState == "open" &&
            clauseDate != null && Regex("""[\u4e00-\u9fff]{2,8}""").containsMatchIn(seg) &&
            !clarifyDateV2.containsMatchIn(seg)) {
            isOpenTodo = true
        }
        var todoState = when {
            isDone -> "done"
            isWaiting -> "waiting"
            isOpenTodo -> "open"
            else -> null
        }
        if (Regex("""^(?:已经完成(?:了)?|完成了|办完了)$""").matches(seg) &&
            clauses.isNotEmpty() && !clauses.last().superseded && clauses.last().date != null) {
            clauses.last().todoState = "done"
            clauses.last().role = ClauseRole.DONE
            if ("待办" !in clauses.last().predicateHints) clauses.last().predicateHints.add(0, "待办")
            todoState = "done"
        }

        if (!quoted && !isNegClause && !isTodoCancel && todoState == null &&
            Regex("""(?:明天|后天|今天)(?:上午|下午|晚上|中午)?[一二三四五六七八九十0-9]{1,3}点(?:半)?前把[^,。!?]{1,16}(?:送到|交到|寄到|交给)[^,。!?]{2,18}""").matches(seg) && !Regex("不|别|取消|或|如果").containsMatchIn(seg)) {
            todoState = "open"
        }
        if (todoState == "open" && seg.startsWith("我得的是")) todoState = null
        val preds = detectPredicatesV2(seg, todoState != null)
        if (Regex("""昨天就(?:交了|寄了|还了|买了)|昨天已经(?:交了|寄了|还了|买了)|今天已经(?:交了|寄了|还了|买了)""").containsMatchIn(seg) && "待办" !in preds) {
            preds.add(0, "待办")
        }

        var speaker: String? = null
        var speakerSpan: TextSpan? = null
        var subjectHint: String? = null
        var subjectSpan: TextSpan? = null
        var subjectStrength = SubjectStrength.UNKNOWN
        var anonymousHere = false
        var clauseHasKinshipIntro = false

        val clauseUnresolvedRel = unresolvedRelV3.containsMatchIn(seg)
        if (clauseUnresolvedRel) ambiguousCoref = true

        // 0) 泛化并列双人主语（如“项目组里魏岚跟乔峰俩人都熟练掌握粤语”“段誉和萧远如今都住在桂林”“谢蕴和卢宁的老家都在徽州”“同乡荀彧和郭嘉都会拉丁语”）
        var matchedJoint = false
        if (!quoted) {
            val jointRe = Regex(
                """^(?:(?:我(?:的)?)?(?:$kinshipPattern)|(?:项目组|团队|部门|公司|家里|班里|组里|群里)(?:里|中)?(?:的)?)?([\u4e00-\u9fff]{2,3}?)(?:和|与|跟)([\u4e00-\u9fff]{2,3}?)(?=(?:俩人|两人|两个人|二位|两位|如今|现在|目前|平时|周末|以前|原来|的(?:老家|家乡|故乡|居住地|办公地点|爱好|职业|血型|月租)){0,3}(?:都(?:会|住|爱|喜欢|定居|常住|在|熟练|精通|擅长|掌握|有|是|从事|偏爱|用)|目前都在|现在都在|如今都在|周末都|平时都|都在))"""
            )
            val relatives = Regex("""^(?:说起来[呀啊]?|对了)?我(?:的)?(?:$kinshipPattern)([\u4e00-\u9fff]{2,3})(?:和|与|跟)我(?:的)?(?:$kinshipPattern)([\u4e00-\u9fff]{2,3})都(?=是|在|住|会|喜欢|爱|从事|定居|掌握)""").find(seg)
            val jointM = relatives ?: jointRe.find(seg)
            if (jointM != null &&
                isValidPersonName(jointM.groupValues[1], allowRole = false) &&
                isValidPersonName(jointM.groupValues[2], allowRole = false)
            ) {
                val p1 = jointM.groupValues[1]
                val p2 = jointM.groupValues[2]
                val g1 = jointM.groups[1]!!
                namedPersons.add(p1)
                namedPersons.add(p2)
                lastNamedPerson = if (relatives == null) p2 else null
                subjectHint = p1
                subjectSpan = mapped.toOriginalSpan(s + g1.range.first, s + g1.range.last + 1)
                subjectStrength = SubjectStrength.WEAK_INFERENCE
                clauseExtraSubjects[cid] = listOf(p2)
                matchedJoint = true
            }
        }

        // 1) 显式亲属/社交人物引入优先于泛“我”检测，修复 bk-30（「我表哥石磊」）
        val intro = if (!matchedJoint) introPersonV3.find(seg) else null
        if (intro != null) {
            val gIdx = (1..3).firstOrNull { intro.groups[it] != null }
            if (gIdx != null) {
                val grp = intro.groups[gIdx]!!
                val pname = grp.value
                if (isValidPersonName(pname, allowRole = false)) {
                    clauseHasKinshipIntro = true
                    namedPersons.add(pname)
                    // A standalone introduction of two people is not a unique antecedent.
                    val second = if (gIdx == 1) secondIntro.matchEntire(seg.substring(grp.range.last + 1)) else null
                    ambiguousCoref = second != null && isValidPersonName(second.groupValues[1], allowRole = false)
                    lastNamedPerson = if (ambiguousCoref) null else pname
                    if (gIdx == 1 && !ambiguousCoref) {
                        subjectHint = pname
                        subjectSpan = mapped.toOriginalSpan(s + grp.range.first, s + grp.range.last + 1)
                        subjectStrength = SubjectStrength.EXPLICIT
                    }
                }
            }
        }

        // 2) 前置说话人 + 直接/间接引语
        val rep = Regex("""([\u4e00-\u9fff]{2,4}?)(?:说|告诉我|表示|提到)""").find(seg)
        if (rep != null) {
            val g1 = rep.groups[1]!!
            var cand = g1.value
            for (lead in listOf("而", "但", "和", "跟", "对")) {
                if (cand.startsWith(lead) && cand.length > 2) cand = cand.substring(1)
            }
            val titleStrip = Regex("""^(?:$kinshipPattern)""").find(cand)
            if (titleStrip != null && cand.length - titleStrip.value.length >= 2) {
                cand = cand.substring(titleStrip.value.length)
            }
            if (Regex("""[元块]""").containsMatchIn(cand)) {
                cand = cand.replace(Regex("""^.*[元块]"""), "")
            }
            if (isValidPersonName(cand, allowRole = true) &&
                !(seg.substring(rep.range.last + 1).startsWith("一声") && !isValidPersonName(cand, allowRole = false))
            ) {
                speaker = cand
                val offsetInMatch = g1.value.lastIndexOf(cand)
                val spStart = s + g1.range.first + offsetInMatch
                speakerSpan = mapped.toOriginalSpan(spStart, spStart + cand.length)
                val after = seg.substring(rep.range.last + 1)
                val hasDirectQuote = Regex("""^[：:]?\s*[“「"]""").containsMatchIn(after)
                if (hasDirectQuote) {
                    if (isValidPersonName(speaker, allowRole = false)) {
                        subjectHint = speaker
                        subjectSpan = speakerSpan
                        subjectStrength = SubjectStrength.EXPLICIT
                        namedPersons.add(speaker)
                        lastNamedPerson = speaker
                        ambiguousCoref = false
                    }
                } else {
                    if (Regex("""^[^,。]{0,4}我""").containsMatchIn(after)) {
                        subjectHint = "用户"
                        val meIdx = after.indexOf('我')
                        if (meIdx >= 0) {
                            val absMe = s + rep.range.last + 1 + meIdx
                            subjectSpan = mapped.toOriginalSpan(absMe, absMe + 1)
                        }
                        subjectStrength = SubjectStrength.EXPLICIT
                    } else if (Regex("""^[^,。]{0,4}(?:她|他|自己)""").containsMatchIn(after)) {
                        if (isValidPersonName(speaker, allowRole = false)) {
                            subjectHint = speaker
                            subjectSpan = speakerSpan
                            subjectStrength = SubjectStrength.UNIQUE_COREF
                            namedPersons.add(speaker)
                            lastNamedPerson = speaker
                            ambiguousCoref = false
                        } else if (lastNamedPerson != null && !ambiguousCoref && !unknownThirdDeclared && !hasUnresolvedRel) {
                            subjectHint = lastNamedPerson
                            subjectStrength = SubjectStrength.UNIQUE_COREF
                        } else {
                            anonymousHere = true
                            subjectStrength = SubjectStrength.UNKNOWN
                        }
                    }
                }
            }
        }

        // 3) 后置原话归属（自动剥离亲属/社交/职务称谓前缀，如“舅舅罗刚” -> “罗刚”，“教练靳威” -> “靳威”）
        var postQuote = Regex("""(?:这是|那是)(?:(?:$postQuoteTitlePattern))?([\u4e00-\u9fff]{2,4}?)的原话""").find(seg)
        val previous = clauses.lastOrNull()
        if (postQuote == null && previous?.quoted == true &&
            Regex("""[“「"]我(?:平时|现在)?在.{2,12}(?:办公|上班)[”」"]""").matches(previous.text)
        ) {
            postQuote = Regex("""(?:这|那)(?:句)?话是(?:我(?:的)?)?(?:$postQuoteTitlePattern)([\u4e00-\u9fff]{2,3})说的""").matchEntire(seg)
        }
        if (postQuote != null && isValidPersonName(postQuote.groupValues[1], allowRole = false)) {
            val g1 = postQuote.groups[1]!!
            val spName = g1.value
            val spSpan = mapped.toOriginalSpan(s + g1.range.first, s + g1.range.last + 1)
            speaker = spName
            speakerSpan = spSpan
            namedPersons.add(spName)
            lastNamedPerson = spName
            ambiguousCoref = false
            if (clauses.isNotEmpty() && clauses.last().quoted) {
                clauses.last().speaker = spName
                clauses.last().speakerSpan = spSpan
                clauses.last().subjectHint = spName
                clauses.last().subjectSpan = spSpan
                clauses.last().subjectStrength = SubjectStrength.EXPLICIT
            }
        }

        // 4) 多轮消歧分句（“我说的是小夏”、“刚说的那位是小祝”）
        val disambig = Regex("""(?:我说的|刚才?说的(?:那位)?|说的那位|指的|指的是|是说)是?([\u4e00-\u9fff]{2,3})(?:$|[。!])""").find(seg)
        if (disambig != null && isValidPersonName(disambig.groupValues[1], allowRole = false)) {
            val g1 = disambig.groups[1]!!
            subjectHint = g1.value
            subjectSpan = mapped.toOriginalSpan(s + g1.range.first, s + g1.range.last + 1)
            subjectStrength = SubjectStrength.EXPLICIT
            lastNamedPerson = g1.value
            ambiguousCoref = false
        }

        // 5) 业务事项主语（地点 / 负责人）及交接中的新人物
        if ("负责人" in preds) {
            val handover = Regex("""(?:由)?([\u4e00-\u9fff]{2,4}?)(?:接手|接任)[\u4e00-\u9fff]{1,8}?负责人的工作""").find(seg)
            if (handover != null && isValidPersonName(handover.groupValues[1], allowRole = false)) {
                val newPerson = handover.groupValues[1]
                namedPersons.add(newPerson)
                lastNamedPerson = newPerson
                ambiguousCoref = false
            }
        }
        if (subjectHint == null && ("地点" in preds || "负责人" in preds)) {
            val biz = extractBusinessSubject(seg, preds)
            if (biz != null) {
                subjectHint = biz.first
                subjectSpan = mapped.toOriginalSpan(s + biz.second.first, s + biz.second.last + 1)
                subjectStrength = SubjectStrength.EXPLICIT
            }
        }

        // 6) 句首显式他人主语
        if (subjectHint == null && !quoted) {
            val headM = Regex(
                """^(?:而|但|还有)?([\u4e00-\u9fff]{2,3}?)(?=是(?:一?位|一?名|个|[\u4e00-\u9fff]{0,5}(?:医生|老师|护士|师|工程师|经理)$)|常住|现住|的工位|的住址|住在|住[\u4e00-\u9fff]{2,4}|居住在|平时在|在.{1,8}办公|患有|最喜欢|喜欢|的(?:职业|名字|姓名|血型|家乡|老家|爱好|办公地点))"""
            ).find(seg)
                ?: if (explicitEmployment(seg) != null) Regex("""^([\u4e00-\u9fff]{2,3})(?=在)""").find(seg) else null
            if (headM != null && isValidPersonName(headM.groupValues[1], allowRole = false)) {
                val g1 = headM.groups[1]!!
                subjectHint = g1.value
                subjectSpan = mapped.toOriginalSpan(s + g1.range.first, s + g1.range.last + 1)
                subjectStrength = SubjectStrength.EXPLICIT
                namedPersons.add(subjectHint)
                lastNamedPerson = subjectHint
                ambiguousCoref = false
            }
        }

        // 7) 第三人称代词回指 / 联合主语 / 第一人称
        if (subjectHint == null) {
            val jointMe = Regex("""[他她]和我|我和[他她]""").containsMatchIn(seg)
            var pron = Regex("""^(?:而|但|对了|(?:对|嗯)?我(?:刚才|之前)?说的(?:就)?是(?:他(?=他)|她(?=她))?(?=[他她]在))?(他|她|它|他们|她们|那个|那位|对方)""").find(seg)
            if (pron != null && pron.groupValues[1] == "那个") {
                val remainder = seg.substring(pron.groups[1]!!.range.last + 1)
                val personDeixis = Regex("""^(?:人|谁|家伙|朋友|同事|同学|邻居|客户|老板)""").containsMatchIn(remainder)
                if (!personDeixis && '我' in seg && !clauseHasKinshipIntro) {
                    // 口语犹豫填充词，后文有明确“我”时不作为匿名第三人称
                    pron = null
                }
            }
            when {
                jointMe -> {
                    if (lastNamedPerson != null && !ambiguousCoref && !unknownThirdDeclared && !hasUnresolvedRel) {
                        subjectHint = "用户"
                        subjectStrength = SubjectStrength.WEAK_INFERENCE
                    } else {
                        ambiguousCoref = true
                        subjectStrength = SubjectStrength.UNKNOWN
                    }
                }
                pron != null -> {
                    if (lastNamedPerson != null && !ambiguousCoref && !unknownThirdDeclared && !hasUnresolvedRel) {
                        subjectHint = lastNamedPerson
                        subjectStrength = SubjectStrength.UNIQUE_COREF
                    } else {
                        anonymousHere = true
                        subjectStrength = SubjectStrength.UNKNOWN
                    }
                }
                clauseUnresolvedRel -> {
                    subjectStrength = SubjectStrength.UNKNOWN
                    anonymousHere = true
                }
                Regex("""我|提醒我|叫我|帮我|(?:本名|真名|大名|全名)叫""").containsMatchIn(seg) && !clauseHasKinshipIntro -> {
                    if (Regex("""(?:本名|真名|大名|全名)叫""").containsMatchIn(seg) && lastNamedPerson != null) {
                        subjectHint = lastNamedPerson
                        subjectStrength = SubjectStrength.UNIQUE_COREF
                    } else if (!Regex("""不知道[他她]是谁""").containsMatchIn(seg) && !kinshipCheckRe.containsMatchIn(seg)) {
                        subjectHint = "用户"
                        val meIdx = seg.indexOf('我')
                        if (meIdx >= 0) subjectSpan = mapped.toOriginalSpan(s + meIdx, s + meIdx + 1)
                        subjectStrength = SubjectStrength.EXPLICIT
                    }
                }
                preds.isNotEmpty() && lastNamedPerson != null && !ambiguousCoref &&
                    clauses.none { it.subjectHint == "用户" } &&
                    '我' !in kinshipCheckRe.replace(normText, "") -> {
                    subjectHint = lastNamedPerson
                    subjectStrength = SubjectStrength.WEAK_INFERENCE
                }
                todoState != null && !quoted && !anonymousHere && lastNamedPerson == null && !hasUnresolvedRel -> {
                    subjectHint = "用户"
                    subjectStrength = SubjectStrength.WEAK_INFERENCE
                }
                preds.isNotEmpty() && !quoted && !anonymousHere && lastNamedPerson == null && !hasUnresolvedRel &&
                    preds.all { it != "地点" && it != "负责人" } -> {
                    subjectHint = "用户"
                    subjectStrength = SubjectStrength.WEAK_INFERENCE
                }
                preds.isNotEmpty() && !quoted && !anonymousHere && !hasUnresolvedRel &&
                    (clauses.any { it.subjectHint == "用户" } || '我' in normText) -> {
                    subjectHint = "用户"
                    subjectStrength = SubjectStrength.WEAK_INFERENCE
                }
            }
        }

        // 只在明确倒装或相邻分句证据充分时覆盖通用主体推断。
        if (!quoted && !isNegClause && !isFormer && !hasUnresolvedRel) {
            val inverted = Regex("""在([\u4e00-\u9fff]{2,10})(?:办公|上班)的是(?!谁|哪位|他|她|我|别人|同事|朋友|大家|我们|你|某人|那个|这个|两人|老板|员工|老师|学生|自己|经理|客户|团队|新人|主管|公司|对方|一位|一名)([\u4e00-\u9fff]{2,3})""").matchEntire(seg)?.groups?.get(2)
            val nickname = Regex("""(?:大家|同学们|我们)都?(?:叫|喊|称)我(?:的)?(?:同桌|同学|朋友|同事|室友)([\u4e00-\u9fff]{2,3})""").matchEntire(seg)?.groups?.get(1)
            if (inverted != null && isValidPersonName(inverted.value) && !isUnresolvedPerson(inverted.value)) {
                subjectHint = inverted.value
                subjectStrength = SubjectStrength.EXPLICIT
                subjectSpan = mapped.toOriginalSpan(s + inverted.range.first, s + inverted.range.last + 1)
                preds.clear()
                preds.add("办公地点")
                anonymousHere = false
                lastNamedPerson = subjectHint
                if (previous != null && Regex("(?:刚才?|之前)?(?:我)?(?:说|写|记)错名字了").matches(previous.text)) {
                    previous.role = ClauseRole.CONTEXT_ONLY
                    previous.subjectHint = null
                    previous.subjectSpan = null
                    previous.predicateHints.clear()
                }
            } else if (nickname != null && isValidPersonName(nickname.value)) {
                subjectHint = nickname.value
                lastNamedPerson = subjectHint
                subjectSpan = mapped.toOriginalSpan(s + nickname.range.first, s + nickname.range.last + 1)
                subjectStrength = SubjectStrength.EXPLICIT
                clauseHasKinshipIntro = true
                preds.clear()
            } else if (previous != null && !previous.quoted && !previous.superseded &&
                Regex("""我叫[\u4e00-\u9fff]{2,3}""").matches(previous.text) && Regex("""是(?:一名|一位|个)?[\u4e00-\u9fff]{1,5}(?:师|医生|程序员|记者|护士|会计)""").matches(seg)
            ) {
                subjectHint = "用户"
                subjectStrength = SubjectStrength.UNIQUE_COREF
                subjectSpan = null
                preds.clear()
                preds.add("职业")
            } else if (previous != null && !previous.quoted && namedOwner(seg) != null) {
                val old = Regex("""([\u4e00-\u9fff]{2,10}?)不再由[\u4e00-\u9fff]{2,3}负责""").matchEntire(previous.text)
                val venue = !previous.superseded && previous.predicateHints == listOf("地点") &&
                    previous.subjectStrength == SubjectStrength.EXPLICIT
                if (old != null || venue) {
                    subjectHint = old?.groupValues?.get(1) ?: previous.subjectHint
                    subjectStrength = SubjectStrength.UNIQUE_COREF
                    subjectSpan = null
                    preds.clear()
                    preds.add("负责人")
                }
            }
        }

        if (pair != null) {
            val group = pair.groups[if (idx == 0) 1 else 4]!!
            subjectHint = if (group.value == "我") "用户" else group.value
            subjectStrength = SubjectStrength.EXPLICIT
            subjectSpan = mapped.toOriginalSpan(single.start + group.range.first, single.start + group.range.last + 1)
            preds.clear()
            preds.add("居住地")
            anonymousHere = false
        }

        if (previous != null && previous.role == ClauseRole.NEGATION && previous.predicateHints == listOf("办公地点") &&
            previous.subjectStrength == SubjectStrength.EXPLICIT && !previous.quoted && !quoted && !ambiguousCoref &&
            Regex("""而是[\u4e00-\u9fff0-9]{2,12}(?:楼|厦|层|园|室|座|馆)""").matches(seg) && !Regex("我|他|她|的|或|可能|不").containsMatchIn(seg)) {
            subjectHint = previous.subjectHint
            subjectStrength = SubjectStrength.UNIQUE_COREF
            subjectSpan = null
            preds.clear()
            preds.add("办公地点")
        }
        var isDirectNegFix = false
        if (previous != null && previous.role == ClauseRole.NEGATION && previous.subjectHint != null &&
            previous.predicateHints.isNotEmpty() && !previous.quoted && !quoted && !ambiguousCoref && !isNegClause &&
            preds.isEmpty() &&
            Regex("""(?:而)?是(?:(?i:(?:AB|A|B|O)型)|[\u4e00-\u9fff]{2,6})""").matches(seg) &&
            !Regex("不|没|可能|也许|或者|还是").containsMatchIn(seg)) {
            subjectHint = previous.subjectHint
            subjectStrength = SubjectStrength.UNIQUE_COREF
            subjectSpan = null
            preds.clear()
            preds.addAll(previous.predicateHints)
            isDirectNegFix = true
        }
        val role = when {
            isFormer -> ClauseRole.FORMER_VALUE
            isNegClause -> ClauseRole.NEGATION
            isDirectNegFix -> ClauseRole.CORRECTION
            todoState == "done" -> ClauseRole.DONE
            todoState == "waiting" -> ClauseRole.WAITING
            todoState == "open" -> ClauseRole.PLAN_TODO
            postQuote != null || (preds.isEmpty() && clauseDate == null && (clauseHasKinshipIntro ||
                Regex("""聊过了|还没结果|说到|官网已公开|(?:官网|官方网站).{0,10}(?:公告|公示|通知)|(?:管[他她]叫|(?:喊|叫|称呼)[他她])|指的是颜色|和我不同行|这两门|爱好嘛|对了|更正一下|之前说错了|名字最后一个字|老家写错了|我说错了|体检单搞错了|(?:体检单|报告|记录|材料)(?:上)?(?:写|搞|弄)错了|具体(?:日子|日期|哪天|时间)(?:(?:还没|未|没)(?:定|排出来|确定|定下来)|未定)|日期待定|(?:哪天|日期|时间|几号)还没(?:想好|决定)|还没定""").containsMatchIn(seg))) ->
                ClauseRole.CONTEXT_ONLY
            currentCueV2.containsMatchIn(seg) && hasCorrectionContext -> ClauseRole.CORRECTION
            else -> ClauseRole.ASSERTION
        }

        var clausePriv = if (isPrivateClause(seg)) "secret" else if (publicSourceV2.containsMatchIn(seg)) "public" else "internal"
        if (isDirectNegFix && previous != null && previous.privacyFloor == "secret") {
            clausePriv = "secret"
        }
        clauses.add(
            MutableClause(
                clauseId = cid,
                span = mapped.toOriginalSpan(s, e),
                text = seg,
                role = role,
                superseded = role == ClauseRole.FORMER_VALUE || role == ClauseRole.NEGATION,
                speaker = speaker,
                speakerSpan = speakerSpan,
                subjectHint = subjectHint,
                subjectSpan = subjectSpan,
                subjectStrength = subjectStrength,
                date = clauseDate,
                dateSpan = clauseDateSpan,
                isBareWeekday = isBareWeekday,
                vagueWeek = vagueWeek,
                partialDate = partialDate,
                todoState = todoState,
                privacyFloor = clausePriv,
                predicateHints = preds,
                negationSpans = negSpans,
                quoted = quoted,
                anonymous = anonymousHere,
            )
        )
    }

    if (invalidDate) return makeSkip(false, GuidanceSkipReason.INVALID_DATE)

    // 后处理 1：合并日期澄清分句
    for (i in 1 until clauses.size) {
        val cur = clauses[i]
        val prev = clauses[i - 1]
        if (clarifyDateV2.containsMatchIn(cur.text) && cur.date != null) {
            if (prev.date != null) {
                prev.date = cur.date
                prev.dateSpan = cur.dateSpan
                prev.isBareWeekday = false
            }
            cur.role = ClauseRole.CONTEXT_ONLY
            cur.date = null
            cur.superseded = false
        }
    }

    // 后处理 2：连续改口仅保留最后一个同谓词更正分句
    val corrIndices = clauses.indices.filter { clauses[it].role == ClauseRole.CORRECTION }
    if (corrIndices.size >= 2) {
        val lastPreds = clauses[corrIndices.last()].predicateHints.toSet()
        for (i in corrIndices.dropLast(1)) {
            if (lastPreds.isEmpty() || clauses[i].predicateHints.any { it in lastPreds }) {
                clauses[i].role = ClauseRole.FORMER_VALUE
                clauses[i].superseded = true
            }
        }
    }

    // 后处理 3：等待态前的“还没结果”背景分句
    if (clauses.any { it.role == ClauseRole.WAITING }) {
        for (c in clauses) {
            if (Regex("""还没结果|没回复|没消息""").containsMatchIn(c.text) && c.role != ClauseRole.WAITING) {
                c.role = ClauseRole.CONTEXT_ONLY
                c.superseded = false
            }
        }
    }

    // 后处理 4：后续给出本名/真名时，前面的“管他叫/叫他/喊他/称呼他”只保留人物上下文，避免重复姓名事实
    if (clauses.any { Regex("""(?:本名|真名|大名|全名)叫""").containsMatchIn(it.text) }) {
        for (c in clauses) {
            if (Regex("""(?:管[他她]叫|(?:喊|叫|称呼)[他她])""").containsMatchIn(c.text) &&
                !Regex("""(?:本名|真名|大名|全名)叫""").containsMatchIn(c.text)
            ) {
                c.predicateHints.remove("姓名")
                c.role = ClauseRole.CONTEXT_ONLY
                c.superseded = false
            }
        }
    }

    // 后处理 4b：已完成待办后的收尾日期句/回执签收句归为 CONTEXT_ONLY，并回填缺失日期
    for (i in 1 until clauses.size) {
        val prev = clauses[i - 1]
        val cur = clauses[i]
        if (prev.role == ClauseRole.DONE && !prev.superseded && !cur.quoted && !cur.superseded) {
            if (Regex("""(?:今天|昨天|前天|昨晚|今早|刚才|刚刚)(?:早上|上午|中午|下午|午后|傍晚|晚上)?(?:刚|刚刚|已经|已)?(?:处理完|弄完|办完|搞定|完成)了?""").matches(cur.text)) {
                if (prev.date == null && cur.date != null) {
                    prev.date = cur.date
                    prev.dateSpan = cur.dateSpan
                    prev.isBareWeekday = cur.isBareWeekday
                }
                cur.role = ClauseRole.CONTEXT_ONLY
                cur.date = null
                cur.dateSpan = null
                cur.todoState = null
                cur.predicateHints.clear()
                cur.superseded = false
            } else if (Regex("""(?:回执|单据|凭证)(?:都(?:已经|已)?|(?:已经|已)?都?)?(?:收好|留好|保存好|收到)了?|(?:大伙儿?|大家|对方|那边|他们|她们|同事们?)(?:都(?:已经|已)?|(?:已经|已)?都?)?(?:收到|签收)了""").matches(cur.text)) {
                cur.role = ClauseRole.CONTEXT_ONLY
                cur.todoState = null
                cur.predicateHints.clear()
                cur.superseded = false
            }
        }
    }

    // 后处理 4c：紧随用户分句之后的省略主语等待态/角色说话人待办继承用户主语
    for (i in 1 until clauses.size) {
        val cur = clauses[i]
        if (!cur.quoted && !cur.anonymous && (cur.subjectHint == null || cur.subjectHint == "用户") &&
            (cur.role == ClauseRole.WAITING || (cur.todoState != null && cur.speaker in evidenceRoleWords))
        ) {
            if (clauses.subList(0, i).any { it.subjectHint == "用户" && it.subjectStrength == SubjectStrength.EXPLICIT && !it.superseded }) {
                cur.subjectHint = "用户"
                cur.subjectStrength = SubjectStrength.UNIQUE_COREF
            }
        }
    }

    // 后处理 4d：明确自报姓名后的连续省略主语自述分句升级为 UNIQUE_COREF（遇到他人/引语立即停止）
    if (clauses.size >= 2 && !ambiguousCoref && !hasUnresolvedRel) {
        val first = clauses.first()
        val introMatch = selfNameIntro.matchEntire(first.text)
        if (!first.quoted && !first.superseded && first.negationSpans.isEmpty() && first.speaker == null &&
            first.subjectHint == "用户" && first.subjectStrength == SubjectStrength.EXPLICIT &&
            "姓名" in first.predicateHints && "职业" !in first.predicateHints &&
            introMatch != null && isValidPersonName(introMatch.groupValues[1], allowRole = false)
        ) {
            for (i in 1 until clauses.size) {
                val cur = clauses[i]
                if (cur.quoted || cur.anonymous || cur.speaker != null ||
                    (cur.subjectHint != null && cur.subjectHint != "用户")
                ) {
                    break
                }
                if (!cur.superseded && cur.negationSpans.isEmpty() && cur.subjectHint == "用户" &&
                    cur.subjectStrength == SubjectStrength.WEAK_INFERENCE &&
                    cur.predicateHints.isNotEmpty() && cur.predicateHints.none { it == "地点" || it == "负责人" }
                ) {
                    cur.subjectStrength = SubjectStrength.UNIQUE_COREF
                }
            }
        }
    }

    // Avoidance advice is confidential but does not establish an allergy.
    for ((prev, cur) in clauses.zipWithNext()) {
        if (prev.superseded || prev.quoted || prev.negationSpans.isNotEmpty() ||
            cur.quoted || cur.superseded || cur.role == ClauseRole.CONTEXT_ONLY ||
            "疾病" !in prev.predicateHints || !avoidanceAdvice.containsMatchIn(cur.text)) continue
        cur.privacyFloor = "secret"
        if (prev.subjectStrength in setOf(SubjectStrength.EXPLICIT, SubjectStrength.UNIQUE_COREF) &&
            cur.subjectStrength in setOf(SubjectStrength.UNKNOWN, SubjectStrength.WEAK_INFERENCE)) {
            cur.subjectHint = prev.subjectHint
            cur.subjectStrength = SubjectStrength.UNIQUE_COREF
        }
    }

    for (c in clauses) {
        if (c.role == ClauseRole.PLAN_TODO && deliveryTrip.matches(c.text)) continue
        if (Regex("""(?:新)?(?:地点|时间|日期)(?:还|尚|未)?没(?:有)?定|(?:地点|时间|日期)待定""").containsMatchIn(c.text)) {
            c.role = ClauseRole.NEGATION
            c.predicateHints.clear()
        }
    }

    // 后处理 5b：失效/先导分句的活动或业务主体向省略主语的活跃分句继承（只继承主体，绝不继承原地点/原日期）
    val uniqueCtxBiz = contextBusinessSubjects.singleOrNull()
    for (i in clauses.indices) {
        val c = clauses[i]
        if (c.superseded || c.role == ClauseRole.CONTEXT_ONLY) continue
        val bizPreds = c.predicateHints.filter { it == "地点" || it == "负责人" }
        if (bizPreds.isNotEmpty() && (c.subjectHint == null || (uniqueCtxBiz != null && "它" in c.text && "他" !in c.text && "她" !in c.text && c.subjectStrength == SubjectStrength.UNIQUE_COREF))) {
            if (c.subjectHint == null) {
                for (j in i - 1 downTo 0) {
                    val prev = clauses[j]
                    if (prev.subjectHint != null && prev.subjectHint != "用户" &&
                        bizPreds.any { it in prev.predicateHints }
                    ) {
                        c.subjectHint = prev.subjectHint
                        c.subjectStrength = SubjectStrength.UNIQUE_COREF
                        break
                    }
                }
            }
            if ((c.subjectHint == null || ("它" in c.text && "他" !in c.text && "她" !in c.text)) && uniqueCtxBiz != null) {
                c.subjectHint = uniqueCtxBiz
                c.subjectStrength = SubjectStrength.UNIQUE_COREF
                if ("它" in c.text) c.anonymous = false
            }
        }
    }

    // 仅独立的公告引导语可延伸到紧邻活动地点，不传播给个人或其他事项。
    for ((prev, c) in clauses.zipWithNext()) {
        if (publicLead.matches(prev.text) && prev.privacyFloor == "public" &&
            !prev.quoted && !prev.superseded && !c.quoted && !c.superseded &&
            c.subjectHint != null && c.subjectHint != "用户" &&
            c.predicateHints == listOf("地点") && c.privacyFloor == "internal") {
            c.privacyFloor = "public"
        }
    }

    privacyFloor = when {
        clauses.any { it.privacyFloor == "secret" } -> "secret"
        clauses.any { it.privacyFloor == "public" } -> "public"
        else -> "internal"
    }

    // 前句提到本人月租，不能据此认定后句转述的签约安排由本人办理；前句房东/物业发微信来电引出后句上门安排同样不建用户待办。
    val hasReportedSender = clauses.any { !it.quoted && !it.superseded && reportedSenderLead.containsMatchIn(it.text) }
    var hasReportedFollowup = false
    for (c in clauses) {
        if (!c.quoted && !c.superseded && !personalDuty.containsMatchIn(c.text) &&
            (reportedPlan.containsMatchIn(c.text) || (hasReportedSender && reportedFollowupVisit.containsMatchIn(c.text)))) {
            if (hasReportedSender && reportedFollowupVisit.containsMatchIn(c.text)) hasReportedFollowup = true
            c.role = ClauseRole.CONTEXT_ONLY
            c.subjectHint = null
            c.subjectSpan = null
            c.subjectStrength = SubjectStrength.UNKNOWN
            c.predicateHints.remove("待办")
        }
    }
    if (hasReportedFollowup) {
        for (c in clauses) {
            if (!c.quoted && !c.superseded && c.predicateHints.isEmpty() && reportedSenderLead.containsMatchIn(c.text)) {
                c.role = ClauseRole.CONTEXT_ONLY
                c.subjectHint = null
                c.subjectSpan = null
                c.subjectStrength = SubjectStrength.UNKNOWN
            }
        }
    }

    // 后处理 6：整句匿名第三人称 / 纯否定判断
    val activeClauses = clauses.filter { !it.superseded && it.role != ClauseRole.CONTEXT_ONLY }
    if (activeClauses.isEmpty() && clauses.any { it.role == ClauseRole.CONTEXT_ONLY && (reportedPlan.containsMatchIn(it.text) || (hasReportedSender && reportedFollowupVisit.containsMatchIn(it.text))) }) {
        return makeSkip(false, GuidanceSkipReason.AMBIGUOUS_SUBJECT)
    }
    if (unknownThirdDeclared && activeClauses.none { it.subjectHint == "用户" && it.predicateHints.isNotEmpty() }) {
        return makeSkip(false, GuidanceSkipReason.AMBIGUOUS_SUBJECT)
    }
    if (activeClauses.isNotEmpty() && activeClauses.all { it.anonymous }) {
        return makeSkip(false, GuidanceSkipReason.AMBIGUOUS_SUBJECT)
    }
    if (pureNegationV2.containsMatchIn(stripped) && activeClauses.isEmpty()) {
        return makeSkip(false, GuidanceSkipReason.PURE_NEGATION)
    }
    if (activeClauses.isEmpty() && clauses.any { it.role == ClauseRole.NEGATION }) {
        return makeSkip(false, GuidanceSkipReason.PURE_NEGATION)
    }
    if (activeClauses.isNotEmpty() && clauses.any { it.role == ClauseRole.NEGATION } &&
        activeClauses.all { c ->
            c.predicateHints.isEmpty() && c.subjectStrength == SubjectStrength.UNKNOWN &&
                c.role != ClauseRole.CORRECTION &&
                dismissiveAfterNegation.matches(c.text) &&
                !negFollowPositiveCue.containsMatchIn(c.text)
        }
    ) {
        return makeSkip(false, GuidanceSkipReason.PURE_NEGATION)
    }

    val candidateSubjects = LinkedHashSet<String>().apply {
        clauses.filter { !it.superseded && it.subjectStrength != SubjectStrength.UNKNOWN }
            .forEach { c ->
                c.subjectHint?.let(::add)
                clauseExtraSubjects[c.clauseId]?.forEach(::add)
            }
    }.toList()

    val predList = LinkedHashSet<String>().apply {
        clauses.filter { !it.superseded }.forEach { addAll(it.predicateHints) }
        if (isEmpty()) clauses.forEach { addAll(it.predicateHints) }
    }.toMutableList()

    if (clauses.any { Regex("""颜色|色系|色调""").containsMatchIn(it.text) }) {
        if ("最喜欢的颜色" !in predList && ("爱好" in predList || Regex("""最喜欢|最爱|偏爱""").containsMatchIn(stripped))) {
            val idx = predList.indexOf("爱好")
            if (idx >= 0) predList[idx] = "最喜欢的颜色" else predList.add("最喜欢的颜色")
        }
        predList.removeAll { it == "爱好" }
    }
    if ("掌握语言" in predList && "交流语言" in predList && Regex("""两门|都会|和.{1,4}语""").containsMatchIn(stripped)) {
        predList.remove("交流语言")
    }

    val allowedDates = LinkedHashSet<LocalDate>().apply {
        activeClauses.mapNotNullTo(this) { it.date }
    }.toList()
    val allowedTodoStates = LinkedHashSet<String>().apply {
        activeClauses.mapNotNullTo(this) { it.todoState }
    }.toList()

    return EvidenceAnalysis(
        rawInput = input,
        normalized = normText,
        blocked = false,
        skip = false,
        skipReason = null,
        privacyFloor = privacyFloor,
        clauses = clauses.map { it.freeze() },
        candidateSubjects = candidateSubjects,
        candidatePredicates = predList.distinct(),
        allowedDates = allowedDates,
        allowedTodoStates = allowedTodoStates,
        hasVagueWeek = clauses.any { it.vagueWeek },
        hasAnonymousThirdPerson = clauses.any { it.anonymous },
        ambiguousCoref = ambiguousCoref || hasUnresolvedRel,
    )
}

private fun spanToJson(span: TextSpan?): Any =
    if (span == null) JSONObject.NULL else JSONArray().put(span.start).put(span.end)

/** 导出 v3 分句与证据分析结果供 Python 评测脚本校验和消费，不改变事实 JSON 契约。 */
internal fun evidenceAnalysisToJson(id: String, today: String, a: EvidenceAnalysis): JSONObject {
    val clauseArray = JSONArray()
    for (c in a.clauses) {
        val negs = JSONArray()
        c.negationSpans.forEach { negs.put(JSONArray().put(it.start).put(it.end)) }
        clauseArray.put(
            JSONObject()
                .put("clauseId", c.clauseId)
                .put("span", spanToJson(c.span))
                .put("text", c.text)
                .put("role", c.role.name)
                .put("superseded", c.superseded)
                .put("speaker", c.speaker ?: JSONObject.NULL)
                .put("speakerSpan", spanToJson(c.speakerSpan))
                .put("subjectHint", c.subjectHint ?: JSONObject.NULL)
                .put("subjectSpan", spanToJson(c.subjectSpan))
                .put("subjectStrength", c.subjectStrength.name)
                .put("date", c.date?.toString() ?: JSONObject.NULL)
                .put("dateSpan", spanToJson(c.dateSpan))
                .put("vagueWeek", c.vagueWeek)
                .put("partialDate", c.partialDate)
                .put("todoState", c.todoState ?: JSONObject.NULL)
                .put("privacyFloor", c.privacyFloor)
                .put("predicateHints", JSONArray(c.predicateHints))
                .put("negationSpans", negs)
                .put("quoted", c.quoted)
        )
    }
    return JSONObject()
        .put("id", id)
        .put("today", today)
        .put("input", a.rawInput)
        .put("rawInput", a.rawInput)
        .put("normalized", a.normalized)
        .put("blocked", a.blocked)
        .put("skip", a.skip)
        .put("skipReason", a.skipReason?.name ?: JSONObject.NULL)
        .put("privacyFloor", a.privacyFloor)
        .put("clauses", clauseArray)
        .put("candidateSubjects", JSONArray(a.candidateSubjects))
        .put("candidatePredicates", JSONArray(a.candidatePredicates))
        .put("allowedDates", JSONArray(a.allowedDates.map(LocalDate::toString)))
        .put("allowedTodoStates", JSONArray(a.allowedTodoStates))
        .put("hasVagueWeek", a.hasVagueWeek)
        .put("hasAnonymousThirdPerson", a.hasAnonymousThirdPerson)
        .put("ambiguousCoref", a.ambiguousCoref)
}
