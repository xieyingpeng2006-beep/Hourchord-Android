package com.hourchord.android

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.util.UUID
import kotlin.math.roundToInt

internal const val REDUCE_TRANSPARENCY_OPTION = "appearance.reduce_transparency"
internal const val SURFACE_MATERIAL_OPTION = "appearance.material"
internal const val KEEP_MINI_PLAYER_OPTION = "music.keep_mini_player"
internal const val WALLPAPER_MOTION_OPTION = "appearance.wallpaper_motion"
internal const val WALLPAPER_HISTORY_LIMIT = 6
private const val WALLPAPER_BYTE_LIMIT = 25L * 1024 * 1024
private const val WALLPAPER_RENDER_EDGE = 1920
private val wallpaperFileName = Regex("[0-9a-f]{32}\\.(?:webp|gif|mp4)")

internal enum class WallpaperTarget(val label: String) {
    APP("主界面"), MUSIC("音乐页"), FULL_PLAYER("全屏播放器");

    val optionKey: String get() = "appearance.wallpaper.${name.lowercase(java.util.Locale.ROOT)}"
}

internal enum class WallpaperPreset(
    val code: String,
    val label: String,
    val tagline: String,
    val isFlat: Boolean = false,
) {
    PURE("pure", "纯净", "默认纯色", isFlat = true),
    SILK("silk", "丝绸微光", "宣纸与黑钛"),
    WINE_MIST("wine_mist", "酒红薄雾", "时弦品牌调"),
    MORNING_FOG("morning_fog", "晨雾", "清透冷灰"),
    SAGE("sage", "静谧苔绿", "自然低饱和"),
    SAND_DUNE("sand_dune", "暖沙", "沙漠钛金"),
    CURVES("curves", "暖调双弧", "酒红与琥珀"),
    ORIGINAL("original", "银灰", "极简金属"),
}

internal enum class SurfaceMaterial(val code: String, val label: String, val detail: String) {
    FROSTED("frosted", "磨砂", "细腻半透明磨砂卡片与悬浮控件。"),
    LIQUID("liquid", "液态玻璃", "控件边缘折射应用背景，并带有玻璃高光。"),
    SOLID("solid", "实色", "卡片与悬浮控件使用不透明底色。");

    companion object {
        fun fromCode(code: String) = entries.firstOrNull { it.code == code } ?: FROSTED
    }
}

internal data class WallpaperEntry(val fileName: String, val title: String) {
    val animated get() = fileName.endsWith(".gif") || fileName.endsWith(".mp4")
    val format get() = when {
        fileName.endsWith(".gif") -> "GIF"
        fileName.endsWith(".mp4") -> "静音视频"
        else -> "图片"
    }
    fun toMap() = mapOf("file" to fileName, "title" to title)
}

internal data class WallpaperSelection(
    val preset: WallpaperPreset = WallpaperPreset.PURE,
    val active: WallpaperEntry? = null,
    val history: List<WallpaperEntry> = emptyList(),
) {
    fun apply(entry: WallpaperEntry) = copy(
        active = entry,
        history = (listOf(entry) + history).distinctBy { it.fileName }.take(WALLPAPER_HISTORY_LIMIT),
    )

    fun forget(fileName: String) = copy(history = history.filterNot { it.fileName == fileName })

    fun encode() = MiniJson.encodeObject(mapOf(
        "preset" to preset.code,
        "active" to active?.toMap(),
        "history" to history.map { it.toMap() },
    ))

    companion object {
        fun decode(raw: String): WallpaperSelection = runCatching {
            val map = MiniJson.parseObject(raw)
            WallpaperSelection(
                preset = WallpaperPreset.entries.firstOrNull { it.code == map["preset"] } ?: WallpaperPreset.PURE,
                active = wallpaperEntry(map["active"]),
                history = (map["history"] as? List<*>).orEmpty().mapNotNull(::wallpaperEntry)
                    .distinctBy { it.fileName }.take(WALLPAPER_HISTORY_LIMIT),
            )
        }.getOrDefault(WallpaperSelection())
    }
}

private fun wallpaperEntry(value: Any?): WallpaperEntry? {
    val map = value as? Map<*, *> ?: return null
    val name = map["file"] as? String ?: return null
    if (!wallpaperFileName.matches(name)) return null
    val title = (map["title"] as? String).orEmpty().take(100).ifBlank { "自定义背景" }
    return WallpaperEntry(name, title)
}

internal data class AppAppearance(
    val wallpapers: Map<WallpaperTarget, WallpaperSelection> = emptyMap(),
    val material: SurfaceMaterial = SurfaceMaterial.FROSTED,
    val reduceTransparency: Boolean = false,
    val keepMiniPlayer: Boolean = true,
    val motionEnabled: Boolean = true,
) {
    operator fun get(target: WallpaperTarget): WallpaperSelection = wallpapers[target] ?: WallpaperSelection()
    val effectiveMaterial get() = if (reduceTransparency) SurfaceMaterial.SOLID else material
}

internal fun Snapshot.appearance() = AppAppearance(
    wallpapers = WallpaperTarget.entries.associateWith { WallpaperSelection.decode(option(it.optionKey)) },
    material = SurfaceMaterial.fromCode(option(SURFACE_MATERIAL_OPTION)),
    reduceTransparency = option(REDUCE_TRANSPARENCY_OPTION) == "on",
    keepMiniPlayer = option(KEEP_MINI_PLAYER_OPTION) != "off",
    motionEnabled = option(WALLPAPER_MOTION_OPTION) != "off",
)

internal fun validStaticWallpaper(width: Int, height: Int) =
    width in 1..8192 && height in 1..8192 && width.toLong() * height <= 16_000_000

private fun wallpaperDirectory(context: Context) = File(context.filesDir, "wallpapers")

internal fun wallpaperFile(context: Context, fileName: String): File? = fileName
    .takeIf(wallpaperFileName::matches)?.let { File(wallpaperDirectory(context), it) }

internal fun deleteUnusedWallpapers(context: Context, keep: Set<String>) {
    wallpaperDirectory(context).listFiles().orEmpty().filter { file ->
        wallpaperFileName.matches(file.name) && file.name !in keep
    }.forEach { it.delete() }
}

internal fun validMovingWallpaper(width: Int, height: Int, duration: Long) =
    width in 1..1920 && height in 1..1920 && width.toLong() * height <= 1920L * 1080 && duration in 1..60_000

private fun videoPoster(file: File): Bitmap {
    val reader = MediaMetadataRetriever()
    try {
        reader.setDataSource(file.absolutePath)
        fun number(key: Int) = reader.extractMetadata(key)?.toIntOrNull() ?: 0
        require(reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE) == "video/mp4") { "请选择 MP4 视频" }
        val width = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
        val height = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
        val duration = number(MediaMetadataRetriever.METADATA_KEY_DURATION).toLong()
        require(validMovingWallpaper(width, height, duration)) { "视频须在 60 秒内，最高 1080p" }
        return reader.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: error("无法读取视频首帧")
    } finally {
        reader.release()
    }
}

internal fun importWallpaperFile(context: Context, uri: Uri): WallpaperEntry {
    val resolver = context.contentResolver
    val name = runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull().orEmpty().filterNot(Char::isISOControl).take(100).ifBlank { "自定义背景" }
    val directory = wallpaperDirectory(context).apply { mkdirs() }
    val staging = File.createTempFile("import-", ".tmp", context.cacheDir)
    val id = UUID.randomUUID().toString().replace("-", "")
    var output = File(directory, "$id.webp")
    var complete = false
    try {
        val source = resolver.openInputStream(uri) ?: error("无法读取所选文件")
        source.use { input ->
            staging.outputStream().use { out ->
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    require(total <= WALLPAPER_BYTE_LIMIT) { "背景文件最多 25 MiB" }
                    out.write(buffer, 0, count)
                }
            }
        }
        val bytes = ByteArray(12)
        staging.inputStream().use { java.io.DataInputStream(it).readFully(bytes) }
        val header = bytes.toString(Charsets.ISO_8859_1)
        val gif = header.startsWith("GIF87a") || header.startsWith("GIF89a")
        val video = header.startsWith("ftyp", 4)
        if (video || gif) {
            if (video) videoPoster(staging).recycle()
            else {
                val image = ImageDecoder.decodeDrawable(ImageDecoder.createSource(staging)) { _, info, _ ->
                    require(info.mimeType == "image/gif" && info.isAnimated) { "请选择动态 GIF" }
                    require(validMovingWallpaper(info.size.width, info.size.height, 1)) { "GIF 最高支持 1080p" }
                }
                require(image is android.graphics.drawable.AnimatedImageDrawable) { "无法播放此 GIF" }
            }
            output = File(directory, id + if (gif) ".gif" else ".mp4")
            staging.copyTo(output)
            complete = true
            return WallpaperEntry(output.name, name)
        }
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(staging)) { decoder, info, _ ->
            require(info.mimeType == "image/jpeg" || info.mimeType == "image/png") { "请选择 JPG、PNG、GIF 或 MP4" }
            require(!info.isAnimated) { "请选择静态图片" }
            val (width, height) = info.size.let { it.width to it.height }
            require(validStaticWallpaper(width, height)) { "背景图片最多 1600 万像素，单边最多 8192 像素" }
            val scale = (WALLPAPER_RENDER_EDGE.toFloat() / maxOf(width, height)).coerceAtMost(1f)
            decoder.setTargetSize((width * scale).roundToInt().coerceAtLeast(1), (height * scale).roundToInt().coerceAtLeast(1))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        try {
            @Suppress("DEPRECATION")
            val format = Bitmap.CompressFormat.WEBP
            output.outputStream().use { check(bitmap.compress(format, 94, it)) }
        } finally {
            bitmap.recycle()
        }
        complete = true
        return WallpaperEntry(output.name, name)
    } finally {
        staging.delete()
        if (!complete) output.delete()
    }
}

internal fun decodeWallpaper(context: Context, fileName: String): Bitmap? =
    wallpaperFile(context, fileName)?.takeIf { it.isFile }?.let { file ->
        if (fileName.endsWith(".mp4")) return@let runCatching { videoPoster(file) }.getOrNull()
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth in 1..WALLPAPER_RENDER_EDGE && bounds.outHeight in 1..WALLPAPER_RENDER_EDGE) {
            BitmapFactory.decodeFile(file.path)
        } else null
    }
