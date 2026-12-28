package com.hourchord.android

import java.net.URLDecoder
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

const val MUSIC_WEB_USER_AGENT =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

private const val MUSIC_ACCOUNT_OPTION_PREFIX = "music.account."
const val MUSIC_DEVICE_KG_MID_OPTION = "music.device.kg_mid"
const val MUSIC_DEVICE_QQ_GUID_OPTION = "music.device.qq_guid"
const val MUSIC_SYNC_ACCOUNTS_ENABLED_OPTION = "sync.music_accounts_reserved"

const val MUSIC_MAINTAIN_VERIFIED_INTERVAL_MS = 3L * 60 * 60 * 1000L
const val MUSIC_MAINTAIN_RETRY_INTERVAL_MS = 30L * 60 * 1000L
const val MUSIC_MEMBERSHIP_TTL_MS = 10L * 60 * 1000L
const val MUSIC_IMPORT_COOLDOWN_MS = 15L * 60 * 1000L
const val MUSIC_RISK_COOLDOWN_MS = 2L * 60 * 1000L

/** 精准错误分级（对齐桌面 failure.rs，绝不把 429/403/超时误判为未登录或盲猜 VIP/版权）。 */
enum class MusicErrorCode(val code: String) {
    NOT_LOGGED_IN("NOT_LOGGED_IN"),
    VIP_REQUIRED("VIP_REQUIRED"),
    COPYRIGHT_RESTRICTED("COPYRIGHT_RESTRICTED"),
    UPSTREAM_REJECTED("UPSTREAM_REJECTED"),
    PERMISSION_DENIED("PERMISSION_DENIED"),
    NETWORK_TIMEOUT("NETWORK_TIMEOUT"),
    NETWORK_ERROR("NETWORK_ERROR"),
    UNAVAILABLE("UNAVAILABLE"),
    SERVICE_ERROR("SERVICE_ERROR"),
    INVALID_RESPONSE("INVALID_RESPONSE"),
    CANCELLED("CANCELLED");

    val isAuthFailure: Boolean get() = this == NOT_LOGGED_IN
    val isRiskControl: Boolean get() = this == UPSTREAM_REJECTED
    val isRightsOrAuthDenied: Boolean
        get() = this in setOf(NOT_LOGGED_IN, VIP_REQUIRED, COPYRIGHT_RESTRICTED, PERMISSION_DENIED)
    val isTransientRecoverable: Boolean
        get() = this in setOf(NETWORK_TIMEOUT, NETWORK_ERROR, SERVICE_ERROR)
}

class MusicApiException(
    val code: MusicErrorCode,
    val userMessage: String,
) : Exception("[${code.code}] $userMessage")

enum class MusicAccountState(val code: String, val label: String) {
    UNCONFIGURED("unconfigured", "未连接"),
    VERIFIED("verified", "已连接"),
    UNVERIFIED("unverified", "已保存·待确认"),
    EXPIRED("expired", "会话已失效"),
    ERROR("error", "验证暂不可用");

    companion object {
        fun fromCode(raw: String): MusicAccountState =
            entries.firstOrNull { it.code == raw } ?: UNCONFIGURED
    }
}

enum class MusicMembership(val code: String, val label: String) {
    UNKNOWN("unknown", "待确认"),
    REGULAR("regular", "普通用户"),
    VIP("vip", "VIP"),
    SVIP("svip", "SVIP");

    companion object {
        fun fromCode(raw: String): MusicMembership =
            entries.firstOrNull { it.code == raw } ?: UNKNOWN
    }
}

enum class MusicCredentialOrigin(val code: String, val label: String) {
    WEBVIEW("webview", "官方登录"),
    QR_LOGIN("qr_login", "扫码登录"),
    QR_TRANSFER("qr_transfer", "桌面扫码导入"),
    MANUAL("manual", "手动 Cookie"),
    SYNC("sync", "设备同步");

    companion object {
        fun fromCode(raw: String): MusicCredentialOrigin =
            entries.firstOrNull { it.code == raw } ?: WEBVIEW
    }
}

/**
 * 持久化于 SQLite options 表的单平台账号元信息（Cookie 始终经 KeyVault AES-256-GCM 加密）。
 * 严禁在日志、异常或 JSON v1 备份中输出明文凭证。
 */
data class MusicAccountRecord(
    val platform: MusicPlatform,
    val encryptedCookie: String = "",
    val revision: String = "",
    val state: MusicAccountState = MusicAccountState.UNCONFIGURED,
    val membership: MusicMembership = MusicMembership.UNKNOWN,
    val membershipCheckedAt: Long = 0L,
    val verifiedAt: Long = 0L,
    val lastCheckedAt: Long = 0L,
    val lastError: String = "",
    val origin: MusicCredentialOrigin = MusicCredentialOrigin.WEBVIEW,
    val importCooldownUntil: Long = 0L,
    val nickname: String = "",
    val accountHint: String = "",
) {
    val configured: Boolean get() = encryptedCookie.isNotBlank() && state != MusicAccountState.UNCONFIGURED
    val needsLogin: Boolean get() = !configured || state == MusicAccountState.EXPIRED

    fun encode(): String {
        if (!configured) return ""
        val map = linkedMapOf<String, Any?>(
            "enc" to encryptedCookie,
            "rev" to revision,
            "state" to state.code,
            "mem" to membership.code,
            "memAt" to membershipCheckedAt,
            "verAt" to verifiedAt,
            "chkAt" to lastCheckedAt,
            "err" to lastError.take(200),
            "origin" to origin.code,
            "cdUntil" to importCooldownUntil,
        )
        if (nickname.isNotBlank()) map["nick"] = nickname.trim().take(64)
        if (accountHint.isNotBlank()) map["hint"] = accountHint.trim().take(64)
        return MiniJson.encodeObject(map)
    }

    override fun toString(): String =
        "MusicAccountRecord(platform=${platform.code}, state=${state.code}, membership=${membership.code}, rev=${revision.take(8)})"

    companion object {
        fun optionKey(platform: MusicPlatform): String = "$MUSIC_ACCOUNT_OPTION_PREFIX${platform.code}"

        fun decode(platform: MusicPlatform, raw: String): MusicAccountRecord {
            val trimmed = raw.trim()
            if (!trimmed.startsWith("{")) return MusicAccountRecord(platform)
            return runCatching {
                val obj = MiniJson.parseObject(trimmed)
                val enc = (obj["enc"] as? String).orEmpty()
                if (enc.isBlank()) return MusicAccountRecord(platform)
                MusicAccountRecord(
                    platform = platform,
                    encryptedCookie = enc,
                    revision = (obj["rev"] as? String).orEmpty().ifBlank { UUID.nameUUIDFromBytes(enc.toByteArray()).toString() },
                    state = MusicAccountState.fromCode((obj["state"] as? String).orEmpty()),
                    membership = MusicMembership.fromCode((obj["mem"] as? String).orEmpty()),
                    membershipCheckedAt = (obj["memAt"] as? Number)?.toLong() ?: 0L,
                    verifiedAt = (obj["verAt"] as? Number)?.toLong() ?: 0L,
                    lastCheckedAt = (obj["chkAt"] as? Number)?.toLong() ?: 0L,
                    lastError = (obj["err"] as? String).orEmpty().take(200),
                    origin = MusicCredentialOrigin.fromCode((obj["origin"] as? String).orEmpty()),
                    importCooldownUntil = (obj["cdUntil"] as? Number)?.toLong() ?: 0L,
                    nickname = (obj["nick"] as? String).orEmpty().trim().take(64),
                    accountHint = (obj["hint"] as? String).orEmpty().trim().take(64),
                )
            }.getOrDefault(MusicAccountRecord(platform))
        }
    }
}

fun Snapshot.musicAccount(platform: MusicPlatform): MusicAccountRecord =
    MusicAccountRecord.decode(platform, option(MusicAccountRecord.optionKey(platform)))

fun Snapshot.allMusicAccounts(): Map<MusicPlatform, MusicAccountRecord> =
    MusicPlatform.entries.associateWith { musicAccount(it) }

/** 账号维护与反风控核心策略纯函数（1:1 对齐第 7.7.2 节与桌面端 session/membership 逻辑）。 */
object MusicAccountPolicy {
    val QQ_AUXILIARY_FIELDS: Set<String> = setOf(
        "wxopenid",
        "wxrefresh_token",
        "wxunionid",
        "psrf_qqopenid",
        "psrf_qqaccess_token",
        "psrf_qqrefresh_token",
        "psrf_qqunionid",
        "p_skey",
        "p_uin",
        "skey",
        "euin",
    )

    private val QQ_WX_ONLY_FIELDS = setOf("wxuin", "wxopenid", "wxrefresh_token", "wxunionid")
    private val QQ_CONNECT_ONLY_FIELDS = setOf("psrf_qqopenid", "psrf_qqaccess_token", "psrf_qqrefresh_token", "psrf_qqunionid", "p_skey", "p_uin", "skey")
    private val QQ_SHARED_AUX_FIELDS = setOf("euin")

    /** 解析 `k=v; k2=v2` 形式 Cookie，保留最后出现的同名字段。 */
    fun parseCookieFields(cookie: String): LinkedHashMap<String, String> {
        val out = LinkedHashMap<String, String>()
        cookie.split(';').forEach { part ->
            val trimmed = part.trim()
            val eq = trimmed.indexOf('=')
            if (eq > 0) {
                val key = trimmed.substring(0, eq).trim()
                val value = trimmed.substring(eq + 1).trim()
                if (key.isNotEmpty()) out[key] = value
            }
        }
        return out
    }

    /** 校验并归一化网易云 Cookie（仅允许合法 ASCII，支持裸 MUSIC_U 或完整分号串，拦截纯数字/重复）。 */
    fun normalizeNeteaseCookie(raw: String): Result<String> = runCatching {
        val cookie = raw.trim()
        if (cookie.isEmpty()) throw MusicApiException(MusicErrorCode.NOT_LOGGED_IN, "Cookie 不能为空")
        if (cookie.length > 16384 || cookie.any { it.code !in 32..126 }) {
            throw MusicApiException(MusicErrorCode.NOT_LOGGED_IN, "网易云 Cookie 包含非法字符")
        }
        val bareToken = cookie.trimEnd('=')
        if (!cookie.startsWith("MUSIC_U=") && !bareToken.contains('=') && !cookie.contains(';')) {
            if (bareToken.isEmpty() ||
                !bareToken.all { it.isLetterOrDigit() || it in "-_.%+/" } ||
                bareToken.all(Char::isDigit)
            ) {
                throw MusicApiException(MusicErrorCode.NOT_LOGGED_IN, "网易云 MUSIC_U 凭证无效")
            }
            return@runCatching "MUSIC_U=$cookie"
        }
        var musicU: String? = null
        val kept = LinkedHashMap<String, String>()
        for (pair in cookie.split(';').map(String::trim).filter(String::isNotEmpty)) {
            val eq = pair.indexOf('=')
            if (eq <= 0) throw MusicApiException(MusicErrorCode.NOT_LOGGED_IN, "网易云 Cookie 格式无效")
            val name = pair.substring(0, eq)
            val value = pair.substring(eq + 1)
            if (!name.all { it.isLetterOrDigit() || it == '_' || it == '-' } || value.isEmpty()) {
                throw MusicApiException(MusicErrorCode.NOT_LOGGED_IN, "网易云 Cookie 字段无效")
            }
            if (name == "MUSIC_U") {
                if (musicU != null || value.length < 8 || value.all(Char::isDigit)) {
                    throw MusicApiException(MusicErrorCode.NOT_LOGGED_IN, "网易云 MUSIC_U 凭证无效或重复")
                }
                musicU = value
                kept["MUSIC_U"] = value
            } else if (name == "__csrf" || name == "_csrf") {
                kept["__csrf"] = value
            }
        }
        if (musicU == null) {
            throw MusicApiException(MusicErrorCode.NOT_LOGGED_IN, "缺少有效的 MUSIC_U 凭证")
        }
        kept.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    /** 解析酷狗 Cookie 关键字段（支持百分号编码的 KuGoo 内嵌查询串，末位重复项胜出）。 */
    fun parseKugouFields(cookie: String): LinkedHashMap<String, String> {
        val out = LinkedHashMap<String, String>()
        cookie.split(';').map(String::trim).forEach { pair ->
            val eq = pair.indexOf('=')
            if (eq > 0) {
                val k = pair.substring(0, eq).trim()
                val v = pair.substring(eq + 1).trim()
                if (k in setOf("KuGoo", "kg_mid", "kg_dfid")) {
                    out[k] = v
                }
            }
        }
        val rawKuGoo = out["KuGoo"].orEmpty()
        if (rawKuGoo.isNotEmpty()) {
            val decoded = runCatching { URLDecoder.decode(rawKuGoo, "UTF-8") }.getOrDefault(rawKuGoo)
            decoded.split('&').forEach { pair ->
                val eq = pair.indexOf('=')
                if (eq > 0) {
                    val k = pair.substring(0, eq)
                    val v = pair.substring(eq + 1)
                    if (k in setOf("KugooID", "t", "a_id", "ct")) {
                        out[k] = v
                    }
                }
            }
        }
        return out
    }

    /** 校验并提取酷狗最小会话 Cookie（严格要求非 0 数字 KugooID + 非空 t）。 */
    fun normalizeKugouCookie(raw: String): Result<String> = runCatching {
        val cookie = raw.trim()
        if (cookie.isEmpty() || cookie.length > 16384 || cookie.any { it.code !in 32..126 }) {
            throw MusicApiException(MusicErrorCode.NOT_LOGGED_IN, "酷狗 Cookie 无效，请重新登录")
        }
        val fields = parseKugouFields(cookie)
        val uid = fields["KugooID"].orEmpty()
        val token = fields["t"].orEmpty()
        if (uid.isEmpty() || uid == "0" || !uid.all(Char::isDigit) || token.isEmpty()) {
            throw MusicApiException(MusicErrorCode.NOT_LOGGED_IN, "酷狗登录凭证不完整（需含有效 KugooID 与 t）")
        }
        val minimal = LinkedHashMap<String, String>()
        val rawKuGoo = fields["KuGoo"]
        if (!rawKuGoo.isNullOrBlank()) {
            minimal["KuGoo"] = rawKuGoo
        } else {
            minimal["KuGoo"] = "KugooID=$uid&t=$token"
        }
        fields["kg_mid"]?.takeIf(String::isNotBlank)?.let { minimal["kg_mid"] = it }
        fields["kg_dfid"]?.takeIf(String::isNotBlank)?.let { minimal["kg_dfid"] = it }
        minimal.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    /** QQ 音乐解析与校验结构（严格禁止混用 QQ 与微信两套会话）。 */
    data class QqCredentials(
        val uin: String,
        val key: String,
        val loginType: String, // tmeLoginType: "1" = 微信, "2" = QQ
        val cookie: String,
        val euin: String = "",
        val pSkey: String = "",
        val skey: String = "",
    ) {
        val webLoginType: String get() = if (loginType == "1") "2" else "1" // y.qq.com login_type: "1" = QQ, "2" = 微信
        val loginMethodLabel: String get() = if (loginType == "1") "微信登录" else "QQ 登录"

        fun maskedUin(): String = when {
            uin.length <= 4 -> uin
            uin.length <= 6 -> uin.take(2) + "***" + uin.takeLast(1)
            else -> uin.take(3) + "***" + uin.takeLast(2)
        }

        fun accountHint(): String = "$loginMethodLabel · ${maskedUin()}"

        fun keyKindTag(): String = when {
            key.startsWith("Q_H_L") -> "QHL"
            key.startsWith("W_X") -> "WX"
            else -> "OTHER"
        }

        fun gtk(): Long = hash33Gtk(key)

        /** 传统 `c.y.qq.com` CGI 优先基于 `p_skey` / `skey` 计算 `g_tk`，缺省时回退主密钥。 */
        fun cgiGtk(): Long = hash33Gtk(pSkey.ifEmpty { skey }.ifEmpty { key })

        private fun hash33Gtk(material: String): Long {
            var hash = 5381L
            for (b in material.toByteArray(Charsets.UTF_8)) {
                hash = ((hash * 33L) + (b.toInt() and 0xFF)) and 0xFFFFFFFFL
            }
            return hash and 0x7FFFFFFFL
        }

        override fun toString(): String =
            "QqCredentials(loginType=$loginType, uin=${maskedUin()}, keyKind=${keyKindTag()}, hasEuin=${euin.isNotEmpty()}, hasPskey=${pSkey.isNotEmpty()})"
    }

    /**
     * 从官方无痕 WebView 合并 Cookie 中按当前登录方式精准提取 QQ 或微信单通道会话（对齐桌面 qqmusic_login.rs）：
     * - y.qq.com Cookie 中 `login_type=2` 表示微信（对应 `tmeLoginType=1`），`login_type=1` 表示 QQ（对应 `tmeLoginType=2`）。
     * - 当浏览器同时存在历史 `qq.com` `uin` 与 `y.qq.com` `wxuin` 时，仅取当前登录通道字段避免互相污染。
     */
    fun extractQqWebLoginCookie(raw: String): Result<String> = runCatching {
        val fields = parseCookieFields(raw)
        if (fields.isEmpty()) throw MusicApiException(MusicErrorCode.NOT_LOGGED_IN, "缺少 QQ 音乐登录 Cookie")
        val qmKey = fields["qm_keyst"]?.takeIf(String::isNotBlank)
        val qqKey = fields["qqmusic_key"]?.takeIf(String::isNotBlank)
        val musicKey = fields["musickey"]?.takeIf(String::isNotBlank)
        val webLoginType = fields["login_type"]?.trim()
        val isWx = when {
            webLoginType == "2" -> true
            webLoginType == "1" -> false
            qmKey?.startsWith("W_X") == true || qqKey?.startsWith("W_X") == true -> true
            qmKey?.startsWith("Q_H_L") == true || qqKey?.startsWith("Q_H_L") == true -> false
            !fields["wxuin"].isNullOrBlank() && fields["uin"].isNullOrBlank() -> true
            else -> false
        }
        val uid = if (isWx) {
            fields["wxuin"]?.takeIf(String::isNotBlank) ?: fields["uin"]?.takeIf(String::isNotBlank)
        } else {
            fields["uin"]?.takeIf(String::isNotBlank) ?: fields["musicid"]?.takeIf(String::isNotBlank)
        } ?: throw MusicApiException(MusicErrorCode.NOT_LOGGED_IN, "缺少 QQ 音乐 uin / wxuin 标识")
        val key = if (isWx) {
            qmKey ?: qqKey ?: musicKey
        } else {
            qqKey ?: qmKey ?: musicKey
        } ?: throw MusicApiException(MusicErrorCode.NOT_LOGGED_IN, "缺少 qqmusic_key / qm_keyst 凭证")
        val selected = LinkedHashMap<String, String>()
        if (isWx) {
            selected["wxuin"] = uid
            selected["uin"] = uid
        } else {
            selected["uin"] = uid
        }
        selected["qqmusic_key"] = key
        selected["qm_keyst"] = key
        selected["tmeLoginType"] = if (isWx) "1" else "2"
        selected["login_type"] = if (isWx) "2" else "1"
        val allowedAux = if (isWx) QQ_WX_ONLY_FIELDS + QQ_SHARED_AUX_FIELDS else QQ_CONNECT_ONLY_FIELDS + QQ_SHARED_AUX_FIELDS
        for (aux in QQ_AUXILIARY_FIELDS) {
            if (aux in allowedAux) {
                fields[aux]?.takeIf(String::isNotBlank)?.let { selected[aux] = it }
            }
        }
        val candidate = selected.entries.joinToString("; ") { "${it.key}=${it.value}" }
        parseQqCredentials(candidate).getOrThrow().cookie
    }

    fun parseQqCredentials(raw: String): Result<QqCredentials> = runCatching {
        val cookie = raw.trim()
        if (cookie.isEmpty() || cookie.length > 16384 || cookie.any { it.code !in 32..126 }) {
            throw MusicApiException(MusicErrorCode.NOT_LOGGED_IN, "QQ 音乐 Cookie 无效，请重新登录")
        }
        val fields = LinkedHashMap<String, String>()
        for (pair in cookie.split(';').map(String::trim).filter(String::isNotEmpty)) {
            val eq = pair.indexOf('=')
            if (eq <= 0) throw MusicApiException(MusicErrorCode.NOT_LOGGED_IN, "QQ 音乐 Cookie 格式无效")
            val name = pair.substring(0, eq)
            val value = pair.substring(eq + 1)
            if (!name.all { it.isLetterOrDigit() || it == '_' || it == '-' } || value.any(Char::isWhitespace)) {
                throw MusicApiException(MusicErrorCode.NOT_LOGGED_IN, "QQ 音乐 Cookie 字段包含无效字符")
            }
            fields[name] = value
        }
        fun normUin(v: String): String = v.removePrefix("o").trimStart('0')

        val identity = fields["uin"] ?: fields["wxuin"] ?: fields["musicid"]
            ?: throw MusicApiException(MusicErrorCode.NOT_LOGGED_IN, "缺少 QQ 音乐 uin / wxuin 标识")
        val uin = normUin(identity)
        if (uin.isEmpty() || uin.length > 20 || !uin.all(Char::isDigit)) {
            throw MusicApiException(MusicErrorCode.NOT_LOGGED_IN, "QQ 音乐账号标识无效")
        }
        for (k in listOf("uin", "wxuin", "musicid")) {
            fields[k]?.let { other ->
                if (normUin(other) != uin) {
                    throw MusicApiException(MusicErrorCode.NOT_LOGGED_IN, "QQ 音乐 Cookie 中存在冲突的账号标识")
                }
            }
        }
        val key = fields["qqmusic_key"] ?: fields["qm_keyst"] ?: fields["musickey"]
            ?: throw MusicApiException(MusicErrorCode.NOT_LOGGED_IN, "缺少 qqmusic_key / qm_keyst 凭证")
        if (key.length < 8 || key.all(Char::isDigit)) {
            throw MusicApiException(MusicErrorCode.NOT_LOGGED_IN, "QQ 音乐登录密钥格式无效")
        }
        for (k in listOf("qqmusic_key", "qm_keyst", "musickey")) {
            val other = fields[k]
            if (other != null && other != key) {
                throw MusicApiException(MusicErrorCode.NOT_LOGGED_IN, "QQ 音乐密钥字段不一致")
            }
        }
        val hasWxOauth = listOf("wxopenid", "wxrefresh_token", "wxunionid").any { !fields[it].isNullOrBlank() }
        val hasQqOauth = QQ_CONNECT_ONLY_FIELDS.any { !fields[it].isNullOrBlank() }
        val explicitTme = fields["tmeLoginType"]
        val explicitWeb = fields["login_type"]
        val baseLoginType = when {
            explicitTme != null -> when (explicitTme) {
                "1", "2" -> explicitTme
                else -> throw MusicApiException(MusicErrorCode.NOT_LOGGED_IN, "QQ 音乐登录方式标记无效")
            }
            // 注意：y.qq.com 原生 login_type 与 tmeLoginType 语义相反（login_type=1 为 QQ -> tmeLoginType=2；login_type=2 为微信 -> tmeLoginType=1）
            explicitWeb != null -> when (explicitWeb) {
                "1" -> "2"
                "2" -> "1"
                else -> throw MusicApiException(MusicErrorCode.NOT_LOGGED_IN, "QQ 音乐登录方式标记无效")
            }
            key.startsWith("W_X") || hasWxOauth || (fields.containsKey("wxuin") && !key.startsWith("Q_H_L")) -> "1"
            else -> "2"
        }
        // 安全自愈：纠正旧版 Android 将 y.qq.com login_type 原样存为 tmeLoginType 导致的反转凭据
        val loginType = when {
            baseLoginType == "1" && key.startsWith("Q_H_L") && !hasWxOauth -> "2"
            baseLoginType == "2" && key.startsWith("W_X") && !hasQqOauth -> "1"
            else -> baseLoginType
        }
        val webType = if (loginType == "1") "2" else "1"

        // 仅提取当前登录方式对应的最小安全字段集，同时写入 qqmusic_key/qm_keyst 与 tmeLoginType/login_type 兼顾 u.y.qq.com 与 c.y.qq.com
        val minimal = LinkedHashMap<String, String>()
        if (loginType == "1") {
            minimal["wxuin"] = uin
            minimal["uin"] = uin
        } else {
            minimal["uin"] = uin
        }
        minimal["qqmusic_key"] = key
        minimal["qm_keyst"] = key
        minimal["tmeLoginType"] = loginType
        minimal["login_type"] = webType
        val allowedAux = if (loginType == "1") QQ_WX_ONLY_FIELDS + QQ_SHARED_AUX_FIELDS else QQ_CONNECT_ONLY_FIELDS + QQ_SHARED_AUX_FIELDS
        for (aux in QQ_AUXILIARY_FIELDS) {
            if (aux in allowedAux) {
                val value = fields[aux]?.takeIf(String::isNotBlank) ?: continue
                if (aux == "p_uin" && normUin(value) != uin) continue
                minimal[aux] = value
            }
        }
        val normalized = minimal.entries.joinToString("; ") { "${it.key}=${it.value}" }
        QqCredentials(
            uin = uin,
            key = key,
            loginType = loginType,
            cookie = normalized,
            euin = minimal["euin"].orEmpty(),
            pSkey = minimal["p_skey"].orEmpty(),
            skey = minimal["skey"].orEmpty(),
        )
    }

    fun normalizeCookie(platform: MusicPlatform, raw: String): Result<String> = when (platform) {
        MusicPlatform.NETEASE -> normalizeNeteaseCookie(raw)
        MusicPlatform.KUGOU -> normalizeKugouCookie(raw)
        MusicPlatform.QQMUSIC -> parseQqCredentials(raw).map { it.cookie }
    }

    /**
     * 安全合并服务端返回的 `Set-Cookie`（1:1 对齐桌面端 session.rs）：
     * 仅接受白名单域名与白名单字段，拦截 `Max-Age<=0`、已过期 `Expires`、空值、控制字符和恶意子域。
     */
    fun mergeSetCookies(
        original: String,
        setCookieHeaders: List<String>,
        allowedDomains: Set<String>,
        allowedNames: Set<String>,
        nowSeconds: Long = System.currentTimeMillis() / 1000L,
        originHost: String? = null,
    ): String {
        val values = parseCookieFields(original)
        for (raw in setCookieHeaders) {
            val parsed = parseSingleSetCookie(raw) ?: continue
            if (parsed.name !in allowedNames) continue
            val domain = parsed.domain.trim().trimStart('.').lowercase(Locale.ROOT)
            if (domain.isEmpty()) {
                if (originHost !in allowedDomains) continue
            } else if (domain !in allowedDomains ||
                (originHost != null && originHost != domain && !originHost.endsWith(".$domain"))
            ) continue
            if (parsed.maxAgeSeconds != null && parsed.maxAgeSeconds <= 0L) continue
            if (parsed.expiresEpochSeconds != null && parsed.expiresEpochSeconds <= nowSeconds) continue
            if (parsed.value.isEmpty() || parsed.value.length > 16384 ||
                parsed.value.any { it.code !in 33..126 || it == ';' }
            ) continue
            values[parsed.name] = parsed.value
        }
        return values.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    internal data class ParsedSetCookie(
        val name: String,
        val value: String,
        val domain: String,
        val maxAgeSeconds: Long?,
        val expiresEpochSeconds: Long?,
    )

    internal fun parseSingleSetCookie(raw: String): ParsedSetCookie? {
        val parts = raw.split(';')
        val first = parts.firstOrNull()?.trim().orEmpty()
        val eq = first.indexOf('=')
        if (eq <= 0) return null
        val name = first.substring(0, eq).trim()
        val value = first.substring(eq + 1).trim()
        var domain = ""
        var maxAge: Long? = null
        var expires: Long? = null
        for (i in 1 until parts.size) {
            val attr = parts[i].trim()
            val aEq = attr.indexOf('=')
            if (aEq <= 0) continue
            val ak = attr.substring(0, aEq).trim().lowercase(Locale.ROOT)
            val av = attr.substring(aEq + 1).trim()
            when (ak) {
                "domain" -> domain = av
                "max-age" -> maxAge = av.toLongOrNull()
                "expires" -> expires = parseHttpDateSeconds(av)
            }
        }
        return ParsedSetCookie(name, value, domain, maxAge, expires)
    }

    private fun parseHttpDateSeconds(raw: String): Long? = runCatching {
        ZonedDateTime.parse(raw, DateTimeFormatter.RFC_1123_DATE_TIME).toEpochSecond()
    }.getOrNull()

    /** 前台惰性保活判断：已验证 3 小时校验、临时失败 30 分钟重试、明确失效立即熔断、导入冷却期内静默等待。 */
    fun shouldRunBackgroundMaintain(record: MusicAccountRecord, nowMs: Long): Boolean {
        if (!record.configured) return false
        if (record.state == MusicAccountState.EXPIRED) return false
        if (record.importCooldownUntil > nowMs) return false
        val interval = when (record.state) {
            MusicAccountState.VERIFIED -> if (record.lastError.isEmpty()) {
                MUSIC_MAINTAIN_VERIFIED_INTERVAL_MS
            } else MUSIC_MAINTAIN_RETRY_INTERVAL_MS
            MusicAccountState.UNVERIFIED, MusicAccountState.ERROR -> MUSIC_MAINTAIN_RETRY_INTERVAL_MS
            MusicAccountState.UNCONFIGURED, MusicAccountState.EXPIRED -> return false
        }
        return (nowMs - record.lastCheckedAt) >= interval
    }

    /** 会员等级缓存是否仍在 10 分钟 TTL 内且账号已验证。 */
    fun isMembershipFresh(record: MusicAccountRecord, nowMs: Long): Boolean {
        if (record.state != MusicAccountState.VERIFIED) return false
        if (record.membership == MusicMembership.UNKNOWN) return false
        return (nowMs - record.membershipCheckedAt) < MUSIC_MEMBERSHIP_TTL_MS
    }

    /** 仅当原 revision 仍与数据库一致时允许后台保活写回，避免覆盖用户刚刚重新登录的新凭证。 */
    fun canCommitBackgroundUpdate(current: MusicAccountRecord, expected: MusicAccountRecord): Boolean =
        current.configured && current.revision.isNotEmpty() && current == expected
}

/**
 * 反风控 2 分钟冷却守卫 + 全局账号代际号（accountEpoch）：
 * - 连续 2 次命中风控码（405/429/20028/30020）进入 2 分钟冷却窗；
 * - 账号变动时自增对应平台 epoch，令旧 URL 缓存失效而不粗暴打断正在播放的歌曲。
 */
internal object MusicRiskControlGuard {
    private data class RiskBucket(val strikes: Int = 0, val cooldownUntilMs: Long = 0L)

    private val buckets = ConcurrentHashMap<MusicPlatform, RiskBucket>()
    private val epochs = ConcurrentHashMap<MusicPlatform, AtomicLong>()

    fun epochFor(platform: MusicPlatform): Long =
        epochs.computeIfAbsent(platform) { AtomicLong(1L) }.get()

    fun bumpEpoch(platform: MusicPlatform): Long {
        buckets.remove(platform)
        return epochs.computeIfAbsent(platform) { AtomicLong(1L) }.incrementAndGet()
    }

    fun checkCooldown(platform: MusicPlatform, nowMs: Long = System.currentTimeMillis()): Long {
        val bucket = buckets[platform] ?: return 0L
        return (bucket.cooldownUntilMs - nowMs).coerceAtLeast(0L)
    }

    fun recordRiskHit(platform: MusicPlatform, nowMs: Long = System.currentTimeMillis()) {
        buckets.compute(platform) { _, old ->
            val nextStrikes = (old?.strikes ?: 0) + 1
            if (nextStrikes >= 2) {
                RiskBucket(strikes = 0, cooldownUntilMs = nowMs + MUSIC_RISK_COOLDOWN_MS)
            } else {
                RiskBucket(strikes = nextStrikes, cooldownUntilMs = old?.cooldownUntilMs ?: 0L)
            }
        }
    }

    fun recordSuccess(platform: MusicPlatform) {
        buckets.remove(platform)
    }

    fun resetAll() {
        buckets.clear()
    }
}

/**
 * 加密账号仓库门面（基于既有 SQLite options + Android Keystore `KeyVault` 加密，零表结构变更）。
 */
internal object MusicAccountVault {
    fun decryptCookie(record: MusicAccountRecord): String {
        if (!record.configured) return ""
        return runCatching { KeyVault.decrypt(record.encryptedCookie) }.getOrDefault("")
    }

    fun encryptRecord(
        platform: MusicPlatform,
        normalizedCookie: String,
        state: MusicAccountState,
        origin: MusicCredentialOrigin,
        membership: MusicMembership = MusicMembership.UNKNOWN,
        lastError: String = "",
        nowMs: Long = System.currentTimeMillis(),
        importCooldownMs: Long = 0L,
        nickname: String = "",
        accountHint: String = "",
    ): MusicAccountRecord {
        val encrypted = KeyVault.encrypt(normalizedCookie)
        return MusicAccountRecord(
            platform = platform,
            encryptedCookie = encrypted,
            revision = UUID.randomUUID().toString(),
            state = state,
            membership = membership,
            membershipCheckedAt = if (membership != MusicMembership.UNKNOWN) nowMs else 0L,
            verifiedAt = if (state == MusicAccountState.VERIFIED) nowMs else 0L,
            lastCheckedAt = nowMs,
            lastError = lastError.take(200),
            origin = origin,
            importCooldownUntil = if (importCooldownMs > 0L) nowMs + importCooldownMs else 0L,
            nickname = nickname.trim().take(64),
            accountHint = accountHint.trim().take(64),
        )
    }

    /** 持久化并获取稳定的本机酷狗 mid（32 位小写 hex）。 */
    suspend fun stableKugouMid(store: Store): String {
        val existing = store.state.value?.option(MUSIC_DEVICE_KG_MID_OPTION).orEmpty()
        if (existing.length == 32 && existing.all { it in '0'..'9' || it in 'a'..'f' }) return existing
        val generated = UUID.randomUUID().toString().replace("-", "").lowercase(Locale.ROOT)
        store.write { option(MUSIC_DEVICE_KG_MID_OPTION, generated) }
        return generated
    }

    /** 持久化并获取稳定的本机 QQ 音乐 guid（10 位纯数字）。 */
    suspend fun stableQqGuid(store: Store): String {
        val existing = store.state.value?.option(MUSIC_DEVICE_QQ_GUID_OPTION).orEmpty()
        if (existing.length in 8..12 && existing.all(Char::isDigit)) return existing
        val raw = kotlin.math.abs(UUID.randomUUID().leastSignificantBits) % 9_000_000_000L + 1_000_000_000L
        val generated = raw.toString()
        store.write { option(MUSIC_DEVICE_QQ_GUID_OPTION, generated) }
        return generated
    }
}
