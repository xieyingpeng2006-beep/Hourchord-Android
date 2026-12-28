package com.hourchord.android

import android.database.sqlite.SQLiteDatabase
import kotlin.random.Random

const val WHALE_MOTION_PREFS_OPTION = "whale.motion_prefs"
internal const val WHALE_AUTO_MOTION_OPTION = "whale.auto_motion"

enum class WhaleMotion(
    val file: String,
    val loop: Boolean,
    val label: String,
    val line: String,
    val customizable: Boolean = false,
) {
    IDLE("idle", true, "待机", "随时可以找我"),
    WAVE("click_hello", false, "打招呼", "很高兴见到你！", customizable = true),
    RICE("eat_rice", false, "吃白饭", "白饭最棒了！", customizable = true),
    SHY("click_shy", false, "害羞", "唔…别这样看着我啦", customizable = true),
    ANGRY("click_angry", false, "鼓腮生气", "哼，戳太多次啦！", customizable = true),
    HUM("act_hum", false, "悠闲哼歌", "啦啦啦～♪", customizable = true),
    STRETCH("act_stretch", false, "伸懒腰", "唔啊——伸个懒腰～", customizable = true),
    BOW("act_bow", false, "女仆屈膝礼", "主人好，鲸鱼娘随时待命♪", customizable = true),
    SPIN("act_spin", false, "转圈圈", "转圈圈～", customizable = true),
    TAIL("act_tail", false, "拍拍鲸鱼尾", "看我的鲸鱼尾！啪嗒！", customizable = true),
    MIRROR("act_mirror", false, "照镜子", "今天的我也很可爱呢", customizable = true),
    YAWN("act_yawn", false, "打哈欠", "哈啊……有点困呀", customizable = true),
    SQUAT("act_squat", false, "Q弹下蹲", "蹲一下，Q弹～", customizable = true),
    CUBE("act_cube", false, "玩魔方", "这一面……马上就好！", customizable = true),
    KNOCK("act_knock", false, "敲敲桌面", "哒哒哒，在忙什么呢？", customizable = true),
    SNACK("eat_snack", false, "大口吃零食", "咔嚓咔嚓～", customizable = true),
    ICECREAM("eat_icecream", false, "吃冰淇淋", "啊、要化掉了啦！", customizable = true),
    EAT_TOKEN("eat_token", false, "吃 Token", "呜…吃 Token 会长胖的啦", customizable = true),
    THINK("ws_think", true, "正在思考", "让我想想…"),
    WAIT("ws_wait", true, "等待你的确认", "有建议等你确认哦"),
    WORK("ws_work", true, "正在执行", "正在处理，稍等哦"),
    SUCCESS("ws_success", false, "已完成", "搞定啦！"),
    ERROR("ws_error", false, "遇到了一点问题", "呜…好像出了一点问题");

    companion object {
        val randomCatalog: List<WhaleMotion> = entries.filter { it.customizable }
        private val byName: Map<String, WhaleMotion> = entries.associateBy { it.name }

        fun findCustomizable(name: String): WhaleMotion? = byName[name]?.takeIf { it.customizable }
    }
}

internal val whaleWhispers: List<String> = listOf(
    "今天的你也很努力呢！",
    "工作再忙，也要记得喝水哦～",
    "有烦心事可以跟我说哦～",
    "点我一下，看看我会做什么动作～",
    "今天想先安排哪件小事？",
)

private val whaleIdleActions = setOf(WhaleMotion.HUM, WhaleMotion.STRETCH, WhaleMotion.TAIL, WhaleMotion.YAWN, WhaleMotion.MIRROR)

internal fun WhaleMotionPrefs.automaticActions(): List<WhaleMotion> = enabledMotions().filter { it in whaleIdleActions }

internal data class WhaleMotionPrefs(
    val orderedIds: List<String> = emptyList(),
    val disabledIds: Set<String> = emptySet(),
) {
    val isCustomized: Boolean
        get() = orderedIds.isNotEmpty() || disabledIds.isNotEmpty()

    fun resolvedMotions(): List<WhaleMotion> {
        val catalog = WhaleMotion.randomCatalog
        if (orderedIds.isEmpty()) return catalog
        val rank = orderedIds.withIndex().associate { (idx, name) -> name to idx }
        return catalog.withIndex().sortedWith(
            compareBy<IndexedValue<WhaleMotion>> { rank[it.value.name] ?: Int.MAX_VALUE }
                .thenBy { it.index },
        ).map { it.value }
    }

    fun isEnabled(motion: WhaleMotion): Boolean = motion.customizable && motion.name !in disabledIds

    fun enabledMotions(): List<WhaleMotion> {
        val ordered = resolvedMotions()
        val active = ordered.filter { it.name !in disabledIds }
        return active.ifEmpty { listOf(ordered.first()) }
    }

    fun withToggled(motion: WhaleMotion): WhaleMotionPrefs? {
        if (!motion.customizable) return this
        val nextDisabled = if (motion.name in disabledIds) {
            disabledIds - motion.name
        } else {
            val remaining = WhaleMotion.randomCatalog.count { it.name != motion.name && it.name !in disabledIds }
            if (remaining <= 0) return null
            disabledIds + motion.name
        }
        return copy(disabledIds = nextDisabled)
    }

    fun withOrder(ordered: List<WhaleMotion>): WhaleMotionPrefs {
        val valid = ordered.filter { it.customizable }.map { it.name }.distinct()
        val defaultOrder = WhaleMotion.randomCatalog.map { it.name }
        return copy(orderedIds = if (valid == defaultOrder) emptyList() else valid)
    }

    fun withAllEnabled(): WhaleMotionPrefs = copy(disabledIds = emptySet())

    fun pickRandom(current: WhaleMotion?, random: Random = Random.Default): WhaleMotion {
        val pool = enabledMotions()
        if (pool.size <= 1) return pool.first()
        val candidates = if (current != null) pool.filterNot { it == current } else pool
        val target = candidates.ifEmpty { pool }
        return target[random.nextInt(target.size)]
    }

    fun toJson(): String = MiniJson.encodeObject(
        buildMap {
            if (orderedIds.isNotEmpty()) put("order", orderedIds)
            if (disabledIds.isNotEmpty()) put("disabled", disabledIds.toList().sorted())
        },
    )

    companion object {
        fun fromJson(raw: String): WhaleMotionPrefs {
            if (raw.isBlank()) return WhaleMotionPrefs()
            return runCatching {
                val obj = MiniJson.parseObject(raw)
                val order = (obj["order"] as? List<*>).orEmpty()
                    .mapNotNull { (it as? String)?.let(WhaleMotion::findCustomizable)?.name }
                    .distinct()
                val disabledRaw = (obj["disabled"] as? List<*>).orEmpty()
                    .mapNotNull { (it as? String)?.let(WhaleMotion::findCustomizable)?.name }
                    .toSet()
                // 防止异常数据把所有动作都禁用
                val disabled = if (disabledRaw.size >= WhaleMotion.randomCatalog.size) emptySet() else disabledRaw
                WhaleMotionPrefs(orderedIds = order, disabledIds = disabled)
            }.getOrDefault(WhaleMotionPrefs())
        }
    }
}

internal fun Snapshot.whaleMotionPrefs(): WhaleMotionPrefs =
    WhaleMotionPrefs.fromJson(option(WHALE_MOTION_PREFS_OPTION))

internal fun SQLiteDatabase.saveWhaleMotionPrefs(prefs: WhaleMotionPrefs) {
    val encoded = prefs.toJson()
    if (encoded == "{}") {
        delete("options", "key = ?", arrayOf(WHALE_MOTION_PREFS_OPTION))
    } else {
        option(WHALE_MOTION_PREFS_OPTION, encoded)
    }
}
