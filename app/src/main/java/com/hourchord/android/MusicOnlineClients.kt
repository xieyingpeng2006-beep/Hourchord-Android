package com.hourchord.android

import android.util.LruCache
import java.io.IOException
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.util.Base64
import java.util.Locale
import java.util.TreeMap
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

private const val KUGOU_WEB_SIGNING_SALT = "NVPh5oo715z5DIWAeQlhMDsWXXQV4hwt"
private const val KUGOU_JSONP = "callback123"

// 仅用于音乐平台的文本接口，音频流和封面各自走独立通道。
internal fun ResponseBody.readMusicMetadata(limit: Long = 16L * 1024 * 1024): String = use {
    if (contentLength() > limit || source().request(limit + 1)) {
        throw MusicApiException(MusicErrorCode.SERVICE_ERROR, "音乐平台返回的资料过大，请稍后重试")
    }
    string()
}
private const val PLAY_URL_CACHE_TTL_MS = 60_000L
private const val PLAY_URL_CACHE_MAX = 64

internal data class AccountVerifyOutcome(
    val normalizedCookie: String,
    val membership: MusicMembership,
    val nickname: String = "",
    val accountHint: String = "",
)

internal data class OnlineSearchBundle(
    val songs: List<OnlineMusicTrack>,
    val artists: List<OnlineArtist> = emptyList(),
    val playlists: List<OnlinePlaylist> = emptyList(),
    val notice: String = "",
)

internal data class QqRouteProbe(
    val route: String,
    val status: String,
    val total: Int,
    val nonEmpty: Int,
)

internal data class QqPlaylistSyncDiagnostic(
    val timestampMs: Long,
    val loginMethod: String,
    val maskedUin: String,
    val keyKind: String,
    val hasEuin: Boolean,
    val hasPskey: Boolean,
    val probes: List<QqRouteProbe>,
) {
    fun formatSummary(): String = buildString {
        append("账号: ").append(maskedUin).append(" · ").append(loginMethod)
        append(" (key=").append(keyKind)
        append(", euin=").append(if (hasEuin) "Y" else "N")
        append(", pskey=").append(if (hasPskey) "Y" else "N").append(')')
        for (probe in probes) {
            append('\n').append(probe.route).append(": ")
                .append(probe.status).append(" (总数=").append(probe.total)
                .append(", 非空=").append(probe.nonEmpty).append(')')
        }
    }
}

internal data class NeteaseQrSession(
    val unikey: String,
    val qrUrl: String,
)

internal sealed interface NeteaseQrPollResult {
    data object Waiting : NeteaseQrPollResult
    data object ScannedConfirming : NeteaseQrPollResult
    data object Expired : NeteaseQrPollResult
    data object MissingSession : NeteaseQrPollResult
    data class Authorized(val normalizedCookie: String) : NeteaseQrPollResult
}

/**
 * 三平台在线音乐协议纯解析与签名工具（1:1 对齐 Windows 版 Rust 后端，纯 JVM 可单测）。
 */
internal object MusicOnlineProtocol {
    fun parseNeteaseQrPoll(root: JSONObject, setCookies: List<String>): NeteaseQrPollResult =
        when (val code = root.optInt("code", -1)) {
            800 -> NeteaseQrPollResult.Expired
            801 -> NeteaseQrPollResult.Waiting
            802 -> NeteaseQrPollResult.ScannedConfirming
            803 -> {
                val merged = MusicAccountPolicy.mergeSetCookies(
                    original = "",
                    setCookieHeaders = setCookies,
                    allowedDomains = setOf("music.163.com", "163.com"),
                    allowedNames = setOf("MUSIC_U", "__csrf"),
                    originHost = "music.163.com",
                )
                val normalized = MusicAccountPolicy.normalizeNeteaseCookie(merged).getOrNull()
                if (normalized == null) NeteaseQrPollResult.MissingSession
                else NeteaseQrPollResult.Authorized(normalized)
            }
            else -> throw MusicApiException(
                MusicErrorCode.INVALID_RESPONSE,
                if (code < 0) "网易云返回的扫码状态无法识别" else "网易云扫码状态异常（$code）",
            )
        }

    fun md5Hex(input: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun md5Bytes(input: String): ByteArray =
        MessageDigest.getInstance("MD5").digest(input.toByteArray(Charsets.UTF_8))

    /** 酷狗 Web 请求签名（TreeMap 升序拼接 + 公共盐）。 */
    fun signKugouParams(params: Map<String, String>, body: String = ""): String {
        val sorted = TreeMap(params)
        val joined = sorted.entries.joinToString("") { "${it.key}=${it.value}" }
        return md5Hex("$KUGOU_WEB_SIGNING_SALT$joined$body$KUGOU_WEB_SIGNING_SALT")
    }

    /** QQ 音乐历史 zzb 签名（仅在无签 musicu 受限时有界重试 1 次）。 */
    fun qqLegacyZzbSign(body: String): String {
        val digest = md5Bytes(body)
        val hex = digest.joinToString("") { "%02x".format(it) }
        val headIdx = intArrayOf(21, 4, 9, 26, 16, 20, 27, 30)
        val tailIdx = intArrayOf(18, 11, 3, 2, 1, 7, 6, 25)
        val head = buildString { headIdx.forEach { append(hex[it]) } }
        val tail = buildString { tailIdx.forEach { append(hex[it]) } }
        val mask = intArrayOf(212, 45, 80, 68, 195, 163, 163, 203, 157, 220, 254, 91, 204, 79, 104, 6)
        val mixed = ByteArray(16) { i -> ((digest[i].toInt() and 0xFF) xor mask[i]).toByte() }
        val middle = Base64.getEncoder().encodeToString(mixed).filter { it != '+' && it != '/' && it != '=' }
        return "zzb$head$middle$tail".lowercase(Locale.ROOT)
    }

    /** 网易云单次播放接口临时附带 os=pc（绝不修改库内原 Cookie）。 */
    fun neteasePlaybackCookieHeader(savedCookie: String): String {
        if (savedCookie.isBlank()) return ""
        val kept = savedCookie.split(';')
            .map(String::trim)
            .filter(String::isNotEmpty)
            .filterNot { field ->
                val eq = field.indexOf('=')
                eq > 0 && field.substring(0, eq).trim().equals("os", ignoreCase = true)
            }
        return (kept + "os=pc").joinToString("; ")
    }

    /** 歌手名匹配规则（对齐 Windows netease/artist.rs：允许拉丁艺名前缀如 G.E.M.邓紫棋，排除粉丝后缀账号）。 */
    fun matchesArtistName(name: String, query: String): Boolean {
        val n = name.trim().lowercase(Locale.ROOT)
        val q = query.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) return false
        if (n == q) return true
        if (n.endsWith(q)) {
            val prefix = n.removeSuffix(q)
            if (prefix.isNotEmpty() &&
                prefix.any { it in 'a'..'z' } &&
                prefix.all { it in 'a'..'z' || it in '0'..'9' || it in " .·_-" }
            ) return true
        }
        return false
    }

    fun cleanHtmlEntities(text: String): String = text
        .replace("<em>", "")
        .replace("</em>", "")
        .replace("&amp;", "&")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
        .replace("&#39;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace(Regex("&#(\\d+);")) { m ->
            m.groupValues[1].toIntOrNull()?.toChar()?.toString() ?: m.value
        }
        .replace(Regex("&#x([0-9a-fA-F]+);")) { m ->
            m.groupValues[1].toIntOrNull(16)?.toChar()?.toString() ?: m.value
        }

    // ---- 会员等级精准解析（未知绝不猜成普通会员，对齐 membership.rs） ----

    fun parseNeteaseMembership(root: JSONObject): MusicMembership {
        val profile = root.optJSONObject("profile") ?: return MusicMembership.UNKNOWN
        if (!profile.has("vipType") || profile.isNull("vipType")) return MusicMembership.UNKNOWN
        val vipType = profile.optInt("vipType", -1)
        return when {
            vipType < 0 -> MusicMembership.UNKNOWN
            vipType == 0 -> MusicMembership.REGULAR
            else -> MusicMembership.VIP
        }
    }

    fun parseKugouMembership(root: JSONObject): MusicMembership {
        if (root.optInt("errno", -1) != 0 || root.optInt("error_code", -1) != 0) {
            return MusicMembership.UNKNOWN
        }
        if (!root.has("role") || root.isNull("role")) return MusicMembership.UNKNOWN
        return when (root.optInt("role", -1)) {
            0 -> MusicMembership.REGULAR
            1, 2, 11, 13 -> MusicMembership.VIP
            else -> MusicMembership.UNKNOWN
        }
    }

    fun parseQqMembership(infoObj: JSONObject?): MusicMembership {
        if (infoObj == null) return MusicMembership.UNKNOWN
        if (infoObj.optInt("HugeVip", 0) == 1) return MusicMembership.SVIP
        val keys = listOf("iVipFlag", "iSuperVip", "ieight", "itwelve")
        val vals = keys.map { k -> if (infoObj.has(k) && !infoObj.isNull(k)) infoObj.optInt(k, -1) else null }
        if (vals.any { it != null && it > 0 }) return MusicMembership.VIP
        if (vals.all { it == 0 }) return MusicMembership.REGULAR
        return MusicMembership.UNKNOWN
    }

    // ---- 网易云响应解析 ----

    fun checkNeteaseCode(root: JSONObject) {
        if (!root.has("code")) throw MusicApiException(MusicErrorCode.INVALID_RESPONSE, "网易云响应缺少状态码")
        when (val code = root.optInt("code", -1)) {
            200 -> Unit
            301, 302, 401 -> throw MusicApiException(MusicErrorCode.NOT_LOGGED_IN, "网易云账号未登录或已过期，请重新登录")
            403 -> throw MusicApiException(MusicErrorCode.PERMISSION_DENIED, "网易云拒绝访问，请检查账号权限")
            404 -> throw MusicApiException(MusicErrorCode.UNAVAILABLE, "网易云内容不可用")
            405, 429 -> throw MusicApiException(MusicErrorCode.UPSTREAM_REJECTED, "网易云服务暂时限流（code $code），请稍后重试")
            else -> throw MusicApiException(MusicErrorCode.SERVICE_ERROR, "网易云服务返回错误（code $code）")
        }
    }

    private fun coverFields(row: JSONObject?, vararg names: String): List<String> =
        names.mapNotNull { field -> row?.optString(field, "")?.takeIf(String::isNotBlank) }

    private fun coverCandidates(vararg groups: List<String>): List<String> =
        groups.asSequence().flatten().map { OnlineImageCache.sanitizeImageUrl(it.replace("{size}", "480").replace("%7Bsize%7D", "480", ignoreCase = true)) }
            .filter(String::isNotEmpty).distinct().take(4).toList()

    fun neteaseCover(row: JSONObject?, vararg names: String): String =
        coverCandidates(coverFields(row, *names)).firstOrNull().orEmpty()

    private fun kugouCovers(row: JSONObject): List<String> = coverCandidates(
        coverFields(row, "cover", "Image", "image", "img", "album_cover", "album_img"),
        coverFields(row.optJSONObject("albuminfo"), "cover", "pic", "picUrl", "image", "img", "sizable_cover"),
        coverFields(row.optJSONObject("trans_param"), "union_cover"),
    )

    fun parseKugouCloudTrack(row: JSONObject): OnlineMusicTrack? {
        val id = row.optLong("mixsongid", 0)
        val hash = row.optString("hash").trim().uppercase(Locale.ROOT)
        if (id <= 0 || !hash.matches(Regex("[0-9A-F]{32}"))) return null
        val singers = row.optJSONArray("singerinfo")
        val artist = (0 until (singers?.length() ?: 0)).mapNotNull {
            singers?.optJSONObject(it)?.optString("name")?.let(::cleanHtmlEntities)
                ?.trim()?.takeIf(String::isNotBlank)
        }.joinToString("、").ifBlank { cleanHtmlEntities(row.optString("singername")).trim() }
        val rawTitle = cleanHtmlEntities(row.optString("name")).trim()
        val title = rawTitle.removePrefix("$artist - ").ifBlank { rawTitle }
        if (title.isBlank()) return null
        val covers = kugouCovers(row)
        return OnlineMusicTrack(
            source = MusicTrackSource.KUGOU,
            id = "mix_${id}_$hash",
            title = title,
            artist = artist,
            album = cleanHtmlEntities(row.optJSONObject("albuminfo")?.optString("name").orEmpty()),
            durationMs = row.optLong("timelen", 0).coerceAtLeast(0L),
            coverUrl = covers.firstOrNull().orEmpty(),
            coverFallbackUrls = covers.drop(1),
            fee = if (row.optInt("media_pay_type", 0) > 0) 1 else 0,
        )
    }

    fun orderKugouPlaylistRows(rows: List<JSONObject>, cloud: Boolean): List<JSONObject> {
        for (field in listOf("sort", "position")) {
            val positions = rows.map { it.optLong(field, -1) }
            if (positions.all { it >= 0 } && positions.distinct().size == rows.size) {
                return rows.zip(positions).sortedBy { it.second }.map { it.first }
            }
        }
        if (cloud) {
            for (field in listOf("addtime", "add_time")) {
                val addedAt = rows.map { it.optLong(field, 0) }
                if (addedAt.all { it > 0 } && addedAt.distinct().size > 1) {
                    return rows.zip(addedAt).sortedByDescending { it.second }.map { it.first }
                }
            }
        }
        return rows
    }

    fun parseNeteaseTrack(song: JSONObject): OnlineMusicTrack? {
        val id = song.opt("id")?.toString()?.trim().orEmpty()
        if (id.isEmpty() || id == "0" || !id.all(Char::isDigit)) return null
        val name = song.optString("name", "").trim()
        if (name.isEmpty()) return null
        val artistsArr = song.optJSONArray("artists") ?: song.optJSONArray("ar")
        val artist = buildList {
            if (artistsArr != null) {
                for (i in 0 until artistsArr.length()) {
                    artistsArr.optJSONObject(i)?.optString("name", "")?.trim()?.takeIf(String::isNotEmpty)?.let(::add)
                }
            }
        }.joinToString(" / ")
        val albumObj = song.optJSONObject("album") ?: song.optJSONObject("al")
        val album = albumObj?.optString("name", "")?.trim().orEmpty()
        val covers = coverCandidates(
            coverFields(albumObj, "picUrl", "blurPicUrl", "coverUrl"),
            coverFields(song, "picUrl", "coverUrl"),
        )
        val dur = (if (song.has("duration")) song.optLong("duration", 0L) else song.optLong("dt", 0L)).coerceAtLeast(0L)
        val fee = song.optInt("fee", -1)
        return OnlineMusicTrack(
            source = MusicTrackSource.NETEASE,
            id = id,
            title = name,
            artist = artist,
            album = album,
            durationMs = dur,
            coverUrl = covers.firstOrNull().orEmpty(),
            coverFallbackUrls = covers.drop(1),
            fee = if (fee == 1 || fee == 4) 1 else 0,
        )
    }

    fun parseNeteasePlayUrl(root: JSONObject): String? {
        checkNeteaseCode(root)
        val arr = root.optJSONArray("data")
        val item = arr?.optJSONObject(0)
            ?: throw MusicApiException(MusicErrorCode.INVALID_RESPONSE, "网易云播放响应缺少歌曲数据")
        val code = item.optInt("code", -1)
        val rawUrl = item.optString("url", "").trim().takeIf { it != "null" }.orEmpty()
        val messages = listOf(
            item.optString("msg", ""),
            item.optString("message", ""),
            root.optString("msg", ""),
            root.optString("message", ""),
        )
        if (rawUrl.isEmpty() && messages.any { m -> listOf("暂无版权", "无版权", "版权限制").any { it in m } }) {
            throw MusicApiException(MusicErrorCode.COPYRIGHT_RESTRICTED, "网易云暂无版权")
        }
        return when (code) {
            200 -> {
                val trial = item.optJSONObject("freeTrialInfo")
                if (trial != null && trial.optLong("end", 0L) > 0L) {
                    throw MusicApiException(MusicErrorCode.VIP_REQUIRED, "该曲目在网易云仅返回试听片段，请确认 VIP 权限")
                }
                if (rawUrl.isEmpty()) null
                else MusicCdnPolicy.validateAndUpgradeUrl(MusicPlatform.NETEASE, rawUrl)?.toString()
                    ?: throw MusicApiException(MusicErrorCode.PERMISSION_DENIED, "网易云返回的播放地址不在可信 CDN 内")
            }
            404 -> null
            301, 302, 401 -> throw MusicApiException(MusicErrorCode.NOT_LOGGED_IN, "网易云账号未登录或已过期，请重新登录")
            403 -> throw MusicApiException(MusicErrorCode.PERMISSION_DENIED, "网易云账号没有该歌曲的播放权限")
            405, 429 -> throw MusicApiException(MusicErrorCode.UPSTREAM_REJECTED, "网易云歌曲服务暂时拒绝请求（code $code）")
            else -> throw MusicApiException(MusicErrorCode.SERVICE_ERROR, "网易云歌曲服务返回错误（code $code）")
        }
    }

    fun mergeBilingualLrc(primaryLrc: String, transLrc: String): String {
        val p = primaryLrc.trim()
        val t = transLrc.trim()
        if (t.isEmpty()) return p
        if (p.isEmpty()) return t
        return "$p\n$t"
    }

    // ---- 酷狗响应解析 ----

    fun parseKugouJsonBody(rawBody: String): JSONObject {
        val trimmed = rawBody.trim()
        val jsonText = if (trimmed.startsWith("$KUGOU_JSONP(")) {
            trimmed.removePrefix("$KUGOU_JSONP(").trimEnd(';').removeSuffix(")")
        } else {
            trimmed
        }
        val root = runCatching { JSONObject(jsonText) }
            .getOrElse { throw MusicApiException(MusicErrorCode.INVALID_RESPONSE, "酷狗返回的数据格式异常") }
        val errCode = if (root.has("error_code")) root.optInt("error_code", 0) else root.optInt("err_code", 0)
        if (errCode == 20028 || errCode == 30020) {
            throw MusicApiException(MusicErrorCode.UPSTREAM_REJECTED, "酷狗触发官方安全验证，请在官方登录窗口完成验证后重试")
        }
        if (root.optInt("status", 0) != 1 || errCode != 0) {
            throw MusicApiException(MusicErrorCode.SERVICE_ERROR, "酷狗暂时拒绝请求（code $errCode），请稍后重试")
        }
        return root
    }

    fun parseKugouTrack(v: JSONObject): OnlineMusicTrack? {
        val id = v.optString("EMixSongID", "").ifBlank { v.optString("encode_album_audio_id", "") }.trim()
        if (id.isEmpty() || id.length > 96 || !id.all { it.isLetterOrDigit() || it == '_' }) return null
        val name = cleanHtmlEntities(v.optString("SongName", "").ifBlank { v.optString("songname", "") }).trim()
        if (name.isEmpty()) return null
        val artist = cleanHtmlEntities(v.optString("SingerName", "").ifBlank { v.optString("author_name", "").ifBlank { v.optString("singername") } }).trim()
        val album = cleanHtmlEntities(v.optString("AlbumName", "").ifBlank { v.optString("album_name", "") }).trim()
        val covers = kugouCovers(v)
        val durSec = v.optLong("Duration", -1L)
        val durMs = if (durSec >= 0L) durSec * 1000L else v.optLong("timelength", 0L).coerceAtLeast(0L)
        val pay = if (v.has("PayType")) v.optInt("PayType", 0) else v.optInt("pay_type", 0)
        return OnlineMusicTrack(
            source = MusicTrackSource.KUGOU,
            id = id,
            title = name,
            artist = artist,
            album = album,
            durationMs = durMs,
            coverUrl = covers.firstOrNull().orEmpty(),
            coverFallbackUrls = covers.drop(1),
            fee = if (pay > 0) 1 else 0,
        )
    }

    fun parseKugouPlayUrl(root: JSONObject): String? {
        val d = root.optJSONObject("data") ?: throw MusicApiException(MusicErrorCode.INVALID_RESPONSE, "酷狗播放响应缺少数据")
        if (d.optInt("is_free_part", 0) > 0) {
            throw MusicApiException(MusicErrorCode.UNAVAILABLE, "酷狗当前仅提供试听片段，请在官方客户端查看完整播放权限")
        }
        val rawUrl = d.optString("play_url", "").trim()
        if (rawUrl.isEmpty()) return null
        return MusicCdnPolicy.validateAndUpgradeUrl(MusicPlatform.KUGOU, rawUrl)?.toString()
            ?: throw MusicApiException(MusicErrorCode.PERMISSION_DENIED, "酷狗返回的播放地址不在可信 CDN 内")
    }

    /** 酷狗 AutoLogin Set-Cookie 验证：严格要求 `.kugou.com` 且含相同非 0 KugooID 与非空 t。 */
    fun extractValidKugouAutoLoginCookie(
        setCookies: List<String>,
        expectedUserId: String,
        nowSeconds: Long = System.currentTimeMillis() / 1000L,
    ): String? {
        for (raw in setCookies) {
            val parsed = MusicAccountPolicy.parseSingleSetCookie(raw) ?: continue
            if (parsed.name != "KuGoo") continue
            val domain = parsed.domain.trim().trimStart('.').lowercase(Locale.ROOT)
            if (domain != "kugou.com") continue
            if (parsed.maxAgeSeconds != null && parsed.maxAgeSeconds <= 0L) continue
            if (parsed.expiresEpochSeconds != null && parsed.expiresEpochSeconds <= nowSeconds) continue
            val fields = MusicAccountPolicy.parseKugouFields("KuGoo=${parsed.value}")
            val uid = fields["KugooID"].orEmpty()
            val token = fields["t"].orEmpty()
            if (uid == expectedUserId && uid != "0" && token.isNotEmpty()) {
                return parsed.value
            }
        }
        return null
    }

    fun isKugouAutoLoginExpiredBody(body: String): Boolean {
        val trimmed = body.trim()
        if (!trimmed.startsWith("var error_code")) return false
        val codeStr = trimmed.substringAfter('=', "").trim().trimEnd(';').trim()
        return codeStr == "20017" || codeStr == "20018"
    }

    // ---- QQ 音乐响应解析 ----

    fun checkQqCode(code: Int) {
        when (code) {
            0 -> Unit
            1000, 1001, 401 -> throw MusicApiException(MusicErrorCode.NOT_LOGGED_IN, "QQ 音乐账号未登录或凭证已过期，请更新登录")
            403 -> throw MusicApiException(MusicErrorCode.PERMISSION_DENIED, "QQ 音乐拒绝访问，请检查账号权限")
            404 -> throw MusicApiException(MusicErrorCode.UNAVAILABLE, "QQ 音乐内容不可用")
            2000, 2001, 405, 429 -> throw MusicApiException(MusicErrorCode.UPSTREAM_REJECTED, "QQ 音乐接口暂时限流或签名受限，请稍后重试")
            else -> throw MusicApiException(MusicErrorCode.SERVICE_ERROR, "QQ 音乐服务返回错误（code $code）")
        }
    }

    fun extractQqPayload(root: JSONObject): JSONObject {
        checkQqCode(root.optInt("code", -1))
        val req0 = root.optJSONObject("req_0")
            ?: throw MusicApiException(MusicErrorCode.INVALID_RESPONSE, "QQ 音乐响应缺少 req_0 模块")
        checkQqCode(req0.optInt("code", -1))
        val data = req0.optJSONObject("data")
            ?: throw MusicApiException(MusicErrorCode.INVALID_RESPONSE, "QQ 音乐响应缺少模块数据")
        if (data.has("code") && !data.isNull("code")) {
            checkQqCode(data.optInt("code", -1))
        }
        return data
    }

    fun parseQqTrack(song: JSONObject): OnlineMusicTrack? {
        val mid = song.optString("mid", "").ifBlank { song.optString("songmid", "") }.trim()
        if (mid.isEmpty() || mid.length > 64 || !mid.all(Char::isLetterOrDigit)) return null
        val name = cleanHtmlEntities(song.optString("name", "").ifBlank { song.optString("songname", "") }).trim()
        if (name.isEmpty()) return null
        val singers = song.optJSONArray("singer")
        val artist = buildList {
            if (singers != null) {
                for (i in 0 until singers.length()) {
                    cleanHtmlEntities(singers.optJSONObject(i)?.optString("name", "").orEmpty()).trim()
                        .takeIf(String::isNotEmpty)?.let(::add)
                }
            }
        }.joinToString(" / ")
        val albumObj = song.optJSONObject("album")
        val album = cleanHtmlEntities(
            albumObj?.optString("name", "")?.ifBlank { song.optString("albumname", "") }
                ?: song.optString("albumname", ""),
        ).trim()
        val albumMids = coverFields(albumObj, "mid", "pmid") + coverFields(song, "albummid", "albumMid")
        val generatedCovers = albumMids.map(String::trim)
            .filter { it.length in 1..64 && it.all(Char::isLetterOrDigit) }
            .map { "https://y.gtimg.cn/music/photo_new/T002R300x300M000$it.jpg" }
        val covers = coverCandidates(
            coverFields(albumObj, "picUrl", "pic", "cover", "coverUrl"),
            generatedCovers,
            coverFields(song, "picUrl", "coverUrl", "albumPic"),
        )
        val intervalSec = song.optLong("interval", 0L).coerceAtLeast(0L)
        val payPlay = song.optJSONObject("pay")?.optInt("pay_play", 0) ?: 0
        return OnlineMusicTrack(
            source = MusicTrackSource.QQMUSIC,
            id = mid,
            title = name,
            artist = artist,
            album = album,
            durationMs = intervalSec * 1000L,
            coverUrl = covers.firstOrNull().orEmpty(),
            coverFallbackUrls = covers.drop(1),
            fee = if (payPlay == 1) 1 else 0,
        )
    }

    fun parseQqPlayUrl(root: JSONObject, expectedMid: String): String {
        val data = extractQqPayload(root)
        val rows = data.optJSONArray("midurlinfo")
            ?: throw MusicApiException(MusicErrorCode.INVALID_RESPONSE, "QQ 音乐直链响应缺少歌曲列表")
        if (rows.length() == 0) {
            throw MusicApiException(MusicErrorCode.UNAVAILABLE, "QQ 音乐未取得完整播放地址，请在官方平台查看权限")
        }
        val row = rows.optJSONObject(0)
            ?: throw MusicApiException(MusicErrorCode.INVALID_RESPONSE, "QQ 音乐直链条目无效")
        val songmid = row.optString("songmid", "")
        if (songmid.isNotEmpty() && songmid != expectedMid) {
            throw MusicApiException(MusicErrorCode.INVALID_RESPONSE, "QQ 音乐直链歌曲身份不匹配")
        }
        if (row.optInt("pneedbuy", 0) != 0) {
            throw MusicApiException(MusicErrorCode.VIP_REQUIRED, "该歌曲需要 QQ 音乐 VIP 或单曲购买权限")
        }
        val purl = row.optString("purl", "").trim()
        if (purl.isEmpty() || purl == "null") {
            throw MusicApiException(MusicErrorCode.UNAVAILABLE, "QQ 音乐未取得完整播放地址，请在官方平台查看歌曲权限或稍后重试")
        }
        if (purl.length > 8192 || purl.startsWith("/") || purl.contains('\\') || purl.any(Char::isISOControl)) {
            throw MusicApiException(MusicErrorCode.INVALID_RESPONSE, "QQ 音乐直链路径格式异常")
        }
        val sip = data.optJSONArray("sip")
            ?: throw MusicApiException(MusicErrorCode.INVALID_RESPONSE, "QQ 音乐直链缺少 CDN 列表")
        for (i in 0 until minOf(sip.length(), 16)) {
            val base = sip.optString(i, "").trim()
            val upgradedBase = MusicCdnPolicy.validateAndUpgradeUrl(MusicPlatform.QQMUSIC, base) ?: continue
            val joined = upgradedBase.resolve(purl) ?: continue
            val verified = MusicCdnPolicy.validateAndUpgradeUrl(MusicPlatform.QQMUSIC, joined.toString()) ?: continue
            val path = verified.encodedPath.lowercase(Locale.ROOT)
            if (verified.fragment == null && (path.endsWith(".m4a") || path.endsWith(".mp3") || path.endsWith(".flac"))) {
                return verified.toString()
            }
        }
        throw MusicApiException(MusicErrorCode.INVALID_RESPONSE, "QQ 音乐未返回可信的 HTTPS 音频地址")
    }

    fun parseQqLyric(root: JSONObject): String {
        val data = extractQqPayload(root)
        if (data.optBoolean("nolyric", false)) return ""
        val raw = data.optString("lyric", "").trim()
        if (raw.isEmpty()) return ""
        val decoded = if ('[' in raw || '\n' in raw || '&' in raw || raw.any { it.code > 127 }) {
            raw
        } else {
            runCatching { String(Base64.getDecoder().decode(raw), Charsets.UTF_8) }.getOrDefault(raw)
        }
        val transRaw = data.optString("trans", "").trim()
        val decodedTrans = if (transRaw.isEmpty()) "" else if ('[' in transRaw || '\n' in transRaw || transRaw.any { it.code > 127 }) {
            transRaw
        } else {
            runCatching { String(Base64.getDecoder().decode(transRaw), Charsets.UTF_8) }.getOrDefault("")
        }
        return mergeBilingualLrc(
            cleanHtmlEntities(decoded.removePrefix("\uFEFF")),
            cleanHtmlEntities(decodedTrans.removePrefix("\uFEFF")),
        )
    }

    /** 安全解析 QQ 音乐 JSON 或 JSONP 响应体。 */
    fun parseQqJsonBody(raw: String): JSONObject {
        val trimmed = raw.trim()
        if (trimmed.startsWith("{")) return JSONObject(trimmed)
        val open = trimmed.indexOf('(')
        val close = trimmed.lastIndexOf(')')
        if (open > 0 && close > open) {
            val inner = trimmed.substring(open + 1, close).trim()
            if (inner.startsWith("{")) return JSONObject(inner)
        }
        throw JSONException("QQ 音乐响应格式无效")
    }

    /** 从 GetLoginUserInfo / 主页响应安全提取加密用户标识 `euin`（排除明文数字 uin）。 */
    fun extractQqEuin(root: JSONObject): String {
        val data = root.optJSONObject("req_0")?.optJSONObject("data") ?: root.optJSONObject("data")
        val info = data?.optJSONObject("info")
        val creator = data?.optJSONObject("creator")
        val candidates = listOfNotNull(
            info?.optString("euin", ""),
            info?.optString("encrypt_uin", ""),
            info?.optString("str_musicid", ""),
            data?.optString("euin", ""),
            data?.optString("encrypt_uin", ""),
            creator?.optString("encrypt_uin", ""),
        )
        return candidates.asSequence()
            .map(String::trim)
            .firstOrNull { candidate ->
                candidate.length in 2..128 &&
                    candidate.all { it.code in 33..126 && it != ';' } &&
                    !candidate.removePrefix("o").all(Char::isDigit)
            }
            .orEmpty()
    }

    /** 从用户输入（纯数字 ID、QQ 音乐歌单链接或分享文案）提取数字歌单 ID。 */
    fun extractQqPlaylistId(input: String): String? {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.all(Char::isDigit) && trimmed.length in 5..15 &&
            trimmed.toLongOrNull()?.let { it > 0L } == true
        ) {
            return trimmed
        }
        val match = Regex("""y\.qq\.com/[^\s]*?/playlist/(\d{5,15})""", RegexOption.IGNORE_CASE).find(trimmed)
            ?: Regex("""[?&](?:id|disstid|tid)=(\d{5,15})""", RegexOption.IGNORE_CASE).find(trimmed)
            ?: return null
        val id = match.groupValues[1]
        return id.takeIf { it.toLongOrNull()?.let { n -> n > 0L } == true }
    }

    /** 解析 QQ 音乐单条歌单元数据（兼容 GetPlaylistByUin、GetPlaylistFavInfo、fcg_user_created_diss 与主页接口）。 */
    fun parseQqPlaylistRow(v: JSONObject): OnlinePlaylist? {
        if (v.optInt("isDeleted", 0) == 1 || v.optInt("is_del", 0) == 1) return null
        val rawId = listOf("tid", "dissid", "diss_id", "id").firstNotNullOfOrNull { k ->
            v.opt(k)?.toString()?.trim()?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
        } ?: return null
        val dirId = when {
            v.has("dirid") && !v.isNull("dirid") -> v.optInt("dirid", -1)
            v.has("dirId") && !v.isNull("dirId") -> v.optInt("dirId", -1)
            else -> -1
        }
        val name = listOf("title", "diss_name", "dissname", "name", "dirName", "dirname").firstNotNullOfOrNull { k ->
            cleanHtmlEntities(v.optString(k, "")).trim().takeIf(String::isNotEmpty)
        } ?: return null
        val count = listOf("songnum", "song_cnt", "song_num", "songNum", "cnt", "num0", "total_song_num").firstNotNullOfOrNull { k ->
            if (v.has(k) && !v.isNull(k)) v.optLong(k, -1L).takeIf { it >= 0L } else null
        } ?: 0L
        val id = if (rawId == "0" && dirId == 201 && count > 0L) "dir:201" else rawId
        val cover = listOf("picUrl", "bigpicUrl", "picurl", "diss_cover", "pic", "dirPicUrl", "cover", "logo")
            .firstNotNullOfOrNull { k -> OnlineImageCache.sanitizeImageUrl(v.optString(k, "")).takeIf(String::isNotEmpty) }
            .orEmpty()
        val creator = cleanHtmlEntities(
            v.optString("host_nick", "")
                .ifBlank { v.optString("nickname", "") }
                .ifBlank { v.optString("nick", "") }
                .ifBlank { v.optString("hostname", "") }
                .ifBlank { v.optString("creatorName", "") }
                .ifBlank { v.optJSONObject("creator")?.optString("name", "").orEmpty() }
                .ifBlank { v.optJSONObject("creator")?.optString("nick", "").orEmpty() },
        ).trim()
        val playCount = listOf("listennum", "listen_cnt", "listenNum", "visitnum").firstNotNullOfOrNull { k ->
            if (v.has(k) && !v.isNull(k)) v.optLong(k, -1L).takeIf { it >= 0L } else null
        }
        return OnlinePlaylist(
            source = MusicPlatform.QQMUSIC,
            id = id,
            name = name,
            trackCount = count,
            coverUrl = cover,
            creator = creator,
            playCount = playCount,
        )
    }

    /** 合并多路 QQ 音乐歌单结果：按 id 去重（保留曲目数/封面/创建者更完整的一项），过滤空占位重复项。 */
    fun mergeQqPlaylists(vararg groups: List<OnlinePlaylist>): List<OnlinePlaylist> {
        val byId = LinkedHashMap<String, OnlinePlaylist>()
        for (group in groups) {
            for (item in group) {
                val key = if (item.id == "0") "zero:${item.name}" else item.id
                val prev = byId[key]
                if (prev == null) {
                    byId[key] = item
                } else {
                    byId[key] = prev.copy(
                        name = prev.name.ifBlank { item.name },
                        trackCount = maxOf(prev.trackCount, item.trackCount),
                        coverUrl = prev.coverUrl.ifBlank { item.coverUrl },
                        creator = prev.creator.ifBlank { item.creator },
                        playCount = prev.playCount ?: item.playCount,
                    )
                }
            }
        }
        val list = byId.values.toList()
        val hasRealIdForName = list.filter { it.id != "0" }.map { it.name }.toSet()
        val hasNonEmptyLike = list.any { (it.name == "我喜欢" || it.name == "我喜欢听的歌") && it.trackCount > 0L }
        return list
            .filterNot { it.id == "0" && (it.name in hasRealIdForName || it.trackCount == 0L) }
            .filterNot { hasNonEmptyLike && (it.name == "我喜欢" || it.name == "我喜欢听的歌") && it.trackCount == 0L }
            .sortedWith(
                compareBy<OnlinePlaylist> {
                    when {
                        it.name == "我喜欢" && it.trackCount > 0L -> 0
                        it.trackCount > 0L -> 1
                        it.name == "我喜欢" || it.name == "我喜欢听的歌" -> 2
                        it.name == "默认列表" -> 4
                        else -> 3
                    }
                },
            )
    }

    fun isQqEmptyDefaultOnly(playlists: List<OnlinePlaylist>): Boolean =
        playlists.isEmpty() || playlists.all {
            it.trackCount == 0L && (it.name == "我喜欢" || it.name == "我喜欢听的歌" || it.name == "默认列表")
        }
}

/**
 * 统一三平台在线音乐网络仓库（60 秒 URL 缓存 + 并发去重 + epoch 失效 + 反风控冷却守卫）。
 */
internal object OnlineMusicRepository {
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private data class CachedPlayUrl(
        val url: String,
        val revision: String,
        val expiresAtMs: Long,
    )

    private val urlCache = LruCache<String, CachedPlayUrl>(PLAY_URL_CACHE_MAX)
    private val inFlightUrls = ConcurrentHashMap<String, CompletableDeferred<String>>()

    @Volatile
    var lastQqPlaylistDiagnostic: QqPlaylistSyncDiagnostic? = null
        private set

    private fun appendQqEuinIfMissing(cookie: String, euin: String): String {
        if (euin.isBlank()) return cookie
        val fields = MusicAccountPolicy.parseCookieFields(cookie)
        if (!fields["euin"].isNullOrBlank()) return cookie
        fields["euin"] = euin
        val candidate = fields.entries.joinToString("; ") { "${it.key}=${it.value}" }
        return MusicAccountPolicy.parseQqCredentials(candidate).getOrNull()?.cookie ?: cookie
    }

    fun invalidatePlatformCache(platform: MusicPlatform) {
        MusicRiskControlGuard.bumpEpoch(platform)
        val prefix = "${platform.code}:"
        synchronized(urlCache) {
            urlCache.snapshot().keys.filter { it.startsWith(prefix) }.forEach { urlCache.remove(it) }
        }
    }

    fun invalidateTrackUrl(platform: MusicPlatform, trackId: String) {
        synchronized(urlCache) {
            urlCache.remove("${platform.code}:$trackId")
        }
    }

    private fun readPlatformCookie(store: Store, platform: MusicPlatform): String {
        val record = store.state.value?.musicAccount(platform) ?: return ""
        return MusicAccountVault.decryptCookie(record)
    }

    private fun ensureNotInRiskCooldown(platform: MusicPlatform) {
        val remain = MusicRiskControlGuard.checkCooldown(platform)
        if (remain > 0L) {
            val sec = ((remain + 999L) / 1000L).coerceAtLeast(1L)
            throw MusicApiException(
                MusicErrorCode.UPSTREAM_REJECTED,
                "${platform.label}刚触发官方风控限制，请在 ${sec} 秒后再试或前往官方登录页完成验证",
            )
        }
    }

    private suspend fun <T> guardedCall(platform: MusicPlatform, block: suspend () -> T): T {
        ensureNotInRiskCooldown(platform)
        return try {
            val res = block()
            MusicRiskControlGuard.recordSuccess(platform)
            res
        } catch (e: MusicApiException) {
            if (e.code.isRiskControl) MusicRiskControlGuard.recordRiskHit(platform)
            throw e
        } catch (e: SocketTimeoutException) {
            throw MusicApiException(MusicErrorCode.NETWORK_TIMEOUT, "${platform.label}请求超时，请稍后重试")
        } catch (e: IOException) {
            throw MusicApiException(MusicErrorCode.NETWORK_ERROR, "${platform.label}网络连接失败，请检查网络")
        }
    }

    private fun executeRequest(request: Request, platform: MusicPlatform): Response {
        val resp = httpClient.newCall(request).execute()
        if (!resp.isSuccessful) {
            val code = resp.code
            resp.close()
            val errCode = when (code) {
                401 -> MusicErrorCode.NOT_LOGGED_IN
                403 -> MusicErrorCode.PERMISSION_DENIED
                404 -> MusicErrorCode.UNAVAILABLE
                405, 429 -> MusicErrorCode.UPSTREAM_REJECTED
                else -> MusicErrorCode.SERVICE_ERROR
            }
            throw MusicApiException(errCode, "${platform.label}请求失败（HTTP $code）")
        }
        return resp
    }

    // ==================== 账号验活、续期与会员等级 ====================

    suspend fun verifyAndMaintainAccount(
        platform: MusicPlatform,
        rawCookie: String,
    ): AccountVerifyOutcome = withContext(Dispatchers.IO) {
        val normalized = MusicAccountPolicy.normalizeCookie(platform, rawCookie).getOrThrow()
        guardedCall(platform) {
            try {
                when (platform) {
                    MusicPlatform.NETEASE -> verifyNetease(normalized)
                    MusicPlatform.KUGOU -> verifyKugou(normalized)
                    MusicPlatform.QQMUSIC -> verifyQqMusic(normalized)
                }
            } catch (_: org.json.JSONException) {
                throw MusicApiException(MusicErrorCode.INVALID_RESPONSE, "${platform.label}账号验证响应异常，请稍后重试")
            }
        }
    }

    private fun verifyNetease(cookie: String): AccountVerifyOutcome {
        val req = Request.Builder()
            .url("https://music.163.com/api/nuser/account/get")
            .header("User-Agent", MUSIC_WEB_USER_AGENT)
            .header("Referer", "https://music.163.com")
            .header("Cookie", cookie)
            .post("".toRequestBody(null))
            .build()
        executeRequest(req, MusicPlatform.NETEASE).use { resp ->
            val setCookies = resp.headers("Set-Cookie")
            val bodyText = resp.body?.readMusicMetadata().orEmpty()
            val root = runCatching { JSONObject(bodyText) }
                .getOrElse { throw MusicApiException(MusicErrorCode.INVALID_RESPONSE, "网易云账号响应格式异常") }
            MusicOnlineProtocol.checkNeteaseCode(root)
            val profile = root.optJSONObject("profile")
            if (profile == null || profile.optLong("userId", 0L) <= 0L) {
                throw MusicApiException(MusicErrorCode.NOT_LOGGED_IN, "网易云登录会话已失效，请重新登录")
            }
            val merged = MusicAccountPolicy.mergeSetCookies(
                original = cookie,
                setCookieHeaders = setCookies,
                allowedDomains = setOf("music.163.com", "163.com"),
                allowedNames = setOf("MUSIC_U", "__csrf"),
            )
            return AccountVerifyOutcome(
                normalizedCookie = merged,
                membership = MusicOnlineProtocol.parseNeteaseMembership(root),
                nickname = profile.optString("nickname", "").trim(),
            )
        }
    }

    private fun verifyKugou(cookie: String): AccountVerifyOutcome {
        val fields = MusicAccountPolicy.parseKugouFields(cookie)
        val uid = fields["KugooID"].orEmpty()
        val token = fields["t"].orEmpty()
        val nowSec = System.currentTimeMillis() / 1000L
        val url = "https://login-user.kugou.com/v1/autologin".toHttpUrl().newBuilder()
            .addQueryParameter("a_id", fields["a_id"]?.takeIf { it.all(Char::isDigit) } ?: "1014")
            .addQueryParameter("userid", uid)
            .addQueryParameter("t", token)
            .addQueryParameter("ct", fields["ct"]?.takeIf { it.all(Char::isDigit) } ?: nowSec.toString())
            .addQueryParameter("callback", "")
            .addQueryParameter("domain", "kugou.com")
            .addQueryParameter("plat", "4")
            .addQueryParameter("dfid", fields["kg_dfid"].orEmpty())
            .build()
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", MUSIC_WEB_USER_AGENT)
            .header("Referer", "https://www.kugou.com/")
            .get()
            .build()
        val rotatedCookie = executeRequest(req, MusicPlatform.KUGOU).use { resp ->
            val setCookies = resp.headers("Set-Cookie")
            val body = resp.body?.readMusicMetadata().orEmpty()
            val freshKuGoo = MusicOnlineProtocol.extractValidKugouAutoLoginCookie(setCookies, uid)
            if (freshKuGoo != null) {
                val map = MusicAccountPolicy.parseCookieFields(cookie)
                map["KuGoo"] = freshKuGoo
                listOf("KugooID", "t", "a_id", "ct").forEach { map.remove(it) }
                map.entries.joinToString("; ") { "${it.key}=${it.value}" }
            } else if (MusicOnlineProtocol.isKugouAutoLoginExpiredBody(body)) {
                throw MusicApiException(MusicErrorCode.NOT_LOGGED_IN, "酷狗登录会话已失效，请重新登录")
            } else {
                throw MusicApiException(MusicErrorCode.UPSTREAM_REJECTED, "酷狗未确认当前登录会话，请在官方登录窗口完成验证后重试")
            }
        }
        val membership = runCatching { queryKugouMembership(rotatedCookie) }.getOrDefault(MusicMembership.UNKNOWN)
        return AccountVerifyOutcome(normalizedCookie = rotatedCookie, membership = membership)
    }

    private fun queryKugouMembership(cookie: String): MusicMembership {
        val req = Request.Builder()
            .url("https://vip.kugou.com/recharge/roleinfo")
            .header("User-Agent", MUSIC_WEB_USER_AGENT)
            .header("Referer", "https://vip.kugou.com/")
            .header("Cookie", cookie)
            .header("Cache-Control", "no-cache")
            .get()
            .build()
        return executeRequest(req, MusicPlatform.KUGOU).use { resp ->
            val root = runCatching { JSONObject(resp.body?.readMusicMetadata().orEmpty()) }.getOrNull() ?: return@use MusicMembership.UNKNOWN
            MusicOnlineProtocol.parseKugouMembership(root)
        }
    }

    private fun mergeQqSetCookies(original: String, setCookieHeaders: List<String>): String {
        val allowedDomains = setOf("qq.com", "y.qq.com", "c.y.qq.com")
        val updates = MusicAccountPolicy.parseCookieFields(
            MusicAccountPolicy.mergeSetCookies(
                original = "",
                setCookieHeaders = setCookieHeaders,
                allowedDomains = allowedDomains,
                allowedNames = setOf("qqmusic_key", "qm_keyst"),
            ),
        )
        val merged = MusicAccountPolicy.mergeSetCookies(
            original = original,
            setCookieHeaders = setCookieHeaders,
            allowedDomains = allowedDomains,
            allowedNames = MusicAccountPolicy.QQ_AUXILIARY_FIELDS + setOf("uin", "wxuin", "qqmusic_key", "qm_keyst"),
        )
        val fields = MusicAccountPolicy.parseCookieFields(merged)
        val rotatedKey = updates["qqmusic_key"] ?: updates["qm_keyst"]
        if (rotatedKey != null) {
            val k1 = updates["qqmusic_key"]
            val k2 = updates["qm_keyst"]
            if (k1 != null && k2 != null && k1 != k2) {
                throw MusicApiException(MusicErrorCode.INVALID_RESPONSE, "QQ 音乐续期凭证不一致")
            }
            fields.remove("qm_keyst")
            fields.remove("musickey")
            fields["qqmusic_key"] = rotatedKey
        }
        return fields.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    private fun fetchQqLoginUserInfo(auth: MusicAccountPolicy.QqCredentials): Pair<List<String>, JSONObject> =
        executeQqRpc(
            module = "music.UserInfo.userInfoServer",
            method = "GetLoginUserInfo",
            param = JSONObject(),
            auth = auth,
            signingZzb = false,
            commMode = "account",
        )

    private fun verifyQqMusic(cookie: String): AccountVerifyOutcome {
        val original = MusicAccountPolicy.parseQqCredentials(cookie).getOrThrow()
        var activeCookie = original.cookie

        // 1) 按 loginType 执行对应官方续期通道；续期成功后仍补拉昵称，网络抖动不影响续期凭据落库
        val renewedCookie = if (original.loginType == "2") {
            runCatching { refreshQqConnectSession(original) }.getOrNull()
        } else {
            runCatching { refreshQqWxSession(original) }.getOrNull()?.takeIf { it != activeCookie }
        }
        if (renewedCookie != null) {
            activeCookie = renewedCookie
            var refreshedAuth = MusicAccountPolicy.parseQqCredentials(activeCookie).getOrThrow()
            val membership = runCatching { queryQqMembership(refreshedAuth) }.getOrDefault(MusicMembership.UNKNOWN)
            var nick = ""
            runCatching {
                val (_, infoRoot) = fetchQqLoginUserInfo(refreshedAuth)
                val info = MusicOnlineProtocol.extractQqPayload(infoRoot).optJSONObject("info")
                nick = MusicOnlineProtocol.cleanHtmlEntities(info?.optString("nick", "").orEmpty()).trim()
                val fetchedEuin = MusicOnlineProtocol.extractQqEuin(infoRoot)
                if (fetchedEuin.isNotEmpty() && refreshedAuth.euin.isEmpty()) {
                    activeCookie = appendQqEuinIfMissing(activeCookie, fetchedEuin)
                    refreshedAuth = MusicAccountPolicy.parseQqCredentials(activeCookie).getOrThrow()
                }
            }
            return AccountVerifyOutcome(
                normalizedCookie = activeCookie,
                membership = membership,
                nickname = nick,
                accountHint = refreshedAuth.accountHint(),
            )
        }

        // 2) 续期被拒不直接判登出，降级 GetLoginUserInfo 验活并校验身份防串
        val auth = MusicAccountPolicy.parseQqCredentials(activeCookie).getOrThrow()
        val (headers, data) = fetchQqLoginUserInfo(auth)
        val payload = MusicOnlineProtocol.extractQqPayload(data)
        val info = payload.optJSONObject("info") ?: JSONObject()
        if (info.has("retCode") && info.optInt("retCode", -1) != 0) {
            throw MusicApiException(MusicErrorCode.NOT_LOGGED_IN, "QQ 音乐官方会话校验失败，请重新登录")
        }
        var identified = false
        for (candidate in listOf(info.opt("uin"), info.opt("musicid"), payload.opt("uin"), payload.opt("musicid"))) {
            if (candidate != null && candidate != JSONObject.NULL) {
                val actual = candidate.toString().removePrefix("o").trimStart('0')
                if (actual != original.uin) {
                    throw MusicApiException(MusicErrorCode.NOT_LOGGED_IN, "QQ 音乐账号身份与 Cookie 不一致，请重新登录")
                }
                identified = true
            }
        }
        val nick = MusicOnlineProtocol.cleanHtmlEntities(info.optString("nick", "")).trim()
        val logo = info.optString("logo", "").trim()
        if (!identified && !(info.optInt("retCode", -1) == 0 && nick.isNotEmpty() && logo.isNotEmpty())) {
            throw MusicApiException(MusicErrorCode.UNAVAILABLE, "暂无法确认 QQ 音乐会话状态，保留已保存凭据")
        }
        val mergedCookies = runCatching { mergeQqSetCookies(activeCookie, headers) }.getOrDefault(activeCookie)
        val withEuin = appendQqEuinIfMissing(mergedCookies, MusicOnlineProtocol.extractQqEuin(data))
        val finalAuth = MusicAccountPolicy.parseQqCredentials(withEuin).getOrDefault(auth)
        val membership = runCatching { queryQqMembership(finalAuth) }.getOrDefault(MusicMembership.UNKNOWN)
        return AccountVerifyOutcome(
            normalizedCookie = finalAuth.cookie,
            membership = membership,
            nickname = nick,
            accountHint = finalAuth.accountHint(),
        )
    }

    private fun refreshQqConnectSession(auth: MusicAccountPolicy.QqCredentials): String {
        val fields = MusicAccountPolicy.parseCookieFields(auth.cookie)
        val param = JSONObject().apply {
            put("musicid", auth.uin)
            put("musickey", auth.key)
            put("expired_in", 7776000)
            fields["psrf_qqaccess_token"]?.takeIf(String::isNotBlank)?.let { put("access_token", it) }
            fields["psrf_qqrefresh_token"]?.takeIf(String::isNotBlank)?.let { put("refresh_token", it) }
        }
        val envelope = JSONObject().apply {
            put(
                "comm",
                JSONObject().apply {
                    put("ct", 24)
                    put("cv", 0)
                    put("tmeAppID", "qqmusic")
                    put("tmeLoginType", "2")
                    put("uin", auth.uin)
                    put("authst", auth.key)
                },
            )
            put(
                "req_0",
                JSONObject().apply {
                    put("module", "QQConnectLogin.LoginServer")
                    put("method", "QQLogin")
                    put("param", param)
                },
            )
        }
        val req = Request.Builder()
            .url("https://u.y.qq.com/cgi-bin/musicu.fcg")
            .header("User-Agent", MUSIC_WEB_USER_AGENT)
            .header("Referer", "https://y.qq.com/")
            .header("Cookie", auth.cookie)
            .post(envelope.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        executeRequest(req, MusicPlatform.QQMUSIC).use { resp ->
            val root = JSONObject(resp.body?.readMusicMetadata().orEmpty())
            val data = MusicOnlineProtocol.extractQqPayload(root)
            val user = data.opt("musicid")?.toString()?.removePrefix("o")?.trimStart('0').orEmpty()
            if (user != auth.uin) throw MusicApiException(MusicErrorCode.INVALID_RESPONSE, "续期账号不匹配")
            val newKey = data.optString("musickey", "").trim()
            if (newKey.length < 8) throw MusicApiException(MusicErrorCode.INVALID_RESPONSE, "续期响应缺少凭证")
            val next = MusicAccountPolicy.parseCookieFields(auth.cookie)
            next.remove("qm_keyst")
            next.remove("musickey")
            next["qqmusic_key"] = newKey
            data.optString("access_token", "").takeIf(String::isNotBlank)?.let { next["psrf_qqaccess_token"] = it }
            data.optString("refresh_token", "").takeIf(String::isNotBlank)?.let { next["psrf_qqrefresh_token"] = it }
            data.optString("openid", "").takeIf(String::isNotBlank)?.let { next["psrf_qqopenid"] = it }
            val candidate = next.entries.joinToString("; ") { "${it.key}=${it.value}" }
            return MusicAccountPolicy.parseQqCredentials(candidate).getOrThrow().cookie
        }
    }

    private fun refreshQqWxSession(auth: MusicAccountPolicy.QqCredentials): String {
        val fields = MusicAccountPolicy.parseCookieFields(auth.cookie)
        val refreshToken = fields["wxrefresh_token"].orEmpty()
        val openid = fields["wxopenid"].orEmpty()
        if (refreshToken.isEmpty() || openid.isEmpty()) return auth.cookie
        val url = "https://c.y.qq.com/base/fcgi-bin/login_get_musickey.fcg".toHttpUrl().newBuilder()
            .addQueryParameter("from", "1")
            .addQueryParameter("force_access", "1")
            .addQueryParameter("wxopenid", openid)
            .addQueryParameter("wxrefresh_token", refreshToken)
            .addQueryParameter("musickey", auth.key)
            .addQueryParameter("musicuin", auth.uin)
            .addQueryParameter("get_access_token", "0")
            .addQueryParameter("ct", "1001")
            .addQueryParameter("format", "json")
            .addQueryParameter("inCharset", "utf-8")
            .addQueryParameter("outCharset", "utf-8")
            .build()
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", MUSIC_WEB_USER_AGENT)
            .header("Referer", "https://y.qq.com/")
            .header("Cookie", auth.cookie)
            .get()
            .build()
        executeRequest(req, MusicPlatform.QQMUSIC).use { resp ->
            val setCookies = resp.headers("Set-Cookie")
            val root = JSONObject(resp.body?.readMusicMetadata().orEmpty())
            if (root.optInt("code", -1) != 0) throw MusicApiException(MusicErrorCode.UPSTREAM_REJECTED, "微信会话暂未允许续期")
            val musicUin = root.opt("music_uin")?.toString()?.removePrefix("o")?.trimStart('0').orEmpty()
            if (musicUin != auth.uin) throw MusicApiException(MusicErrorCode.INVALID_RESPONSE, "续期账号不匹配")
            val newKey = root.optString("music_key", "").trim()
            if (newKey.length < 8) throw MusicApiException(MusicErrorCode.INVALID_RESPONSE, "续期响应缺少凭证")
            val next = MusicAccountPolicy.parseCookieFields(auth.cookie)
            next.remove("qm_keyst")
            next.remove("musickey")
            next["qqmusic_key"] = newKey
            for (k in listOf("wxopenid", "wxrefresh_token", "wxunionid")) {
                val v = root.optString(k, "").trim()
                if (v.isNotEmpty()) {
                    if (k != "wxrefresh_token" && next[k] != null && next[k] != v) {
                        throw MusicApiException(MusicErrorCode.INVALID_RESPONSE, "续期微信身份不匹配")
                    }
                    next[k] = v
                }
            }
            val merged = mergeQqSetCookies(
                original = next.entries.joinToString("; ") { "${it.key}=${it.value}" },
                setCookieHeaders = setCookies,
            )
            return MusicAccountPolicy.parseQqCredentials(merged).getOrThrow().cookie
        }
    }

    private fun queryQqMembership(auth: MusicAccountPolicy.QqCredentials): MusicMembership {
        val (_, data) = executeQqRpc(
            module = "userInfo.VipQueryServer",
            method = "SRFVipQuery_V2",
            param = JSONObject().put("uin_list", JSONArray().put(auth.uin)),
            auth = auth,
            signingZzb = false,
            commMode = "web",
        )
        val payload = MusicOnlineProtocol.extractQqPayload(data)
        val infoMap = payload.optJSONObject("infoMap")
        val row = infoMap?.optJSONObject(auth.uin)
            ?: infoMap?.keys()?.asSequence()?.firstOrNull()?.let { infoMap.optJSONObject(it) }
        return MusicOnlineProtocol.parseQqMembership(row)
    }

    // ==================== 网易云原生二维码登录通道（第 7.7.1 节通道 2） ====================

    suspend fun createNeteaseQrSession(): NeteaseQrSession = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("https://music.163.com/api/login/qrcode/unikey?type=1")
            .header("User-Agent", MUSIC_WEB_USER_AGENT)
            .header("Referer", "https://music.163.com/")
            .post("".toRequestBody(null))
            .build()
        executeRequest(req, MusicPlatform.NETEASE).use { resp ->
            val root = JSONObject(resp.body?.readMusicMetadata().orEmpty())
            val key = root.optString("unikey", "").trim()
            if (key.isEmpty()) throw MusicApiException(MusicErrorCode.SERVICE_ERROR, "未能获取网易云登录二维码，请改用官方网页登录")
            NeteaseQrSession(
                unikey = key,
                qrUrl = "https://music.163.com/login?codekey=$key",
            )
        }
    }

    suspend fun pollNeteaseQrSession(unikey: String): NeteaseQrPollResult = withContext(Dispatchers.IO) {
        val url = "https://music.163.com/api/login/qrcode/client/login".toHttpUrl().newBuilder()
            .addQueryParameter("key", unikey)
            .addQueryParameter("type", "1")
            .build()
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", MUSIC_WEB_USER_AGENT)
            .header("Referer", "https://music.163.com/")
            .post("".toRequestBody(null))
            .build()
        executeRequest(req, MusicPlatform.NETEASE).use { resp ->
            val root = JSONObject(resp.body?.readMusicMetadata().orEmpty())
            MusicOnlineProtocol.parseNeteaseQrPoll(root, resp.headers("Set-Cookie"))
        }
    }

    // ==================== 三平台搜索（单曲 + 歌手 + 酷狗公开歌单） ====================

    suspend fun search(store: Store, platform: MusicPlatform, keyword: String): OnlineSearchBundle =
        withContext(Dispatchers.IO) {
            val kw = keyword.trim()
            if (kw.isEmpty()) return@withContext OnlineSearchBundle(emptyList())
            guardedCall(platform) {
                when (platform) {
                    MusicPlatform.NETEASE -> searchNetease(store, kw)
                    MusicPlatform.KUGOU -> searchKugou(store, kw)
                    MusicPlatform.QQMUSIC -> searchQqMusic(store, kw)
                }
            }
        }

    private fun searchNetease(store: Store, kw: String): OnlineSearchBundle {
        val ck = readPlatformCookie(store, MusicPlatform.NETEASE)
        val songForm = FormBody.Builder()
            .add("s", kw)
            .add("type", "1")
            .add("offset", "0")
            .add("limit", "30")
            .build()
        val req = Request.Builder()
            .url("https://music.163.com/api/cloudsearch/pc")
            .header("User-Agent", MUSIC_WEB_USER_AGENT)
            .header("Referer", "https://music.163.com")
            .apply { if (ck.isNotEmpty()) header("Cookie", ck) }
            .post(songForm)
            .build()
        val songs = executeRequest(req, MusicPlatform.NETEASE).use { resp ->
            val root = JSONObject(resp.body?.readMusicMetadata().orEmpty())
            MusicOnlineProtocol.checkNeteaseCode(root)
            val arr = root.optJSONObject("result")?.optJSONArray("songs") ?: JSONArray()
            buildList {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let(MusicOnlineProtocol::parseNeteaseTrack)?.let(::add)
                }
            }
        }
        val artists = runCatching { searchNeteaseArtists(ck, kw) }.getOrDefault(emptyList())
        val incomplete = songs.filter { it.coverUrl.isBlank() || it.artist.isBlank() }
        val details = if (incomplete.isEmpty()) emptyMap() else {
            runCatching { fetchNeteaseSongDetails(ck, incomplete.map { it.id }) }.getOrDefault(emptyMap())
        }
        return OnlineSearchBundle(songs = songs.map { song -> song.withNeteaseDetail(details[song.id]) }, artists = artists)
    }

    private fun OnlineMusicTrack.withNeteaseDetail(detail: OnlineMusicTrack?): OnlineMusicTrack =
        if (detail == null) this else copy(
            artist = artist.ifBlank { detail.artist },
            album = album.ifBlank { detail.album },
            coverUrl = coverUrl.ifBlank { detail.coverUrl },
            coverFallbackUrls = (coverFallbackUrls + detail.coverUrl + detail.coverFallbackUrls)
                .filter { it.isNotBlank() && it != coverUrl.ifBlank { detail.coverUrl } }.distinct().take(3),
        )

    private fun searchNeteaseArtists(ck: String, kw: String): List<OnlineArtist> {
        val form = FormBody.Builder()
            .add("s", kw)
            .add("type", "100")
            .add("limit", "30")
            .add("offset", "0")
            .build()
        val req = Request.Builder()
            .url("https://music.163.com/api/search/get")
            .header("User-Agent", MUSIC_WEB_USER_AGENT)
            .header("Referer", "https://music.163.com/")
            .apply { if (ck.isNotEmpty()) header("Cookie", ck) }
            .post(form)
            .build()
        return executeRequest(req, MusicPlatform.NETEASE).use { resp ->
            val root = JSONObject(resp.body?.readMusicMetadata().orEmpty())
            MusicOnlineProtocol.checkNeteaseCode(root)
            val arr = root.optJSONObject("result")?.optJSONArray("artists") ?: return@use emptyList()
            val list = ArrayList<OnlineArtist>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val name = obj.optString("name", "").trim()
                val aliases = obj.optJSONArray("alias")
                val aliasMatch = aliases != null && (0 until aliases.length()).any {
                    MusicOnlineProtocol.matchesArtistName(aliases.optString(it, ""), kw)
                }
                if (!MusicOnlineProtocol.matchesArtistName(name, kw) && !aliasMatch) continue
                val id = obj.opt("id")?.toString()?.trim().orEmpty()
                if (id.isEmpty() || !id.all(Char::isDigit)) continue
                list.add(
                    OnlineArtist(
                        source = MusicPlatform.NETEASE,
                        id = id,
                        name = name,
                        avatarUrl = OnlineImageCache.sanitizeImageUrl(obj.optString("picUrl", "").ifBlank { obj.optString("img1v1Url", "") }),
                        brief = obj.optString("briefDesc", "").trim(),
                        fansCount = if (obj.has("fansSize") && !obj.isNull("fansSize")) obj.optLong("fansSize") else null,
                        songCount = if (obj.has("musicSize") && !obj.isNull("musicSize")) obj.optLong("musicSize") else null,
                        albumCount = if (obj.has("albumSize") && !obj.isNull("albumSize")) obj.optLong("albumSize") else null,
                        verified = obj.optBoolean("verified", false),
                    ),
                )
            }
            list.distinctBy { it.id }.sortedWith(
                compareByDescending<OnlineArtist> { it.verified }
                    .thenByDescending { it.fansCount ?: 0L }
                    .thenByDescending { it.albumCount ?: 0L },
            )
        }
    }

    private suspend fun searchKugou(store: Store, kw: String): OnlineSearchBundle {
        val ck = readPlatformCookie(store, MusicPlatform.KUGOU)
        val stableMid = MusicAccountVault.stableKugouMid(store)
        val songJson = executeKugouSearch(ck, stableMid, "/v2/search/song", kw, 40)
        val songArr = songJson.optJSONObject("data")?.optJSONArray("lists") ?: JSONArray()
        val songs = buildList {
            for (i in 0 until songArr.length()) {
                songArr.optJSONObject(i)?.let(MusicOnlineProtocol::parseKugouTrack)?.let(::add)
            }
        }
        val artists = runCatching {
            val aJson = executeKugouSearch(ck, stableMid, "/v1/search/author", kw, 20)
            val arr = aJson.optJSONObject("data")?.optJSONArray("lists") ?: JSONArray()
            buildList {
                for (i in 0 until arr.length()) {
                    val v = arr.optJSONObject(i) ?: continue
                    val name = MusicOnlineProtocol.cleanHtmlEntities(v.optString("AuthorName", "")).trim()
                    if (!MusicOnlineProtocol.matchesArtistName(name, kw)) continue
                    val id = v.opt("AuthorId")?.toString()?.trim().orEmpty()
                    if (id.isEmpty()) continue
                    add(
                        OnlineArtist(
                            source = MusicPlatform.KUGOU,
                            id = id,
                            name = name,
                            avatarUrl = OnlineImageCache.sanitizeImageUrl(v.optString("Avatar", "").replace("{size}", "480")),
                            brief = MusicOnlineProtocol.cleanHtmlEntities(v.optString("Auxiliary", "")),
                            fansCount = v.optLong("FansNum", -1L).takeIf { it >= 0L },
                            songCount = v.optLong("AudioCount", -1L).takeIf { it >= 0L },
                            albumCount = v.optLong("AlbumCount", -1L).takeIf { it >= 0L },
                            verified = v.optInt("IsSettledAuthor", 0) == 1 && v.optInt("IsReal", 0) == 1,
                        ),
                    )
                }
            }.sortedWith(compareByDescending<OnlineArtist> { it.verified }.thenByDescending { it.fansCount ?: 0L })
        }.getOrDefault(emptyList())

        val playlists = runCatching {
            val pJson = executeKugouSearch(ck, stableMid, "/v1/search/special", kw, 20)
            val arr = pJson.optJSONObject("data")?.optJSONArray("lists") ?: JSONArray()
            buildList {
                for (i in 0 until arr.length()) {
                    val v = arr.optJSONObject(i) ?: continue
                    val id = v.opt("specialid")?.toString()?.trim().orEmpty()
                    if (id.isEmpty() || !id.all(Char::isDigit)) continue
                    add(
                        OnlinePlaylist(
                            source = MusicPlatform.KUGOU,
                            id = id,
                            name = MusicOnlineProtocol.cleanHtmlEntities(v.optString("specialname", "")).trim(),
                            trackCount = v.optLong("song_count", 0L).coerceAtLeast(0L),
                            coverUrl = OnlineImageCache.sanitizeImageUrl(v.optString("img", "").replace("{size}", "480")),
                            creator = MusicOnlineProtocol.cleanHtmlEntities(v.optString("nickname", "")),
                            playCount = v.optLong("total_play_count", -1L).takeIf { it >= 0L },
                        ),
                    )
                }
            }
        }.getOrDefault(emptyList())

        return OnlineSearchBundle(songs = songs, artists = artists, playlists = playlists)
    }

    private fun executeKugouGet(
        cookie: String,
        stableMid: String,
        host: String,
        path: String,
        extra: Map<String, String>,
    ): JSONObject {
        val fields = MusicAccountPolicy.parseKugouFields(cookie)
        val mid = fields["kg_mid"]?.takeIf(String::isNotBlank) ?: stableMid
        val params = TreeMap<String, String>().apply {
            put("srcappid", "2919")
            put("appid", "1014")
            put("clientver", "20000")
            put("clienttime", System.currentTimeMillis().toString())
            put("mid", mid)
            put("uuid", mid)
            put("dfid", fields["kg_dfid"]?.takeIf(String::isNotBlank) ?: "-")
            put("userid", fields["KugooID"]?.takeIf(String::isNotBlank) ?: "0")
            put("token", fields["t"].orEmpty())
            putAll(extra)
        }
        params["signature"] = MusicOnlineProtocol.signKugouParams(params)
        val urlBuilder = "https://$host$path".toHttpUrl().newBuilder()
        params.forEach { (k, v) -> urlBuilder.addQueryParameter(k, v) }
        val req = Request.Builder()
            .url(urlBuilder.build())
            .header("User-Agent", MUSIC_WEB_USER_AGENT)
            .header("Referer", "https://www.kugou.com/")
            .get()
            .build()
        return executeRequest(req, MusicPlatform.KUGOU).use { resp ->
            MusicOnlineProtocol.parseKugouJsonBody(resp.body?.readMusicMetadata().orEmpty())
        }
    }

    private fun executeKugouSearch(cookie: String, stableMid: String, path: String, kw: String, size: Int): JSONObject =
        executeKugouGet(
            cookie = cookie,
            stableMid = stableMid,
            host = "complexsearch.kugou.com",
            path = path,
            extra = mapOf(
                "keyword" to kw,
                "page" to "1",
                "pagesize" to size.toString(),
                "platform" to "WebFilter",
                "iscorrection" to "1",
                "privilege_filter" to "0",
                "filter" to "10",
                "callback" to KUGOU_JSONP,
            ),
        )

    private fun searchQqMusic(store: Store, kw: String): OnlineSearchBundle {
        val auth = readPlatformCookie(store, MusicPlatform.QQMUSIC)
            .takeIf(String::isNotEmpty)
            ?.let { MusicAccountPolicy.parseQqCredentials(it).getOrNull() }
        val searchId = (kotlin.math.abs(UUID.randomUUID().leastSignificantBits) % 10_000_000_000_000_000L).toString()
        val param = JSONObject().apply {
            put("query", kw)
            put("page_num", 1)
            put("num_per_page", 30)
            put("search_type", 0)
            put("remoteplace", "yqq.yqq.yqq")
            put("searchid", searchId)
        }

        // 先无签 musicu.fcg，受限最多重试 1 次 legacyZzb，仍受限降级官方 smartbox
        var songs = emptyList<OnlineMusicTrack>()
        var usedFallback = false
        for (zzb in listOf(false, true)) {
            val attempt = runCatching {
                val (_, root) = executeQqRpc(
                    module = "music.search.SearchCgiService",
                    method = "DoSearchForQQMusicDesktop",
                    param = param,
                    auth = auth,
                    signingZzb = zzb,
                    commMode = "web",
                )
                val payload = MusicOnlineProtocol.extractQqPayload(root)
                val list = payload.optJSONObject("body")?.optJSONObject("song")?.optJSONArray("list") ?: JSONArray()
                buildList {
                    for (i in 0 until list.length()) {
                        list.optJSONObject(i)?.let(MusicOnlineProtocol::parseQqTrack)?.let(::add)
                    }
                }
            }
            if (attempt.isSuccess && attempt.getOrDefault(emptyList()).isNotEmpty()) {
                songs = attempt.getOrThrow()
                break
            }
        }

        val smartbox = runCatching { fetchQqSmartbox(kw) }.getOrNull()
        if (songs.isEmpty() && smartbox != null) {
            usedFallback = true
            val arr = smartbox.optJSONObject("data")?.optJSONObject("song")?.optJSONArray("itemlist") ?: JSONArray()
            songs = buildList {
                for (i in 0 until arr.length()) {
                    val row = arr.optJSONObject(i) ?: continue
                    val mid = row.optString("mid", "").trim()
                    val name = row.optString("name", "").trim()
                    if (mid.isEmpty() || name.isEmpty() || !mid.all(Char::isLetterOrDigit)) continue
                    add(
                        OnlineMusicTrack(
                            source = MusicTrackSource.QQMUSIC,
                            id = mid,
                            title = name,
                            artist = row.optString("singer", "").trim(),
                        ),
                    )
                }
            }
        }

        val artists = smartbox?.optJSONObject("data")?.optJSONObject("singer")?.optJSONArray("itemlist")?.let { arr ->
            buildList {
                for (i in 0 until arr.length()) {
                    val v = arr.optJSONObject(i) ?: continue
                    val name = v.optString("name", "").trim()
                    val mid = v.optString("mid", "").trim()
                    if (mid.isEmpty() || !mid.all(Char::isLetterOrDigit) || !MusicOnlineProtocol.matchesArtistName(name, kw)) continue
                    add(
                        OnlineArtist(
                            source = MusicPlatform.QQMUSIC,
                            id = mid,
                            name = name,
                            avatarUrl = "https://y.gtimg.cn/music/photo_new/T001R300x300M000$mid.jpg",
                        ),
                    )
                }
            }
        }.orEmpty()

        val notice = if (usedFallback && songs.isNotEmpty()) {
            "当前展示 QQ 音乐官方候选搜索结果；登录并验证 QQ 音乐账号后可获得完整曲库信息。"
        } else ""
        return OnlineSearchBundle(songs = songs, artists = artists, notice = notice)
    }

    private fun fetchQqSmartbox(kw: String): JSONObject {
        val url = "https://c.y.qq.com/splcloud/fcgi-bin/smartbox_new.fcg".toHttpUrl().newBuilder()
            .addQueryParameter("format", "json")
            .addQueryParameter("hostUin", "0")
            .addQueryParameter("is_xml", "0")
            .addQueryParameter("key", kw)
            .build()
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", MUSIC_WEB_USER_AGENT)
            .header("Referer", "https://y.qq.com/")
            .get()
            .build()
        return executeRequest(req, MusicPlatform.QQMUSIC).use { resp ->
            JSONObject(resp.body?.readMusicMetadata().orEmpty())
        }
    }

    private fun executeQqRpc(
        module: String,
        method: String,
        param: JSONObject,
        auth: MusicAccountPolicy.QqCredentials?,
        signingZzb: Boolean,
        commMode: String, // "web" | "vkey" | "account"
        tmeLoginTypeAsInt: Boolean = false,
    ): Pair<List<String>, JSONObject> {
        val comm = when (commMode) {
            "web" -> JSONObject().apply {
                put("ct", 24)
                put("cv", 4747474)
                put("format", "json")
                put("inCharset", "utf-8")
                put("outCharset", "utf-8")
                put("notice", 0)
                put("platform", "yqq.json")
                put("needNewCode", 1)
                put("uin", 0)
                put("g_tk", 5381)
                put("g_tk_new_20200303", 5381)
            }
            "vkey" -> JSONObject().apply {
                put("ct", 19)
                put("cv", 13020508)
                put("format", "json")
                put("inCharset", "utf-8")
                put("outCharset", "utf-8")
                put("uid", "0")
                put("uin", "0")
                put("tmeAppID", "qqmusic")
            }
            else -> JSONObject().apply {
                put("ct", 11)
                put("cv", 13020508)
                put("format", "json")
                put("inCharset", "utf-8")
                put("outCharset", "utf-8")
                put("uid", "0")
                put("uin", "0")
                put("tmeAppID", "qqmusic")
            }
        }
        if (auth != null) {
            comm.put("uid", auth.uin)
            comm.put("uin", auth.uin)
            comm.put("qq", auth.uin)
            comm.put("loginUin", auth.uin)
            comm.put("authst", auth.key)
            val loginTypeValue: Any = if (tmeLoginTypeAsInt) (auth.loginType.toIntOrNull() ?: 2) else auth.loginType
            comm.put("tmeLoginType", loginTypeValue)
            comm.put("g_tk", auth.gtk())
            comm.put("g_tk_new_20200303", auth.gtk())
        }
        val envelope = JSONObject().apply {
            put("comm", comm)
            put(
                "req_0",
                JSONObject().apply {
                    put("module", module)
                    put("method", method)
                    put("param", param)
                },
            )
        }
        val bodyStr = envelope.toString()
        val urlBuilder = (if (signingZzb) "https://u.y.qq.com/cgi-bin/musics.fcg" else "https://u.y.qq.com/cgi-bin/musicu.fcg")
            .toHttpUrl().newBuilder()
        if (signingZzb) {
            urlBuilder.addQueryParameter("sign", MusicOnlineProtocol.qqLegacyZzbSign(bodyStr))
        }
        val req = Request.Builder()
            .url(urlBuilder.build())
            .header("User-Agent", MUSIC_WEB_USER_AGENT)
            .header("Referer", "https://y.qq.com/")
            .header("Origin", "https://y.qq.com")
            .apply { if (auth != null) header("Cookie", auth.cookie) }
            .post(bodyStr.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        return executeRequest(req, MusicPlatform.QQMUSIC).use { resp ->
            val headers = resp.headers("Set-Cookie")
            val json = runCatching { JSONObject(resp.body?.readMusicMetadata().orEmpty()) }
                .getOrElse { throw MusicApiException(MusicErrorCode.INVALID_RESPONSE, "QQ 音乐响应不是有效 JSON") }
            headers to json
        }
    }

    // ==================== 歌手详情与热门歌曲 ====================

    suspend fun fetchArtistProfile(
        store: Store,
        artist: OnlineArtist,
    ): Pair<OnlineArtist, List<OnlineMusicTrack>> = withContext(Dispatchers.IO) {
        guardedCall(artist.source) {
            when (artist.source) {
                MusicPlatform.NETEASE -> {
                    val ck = readPlatformCookie(store, MusicPlatform.NETEASE)
                    val detail = runCatching {
                        val req = Request.Builder()
                            .url("https://music.163.com/api/artist/head/info/get")
                            .header("User-Agent", MUSIC_WEB_USER_AGENT)
                            .header("Referer", "https://music.163.com/")
                            .apply { if (ck.isNotEmpty()) header("Cookie", ck) }
                            .post(FormBody.Builder().add("id", artist.id).build())
                            .build()
                        executeRequest(req, MusicPlatform.NETEASE).use { resp ->
                            val root = JSONObject(resp.body?.readMusicMetadata().orEmpty())
                            MusicOnlineProtocol.checkNeteaseCode(root)
                            val obj = root.optJSONObject("data")?.optJSONObject("artist") ?: return@use artist
                            artist.copy(
                                name = obj.optString("name", artist.name).ifBlank { artist.name },
                                avatarUrl = OnlineImageCache.sanitizeImageUrl(obj.optString("avatar", "").ifBlank { obj.optString("picUrl", "") })
                                    .ifBlank { artist.avatarUrl },
                                brief = obj.optString("briefDesc", artist.brief),
                                songCount = obj.optLong("musicSize", -1L).takeIf { it >= 0L } ?: artist.songCount,
                                albumCount = obj.optLong("albumSize", -1L).takeIf { it >= 0L } ?: artist.albumCount,
                            )
                        }
                    }.getOrDefault(artist)

                    val songsReq = Request.Builder()
                        .url("https://music.163.com/api/artist/top/song")
                        .header("User-Agent", MUSIC_WEB_USER_AGENT)
                        .header("Referer", "https://music.163.com/")
                        .apply { if (ck.isNotEmpty()) header("Cookie", ck) }
                        .post(FormBody.Builder().add("id", artist.id).build())
                        .build()
                    val songs = executeRequest(songsReq, MusicPlatform.NETEASE).use { resp ->
                        val root = JSONObject(resp.body?.readMusicMetadata().orEmpty())
                        MusicOnlineProtocol.checkNeteaseCode(root)
                        val arr = root.optJSONArray("songs") ?: JSONArray()
                        buildList {
                            for (i in 0 until arr.length()) {
                                arr.optJSONObject(i)?.let(MusicOnlineProtocol::parseNeteaseTrack)?.let(::add)
                            }
                        }.distinctBy { it.id }
                    }
                    detail to songs
                }

                MusicPlatform.KUGOU -> {
                    val ck = readPlatformCookie(store, MusicPlatform.KUGOU)
                    val mid = MusicAccountVault.stableKugouMid(store)
                    val songJson = executeKugouSearch(ck, mid, "/v2/search/song", artist.name, 50)
                    val arr = songJson.optJSONObject("data")?.optJSONArray("lists") ?: JSONArray()
                    val songs = buildList {
                        for (i in 0 until arr.length()) {
                            val row = arr.optJSONObject(i) ?: continue
                            val ids = row.optJSONArray("SingerId")
                            val matched = ids != null && (0 until ids.length()).any { ids.opt(it)?.toString() == artist.id }
                            if (matched) MusicOnlineProtocol.parseKugouTrack(row)?.let(::add)
                        }
                    }
                    artist to songs
                }

                MusicPlatform.QQMUSIC -> {
                    val detail = runCatching {
                        val (_, root) = executeQqRpc(
                            module = "music.musichallSinger.SingerInfoInter",
                            method = "GetSingerDetail",
                            param = JSONObject().apply {
                                put("singer_mids", JSONArray().put(artist.id))
                                put("ex_singer", 1)
                                put("wiki_singer", 1)
                                put("group_singer", 0)
                                put("pic", 1)
                                put("photos", 0)
                            },
                            auth = null,
                            signingZzb = false,
                            commMode = "web",
                        )
                        val rows = MusicOnlineProtocol.extractQqPayload(root).optJSONArray("singer_list")
                        val v = (0 until (rows?.length() ?: 0)).mapNotNull { rows?.optJSONObject(it) }
                            .firstOrNull { it.optJSONObject("basic_info")?.optString("singer_mid") == artist.id }
                        if (v != null) {
                            artist.copy(
                                name = v.optJSONObject("basic_info")?.optString("name", artist.name)?.ifBlank { artist.name } ?: artist.name,
                                brief = v.optJSONObject("ex_info")?.optString("desc", "").orEmpty().ifBlank { artist.brief },
                            )
                        } else artist
                    }.getOrDefault(artist)

                    val (_, songsRoot) = executeQqRpc(
                        module = "musichall.song_list_server",
                        method = "GetSingerSongList",
                        param = JSONObject().apply {
                            put("singerMid", artist.id)
                            put("order", 1)
                            put("begin", 0)
                            put("num", 50)
                        },
                        auth = null,
                        signingZzb = false,
                        commMode = "web",
                    )
                    val list = MusicOnlineProtocol.extractQqPayload(songsRoot).optJSONArray("songList") ?: JSONArray()
                    val songs = buildList {
                        for (i in 0 until list.length()) {
                            list.optJSONObject(i)?.optJSONObject("songInfo")
                                ?.let(MusicOnlineProtocol::parseQqTrack)?.let(::add)
                        }
                    }
                    detail to songs
                }
            }
        }
    }

    // ==================== 个人在线歌单列表与详情 ====================

    suspend fun fetchUserPlaylists(store: Store, platform: MusicPlatform): List<OnlinePlaylist> =
        withContext(Dispatchers.IO) {
            guardedCall(platform) {
                when (platform) {
                    MusicPlatform.NETEASE -> fetchNeteaseUserPlaylists(store)
                    MusicPlatform.KUGOU -> fetchKugouUserPlaylists(store)
                    MusicPlatform.QQMUSIC -> fetchQqUserPlaylists(store)
                }
            }
        }

    private fun fetchNeteaseUserPlaylists(store: Store): List<OnlinePlaylist> {
        val ck = readPlatformCookie(store, MusicPlatform.NETEASE)
        if (ck.isEmpty()) throw MusicApiException(MusicErrorCode.NOT_LOGGED_IN, "请先登录网易云音乐账号")
        val accReq = Request.Builder()
            .url("https://music.163.com/api/nuser/account/get")
            .header("User-Agent", MUSIC_WEB_USER_AGENT)
            .header("Referer", "https://music.163.com")
            .header("Cookie", ck)
            .post("".toRequestBody(null))
            .build()
        val uid = executeRequest(accReq, MusicPlatform.NETEASE).use { resp ->
            val root = JSONObject(resp.body?.readMusicMetadata().orEmpty())
            MusicOnlineProtocol.checkNeteaseCode(root)
            val id = root.optJSONObject("profile")?.optLong("userId", 0L) ?: 0L
            if (id <= 0L) throw MusicApiException(MusicErrorCode.NOT_LOGGED_IN, "网易云会话已过期，请重新登录")
            id.toString()
        }
        val listReq = Request.Builder()
            .url("https://music.163.com/api/user/playlist?uid=$uid&limit=40")
            .header("User-Agent", MUSIC_WEB_USER_AGENT)
            .header("Referer", "https://music.163.com")
            .header("Cookie", ck)
            .get()
            .build()
        return executeRequest(listReq, MusicPlatform.NETEASE).use { resp ->
            val root = JSONObject(resp.body?.readMusicMetadata().orEmpty())
            MusicOnlineProtocol.checkNeteaseCode(root)
            val arr = root.optJSONArray("playlist") ?: return@use emptyList()
            buildList {
                for (i in 0 until arr.length()) {
                    val row = arr.optJSONObject(i) ?: continue
                    val id = row.opt("id")?.toString()?.trim().orEmpty()
                    val name = row.optString("name", "").trim()
                    if (id.isEmpty() || name.isEmpty()) continue
                    add(
                        OnlinePlaylist(
                            source = MusicPlatform.NETEASE,
                            id = id,
                            name = name,
                            trackCount = row.optLong("trackCount", 0L).coerceAtLeast(0L),
                            coverUrl = MusicOnlineProtocol.neteaseCover(row, "coverImgUrl", "picUrl", "coverUrl"),
                            creator = row.optJSONObject("creator")?.optString("nickname", "").orEmpty(),
                            playCount = row.optLong("playCount", -1L).takeIf { it >= 0L },
                        ),
                    )
                }
            }
        }
    }

    private suspend fun fetchKugouUserPlaylists(store: Store): List<OnlinePlaylist> {
        val ck = readPlatformCookie(store, MusicPlatform.KUGOU)
        val fields = MusicAccountPolicy.parseKugouFields(ck)
        val user = fields["KugooID"]?.toLongOrNull()?.takeIf { it > 0L }
        val token = fields["t"]?.takeIf(String::isNotEmpty)
        if (user == null || token == null) {
            throw MusicApiException(MusicErrorCode.NOT_LOGGED_IN, "请先登录酷狗音乐账号，再同步个人歌单")
        }
        val mid = fields["kg_mid"]?.takeIf(String::isNotBlank) ?: MusicAccountVault.stableKugouMid(store)
        val dfid = fields["kg_dfid"]?.takeIf(String::isNotBlank) ?: "-"
        val data = executeKugouCloudPost(
            path = "/v7/get_all_list",
            bodyObj = JSONObject().put("total_ver", 0).put("type", 2).put("page", 1).put("pagesize", 50),
            user = user,
            token = token,
            mid = mid,
            dfid = dfid,
        )
        val rows = data.optJSONArray("info") ?: return emptyList()
        return buildList {
            for (i in 0 until rows.length()) {
                val v = rows.optJSONObject(i) ?: continue
                if (v.optInt("is_del", 0) != 0 || v.optInt("type", -1) != 0) continue
                val listId = v.optLong("listid", -1L)
                val name = MusicOnlineProtocol.cleanHtmlEntities(v.optString("name", "")).trim()
                if (listId < 0L || name.isEmpty()) continue
                add(
                    OnlinePlaylist(
                        source = MusicPlatform.KUGOU,
                        id = "cloud_$listId",
                        name = name,
                        trackCount = v.optLong("count", 0L).coerceAtLeast(0L),
                        coverUrl = OnlineImageCache.sanitizeImageUrl(v.optString("pic", "").replace("{size}", "480")),
                        creator = MusicOnlineProtocol.cleanHtmlEntities(v.optString("list_create_username", "")),
                    ),
                )
            }
        }
    }

    private fun executeKugouCloudPost(
        path: String,
        bodyObj: JSONObject,
        user: Long,
        token: String,
        mid: String,
        dfid: String,
    ): JSONObject {
        bodyObj.put("userid", user)
        bodyObj.put("token", token)
        val bodyStr = bodyObj.toString()
        val stamp = System.currentTimeMillis().toString()
        val params = TreeMap<String, String>().apply {
            put("appid", "1014")
            put("srcappid", "2919")
            put("clientver", "20000")
            put("clienttime", stamp)
            put("uuid", stamp)
            put("mid", mid)
            put("plat", "1")
            put("dfid", dfid)
            put("userid", user.toString())
            put("token", token)
        }
        params["signature"] = MusicOnlineProtocol.signKugouParams(params, bodyStr)
        val urlBuilder = "https://gateway.kugou.com$path".toHttpUrl().newBuilder()
        params.forEach { (k, v) -> urlBuilder.addQueryParameter(k, v) }
        val req = Request.Builder()
            .url(urlBuilder.build())
            .header("User-Agent", MUSIC_WEB_USER_AGENT)
            .header("Referer", "https://www.kugou.com/")
            .header("x-router", "cloudlist.service.kugou.com")
            .post(bodyStr.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        return executeRequest(req, MusicPlatform.KUGOU).use { resp ->
            val raw = JSONObject(resp.body?.readMusicMetadata().orEmpty())
            val errCode = raw.optInt("error_code", -1)
            if (errCode == 20017 || errCode == 20028) {
                throw MusicApiException(MusicErrorCode.NOT_LOGGED_IN, "酷狗个人歌单需要有效会话，请重新登录")
            }
            if (raw.optInt("status", 0) != 1 || errCode != 0) {
                throw MusicApiException(MusicErrorCode.UPSTREAM_REJECTED, "酷狗暂未返回个人歌单，请稍后重试")
            }
            raw.optJSONObject("data") ?: throw MusicApiException(MusicErrorCode.INVALID_RESPONSE, "酷狗个人歌单数据缺失")
        }
    }

    private fun parseQqPlaylistArray(arr: JSONArray?): List<OnlinePlaylist> {
        if (arr == null || arr.length() == 0) return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let(MusicOnlineProtocol::parseQqPlaylistRow)?.let(::add)
            }
        }
    }

    private inline fun runQqRouteProbe(
        route: String,
        probes: MutableList<QqRouteProbe>,
        block: () -> Pair<String, List<OnlinePlaylist>>,
    ): List<OnlinePlaylist> = try {
        val (status, rows) = block()
        probes += QqRouteProbe(
            route = route,
            status = status,
            total = rows.size,
            nonEmpty = rows.count { it.trackCount > 0L },
        )
        rows
    } catch (e: MusicApiException) {
        val status = if (e.code == MusicErrorCode.SERVICE_ERROR) {
            Regex("""code (-?\d+)""").find(e.message ?: "")?.let { "code=${it.groupValues[1]}" } ?: e.code.name
        } else {
            e.code.name
        }
        probes += QqRouteProbe(route = route, status = status, total = 0, nonEmpty = 0)
        emptyList()
    } catch (_: JSONException) {
        probes += QqRouteProbe(route = route, status = "JSON_ERR", total = 0, nonEmpty = 0)
        emptyList()
    } catch (_: IOException) {
        probes += QqRouteProbe(route = route, status = "IO_ERR", total = 0, nonEmpty = 0)
        emptyList()
    }

    private fun fetchQqCreatedDissFallback(
        auth: MusicAccountPolicy.QqCredentials,
        resolvedEuin: String = "",
    ): Pair<String, List<OnlinePlaylist>> {
        val activeEuin = resolvedEuin.ifBlank { auth.euin }
        val url = "https://c.y.qq.com/rsc/fcgi-bin/fcg_user_created_diss".toHttpUrl().newBuilder()
            .addQueryParameter("hostuin", auth.uin)
            .addQueryParameter("sin", "0")
            .addQueryParameter("size", "200")
            .addQueryParameter("g_tk", auth.cgiGtk().toString())
            .addQueryParameter("loginUin", auth.uin)
            .addQueryParameter("format", "json")
            .addQueryParameter("inCharset", "utf-8")
            .addQueryParameter("outCharset", "utf-8")
            .addQueryParameter("notice", "0")
            .addQueryParameter("platform", "yqq.json")
            .addQueryParameter("needNewCode", "0")
            .apply { if (activeEuin.isNotEmpty()) addQueryParameter("euin", activeEuin) }
            .build()
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", MUSIC_WEB_USER_AGENT)
            .header("Referer", "https://y.qq.com/n/ryqq/profile")
            .header("Origin", "https://y.qq.com")
            .header("Cookie", auth.cookie)
            .get()
            .build()
        return executeRequest(req, MusicPlatform.QQMUSIC).use { resp ->
            val root = MusicOnlineProtocol.parseQqJsonBody(resp.body?.readMusicMetadata().orEmpty())
            val code = root.optInt("code", -1)
            if (code != 0) return@use "code=$code" to emptyList()
            val data = root.optJSONObject("data") ?: return@use "no_data" to emptyList()
            val hostNick = MusicOnlineProtocol.cleanHtmlEntities(data.optString("hostname", "")).trim()
            val rows = parseQqPlaylistArray(data.optJSONArray("disslist")).map { pl ->
                if (pl.creator.isBlank() && hostNick.isNotEmpty()) pl.copy(creator = hostNick) else pl
            }
            "ok" to rows
        }
    }

    private fun fetchQqProfileHomepageFallback(
        auth: MusicAccountPolicy.QqCredentials,
        resolvedEuin: String = "",
    ): Pair<String, List<OnlinePlaylist>> {
        val activeEuin = resolvedEuin.ifBlank { auth.euin }
        val url = "https://c.y.qq.com/rsc/fcgi-bin/fcg_get_profile_homepage.fcg".toHttpUrl().newBuilder()
            .addQueryParameter("cid", "205360838")
            .addQueryParameter("userid", auth.uin)
            .addQueryParameter("reqfrom", "1")
            .addQueryParameter("reqtype", "0")
            .addQueryParameter("g_tk", auth.cgiGtk().toString())
            .addQueryParameter("loginUin", auth.uin)
            .addQueryParameter("hostUin", "0")
            .addQueryParameter("format", "json")
            .addQueryParameter("inCharset", "utf-8")
            .addQueryParameter("outCharset", "utf-8")
            .addQueryParameter("platform", "yqq.json")
            .addQueryParameter("needNewCode", "0")
            .apply { if (activeEuin.isNotEmpty()) addQueryParameter("euin", activeEuin) }
            .build()
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", MUSIC_WEB_USER_AGENT)
            .header("Referer", "https://y.qq.com/n/ryqq/profile")
            .header("Origin", "https://y.qq.com")
            .header("Cookie", auth.cookie)
            .get()
            .build()
        return executeRequest(req, MusicPlatform.QQMUSIC).use { resp ->
            val root = MusicOnlineProtocol.parseQqJsonBody(resp.body?.readMusicMetadata().orEmpty())
            val code = root.optInt("code", -1)
            if (code != 0) return@use "code=$code" to emptyList()
            val data = root.optJSONObject("data") ?: return@use "no_data" to emptyList()
            val nick = MusicOnlineProtocol.cleanHtmlEntities(data.optJSONObject("creator")?.optString("nick", "").orEmpty()).trim()
            val myMusic = data.optJSONArray("mymusic")?.let { arr ->
                buildList {
                    for (i in 0 until arr.length()) {
                        val row = arr.optJSONObject(i) ?: continue
                        val rawId = row.opt("id")?.toString()?.trim()?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) } ?: continue
                        val dirId = if (row.has("dirid") && !row.isNull("dirid")) row.optInt("dirid", -1) else -1
                        val num = row.optLong("num0", 0L).coerceAtLeast(0L)
                        val id = if (rawId == "0" && dirId == 201 && num > 0L) "dir:201" else if (rawId != "0") rawId else continue
                        val title = MusicOnlineProtocol.cleanHtmlEntities(row.optString("title", "我喜欢")).trim().ifEmpty { "我喜欢" }
                        val cover = OnlineImageCache.sanitizeImageUrl(row.optString("laypic", "").ifBlank { row.optString("picurl", "") })
                        add(OnlinePlaylist(MusicPlatform.QQMUSIC, id, title, num, cover, nick))
                    }
                }
            }.orEmpty()
            val myDiss = parseQqPlaylistArray(data.optJSONObject("mydiss")?.optJSONArray("list")).map { pl ->
                if (pl.creator.isBlank() && nick.isNotEmpty()) pl.copy(creator = nick) else pl
            }
            "ok" to (myMusic + myDiss)
        }
    }

    private fun fetchQqLikedDir201Playlist(
        auth: MusicAccountPolicy.QqCredentials,
        resolvedEuin: String = "",
    ): Pair<String, List<OnlinePlaylist>> {
        val activeEuin = resolvedEuin.ifBlank { auth.euin }
        val (_, root) = executeQqRpc(
            module = "music.srfDissInfo.aiDissInfo",
            method = "CgiGetDiss",
            param = JSONObject().apply {
                put("dirid", 201)
                put("disstid", 0)
                put("uin", auth.uin)
                if (activeEuin.isNotEmpty()) put("enc_host_uin", activeEuin)
                put("userinfo", 1)
                put("tag", 1)
                put("orderlist", 1)
                put("song_begin", 0)
                put("song_num", 50)
                put("onlysonglist", 0)
            },
            auth = auth,
            signingZzb = false,
            commMode = "web",
            tmeLoginTypeAsInt = true,
        )
        val data = MusicOnlineProtocol.extractQqPayload(root)
        val dirinfo = data.optJSONObject("dirinfo")
        val list = data.optJSONArray("songlist")
        val total = maxOf(
            dirinfo?.optLong("songnum", 0L) ?: 0L,
            data.optLong("total_song_num", 0L),
            list?.length()?.toLong() ?: 0L,
        )
        if (dirinfo == null && total <= 0L) return "empty" to emptyList()
        val tid = listOf("tid", "id", "dissid").firstNotNullOfOrNull { k ->
            dirinfo?.opt(k)?.toString()?.trim()?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) && it != "0" }
        }
        val id = tid ?: if (total > 0L) "dir:201" else return "empty" to emptyList()
        val title = MusicOnlineProtocol.cleanHtmlEntities(
            dirinfo?.optString("title", "").orEmpty().ifBlank { dirinfo?.optString("dirName", "").orEmpty() },
        ).trim().ifEmpty { "我喜欢" }
        val cover = OnlineImageCache.sanitizeImageUrl(dirinfo?.optString("picurl", "").orEmpty())
        val creator = MusicOnlineProtocol.cleanHtmlEntities(dirinfo?.optJSONObject("creator")?.optString("nick", "").orEmpty()).trim()
        return "ok" to listOf(OnlinePlaylist(MusicPlatform.QQMUSIC, id, title, total, cover, creator))
    }

    private fun fetchQqFavPlaylists(auth: MusicAccountPolicy.QqCredentials): Pair<String, List<OnlinePlaylist>> {
        val (_, root) = executeQqRpc(
            module = "music.musicasset.PlaylistFavRead",
            method = "GetPlaylistFavInfo",
            param = JSONObject().put("uin", auth.uin).put("iStart", 0).put("iNum", 100),
            auth = auth,
            signingZzb = false,
            commMode = "web",
            tmeLoginTypeAsInt = true,
        )
        val payload = MusicOnlineProtocol.extractQqPayload(root)
        val rows = parseQqPlaylistArray(payload.optJSONArray("v_playlist") ?: payload.optJSONArray("v_list"))
        return "ok" to rows
    }

    private fun fetchQqFavDissFallback(
        auth: MusicAccountPolicy.QqCredentials,
        resolvedEuin: String = "",
    ): Pair<String, List<OnlinePlaylist>> {
        val activeEuin = resolvedEuin.ifBlank { auth.euin }
        val url = "https://c.y.qq.com/fav/fcgi-bin/fcg_get_profile_order_asset.fcg".toHttpUrl().newBuilder()
            .addQueryParameter("loginUin", auth.uin)
            .addQueryParameter("hostUin", "0")
            .addQueryParameter("format", "json")
            .addQueryParameter("inCharset", "utf-8")
            .addQueryParameter("outCharset", "utf-8")
            .addQueryParameter("notice", "0")
            .addQueryParameter("platform", "yqq.json")
            .addQueryParameter("needNewCode", "0")
            .addQueryParameter("ct", "20")
            .addQueryParameter("cid", "205360956")
            .addQueryParameter("userid", auth.uin)
            .addQueryParameter("reqtype", "3")
            .addQueryParameter("sin", "0")
            .addQueryParameter("ein", "100")
            .addQueryParameter("g_tk", auth.cgiGtk().toString())
            .apply { if (activeEuin.isNotEmpty()) addQueryParameter("euin", activeEuin) }
            .build()
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", MUSIC_WEB_USER_AGENT)
            .header("Referer", "https://y.qq.com/n/ryqq/profile")
            .header("Origin", "https://y.qq.com")
            .header("Cookie", auth.cookie)
            .get()
            .build()
        return executeRequest(req, MusicPlatform.QQMUSIC).use { resp ->
            val root = MusicOnlineProtocol.parseQqJsonBody(resp.body?.readMusicMetadata().orEmpty())
            val code = root.optInt("code", -1)
            if (code != 0) return@use "code=$code" to emptyList()
            val data = root.optJSONObject("data") ?: return@use "no_data" to emptyList()
            val rows = parseQqPlaylistArray(data.optJSONArray("cdlist") ?: data.optJSONArray("disslist"))
            "ok" to rows
        }
    }

    private fun fetchQqUserPlaylists(store: Store): List<OnlinePlaylist> {
        val ck = readPlatformCookie(store, MusicPlatform.QQMUSIC)
        if (ck.isEmpty()) throw MusicApiException(MusicErrorCode.NOT_LOGGED_IN, "请先登录 QQ 音乐账号，再同步个人歌单")
        val auth = MusicAccountPolicy.parseQqCredentials(ck).getOrThrow()
        val resolvedEuin = auth.euin.ifBlank {
            runCatching {
                val (_, infoRoot) = fetchQqLoginUserInfo(auth)
                MusicOnlineProtocol.extractQqEuin(infoRoot)
            }.getOrDefault("")
        }
        val probes = ArrayList<QqRouteProbe>(7)
        var primaryError: MusicApiException? = null
        try {
            val primary = try {
                val (_, root) = executeQqRpc(
                    module = "music.musicasset.PlaylistBaseRead",
                    method = "GetPlaylistByUin",
                    param = JSONObject().put("uin", auth.uin).put("bWithoutStatus", false),
                    auth = auth,
                    signingZzb = false,
                    commMode = "web",
                    tmeLoginTypeAsInt = true,
                )
                val rows = parseQqPlaylistArray(MusicOnlineProtocol.extractQqPayload(root).optJSONArray("v_playlist"))
                probes += QqRouteProbe("rpc_web", "ok", rows.size, rows.count { it.trackCount > 0L })
                rows
            } catch (e: MusicApiException) {
                primaryError = e
                val status = if (e.code == MusicErrorCode.SERVICE_ERROR) {
                    Regex("""code (-?\d+)""").find(e.message ?: "")?.let { "code=${it.groupValues[1]}" } ?: e.code.name
                } else {
                    e.code.name
                }
                probes += QqRouteProbe("rpc_web", status, 0, 0)
                emptyList()
            } catch (_: JSONException) {
                probes += QqRouteProbe("rpc_web", "JSON_ERR", 0, 0)
                emptyList()
            } catch (_: IOException) {
                probes += QqRouteProbe("rpc_web", "IO_ERR", 0, 0)
                emptyList()
            }

            // 主路无有效自建歌单时，用签名 account 模式及传统 CGI / 主页补全自建歌单
            val altRpc = if (MusicOnlineProtocol.isQqEmptyDefaultOnly(primary)) {
                runQqRouteProbe("rpc_alt", probes) {
                    val (_, root) = executeQqRpc(
                        module = "music.musicasset.PlaylistBaseRead",
                        method = "GetPlaylistByUin",
                        param = JSONObject().put("uin", auth.uin).put("bWithoutStatus", false),
                        auth = auth,
                        signingZzb = true,
                        commMode = "account",
                        tmeLoginTypeAsInt = false,
                    )
                    "ok" to parseQqPlaylistArray(MusicOnlineProtocol.extractQqPayload(root).optJSONArray("v_playlist"))
                }
            } else {
                probes += QqRouteProbe("rpc_alt", "skipped", 0, 0)
                emptyList()
            }

            val createdFallback = if (
                MusicOnlineProtocol.isQqEmptyDefaultOnly(primary) &&
                MusicOnlineProtocol.isQqEmptyDefaultOnly(altRpc)
            ) {
                runQqRouteProbe("cgi_created", probes) { fetchQqCreatedDissFallback(auth, resolvedEuin) }
            } else {
                probes += QqRouteProbe("cgi_created", "skipped", 0, 0)
                emptyList()
            }

            val homeFallback = if (
                MusicOnlineProtocol.isQqEmptyDefaultOnly(primary) &&
                MusicOnlineProtocol.isQqEmptyDefaultOnly(altRpc) &&
                MusicOnlineProtocol.isQqEmptyDefaultOnly(createdFallback)
            ) {
                runQqRouteProbe("cgi_home", probes) { fetchQqProfileHomepageFallback(auth, resolvedEuin) }
            } else {
                probes += QqRouteProbe("cgi_home", "skipped", 0, 0)
                emptyList()
            }

            val liked201 = runQqRouteProbe("rpc_fav201", probes) { fetchQqLikedDir201Playlist(auth, resolvedEuin) }
            val favPl = runQqRouteProbe("rpc_favpl", probes) { fetchQqFavPlaylists(auth) }
            val favDissFallback = if (MusicOnlineProtocol.isQqEmptyDefaultOnly(favPl)) {
                runQqRouteProbe("cgi_favpl", probes) { fetchQqFavDissFallback(auth, resolvedEuin) }
            } else {
                probes += QqRouteProbe("cgi_favpl", "skipped", 0, 0)
                emptyList()
            }

            val merged = MusicOnlineProtocol.mergeQqPlaylists(
                primary,
                altRpc,
                createdFallback,
                homeFallback,
                liked201,
                favPl,
                favDissFallback,
            )
            if (primaryError != null && (merged.isEmpty() || (primaryError.code == MusicErrorCode.NOT_LOGGED_IN && MusicOnlineProtocol.isQqEmptyDefaultOnly(merged)))) {
                throw primaryError
            }
            return merged
        } finally {
            lastQqPlaylistDiagnostic = QqPlaylistSyncDiagnostic(
                timestampMs = System.currentTimeMillis(),
                loginMethod = auth.loginMethodLabel,
                maskedUin = auth.maskedUin(),
                keyKind = auth.keyKindTag(),
                hasEuin = resolvedEuin.isNotEmpty(),
                hasPskey = auth.pSkey.isNotEmpty(),
                probes = probes,
            )
        }
    }

    suspend fun fetchPlaylistDetail(store: Store, playlist: OnlinePlaylist): OnlinePlaylistDetail =
        withContext(Dispatchers.IO) {
            guardedCall(playlist.source) {
                when (playlist.source) {
                    MusicPlatform.NETEASE -> fetchNeteasePlaylistDetail(store, playlist)
                    MusicPlatform.KUGOU -> fetchKugouPlaylistDetail(store, playlist)
                    MusicPlatform.QQMUSIC -> fetchQqPlaylistDetail(store, playlist)
                }
            }
        }

    private val playlistCoverRequests = Semaphore(2)

    suspend fun fetchPlaylistCoverFallbacks(store: Store, playlist: OnlinePlaylist): List<String> {
        if (playlist.source != MusicPlatform.NETEASE) return emptyList()
        return withContext(Dispatchers.IO) {
            playlistCoverRequests.withPermit {
                guardedCall(MusicPlatform.NETEASE) {
                    val cookie = readPlatformCookie(store, MusicPlatform.NETEASE)
                    val row = fetchNeteasePlaylistRow(cookie, playlist.id, limit = 3)
                    val cover = MusicOnlineProtocol.neteaseCover(row, "coverImgUrl", "picUrl", "coverUrl")
                    val tracks = row.optJSONArray("tracks")
                    val trackCovers = buildList {
                        for (index in 0 until minOf(tracks?.length() ?: 0, 3)) {
                            tracks?.optJSONObject(index)?.let(MusicOnlineProtocol::parseNeteaseTrack)
                                ?.coverUrl?.takeIf(String::isNotBlank)?.let(::add)
                        }
                    }
                    (listOf(cover) + trackCovers).filter(String::isNotBlank)
                }
            }
        }
    }

    private fun fetchNeteasePlaylistRow(ck: String, id: String, limit: Int): JSONObject {
        val req = Request.Builder()
            .url("https://music.163.com/api/v6/playlist/detail")
            .header("User-Agent", MUSIC_WEB_USER_AGENT)
            .header("Referer", "https://music.163.com/")
            .apply { if (ck.isNotEmpty()) header("Cookie", ck) }
            .post(FormBody.Builder().add("id", id).add("n", limit.toString()).add("s", "0").build())
            .build()
        val root = executeRequest(req, MusicPlatform.NETEASE).use { JSONObject(it.body?.readMusicMetadata().orEmpty()) }
        MusicOnlineProtocol.checkNeteaseCode(root)
        return root.optJSONObject("playlist") ?: root.optJSONObject("result")
            ?: throw MusicApiException(MusicErrorCode.INVALID_RESPONSE, "网易云歌单详情缺失")
    }

    private fun fetchNeteaseSongDetails(ck: String, ids: List<String>): Map<String, OnlineMusicTrack> {
        val entries = JSONArray().apply { ids.forEach { put(JSONObject().put("id", it)) } }
        val request = Request.Builder()
            .url("https://music.163.com/api/v3/song/detail")
            .header("User-Agent", MUSIC_WEB_USER_AGENT)
            .header("Referer", "https://music.163.com/")
            .apply { if (ck.isNotEmpty()) header("Cookie", ck) }
            .post(FormBody.Builder().add("c", entries.toString()).build())
            .build()
        return executeRequest(request, MusicPlatform.NETEASE).use { response ->
            val root = JSONObject(response.body?.readMusicMetadata().orEmpty())
            MusicOnlineProtocol.checkNeteaseCode(root)
            val songs = root.optJSONArray("songs") ?: return@use emptyMap()
            buildMap {
                for (index in 0 until songs.length()) {
                    songs.optJSONObject(index)?.let(MusicOnlineProtocol::parseNeteaseTrack)?.let { put(it.id, it) }
                }
            }
        }
    }

    private fun fetchNeteasePlaylistDetail(store: Store, playlist: OnlinePlaylist): OnlinePlaylistDetail {
        val ck = readPlatformCookie(store, MusicPlatform.NETEASE)
        val row = fetchNeteasePlaylistRow(ck, playlist.id, limit = 1000)
        val tracksArr = row.optJSONArray("tracks") ?: JSONArray()
        val byId = LinkedHashMap<String, OnlineMusicTrack>()
        for (i in 0 until tracksArr.length()) {
            tracksArr.optJSONObject(i)?.let(MusicOnlineProtocol::parseNeteaseTrack)?.let { byId[it.id] = it }
        }
        val trackIdsArr = row.optJSONArray("trackIds")
        val orderedIds = if (trackIdsArr != null) {
            buildList {
                for (i in 0 until minOf(trackIdsArr.length(), 1000)) {
                    trackIdsArr.optJSONObject(i)?.opt("id")?.toString()?.takeIf(String::isNotBlank)?.let(::add)
                }
            }
        } else byId.keys.toList()

        val incomplete = orderedIds.distinct().filter { id ->
            byId[id]?.let { it.coverUrl.isBlank() || it.artist.isBlank() } ?: true
        }
        for (batch in incomplete.chunked(200)) {
            val details = runCatching { fetchNeteaseSongDetails(ck, batch) }.getOrDefault(emptyMap())
            for ((id, detail) in details) {
                byId[id] = byId[id]?.withNeteaseDetail(detail) ?: detail
            }
        }
        val songs = orderedIds.distinct().mapNotNull { byId[it] }
        val expected = row.optLong("trackCount", songs.size.toLong())
        val complete = songs.size.toLong() >= expected
        return OnlinePlaylistDetail(
            playlist = playlist.copy(
                name = row.optString("name", playlist.name).ifBlank { playlist.name },
                coverUrl = MusicOnlineProtocol.neteaseCover(row, "coverImgUrl", "picUrl", "coverUrl").ifBlank { playlist.coverUrl }
                    .ifBlank { songs.firstOrNull { it.coverUrl.isNotBlank() }?.coverUrl.orEmpty() },
                creator = row.optJSONObject("creator")?.optString("nickname", "")?.ifBlank { playlist.creator } ?: playlist.creator,
                trackCount = expected,
                playCount = row.optLong("playCount", -1L).takeIf { it >= 0L } ?: playlist.playCount,
            ),
            songs = songs,
            complete = complete,
            notice = if (complete) "" else "已载入 ${songs.size} / $expected 首（单次最多完整加载 1000 首）",
        )
    }

    private suspend fun fetchKugouPlaylistDetail(store: Store, playlist: OnlinePlaylist): OnlinePlaylistDetail {
        if (playlist.id.startsWith("cloud_")) {
            val listId = playlist.id.removePrefix("cloud_").toLongOrNull()
                ?: throw MusicApiException(MusicErrorCode.INVALID_RESPONSE, "酷狗云歌单 ID 无效")
            val ck = readPlatformCookie(store, MusicPlatform.KUGOU)
            val fields = MusicAccountPolicy.parseKugouFields(ck)
            val user = fields["KugooID"]?.toLongOrNull()?.takeIf { it > 0L }
            val token = fields["t"]?.takeIf(String::isNotEmpty)
            if (user == null || token == null) {
                throw MusicApiException(MusicErrorCode.NOT_LOGGED_IN, "请先登录酷狗音乐账号")
            }
            val mid = fields["kg_mid"]?.takeIf(String::isNotBlank) ?: MusicAccountVault.stableKugouMid(store)
            val dfid = fields["kg_dfid"]?.takeIf(String::isNotBlank) ?: "-"
            val rawTracks = ArrayList<JSONObject>()
            val seenFiles = HashSet<String>()
            var version: Long? = null
            var expected = playlist.trackCount
            for (page in 1..20) {
                val data = executeKugouCloudPost(
                    path = "/v4/get_list_all_file",
                    bodyObj = JSONObject()
                        .put("listid", listId)
                        .put("area_code", 1)
                        .put("show_relate_goods", 0)
                        .put("pagesize", 50)
                        .put("allplatform", 1)
                        .put("show_cover", 1)
                        .put("type", 0)
                        .put("page", page),
                    user = user,
                    token = token,
                    mid = mid,
                    dfid = dfid,
                )
                val pageVersion = data.optLong("list_ver", -1).takeIf { it >= 0 }
                if (version != null && pageVersion != null && version != pageVersion) {
                    throw MusicApiException(MusicErrorCode.INVALID_RESPONSE, "酷狗歌单在读取时有变更，请刷新重试")
                }
                version = pageVersion ?: version
                if (data.optLong("page", page.toLong()) != page.toLong() ||
                    data.optLong("listid", listId) != listId
                ) throw MusicApiException(MusicErrorCode.INVALID_RESPONSE, "酷狗返回了不匹配的歌单页")
                expected = data.optLong("count", expected).coerceAtLeast(0)
                val rows = data.optJSONArray("info") ?: break
                if (rows.length() == 0) break
                val previousSize = rawTracks.size
                for (index in 0 until rows.length()) {
                    val row = rows.optJSONObject(index) ?: continue
                    val file = row.optString("fileid").takeUnless { it.isBlank() || it == "null" }
                    val identity = file ?: "${row.optString("mixsongid")}:${row.optString("hash")}"
                    if (seenFiles.add(identity)) rawTracks.add(row)
                }
                if (rawTracks.size == previousSize || (expected > 0 && rawTracks.size.toLong() >= expected) ||
                    (expected == 0L && rows.length() < 50)
                ) break
            }
            val songs = MusicOnlineProtocol.orderKugouPlaylistRows(rawTracks, cloud = true)
                .mapNotNull(MusicOnlineProtocol::parseKugouCloudTrack).distinctBy { it.compositeKey }
            val complete = songs.size.toLong() >= expected
            return OnlinePlaylistDetail(
                playlist.copy(trackCount = expected), songs, complete,
                if (complete) "" else "已载入 ${songs.size} / $expected 首",
            )
        }

        // 酷狗公开歌单网页安全解析（不执行 JS）
        val req = Request.Builder()
            .url("https://www.kugou.com/yy/special/single/${playlist.id}.html")
            .header("User-Agent", MUSIC_WEB_USER_AGENT)
            .header("Referer", "https://www.kugou.com/")
            .get()
            .build()
        val html = executeRequest(req, MusicPlatform.KUGOU).use { it.body?.readMusicMetadata().orEmpty() }
        val dataJsonStr = Regex("""\bvar\s+data\s*=""").find(html)?.let { extractBracketJson(html, it.value) }
            ?: throw MusicApiException(MusicErrorCode.INVALID_RESPONSE, "酷狗公开歌单页面格式已变化")
        val arr = JSONArray(dataJsonStr)
        val rows = (0 until arr.length()).mapNotNull(arr::optJSONObject)
        val songs = MusicOnlineProtocol.orderKugouPlaylistRows(rows, cloud = false)
            .mapNotNull(MusicOnlineProtocol::parseKugouTrack).distinctBy { it.compositeKey }
        val complete = playlist.trackCount <= 0L || songs.size.toLong() >= playlist.trackCount
        return OnlinePlaylistDetail(
            playlist = playlist,
            songs = songs,
            complete = complete,
            notice = if (complete) "" else "酷狗官方网页返回 ${songs.size} / ${playlist.trackCount} 首",
        )
    }

    private fun extractBracketJson(html: String, marker: String): String? {
        val idx = html.indexOf(marker)
        if (idx < 0) return null
        var start = idx + marker.length
        while (start < html.length && html[start].isWhitespace()) start++
        if (start >= html.length || (html[start] != '[' && html[start] != '{')) return null
        val open = html[start]
        val close = if (open == '[') ']' else '}'
        var depth = 0
        var inString = false
        var escape = false
        for (i in start until html.length) {
            val c = html[i]
            if (escape) {
                escape = false
                continue
            }
            if (inString) {
                if (c == '\\') escape = true
                else if (c == '"') inString = false
            } else {
                when (c) {
                    '"' -> inString = true
                    open -> depth++
                    close -> {
                        depth--
                        if (depth == 0) return html.substring(start, i + 1)
                    }
                }
            }
        }
        return null
    }

    private fun fetchQqLegacyCdInfoDetail(
        idNum: Long,
        auth: MusicAccountPolicy.QqCredentials?,
    ): QuadDetailMeta? {
        val url = "https://c.y.qq.com/qzone/fcg-bin/fcg_ucc_getcdinfo_byids_cp.fcg".toHttpUrl().newBuilder()
            .addQueryParameter("type", "1")
            .addQueryParameter("json", "1")
            .addQueryParameter("utf8", "1")
            .addQueryParameter("onlysong", "0")
            .addQueryParameter("new_format", "1")
            .addQueryParameter("disstid", idNum.toString())
            .addQueryParameter("g_tk", (auth?.cgiGtk() ?: 5381L).toString())
            .addQueryParameter("loginUin", auth?.uin ?: "0")
            .addQueryParameter("hostUin", "0")
            .addQueryParameter("format", "json")
            .addQueryParameter("inCharset", "utf-8")
            .addQueryParameter("outCharset", "utf-8")
            .addQueryParameter("notice", "0")
            .addQueryParameter("platform", "yqq.json")
            .addQueryParameter("needNewCode", "0")
            .build()
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", MUSIC_WEB_USER_AGENT)
            .header("Referer", "https://y.qq.com/n/ryqq/playlist/$idNum")
            .header("Origin", "https://y.qq.com")
            .apply { if (auth != null) header("Cookie", auth.cookie) }
            .get()
            .build()
        return executeRequest(req, MusicPlatform.QQMUSIC).use { resp ->
            val root = MusicOnlineProtocol.parseQqJsonBody(resp.body?.readMusicMetadata().orEmpty())
            if (root.optInt("code", -1) != 0) return@use null
            val cd = root.optJSONArray("cdlist")?.optJSONObject(0) ?: return@use null
            val list = cd.optJSONArray("songlist")
            val songs = if (list == null) emptyList() else {
                (0 until list.length()).mapNotNull { idx ->
                    list.optJSONObject(idx)
                        ?.let { it.optJSONObject("songInfo") ?: it.optJSONObject("songinfo") ?: it }
                        ?.let(MusicOnlineProtocol::parseQqTrack)
                }
            }
            QuadDetailMeta(
                name = MusicOnlineProtocol.cleanHtmlEntities(cd.optString("dissname", "")).trim(),
                coverUrl = OnlineImageCache.sanitizeImageUrl(cd.optString("logo", "")),
                creator = MusicOnlineProtocol.cleanHtmlEntities(
                    cd.optString("nickname", "").ifBlank { cd.optString("nick", "") },
                ).trim(),
                total = cd.optLong("total_song_num", songs.size.toLong()),
                songs = songs,
            )
        }
    }

    private data class QuadDetailMeta(
        val name: String,
        val coverUrl: String,
        val creator: String,
        val total: Long,
        val songs: List<OnlineMusicTrack>,
    )

    private fun fetchQqPlaylistDetail(store: Store, playlist: OnlinePlaylist): OnlinePlaylistDetail {
        val isDir201 = playlist.id == "dir:201"
        val idNum = if (isDir201) {
            0L
        } else {
            playlist.id.toLongOrNull()?.takeIf { it > 0L }
                ?: throw MusicApiException(MusicErrorCode.INVALID_RESPONSE, "QQ 音乐歌单 ID 无效")
        }
        val auth = readPlatformCookie(store, MusicPlatform.QQMUSIC)
            .takeIf(String::isNotEmpty)
            ?.let { MusicAccountPolicy.parseQqCredentials(it).getOrNull() }
        if (isDir201 && auth == null) {
            throw MusicApiException(MusicErrorCode.NOT_LOGGED_IN, "请先登录 QQ 音乐账号后再查看「我喜欢」")
        }
        val allSongs = ArrayList<OnlineMusicTrack>()
        val seen = HashSet<String>()
        val seenPages = HashSet<List<String?>>()
        var total = playlist.trackCount
        var resolvedName = ""
        var resolvedCover = ""
        var resolvedCreator = ""
        var activeMethod = if (isDir201) "CgiGetDiss" else "uniform_get_Dissinfo"

        var begin = 0
        var firstErr: MusicApiException? = null
        val applyDirInfo: (JSONObject?) -> Unit = { dirinfo ->
            if (dirinfo != null) {
                if (resolvedName.isBlank()) {
                    resolvedName = MusicOnlineProtocol.cleanHtmlEntities(
                        dirinfo.optString("title", "").ifBlank { dirinfo.optString("dirName", "") },
                    ).trim()
                }
                if (resolvedCover.isBlank()) {
                    resolvedCover = OnlineImageCache.sanitizeImageUrl(
                        dirinfo.optString("picurl", "").ifBlank { dirinfo.optString("dirPicUrl", "") },
                    )
                }
                if (resolvedCreator.isBlank()) {
                    resolvedCreator = MusicOnlineProtocol.cleanHtmlEntities(
                        dirinfo.optJSONObject("creator")?.optString("nick", "").orEmpty(),
                    ).trim()
                }
            }
        }
        while (begin < 1000) {
            val param = JSONObject().apply {
                put("disstid", idNum)
                if (isDir201) {
                    put("dirid", 201)
                    if (auth != null) put("uin", auth.uin)
                }
                put("userinfo", 1)
                put("tag", 1)
                put("orderlist", 1)
                put("song_begin", begin)
                put("song_num", 100)
                put("onlysonglist", 0)
            }
            val data = try {
                val (_, root) = executeQqRpc(
                    module = "music.srfDissInfo.aiDissInfo",
                    method = activeMethod,
                    param = param,
                    auth = auth,
                    signingZzb = false,
                    commMode = "web",
                    tmeLoginTypeAsInt = true,
                )
                MusicOnlineProtocol.extractQqPayload(root)
            } catch (e: MusicApiException) {
                if (e.code == MusicErrorCode.NOT_LOGGED_IN) throw e
                if (begin == 0 && !isDir201 && activeMethod == "uniform_get_Dissinfo") {
                    activeMethod = "CgiGetDiss"
                    firstErr = e
                    val retry = runCatching {
                        val (_, root2) = executeQqRpc(
                            module = "music.srfDissInfo.aiDissInfo",
                            method = "CgiGetDiss",
                            param = param,
                            auth = auth,
                            signingZzb = false,
                            commMode = "web",
                            tmeLoginTypeAsInt = true,
                        )
                        MusicOnlineProtocol.extractQqPayload(root2)
                    }.getOrNull()
                    if (retry != null) retry else break
                } else {
                    if (begin == 0) firstErr = e
                    break
                }
            }
            if (begin == 0) {
                applyDirInfo(data.optJSONObject("dirinfo"))
            }
            total = maxOf(total, data.optLong("total_song_num", 0L))
            val list = data.optJSONArray("songlist")
            if (list == null || list.length() == 0) {
                if (begin == 0 && !isDir201 && activeMethod == "uniform_get_Dissinfo") {
                    activeMethod = "CgiGetDiss"
                    val fallbackData = runCatching {
                        val (_, root2) = executeQqRpc(
                            module = "music.srfDissInfo.aiDissInfo",
                            method = "CgiGetDiss",
                            param = param,
                            auth = auth,
                            signingZzb = false,
                            commMode = "web",
                            tmeLoginTypeAsInt = true,
                        )
                        MusicOnlineProtocol.extractQqPayload(root2)
                    }.getOrNull()
                    val fallbackList = fallbackData?.optJSONArray("songlist")
                    if (fallbackData != null && fallbackList != null && fallbackList.length() > 0) {
                        applyDirInfo(fallbackData.optJSONObject("dirinfo"))
                        total = maxOf(total, fallbackData.optLong("total_song_num", 0L))
                        val rows = (0 until fallbackList.length()).map { index ->
                            fallbackList.optJSONObject(index)?.let { it.optJSONObject("songInfo") ?: it.optJSONObject("songinfo") ?: it }
                        }
                        rows.filterNotNull().mapNotNull(MusicOnlineProtocol::parseQqTrack).forEach { track ->
                            if (seen.add(track.compositeKey)) allSongs.add(track)
                        }
                        begin += fallbackList.length()
                        if ((total > 0 && begin.toLong() >= total) || (total <= 0 && fallbackList.length() < 100)) break
                        continue
                    }
                }
                break
            }
            val rows = (0 until list.length()).map { index ->
                list.optJSONObject(index)?.let { it.optJSONObject("songInfo") ?: it.optJSONObject("songinfo") ?: it }
            }
            val pageIds = rows.map { row -> row?.optString("mid")?.ifBlank { row.optString("songmid") } }
            if (pageIds.any { !it.isNullOrBlank() } && !seenPages.add(pageIds)) break
            rows.filterNotNull().mapNotNull(MusicOnlineProtocol::parseQqTrack).forEach { track ->
                if (seen.add(track.compositeKey)) allSongs.add(track)
            }
            // The provider offsets its raw rows, including duplicates and unavailable songs.
            begin += list.length()
            if ((total > 0 && begin.toLong() >= total) || (total <= 0 && list.length() < 100)) break
        }
        if (allSongs.isEmpty() && !isDir201) {
            val legacy = runCatching { fetchQqLegacyCdInfoDetail(idNum, auth) }.getOrNull()
            if (legacy != null) {
                if (resolvedName.isBlank()) resolvedName = legacy.name
                if (resolvedCover.isBlank()) resolvedCover = legacy.coverUrl
                if (resolvedCreator.isBlank()) resolvedCreator = legacy.creator
                total = maxOf(total, legacy.total)
                legacy.songs.forEach { track -> if (seen.add(track.compositeKey)) allSongs.add(track) }
            } else if (firstErr != null) {
                throw firstErr
            }
        } else if (allSongs.isEmpty() && firstErr != null) {
            throw firstErr
        }
        val effectiveTotal = maxOf(total, allSongs.size.toLong())
        val updatedPlaylist = playlist.copy(
            name = if (playlist.name.isBlank() || playlist.name.startsWith("QQ 歌单")) {
                resolvedName.ifBlank { playlist.name }
            } else playlist.name,
            trackCount = effectiveTotal,
            coverUrl = playlist.coverUrl.ifBlank { resolvedCover },
            creator = playlist.creator.ifBlank { resolvedCreator },
        )
        val complete = allSongs.size.toLong() >= effectiveTotal
        return OnlinePlaylistDetail(
            playlist = updatedPlaylist,
            songs = allSongs,
            complete = complete,
            notice = if (complete) "" else "已载入 ${allSongs.size} / $effectiveTotal 首",
        )
    }

    private fun isAllowedQqPlaylistHost(url: HttpUrl): Boolean =
        url.scheme.equals("https", ignoreCase = true) &&
            url.port == 443 &&
            (url.host.equals("y.qq.com", ignoreCase = true) || url.host.endsWith(".y.qq.com", ignoreCase = true))

    private fun readBoundedResponseText(resp: Response, maxChars: Int = 131_072): String {
        val body = resp.body ?: return ""
        val reader = body.charStream()
        val buf = CharArray(4096)
        val sb = StringBuilder(minOf(maxChars, 8192))
        while (sb.length < maxChars) {
            val want = minOf(buf.size, maxChars - sb.length)
            val n = reader.read(buf, 0, want)
            if (n <= 0) break
            sb.append(buf, 0, n)
        }
        return sb.toString()
    }

    /** 从用户输入的歌单 ID 或 QQ 音乐链接解析在线歌单（仅无 Cookie 校验 y.qq.com 域名白名单，最多跟随 3 跳）。 */
    suspend fun resolveQqPlaylistFromInput(input: String): OnlinePlaylist = withContext(Dispatchers.IO) {
        MusicOnlineProtocol.extractQqPlaylistId(input)?.let { id ->
            return@withContext OnlinePlaylist(MusicPlatform.QQMUSIC, id, "QQ 歌单 #$id", 0L)
        }
        val rawUrl = Regex("""https?://[^\s<>"'()]+""", RegexOption.IGNORE_CASE)
            .find(input.trim())
            ?.value
            ?.trimEnd(',', '.', '。', '，', ';', '；', '!', '！', '?', '？', ')', '】', ']')
            ?: throw MusicApiException(MusicErrorCode.INVALID_RESPONSE, "未识别到 QQ 音乐歌单 ID 或链接，请输入数字 ID 或 y.qq.com 歌单链接")
        var currentUrl = rawUrl.toHttpUrlOrNull()
            ?: throw MusicApiException(MusicErrorCode.INVALID_RESPONSE, "QQ 音乐歌单链接格式无效")
        if (currentUrl.scheme.equals("http", ignoreCase = true) &&
            (currentUrl.host.equals("y.qq.com", ignoreCase = true) || currentUrl.host.endsWith(".y.qq.com", ignoreCase = true))
        ) {
            currentUrl = currentUrl.newBuilder().scheme("https").port(443).build()
        }
        if (!isAllowedQqPlaylistHost(currentUrl)) {
            throw MusicApiException(MusicErrorCode.PERMISSION_DENIED, "仅支持打开 y.qq.com 官方歌单链接")
        }
        for (hop in 0 until 3) {
            MusicOnlineProtocol.extractQqPlaylistId(currentUrl.toString())?.let { id ->
                return@withContext OnlinePlaylist(MusicPlatform.QQMUSIC, id, "QQ 歌单 #$id", 0L)
            }
            val req = Request.Builder()
                .url(currentUrl)
                .header("User-Agent", MUSIC_WEB_USER_AGENT)
                .header("Accept-Language", "zh-CN,zh;q=0.9")
                .get()
                .build()
            val nextUrl = try {
                httpClient.newCall(req).execute().use { resp ->
                    if (resp.code in listOf(301, 302, 303, 307, 308)) {
                        val loc = resp.header("Location")?.trim().orEmpty()
                        val target = currentUrl.resolve(loc)
                            ?: throw MusicApiException(MusicErrorCode.INVALID_RESPONSE, "QQ 音乐分享链接重定向目标无效")
                        if (!isAllowedQqPlaylistHost(target)) {
                            throw MusicApiException(MusicErrorCode.PERMISSION_DENIED, "分享链接跳转到非 QQ 音乐域名，已拦截")
                        }
                        target
                    } else if (resp.isSuccessful) {
                        val body = readBoundedResponseText(resp, 131_072)
                        val htmlId = Regex("""(?:y\.qq\.com/[^\s"'<>]*/playlist/|disstid=|tid=|"disstid"\s*:\s*)(\d{5,15})""", RegexOption.IGNORE_CASE)
                            .find(body)
                            ?.groupValues
                            ?.getOrNull(1)
                        if (!htmlId.isNullOrBlank()) {
                            return@withContext OnlinePlaylist(MusicPlatform.QQMUSIC, htmlId, "QQ 歌单 #$htmlId", 0L)
                        }
                        null
                    } else {
                        null
                    }
                }
            } catch (e: SocketTimeoutException) {
                throw MusicApiException(MusicErrorCode.NETWORK_TIMEOUT, "解析 QQ 音乐歌单链接超时")
            } catch (e: IOException) {
                throw MusicApiException(MusicErrorCode.NETWORK_ERROR, "解析 QQ 音乐歌单链接失败，请检查网络")
            }
            if (nextUrl == null) break
            currentUrl = nextUrl
        }
        MusicOnlineProtocol.extractQqPlaylistId(currentUrl.toString())?.let { id ->
            return@withContext OnlinePlaylist(MusicPlatform.QQMUSIC, id, "QQ 歌单 #$id", 0L)
        }
        throw MusicApiException(MusicErrorCode.INVALID_RESPONSE, "未从链接中提取到歌单 ID，请改用电脑/App 完整歌单链接或纯数字 ID")
    }

    // ==================== 播放直链（60 秒缓存 + 并发去重 + epoch 校验）与在线歌词 ====================

    suspend fun resolvePlayUrl(
        store: Store,
        platform: MusicPlatform,
        trackId: String,
        account: MusicAccountRecord,
        forceRefresh: Boolean = false,
    ): String {
        val cacheKey = "${platform.code}:$trackId"
        val revision = account.revision
        val flightKey = "${platform.code}:$revision:$trackId"
        val now = System.currentTimeMillis()
        if (!forceRefresh) {
            synchronized(urlCache) {
                val hit = urlCache.get(cacheKey)
                if (hit != null && hit.revision == revision && hit.expiresAtMs > now) {
                    return hit.url
                }
            }
        } else {
            invalidateTrackUrl(platform, trackId)
        }

        // 同曲并发去重
        val created = CompletableDeferred<String>()
        val existing = inFlightUrls.putIfAbsent(flightKey, created)
        if (existing != null) return existing.await()

        return try {
            val url = withContext(Dispatchers.IO) {
                guardedCall(platform) {
                    val cookie = MusicAccountVault.decryptCookie(account)
                    when (platform) {
                        MusicPlatform.NETEASE -> resolveNeteaseUrl(trackId, cookie)
                        MusicPlatform.KUGOU -> resolveKugouUrl(store, trackId, cookie)
                        MusicPlatform.QQMUSIC -> resolveQqUrl(store, trackId, cookie)
                    }
                }
            }
            synchronized(urlCache) {
                urlCache.put(cacheKey, CachedPlayUrl(url, revision, System.currentTimeMillis() + PLAY_URL_CACHE_TTL_MS))
            }
            created.complete(url)
            url
        } catch (t: Throwable) {
            created.completeExceptionally(t)
            throw t
        } finally {
            inFlightUrls.remove(flightKey, created)
        }
    }

    private fun resolveNeteaseUrl(id: String, savedCookie: String): String {
        if (id.isEmpty() || !id.all(Char::isDigit)) {
            throw MusicApiException(MusicErrorCode.UNAVAILABLE, "网易云歌曲 ID 无效")
        }
        val cookieHeader = MusicOnlineProtocol.neteasePlaybackCookieHeader(savedCookie)
        val req = Request.Builder()
            .url("https://music.163.com/api/song/enhance/player/url")
            .header("User-Agent", MUSIC_WEB_USER_AGENT)
            .header("Referer", "https://music.163.com")
            .apply { if (cookieHeader.isNotEmpty()) header("Cookie", cookieHeader) }
            .post(FormBody.Builder().add("ids", "[$id]").add("br", "128000").build())
            .build()
        return executeRequest(req, MusicPlatform.NETEASE).use { resp ->
            val root = JSONObject(resp.body?.readMusicMetadata().orEmpty())
            MusicOnlineProtocol.parseNeteasePlayUrl(root)
                ?: throw MusicApiException(MusicErrorCode.UNAVAILABLE, "网易云未返回该曲目的完整播放地址（可能需要 VIP 或暂不可播）")
        }
    }

    private suspend fun resolveKugouUrl(store: Store, id: String, ck: String): String {
        val mid = MusicAccountVault.stableKugouMid(store)
        val idParam = if (id.startsWith("mix_")) {
            val parts = id.removePrefix("mix_").split('_', limit = 2)
            if (parts.size != 2 || !parts[0].all(Char::isDigit)) {
                throw MusicApiException(MusicErrorCode.INVALID_RESPONSE, "酷狗歌曲标识无效")
            }
            "album_audio_id" to parts[0]
        } else {
            "encode_album_audio_id" to id
        }
        val root = executeKugouGet(
            cookie = ck,
            stableMid = mid,
            host = "wwwapi.kugou.com",
            path = "/play/songinfo",
            extra = mapOf("platid" to "4", idParam),
        )
        return MusicOnlineProtocol.parseKugouPlayUrl(root)
            ?: throw MusicApiException(MusicErrorCode.UNAVAILABLE, "酷狗未返回可播放地址，请在官方客户端确认权限")
    }

    private suspend fun resolveQqUrl(store: Store, mid: String, ck: String): String {
        val auth = ck.takeIf(String::isNotEmpty)?.let { MusicAccountPolicy.parseQqCredentials(it).getOrNull() }
        val guid = MusicAccountVault.stableQqGuid(store)
        val param = JSONObject().apply {
            put("guid", guid)
            put("songmid", JSONArray().put(mid))
            put("songtype", JSONArray().put(0))
            put("uin", auth?.uin ?: "0")
            put("loginflag", if (auth != null) 1 else 0)
            put("platform", "20")
        }
        var lastError: MusicApiException? = null
        for (zzb in listOf(false, true)) {
            try {
                val (_, root) = executeQqRpc(
                    module = "vkey.GetVkeyServer",
                    method = "CgiGetVkey",
                    param = param,
                    auth = auth,
                    signingZzb = zzb,
                    commMode = "vkey",
                )
                return MusicOnlineProtocol.parseQqPlayUrl(root, mid)
            } catch (e: MusicApiException) {
                lastError = e
                if (!zzb && (e.code == MusicErrorCode.UPSTREAM_REJECTED || e.code == MusicErrorCode.UNAVAILABLE)) {
                    continue
                }
                throw e
            }
        }
        throw lastError ?: MusicApiException(MusicErrorCode.UNAVAILABLE, "QQ 音乐未取得完整播放地址")
    }

    suspend fun fetchOnlineLyrics(store: Store, platform: MusicPlatform, trackId: String): String =
        withContext(Dispatchers.IO) {
            runCatching {
                when (platform) {
                    MusicPlatform.NETEASE -> {
                        val ck = readPlatformCookie(store, MusicPlatform.NETEASE)
                        val req = Request.Builder()
                            .url("https://music.163.com/api/song/lyric?id=$trackId&lv=1&kv=1&tv=-1")
                            .header("User-Agent", MUSIC_WEB_USER_AGENT)
                            .header("Referer", "https://music.163.com")
                            .apply { if (ck.isNotEmpty()) header("Cookie", ck) }
                            .get()
                            .build()
                        executeRequest(req, MusicPlatform.NETEASE).use { resp ->
                            val root = JSONObject(resp.body?.readMusicMetadata().orEmpty())
                            MusicOnlineProtocol.checkNeteaseCode(root)
                            val primary = root.optJSONObject("lrc")?.optString("lyric", "").orEmpty()
                            val trans = root.optJSONObject("tlyric")?.optString("lyric", "").orEmpty()
                            MusicOnlineProtocol.mergeBilingualLrc(primary, trans)
                        }
                    }

                    MusicPlatform.KUGOU -> {
                        val ck = readPlatformCookie(store, MusicPlatform.KUGOU)
                        val mid = MusicAccountVault.stableKugouMid(store)
                        val idParam = if (trackId.startsWith("mix_")) {
                            "album_audio_id" to trackId.removePrefix("mix_").substringBefore('_')
                        } else {
                            "encode_album_audio_id" to trackId
                        }
                        val root = executeKugouGet(ck, mid, "wwwapi.kugou.com", "/play/songinfo", mapOf("platid" to "4", idParam))
                        root.optJSONObject("data")?.optString("lyrics", "").orEmpty()
                    }

                    MusicPlatform.QQMUSIC -> {
                        val auth = readPlatformCookie(store, MusicPlatform.QQMUSIC)
                            .takeIf(String::isNotEmpty)
                            ?.let { MusicAccountPolicy.parseQqCredentials(it).getOrNull() }
                        val (_, root) = executeQqRpc(
                            module = "music.musichallSong.PlayLyricInfo",
                            method = "GetPlayLyricInfo",
                            param = JSONObject().put("songMid", trackId),
                            auth = auth,
                            signingZzb = false,
                            commMode = "account",
                        )
                        MusicOnlineProtocol.parseQqLyric(root)
                    }
                }
            }.getOrDefault("")
        }
}
