package com.hourchord.android

import java.net.InetAddress
import java.net.URI
import java.net.URLDecoder

/**
 * 联网搜索与网页读取的纯域模块：安全策略、HTML/JSON 解析与反拦截提示。
 * 不依赖 android.*，可在纯 JVM 单元测试直接运行；解析一律使用正则与字符串处理。
 * 安全红线：严格 HTTPS、拒绝内网/环回/元数据地址、遇拦截如实报告绝不绕过。
 */

internal data class WebSearchResult(val title: String, val url: String, val snippet: String)

internal data class WebSearchOutcome(
    val results: List<WebSearchResult>,
    val engineLabel: String,
    val notice: String = "",
)

internal data class WebFetchOutcome(
    val url: String,
    val title: String,
    val text: String,
    val truncated: Boolean,
)

internal data class WebSearchKeys(
    val bocha: String = "",
    val tavily: String = "",
    val serper: String = "",
    val kimi: String = "",
)

internal object WebSearchPolicy {
    const val MAX_RESULTS = 8
    const val MAX_FETCH_BYTES = 2_000_000
    const val MAX_TEXT_CHARS = 12_000

    private val whitespaceRun = Regex("\\s+")
    private val htmlComment = Regex("<!--[\\s\\S]*?-->")
    private val rawTextBlock = Regex(
        "<(script|style|noscript|template|svg|head)\\b[^>]*>[\\s\\S]*?</\\1\\s*>",
        RegexOption.IGNORE_CASE,
    )
    private val lineBreakTag = Regex("<br\\s*/?>", RegexOption.IGNORE_CASE)
    private val blockCloseTag = Regex("</(?:p|div|li|h[1-6]|tr)\\s*>", RegexOption.IGNORE_CASE)
    private val anyTag = Regex("<[^>]*>")
    private val titleTag = Regex("<title\\b[^>]*>([\\s\\S]*?)</title\\s*>", RegexOption.IGNORE_CASE)
    private val anchorTag = Regex("<a\\b([^>]*)>([\\s\\S]*?)</a\\s*>", RegexOption.IGNORE_CASE)
    private val liTag = Regex("<li\\b([^>]*)>", RegexOption.IGNORE_CASE)
    private val h2Tag = Regex("<h2\\b[^>]*>([\\s\\S]*?)</h2\\s*>", RegexOption.IGNORE_CASE)
    private val paragraphTag = Regex("<p\\b[^>]*>([\\s\\S]*?)</p\\s*>", RegexOption.IGNORE_CASE)
    private val attributePattern = Regex("""([a-zA-Z][a-zA-Z0-9_-]*)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'>]+))""")
    private val entityPattern = Regex(
        "&(amp|lt|gt|quot|apos|nbsp|#[0-9]+|#[xX][0-9a-fA-F]+);",
        RegexOption.IGNORE_CASE,
    )
    private val ipv4Literal = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")
    private val uddgParam = Regex("[?&]uddg=([^&]*)")

    /** trim、压缩连续空白为单个空格、上限 200 字。 */
    fun sanitizeQuery(raw: String): String =
        raw.trim().replace(whitespaceRun, " ").take(200).trim()

    /**
     * 仅允许公开 HTTPS 地址：无 userinfo、端口 -1/443，
     * 拒绝 localhost/.local/.internal/.localhost/metadata 主机与一切被封锁的 IP 字面量。
     * 非字面量主机名在此不做 DNS 解析，真实解析地址由安全 Dns 再校验一次。
     */
    fun isSafePublicUrl(url: String): Boolean {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return false
        return try {
            val uri = URI(trimmed)
            if (!uri.scheme.equals("https", ignoreCase = true)) return false
            if (uri.rawUserInfo != null) return false
            if (uri.port != -1 && uri.port != 443) return false
            val rawHost = uri.host ?: return false
            val host = rawHost.removePrefix("[").removeSuffix("]").lowercase()
            if (host.isEmpty()) return false
            if (host == "localhost" || host == "metadata" || host == "metadata.google.internal" ||
                host.endsWith(".localhost") || host.endsWith(".local") || host.endsWith(".internal")
            ) {
                return false
            }
            if (ipv4Literal.matches(host) || host.contains(':')) {
                val address = try {
                    InetAddress.getByName(host)
                } catch (e: Exception) {
                    return false
                }
                if (isBlockedAddress(address)) return false
            }
            true
        } catch (e: Exception) {
            false
        }
    }

    /** 环回/私网/链路本地/CGNAT/元数据相关地址一律拒绝。 */
    fun isBlockedAddress(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
            address.isSiteLocalAddress || address.isMulticastAddress
        ) {
            return true
        }
        val bytes = address.address
        if (bytes.size == 4) return isBlockedIpv4(bytes)
        if (bytes.size == 16) {
            // fc00::/7（IPv6 唯一本地地址）
            if ((bytes[0].toInt() and 0xFE) == 0xFC) return true
            // IPv4 映射地址 ::ffff:a.b.c.d 按内嵌 IPv4 再校验
            var mapped = true
            for (i in 0 until 10) {
                if (bytes[i] != 0.toByte()) {
                    mapped = false
                    break
                }
            }
            if (mapped && bytes[10] == 0xFF.toByte() && bytes[11] == 0xFF.toByte()) {
                return isBlockedIpv4(bytes.copyOfRange(12, 16))
            }
        }
        return false
    }

    private fun isBlockedIpv4(b: ByteArray): Boolean {
        val b0 = b[0].toInt() and 0xFF
        val b1 = b[1].toInt() and 0xFF
        val b2 = b[2].toInt() and 0xFF
        if (b0 == 100 && b1 in 64..127) return true // 100.64.0.0/10 CGNAT
        if (b0 == 192 && b1 == 0 && b2 == 0) return true // 192.0.0.0/24
        if (b0 == 198 && (b1 == 18 || b1 == 19)) return true // 198.18.0.0/15
        if (b0 >= 240) return true // 240.0.0.0/4（含受限广播）
        return false
    }

    /** 解码 amp/lt/gt/quot/apos/nbsp 与 &#十进制;/&#x十六进制; 实体，单趟替换避免二次解码。 */
    fun decodeHtmlEntities(text: String): String =
        entityPattern.replace(text) { match ->
            val body = match.groupValues[1]
            when {
                body.equals("amp", ignoreCase = true) -> "&"
                body.equals("lt", ignoreCase = true) -> "<"
                body.equals("gt", ignoreCase = true) -> ">"
                body.equals("quot", ignoreCase = true) -> "\""
                body.equals("apos", ignoreCase = true) -> "'"
                body.equals("nbsp", ignoreCase = true) -> " "
                body.startsWith("#x", ignoreCase = true) -> codePointText(body.substring(2), 16, match.value)
                body.startsWith("#") -> codePointText(body.substring(1), 10, match.value)
                else -> match.value
            }
        }

    private fun codePointText(digits: String, radix: Int, fallback: String): String =
        try {
            val code = digits.toInt(radix)
            if (code in 0..0x10FFFF && code !in 0xD800..0xDFFF) String(Character.toChars(code)) else fallback
        } catch (e: NumberFormatException) {
            fallback
        }

    /**
     * 提取可读正文：去 script/style/noscript/template/svg/head 与注释，
     * br/p/div/li/h1-6/tr 闭标签转换行，去其余标签、解码实体，
     * 行 trim、3+ 连续空行压 2、首尾 trim，最后截断 maxChars。
     */
    fun htmlToReadableText(html: String, maxChars: Int = MAX_TEXT_CHARS): String {
        if (maxChars <= 0) return ""
        return try {
            var text = htmlComment.replace(html, "")
            text = rawTextBlock.replace(text, "")
            text = lineBreakTag.replace(text, "\n")
            text = blockCloseTag.replace(text, "\n")
            text = anyTag.replace(text, "")
            text = decodeHtmlEntities(text)
            normalizeLines(text).take(maxChars)
        } catch (e: Exception) {
            ""
        }
    }

    private fun normalizeLines(text: String): String {
        val unified = text.replace("\r\n", "\n").replace('\r', '\n')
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

    /** <title> 内容：去标签、解码实体、trim，上限 120 字。 */
    fun htmlTitle(html: String): String =
        try {
            val match = titleTag.find(html) ?: return ""
            val inner = anyTag.replace(match.groupValues[1], "")
            decodeHtmlEntities(inner).trim().take(120)
        } catch (e: Exception) {
            ""
        }

    /** DuckDuckGo HTML 版结果：result__a 链接（uddg 跳转须解码）+ result__snippet 摘要。 */
    fun parseDuckDuckGoHtml(html: String, max: Int = MAX_RESULTS): List<WebSearchResult> {
        if (max <= 0) return emptyList()
        return try {
            val anchors = anchorTag.findAll(html).toList()
            val resultAnchors = anchors.filter { hasClass(it.groupValues[1], "result__a") }
            val snippetAnchors = anchors.filter { hasClass(it.groupValues[1], "result__snippet") }
            val out = mutableListOf<WebSearchResult>()
            for ((index, match) in resultAnchors.withIndex()) {
                if (out.size >= max) break
                val rawHref = decodeHtmlEntities(attribute(match.groupValues[1], "href").orEmpty()).trim()
                val url = resolveDdgHref(rawHref) ?: continue
                if (!url.startsWith("http://", ignoreCase = true) &&
                    !url.startsWith("https://", ignoreCase = true)
                ) {
                    continue
                }
                val nextStart = if (index + 1 < resultAnchors.size) {
                    resultAnchors[index + 1].range.first
                } else {
                    Int.MAX_VALUE
                }
                val snippetMatch = snippetAnchors.firstOrNull {
                    it.range.first > match.range.last && it.range.first < nextStart
                }
                out.add(
                    WebSearchResult(
                        title = cleanInline(match.groupValues[2]),
                        url = url,
                        snippet = snippetMatch?.let { cleanInline(it.groupValues[2]) }.orEmpty(),
                    ),
                )
            }
            out
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun resolveDdgHref(href: String): String? {
        if (href.isEmpty()) return null
        val isRedirect = href.startsWith("//duckduckgo.com/l/") ||
            href.startsWith("/l/") ||
            href.startsWith("https://duckduckgo.com/l/") ||
            href.startsWith("http://duckduckgo.com/l/")
        if (!isRedirect) return href
        val encoded = uddgParam.find(href)?.groupValues?.get(1) ?: return null
        return try {
            URLDecoder.decode(encoded, "UTF-8")
        } catch (e: Exception) {
            null
        }
    }

    /** Bing HTML 结果：<li class="b_algo"> 块内 h2>a[href] 与 p 摘要。 */
    fun parseBingHtml(html: String, max: Int = MAX_RESULTS): List<WebSearchResult> {
        if (max <= 0) return emptyList()
        return try {
            val blocks = liTag.findAll(html).filter { hasClass(it.groupValues[1], "b_algo") }.toList()
            val out = mutableListOf<WebSearchResult>()
            for ((index, match) in blocks.withIndex()) {
                if (out.size >= max) break
                val end = if (index + 1 < blocks.size) blocks[index + 1].range.first else html.length
                val block = html.substring(match.range.first, end)
                val h2 = h2Tag.find(block) ?: continue
                val anchor = anchorTag.find(h2.groupValues[1]) ?: continue
                val url = decodeHtmlEntities(attribute(anchor.groupValues[1], "href").orEmpty()).trim()
                if (!url.startsWith("http://", ignoreCase = true) &&
                    !url.startsWith("https://", ignoreCase = true)
                ) {
                    continue
                }
                val paragraph = paragraphTag.find(block)
                out.add(
                    WebSearchResult(
                        title = cleanInline(anchor.groupValues[2]),
                        url = url,
                        snippet = paragraph?.let { cleanInline(it.groupValues[1]) }.orEmpty(),
                    ),
                )
            }
            out
        } catch (e: Exception) {
            emptyList()
        }
    }

    /** 博查 JSON：data.webPages.value[] {name,url,snippet}，容忍字段缺失。 */
    fun parseBochaResults(json: String): List<WebSearchResult> =
        try {
            val root = MiniJson.parseObject(json)
            val webPages = (root["data"] as? Map<*, *>)?.get("webPages") as? Map<*, *>
            val items = webPages?.get("value") as? List<*>
            items.orEmpty().mapNotNull { item ->
                val map = item as? Map<*, *> ?: return@mapNotNull null
                val url = (map["url"] as? String).orEmpty().trim()
                if (url.isEmpty()) return@mapNotNull null
                WebSearchResult(
                    title = (map["name"] as? String).orEmpty().trim(),
                    url = url,
                    snippet = (map["snippet"] as? String).orEmpty().trim(),
                )
            }
        } catch (e: Exception) {
            emptyList()
        }

    /** Tavily JSON：results[] {title,url,content}，容忍字段缺失。 */
    fun parseTavilyResults(json: String): List<WebSearchResult> =
        try {
            val root = MiniJson.parseObject(json)
            val items = root["results"] as? List<*>
            items.orEmpty().mapNotNull { item ->
                val map = item as? Map<*, *> ?: return@mapNotNull null
                val url = (map["url"] as? String).orEmpty().trim()
                if (url.isEmpty()) return@mapNotNull null
                WebSearchResult(
                    title = (map["title"] as? String).orEmpty().trim(),
                    url = url,
                    snippet = (map["content"] as? String).orEmpty().trim(),
                )
            }
        } catch (e: Exception) {
            emptyList()
        }

    /** Serper JSON：organic[] {title,link,snippet}，容忍字段缺失。 */
    fun parseSerperResults(json: String): List<WebSearchResult> =
        try {
            val root = MiniJson.parseObject(json)
            val items = root["organic"] as? List<*>
            items.orEmpty().mapNotNull { item ->
                val map = item as? Map<*, *> ?: return@mapNotNull null
                val url = (map["link"] as? String).orEmpty().trim()
                if (url.isEmpty()) return@mapNotNull null
                WebSearchResult(
                    title = (map["title"] as? String).orEmpty().trim(),
                    url = url,
                    snippet = (map["snippet"] as? String).orEmpty().trim(),
                )
            }
        } catch (e: Exception) {
            emptyList()
        }

    /** 反拦截提示：403/429/503 如实报告拒绝；200 页面含人机验证特征时停止读取；否则 null。 */
    fun antiBotNotice(status: Int, body: String): String? {
        if (status == 403 || status == 429 || status == 503) {
            return "目标网站拒绝自动访问（HTTP $status），未绕过任何拦截"
        }
        if (status == 200) {
            val head = body.take(4000).lowercase()
            val markers = listOf("captcha", "verify", "验证码", "人机验证", "cf-chl", "challenge")
            if (markers.any { head.contains(it) }) {
                return "目标页面要求人机验证，已停止读取"
            }
        }
        return null
    }

    private fun attribute(tagBody: String, name: String): String? {
        for (match in attributePattern.findAll(tagBody)) {
            if (match.groupValues[1].equals(name, ignoreCase = true)) {
                return match.groups[2]?.value ?: match.groups[3]?.value ?: match.groups[4]?.value ?: ""
            }
        }
        return null
    }

    private fun hasClass(tagBody: String, token: String): Boolean =
        attribute(tagBody, "class").orEmpty().split(whitespaceRun).contains(token)

    private fun cleanInline(html: String): String =
        decodeHtmlEntities(anyTag.replace(html, "")).trim()
}
