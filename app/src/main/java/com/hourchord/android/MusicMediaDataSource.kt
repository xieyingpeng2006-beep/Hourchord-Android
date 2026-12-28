package com.hourchord.android

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response

private const val STREAM_CACHE_DIR = "music_stream_cache"
private const val STREAM_CACHE_MAX_BYTES = 150L * 1024L * 1024L
private const val MAX_CDN_REDIRECTS = 5

/**
 * 1:1 复刻桌面端 media_session.rs 的受控 CDN 白名单与请求头安全规则：
 * - 强制校验三平台受信任音频 CDN 域名，拦截越权域、嵌入式凭证与自定义端口；
 * - 手动跟踪最多 5 跳重定向并每跳升级 http → https（严格兼容 usesCleartextTraffic=false）；
 * - 注入平台 Referer、桌面 UA、Accept-Encoding: identity（保护字节 Range 拖拽）；
 * - 仅允许 netease 访问 music.163.com 时附带 Cookie，绝不向任何第三方 CDN 泄漏 Cookie。
 */
internal object MusicCdnPolicy {
    fun isTrustedCdnHost(platform: MusicPlatform, host: String): Boolean {
        val clean = host.trim().lowercase(Locale.ROOT)
        val suffixes = when (platform) {
            MusicPlatform.NETEASE -> listOf("music.126.net", "music.163.com")
            MusicPlatform.KUGOU -> listOf("kugou.com", "kugou.net", "kgimg.com")
            MusicPlatform.QQMUSIC -> listOf("stream.qqmusic.qq.com", "aqqmusic.tc.qq.com")
        }
        return suffixes.any { s -> clean == s || clean.endsWith(".$s") }
    }

    fun refererFor(platform: MusicPlatform): String = when (platform) {
        MusicPlatform.NETEASE -> "https://music.163.com/"
        MusicPlatform.KUGOU -> "https://www.kugou.com/"
        MusicPlatform.QQMUSIC -> "https://y.qq.com/"
    }

    fun shouldSendCookieToHost(platform: MusicPlatform, host: String): Boolean =
        platform == MusicPlatform.NETEASE && host.trim().equals("music.163.com", ignoreCase = true)

    fun validateAndUpgradeUrl(platform: MusicPlatform, rawUrl: String): HttpUrl? {
        val trimmed = rawUrl.trim()
        val parsed = trimmed.toHttpUrlOrNull() ?: return null
        if (parsed.scheme != "http" && parsed.scheme != "https") return null
        if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return null
        val defaultPort = if (parsed.scheme == "https") 443 else 80
        if (parsed.port != defaultPort) return null
        if (!isTrustedCdnHost(platform, parsed.host)) return null
        return if (parsed.scheme == "http") {
            parsed.newBuilder().scheme("https").port(443).build()
        } else {
            parsed
        }
    }

    fun cacheKeyFor(platform: MusicPlatform, trackId: String, revision: String): String =
        "hc_${platform.code}_v2:${revision.ifEmpty { "guest" }}:$trackId"
}

/**
 * 受控 CDN OkHttp 拦截器：
 * 为每一次重定向校验白名单并升级 HTTPS、注入安全 Referer/UA/identity 并在跨源重定向时剥离 Cookie。
 */
internal class MusicCdnRedirectInterceptor(
    private val platform: MusicPlatform,
    private val cookieProvider: () -> String,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        var currentUrl = MusicCdnPolicy.validateAndUpgradeUrl(platform, original.url.toString())
            ?: throw IOException("[PERMISSION_DENIED] 音频地址不属于受信任的平台 CDN")

        var hops = 0
        while (hops <= MAX_CDN_REDIRECTS) {
            val builder = original.newBuilder()
                .url(currentUrl)
                .header("User-Agent", MUSIC_WEB_USER_AGENT)
                .header("Referer", MusicCdnPolicy.refererFor(platform))
                .header("Accept-Encoding", "identity")
                .removeHeader("Cookie")

            if (MusicCdnPolicy.shouldSendCookieToHost(platform, currentUrl.host)) {
                val ck = cookieProvider().trim()
                if (ck.isNotEmpty()) builder.header("Cookie", ck)
            }

            val response = chain.proceed(builder.build())
            if (!response.isRedirect) return response

            val location = response.header("Location")?.trim().orEmpty()
            response.close()
            if (location.isEmpty()) throw IOException("[INVALID_RESPONSE] 音频重定向缺少目标地址")
            val resolved = currentUrl.resolve(location)
                ?: throw IOException("[INVALID_RESPONSE] 音频重定向地址无效")
            currentUrl = MusicCdnPolicy.validateAndUpgradeUrl(platform, resolved.toString())
                ?: throw IOException("[PERMISSION_DENIED] 音频重定向跳转到不受信任的域名")
            hops++
        }
        throw IOException("[SERVICE_ERROR] 音频重定向次数超过上限（$MAX_CDN_REDIRECTS 跳）")
    }
}

/**
 * 进程级 150MB 私有磁盘边播边缓（Media3 SimpleCache，位于 cacheDir 不参与任何备份）。
 * 支持退出对应平台账号时自动清理该平台前缀缓存。
 */
@OptIn(UnstableApi::class)
internal object MusicStreamCacheHolder {
    private val baseStreamClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    @Volatile
    private var cache: SimpleCache? = null

    @Synchronized
    fun get(context: Context): SimpleCache {
        cache?.let { return it }
        val app = context.applicationContext
        val dir = File(app.cacheDir, STREAM_CACHE_DIR).apply { if (!exists()) mkdirs() }
        val evictor = LeastRecentlyUsedCacheEvictor(STREAM_CACHE_MAX_BYTES)
        val db = StandaloneDatabaseProvider(app)
        return SimpleCache(dir, evictor, db).also { cache = it }
    }

    @Synchronized
    fun evictPlatform(context: Context, platform: MusicPlatform) {
        if (cache == null && !File(context.applicationContext.cacheDir, STREAM_CACHE_DIR).exists()) return
        val active = cache ?: get(context)
        val prefix = "hc_${platform.code}_"
        runCatching {
            active.keys.filter { it.startsWith(prefix) }.forEach { key ->
                active.removeResource(key)
            }
        }
    }

    @Synchronized
    fun clearAll() {
        val active = cache ?: return
        runCatching {
            active.keys.toList().forEach { key -> active.removeResource(key) }
        }
    }

    /** 创建供在线音频使用的受控 CDN + 150MB 私有磁盘缓存 DataSource.Factory（共享底层连接池与调度器）。 */
    fun onlineDataSourceFactory(
        context: Context,
        platform: MusicPlatform,
        cookieProvider: () -> String,
    ): DataSource.Factory {
        val client = baseStreamClient.newBuilder()
            .addInterceptor(MusicCdnRedirectInterceptor(platform, cookieProvider))
            .build()
        val upstream = OkHttpDataSource.Factory(client)
            .setUserAgent(MUSIC_WEB_USER_AGENT)
        return CacheDataSource.Factory()
            .setCache(get(context))
            .setUpstreamDataSourceFactory(upstream)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    /** 本地 SAF content:// / file:// 音频专用 DataSource.Factory。 */
    fun localDataSourceFactory(context: Context): DataSource.Factory =
        DefaultDataSource.Factory(context.applicationContext)
}
