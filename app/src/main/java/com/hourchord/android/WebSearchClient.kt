package com.hourchord.android

import java.io.IOException
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URLEncoder
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.Buffer

/**
 * 联网搜索与网页读取客户端。
 * 安全红线：严格 HTTPS；自定义 Dns 拒绝环回/私网/链路本地/CGNAT/元数据地址；
 * 手动重定向逐跳校验；响应体限长；遇 403/429/验证码/人机验证绝不绕过、不重试；
 * 密钥只发送到对应官方接口域名，付费接口重定向仅限同主机。
 */
internal class WebSearchClient(
    private val http: OkHttpClient = WebSearchClient.safeClient(),
) {

    suspend fun search(
        query: String,
        keys: WebSearchKeys = WebSearchKeys(),
        engine: String = "auto",
    ): Result<WebSearchOutcome> = withContext(Dispatchers.IO) {
        val q = WebSearchPolicy.sanitizeQuery(query)
        if (q.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("搜索词为空，无法搜索"))
        }
        try {
            Result.success(runSearch(q, keys, engine.trim().lowercase()))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(IllegalStateException(friendlyError(e)))
        }
    }

    suspend fun fetch(url: String): Result<WebFetchOutcome> = withContext(Dispatchers.IO) {
        val target = url.trim()
        if (!WebSearchPolicy.isSafePublicUrl(target)) {
            return@withContext Result.failure(IllegalArgumentException("仅支持公开 HTTPS 网页"))
        }
        try {
            val request = baseRequest(target).get().header("Accept", "text/html").build()
            execute(request).use { response ->
                val (raw, byteTruncated) = readBodyLimited(response)
                ensureSuccess(response.code, raw)
                val contentType = response.body?.contentType()
                val mime = contentType?.let { "${it.type}/${it.subtype}" }?.lowercase().orEmpty()
                if (mime != "text/html" && mime != "text/plain" && mime != "application/xhtml+xml") {
                    throw WebSearchException("不支持的内容类型")
                }
                val finalUrl = response.request.url.toString()
                if (mime == "text/plain") {
                    val normalized = normalizePlainText(raw)
                    if (normalized.isEmpty()) throw WebSearchException("页面没有可读取的正文")
                    val truncated = byteTruncated || normalized.length > WebSearchPolicy.MAX_TEXT_CHARS
                    Result.success(
                        WebFetchOutcome(
                            url = finalUrl,
                            title = "",
                            text = normalized.take(WebSearchPolicy.MAX_TEXT_CHARS),
                            truncated = truncated,
                        ),
                    )
                } else {
                    val title = WebSearchPolicy.htmlTitle(raw)
                    val full = WebSearchPolicy.htmlToReadableText(raw, WebSearchPolicy.MAX_TEXT_CHARS + 1)
                    if (full.isEmpty()) throw WebSearchException("页面没有可读取的正文")
                    val truncated = byteTruncated || full.length > WebSearchPolicy.MAX_TEXT_CHARS
                    Result.success(
                        WebFetchOutcome(
                            url = finalUrl,
                            title = title,
                            text = full.take(WebSearchPolicy.MAX_TEXT_CHARS),
                            truncated = truncated,
                        ),
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(IllegalStateException(friendlyError(e)))
        }
    }

    private fun runSearch(q: String, keys: WebSearchKeys, engine: String): WebSearchOutcome =
        when (engine) {
            "ddg" -> searchDdg(q)
            "bing" -> searchBing(q)
            "bocha" -> searchBocha(q, keys.bocha)
            "tavily" -> searchTavily(q, keys.tavily)
            "serper" -> searchSerper(q, keys.serper)
            "kimi" -> searchKimi(q, keys.kimi)
            else -> searchAuto(q, keys)
        }

    private fun searchAuto(q: String, keys: WebSearchKeys): WebSearchOutcome {
        val notices = mutableListOf<String>()
        if (keys.bocha.isNotBlank()) {
            try {
                val outcome = searchBocha(q, keys.bocha)
                if (outcome.results.isNotEmpty()) return outcome
                notices.add("博查未返回结果，已尝试其他引擎")
            } catch (e: Exception) {
                notices.add("博查失败：" + friendlyError(e).take(80))
            }
        }
        if (keys.tavily.isNotBlank()) {
            try {
                val outcome = searchTavily(q, keys.tavily)
                if (outcome.results.isNotEmpty()) return outcome
                notices.add("Tavily 未返回结果，已尝试其他引擎")
            } catch (e: Exception) {
                notices.add("Tavily 失败：" + friendlyError(e).take(80))
            }
        }
        if (keys.serper.isNotBlank()) {
            try {
                val outcome = searchSerper(q, keys.serper)
                if (outcome.results.isNotEmpty()) return outcome
                notices.add("Serper 未返回结果，已尝试其他引擎")
            } catch (e: Exception) {
                notices.add("Serper 失败：" + friendlyError(e).take(80))
            }
        }
        if (keys.kimi.isNotBlank()) {
            try {
                val outcome = searchKimi(q, keys.kimi)
                if (outcome.results.isNotEmpty()) return outcome
                notices.add("Kimi 未返回结果，已尝试其他引擎")
            } catch (e: Exception) {
                notices.add("Kimi 失败：" + friendlyError(e).take(80))
            }
        }
        var ddgReason = "DuckDuckGo 不可用"
        try {
            val outcome = searchDdg(q)
            if (outcome.results.isNotEmpty()) {
                return outcome.copy(notice = notices.joinToString("；"))
            }
            ddgReason = "DuckDuckGo 无结果"
        } catch (e: Exception) {
            ddgReason = "DuckDuckGo 失败：" + friendlyError(e).take(80)
        }
        return try {
            val outcome = searchBing(q)
            outcome.copy(notice = (notices + "$ddgReason，已回退 Bing").joinToString("；"))
        } catch (e: Exception) {
            val reasons = notices + ddgReason + ("Bing 失败：" + friendlyError(e).take(80))
            throw WebSearchException(reasons.joinToString("；").ifBlank { "所有搜索引擎均不可用" })
        }
    }

    private fun searchDdg(q: String): WebSearchOutcome {
        val url = "https://html.duckduckgo.com/html/?q=" + URLEncoder.encode(q, "UTF-8")
        val html = getHtml(url)
        return WebSearchOutcome(WebSearchPolicy.parseDuckDuckGoHtml(html), "DuckDuckGo")
    }

    private fun searchBing(q: String): WebSearchOutcome {
        val url = "https://www.bing.com/search?q=" + URLEncoder.encode(q, "UTF-8") + "&setlang=zh-hans"
        val html = getHtml(url)
        return WebSearchOutcome(WebSearchPolicy.parseBingHtml(html), "Bing")
    }

    private fun searchBocha(q: String, key: String): WebSearchOutcome {
        if (key.isBlank()) throw WebSearchException("未配置博查密钥")
        val payload = MiniJson.encodeObject(
            linkedMapOf(
                "query" to q,
                "summary" to true,
                "count" to WebSearchPolicy.MAX_RESULTS,
            ),
        )
        val request = baseRequest("https://api.bochaai.com/v1/web-search")
            .post(payload.toRequestBody(JSON_MEDIA))
            .header("Authorization", "Bearer $key")
            .header("Accept", "application/json")
            .build()
        return WebSearchOutcome(WebSearchPolicy.parseBochaResults(postJson(request)), "博查")
    }

    private fun searchTavily(q: String, key: String): WebSearchOutcome {
        if (key.isBlank()) throw WebSearchException("未配置 Tavily 密钥")
        val payload = MiniJson.encodeObject(
            linkedMapOf(
                "api_key" to key,
                "query" to q,
                "max_results" to WebSearchPolicy.MAX_RESULTS,
            ),
        )
        val request = baseRequest("https://api.tavily.com/search")
            .post(payload.toRequestBody(JSON_MEDIA))
            .header("Accept", "application/json")
            .build()
        return WebSearchOutcome(WebSearchPolicy.parseTavilyResults(postJson(request)), "Tavily")
    }

    private fun searchSerper(q: String, key: String): WebSearchOutcome {
        if (key.isBlank()) throw WebSearchException("未配置 Serper 密钥")
        val payload = MiniJson.encodeObject(
            linkedMapOf(
                "q" to q,
                "num" to WebSearchPolicy.MAX_RESULTS,
            ),
        )
        val request = baseRequest("https://google.serper.dev/search")
            .post(payload.toRequestBody(JSON_MEDIA))
            .header("X-API-KEY", key)
            .header("Accept", "application/json")
            .build()
        return WebSearchOutcome(WebSearchPolicy.parseSerperResults(postJson(request)), "Serper")
    }

    private fun searchKimi(q: String, key: String): WebSearchOutcome {
        if (key.isBlank()) throw WebSearchException("未配置 Kimi 搜索密钥")
        val request = baseRequest(KimiWebSearch.REST_SEARCH_ENDPOINT)
            .post(KimiWebSearch.restSearchPayload(q, WebSearchPolicy.MAX_RESULTS).toRequestBody(JSON_MEDIA))
            .header("Authorization", "Bearer $key")
            .header("Accept", "application/json")
            .build()
        return WebSearchOutcome(KimiWebSearch.parseRestResults(postJson(request)), "Kimi")
    }

    private fun baseRequest(url: String): Request.Builder =
        Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept-Language", ACCEPT_LANGUAGE)

    private fun getHtml(url: String): String {
        val request = baseRequest(url).get().header("Accept", "text/html").build()
        execute(request).use { response ->
            val (text, _) = readBodyLimited(response)
            ensureSuccess(response.code, text)
            return text
        }
    }

    private fun postJson(request: Request): String {
        // 携带密钥的请求只允许同主机重定向，避免凭据被带往其他域名。
        execute(request, sameHostOnly = true).use { response ->
            val (text, _) = readBodyLimited(response)
            ensureSuccess(response.code, text)
            return text
        }
    }

    private fun ensureSuccess(status: Int, body: String) {
        if (status in 200..299) return
        val notice = WebSearchPolicy.antiBotNotice(status, body)
        throw WebSearchException(notice ?: "HTTP $status")
    }

    /** 手动重定向循环：最多 5 跳，每跳 Location 必须通过 isSafePublicUrl（含 HTTPS）。 */
    private fun execute(request: Request, sameHostOnly: Boolean = false): Response {
        var current = request
        var hops = 0
        while (true) {
            val response = http.newCall(current).execute()
            val code = response.code
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                val location = response.header("Location")
                response.close()
                if (location.isNullOrBlank()) throw WebSearchException("重定向缺少目标地址，已停止")
                val resolved = current.url.resolve(location)
                    ?: throw WebSearchException("重定向目标不安全，已停止")
                if (!WebSearchPolicy.isSafePublicUrl(resolved.toString())) {
                    throw WebSearchException("重定向目标不安全，已停止")
                }
                if (sameHostOnly && resolved.host != current.url.host) {
                    throw WebSearchException("重定向目标不安全，已停止")
                }
                hops++
                if (hops > MAX_REDIRECTS) throw WebSearchException("重定向次数过多，已停止")
                val builder = current.newBuilder().url(resolved)
                if (code == 303) builder.get()
                current = builder.build()
                continue
            }
            return response
        }
    }

    /** 用 source() 循环读并计数，超过 MAX_FETCH_BYTES 停止并标记截断。 */
    private fun readBodyLimited(response: Response): Pair<String, Boolean> {
        val body = response.body ?: throw WebSearchException("响应没有内容")
        val source = body.source()
        val buffer = Buffer()
        val limit = WebSearchPolicy.MAX_FETCH_BYTES.toLong()
        var total = 0L
        while (total < limit) {
            val read = source.read(buffer, minOf(limit - total, 65_536L))
            if (read < 0) break
            total += read
        }
        val truncated = total >= limit && !source.exhausted()
        val bytes = buffer.readByteArray()
        val charset = body.contentType()?.charset() ?: Charsets.UTF_8
        return String(bytes, charset) to truncated
    }

    private fun normalizePlainText(raw: String): String {
        val unified = raw.replace("\r\n", "\n").replace('\r', '\n')
        val out = StringBuilder()
        var blankRun = 0
        for (line in unified.split('\n')) {
            val clean = line.trim()
            if (clean.isEmpty()) {
                blankRun++
                if (blankRun <= 2 && out.isNotEmpty()) out.append('\n')
            } else {
                blankRun = 0
                if (out.isNotEmpty()) out.append('\n')
                out.append(clean)
            }
        }
        return out.toString().trim()
    }

    private fun friendlyError(e: Exception): String = when {
        e is WebSearchException -> e.message ?: "请求失败，已停止"
        e is UnknownHostException -> if (e.message == BLOCKED_MESSAGE) BLOCKED_MESSAGE else "无法解析目标域名"
        e is SocketTimeoutException -> "网络请求超时，已停止"
        e is SSLException -> "HTTPS 安全连接失败，已停止"
        else -> "网络请求失败，已停止"
    }

    companion object {
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 11; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/120.0 Mobile Safari/537.36 Hourchord/0.32"
        private const val ACCEPT_LANGUAGE = "zh-CN,zh;q=0.9"
        private const val BLOCKED_MESSAGE = "目标地址不允许访问"
        private const val MAX_REDIRECTS = 5
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

        /** 安全 OkHttp：解析出的任一地址被封锁即拒绝；禁自动重定向与失败重试。 */
        fun safeClient(): OkHttpClient =
            OkHttpClient.Builder()
                .dns(
                    object : Dns {
                        override fun lookup(hostname: String): List<InetAddress> {
                            val addresses = Dns.SYSTEM.lookup(hostname)
                            if (addresses.isEmpty() || addresses.any { WebSearchPolicy.isBlockedAddress(it) }) {
                                throw UnknownHostException(BLOCKED_MESSAGE)
                            }
                            return addresses
                        }
                    },
                )
                .followRedirects(false)
                .followSslRedirects(false)
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .callTimeout(45, TimeUnit.SECONDS)
                .retryOnConnectionFailure(false)
                .build()
    }
}

private class WebSearchException(message: String) : IOException(message)
