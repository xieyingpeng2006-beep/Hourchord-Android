package com.hourchord.android

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.ByteBuffer
import java.util.Base64
import java.util.Locale

/**
 * 纯 Kotlin 轻量多格式音频容器标签与内嵌歌词解析器：
 * 补齐 Android MediaMetadataRetriever 无法读取 FLAC/ID3v2/M4A/OGG/WAV 内嵌歌词、
 * 漏读 Vorbis Comment / GBK 中文乱码、以及缺少技术参数（采样率/码率/年份/流派）的盲区。
 * 所有方法均为纯 JVM 实现，便于直接单元测试且不引入重型三方标签库。
 */
internal data class ParsedContainerTags(
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val albumArtist: String = "",
    val year: String = "",
    val genre: String = "",
    val format: String = "",
    val durationMs: Long = 0L,
    val bitrateKbps: Int = 0,
    val sampleRateHz: Int = 0,
    val lyrics: String = "",
    val coverBytes: ByteArray? = null,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ParsedContainerTags) return false
        return title == other.title &&
            artist == other.artist &&
            album == other.album &&
            albumArtist == other.albumArtist &&
            year == other.year &&
            genre == other.genre &&
            format == other.format &&
            durationMs == other.durationMs &&
            bitrateKbps == other.bitrateKbps &&
            sampleRateHz == other.sampleRateHz &&
            lyrics == other.lyrics &&
            coverBytes.contentEquals(other.coverBytes)
    }

    override fun hashCode(): Int {
        var result = title.hashCode()
        result = 31 * result + artist.hashCode()
        result = 31 * result + album.hashCode()
        result = 31 * result + albumArtist.hashCode()
        result = 31 * result + year.hashCode()
        result = 31 * result + genre.hashCode()
        result = 31 * result + format.hashCode()
        result = 31 * result + durationMs.hashCode()
        result = 31 * result + bitrateKbps
        result = 31 * result + sampleRateHz
        result = 31 * result + lyrics.hashCode()
        result = 31 * result + (coverBytes?.contentHashCode() ?: 0)
        return result
    }
}

internal object MusicTagParser {
    private const val MAX_HEADER_READ_BYTES = 12 * 1024 * 1024
    private const val MAX_MP4_METADATA_OFFSET = 128L * 1024 * 1024
    private const val MAX_COVER_BYTES = 8 * 1024 * 1024
    private const val MAX_LYRICS_CHARS = 128 * 1024
    private val gbkCharset: Charset = runCatching { Charset.forName("GB18030") }.getOrDefault(Charsets.UTF_8)

    /**
     * 解析音频流中的容器元数据、内嵌歌词和封面。
     * @param input 音频输入流（调用方负责关闭）
     * @param fileNameHint 文件名（仅用于辅助判断容器格式与回退）
     * @param totalSizeBytes 文件总字节数（用于推算平均码率或定位末尾 ID3v1）
     */
    fun parse(
        input: InputStream,
        fileNameHint: String = "",
        totalSizeBytes: Long = -1L,
    ): ParsedContainerTags {
        val ext = fileNameHint.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val probe = ByteArray(16)
        val probeLen = readFully(input, probe, 0, probe.size)
        if (probeLen < 4) return ParsedContainerTags(format = ext.uppercase(Locale.ROOT))

        val combined = SequenceInputStream(ByteArrayInputStream(probe, 0, probeLen), input)
        return runCatching {
            when {
                matchesAscii(probe, 0, "fLaC") -> parseFlac(combined, totalSizeBytes)
                matchesAscii(probe, 0, "ID3") -> parseId3Prefixed(combined, ext, totalSizeBytes)
                matchesAscii(probe, 0, "OggS") -> parseOgg(combined, totalSizeBytes)
                matchesAscii(probe, 0, "RIFF") && probeLen >= 12 && matchesAscii(probe, 8, "WAVE") ->
                    parseWav(combined, totalSizeBytes)
                probeLen >= 8 && matchesAscii(probe, 4, "ftyp") -> parseMp4(combined, totalSizeBytes)
                else -> ParsedContainerTags(format = guessFormat(ext, probe))
            }
        }.getOrElse {
            ParsedContainerTags(format = guessFormat(ext, probe))
        }
    }

    /** 便于直接解析内存中字节数组（单测及小文件直出）。 */
    fun parseBytes(bytes: ByteArray, fileNameHint: String = ""): ParsedContainerTags {
        val base = parse(ByteArrayInputStream(bytes), fileNameHint, bytes.size.toLong())
        if (base.title.isBlank() && base.artist.isBlank() && bytes.size >= 128) {
            val id3v1 = parseId3v1Tail(bytes, bytes.size - 128)
            if (id3v1 != null) {
                return base.copy(
                    title = base.title.ifBlank { id3v1.title },
                    artist = base.artist.ifBlank { id3v1.artist },
                    album = base.album.ifBlank { id3v1.album },
                    year = base.year.ifBlank { id3v1.year },
                    genre = base.genre.ifBlank { id3v1.genre },
                )
            }
        }
        return base
    }

    /** 当音频标签缺失时，从文件名智能拆分「歌名」与「歌手」，并清理常见下载尾缀干扰。 */
    fun parseFileNameFallback(fileName: String): Pair<String, String> {
        var stem = stripAudioExtension(fileName).trim()
        if (stem.isEmpty()) return "" to ""
        // 清理类似 _kgg-dec / _qm-dec / (1) / [FLAC] 等常见解密或重名后缀，并剥离三段式前导轨道序号
        stem = stem
            .replace(Regex("(?i)[_\\s-]*(kgg|kgm|qmc|qm|ncm|mflac|mgg|kwm)[-_]?dec"), "")
            .replace(Regex("\\s*\\(\\d+\\)$"), "")
            .replace(Regex("(?i)\\s*\\[(flac|mp3|wav|hq|sq|hr|hi-res|320k|lossless)\\]$"), "")
            .replace(Regex("^\\d{1,3}\\s*[._、)\\]]\\s*"), "")
            .replace(Regex("^\\d{1,3}\\s*[-–—]\\s*(?=.+\\s[-–—]\\s.+)"), "")
            .trim()
        val sepMatch = Regex("\\s[-–—]\\s").find(stem)
        if (sepMatch != null) {
            val left = stem.substring(0, sepMatch.range.first).trim()
            val right = stem.substring(sepMatch.range.last + 1).trim()
            if (left.isNotEmpty() && right.isNotEmpty()) {
                // 含顿号/逗号/斜杠的通常为多歌手（如 "11 - 队长、黄礼格"）
                val rightLooksLikeArtist = right.contains('、') || right.contains('&') || right.contains("feat", ignoreCase = true)
                val leftLooksLikeArtist = left.contains('、') || left.contains('&')
                // 若左段像带前导零或点号的轨道序号（如 "01 - 歌名"、"1. - 歌名"）且右段不像歌手，直接把右段作为歌名
                val leftLooksLikeTrackNo = !rightLooksLikeArtist &&
                    ((left.startsWith("0") && left.all(Char::isDigit)) || (left.endsWith(".") && left.dropLast(1).all(Char::isDigit)))
                if (leftLooksLikeTrackNo) {
                    return right to ""
                }
                return when {
                    rightLooksLikeArtist && !leftLooksLikeArtist -> left to right
                    leftLooksLikeArtist && !rightLooksLikeArtist -> right to left
                    else -> left to right
                }
            }
        }
        return stem to ""
    }

    /** 自动修正把 GBK 字节误按 ISO-8859-1 解码产生的中文乱码。 */
    fun repairMojibake(raw: String): String {
        val text = raw.trim().removePrefix("\uFEFF")
        if (text.isEmpty()) return ""
        // 检测是否全部落入 ISO-8859-1 且存在高位扩展字符（0x80..0xFF）且无正常中日韩汉字
        val hasCjk = text.any { it in '\u4E00'..'\u9FFF' }
        val hasHighLatin = text.any { it.code in 0x80..0xFF }
        val allLatin1 = text.all { it.code <= 0xFF }
        if (!hasCjk && hasHighLatin && allLatin1) {
            val rawBytes = ByteArray(text.length) { text[it].code.toByte() }
            val utf8 = decodeStrictUtf8(rawBytes)
            if (utf8 != null && utf8.any { it in '\u4E00'..'\u9FFF' }) return utf8.trim()
            val gbk = String(rawBytes, gbkCharset).trim()
            if (gbk.any { it in '\u4E00'..'\u9FFF' }) return gbk
        }
        return text
    }

    // ==================== FLAC 解析 ====================

    private fun parseFlac(input: InputStream, totalSizeBytes: Long): ParsedContainerTags {
        val magic = ByteArray(4)
        if (readFully(input, magic, 0, 4) < 4 || !matchesAscii(magic, 0, "fLaC")) {
            return ParsedContainerTags(format = "FLAC")
        }
        var sampleRate = 0
        var durationMs = 0L
        val comments = LinkedHashMap<String, MutableList<String>>()
        var bestCover: ByteArray? = null
        var bestCoverPriority = Int.MAX_VALUE
        var totalRead = 4

        while (totalRead < MAX_HEADER_READ_BYTES) {
            val header = ByteArray(4)
            if (readFully(input, header, 0, 4) < 4) break
            totalRead += 4
            val isLast = (header[0].toInt() and 0x80) != 0
            val blockType = header[0].toInt() and 0x7F
            val length = ((header[1].toInt() and 0xFF) shl 16) or
                ((header[2].toInt() and 0xFF) shl 8) or
                (header[3].toInt() and 0xFF)
            if (length < 0 || length > MAX_HEADER_READ_BYTES) break

            when (blockType) {
                0 -> { // STREAMINFO (34 bytes)
                    val data = readExactBytes(input, length) ?: break
                    totalRead += data.size
                    if (data.size >= 18) {
                        val b10 = data[10].toInt() and 0xFF
                        val b11 = data[11].toInt() and 0xFF
                        val b12 = data[12].toInt() and 0xFF
                        val b13 = data[13].toInt() and 0xFF
                        val b14 = data[14].toInt() and 0xFF
                        val b15 = data[15].toInt() and 0xFF
                        val b16 = data[16].toInt() and 0xFF
                        val b17 = data[17].toInt() and 0xFF
                        sampleRate = (b10 shl 12) or (b11 shl 4) or (b12 ushr 4)
                        val totalSamples = ((b13.toLong() and 0x0F) shl 32) or
                            (b14.toLong() shl 24) or
                            (b15.toLong() shl 16) or
                            (b16.toLong() shl 8) or
                            b17.toLong()
                        if (sampleRate > 0 && totalSamples > 0L) {
                            durationMs = (totalSamples * 1000L) / sampleRate
                        }
                    }
                }
                4 -> { // VORBIS_COMMENT
                    val data = readExactBytes(input, length) ?: break
                    totalRead += data.size
                    parseVorbisCommentBlock(data, comments)
                }
                6 -> { // PICTURE
                    if (length <= MAX_COVER_BYTES) {
                        val data = readExactBytes(input, length) ?: break
                        totalRead += data.size
                        parseFlacPictureBlock(data)?.let { (picType, bytes) ->
                            val priority = if (picType == 3) 0 else 1
                            if (priority < bestCoverPriority) {
                                bestCoverPriority = priority
                                bestCover = bytes
                            }
                        }
                    } else {
                        if (!skipExact(input, length.toLong())) break
                        totalRead += length
                    }
                }
                else -> {
                    if (!skipExact(input, length.toLong())) break
                    totalRead += length
                }
            }
            if (isLast) break
        }

        // 部分工具把封面塞在 Vorbis METADATA_BLOCK_PICTURE 里
        if (bestCover == null) {
            comments["METADATA_BLOCK_PICTURE"]?.firstOrNull()?.let { b64 ->
                runCatching {
                    val decoded = Base64.getDecoder().decode(b64.trim())
                    parseFlacPictureBlock(decoded)?.second
                }.getOrNull()?.let { bestCover = it }
            }
        }

        val bitrate = computeBitrateKbps(totalSizeBytes, durationMs)
        return buildFromVorbisComments(
            comments = comments,
            format = "FLAC",
            durationMs = durationMs,
            bitrateKbps = bitrate,
            sampleRateHz = sampleRate,
            cover = bestCover,
        )
    }

    private fun parseVorbisCommentBlock(data: ByteArray, out: MutableMap<String, MutableList<String>>) {
        var pos = 0
        if (pos + 4 > data.size) return
        val vendorLen = readInt32LE(data, pos)
        pos += 4
        if (vendorLen < 0 || pos.toLong() + vendorLen.toLong() > data.size) return
        pos += vendorLen
        if (pos + 4 > data.size) return
        val count = readInt32LE(data, pos).coerceIn(0, 2048)
        pos += 4
        repeat(count) {
            if (pos + 4 > data.size) return
            val len = readInt32LE(data, pos)
            pos += 4
            if (len < 0 || pos.toLong() + len.toLong() > data.size) return
            val raw = decodeSmartBytes(data, pos, len)
            pos += len
            val eq = raw.indexOf('=')
            if (eq > 0) {
                val key = raw.substring(0, eq).trim().uppercase(Locale.ROOT)
                val value = raw.substring(eq + 1).trim()
                if (value.isNotEmpty()) {
                    out.getOrPut(key) { ArrayList() }.add(value)
                }
            }
        }
    }

    private fun parseFlacPictureBlock(data: ByteArray): Pair<Int, ByteArray>? {
        var pos = 0
        if (pos + 8 > data.size) return null
        val picType = readInt32BE(data, pos)
        pos += 4
        val mimeLen = readInt32BE(data, pos)
        pos += 4
        if (mimeLen < 0 || pos.toLong() + mimeLen.toLong() + 4L > data.size) return null
        pos += mimeLen
        val descLen = readInt32BE(data, pos)
        pos += 4
        if (descLen < 0 || pos.toLong() + descLen.toLong() + 20L > data.size) return null
        pos += descLen + 16 // width, height, depth, colors
        val imgLen = readInt32BE(data, pos)
        pos += 4
        if (imgLen <= 0 || imgLen > MAX_COVER_BYTES || pos.toLong() + imgLen.toLong() > data.size) return null
        return picType to data.copyOfRange(pos, pos + imgLen)
    }

    private fun buildFromVorbisComments(
        comments: Map<String, List<String>>,
        format: String,
        durationMs: Long,
        bitrateKbps: Int,
        sampleRateHz: Int,
        cover: ByteArray?,
    ): ParsedContainerTags {
        fun first(vararg keys: String): String = keys.firstNotNullOfOrNull { k ->
            comments[k]?.firstOrNull { it.isNotBlank() }?.let(::repairMojibake)?.takeIf(String::isNotBlank)
        }.orEmpty()

        val artists = comments["ARTIST"].orEmpty()
            .map(::repairMojibake)
            .filter(String::isNotBlank)
            .distinct()
            .joinToString(" / ")

        val rawLyrics = listOf("SYNCEDLYRICS", "SYNCED LYRICS", "LYRICS", "LYRIC", "UNSYNCEDLYRICS", "UNSYNCED LYRICS", "USLT")
            .firstNotNullOfOrNull { k -> comments[k]?.firstOrNull { it.isNotBlank() } }
            .orEmpty()
            .let(::repairMojibake)
            .take(MAX_LYRICS_CHARS)

        val rawYear = first("DATE", "YEAR", "ORIGINALDATE").take(16)
        val normalizedYear = Regex("\\d{4}").find(rawYear)?.value ?: rawYear

        return ParsedContainerTags(
            title = first("TITLE").take(160),
            artist = artists.take(160),
            album = first("ALBUM").take(160),
            albumArtist = first("ALBUMARTIST", "ALBUM ARTIST").take(160),
            year = normalizedYear,
            genre = first("GENRE").take(64),
            format = format,
            durationMs = durationMs,
            bitrateKbps = bitrateKbps,
            sampleRateHz = sampleRateHz,
            lyrics = rawLyrics,
            coverBytes = cover,
        )
    }

    // ==================== ID3v2 / MP3 / 前置 ID3 的 FLAC 解析 ====================

    private fun parseId3Prefixed(input: InputStream, ext: String, totalSizeBytes: Long): ParsedContainerTags {
        val header = ByteArray(10)
        if (readFully(input, header, 0, 10) < 10 || !matchesAscii(header, 0, "ID3")) {
            return ParsedContainerTags(format = guessFormat(ext, header))
        }
        val major = header[3].toInt() and 0xFF
        val flags = header[5].toInt() and 0xFF
        val tagSize = readSynchsafeInt(header, 6)
        if (tagSize <= 0 || tagSize > MAX_HEADER_READ_BYTES) {
            return ParsedContainerTags(format = guessFormat(ext, header))
        }
        val tagBody = readExactBytes(input, tagSize) ?: return ParsedContainerTags(format = guessFormat(ext, header))
        val id3 = parseId3v2Frames(tagBody, major, flags, guessFormat(ext, header))

        // 某些加密解密工具会在 FLAC 前误加 ID3v2 标签，继续向后探测是否紧跟 fLaC
        val nextMagic = ByteArray(4)
        val n = readFully(input, nextMagic, 0, 4)
        if (n == 4 && matchesAscii(nextMagic, 0, "fLaC")) {
            val flac = parseFlac(SequenceInputStream(ByteArrayInputStream(nextMagic, 0, 4), input), totalSizeBytes)
            return mergeContainerTags(flac, id3)
        }
        return id3
    }

    private fun parseId3v2Frames(body: ByteArray, major: Int, headerFlags: Int, format: String): ParsedContainerTags {
        val data = if ((headerFlags and 0x80) != 0 && major < 4) undoUnsynchronization(body) else body
        var pos = 0
        // 跳过 ID3v2.3 / v2.4 扩展头
        if ((headerFlags and 0x40) != 0 && major >= 3 && pos + 4 <= data.size) {
            val extSize = if (major == 4) {
                readSynchsafeInt(data, pos).toLong()
            } else {
                (readInt32BE(data, pos).toLong() and 0xFFFFFFFFL) + 4L
            }
            if (extSize in 4L..(data.size - pos).toLong()) pos += extSize.toInt()
        }

        var title = ""
        var artist = ""
        var album = ""
        var albumArtist = ""
        var year = ""
        var genre = ""
        var lyrics = ""
        var cover: ByteArray? = null
        var bestCoverPriority = Int.MAX_VALUE

        val isV22 = major == 2
        val frameHeaderLen = if (isV22) 6 else 10

        while (pos + frameHeaderLen <= data.size) {
            if (data[pos].toInt() == 0) break // padding
            val frameId = String(data, pos, if (isV22) 3 else 4, Charsets.ISO_8859_1)
            if (!frameId.all { it in 'A'..'Z' || it in '0'..'9' }) break
            val frameSize = when {
                isV22 -> ((data[pos + 3].toInt() and 0xFF) shl 16) or
                    ((data[pos + 4].toInt() and 0xFF) shl 8) or
                    (data[pos + 5].toInt() and 0xFF)
                major == 4 -> readSynchsafeInt(data, pos + 4)
                else -> readInt32BE(data, pos + 4)
            }
            val frameFlags = if (isV22) 0 else ((data[pos + 8].toInt() and 0xFF) shl 8) or (data[pos + 9].toInt() and 0xFF)
            pos += frameHeaderLen
            if (frameSize <= 0 || pos.toLong() + frameSize.toLong() > data.size) break

            val rawSlice = data.copyOfRange(pos, pos + frameSize)
            pos += frameSize
            val frameData = if (major == 4 && (frameFlags and 0x0002) != 0) undoUnsynchronization(rawSlice) else rawSlice

            when (frameId) {
                "TIT2", "TT2" -> if (title.isBlank()) title = decodeId3TextFrame(frameData)
                "TPE1", "TP1" -> if (artist.isBlank()) artist = decodeId3TextFrame(frameData)
                "TPE2", "TP2" -> if (albumArtist.isBlank()) albumArtist = decodeId3TextFrame(frameData)
                "TALB", "TAL" -> if (album.isBlank()) album = decodeId3TextFrame(frameData)
                "TYER", "TDRC", "TYE" -> if (year.isBlank()) {
                    val y = decodeId3TextFrame(frameData)
                    year = Regex("\\d{4}").find(y)?.value ?: y.take(16)
                }
                "TCON", "TCO" -> if (genre.isBlank()) genre = cleanId3Genre(decodeId3TextFrame(frameData))
                "USLT", "ULT" -> {
                    val parsed = decodeUsltFrame(frameData)
                    if (parsed.isNotBlank() && (lyrics.isBlank() || parsed.contains("[0"))) {
                        lyrics = parsed.take(MAX_LYRICS_CHARS)
                    }
                }
                "SYLT" -> {
                    val parsed = decodeSyltFrame(frameData)
                    if (parsed.isNotBlank()) lyrics = parsed.take(MAX_LYRICS_CHARS)
                }
                "TXXX" -> {
                    val pair = decodeTxxxFrame(frameData)
                    if (pair != null && pair.first.uppercase(Locale.ROOT) in setOf("LYRICS", "UNSYNCEDLYRICS", "LYRIC")) {
                        if (lyrics.isBlank() && pair.second.isNotBlank()) {
                            lyrics = pair.second.take(MAX_LYRICS_CHARS)
                        }
                    }
                }
                "APIC", "PIC" -> {
                    if (frameData.size <= MAX_COVER_BYTES) {
                        decodeApicFrame(frameData, isV22)?.let { (picType, bytes) ->
                            val priority = if (picType == 3) 0 else 1
                            if (priority < bestCoverPriority) {
                                bestCoverPriority = priority
                                cover = bytes
                            }
                        }
                    }
                }
            }
        }

        return ParsedContainerTags(
            title = title.take(160),
            artist = artist.take(160),
            album = album.take(160),
            albumArtist = albumArtist.take(160),
            year = year.take(16),
            genre = genre.take(64),
            format = format.ifBlank { "MP3" },
            lyrics = lyrics,
            coverBytes = cover,
        )
    }

    private fun decodeId3TextFrame(frame: ByteArray): String {
        if (frame.isEmpty()) return ""
        val encoding = frame[0].toInt() and 0xFF
        val decoded = decodeId3String(encoding, frame, 1, frame.size - 1)
        return decoded.split('\u0000').map(::repairMojibake).filter(String::isNotBlank).distinct().joinToString(" / ")
    }

    private fun decodeTxxxFrame(frame: ByteArray): Pair<String, String>? {
        if (frame.size < 2) return null
        val encoding = frame[0].toInt() and 0xFF
        val split = findId3Terminator(encoding, frame, 1)
        if (split < 0) return null
        val desc = decodeId3String(encoding, frame, 1, split - 1).trim()
        val valStart = split + if (encoding == 1 || encoding == 2) 2 else 1
        if (valStart >= frame.size) return null
        val value = decodeId3String(encoding, frame, valStart, frame.size - valStart).trim()
        return repairMojibake(desc) to repairMojibake(value)
    }

    private fun decodeUsltFrame(frame: ByteArray): String {
        // [1 byte encoding] [3 bytes lang] [description + 0x00(0x00)] [lyrics]
        if (frame.size <= 5) return ""
        val encoding = frame[0].toInt() and 0xFF
        val descStart = 4
        val term = findId3Terminator(encoding, frame, descStart)
        val textStart = if (term >= 0) term + if (encoding == 1 || encoding == 2) 2 else 1 else descStart
        if (textStart >= frame.size) return ""
        return repairMojibake(decodeId3String(encoding, frame, textStart, frame.size - textStart))
    }

    private fun decodeSyltFrame(frame: ByteArray): String {
        // [encoding:1][lang:3][timestampFormat:1][contentType:1][desc+term][entries: (text+term+ts:4)...]
        if (frame.size <= 8) return ""
        val encoding = frame[0].toInt() and 0xFF
        val tsFormat = frame[4].toInt() and 0xFF
        if (tsFormat != 2) return "" // 2 = milliseconds
        val termSize = if (encoding == 1 || encoding == 2) 2 else 1
        val descEnd = findId3Terminator(encoding, frame, 6)
        if (descEnd < 0) return ""
        var pos = descEnd + termSize
        val sb = StringBuilder()
        while (pos < frame.size && sb.length < MAX_LYRICS_CHARS) {
            val end = findId3Terminator(encoding, frame, pos)
            if (end < 0 || end.toLong() + termSize.toLong() + 4L > frame.size) break
            val lineLength = minOf(end - pos, MAX_LYRICS_CHARS * 4)
            val lineText = repairMojibake(decodeId3String(encoding, frame, pos, lineLength))
            val ms = readInt32BE(frame, end + termSize).coerceAtLeast(0)
            pos = end + termSize + 4
            if (lineText.isNotBlank()) {
                val min = ms / 60_000
                val sec = (ms % 60_000) / 1000
                val cs = (ms % 1000) / 10
                sb.append(String.format(Locale.ROOT, "[%02d:%02d.%02d]%s\n", min, sec, cs, lineText))
            }
        }
        return sb.take(MAX_LYRICS_CHARS).toString().trim()
    }

    private fun decodeApicFrame(frame: ByteArray, isV22: Boolean): Pair<Int, ByteArray>? {
        if (frame.size < 8) return null
        val encoding = frame[0].toInt() and 0xFF
        var pos = 1
        if (isV22) {
            pos += 3 // 3-char image format (JPG/PNG)
        } else {
            val mimeEnd = indexOfZero(frame, pos)
            if (mimeEnd < 0) return null
            pos = mimeEnd + 1
        }
        if (pos >= frame.size) return null
        val picType = frame[pos].toInt() and 0xFF
        pos += 1
        val descEnd = findId3Terminator(encoding, frame, pos)
        pos = if (descEnd >= 0) descEnd + if (encoding == 1 || encoding == 2) 2 else 1 else pos
        if (pos >= frame.size) return null
        val img = frame.copyOfRange(pos, frame.size)
        return if (img.size >= 16) picType to img else null
    }

    private fun decodeId3String(encoding: Int, data: ByteArray, offset: Int, length: Int): String {
        if (length <= 0 || offset < 0 || offset >= data.size) return ""
        val safeLen = length.coerceAtMost(data.size - offset)
        return when (encoding) {
            0 -> decodeSmartBytes(data, offset, safeLen) // ISO-8859-1（国内音频常直接塞 UTF-8 或 GBK）
            1 -> { // UTF-16 with BOM
                if (safeLen >= 2 && (data[offset].toInt() and 0xFF) == 0xFF && (data[offset + 1].toInt() and 0xFF) == 0xFE) {
                    String(data, offset + 2, safeLen - 2, Charsets.UTF_16LE)
                } else if (safeLen >= 2 && (data[offset].toInt() and 0xFF) == 0xFE && (data[offset + 1].toInt() and 0xFF) == 0xFF) {
                    String(data, offset + 2, safeLen - 2, Charsets.UTF_16BE)
                } else {
                    String(data, offset, safeLen, Charsets.UTF_16)
                }
            }
            2 -> String(data, offset, safeLen, Charsets.UTF_16BE)
            3 -> String(data, offset, safeLen, Charsets.UTF_8)
            else -> decodeSmartBytes(data, offset, safeLen)
        }.trimEnd('\u0000').trim()
    }

    private fun findId3Terminator(encoding: Int, data: ByteArray, start: Int): Int {
        if (encoding == 1 || encoding == 2) {
            var i = start
            while (i + 1 < data.size) {
                if (data[i].toInt() == 0 && data[i + 1].toInt() == 0) return i
                i += 2
            }
            return -1
        }
        return indexOfZero(data, start)
    }

    private fun indexOfZero(data: ByteArray, start: Int): Int {
        for (i in start until data.size) if (data[i].toInt() == 0) return i
        return -1
    }

    private fun undoUnsynchronization(bytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(bytes.size)
        var i = 0
        while (i < bytes.size) {
            out.write(bytes[i].toInt() and 0xFF)
            if ((bytes[i].toInt() and 0xFF) == 0xFF && i + 1 < bytes.size && bytes[i + 1].toInt() == 0x00) {
                i += 2
            } else {
                i++
            }
        }
        return out.toByteArray()
    }

    private fun cleanId3Genre(raw: String): String {
        val trimmed = raw.trim()
        // 去除类似 "(13)Pop" 中的数字编号
        return trimmed.replace(Regex("^\\(\\d+\\)\\s*"), "").trim()
    }

    private fun parseId3v1Tail(bytes: ByteArray, offset: Int): ParsedContainerTags? {
        if (offset < 0 || offset + 128 > bytes.size) return null
        if (!matchesAscii(bytes, offset, "TAG")) return null
        val title = decodeSmartBytes(bytes, offset + 3, 30).trim('\u0000', ' ')
        val artist = decodeSmartBytes(bytes, offset + 33, 30).trim('\u0000', ' ')
        val album = decodeSmartBytes(bytes, offset + 63, 30).trim('\u0000', ' ')
        val year = decodeSmartBytes(bytes, offset + 93, 4).trim('\u0000', ' ')
        return ParsedContainerTags(title = title, artist = artist, album = album, year = year, format = "MP3")
    }

    // ==================== MP4 / M4A 解析 ====================

    private fun parseMp4(input: InputStream, totalSizeBytes: Long): ParsedContainerTags {
        val bytes = readMp4MovieAtom(input, totalSizeBytes) ?: return ParsedContainerTags(format = "M4A")
        var title = ""
        var artist = ""
        var album = ""
        var albumArtist = ""
        var year = ""
        var genre = ""
        var lyrics = ""
        var cover: ByteArray? = null

        fun scanAtom(start: Int, end: Int, depth: Int) {
            if (depth > 8) return
            var pos = start
            while (pos + 8 <= end) {
                val rawSize = readInt32BE(bytes, pos).toLong() and 0xFFFFFFFFL
                val type = String(bytes, pos + 4, 4, Charsets.ISO_8859_1)
                var headerSize = 8
                val atomSize = when (rawSize) {
                    0L -> (end - pos).toLong()
                    1L -> {
                        if (pos + 16 > end) break
                        headerSize = 16
                        readInt64BE(bytes, pos + 8)
                    }
                    else -> rawSize
                }
                if (atomSize < headerSize || pos + atomSize > end) break
                val payloadStart = pos + headerSize
                val payloadEnd = (pos + atomSize).toInt()

                when (type) {
                    "moov", "udta", "ilst" -> scanAtom(payloadStart, payloadEnd, depth + 1)
                    "meta" -> if (payloadStart + 4 <= payloadEnd) scanAtom(payloadStart + 4, payloadEnd, depth + 1)
                    "\u00A9nam" -> extractMp4DataText(bytes, payloadStart, payloadEnd).takeIf(String::isNotBlank)?.let { title = it }
                    "\u00A9ART" -> extractMp4DataText(bytes, payloadStart, payloadEnd).takeIf(String::isNotBlank)?.let { artist = it }
                    "aART" -> extractMp4DataText(bytes, payloadStart, payloadEnd).takeIf(String::isNotBlank)?.let { albumArtist = it }
                    "\u00A9alb" -> extractMp4DataText(bytes, payloadStart, payloadEnd).takeIf(String::isNotBlank)?.let { album = it }
                    "\u00A9day" -> extractMp4DataText(bytes, payloadStart, payloadEnd).takeIf(String::isNotBlank)?.let {
                        year = Regex("\\d{4}").find(it)?.value ?: it.take(16)
                    }
                    "\u00A9gen" -> extractMp4DataText(bytes, payloadStart, payloadEnd).takeIf(String::isNotBlank)?.let { genre = it }
                    "\u00A9lyr" -> extractMp4DataText(bytes, payloadStart, payloadEnd).takeIf(String::isNotBlank)?.let {
                        lyrics = it.take(MAX_LYRICS_CHARS)
                    }
                    "covr" -> if (cover == null) cover = extractMp4DataBytes(bytes, payloadStart, payloadEnd)
                }
                pos = payloadEnd
            }
        }

        scanAtom(0, bytes.size, 0)
        return ParsedContainerTags(
            title = title.take(160),
            artist = artist.take(160),
            album = album.take(160),
            albumArtist = albumArtist.take(160),
            year = year.take(16),
            genre = genre.take(64),
            format = "M4A",
            bitrateKbps = computeBitrateKbps(totalSizeBytes, 0L),
            lyrics = lyrics,
            coverBytes = cover,
        )
    }

    private fun readMp4MovieAtom(input: InputStream, totalSizeBytes: Long): ByteArray? {
        val header = ByteArray(16)
        var offset = 0L
        while (offset < MAX_MP4_METADATA_OFFSET && readFully(input, header, 0, 8) == 8) {
            val size32 = readInt32BE(header, 0).toLong() and 0xFFFFFFFFL
            var headerSize = 8
            val size = when (size32) {
                0L -> if (totalSizeBytes > offset) totalSizeBytes - offset else return null
                1L -> {
                    if (readFully(input, header, 8, 8) != 8) return null
                    headerSize = 16
                    readInt64BE(header, 8)
                }
                else -> size32
            }
            if (size < headerSize || size > MAX_MP4_METADATA_OFFSET - offset ||
                (totalSizeBytes > 0 && size > totalSizeBytes - offset)
            ) return null
            val payloadSize = size - headerSize
            if (matchesAscii(header, 4, "moov")) {
                return if (payloadSize <= MAX_HEADER_READ_BYTES) readExactBytes(input, payloadSize.toInt()) else null
            }
            if (!skipExact(input, payloadSize)) return null
            offset += size
        }
        return null
    }

    private fun extractMp4DataText(bytes: ByteArray, start: Int, end: Int): String {
        val raw = extractMp4DataBytes(bytes, start, end) ?: return ""
        return repairMojibake(decodeSmartBytes(raw, 0, raw.size))
    }

    private fun extractMp4DataBytes(bytes: ByteArray, start: Int, end: Int): ByteArray? {
        var pos = start
        while (pos + 16 <= end) {
            val size = readInt32BE(bytes, pos).toLong() and 0xFFFFFFFFL
            val type = String(bytes, pos + 4, 4, Charsets.ISO_8859_1)
            if (size < 16L || pos.toLong() + size > end) break
            val sizeInt = size.toInt()
            if (type == "data") {
                val payloadLen = sizeInt - 16
                if (payloadLen > 0 && payloadLen <= MAX_COVER_BYTES) {
                    return bytes.copyOfRange(pos + 16, pos + sizeInt)
                }
            }
            pos += sizeInt
        }
        return null
    }

    // ==================== OGG Vorbis / Opus 解析 ====================

    private fun parseOgg(input: InputStream, totalSizeBytes: Long): ParsedContainerTags {
        val bytes = readBounded(input, 512 * 1024)
        val comments = LinkedHashMap<String, MutableList<String>>()
        var format = "OGG"
        var sampleRate = 0

        // 拼接前几个 OGG 页的净荷寻找 VorbisComment 或 OpusTags
        val payload = ByteArrayOutputStream()
        var pos = 0
        var pages = 0
        while (pos + 27 <= bytes.size && pages < 8) {
            if (!matchesAscii(bytes, pos, "OggS")) break
            val segCount = bytes[pos + 26].toInt() and 0xFF
            if (pos + 27 + segCount > bytes.size) break
            var bodyLen = 0
            for (i in 0 until segCount) bodyLen += bytes[pos + 27 + i].toInt() and 0xFF
            val bodyStart = pos + 27 + segCount
            if (bodyStart + bodyLen > bytes.size) break
            payload.write(bytes, bodyStart, bodyLen)
            pos = bodyStart + bodyLen
            pages++
        }
        val stream = payload.toByteArray()
        val opusIdx = indexOfAscii(stream, "OpusTags")
        val vorbisIdx = indexOfBytes(stream, byteArrayOf(0x03, 'v'.code.toByte(), 'o'.code.toByte(), 'r'.code.toByte(), 'b'.code.toByte(), 'i'.code.toByte(), 's'.code.toByte()))
        if (opusIdx >= 0) {
            format = "OPUS"
            sampleRate = 48_000
            parseVorbisCommentBlock(stream.copyOfRange(opusIdx + 8, stream.size), comments)
        } else if (vorbisIdx >= 0) {
            format = "OGG"
            val vorbisHeadIdx = indexOfBytes(stream, byteArrayOf(0x01, 'v'.code.toByte(), 'o'.code.toByte(), 'r'.code.toByte(), 'b'.code.toByte(), 'i'.code.toByte(), 's'.code.toByte()))
            if (vorbisHeadIdx >= 0 && vorbisHeadIdx + 16 <= stream.size) {
                sampleRate = readInt32LE(stream, vorbisHeadIdx + 12)
            }
            parseVorbisCommentBlock(stream.copyOfRange(vorbisIdx + 7, stream.size), comments)
        }
        val cover = comments["METADATA_BLOCK_PICTURE"]?.firstOrNull()?.let { b64 ->
            runCatching { parseFlacPictureBlock(Base64.getDecoder().decode(b64.trim()))?.second }.getOrNull()
        }
        return buildFromVorbisComments(comments, format, 0L, computeBitrateKbps(totalSizeBytes, 0L), sampleRate, cover)
    }

    // ==================== WAV / RIFF INFO & 内嵌 ID3 解析 ====================

    private fun parseWav(input: InputStream, totalSizeBytes: Long): ParsedContainerTags {
        val bytes = readBounded(input, 2 * 1024 * 1024)
        if (bytes.size < 12) return ParsedContainerTags(format = "WAV")
        var pos = 12
        var sampleRate = 0
        var byteRate = 0
        var dataSize = 0L
        var title = ""
        var artist = ""
        var album = ""
        var year = ""
        var genre = ""
        var embeddedId3: ParsedContainerTags? = null

        while (pos + 8 <= bytes.size) {
            val chunkId = String(bytes, pos, 4, Charsets.ISO_8859_1)
            val chunkSize = readInt32LE(bytes, pos + 4).toLong() and 0xFFFFFFFFL
            pos += 8
            val end = minOf(pos.toLong() + chunkSize, bytes.size.toLong()).toInt()
            when (chunkId) {
                "fmt " -> if (pos + 12 <= end) {
                    sampleRate = readInt32LE(bytes, pos + 4).coerceAtLeast(0)
                    byteRate = readInt32LE(bytes, pos + 8).coerceAtLeast(0)
                }
                "data" -> dataSize = chunkSize
                "LIST" -> if (pos + 4 <= end && matchesAscii(bytes, pos, "INFO")) {
                    var sub = pos + 4
                    while (sub + 8 <= end) {
                        val subId = String(bytes, sub, 4, Charsets.ISO_8859_1)
                        val subLen = readInt32LE(bytes, sub + 4).toLong() and 0xFFFFFFFFL
                        sub += 8
                        if (sub.toLong() + subLen > end) break
                        val subLenInt = subLen.toInt()
                        val value = repairMojibake(decodeSmartBytes(bytes, sub, subLenInt).trimEnd('\u0000', ' '))
                        when (subId) {
                            "INAM" -> if (title.isBlank()) title = value
                            "IART" -> if (artist.isBlank()) artist = value
                            "IPRD" -> if (album.isBlank()) album = value
                            "ICRD" -> if (year.isBlank()) year = Regex("\\d{4}").find(value)?.value ?: value.take(16)
                            "IGNR" -> if (genre.isBlank()) genre = value
                        }
                        val subPadded = subLen + (subLen and 1L)
                        if (sub.toLong() + subPadded > end) break
                        sub = (sub.toLong() + subPadded).toInt()
                    }
                }
                "id3 ", "ID3 " -> if (end - pos >= 10 && matchesAscii(bytes, pos, "ID3")) {
                    val major = bytes[pos + 3].toInt() and 0xFF
                    val flags = bytes[pos + 5].toInt() and 0xFF
                    embeddedId3 = parseId3v2Frames(bytes.copyOfRange(pos + 10, end), major, flags, "WAV")
                }
            }
            val padded = chunkSize + (chunkSize and 1L)
            if (pos.toLong() + padded > bytes.size) break
            pos = (pos.toLong() + padded).toInt()
        }

        val durationMs = if (byteRate > 0 && dataSize > 0L) (dataSize * 1000L) / byteRate else 0L
        val infoTags = ParsedContainerTags(
            title = title.take(160),
            artist = artist.take(160),
            album = album.take(160),
            year = year.take(16),
            genre = genre.take(64),
            format = "WAV",
            durationMs = durationMs,
            bitrateKbps = if (byteRate > 0) (byteRate * 8) / 1000 else computeBitrateKbps(totalSizeBytes, durationMs),
            sampleRateHz = sampleRate,
        )
        return if (embeddedId3 != null) mergeContainerTags(embeddedId3, infoTags) else infoTags
    }

    // ==================== 工具辅助 ====================

    private fun mergeContainerTags(primary: ParsedContainerTags, fallback: ParsedContainerTags): ParsedContainerTags =
        ParsedContainerTags(
            title = primary.title.ifBlank { fallback.title },
            artist = primary.artist.ifBlank { fallback.artist },
            album = primary.album.ifBlank { fallback.album },
            albumArtist = primary.albumArtist.ifBlank { fallback.albumArtist },
            year = primary.year.ifBlank { fallback.year },
            genre = primary.genre.ifBlank { fallback.genre },
            format = primary.format.ifBlank { fallback.format },
            durationMs = if (primary.durationMs > 0L) primary.durationMs else fallback.durationMs,
            bitrateKbps = if (primary.bitrateKbps > 0) primary.bitrateKbps else fallback.bitrateKbps,
            sampleRateHz = if (primary.sampleRateHz > 0) primary.sampleRateHz else fallback.sampleRateHz,
            lyrics = primary.lyrics.ifBlank { fallback.lyrics },
            coverBytes = primary.coverBytes ?: fallback.coverBytes,
        )

    private fun decodeSmartBytes(bytes: ByteArray, offset: Int, length: Int): String {
        if (length <= 0) return ""
        val slice = bytes.copyOfRange(offset, (offset + length).coerceAtMost(bytes.size))
        decodeStrictUtf8(slice)?.let { return it }
        return String(slice, gbkCharset)
    }

    private fun decodeStrictUtf8(bytes: ByteArray): String? = runCatching {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    }.getOrNull()

    private fun computeBitrateKbps(totalSizeBytes: Long, durationMs: Long): Int {
        if (totalSizeBytes <= 0L || durationMs < 1000L) return 0
        return ((totalSizeBytes * 8L) / durationMs).toInt().coerceIn(8, 12_000)
    }

    private fun guessFormat(ext: String, probe: ByteArray): String = when {
        ext.isNotBlank() -> ext.uppercase(Locale.ROOT)
        matchesAscii(probe, 0, "fLaC") -> "FLAC"
        matchesAscii(probe, 0, "OggS") -> "OGG"
        matchesAscii(probe, 0, "RIFF") -> "WAV"
        matchesAscii(probe, 0, "ID3") -> "MP3"
        else -> ""
    }

    private fun matchesAscii(buf: ByteArray, offset: Int, ascii: String): Boolean {
        if (offset < 0 || offset + ascii.length > buf.size) return false
        for (i in ascii.indices) {
            if (buf[offset + i].toInt().toChar() != ascii[i]) return false
        }
        return true
    }

    private fun indexOfAscii(buf: ByteArray, ascii: String): Int =
        indexOfBytes(buf, ascii.toByteArray(Charsets.ISO_8859_1))

    private fun indexOfBytes(buf: ByteArray, target: ByteArray): Int {
        if (target.isEmpty() || buf.size < target.size) return -1
        outer@ for (i in 0..(buf.size - target.size)) {
            for (j in target.indices) if (buf[i + j] != target[j]) continue@outer
            return i
        }
        return -1
    }

    private fun readInt32BE(b: ByteArray, o: Int): Int =
        ((b[o].toInt() and 0xFF) shl 24) or
            ((b[o + 1].toInt() and 0xFF) shl 16) or
            ((b[o + 2].toInt() and 0xFF) shl 8) or
            (b[o + 3].toInt() and 0xFF)

    private fun readInt64BE(b: ByteArray, o: Int): Long =
        ((readInt32BE(b, o).toLong() and 0xFFFFFFFFL) shl 32) or
            (readInt32BE(b, o + 4).toLong() and 0xFFFFFFFFL)

    private fun readInt32LE(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xFF) or
            ((b[o + 1].toInt() and 0xFF) shl 8) or
            ((b[o + 2].toInt() and 0xFF) shl 16) or
            ((b[o + 3].toInt() and 0xFF) shl 24)

    private fun readSynchsafeInt(b: ByteArray, o: Int): Int =
        ((b[o].toInt() and 0x7F) shl 21) or
            ((b[o + 1].toInt() and 0x7F) shl 14) or
            ((b[o + 2].toInt() and 0x7F) shl 7) or
            (b[o + 3].toInt() and 0x7F)

    private fun readFully(input: InputStream, buf: ByteArray, offset: Int, len: Int): Int {
        var total = 0
        while (total < len) {
            val n = input.read(buf, offset + total, len - total)
            if (n <= 0) break
            total += n
        }
        return total
    }

    private fun readExactBytes(input: InputStream, len: Int): ByteArray? {
        if (len == 0) return ByteArray(0)
        val out = ByteArray(len)
        return if (readFully(input, out, 0, len) == len) out else null
    }

    private fun skipExact(input: InputStream, count: Long): Boolean {
        var remaining = count
        val scratch = ByteArray(4096)
        while (remaining > 0L) {
            val skipped = input.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else {
                val n = input.read(scratch, 0, minOf(remaining, scratch.size.toLong()).toInt())
                if (n <= 0) return false
                remaining -= n
            }
        }
        return true
    }

    private fun readBounded(input: InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (out.size() < maxBytes) {
            val toRead = minOf(buf.size, maxBytes - out.size())
            val n = input.read(buf, 0, toRead)
            if (n <= 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    /** 简单两段串接输入流（避免 java.io.SequenceInputStream 额外包装负担）。 */
    private class SequenceInputStream(
        private val first: InputStream,
        private val second: InputStream,
    ) : InputStream() {
        private var inFirst = true

        override fun read(): Int {
            if (inFirst) {
                val v = first.read()
                if (v >= 0) return v
                inFirst = false
            }
            return second.read()
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (inFirst) {
                val n = first.read(b, off, len)
                if (n > 0) return n
                inFirst = false
            }
            return second.read(b, off, len)
        }

        override fun skip(n: Long): Long {
            if (!inFirst) return second.skip(n)
            val skipped = first.skip(n)
            if (skipped >= n) return skipped
            inFirst = false
            return skipped + second.skip(n - skipped)
        }
    }
}
