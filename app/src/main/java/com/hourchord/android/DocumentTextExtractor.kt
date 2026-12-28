package com.hourchord.android

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.StringReader
import java.util.Locale
import java.util.zip.InflaterInputStream
import java.util.zip.ZipInputStream
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler

internal const val DOCUMENT_MAX_BYTES = 10 * 1024 * 1024
internal const val DOCUMENT_EXPANDED_MAX_BYTES = 12 * 1024 * 1024
internal const val DOCUMENT_TEXT_MAX_CHARS = 60_000
internal const val DOCUMENT_PDF_MAX_PAGES = 80
internal const val DOCUMENT_PDF_MAX_VISUAL_PAGES = 6

internal data class ExtractedDocument(
    val text: String,
    val truncated: Boolean = false,
    val pageLimited: Boolean = false,
    val visualPageNumbers: List<Int> = emptyList(),
)

internal class DocumentParseException(message: String) : IllegalArgumentException(message)

internal fun legacyDocumentNotice(name: String): String? = when (name.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
    "doc", "xls", "ppt" -> "旧版 .${name.substringAfterLast('.')} 暂不支持直接解析，请转换为 .${name.substringAfterLast('.')}x 后重试；文件已保留在本机"
    else -> null
}

internal fun extractDocumentText(name: String, bytes: ByteArray): ExtractedDocument {
    if (bytes.isEmpty()) throw DocumentParseException("文件为空")
    if (bytes.size > DOCUMENT_MAX_BYTES) throw DocumentParseException("文档超过 10 MB 上限")
    val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
    return when (extension) {
        "docx", "xlsx", "pptx" -> extractOpenXml(bytes, extension)
        "pdf" -> extractPdf(bytes)
        "doc", "xls", "ppt" -> throw DocumentParseException(legacyDocumentNotice(name) ?: "请转换为新版 Office 格式")
        else -> throw DocumentParseException("暂不支持 .$extension 正文解析")
    }
}

private fun boundedDocumentText(
    raw: String,
    visualPages: List<Int> = emptyList(),
    pageLimited: Boolean = false,
    truncated: Boolean = false,
): ExtractedDocument {
    val normalized = raw.replace("\r\n", "\n").replace('\r', '\n')
        .lines().map { it.trimEnd() }.joinToString("\n")
        .replace(Regex("\n{3,}"), "\n\n").trim()
    return ExtractedDocument(
        text = normalized.take(DOCUMENT_TEXT_MAX_CHARS),
        truncated = truncated || normalized.length > DOCUMENT_TEXT_MAX_CHARS,
        pageLimited = pageLimited,
        visualPageNumbers = visualPages.take(DOCUMENT_PDF_MAX_VISUAL_PAGES),
    )
}

private data class OfficeEntry(val name: String, val bytes: ByteArray)

private fun readOfficeEntries(bytes: ByteArray, extension: String): List<OfficeEntry> {
    val entries = mutableListOf<OfficeEntry>()
    var entryCount = 0
    var expandedBytes = 0
    ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
        while (true) {
            val entry = zip.nextEntry ?: break
            entryCount += 1
            if (entryCount > 512) throw DocumentParseException("Office 包条目过多，已停止解析")
            if (entry.isDirectory) continue
            val name = entry.name.replace('\\', '/')
            val wanted = when (extension) {
                "docx" -> name == "word/document.xml"
                "pptx" -> Regex("ppt/slides/slide\\d+\\.xml").matches(name)
                "xlsx" -> name == "xl/sharedStrings.xml" || Regex("xl/worksheets/sheet\\d+\\.xml").matches(name)
                else -> false
            }
            if (!wanted) continue
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = zip.read(buffer)
                if (count < 0) break
                if (count == 0) continue
                expandedBytes += count
                if (count > DOCUMENT_EXPANDED_MAX_BYTES || expandedBytes > DOCUMENT_EXPANDED_MAX_BYTES) {
                    throw DocumentParseException("Office 解压后超过 12 MB 安全上限")
                }
                output.write(buffer, 0, count)
            }
            entries += OfficeEntry(name, output.toByteArray())
        }
    }
    return entries.sortedWith(compareBy({ officePageNumber(it.name) }, { it.name }))
}

private fun officePageNumber(name: String): Int =
    Regex("(?:slide|sheet)(\\d+)\\.xml$").find(name)?.groupValues?.get(1)?.toIntOrNull() ?: 0

private data class OfficeXmlNode(
    val name: String,
    val attributes: Map<String, String>,
    val children: MutableList<OfficeXmlNode> = mutableListOf(),
    val text: StringBuilder = StringBuilder(),
) {
    fun descendants(target: String): List<OfficeXmlNode> {
        val result = mutableListOf<OfficeXmlNode>()
        val stack = mutableListOf(this)
        while (stack.isNotEmpty()) {
            val current = stack.removeAt(stack.lastIndex)
            for (index in current.children.indices.reversed()) stack += current.children[index]
            if (current !== this && current.name == target) result += current
        }
        return result
    }

    fun textOf(target: String): String = descendants(target).joinToString("") { it.text.toString() }
}

private class OfficeXmlHandler : DefaultHandler() {
    val root = OfficeXmlNode("#root", emptyMap())
    private val stack = mutableListOf(root)
    private var nodeCount = 0
    private var textChars = 0

    override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes) {
        if (stack.size > 128 || ++nodeCount > 200_000) throw SAXException("XML 结构超过安全上限")
        val name = localName?.takeIf(String::isNotBlank) ?: qName.orEmpty().substringAfter(':')
        val attrs = buildMap {
            for (index in 0 until attributes.length) {
                val key = attributes.getLocalName(index).ifBlank { attributes.getQName(index).substringAfter(':') }
                put(key, attributes.getValue(index))
            }
        }
        val node = OfficeXmlNode(name, attrs)
        stack.last().children += node
        stack += node
    }

    override fun characters(ch: CharArray, start: Int, length: Int) {
        textChars += length
        if (textChars > 4_000_000) throw SAXException("XML 文本超过安全上限")
        stack.last().text.append(ch, start, length)
    }

    override fun endElement(uri: String?, localName: String?, qName: String?) {
        if (stack.size > 1) stack.removeAt(stack.lastIndex)
    }

    override fun resolveEntity(publicId: String?, systemId: String?): InputSource = InputSource(StringReader(""))
}

private fun officeXmlContainsDoctype(bytes: ByteArray): Boolean {
    val encoding = when {
        bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() -> Charsets.UTF_16BE
        bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() -> Charsets.UTF_16LE
        bytes.size >= 2 && bytes[0] == 0.toByte() && bytes[1] == '<'.code.toByte() -> Charsets.UTF_16BE
        bytes.size >= 2 && bytes[0] == '<'.code.toByte() && bytes[1] == 0.toByte() -> Charsets.UTF_16LE
        else -> Charsets.UTF_8
    }
    return String(bytes, encoding).contains("<!DOCTYPE", ignoreCase = true)
}

private fun parseOfficeXml(bytes: ByteArray): OfficeXmlNode {
    if (officeXmlContainsDoctype(bytes)) {
        throw DocumentParseException("Office XML 禁止包含 DTD")
    }
    val handler = OfficeXmlHandler()
    try {
        val factory = SAXParserFactory.newInstance()
        factory.isNamespaceAware = true
        // Android 的 SAX 实现未必支持全部 Xerces 特性；DTD 已由编码感知预检严格拒绝。
        runCatching { factory.setFeature(javax.xml.XMLConstants.FEATURE_SECURE_PROCESSING, true) }
        runCatching { factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        runCatching { factory.setFeature("http://xml.org/sax/features/external-general-entities", false) }
        runCatching { factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        runCatching { factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
        factory.newSAXParser().parse(ByteArrayInputStream(bytes), handler)
    } catch (error: DocumentParseException) {
        throw error
    } catch (_: Exception) {
        throw DocumentParseException("Office XML 无法安全解析，文件可能损坏或当前系统不支持所需安全配置")
    }
    return handler.root
}

private fun officeParagraph(node: OfficeXmlNode): String = buildString {
    val stack = mutableListOf(node)
    while (stack.isNotEmpty()) {
        val current = stack.removeAt(stack.lastIndex)
        for (index in current.children.indices.reversed()) stack += current.children[index]
        when (current.name) {
            "t" -> append(current.text)
            "tab" -> append('\t')
            "br", "cr" -> append('\n')
        }
    }
}.trim()

private fun extractOpenXml(bytes: ByteArray, extension: String): ExtractedDocument {
    val entries = readOfficeEntries(bytes, extension)
    if (entries.isEmpty()) throw DocumentParseException("Office 包中未找到正文，文件可能不是有效的 .$extension")
    val raw = when (extension) {
        "docx" -> {
            val root = parseOfficeXml(entries.single().bytes)
            root.descendants("p").map(::officeParagraph).filter(String::isNotBlank).joinToString("\n")
        }
        "pptx" -> entries.joinToString("\n\n") { entry ->
            val root = parseOfficeXml(entry.bytes)
            val page = officePageNumber(entry.name)
            val paragraphs = root.descendants("p").map(::officeParagraph).filter(String::isNotBlank)
            "[第 $page 页]\n" + paragraphs.joinToString("\n")
        }
        "xlsx" -> {
            val shared = entries.firstOrNull { it.name == "xl/sharedStrings.xml" }?.let { entry ->
                parseOfficeXml(entry.bytes).descendants("si").map { it.textOf("t") }
            }.orEmpty()
            entries.filter { it.name.startsWith("xl/worksheets/") }.joinToString("\n\n") { entry ->
                val root = parseOfficeXml(entry.bytes)
                val rows = root.descendants("row").map { row ->
                    row.descendants("c").mapNotNull { cell ->
                        val type = cell.attributes["t"].orEmpty()
                        val value = when (type) {
                            "s" -> cell.textOf("v").trim().toIntOrNull()?.let(shared::getOrNull).orEmpty()
                            "inlineStr" -> cell.descendants("t").joinToString("") { it.text.toString() }
                            else -> cell.textOf("v")
                        }.trim()
                        if (value.isEmpty()) null else "${cell.attributes["r"].orEmpty()}: $value"
                    }
                }.map { it.joinToString("\t") }.filter(String::isNotBlank)
                "[工作表 ${officePageNumber(entry.name)}]\n" + rows.joinToString("\n")
            }
        }
        else -> ""
    }
    if (raw.isBlank()) throw DocumentParseException("文档中没有可提取的正文")
    return boundedDocumentText(raw)
}

private data class PdfObject(val number: Int, val body: String, val stream: ByteArray?)
private data class PdfPageText(val number: Int, val text: String)
private data class PdfDecodedText(val text: String, val truncated: Boolean)
private data class PdfCMap(val entries: Map<String, String>) {
    private val lengths = entries.keys.map { it.length / 2 }.distinct().sortedDescending()
    fun decode(bytes: ByteArray, maxChars: Int = DOCUMENT_TEXT_MAX_CHARS): PdfDecodedText {
        if (entries.isEmpty()) return decodePlainPdfTextBounded(bytes, maxChars)
        val output = StringBuilder()
        var index = 0
        fun append(value: String): Boolean {
            val remaining = maxChars - output.length
            if (value.length > remaining) {
                output.append(value.take(remaining.coerceAtLeast(0)))
                return false
            }
            output.append(value)
            return true
        }
        while (index < bytes.size) {
            var consumed = 0
            for (candidate in lengths) {
                if (index + candidate > bytes.size) continue
                val key = bytes.copyOfRange(index, index + candidate).toPdfHex()
                val value = entries[key]
                if (value != null) {
                    if (!append(value)) return PdfDecodedText(output.toString(), true)
                    consumed = candidate
                    break
                }
            }
            if (consumed == 0) {
                val value = bytes[index].toInt() and 0xFF
                if (value in 32..126 && !append(value.toChar().toString())) {
                    return PdfDecodedText(output.toString(), true)
                }
                consumed = 1
            }
            index += consumed
        }
        return PdfDecodedText(output.toString(), false)
    }
}

private sealed interface PdfToken
private data class PdfTextToken(val bytes: ByteArray) : PdfToken
private data class PdfNameToken(val value: String) : PdfToken
private data class PdfNumberToken(val value: Double) : PdfToken
private data class PdfArrayToken(val values: List<PdfToken>) : PdfToken
private data class PdfOperatorToken(val value: String) : PdfToken

private class PdfTokenizer(private val source: String) {
    private var index = 0
    fun tokens(): List<PdfToken> {
        val result = mutableListOf<PdfToken>()
        while (index < source.length && result.size < 200_000) {
            skipSpace()
            if (index >= source.length) break
            nextToken(0)?.let(result::add) ?: break
        }
        return result
    }

    private fun skipSpace() {
        while (index < source.length) {
            when (source[index]) {
                ' ', '\t', '\r', '\n', '\u0000', '\u000C' -> index++
                '%' -> {
                    while (index < source.length && source[index] != '\n' && source[index] != '\r') index++
                }
                else -> return
            }
        }
    }

    private fun nextToken(depth: Int): PdfToken? {
        if (depth > 32) throw DocumentParseException("PDF 内容嵌套超过安全上限")
        if (index >= source.length) return null
        return when (source[index]) {
            '(' -> PdfTextToken(readLiteral())
            '<' -> if (index + 1 < source.length && source[index + 1] == '<') {
                index += 2
                PdfOperatorToken("<<")
            } else PdfTextToken(readHex())
            '[' -> readArray(depth + 1)
            ']' -> {
                index++
                PdfOperatorToken("]")
            }
            '/' -> PdfNameToken(readBare().substring(1))
            else -> {
                val value = readBare()
                if (value.isEmpty()) {
                    index++
                    PdfOperatorToken("")
                } else value.toDoubleOrNull()?.let(::PdfNumberToken) ?: PdfOperatorToken(value)
            }
        }
    }

    private fun readBare(): String {
        val start = index
        if (source[index] == '/') index++
        while (index < source.length && !" \t\r\n\u0000\u000C[]<>()/{}%".contains(source[index])) index++
        return source.substring(start, index)
    }

    private fun readLiteral(): ByteArray {
        index++
        val output = ByteArrayOutputStream()
        var depth = 1
        while (index < source.length && depth > 0) {
            val char = source[index++]
            when (char) {
                '(' -> {
                    depth++
                    output.write('('.code)
                }
                ')' -> {
                    depth--
                    if (depth > 0) output.write(')'.code)
                }
                '\\' -> {
                    if (index >= source.length) break
                    when (val escaped = source[index++]) {
                        'n' -> output.write('\n'.code)
                        'r' -> output.write('\r'.code)
                        't' -> output.write('\t'.code)
                        'b' -> output.write('\b'.code)
                        'f' -> output.write('\u000C'.code)
                        '\r' -> if (index < source.length && source[index] == '\n') index++
                        '\n' -> Unit
                        in '0'..'7' -> {
                            var value = escaped - '0'
                            var digits = 1
                            while (digits < 3 && index < source.length && source[index] in '0'..'7') {
                                value = value * 8 + (source[index++] - '0')
                                digits++
                            }
                            output.write(value and 0xFF)
                        }
                        else -> output.write(escaped.code and 0xFF)
                    }
                }
                else -> output.write(char.code and 0xFF)
            }
        }
        return output.toByteArray()
    }

    private fun readHex(): ByteArray {
        index++
        val start = index
        while (index < source.length && source[index] != '>') index++
        val value = source.substring(start, index).filterNot(Char::isWhitespace)
        if (index < source.length) index++
        return value.pdfHexToBytes()
    }

    private fun readArray(depth: Int): PdfArrayToken {
        if (depth > 32) throw DocumentParseException("PDF 内容嵌套超过安全上限")
        index++
        val values = mutableListOf<PdfToken>()
        while (index < source.length && values.size < 20_000) {
            skipSpace()
            if (index >= source.length) break
            if (source[index] == ']') {
                index++
                break
            }
            nextToken(depth)?.let(values::add) ?: break
        }
        return PdfArrayToken(values)
    }
}

private fun decodePlainPdfTextBounded(bytes: ByteArray, maxChars: Int): PdfDecodedText {
    val text = decodePlainPdfText(bytes)
    return PdfDecodedText(text.take(maxChars.coerceAtLeast(0)), text.length > maxChars)
}

private fun decodePdfContent(
    content: String,
    fonts: Map<String, PdfCMap>,
    fallback: PdfCMap?,
    maxChars: Int = DOCUMENT_TEXT_MAX_CHARS,
): PdfDecodedText {
    val output = StringBuilder()
    var truncated = false
    var fontName = ""
    var operands = mutableListOf<PdfToken>()
    fun appendRaw(value: String) {
        val remaining = maxChars - output.length
        if (value.length > remaining) truncated = true
        output.append(value.take(remaining.coerceAtLeast(0)))
    }
    fun appendLine() {
        if (output.isNotEmpty() && output.last() != '\n') appendRaw("\n")
    }
    fun appendText(token: PdfTextToken): Boolean {
        if (output.length >= maxChars) {
            truncated = true
            return false
        }
        val map = fonts[fontName] ?: fallback.takeIf { fonts.isEmpty() }
        val decoded = map?.decode(token.bytes, maxChars - output.length)
            ?: decodePlainPdfTextBounded(token.bytes, maxChars - output.length)
        output.append(decoded.text)
        truncated = truncated || decoded.truncated
        return !decoded.truncated
    }
    val tokens = PdfTokenizer(content).tokens()
    for (token in tokens) {
        if (output.length >= maxChars && token is PdfTextToken) {
            truncated = true
            break
        }
        if (token !is PdfOperatorToken) {
            operands += token
            continue
        }
        when (token.value) {
            "Tf" -> fontName = operands.filterIsInstance<PdfNameToken>().lastOrNull()?.value.orEmpty()
            "Tj" -> operands.filterIsInstance<PdfTextToken>().lastOrNull()?.let {
                if (!appendText(it)) truncated = true
            }
            "TJ" -> {
                val finished = operands.filterIsInstance<PdfArrayToken>().lastOrNull()?.values?.all { item ->
                    when (item) {
                        is PdfTextToken -> appendText(item)
                        is PdfNumberToken -> {
                            if (item.value <= -120) appendRaw(" ")
                            true
                        }
                        else -> true
                    }
                } ?: true
                if (!finished) truncated = true
            }
            "Td", "TD", "T*", "ET" -> appendLine()
            "'", "\"" -> {
                appendLine()
                operands.filterIsInstance<PdfTextToken>().lastOrNull()?.let(::appendText)
            }
        }
        operands = mutableListOf()
    }
    val normalized = output.toString().lines().map { it.trim().replace(Regex("[ \\t]+"), " ") }
        .filter(String::isNotBlank).joinToString("\n")
    return PdfDecodedText(normalized.take(maxChars.coerceAtLeast(0)), truncated || normalized.length > maxChars)
}

private fun decodePlainPdfText(bytes: ByteArray): String {
    if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
        return String(bytes, Charsets.UTF_16BE).removePrefix("\uFEFF")
    }
    return String(bytes, Charsets.ISO_8859_1).replace('\u0000', ' ')
}

private fun ByteArray.toPdfHex(): String = joinToString("") { "%02X".format(it.toInt() and 0xFF) }
private fun String.pdfHexToBytes(): ByteArray {
    val clean = filterNot(Char::isWhitespace).filter { it.isDigit() || it.lowercaseChar() in 'a'..'f' }
    val padded = if (clean.length % 2 == 0) clean else clean + "0"
    return ByteArray(padded.length / 2) { index -> padded.substring(index * 2, index * 2 + 2).toInt(16).toByte() }
}

private fun unicodeFromHex(hex: String): String {
    val bytes = hex.pdfHexToBytes()
    return if (bytes.size % 2 == 0) String(bytes, Charsets.UTF_16BE) else decodePlainPdfText(bytes)
}

private fun parsePdfCMap(stream: ByteArray): PdfCMap {
    val source = String(stream, Charsets.ISO_8859_1)
    val map = mutableMapOf<String, String>()
    Regex("beginbfchar(.*?)endbfchar", RegexOption.DOT_MATCHES_ALL).findAll(source).forEach { section ->
        Regex("<([0-9A-Fa-f\\s]+)>\\s*<([0-9A-Fa-f\\s]+)>").findAll(section.groupValues[1]).forEach { match ->
            if (map.size >= 65_536) return@forEach
            val key = match.groupValues[1].pdfHexToBytes().toPdfHex()
            map[key] = unicodeFromHex(match.groupValues[2])
        }
    }
    Regex("beginbfrange(.*?)endbfrange", RegexOption.DOT_MATCHES_ALL).findAll(source).forEach { section ->
        val body = section.groupValues[1]
        Regex("<([0-9A-Fa-f]+)>\\s*<([0-9A-Fa-f]+)>\\s*<([0-9A-Fa-f]+)>").findAll(body).forEach { match ->
            val startBytes = match.groupValues[1].pdfHexToBytes()
            val start = match.groupValues[1].toLong(16)
            val end = match.groupValues[2].toLong(16)
            if (end < start || end - start > 65_536) return@forEach
            val destination = match.groupValues[3]
            val destinationStart = destination.toLongOrNull(16) ?: return@forEach
            for (offset in 0..(end - start)) {
                if (map.size >= 65_536) break
                val key = (start + offset).toString(16).padStart(startBytes.size * 2, '0').uppercase()
                val value = (destinationStart + offset).toString(16).padStart(destination.length, '0')
                map[key] = unicodeFromHex(value)
            }
        }
        Regex("<([0-9A-Fa-f]+)>\\s*<([0-9A-Fa-f]+)>\\s*\\[([^]]+)]").findAll(body).forEach { match ->
            val startBytes = match.groupValues[1].pdfHexToBytes()
            val start = match.groupValues[1].toLong(16)
            val values = Regex("<([0-9A-Fa-f]+)>").findAll(match.groupValues[3]).toList()
            values.forEachIndexed { index, value ->
                if (map.size >= 65_536) return@forEachIndexed
                val key = (start + index).toString(16).padStart(startBytes.size * 2, '0').uppercase()
                map[key] = unicodeFromHex(value.groupValues[1])
            }
        }
    }
    return PdfCMap(map)
}

private fun readBoundedStream(input: InputStream, limit: Int): ByteArray {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    var total = 0
    while (true) {
        val count = input.read(buffer)
        if (count < 0) break
        if (count == 0) continue
        total += count
        if (total > limit) throw DocumentParseException("PDF 流解压后超过安全上限")
        output.write(buffer, 0, count)
    }
    return output.toByteArray()
}

private fun pdfObjects(raw: String): Map<Int, PdfObject> {
    val result = mutableMapOf<Int, PdfObject>()
    val starts = Regex("(\\d+)\\s+\\d+\\s+obj\\b").findAll(raw).take(20_001).toList()
    if (starts.size > 20_000) throw DocumentParseException("PDF 对象数量超过安全上限")
    var expanded = 0
    starts.forEach { match ->
        val number = match.groupValues[1].toInt()
        val bodyStart = match.range.last + 1
        val bodyEnd = raw.indexOf("endobj", bodyStart).takeIf { it >= 0 } ?: return@forEach
        val body = raw.substring(bodyStart, bodyEnd)
        val streamMatch = Regex("\\bstream\\r?\\n").find(body)
        var stream: ByteArray? = null
        // 字典只保留 stream 之前的内容，避免把正文中的同名文本误当作 PDF 属性。
        val dictionary = streamMatch?.let { body.substring(0, it.range.first) } ?: body
        if (streamMatch != null) {
            val dataStart = bodyStart + streamMatch.range.last + 1
            val declaredLength = Regex("/Length\\s+(\\d+)\\b").find(dictionary)?.groupValues?.get(1)?.toIntOrNull()
            val lengthEnd = declaredLength?.let { dataStart + it }
            val dataEnd = lengthEnd?.takeIf { it in dataStart..raw.length }
                ?: raw.indexOf("endstream", dataStart).takeIf { it >= dataStart }?.let { end ->
                    // 无直接长度时仅移除 stream 与 endstream 之间的一个分隔换行。
                    var contentEnd = end
                    if (contentEnd > dataStart && raw[contentEnd - 1] == '\n') contentEnd--
                    if (contentEnd > dataStart && raw[contentEnd - 1] == '\r') contentEnd--
                    contentEnd
                } ?: bodyEnd
            val data = raw.substring(dataStart, dataEnd).toByteArray(Charsets.ISO_8859_1)
            if (!Regex("/Subtype\\s*/Image\\b").containsMatchIn(dictionary)) {
                stream = if (Regex("/FlateDecode\\b").containsMatchIn(pdfValue(dictionary, "Filter"))) {
                    runCatching { InflaterInputStream(ByteArrayInputStream(data)).use { readBoundedStream(it, DOCUMENT_EXPANDED_MAX_BYTES) } }
                        .getOrElse { throw DocumentParseException("PDF 压缩流损坏或超过安全上限") }
                } else data
                expanded += stream.size
                if (expanded > 32 * 1024 * 1024) throw DocumentParseException("PDF 解压总量超过 32 MB 安全上限")
            }
        }
        result[number] = PdfObject(number, dictionary, stream)
    }
    return result
}

private fun pdfValue(source: String, key: String): String {
    val match = Regex("/${Regex.escape(key)}\\b").find(source) ?: return ""
    var index = match.range.last + 1
    while (index < source.length && source[index].isWhitespace()) index++
    if (index >= source.length) return ""
    if (source.startsWith("<<", index)) {
        val start = index
        var depth = 0
        while (index < source.length - 1) {
            val pair = source.substring(index, index + 2)
            if (pair == "<<") {
                depth++
                index += 2
            } else if (pair == ">>") {
                depth--
                index += 2
                if (depth == 0) return source.substring(start, index)
            } else index++
        }
    }
    if (source[index] == '[') {
        val start = index
        var depth = 0
        while (index < source.length) {
            when (source[index]) {
                '[' -> depth++
                ']' -> {
                    depth--
                    if (depth == 0) return source.substring(start, index + 1)
                }
            }
            index++
        }
    }
    return Regex("\\d+\\s+\\d+\\s+R|/[A-Za-z0-9_.-]+|[-+]?\\d+(?:\\.\\d+)?").find(source, index)?.value.orEmpty()
}

private fun pdfRef(value: String): Int? = Regex("(\\d+)\\s+\\d+\\s+R").find(value)?.groupValues?.get(1)?.toIntOrNull()
private fun pdfRefs(value: String): List<Int> = Regex("(\\d+)\\s+\\d+\\s+R").findAll(value).mapNotNull { it.groupValues[1].toIntOrNull() }.toList()

private data class PdfPageSelection(val pages: List<PdfObject>, val limited: Boolean)

private fun orderedPdfPages(objects: Map<Int, PdfObject>): PdfPageSelection {
    val fallback = objects.values.filter { Regex("/Type\\s*/Page(?!s)\\b").containsMatchIn(it.body) }
        .sortedBy { it.number }
    val pagesRoot = objects.values.firstNotNullOfOrNull { page ->
        if (!Regex("/Type\\s*/Catalog\\b").containsMatchIn(page.body)) return@firstNotNullOfOrNull null
        pdfRef(pdfValue(page.body, "Pages"))
    } ?: return PdfPageSelection(fallback.take(DOCUMENT_PDF_MAX_PAGES), fallback.size > DOCUMENT_PDF_MAX_PAGES)
    val ordered = mutableListOf<PdfObject>()
    var limited = false
    val visited = mutableSetOf<Int>()
    fun visit(number: Int, depth: Int) {
        if (limited || depth > 64 || !visited.add(number)) return
        val page = objects[number] ?: return
        if (Regex("/Type\\s*/Page(?!s)\\b").containsMatchIn(page.body)) {
            ordered += page
            if (ordered.size > DOCUMENT_PDF_MAX_PAGES) limited = true
        } else {
            pdfRefs(pdfValue(page.body, "Kids")).forEach { visit(it, depth + 1) }
        }
    }
    visit(pagesRoot, 0)
    if (ordered.isEmpty()) return PdfPageSelection(fallback.take(DOCUMENT_PDF_MAX_PAGES), fallback.size > DOCUMENT_PDF_MAX_PAGES)
    return PdfPageSelection(ordered.take(DOCUMENT_PDF_MAX_PAGES), limited)
}

private fun extractPdf(bytes: ByteArray): ExtractedDocument {
    val raw = String(bytes, Charsets.ISO_8859_1)
    if (!raw.startsWith("%PDF-")) throw DocumentParseException("文件缺少有效 PDF 标头")
    val trailerEncrypted = Regex("\\btrailer\\b").findAll(raw).any { trailer ->
        val start = trailer.range.last + 1
        val end = raw.indexOf("startxref", start).takeIf { it >= start } ?: raw.length
        Regex("/Encrypt\\b").containsMatchIn(raw.substring(start, end))
    }
    if (trailerEncrypted) throw DocumentParseException("加密 PDF 暂不支持，请先解除密码保护后重试")
    val objects = pdfObjects(raw)
    if (objects.isEmpty()) throw DocumentParseException("未找到可解析的 PDF 对象")
    if (objects.values.any { Regex("/Type\\s*/XRef\\b").containsMatchIn(it.body) && Regex("/Encrypt\\b").containsMatchIn(it.body) }) {
        throw DocumentParseException("加密 PDF 暂不支持，请先解除密码保护后重试")
    }
    val cMaps = objects.mapNotNull { (number, obj) ->
        obj.stream?.takeIf { String(it, Charsets.ISO_8859_1).contains("beginbf") }?.let { number to parsePdfCMap(it) }
    }.toMap()
    val fallback = cMaps.values.singleOrNull()
    val selection = orderedPdfPages(objects)
    val pageObjects = selection.pages
    val pages = mutableListOf<PdfPageText>()
    var textBudget = DOCUMENT_TEXT_MAX_CHARS
    var truncated = selection.limited
    if (pageObjects.isEmpty()) {
        val content = objects.values.mapNotNull { it.stream }.map { String(it, Charsets.ISO_8859_1) }
            .filter { it.contains("BT") && (it.contains("Tj") || it.contains("TJ")) }
        for (source in content) {
            if (textBudget <= 0) {
                truncated = true
                break
            }
            val decoded = decodePdfContent(source, emptyMap(), fallback, textBudget)
            textBudget -= decoded.text.length + 12
            truncated = truncated || decoded.truncated
            if (decoded.text.isNotBlank()) pages += PdfPageText(1, decoded.text)
            if (decoded.truncated) break
        }
    } else {
        pageObjects.forEachIndexed { index, page ->
            var resourceSource = ""
            var current = page
            val visited = mutableSetOf<Int>()
            while (visited.add(current.number)) {
                val resource = pdfValue(current.body, "Resources")
                resourceSource += " " + (pdfRef(resource)?.let(objects::get)?.body ?: resource)
                val parent = pdfRef(pdfValue(current.body, "Parent"))?.let(objects::get) ?: break
                current = parent
            }
            val fontSourceValue = pdfValue(resourceSource, "Font")
            val fontSource = pdfRef(fontSourceValue)?.let(objects::get)?.body ?: fontSourceValue
            val fonts = mutableMapOf<String, PdfCMap>()
            Regex("/([A-Za-z0-9_.-]+)\\s+(\\d+)\\s+\\d+\\s+R").findAll(fontSource).forEach { match ->
                val font = objects[match.groupValues[2].toInt()] ?: return@forEach
                val cMapRef = pdfRef(pdfValue(font.body, "ToUnicode")) ?: return@forEach
                cMaps[cMapRef]?.let { fonts[match.groupValues[1]] = it }
            }
            val contentRefs = pdfRefs(pdfValue(page.body, "Contents"))
            val pageParts = mutableListOf<String>()
            for (contentRef in contentRefs) {
                val stream = objects[contentRef]?.stream ?: continue
                if (textBudget <= 0) {
                    truncated = true
                    break
                }
                val decoded = decodePdfContent(String(stream, Charsets.ISO_8859_1), fonts, fallback, textBudget)
                textBudget -= decoded.text.length + 16
                truncated = truncated || decoded.truncated
                if (decoded.text.isNotBlank()) pageParts += decoded.text
                if (decoded.truncated) break
            }
            pages += PdfPageText(index + 1, pageParts.joinToString("\n"))
        }
    }
    val rawText = pages.filter { it.text.isNotBlank() }.joinToString("\n\n") { "[第 ${it.number} 页]\n${it.text}" }
    val lowTextPages = if (pages.isEmpty()) (1..DOCUMENT_PDF_MAX_VISUAL_PAGES).toList() else pages
        .filter { it.text.replace(Regex("\\s+"), "").length < 16 }.map { it.number }
    return boundedDocumentText(rawText, lowTextPages, pageLimited = selection.limited, truncated = truncated)
}
