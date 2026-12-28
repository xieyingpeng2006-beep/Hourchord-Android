package com.hourchord.android

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color as AndroidColor
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.util.LruCache
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.ArrayDeque
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

internal const val MAX_LYRICS_BYTES = 192 * 1024
private const val COVER_DIR_NAME = "track_covers"
private const val MAX_COVER_SIZE_PX = 512
private const val MAX_FOLDER_SCAN_FILES = 500
private const val MAX_FOLDER_SCAN_DEPTH = 6
private const val MAX_ONLINE_IMAGE_BYTES = 4 * 1024 * 1024

internal data class RhythmDualPalette(
    val primaryArgb: Long,
    val secondaryArgb: Long,
)

internal data class ExtractedAudioMeta(
    val uri: Uri,
    val title: String,
    val artist: String,
    val album: String,
    val albumArtist: String = "",
    val year: String = "",
    val genre: String = "",
    val format: String = "",
    val bitrateKbps: Int = 0,
    val sampleRateHz: Int = 0,
    val fileName: String = "",
    val fileSizeBytes: Long = 0L,
    val durationMs: Long,
    val coverFile: String = "",
    val accentArgb: Long = 0L,
    val secondaryAccentArgb: Long = 0L,
    val folderLabel: String = "",
    val autoLyrics: String = "",
)

internal data class FolderScanResult(
    val treeUri: Uri,
    val folderLabel: String,
    val items: List<ExtractedAudioMeta>,
    val skippedCount: Int,
)

private val trackCoverCache = object : LruCache<String, Bitmap>(12 * 1024 * 1024) {
    override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
}

private val blurredBackdropCache = LruCache<String, Bitmap>(12)

internal fun loadBlurredCoverBackdropSync(coverFile: String, coverUrl: String, fallbacks: List<String>): Bitmap? {
    val key = coverBackdropCacheKey(coverFile, coverUrl, fallbacks)
    if (key.isEmpty()) return null
    return blurredBackdropCache.get(key)?.takeIf { !it.isRecycled }
}

internal suspend fun loadBlurredCoverBackdrop(
    context: Context, coverFile: String, coverUrl: String, fallbacks: List<String>,
): Bitmap? {
    val key = coverBackdropCacheKey(coverFile, coverUrl, fallbacks)
    if (key.isEmpty()) return null
    blurredBackdropCache.get(key)?.takeIf { !it.isRecycled }?.let { return it }
    val raw = when {
        coverFile.isNotBlank() -> loadTrackCoverBitmapSync(coverFile, 256)
            ?: withContext(Dispatchers.IO) { loadTrackCoverBitmapBlocking(context, coverFile, 256) }
        coverUrl.isNotBlank() || fallbacks.isNotEmpty() -> OnlineImageCache.load(coverUrl, 256, fallbacks)
        else -> null
    } ?: return null
    return withContext(Dispatchers.Default) {
        runCatching { buildBlurredBackdropBitmap(raw) }.getOrNull()?.also { blurred ->
            blurredBackdropCache.put(key, blurred)
        }
    }
}

private fun coverBackdropCacheKey(coverFile: String, coverUrl: String, fallbacks: List<String>): String {
    if (coverFile.isNotBlank()) return "f:$coverFile"
    val urls = (listOf(coverUrl) + fallbacks).map(OnlineImageCache::sanitizeImageUrl).filter(String::isNotEmpty)
    return if (urls.isEmpty()) "" else urls.joinToString("|", prefix = "u:")
}

/**
 * 对应 Windows 版 `.mp-bg { filter: blur(70px) saturate(1.3) }`：
 * 缩采样到 48×48 后执行 3 遍可分离盒式模糊并轻度提升饱和度，兼容 Android 9–15 且几乎零开销。
 */
private fun buildBlurredBackdropBitmap(source: Bitmap): Bitmap {
    val size = 48
    val small = if (source.width == size && source.height == size) {
        source.copy(Bitmap.Config.ARGB_8888, false)
    } else {
        source.scale(size, size, true).let { scaled ->
            if (scaled.config == Bitmap.Config.ARGB_8888) scaled
            else scaled.copy(Bitmap.Config.ARGB_8888, false).also { if (scaled !== source) scaled.recycle() }
        }
    }
    val pixels = IntArray(size * size)
    small.getPixels(pixels, 0, size, 0, 0, size, size)
    if (small !== source) small.recycle()

    val rBuf = FloatArray(size * size)
    val gBuf = FloatArray(size * size)
    val bBuf = FloatArray(size * size)
    val tmpR = FloatArray(size * size)
    val tmpG = FloatArray(size * size)
    val tmpB = FloatArray(size * size)
    for (i in pixels.indices) {
        val px = pixels[i]
        rBuf[i] = ((px ushr 16) and 0xFF).toFloat()
        gBuf[i] = ((px ushr 8) and 0xFF).toFloat()
        bBuf[i] = (px and 0xFF).toFloat()
    }

    val radius = 3
    val span = (radius * 2 + 1).toFloat()
    repeat(3) {
        // 水平模糊
        for (y in 0 until size) {
            val row = y * size
            for (x in 0 until size) {
                var sr = 0f; var sg = 0f; var sb = 0f
                for (dx in -radius..radius) {
                    val idx = row + (x + dx).coerceIn(0, size - 1)
                    sr += rBuf[idx]; sg += gBuf[idx]; sb += bBuf[idx]
                }
                val dst = row + x
                tmpR[dst] = sr / span; tmpG[dst] = sg / span; tmpB[dst] = sb / span
            }
        }
        // 垂直模糊
        for (y in 0 until size) {
            for (x in 0 until size) {
                var sr = 0f; var sg = 0f; var sb = 0f
                for (dy in -radius..radius) {
                    val idx = (y + dy).coerceIn(0, size - 1) * size + x
                    sr += tmpR[idx]; sg += tmpG[idx]; sb += tmpB[idx]
                }
                val dst = y * size + x
                rBuf[dst] = sr / span; gBuf[dst] = sg / span; bBuf[dst] = sb / span
            }
        }
    }

    // 轻度提升饱和度（~1.28x），避免大半径模糊后发灰
    val satBoost = 1.28f
    for (i in pixels.indices) {
        val lum = 0.299f * rBuf[i] + 0.587f * gBuf[i] + 0.114f * bBuf[i]
        val r = (lum + (rBuf[i] - lum) * satBoost).roundToInt().coerceIn(0, 255)
        val g = (lum + (gBuf[i] - lum) * satBoost).roundToInt().coerceIn(0, 255)
        val b = (lum + (bBuf[i] - lum) * satBoost).roundToInt().coerceIn(0, 255)
        pixels[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
    return createBitmap(size, size).apply {
        setPixels(pixels, 0, size, 0, 0, size, size)
    }
}

internal fun trackCoverDirectory(context: Context): File =
    File(context.filesDir, COVER_DIR_NAME).apply { if (!exists()) mkdirs() }

internal fun loadTrackCoverBitmapSync(coverFile: String, sizePx: Int): Bitmap? {
    if (coverFile.isBlank()) return null
    return trackCoverCache.get("$coverFile:$sizePx")
}

internal fun loadTrackCoverBitmapBlocking(context: Context, coverFile: String, maxSizePx: Int = 256): Bitmap? {
    if (coverFile.isBlank() || coverFile != File(coverFile).name) return null
    val key = "$coverFile:$maxSizePx"
    trackCoverCache.get(key)?.let { return it }
    val file = File(trackCoverDirectory(context), coverFile)
    if (!file.isFile) return null
    return runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        var sample = 1
        val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
        while (maxDim / sample > maxSizePx * 2) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        BitmapFactory.decodeFile(file.absolutePath, opts)?.also { bmp ->
            trackCoverCache.put(key, bmp)
        }
    }.getOrNull()
}

/**
 * 1:1 移植 Windows 版 useRhythmArtwork.ts 的 12 色相桶专辑封面双色提取算法：
 * 24×24 下采样，忽略透明、低彩度与过暗/过亮像素，加权选出主色相与足够分离的辅色相。
 */
internal fun extractRhythmDualPalette(bitmap: Bitmap): RhythmDualPalette {
    val size = 24
    val small = if (bitmap.width == size && bitmap.height == size) {
        bitmap
    } else {
        Bitmap.createScaledBitmap(bitmap, size, size, true)
    }
    return try {
        val weights = DoubleArray(12)
        val offsets = DoubleArray(12)
        val sats = DoubleArray(12)
        for (y in 0 until small.height) {
            for (x in 0 until small.width) {
                val pixel = small.getPixel(x, y)
                val alpha = AndroidColor.alpha(pixel)
                if (alpha < 128) continue
                val r = AndroidColor.red(pixel) / 255.0
                val g = AndroidColor.green(pixel) / 255.0
                val b = AndroidColor.blue(pixel) / 255.0
                val max = maxOf(r, g, b)
                val min = minOf(r, g, b)
                val chroma = max - min
                val light = (max + min) / 2.0
                if (chroma < 0.09 || light < 0.08 || light > 0.94) continue
                val saturation = (chroma / (1.0 - abs(2.0 * light - 1.0))).coerceIn(0.0, 1.0)
                val hueRaw = when (max) {
                    r -> (g - b) / chroma
                    g -> 2.0 + (b - r) / chroma
                    else -> 4.0 + (r - g) / chroma
                }
                val hue = ((60.0 * hueRaw) % 360.0 + 360.0) % 360.0
                val rounded = (hue / 30.0).roundToInt()
                val binIdx = ((rounded % 12) + 12) % 12
                val weight = (0.4 + chroma) * (alpha / 255.0)
                weights[binIdx] += weight
                offsets[binIdx] += (hue - rounded * 30.0) * weight
                sats[binIdx] += saturation * weight
            }
        }
        val order = (0 until 12).sortedByDescending { weights[it] }
        val primaryBin = order.first()
        if (weights[primaryBin] < 3.0) {
            return RhythmDualPalette(0L, 0L)
        }
        fun hueFor(bin: Int): Float =
            (((bin * 30.0 + offsets[bin] / weights[bin]) % 360.0 + 360.0) % 360.0).toFloat()

        val primaryHue = hueFor(primaryBin)
        val otherBin = order.firstOrNull { bin ->
            val dist = abs(primaryBin - bin)
            dist in 2..10 && weights[bin] >= weights[primaryBin] * 0.36
        }
        val secondaryHue = if (otherBin != null) hueFor(otherBin) else (primaryHue + 27f) % 360f
        val sat = (0.58f + 0.30f * (sats[primaryBin] / weights[primaryBin]).toFloat()).coerceIn(0.42f, 0.88f)
        val primaryArgb = hslToArgbLong(primaryHue, sat, 0.56f)
        val secondaryArgb = hslToArgbLong(secondaryHue, sat, 0.58f)
        RhythmDualPalette(primaryArgb = primaryArgb, secondaryArgb = secondaryArgb)
    } finally {
        if (small !== bitmap && !small.isRecycled) small.recycle()
    }
}

internal fun hslToArgbLong(hueDeg: Float, saturation: Float, lightness: Float): Long {
    val c = (1f - abs(2f * lightness - 1f)) * saturation
    val x = c * (1f - abs((hueDeg / 60f) % 2f - 1f))
    val m = lightness - c / 2f
    val (r1, g1, b1) = when {
        hueDeg < 60f -> Triple(c, x, 0f)
        hueDeg < 120f -> Triple(x, c, 0f)
        hueDeg < 180f -> Triple(0f, c, x)
        hueDeg < 240f -> Triple(0f, x, c)
        hueDeg < 300f -> Triple(x, 0f, c)
        else -> Triple(c, 0f, x)
    }
    val r = ((r1 + m) * 255f).roundToInt().coerceIn(0, 255)
    val g = ((g1 + m) * 255f).roundToInt().coerceIn(0, 255)
    val b = ((b1 + m) * 255f).roundToInt().coerceIn(0, 255)
    return AndroidColor.rgb(r, g, b).toLong() and 0xFFFFFFFFL
}

private fun saveCoverBytesAndPalette(context: Context, bytes: ByteArray): Triple<String, Long, Long> {
    if (bytes.isEmpty() || bytes.size > 16 * 1024 * 1024) return Triple("", 0L, 0L)
    return runCatching {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val hex = digest.take(8).joinToString("") { "%02x".format(it) }
        val fileName = "cov_$hex.jpg"
        val outFile = File(trackCoverDirectory(context), fileName)

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return Triple("", 0L, 0L)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > MAX_COVER_SIZE_PX * 2) sample *= 2
        val decoded = BitmapFactory.decodeByteArray(
            bytes,
            0,
            bytes.size,
            BitmapFactory.Options().apply { inSampleSize = sample },
        ) ?: return Triple("", 0L, 0L)

        val scaled = if (maxOf(decoded.width, decoded.height) > MAX_COVER_SIZE_PX) {
            val scale = MAX_COVER_SIZE_PX.toFloat() / maxOf(decoded.width, decoded.height)
            Bitmap.createScaledBitmap(
                decoded,
                (decoded.width * scale).toInt().coerceAtLeast(1),
                (decoded.height * scale).toInt().coerceAtLeast(1),
                true,
            ).also { if (it !== decoded) decoded.recycle() }
        } else {
            decoded
        }
        val palette = extractRhythmDualPalette(scaled)
        if (!outFile.isFile) {
            FileOutputStream(outFile).use { fos ->
                scaled.compress(Bitmap.CompressFormat.JPEG, 88, fos)
            }
        }
        trackCoverCache.put("$fileName:$MAX_COVER_SIZE_PX", scaled)
        Triple(fileName, palette.primaryArgb, palette.secondaryArgb)
    }.getOrDefault(Triple("", 0L, 0L))
}

/** 用户在歌曲详情手动选取本地图片更换封面（压缩至 512px 存入私有目录并提取双色流光）。 */
internal fun saveManualTrackCover(context: Context, uri: Uri): Result<Triple<String, Long, Long>> = runCatching {
    val bytes = context.contentResolver.openInputStream(uri)?.use { stream ->
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (true) {
            val n = stream.read(buf)
            if (n <= 0) break
            out.write(buf, 0, n)
            if (out.size() > 10 * 1024 * 1024) error("封面图片超过 10 MB 上限")
        }
        out.toByteArray()
    } ?: error("无法读取所选封面图片")
    val saved = saveCoverBytesAndPalette(context, bytes)
    if (saved.first.isBlank()) error("图片格式不受支持或已损坏，请选择 JPEG / PNG 图片")
    saved
}

/**
 * 双引擎深度音频元数据提取：
 * 1) 纯 Kotlin 容器解析器（FLAC / ID3v2 / M4A / OGG / WAV）优先提取完整标签、内嵌歌词、封面与采样率；
 * 2) 系统 MediaMetadataRetriever 补全时长、码率与兜底标签/封面；
 * 3) 若仍缺失歌名/歌手则智能拆分文件名；
 * 4) 封面经 12 色相桶双色提取算法生成主/辅流光色值。
 */
internal fun extractAudioMeta(
    context: Context,
    uri: Uri,
    persistPermission: Boolean = true,
    knownDisplayName: String = "",
    folderLabel: String = "",
    siblingLyrics: List<Pair<String, Uri>>? = null,
    sidecarCoverBytes: ByteArray? = null,
): Result<ExtractedAudioMeta> = runCatching {
    val resolver = context.contentResolver
    if (persistPermission) {
        runCatching { resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }

    var fileName = knownDisplayName
    var fileSize = 0L
    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) {
            if (fileName.isBlank()) fileName = cursor.getString(0).orEmpty()
            if (!cursor.isNull(1)) fileSize = cursor.getLong(1).coerceAtLeast(0L)
        }
    }

    // 引擎 1：纯 Kotlin 容器标签 + 内嵌歌词 + 内嵌封面
    val container = runCatching {
        resolver.openInputStream(uri)?.use { stream ->
            MusicTagParser.parse(stream, fileNameHint = fileName, totalSizeBytes = if (fileSize > 0L) fileSize else -1L)
        }
    }.getOrNull() ?: ParsedContainerTags()

    // 引擎 2：系统 MediaMetadataRetriever 补齐时长/码率/兜底标签
    var mmrTitle = ""
    var mmrArtist = ""
    var mmrAlbum = ""
    var mmrAlbumArtist = ""
    var mmrYear = ""
    var mmrGenre = ""
    var mmrDurationMs = 0L
    var mmrBitrateKbps = 0
    var mmrSampleRateHz = 0
    var mmrCover: ByteArray? = null

    val retriever = MediaMetadataRetriever()
    try {
        retriever.setDataSource(context, uri)
        mmrTitle = MusicTagParser.repairMojibake(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE).orEmpty())
        mmrArtist = MusicTagParser.repairMojibake(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST).orEmpty())
        mmrAlbum = MusicTagParser.repairMojibake(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM).orEmpty())
        mmrAlbumArtist = MusicTagParser.repairMojibake(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST).orEmpty())
        mmrYear = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_YEAR).orEmpty().trim()
            .ifBlank { retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE).orEmpty().trim() }
            .let { Regex("\\d{4}").find(it)?.value ?: it.take(16) }
        mmrGenre = MusicTagParser.repairMojibake(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_GENRE).orEmpty())
        mmrDurationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
        mmrBitrateKbps = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toIntOrNull()?.div(1000)?.coerceAtLeast(0) ?: 0
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            mmrSampleRateHz = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_SAMPLERATE)?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        }
        if (container.coverBytes == null) {
            mmrCover = retriever.embeddedPicture
        }
    } catch (_: Exception) {
        resolver.openAssetFileDescriptor(uri, "r")?.close() ?: error("无法读取该音频文件")
    } finally {
        runCatching { retriever.release() }
    }

    val (fallbackTitle, fallbackArtist) = MusicTagParser.parseFileNameFallback(fileName)
    val resolvedTitle = container.title.ifBlank { mmrTitle }.ifBlank { fallbackTitle }.ifBlank { stripAudioExtension(fileName) }.ifBlank { "本地音频" }
    val resolvedArtist = container.artist.ifBlank { mmrArtist }.ifBlank { fallbackArtist }
    val resolvedAlbum = container.album.ifBlank { mmrAlbum }
    val resolvedAlbumArtist = container.albumArtist.ifBlank { mmrAlbumArtist }
    val resolvedYear = container.year.ifBlank { mmrYear }
    val resolvedGenre = container.genre.ifBlank { mmrGenre }
    val resolvedDuration = if (mmrDurationMs > 0L) mmrDurationMs else container.durationMs
    val resolvedBitrate = when {
        mmrBitrateKbps > 0 -> mmrBitrateKbps
        container.bitrateKbps > 0 -> container.bitrateKbps
        fileSize > 0L && resolvedDuration >= 1000L -> ((fileSize * 8L) / resolvedDuration).toInt().coerceIn(8, 12_000)
        else -> 0
    }
    val resolvedSampleRate = when {
        container.sampleRateHz > 0 -> container.sampleRateHz
        mmrSampleRateHz > 0 -> mmrSampleRateHz
        else -> extractSampleRate(context, uri)
    }
    val resolvedFormat = container.format.ifBlank {
        fileName.substringAfterLast('.', "").uppercase(Locale.ROOT)
    }

    val coverBytes = container.coverBytes ?: mmrCover ?: sidecarCoverBytes
    val (coverFile, primaryAccent, secondaryAccent) = if (coverBytes != null) {
        saveCoverBytesAndPalette(context, coverBytes)
    } else {
        Triple("", 0L, 0L)
    }

    // 歌词优先级：同目录 LRC > 音频内嵌歌词
    val availableLyrics = siblingLyrics ?: findAuthorizedSiblingLyrics(context, uri)
    val resolvedLyrics = matchSiblingLyrics(resolver, availableLyrics, fileName, resolvedTitle, resolvedArtist)
        .ifBlank { container.lyrics.trim() }

    ExtractedAudioMeta(
        uri = uri,
        title = resolvedTitle,
        artist = resolvedArtist,
        album = resolvedAlbum,
        albumArtist = resolvedAlbumArtist,
        year = resolvedYear,
        genre = resolvedGenre,
        format = resolvedFormat,
        bitrateKbps = resolvedBitrate,
        sampleRateHz = resolvedSampleRate,
        fileName = fileName,
        fileSizeBytes = fileSize,
        durationMs = resolvedDuration,
        coverFile = coverFile,
        accentArgb = primaryAccent,
        secondaryAccentArgb = secondaryAccent,
        folderLabel = folderLabel,
        autoLyrics = resolvedLyrics,
    )
}

private fun extractSampleRate(context: Context, uri: Uri): Int {
    val extractor = MediaExtractor()
    return try {
        extractor.setDataSource(context, uri, null)
        (0 until extractor.trackCount).firstNotNullOfOrNull { index ->
            val format = extractor.getTrackFormat(index)
            if (format.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true &&
                format.containsKey(MediaFormat.KEY_SAMPLE_RATE)
            ) format.getInteger(MediaFormat.KEY_SAMPLE_RATE).takeIf { it > 0 } else null
        } ?: 0
    } catch (_: Exception) {
        0
    } finally {
        extractor.release()
    }
}

internal fun musicDocumentKey(uri: Uri): String {
    val id = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull() ?: return uri.toString()
    return "${uri.authority}:$id"
}

private fun findAuthorizedSiblingLyrics(context: Context, uri: Uri): List<Pair<String, Uri>> {
    // ExternalStorageProvider documents use volume-relative paths. Other providers may use opaque IDs.
    if (uri.authority != "com.android.externalstorage.documents") return emptyList()
    return runCatching {
        val id = DocumentsContract.getDocumentId(uri)
        val folderId = id.substringBeforeLast('/', id.substringBefore(':') + ":")
        val resolver = context.contentResolver
        val tree = resolver.persistedUriPermissions.asSequence()
            .filter { it.isReadPermission && it.uri.authority == uri.authority && DocumentsContract.isTreeUri(it.uri) }
            .map { it.uri to DocumentsContract.getTreeDocumentId(it.uri) }
            .filter { (_, root) -> folderId == root || id.startsWith(if (root.endsWith(':')) root else "$root/") }
            .maxByOrNull { (_, root) -> root.length }?.first ?: return emptyList()
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, folderId)
        val columns = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME)
        resolver.query(children, columns, null, null, null)?.use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val name = cursor.getString(1).orEmpty()
                    val childId = cursor.getString(0) ?: continue
                    if (!name.startsWith('.') && name.endsWith(".lrc", ignoreCase = true)) {
                        add(name.dropLast(4) to DocumentsContract.buildDocumentUriUsingTree(tree, childId))
                    }
                }
            }
        }.orEmpty()
    }.getOrDefault(emptyList())
}

private fun matchSiblingLyrics(
    resolver: ContentResolver,
    candidates: List<Pair<String, Uri>>,
    fileName: String,
    title: String,
    artist: String,
): String {
    val stem = stripAudioExtension(fileName)
    val ranked = candidates.mapNotNull { (name, uri) ->
        val titleRank = scoreSiblingLyricName(stem, name, title)
        val artistTitleRank = if (artist.isBlank()) 0 else scoreSiblingLyricName("$artist - $title", name)
        val rank = maxOf(titleRank, artistTitleRank)
        if (rank > 0) rank to uri else null
    }
    val topRank = ranked.maxOfOrNull { it.first } ?: return ""
    val match = ranked.singleOrNull { it.first == topRank }?.second ?: return ""
    return readLyricsFromUri(resolver, match).getOrDefault("").takeIf { parseLyrics(it).lines.isNotEmpty() }.orEmpty()
}

internal fun readLyricsFromUri(resolver: ContentResolver, uri: Uri): Result<String> = runCatching {
    val bytes = resolver.openInputStream(uri)?.use { stream ->
        val buffer = ByteArray(4096)
        val out = ByteArrayOutputStream()
        while (true) {
            val read = stream.read(buffer)
            if (read <= 0) break
            out.write(buffer, 0, read)
            if (out.size() > MAX_LYRICS_BYTES) error("歌词文件超过 192 KB 上限")
        }
        out.toByteArray()
    } ?: error("无法读取歌词文件")
    val text = decodeTextSmart(bytes).trim()
    if (text.isEmpty()) error("歌词文件为空")
    text
}

private fun readSmallImageBytes(resolver: ContentResolver, uri: Uri): ByteArray? = runCatching {
    resolver.openInputStream(uri)?.use { stream ->
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        while (true) {
            val n = stream.read(buf)
            if (n <= 0) break
            out.write(buf, 0, n)
            if (out.size() > 8 * 1024 * 1024) return null
        }
        out.toByteArray()
    }
}.getOrNull()

/**
 * 通过原生 DocumentsContract 递归扫描 SAF 音乐文件夹：
 * 同步支持同目录模糊匹配 `.lrc` 歌词（对齐 Windows lyrics.rs）与伴生封面（同名 / cover / folder，对齐 covers.rs）。
 */
internal fun scanAudioFolderTree(
    context: Context,
    treeUri: Uri,
    recursive: Boolean = true,
    onProgress: (scanned: Int) -> Unit = {},
): Result<FolderScanResult> = runCatching {
    val resolver = context.contentResolver
    runCatching {
        resolver.takePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
    val rootDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootDocId)
    val folderLabel = resolver.query(
        rootDocUri,
        arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
        null,
        null,
        null,
    )?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        ?.trim()
        ?.ifBlank { null }
        ?: rootDocId.substringAfterLast(':').substringAfterLast('/').ifBlank { "音乐文件夹" }

    val queue = ArrayDeque<Pair<String, Int>>()
    queue.add(rootDocId to 0)
    val visited = hashSetOf(rootDocId)
    val results = ArrayList<ExtractedAudioMeta>()
    var skipped = 0

    val projection = arrayOf(
        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        DocumentsContract.Document.COLUMN_MIME_TYPE,
    )

    while (queue.isNotEmpty() && results.size < MAX_FOLDER_SCAN_FILES) {
        val (dirId, depth) = queue.removeFirst()
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, dirId)
        val dirAudioFiles = ArrayList<Pair<Uri, String>>()
        val dirLrcFiles = ArrayList<Pair<String, Uri>>() // stem -> uri
        val dirImageByStem = HashMap<String, Uri>()

        resolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
            val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
            while (cursor.moveToNext()) {
                val childId = if (idIdx >= 0) cursor.getString(idIdx).orEmpty() else ""
                val name = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else ""
                val mime = if (mimeIdx >= 0) cursor.getString(mimeIdx).orEmpty() else ""
                if (childId.isEmpty() || name.startsWith(".")) continue
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    if (recursive && depth < MAX_FOLDER_SCAN_DEPTH && visited.add(childId)) {
                        queue.add(childId to (depth + 1))
                    }
                } else {
                    val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
                    val lower = name.lowercase(Locale.ROOT)
                    when {
                        lower.endsWith(".lrc") -> {
                            dirLrcFiles.add(name.substring(0, name.length - 4) to docUri)
                        }
                        lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png") -> {
                            val stem = name.substringBeforeLast('.').lowercase(Locale.ROOT)
                            dirImageByStem.putIfAbsent(stem, docUri)
                        }
                        mime.startsWith("audio/") || isSupportedAudioFileName(name) -> {
                            dirAudioFiles.add(docUri to name)
                        }
                        else -> skipped++
                    }
                }
            }
        }

        // 目录级共用 cover / folder 封面按需读取一次缓存
        var sharedDirCover: ByteArray? = null
        var sharedDirCoverLoaded = false

        for ((docUri, fileName) in dirAudioFiles) {
            if (results.size >= MAX_FOLDER_SCAN_FILES) break
            val audioStem = stripAudioExtension(fileName)
            val sameStemCoverUri = dirImageByStem[audioStem.lowercase(Locale.ROOT)]
            val sidecarBytes = if (sameStemCoverUri != null) {
                readSmallImageBytes(resolver, sameStemCoverUri)
            } else {
                if (!sharedDirCoverLoaded) {
                    sharedDirCoverLoaded = true
                    val fallbackUri = dirImageByStem["cover"] ?: dirImageByStem["folder"]
                    sharedDirCover = fallbackUri?.let { readSmallImageBytes(resolver, it) }
                }
                sharedDirCover
            }

            val extracted = extractAudioMeta(
                context = context,
                uri = docUri,
                persistPermission = false,
                knownDisplayName = fileName,
                folderLabel = folderLabel,
                siblingLyrics = dirLrcFiles,
                sidecarCoverBytes = sidecarBytes,
            )
            extracted.onSuccess {
                results.add(it)
                onProgress(results.size)
            }.onFailure {
                skipped++
            }
        }
    }

    FolderScanResult(
        treeUri = treeUri,
        folderLabel = folderLabel,
        items = results,
        skippedCount = skipped,
    )
}

/**
 * 轻量安全在线封面与歌手头像缓存（基于 OkHttp + LruCache，零重型图片库）：
 * - 仅允许三平台受信任 HTTPS 图像域名；
 * - 下载后自动缩放至 400px 内存缓存，并顺带提取 12 色相桶双色流光供播放器氛围背景使用。
 */
internal object OnlineImageCache {
    private val trustedHostSuffixes = listOf(
        "music.126.net",
        "kugou.com",
        "kgimg.com",
        "y.gtimg.cn",
        "qpic.y.qq.com",
    )
    private val client = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .followRedirects(false)
        .build()

    private fun openImage(url: String): okhttp3.Response? {
        var target = url
        repeat(4) { hop ->
            val url = target.toHttpUrlOrNull() ?: return null
            val referer = when {
                url.host.endsWith(".music.126.net") -> "https://music.163.com/"
                url.host.endsWith(".kugou.com") || url.host.endsWith(".kgimg.com") -> "https://www.kugou.com/"
                else -> "https://y.qq.com/"
            }
            val request = Request.Builder().url(url)
                .header("User-Agent", MUSIC_WEB_USER_AGENT)
                .header("Referer", referer)
                .build()
            val response = client.newCall(request).execute()
            if (!response.isRedirect) return response
            val next = response.use {
                if (hop == 3) null else it.header("Location")?.let(it.request.url::resolve)
            } ?: return null
            // Each redirect is validated independently and image requests carry no account cookies.
            target = sanitizeImageUrl(next.toString()).takeIf { it.isNotEmpty() } ?: return null
        }
        return null
    }

    private val bitmapCache = object : LruCache<String, Bitmap>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }
    private val paletteCache = object : LruCache<String, RhythmDualPalette>(128) {}
    private val artworkAliases = LruCache<String, String>(128)

    fun sanitizeImageUrl(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val normalized = when {
            trimmed.startsWith("//") -> "https:$trimmed"
            trimmed.startsWith("http://") -> "https://" + trimmed.removePrefix("http://")
            else -> trimmed
        }
        val parsed = normalized.toHttpUrlOrNull() ?: return ""
        if (!parsed.isHttps || parsed.username.isNotEmpty() || parsed.password.isNotEmpty() || parsed.port != 443) return ""
        val host = parsed.host.lowercase(Locale.ROOT)
        val trusted = trustedHostSuffixes.any { s -> host == s || host.endsWith(".$s") }
        return if (trusted) parsed.toString() else ""
    }

    fun getSync(url: String): Bitmap? = sanitizeImageUrl(url).takeIf(String::isNotEmpty)?.let(::cachedBitmap)

    private fun cachedBitmap(url: String): Bitmap? =
        bitmapCache.get(url) ?: artworkAliases.get(url)?.let { bitmapCache.get(it) }

    fun getPaletteSync(url: String): RhythmDualPalette? =
        sanitizeImageUrl(url).takeIf(String::isNotEmpty)?.let { paletteCache.get(it) }

    internal fun imageRequests(url: String, alternates: List<String> = emptyList()): List<String> {
        val originals = (listOf(url) + alternates).map(::sanitizeImageUrl).filter(String::isNotBlank).distinct()
        val resized = originals.flatMap { original ->
            val parsed = original.toHttpUrlOrNull() ?: return@flatMap emptyList()
            val path = parsed.encodedPath
            when {
                parsed.host.endsWith(".music.126.net") && parsed.queryParameter("param") == null ->
                    listOf(parsed.newBuilder().setQueryParameter("param", "480y480").build().toString())
                parsed.host.endsWith(".kugou.com") || parsed.host.endsWith(".kgimg.com") -> {
                    val sizedPath = Regex("^/(stdmusic|album|mcommon)/[0-9]+/").find(path)
                    if (sizedPath == null) emptyList() else listOf(240, 400).map { size ->
                        parsed.newBuilder().encodedPath(path.replaceRange(
                            sizedPath.range, "/${sizedPath.groupValues[1]}/$size/",
                        )).build().toString()
                    }
                }
                parsed.host == "y.gtimg.cn" && Regex("/T002R[0-9]+x[0-9]+M").containsMatchIn(path) ->
                    listOf(150, 500).map { size ->
                        parsed.newBuilder().encodedPath(path.replace(
                            Regex("/T002R[0-9]+x[0-9]+M"), "/T002R${size}x${size}M",
                        )).build().toString()
                    }
                else -> emptyList()
            }
        }
        return (originals + resized).distinct().take(8)
    }

    suspend fun load(url: String, maxSizePx: Int = 384, alternates: List<String> = emptyList()): Bitmap? =
        withContext(Dispatchers.IO) { loadBlocking(url, maxSizePx, alternates) }

    fun loadBlocking(url: String, maxSizePx: Int = 320, alternates: List<String> = emptyList()): Bitmap? {
        val requests = imageRequests(url, alternates)
        val primary = requests.firstOrNull() ?: return null
        cachedBitmap(primary)?.let { return it }
        for (request in requests) {
            val image = bitmapCache.get(request) ?: download(request, maxSizePx) ?: continue
            if (request != primary) {
                // Remember the working URL without counting one bitmap twice in the LRU.
                artworkAliases.put(primary, request)
                paletteCache.get(request)?.let { paletteCache.put(primary, it) }
            }
            return image
        }
        return null
    }

    // The Kugou CDN can return its stock record image with HTTP 200 for a missing album.
    internal fun isKugouDefaultArtwork(host: String, etag: String?, bytes: ByteArray): Boolean {
        if (!host.endsWith(".kugou.com") && !host.endsWith(".kgimg.com")) return false
        if (etag?.removePrefix("W/")?.trim('"') == "7d79006af51cdd1fe1aca16482a2ef3e") return true
        if (bytes.size != 17_853) return false
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(Locale.ROOT, it) }
        return digest == "609bab7f28b23df35bbd0be8dc28f057388d40f46594a9ec0d46546efbf625ea"
    }

    private fun download(safeUrl: String, maxSizePx: Int): Bitmap? {
        return runCatching {
            openImage(safeUrl)?.use { resp ->
                if (!resp.isSuccessful) return@use null
                val body = resp.body ?: return@use null
                if (body.contentLength() > MAX_ONLINE_IMAGE_BYTES) return@use null
                val source = body.source()
                if (source.request(MAX_ONLINE_IMAGE_BYTES + 1L)) return@use null
                val bytes = source.readByteArray()
                if (isKugouDefaultArtwork(resp.request.url.host, resp.header("ETag"), bytes)) return@use null
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@use null
                var sample = 1
                while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxSizePx * 2) sample *= 2
                BitmapFactory.decodeByteArray(
                    bytes,
                    0,
                    bytes.size,
                    BitmapFactory.Options().apply { inSampleSize = sample },
                )?.also { bmp ->
                    val palette = extractRhythmDualPalette(bmp)
                    if (palette.primaryArgb != 0L) paletteCache.put(safeUrl, palette)
                    bitmapCache.put(safeUrl, bmp)
                }
            }
        }.getOrNull()
    }
}

/** 通用专辑封面组件（同时支持本机私有封面文件与三平台安全 HTTPS 在线封面，零闪烁直出）。 */
@Composable
internal fun TrackCoverImage(
    coverFile: String = "",
    accentArgb: Long = 0L,
    modifier: Modifier = Modifier,
    iconSize: Dp = 20.dp,
    decodePx: Int = 256,
    coverUrl: String = "",
    fallbackCoverUrls: List<String> = emptyList(),
    loadFallbackUrls: (suspend () -> List<String>)? = null,
) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val cachedLocal = remember(coverFile, decodePx) { loadTrackCoverBitmapSync(coverFile, decodePx) }
    val cachedRemote = remember(coverUrl) { OnlineImageCache.getSync(coverUrl) }
    var bitmap by remember(coverFile, coverUrl, decodePx, fallbackCoverUrls) {
        mutableStateOf(cachedLocal ?: cachedRemote ?: fallbackCoverUrls.firstNotNullOfOrNull(OnlineImageCache::getSync))
    }
    val currentFallback by rememberUpdatedState(loadFallbackUrls)

    LaunchedEffect(coverFile, coverUrl, decodePx, fallbackCoverUrls) {
        bitmap = cachedLocal
            ?: coverFile.takeIf(String::isNotBlank)?.let {
                withContext(Dispatchers.IO) { loadTrackCoverBitmapBlocking(context, it, decodePx) }
            }
            ?: cachedRemote
            ?: OnlineImageCache.load(coverUrl, decodePx, fallbackCoverUrls)
        if (bitmap == null && currentFallback != null) {
            val candidates = currentFallback?.invoke().orEmpty().distinct().filterNot { it == coverUrl }
            bitmap = OnlineImageCache.load("", decodePx, candidates)
        }
    }

    val fallbackColor = remember(accentArgb, colors.primaryContainer) {
        if (accentArgb != 0L) Color(accentArgb.toInt()) else colors.primary
    }
    Box(
        modifier = modifier.background(
            Brush.linearGradient(
                listOf(
                    fallbackColor.copy(alpha = 0.24f),
                    colors.primaryContainer.copy(alpha = 0.85f),
                ),
            ),
        ),
        contentAlignment = Alignment.Center,
    ) {
        val loaded = bitmap
        if (loaded != null && !loaded.isRecycled) {
            Image(
                painter = remember(loaded) { BitmapPainter(loaded.asImageBitmap()) },
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Icon(
                AppIcons.MusicNote,
                contentDescription = null,
                modifier = Modifier.size(iconSize),
                tint = colors.onPrimaryContainer,
            )
        }
    }
}
