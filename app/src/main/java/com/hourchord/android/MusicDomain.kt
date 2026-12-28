package com.hourchord.android

import java.text.Collator
import java.util.Locale
import java.util.UUID

const val MUSIC_PLAYLISTS_OPTION = "music.local_playlists"
const val MUSIC_FOLDERS_OPTION = "music.folder_roots"
const val MUSIC_TRACK_ORDER_OPTION = "music.track_order"
const val MUSIC_LIBRARY_SORT_OPTION = "music.library_sort"
const val MUSIC_PLAY_COUNTS_OPTION = "music.play_counts"
const val MUSIC_COMBINED_FAVORITES_ORDER_OPTION = "music.combined_favorites_order"
const val MUSIC_COMBINED_FAVORITES_SORT_OPTION = "music.combined_favorites_sort"
const val MUSIC_RHYTHM_MODE_OPTION = "music.rhythm_mode"
const val MUSIC_LAST_SESSION_OPTION = "music.last_session"
const val MUSIC_LYRIC_OFFSET_PREFIX = "music.lyric_offset."
const val MUSIC_LYRIC_OFFSET_LIMIT_MS = 10_000
const val MUSIC_LYRIC_OFFSET_STEP_MS = 100

/** 支持的三家在线音乐平台（同步落地，严守各自官方协议与会话隔离）。 */
enum class MusicPlatform(val code: String, val label: String, val shortLabel: String) {
    NETEASE("netease", "网易云音乐", "网易云"),
    KUGOU("kugou", "酷狗音乐", "酷狗"),
    QQMUSIC("qqmusic", "QQ 音乐", "QQ音乐");

    companion object {
        fun fromCode(raw: String): MusicPlatform? =
            entries.firstOrNull { it.code.equals(raw.trim(), ignoreCase = true) }
    }
}

/** 统一音源枚举（本地 + 三在线平台）。 */
enum class MusicTrackSource(val code: String, val label: String) {
    LOCAL("local", "本地曲库"),
    NETEASE("netease", "网易云"),
    KUGOU("kugou", "酷狗"),
    QQMUSIC("qqmusic", "QQ音乐");

    fun toPlatformOrNull(): MusicPlatform? = when (this) {
        NETEASE -> MusicPlatform.NETEASE
        KUGOU -> MusicPlatform.KUGOU
        QQMUSIC -> MusicPlatform.QQMUSIC
        LOCAL -> null
    }

    companion object {
        fun fromCode(raw: String): MusicTrackSource =
            entries.firstOrNull { it.code.equals(raw.trim(), ignoreCase = true) } ?: LOCAL

        fun fromPlatform(platform: MusicPlatform): MusicTrackSource = when (platform) {
            MusicPlatform.NETEASE -> NETEASE
            MusicPlatform.KUGOU -> KUGOU
            MusicPlatform.QQMUSIC -> QQMUSIC
        }
    }
}

/** 我的歌单五源切换（对齐 Windows 版 PlatformPlaylists）。 */
enum class MusicPlaylistScope(val code: String, val label: String) {
    COMBINED("combined", "综合"),
    NETEASE("netease", "网易云"),
    KUGOU("kugou", "酷狗"),
    QQMUSIC("qqmusic", "QQ音乐"),
    LOCAL("local", "本地"),
}

/** 音乐律动光效模式（1:1 对齐 Windows 版 MusicRhythmOptions）。 */
enum class MusicRhythmMode(val code: String, val label: String, val detail: String) {
    ALBUM("album", "随专辑封面", "自动提取当前封面双色流光与弥散光晕"),
    FIXED("fixed", "固定色", "保持柔和的固定双色律动效果"),
    OFF("off", "关闭", "关闭播放条、唱片页与歌单页的律动光效");

    companion object {
        fun fromCode(raw: String): MusicRhythmMode =
            entries.firstOrNull { it.code.equals(raw.trim(), ignoreCase = true) } ?: ALBUM
    }
}

enum class MusicRepeatMode(val label: String) {
    LIST("列表循环"),
    SINGLE("单曲循环"),
    SHUFFLE("随机播放"),
}

enum class MusicSourceTab(val label: String) {
    LOCAL("本地曲库"),
    PLAYLISTS("我的歌单"),
    ONLINE("在线音源"),
}

enum class MusicSortMode(val label: String) {
    CUSTOM("默认手动排序"),
    ADDED_DESC("从新到旧排序"),
    ADDED_ASC("从旧到新排序"),
    TITLE_ASC("按歌曲名A-Z排序"),
    TITLE_DESC("歌名 Z–A"),
    ARTIST_ASC("按歌手名A-Z排序"),
    PLAY_COUNT_DESC("按播放次数高-低排序"),
    PLAY_COUNT_ASC("按播放次数低-高排序"),
    RECENT_PLAYED("最近播放");

    fun toPlaylistSortMode(): PlaylistSortMode = when (this) {
        CUSTOM -> PlaylistSortMode.MANUAL
        ADDED_DESC -> PlaylistSortMode.ADDED_DESC
        ADDED_ASC -> PlaylistSortMode.ADDED_ASC
        TITLE_ASC, TITLE_DESC -> PlaylistSortMode.TITLE_ASC
        ARTIST_ASC -> PlaylistSortMode.ARTIST_ASC
        PLAY_COUNT_DESC, RECENT_PLAYED -> PlaylistSortMode.PLAY_COUNT_DESC
        PLAY_COUNT_ASC -> PlaylistSortMode.PLAY_COUNT_ASC
    }

    companion object {
        fun fromOption(raw: String): MusicSortMode =
            entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) }
                ?: PlaylistSortMode.entries.firstOrNull { it.code.equals(raw.trim(), ignoreCase = true) }?.toMusicSortMode()
                ?: CUSTOM
    }
}

/** 歌单与曲库统一排序方式（参考酷狗排序弹窗；默认手动序独立保存，新加歌曲自动置顶）。 */
enum class PlaylistSortMode(
    val code: String,
    val label: String,
    val shortLabel: String,
) {
    MANUAL("manual", "默认手动排序", "手动序"),
    ADDED_DESC("added_desc", "从新到旧排序", "从新到旧"),
    ADDED_ASC("added_asc", "从旧到新排序", "从旧到新"),
    TITLE_ASC("title_asc", "按歌曲名A-Z排序", "歌名A-Z"),
    ARTIST_ASC("artist_asc", "按歌手名A-Z排序", "歌手A-Z"),
    PLAY_COUNT_DESC("play_desc", "按播放次数高-低排序", "播放高-低"),
    PLAY_COUNT_ASC("play_asc", "按播放次数低-高排序", "播放低-高");

    fun toMusicSortMode(): MusicSortMode = when (this) {
        MANUAL -> MusicSortMode.CUSTOM
        ADDED_DESC -> MusicSortMode.ADDED_DESC
        ADDED_ASC -> MusicSortMode.ADDED_ASC
        TITLE_ASC -> MusicSortMode.TITLE_ASC
        ARTIST_ASC -> MusicSortMode.ARTIST_ASC
        PLAY_COUNT_DESC -> MusicSortMode.PLAY_COUNT_DESC
        PLAY_COUNT_ASC -> MusicSortMode.PLAY_COUNT_ASC
    }

    fun labelFor(readOnlyOnline: Boolean): String = when {
        readOnlyOnline && this == MANUAL -> "平台默认顺序"
        readOnlyOnline && this == ADDED_ASC -> "倒序显示"
        else -> label
    }

    fun shortLabelFor(readOnlyOnline: Boolean): String = when {
        readOnlyOnline && this == MANUAL -> "默认序"
        readOnlyOnline && this == ADDED_ASC -> "倒序"
        else -> shortLabel
    }

    companion object {
        fun fromCode(raw: String): PlaylistSortMode =
            entries.firstOrNull { it.code.equals(raw.trim(), ignoreCase = true) } ?: MANUAL

        /** 只读在线歌单排序选项（MANUAL 为平台默认顺序，ADDED_ASC 为倒序显示）。 */
        val onlineEntries: List<PlaylistSortMode> = listOf(
            MANUAL,
            ADDED_ASC,
            TITLE_ASC,
            ARTIST_ASC,
            PLAY_COUNT_DESC,
            PLAY_COUNT_ASC,
        )
    }
}

enum class BatchMoveDirection {
    UP,
    DOWN,
    TOP,
    BOTTOM,
}

/** 在线音乐单曲结构（网易云 / 酷狗 / QQ 音乐共用，统一可入队与入综合歌单）。 */
data class OnlineMusicTrack(
    val source: MusicTrackSource,
    val id: String,
    val title: String,
    val artist: String = "",
    val album: String = "",
    val durationMs: Long = 0L,
    val coverUrl: String = "",
    val fee: Int = 0,
    val coverFallbackUrls: List<String> = emptyList(),
) {
    val compositeKey: String get() = "${source.code}:$id"

    fun toQueueItem(
        oneShot: Boolean = false,
        queueEntryId: String = if (oneShot) "oneshot-${UUID.randomUUID().toString().take(8)}" else compositeKey,
    ): PlayQueueItem = PlayQueueItem(
        queueEntryId = queueEntryId,
        source = source,
        trackId = id,
        title = title,
        artist = artist,
        album = album,
        durationMs = durationMs,
        coverUrl = coverUrl,
        coverFallbackUrls = coverFallbackUrls,
        fee = fee,
        oneShot = oneShot,
    )

    fun toJsonMap(): Map<String, Any?> = linkedMapOf(
        "source" to source.code,
        "id" to id,
        "name" to title,
        "artist" to artist,
        "album" to album,
        "durationMs" to durationMs,
        "pic" to coverUrl,
        "coverFallbackUrls" to coverFallbackUrls,
        "fee" to fee,
    )

    companion object {
        fun fromJsonMap(map: Map<*, *>): OnlineMusicTrack? {
            val source = MusicTrackSource.fromCode((map["source"] as? String).orEmpty())
            val id = (map["id"] as? String).orEmpty().trim()
            val title = ((map["name"] as? String) ?: (map["title"] as? String)).orEmpty().trim()
            if (id.isEmpty() || title.isEmpty()) return null
            return OnlineMusicTrack(
                source = source,
                id = id,
                title = title.take(160),
                artist = (map["artist"] as? String).orEmpty().trim().take(160),
                album = (map["album"] as? String).orEmpty().trim().take(160),
                durationMs = ((map["durationMs"] as? Number)?.toLong() ?: (map["duration_ms"] as? Number)?.toLong() ?: 0L).coerceAtLeast(0L),
                coverUrl = ((map["pic"] as? String) ?: (map["coverUrl"] as? String)).orEmpty().trim().take(600),
                fee = (map["fee"] as? Number)?.toInt() ?: 0,
                coverFallbackUrls = decodeCoverFallbacks(map["coverFallbackUrls"]),
            )
        }
    }
}

private fun decodeCoverFallbacks(value: Any?): List<String> =
    (value as? List<*>).orEmpty().asSequence().filterIsInstance<String>()
        .map { it.trim().take(600) }.filter(String::isNotBlank).distinct().take(3).toList()

/** 在线歌手资料（网易云 / 酷狗 / QQ 音乐统一展示结构）。 */
data class OnlineArtist(
    val source: MusicPlatform,
    val id: String,
    val name: String,
    val avatarUrl: String = "",
    val brief: String = "",
    val fansCount: Long? = null,
    val songCount: Long? = null,
    val albumCount: Long? = null,
    val verified: Boolean = false,
)

/** 在线歌单摘要。 */
data class OnlinePlaylist(
    val source: MusicPlatform,
    val id: String,
    val name: String,
    val trackCount: Long = 0L,
    val coverUrl: String = "",
    val creator: String = "",
    val playCount: Long? = null,
)

/** 在线歌单详情（完整度与受限提示对齐 Windows 版）。 */
data class OnlinePlaylistDetail(
    val playlist: OnlinePlaylist,
    val songs: List<OnlineMusicTrack>,
    val complete: Boolean = true,
    val notice: String = "",
)

/** 统一播放队列条目：兼顾本机音频、三平台在线单曲与一次性插播副本。 */
data class PlayQueueItem(
    val queueEntryId: String,
    val source: MusicTrackSource,
    val trackId: String,
    val title: String,
    val artist: String = "",
    val album: String = "",
    val durationMs: Long = 0L,
    val coverFile: String = "",
    val coverUrl: String = "",
    val accentArgb: Long = 0L,
    val secondaryAccentArgb: Long = 0L,
    val fee: Int = 0,
    val oneShot: Boolean = false,
    val coverFallbackUrls: List<String> = emptyList(),
) {
    val compositeKey: String get() = "${source.code}:$trackId"
    val isLocal: Boolean get() = source == MusicTrackSource.LOCAL

    fun subtitleDisplay(): String = listOfNotNull(
        artist.ifBlank { if (isLocal) "本地音频" else source.label },
        album.ifBlank { null },
    ).distinct().joinToString(" · ")

    fun toJsonMap(): Map<String, Any?> = linkedMapOf(
        "qid" to queueEntryId,
        "source" to source.code,
        "id" to trackId,
        "title" to title,
        "artist" to artist,
        "album" to album,
        "dur" to durationMs,
        "cover" to coverFile,
        "coverUrl" to coverUrl,
        "coverFallbackUrls" to coverFallbackUrls,
        "accent" to accentArgb,
        "accent2" to secondaryAccentArgb,
        "fee" to fee,
        "oneShot" to oneShot,
    )

    companion object {
        fun fromLocalEntry(
            entry: Entry,
            oneShot: Boolean = false,
            queueEntryId: String = if (oneShot) "oneshot-${UUID.randomUUID().toString().take(8)}" else entry.id,
        ): PlayQueueItem {
            val meta = entry.trackMeta()
            return PlayQueueItem(
                queueEntryId = queueEntryId,
                source = MusicTrackSource.LOCAL,
                trackId = entry.id,
                title = entry.title.ifBlank { "本地音频" },
                artist = entry.tag,
                album = meta.album,
                durationMs = entry.amount.coerceAtLeast(0L),
                coverFile = meta.coverFile,
                accentArgb = meta.accentArgb,
                secondaryAccentArgb = meta.secondaryAccentArgb,
                oneShot = oneShot,
            )
        }

        fun fromJsonMap(map: Map<*, *>): PlayQueueItem? {
            val source = MusicTrackSource.fromCode((map["source"] as? String).orEmpty())
            val trackId = (map["id"] as? String).orEmpty().trim()
            if (trackId.isEmpty()) return null
            val oneShot = (map["oneShot"] as? Boolean) ?: false
            val qid = (map["qid"] as? String).orEmpty().ifBlank {
                if (source == MusicTrackSource.LOCAL) trackId else "${source.code}:$trackId"
            }
            return PlayQueueItem(
                queueEntryId = qid,
                source = source,
                trackId = trackId,
                title = (map["title"] as? String).orEmpty().ifBlank { "未知曲目" }.take(160),
                artist = (map["artist"] as? String).orEmpty().take(160),
                album = (map["album"] as? String).orEmpty().take(160),
                durationMs = ((map["dur"] as? Number)?.toLong() ?: 0L).coerceAtLeast(0L),
                coverFile = (map["cover"] as? String).orEmpty().take(120),
                coverUrl = (map["coverUrl"] as? String).orEmpty().take(600),
                accentArgb = (map["accent"] as? Number)?.toLong() ?: 0L,
                secondaryAccentArgb = (map["accent2"] as? Number)?.toLong() ?: 0L,
                fee = (map["fee"] as? Number)?.toInt() ?: 0,
                oneShot = oneShot,
                coverFallbackUrls = decodeCoverFallbacks(map["coverFallbackUrls"]),
            )
        }
    }
}

data class PlaybackStateSnapshot(
    val trackId: String = "",
    val source: MusicTrackSource = MusicTrackSource.LOCAL,
    val currentQueueEntryId: String = "",
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val coverFile: String = "",
    val coverUrl: String = "",
    val accentArgb: Long = 0L,
    val secondaryAccentArgb: Long = 0L,
    val isFavorite: Boolean = false,
    val isPlaying: Boolean = false,
    val isPreparing: Boolean = false,
    val isRecovering: Boolean = false,
    val recoveryNotice: String? = null,
    val positionMs: Int = 0,
    val bufferedPositionMs: Int = 0,
    val durationMs: Int = 0,
    val repeatMode: MusicRepeatMode = MusicRepeatMode.LIST,
    val queueIds: List<String> = emptyList(),
    val queueItems: List<PlayQueueItem> = emptyList(),
    val onlineLyrics: String = "",
    val error: String? = null,
    val coverFallbackUrls: List<String> = emptyList(),
) {
    val compositeTrackKey: String
        get() = if (trackId.isEmpty()) "" else "${source.code}:$trackId"
}

/**
 * 本地音轨（Kind.TRACK）扩展元数据，紧凑 JSON 存于 Entry.parent 列，
 * 零 SQLite 表结构变更并完全兼容旧版空 parent 曲目。
 */
data class TrackMeta(
    val album: String = "",
    val albumArtist: String = "",
    val year: String = "",
    val genre: String = "",
    val format: String = "",
    val bitrateKbps: Int = 0,
    val sampleRateHz: Int = 0,
    val fileName: String = "",
    val fileSizeBytes: Long = 0L,
    val coverFile: String = "",
    val coverEdited: Boolean = false,
    val accentArgb: Long = 0L,
    val secondaryAccentArgb: Long = 0L,
    val folderLabel: String = "",
) {
    fun encode(): String {
        val cleanAlbum = album.trim().take(120)
        val cleanAlbumArtist = albumArtist.trim().take(120)
        val cleanYear = year.trim().take(16)
        val cleanGenre = genre.trim().take(48)
        val cleanFormat = format.trim().uppercase(Locale.ROOT).take(16)
        val cleanFileName = fileName.trim().take(160)
        val cleanCover = coverFile.trim().take(120)
        val cleanFolder = folderLabel.trim().take(120)
        if (cleanAlbum.isEmpty() && cleanAlbumArtist.isEmpty() && cleanYear.isEmpty() &&
            cleanGenre.isEmpty() && cleanFormat.isEmpty() && bitrateKbps <= 0 &&
            sampleRateHz <= 0 && cleanFileName.isEmpty() && fileSizeBytes <= 0L &&
            cleanCover.isEmpty() && !coverEdited && accentArgb == 0L &&
            secondaryAccentArgb == 0L && cleanFolder.isEmpty()
        ) return ""
        val map = linkedMapOf<String, Any?>()
        if (cleanAlbum.isNotEmpty()) map["album"] = cleanAlbum
        if (cleanAlbumArtist.isNotEmpty()) map["albumArtist"] = cleanAlbumArtist
        if (cleanYear.isNotEmpty()) map["year"] = cleanYear
        if (cleanGenre.isNotEmpty()) map["genre"] = cleanGenre
        if (cleanFormat.isNotEmpty()) map["fmt"] = cleanFormat
        if (bitrateKbps > 0) map["br"] = bitrateKbps
        if (sampleRateHz > 0) map["sr"] = sampleRateHz
        if (cleanFileName.isNotEmpty()) map["file"] = cleanFileName
        if (fileSizeBytes > 0L) map["size"] = fileSizeBytes
        if (cleanCover.isNotEmpty()) map["cover"] = cleanCover
        if (coverEdited) map["coverEdited"] = true
        if (accentArgb != 0L) map["accent"] = accentArgb
        if (secondaryAccentArgb != 0L) map["accent2"] = secondaryAccentArgb
        if (cleanFolder.isNotEmpty()) map["folder"] = cleanFolder
        return MiniJson.encodeObject(map)
    }

    fun techBadgeSummary(): String = buildList {
        if (format.isNotBlank()) add(format.uppercase(Locale.ROOT))
        if (sampleRateHz > 0) {
            val khz = sampleRateHz / 1000.0
            add(if (sampleRateHz % 1000 == 0) "${sampleRateHz / 1000} kHz" else String.format(Locale.ROOT, "%.1f kHz", khz))
        }
        if (bitrateKbps > 0) add("$bitrateKbps kbps")
        if (fileSizeBytes > 0L) add(formatByteSize(fileSizeBytes))
    }.joinToString(" · ")

    companion object {
        fun decode(raw: String): TrackMeta {
            val trimmed = raw.trim()
            if (!trimmed.startsWith("{")) return TrackMeta()
            return runCatching {
                val obj = MiniJson.parseObject(trimmed)
                TrackMeta(
                    album = (obj["album"] as? String).orEmpty().trim().take(120),
                    albumArtist = (obj["albumArtist"] as? String).orEmpty().trim().take(120),
                    year = (obj["year"] as? String).orEmpty().trim().take(16),
                    genre = (obj["genre"] as? String).orEmpty().trim().take(48),
                    format = (obj["fmt"] as? String).orEmpty().trim().take(16),
                    bitrateKbps = ((obj["br"] as? Number)?.toInt() ?: 0).coerceAtLeast(0),
                    sampleRateHz = ((obj["sr"] as? Number)?.toInt() ?: 0).coerceAtLeast(0),
                    fileName = (obj["file"] as? String).orEmpty().trim().take(160),
                    fileSizeBytes = ((obj["size"] as? Number)?.toLong() ?: 0L).coerceAtLeast(0L),
                    coverFile = (obj["cover"] as? String).orEmpty().trim().take(120),
                    coverEdited = (obj["coverEdited"] as? Boolean) ?: false,
                    accentArgb = (obj["accent"] as? Number)?.toLong() ?: 0L,
                    secondaryAccentArgb = (obj["accent2"] as? Number)?.toLong() ?: 0L,
                    folderLabel = (obj["folder"] as? String).orEmpty().trim().take(120),
                )
            }.getOrDefault(TrackMeta())
        }
    }
}

fun Entry.trackMeta(): TrackMeta = TrackMeta.decode(parent)
fun Entry.trackAlbum(): String = trackMeta().album
fun Entry.trackCoverFile(): String = trackMeta().coverFile
fun Entry.trackAccentArgb(): Long = trackMeta().accentArgb
fun Entry.trackSecondaryAccentArgb(): Long = trackMeta().secondaryAccentArgb
fun Entry.trackFolderLabel(): String = trackMeta().folderLabel

fun Entry.trackArtistDisplay(): String = tag.ifBlank { "未知歌手" }

fun Entry.trackSubtitleDisplay(): String = listOfNotNull(
    tag.ifBlank { "本地音频" },
    trackAlbum().ifBlank { null },
).distinct().joinToString(" · ")

/**
 * 自建本地歌单与五源综合歌单（存于 options["music.local_playlists"]，兼容旧版纯本地格式）。
 * `items` 为空时自动按 `trackIds` 视为纯本地条目；开启综合混编时 `entries` 保存完整有序混合条目。
 */
data class PlaylistEntryRef(
    val source: MusicTrackSource,
    val id: String,
    val snapshot: OnlineMusicTrack? = null,
    val addedAt: Long = 0L,
) {
    val compositeKey: String get() = "${source.code}:$id"
}

data class LocalPlaylist(
    val id: String = "pl-" + UUID.randomUUID().toString().take(8),
    val name: String,
    val trackIds: List<String> = emptyList(),
    val combined: Boolean = false,
    val entries: List<PlaylistEntryRef> = emptyList(),
    val sortMode: PlaylistSortMode = PlaylistSortMode.MANUAL,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = createdAt,
) {
    /** 归一化读取有序条目（向后兼容旧版仅存 trackIds 的本地歌单）。 */
    fun resolvedEntries(): List<PlaylistEntryRef> =
        if (entries.isNotEmpty()) entries
        else trackIds.distinct().map { PlaylistEntryRef(MusicTrackSource.LOCAL, it) }

    val totalCount: Int get() = resolvedEntries().size
}

fun parseLocalPlaylists(raw: String): List<LocalPlaylist> {
    val trimmed = raw.trim()
    if (!trimmed.startsWith("[")) return emptyList()
    return runCatching {
        val wrapper = MiniJson.parseObject("{\"items\":$trimmed}")
        val arr = wrapper["items"] as? List<*> ?: return emptyList()
        buildList {
            arr.forEachIndexed { idx, item ->
                val obj = item as? Map<*, *> ?: return@forEachIndexed
                val name = (obj["name"] as? String).orEmpty().trim().take(60)
                if (name.isEmpty()) return@forEachIndexed
                val id = (obj["id"] as? String).orEmpty().ifBlank { "pl-$idx" }
                val ids = (obj["trackIds"] as? List<*>)
                    ?.mapNotNull { (it as? String)?.trim()?.takeIf(String::isNotEmpty) }
                    ?.distinct()
                    .orEmpty()
                val combined = (obj["combined"] as? Boolean) ?: false
                val sortMode = PlaylistSortMode.fromCode((obj["sort"] as? String).orEmpty())
                val parsedEntries = (obj["entries"] as? List<*>)?.mapNotNull { rawEntry ->
                    val em = rawEntry as? Map<*, *> ?: return@mapNotNull null
                    val src = MusicTrackSource.fromCode((em["source"] as? String).orEmpty())
                    val eid = (em["id"] as? String).orEmpty().trim()
                    if (eid.isEmpty()) return@mapNotNull null
                    val snap = if (src == MusicTrackSource.LOCAL) null else OnlineMusicTrack.fromJsonMap(em)
                    val addedAt = ((em["addedAt"] as? Number)?.toLong() ?: 0L).coerceAtLeast(0L)
                    PlaylistEntryRef(src, eid, snap, addedAt)
                }.orEmpty().distinctBy { it.compositeKey }
                val created = (obj["createdAt"] as? Number)?.toLong() ?: 0L
                val updated = (obj["updatedAt"] as? Number)?.toLong() ?: created
                add(
                    LocalPlaylist(
                        id = id,
                        name = name,
                        trackIds = ids,
                        combined = combined || parsedEntries.any { it.source != MusicTrackSource.LOCAL },
                        entries = parsedEntries,
                        sortMode = sortMode,
                        createdAt = created,
                        updatedAt = updated,
                    ),
                )
            }
        }
    }.getOrDefault(emptyList())
}

fun encodeLocalPlaylists(list: List<LocalPlaylist>): String {
    val rows = buildList<Map<String, Any?>> {
        list.forEach { pl ->
            val cleanName = pl.name.trim().take(60)
            if (cleanName.isEmpty()) return@forEach
            val resolved = pl.resolvedEntries().distinctBy { it.compositeKey }
            val localIds = resolved.filter { it.source == MusicTrackSource.LOCAL }.map { it.id }
            val hasOnline = pl.combined || resolved.any { it.source != MusicTrackSource.LOCAL }
            val hasTimestamps = resolved.any { it.addedAt > 0L }
            val row = linkedMapOf<String, Any?>(
                "id" to pl.id,
                "name" to cleanName,
                "trackIds" to localIds,
                "createdAt" to pl.createdAt,
                "updatedAt" to pl.updatedAt,
            )
            if (pl.sortMode != PlaylistSortMode.MANUAL) {
                row["sort"] = pl.sortMode.code
            }
            if (hasOnline) {
                row["combined"] = true
            }
            if (hasOnline || hasTimestamps) {
                row["entries"] = resolved.map { ref ->
                    val entryMap = if (ref.source == MusicTrackSource.LOCAL) {
                        linkedMapOf<String, Any?>("source" to MusicTrackSource.LOCAL.code, "id" to ref.id)
                    } else {
                        (ref.snapshot?.toJsonMap()?.toMutableMap()
                            ?: linkedMapOf<String, Any?>("source" to ref.source.code, "id" to ref.id))
                    }
                    if (ref.addedAt > 0L) entryMap["addedAt"] = ref.addedAt
                    entryMap
                }
            }
            add(row)
        }
    }
    return MiniJson.encode(rows)
}

/** 为新建歌单的初始条目写入严格递减的加入时间，确保顶部条目视为最新且保留原列表顺序。 */
fun stampInitialPlaylistEntries(
    entries: List<PlaylistEntryRef>,
    nowMillis: Long = System.currentTimeMillis(),
): List<PlaylistEntryRef> {
    val distinct = entries.distinctBy { it.compositeKey }
    if (distinct.isEmpty()) return emptyList()
    val size = distinct.size
    return distinct.mapIndexed { idx, ref ->
        if (ref.addedAt > 0L) ref else ref.copy(addedAt = nowMillis + (size - 1 - idx))
    }
}

/**
 * 将新添加的歌曲插到现有手动序最上方（先添加在后添加的下面），同时完整保留既有条目的手动排序。
 * - reverseBatchOrder = true：用于多选逐个勾选，先勾选的排下面、后勾选的排最上面；
 * - reverseBatchOrder = false：用于单曲添加或整单导入/全选，保持批次原有顶部优先顺序并整体置于原列表上方。
 */
fun prependEntriesToPlaylist(
    existing: List<PlaylistEntryRef>,
    additions: List<PlaylistEntryRef>,
    nowMillis: Long = System.currentTimeMillis(),
    reverseBatchOrder: Boolean = false,
): List<PlaylistEntryRef> {
    val existingKeys = existing.mapTo(hashSetOf()) { it.compositeKey }
    val fresh = additions.filter { it.compositeKey !in existingKeys }.distinctBy { it.compositeKey }
    if (fresh.isEmpty()) return existing
    val maxExisting = existing.maxOfOrNull { it.addedAt } ?: 0L
    val base = maxOf(nowMillis, maxExisting + 1L)
    val stamped = if (reverseBatchOrder) {
        fresh.mapIndexed { idx, ref -> ref.copy(addedAt = base + idx) }.asReversed()
    } else {
        val count = fresh.size
        fresh.mapIndexed { idx, ref -> ref.copy(addedAt = base + (count - 1 - idx)) }
    }
    return stamped + existing
}

/** 从歌单同步清理已从本地曲库删除的音轨（同时清理 trackIds 与 entries）。 */
fun pruneLocalTracksFromPlaylist(playlist: LocalPlaylist, removedTrackIds: Set<String>): LocalPlaylist {
    if (removedTrackIds.isEmpty()) return playlist
    val nextIds = playlist.trackIds.filterNot { it in removedTrackIds }
    val nextEntries = playlist.entries.filterNot { it.source == MusicTrackSource.LOCAL && it.id in removedTrackIds }
    if (nextIds.size == playlist.trackIds.size && nextEntries.size == playlist.entries.size) return playlist
    return playlist.copy(trackIds = nextIds, entries = nextEntries)
}

/** 解析综合收藏手动序与收藏时间（按展示顺序保存，新收藏置顶）。 */
internal fun parseFavoriteOrder(raw: String): List<Pair<String, Long>> {
    val trimmed = raw.trim()
    if (!trimmed.startsWith("[")) return emptyList()
    return runCatching {
        val wrapper = MiniJson.parseObject("{\"items\":$trimmed}")
        val arr = wrapper["items"] as? List<*> ?: return emptyList()
        val seen = HashSet<String>()
        buildList {
            arr.forEach { item ->
                val obj = item as? Map<*, *> ?: return@forEach
                val key = (obj["k"] as? String).orEmpty().trim()
                if (key.isEmpty() || !seen.add(key)) return@forEach
                val ts = ((obj["t"] as? Number)?.toLong() ?: 0L).coerceAtLeast(0L)
                add(key to ts)
            }
        }
    }.getOrDefault(emptyList())
}

internal fun encodeFavoriteOrder(items: List<Pair<String, Long>>): String {
    if (items.isEmpty()) return ""
    val seen = HashSet<String>()
    val rows = buildList<Map<String, Any?>> {
        items.forEach { (rawKey, ts) ->
            val key = rawKey.trim()
            if (key.isEmpty() || !seen.add(key)) return@forEach
            val row = linkedMapOf<String, Any?>("k" to key)
            if (ts > 0L) row["t"] = ts
            add(row)
        }
    }
    return if (rows.isEmpty()) "" else MiniJson.encode(rows)
}

internal fun prependFavoriteOrderKeys(
    existing: List<Pair<String, Long>>,
    addedKeys: List<String>,
    nowMillis: Long = System.currentTimeMillis(),
    reverseBatchOrder: Boolean = false,
): List<Pair<String, Long>> {
    val fresh = addedKeys.map(String::trim).filter(String::isNotEmpty).distinct()
    if (fresh.isEmpty()) return existing
    val freshSet = fresh.toHashSet()
    val kept = existing.filterNot { it.first in freshSet }
    val maxExisting = kept.maxOfOrNull { it.second } ?: 0L
    val base = maxOf(nowMillis, maxExisting + 1L)
    val stamped = if (reverseBatchOrder) {
        fresh.mapIndexed { idx, k -> k to (base + idx) }.asReversed()
    } else {
        val count = fresh.size
        fresh.mapIndexed { idx, k -> k to (base + (count - 1 - idx)) }
    }
    return stamped + kept
}

internal const val MUSIC_PLAY_COUNTS_MAX_ENTRIES = 2_000

/** 解析本机真实播放次数映射（key 为 compositeKey，如 local:id / netease:123）。 */
fun parseMusicPlayCounts(raw: String): Map<String, Int> {
    val trimmed = raw.trim()
    if (!trimmed.startsWith("{")) return emptyMap()
    return runCatching {
        val obj = MiniJson.parseObject(trimmed)
        buildMap {
            obj.forEach { (k, v) ->
                val clean = k.trim()
                val count = (v as? Number)?.toInt() ?: 0
                if (clean.isNotEmpty() && count > 0) put(clean, count)
            }
        }
    }.getOrDefault(emptyMap())
}

fun encodeMusicPlayCounts(counts: Map<String, Int>): String {
    if (counts.isEmpty()) return ""
    val filtered = counts.entries
        .filter { it.key.isNotBlank() && it.value > 0 }
        .let { list ->
            if (list.size <= MUSIC_PLAY_COUNTS_MAX_ENTRIES) list
            else list.sortedByDescending { it.value }.take(MUSIC_PLAY_COUNTS_MAX_ENTRIES)
        }
    if (filtered.isEmpty()) return ""
    val map = linkedMapOf<String, Any?>()
    filtered.forEach { (k, v) -> map[k] = v }
    return MiniJson.encodeObject(map)
}

fun Snapshot.musicPlayCounts(): Map<String, Int> = parseMusicPlayCounts(option(MUSIC_PLAY_COUNTS_OPTION))

fun Snapshot.musicLibrarySortMode(): MusicSortMode = MusicSortMode.fromOption(option(MUSIC_LIBRARY_SORT_OPTION))

/**
 * 统一歌单排序纯函数：
 * - MANUAL 保持底层手动序（或在线歌单平台序）；
 * - ADDED_DESC / ADDED_ASC 按加入歌单时间戳排序，旧无时间戳条目严格互逆；
 * - TITLE_ASC / ARTIST_ASC 使用 Locale.CHINA Collator 中英文自然拼音序并带二级稳定排序；
 * - PLAY_COUNT_DESC / PLAY_COUNT_ASC 按本机真实播放次数排序；
 * - readOnlyOnline && ADDED_ASC 对应在线歌单「倒序显示」。
 */
fun <T> sortPlaylistItems(
    items: List<T>,
    sortMode: PlaylistSortMode,
    readOnlyOnline: Boolean = false,
    keyOf: (T) -> String,
    titleOf: (T) -> String,
    artistOf: (T) -> String,
    addedAtOf: (T) -> Long,
    playCounts: Map<String, Int> = emptyMap(),
): List<T> {
    if (items.size <= 1 || sortMode == PlaylistSortMode.MANUAL) return items
    if (readOnlyOnline && sortMode == PlaylistSortMode.ADDED_ASC) return items.asReversed()
    val indexed = items.withIndex().toList()
    val collator = Collator.getInstance(Locale.CHINA).apply { strength = Collator.PRIMARY }
    val cmp: Comparator<IndexedValue<T>> = when (sortMode) {
        PlaylistSortMode.MANUAL -> compareBy { it.index }
        PlaylistSortMode.ADDED_DESC -> Comparator { a, b ->
            val ta = addedAtOf(a.value)
            val tb = addedAtOf(b.value)
            if (ta != tb) tb.compareTo(ta) else a.index.compareTo(b.index)
        }
        PlaylistSortMode.ADDED_ASC -> Comparator { a, b ->
            val ta = addedAtOf(a.value)
            val tb = addedAtOf(b.value)
            when {
                ta == 0L && tb == 0L -> b.index.compareTo(a.index)
                ta != tb -> ta.compareTo(tb)
                else -> b.index.compareTo(a.index)
            }
        }
        PlaylistSortMode.TITLE_ASC -> Comparator { a, b ->
            val r = collator.compare(titleOf(a.value).trim(), titleOf(b.value).trim())
            if (r != 0) r else {
                val r2 = collator.compare(artistOf(a.value).trim(), artistOf(b.value).trim())
                if (r2 != 0) r2 else a.index.compareTo(b.index)
            }
        }
        PlaylistSortMode.ARTIST_ASC -> Comparator { a, b ->
            val aa = artistOf(a.value).trim().ifBlank { "\uFFFF" }
            val ab = artistOf(b.value).trim().ifBlank { "\uFFFF" }
            val r = collator.compare(aa, ab)
            if (r != 0) r else {
                val r2 = collator.compare(titleOf(a.value).trim(), titleOf(b.value).trim())
                if (r2 != 0) r2 else a.index.compareTo(b.index)
            }
        }
        PlaylistSortMode.PLAY_COUNT_DESC -> Comparator { a, b ->
            val ca = playCounts[keyOf(a.value)] ?: 0
            val cb = playCounts[keyOf(b.value)] ?: 0
            if (ca != cb) cb.compareTo(ca) else a.index.compareTo(b.index)
        }
        PlaylistSortMode.PLAY_COUNT_ASC -> Comparator { a, b ->
            val ca = playCounts[keyOf(a.value)] ?: 0
            val cb = playCounts[keyOf(b.value)] ?: 0
            if (ca != cb) ca.compareTo(cb) else a.index.compareTo(b.index)
        }
    }
    return indexed.sortedWith(cmp).map { it.value }
}

/** 按歌单当前持久化排序方式解析 `(PlaylistEntryRef, PlayQueueItem)` 列表。 */
fun resolveOrderedPlaylistPairs(
    playlist: LocalPlaylist,
    tracksById: Map<String, Entry>,
    playCounts: Map<String, Int> = emptyMap(),
    sortMode: PlaylistSortMode = playlist.sortMode,
): List<Pair<PlaylistEntryRef, PlayQueueItem>> {
    val manualPairs = playlist.resolvedEntries().mapNotNull { ref ->
        val qItem = if (ref.source == MusicTrackSource.LOCAL) {
            tracksById[ref.id]?.let { PlayQueueItem.fromLocalEntry(it) }
        } else {
            ref.snapshot?.toQueueItem()
        }
        qItem?.let { ref to it }
    }
    return sortPlaylistItems(
        items = manualPairs,
        sortMode = sortMode,
        keyOf = { it.first.compositeKey },
        titleOf = { it.second.title },
        artistOf = { it.second.artist },
        addedAtOf = { it.first.addedAt },
        playCounts = playCounts,
    )
}

fun Snapshot.localPlaylists(): List<LocalPlaylist> = parseLocalPlaylists(option(MUSIC_PLAYLISTS_OPTION))

internal const val COMBINED_FAVORITES_ID = "music.combined_favorites"
internal const val MUSIC_FAVORITE_TRACKS_OPTION = "music.online_favorite_tracks"

internal fun parseOnlineFavoriteTracks(raw: String): Map<String, OnlineMusicTrack> =
    if (raw.isBlank()) emptyMap() else runCatching {
        (MiniJson.parseObject("{\"items\":$raw}")["items"] as? List<*>).orEmpty()
            .mapNotNull { item -> (item as? Map<*, *>)?.let(OnlineMusicTrack::fromJsonMap) }
            .filter { it.source != MusicTrackSource.LOCAL }
            .associateBy { it.compositeKey }
    }.getOrDefault(emptyMap())

internal fun PlayQueueItem.onlineTrackSnapshot(): OnlineMusicTrack =
    OnlineMusicTrack(source, trackId, title, artist, album, durationMs, coverUrl, fee, coverFallbackUrls)

internal fun Snapshot.combinedFavorites(): LocalPlaylist {
    val keys = onlineFavoriteKeys()
    val known = localPlaylists().asSequence().flatMap { it.resolvedEntries().asSequence() }
        .mapNotNull { it.snapshot }.filter { it.compositeKey in keys }
        .associateBy { it.compositeKey }
    val lastSession = parsePlaybackSession(option(MUSIC_LAST_SESSION_OPTION))?.queueItems.orEmpty()
        .filter { !it.isLocal && it.compositeKey in keys }.associate { it.compositeKey to it.onlineTrackSnapshot() }
    val saved = parseOnlineFavoriteTracks(option(MUSIC_FAVORITE_TRACKS_OPTION))
    val fallbackEntries = get(Kind.TRACK).filter { it.flag }.map { PlaylistEntryRef(MusicTrackSource.LOCAL, it.id) } +
        keys.mapNotNull { key ->
            val track = saved[key] ?: known[key] ?: lastSession[key] ?: return@mapNotNull null
            PlaylistEntryRef(track.source, track.id, track)
        }
    val savedOrder = parseFavoriteOrder(option(MUSIC_COMBINED_FAVORITES_ORDER_OPTION))
    val orderedEntries = if (savedOrder.isEmpty()) {
        fallbackEntries
    } else {
        val byKey = fallbackEntries.associateBy { it.compositeKey }
        val emitted = HashSet<String>()
        buildList {
            savedOrder.forEach { (key, addedAt) ->
                val ref = byKey[key] ?: return@forEach
                if (emitted.add(key)) add(if (addedAt > 0L) ref.copy(addedAt = addedAt) else ref)
            }
            fallbackEntries.forEach { ref ->
                if (emitted.add(ref.compositeKey)) add(ref)
            }
        }
    }
    return LocalPlaylist(
        id = COMBINED_FAVORITES_ID,
        name = "综合收藏",
        combined = true,
        entries = orderedEntries,
        sortMode = PlaylistSortMode.fromCode(option(MUSIC_COMBINED_FAVORITES_SORT_OPTION)),
        createdAt = 0,
    )
}

/** 已导入音乐文件夹根目录记录（对齐 Windows 版 LocalLibrary roots）。 */
data class MusicFolderRoot(
    val id: String = "root-" + UUID.randomUUID().toString().take(8),
    val treeUri: String,
    val label: String,
    val trackCount: Int = 0,
    val updatedAt: Long = System.currentTimeMillis(),
)

fun parseMusicFolderRoots(raw: String): List<MusicFolderRoot> {
    val trimmed = raw.trim()
    if (!trimmed.startsWith("[")) return emptyList()
    return runCatching {
        val wrapper = MiniJson.parseObject("{\"items\":$trimmed}")
        val arr = wrapper["items"] as? List<*> ?: return emptyList()
        buildList {
            arr.forEachIndexed { idx, item ->
                val obj = item as? Map<*, *> ?: return@forEachIndexed
                val uri = (obj["treeUri"] as? String).orEmpty().trim()
                if (uri.isEmpty()) return@forEachIndexed
                val label = (obj["label"] as? String).orEmpty().trim().ifBlank { "音乐文件夹" }.take(80)
                val id = (obj["id"] as? String).orEmpty().ifBlank { "root-$idx" }
                val count = ((obj["trackCount"] as? Number)?.toInt() ?: 0).coerceAtLeast(0)
                val updated = (obj["updatedAt"] as? Number)?.toLong() ?: 0L
                add(MusicFolderRoot(id = id, treeUri = uri, label = label, trackCount = count, updatedAt = updated))
            }
        }
    }.getOrDefault(emptyList())
}

fun encodeMusicFolderRoots(list: List<MusicFolderRoot>): String {
    val rows = list.map { r ->
        linkedMapOf<String, Any?>(
            "id" to r.id,
            "treeUri" to r.treeUri,
            "label" to r.label.take(80),
            "trackCount" to r.trackCount.coerceAtLeast(0),
            "updatedAt" to r.updatedAt,
        )
    }
    return MiniJson.encode(rows)
}

fun Snapshot.musicFolderRoots(): List<MusicFolderRoot> = parseMusicFolderRoots(option(MUSIC_FOLDERS_OPTION))

fun Snapshot.musicRhythmMode(): MusicRhythmMode = MusicRhythmMode.fromCode(option(MUSIC_RHYTHM_MODE_OPTION))

fun Snapshot.musicTrackOrder(): List<String> = parseTrackOrder(option(MUSIC_TRACK_ORDER_OPTION))

fun parseTrackOrder(raw: String): List<String> =
    raw.split('\n').map(String::trim).filter(String::isNotEmpty).distinct()

fun encodeTrackOrder(ids: List<String>): String =
    ids.map(String::trim).filter(String::isNotEmpty).distinct().joinToString("\n")

/** 将列表中单个元素从 fromIndex 移动到 toIndex。 */
fun <T> reorderListItem(list: List<T>, fromIndex: Int, toIndex: Int): List<T> {
    if (fromIndex !in list.indices || toIndex !in list.indices || fromIndex == toIndex) return list
    val mutable = list.toMutableList()
    val item = mutable.removeAt(fromIndex)
    mutable.add(toIndex, item)
    return mutable
}

/** 批量移动选中 ID（对齐 Windows 版 LocalPlaylistPage 批量上移/下移，并扩展置顶/置底）。 */
fun moveSelectedIdsInOrder(
    orderedIds: List<String>,
    selectedIds: Set<String>,
    direction: BatchMoveDirection,
): List<String> {
    if (orderedIds.size <= 1 || selectedIds.isEmpty()) return orderedIds
    val mutable = orderedIds.toMutableList()
    when (direction) {
        BatchMoveDirection.TOP -> {
            val picked = mutable.filter { it in selectedIds }
            val rest = mutable.filterNot { it in selectedIds }
            return picked + rest
        }
        BatchMoveDirection.BOTTOM -> {
            val picked = mutable.filter { it in selectedIds }
            val rest = mutable.filterNot { it in selectedIds }
            return rest + picked
        }
        BatchMoveDirection.UP -> {
            for (i in 1 until mutable.size) {
                if (mutable[i] in selectedIds && mutable[i - 1] !in selectedIds) {
                    val tmp = mutable[i - 1]
                    mutable[i - 1] = mutable[i]
                    mutable[i] = tmp
                }
            }
            return mutable
        }
        BatchMoveDirection.DOWN -> {
            for (i in (mutable.size - 2) downTo 0) {
                if (mutable[i] in selectedIds && mutable[i + 1] !in selectedIds) {
                    val tmp = mutable[i + 1]
                    mutable[i + 1] = mutable[i]
                    mutable[i] = tmp
                }
            }
            return mutable
        }
    }
}

/** 播放会话轻量持久化（对齐 Windows 版 playerSession.ts，重启后恢复队列与当前卡片但不自动出声）。 */
data class MusicPlaybackSession(
    val currentQueueEntryId: String = "",
    val repeatMode: MusicRepeatMode = MusicRepeatMode.LIST,
    val queueItems: List<PlayQueueItem> = emptyList(),
)

fun encodePlaybackSession(session: MusicPlaybackSession): String {
    if (session.queueItems.isEmpty()) return ""
    val capped = session.queueItems.take(200)
    return MiniJson.encodeObject(
        linkedMapOf(
            "current" to session.currentQueueEntryId,
            "repeat" to session.repeatMode.name,
            "items" to capped.map { it.toJsonMap() },
        ),
    )
}

fun parsePlaybackSession(raw: String): MusicPlaybackSession? {
    val trimmed = raw.trim()
    if (!trimmed.startsWith("{")) return null
    return runCatching {
        val obj = MiniJson.parseObject(trimmed)
        val current = (obj["current"] as? String).orEmpty()
        val repeat = MusicRepeatMode.entries.firstOrNull { it.name == (obj["repeat"] as? String) } ?: MusicRepeatMode.LIST
        val items = (obj["items"] as? List<*>)?.mapNotNull { row ->
            (row as? Map<*, *>)?.let { PlayQueueItem.fromJsonMap(it) }
        }.orEmpty()
        if (items.isEmpty()) null else MusicPlaybackSession(current, repeat, items)
    }.getOrNull()
}

fun Snapshot.trackLyricOffsetMs(trackId: String): Int =
    clampLyricOffsetMs(option("$MUSIC_LYRIC_OFFSET_PREFIX$trackId").toIntOrNull() ?: 0)

fun clampLyricOffsetMs(offsetMs: Int): Int =
    offsetMs.coerceIn(-MUSIC_LYRIC_OFFSET_LIMIT_MS, MUSIC_LYRIC_OFFSET_LIMIT_MS)

fun formatLyricOffsetLabel(offsetMs: Int): String {
    val clamped = clampLyricOffsetMs(offsetMs)
    if (clamped == 0) return "原时间"
    val seconds = String.format(Locale.ROOT, "%.1f", kotlin.math.abs(clamped) / 1000.0)
    return if (clamped < 0) "提前 $seconds 秒" else "延后 $seconds 秒"
}

/** 根据播放模式计算下一首曲目 ID；自然播完遇单曲循环会重复当前曲目。 */
fun nextTrackId(
    queueIds: List<String>,
    currentId: String,
    mode: MusicRepeatMode,
    userTriggered: Boolean,
    randomIndex: (Int) -> Int = { (0 until it).random() },
): String? {
    if (queueIds.isEmpty()) return null
    if (mode == MusicRepeatMode.SINGLE && !userTriggered && currentId in queueIds) return currentId
    if (mode == MusicRepeatMode.SHUFFLE && queueIds.size > 1) {
        val pool = queueIds.filter { it != currentId }.ifEmpty { queueIds }
        return pool[randomIndex(pool.size).coerceIn(pool.indices)]
    }
    val idx = queueIds.indexOf(currentId)
    return if (idx < 0) queueIds.first() else queueIds[(idx + 1) % queueIds.size]
}

/** 计算上一首曲目 ID（列表回绕）。 */
fun prevTrackId(queueIds: List<String>, currentId: String): String? {
    if (queueIds.isEmpty()) return null
    val idx = queueIds.indexOf(currentId)
    return if (idx < 0) queueIds.last() else queueIds[(idx - 1 + queueIds.size) % queueIds.size]
}

/** 将指定曲目插入到当前播放曲目的下一首位置（若队列中已存在先移至目标位置）。 */
fun insertTrackNextInQueue(queueIds: List<String>, currentId: String, targetId: String): List<String> {
    if (targetId.isBlank() || targetId == currentId) return queueIds
    val filtered = queueIds.filterNot { it == targetId }.toMutableList()
    val curIdx = filtered.indexOf(currentId)
    if (curIdx >= 0) filtered.add(curIdx + 1, targetId) else filtered.add(0, targetId)
    return filtered
}

/** 向当前队列末尾追加去重后的曲目列表。 */
fun appendTracksToQueue(queueIds: List<String>, additions: List<String>): List<String> {
    if (additions.isEmpty()) return queueIds
    val existing = queueIds.toHashSet()
    val toAdd = additions.filter { it.isNotBlank() && it !in existing }.distinct()
    return if (toAdd.isEmpty()) queueIds else queueIds + toAdd
}

/**
 * 一次性插歌插入：插在当前曲目（及前面已排队的一次性插歌）紧邻之后，
 * 允许与原队列已有歌曲并存而不破坏原队列顺序；播完或切走时自动清除。
 */
fun insertOneShotNextInQueue(
    queue: List<PlayQueueItem>,
    currentQueueEntryId: String,
    items: List<PlayQueueItem>,
): List<PlayQueueItem> {
    if (items.isEmpty()) return queue
    val stamped = items.map { item ->
        item.copy(
            oneShot = true,
            queueEntryId = if (item.queueEntryId.startsWith("oneshot-")) item.queueEntryId
            else "oneshot-${UUID.randomUUID().toString().take(8)}",
        )
    }
    val mutable = queue.toMutableList()
    val curIdx = mutable.indexOfFirst { it.queueEntryId == currentQueueEntryId }
    if (curIdx < 0) {
        mutable.addAll(0, stamped)
        return mutable
    }
    var insertAt = curIdx + 1
    while (insertAt < mutable.size && mutable[insertAt].oneShot) {
        insertAt++
    }
    mutable.addAll(insertAt, stamped)
    return mutable
}

/** 将队列中某一项移动到紧邻当前播放项的下一首（非一次性，常驻移动）。 */
fun moveQueueItemNext(
    queue: List<PlayQueueItem>,
    currentQueueEntryId: String,
    targetQueueEntryId: String,
): List<PlayQueueItem> {
    if (targetQueueEntryId == currentQueueEntryId) return queue
    val targetIdx = queue.indexOfFirst { it.queueEntryId == targetQueueEntryId }
    if (targetIdx < 0) return queue
    val mutable = queue.toMutableList()
    val item = mutable.removeAt(targetIdx)
    val curIdx = mutable.indexOfFirst { it.queueEntryId == currentQueueEntryId }
    val dest = if (curIdx >= 0) curIdx + 1 else 0
    mutable.add(dest.coerceIn(0, mutable.size), item)
    return mutable
}

/** 切歌/自然播完步进结果：自动清理已播完的一次性插歌条目。 */
data class QueueAdvanceResult(
    val nextQueue: List<PlayQueueItem>,
    val nextItem: PlayQueueItem?,
)

fun advanceQueueItem(
    queue: List<PlayQueueItem>,
    currentQueueEntryId: String,
    mode: MusicRepeatMode,
    forward: Boolean,
    userTriggered: Boolean,
    randomIndex: (Int) -> Int = { (0 until it).random() },
): QueueAdvanceResult {
    if (queue.isEmpty()) return QueueAdvanceResult(emptyList(), null)
    val curIdx = queue.indexOfFirst { it.queueEntryId == currentQueueEntryId }
    val current = queue.getOrNull(curIdx)

    // 单曲循环自然结束时，即便是一次性插歌也保留循环；若切歌或非单曲循环结束则清除一次性条目
    if (forward && mode == MusicRepeatMode.SINGLE && !userTriggered && current != null) {
        return QueueAdvanceResult(queue, current)
    }

    val working = if (current?.oneShot == true && curIdx >= 0) {
        queue.filterIndexed { index, _ -> index != curIdx }
    } else {
        queue
    }
    if (working.isEmpty()) return QueueAdvanceResult(emptyList(), null)

    if (!forward) {
        val prevIdx = when {
            curIdx < 0 -> working.lastIndex
            current?.oneShot == true -> (curIdx - 1 + working.size) % working.size
            else -> (curIdx - 1 + working.size) % working.size
        }
        return QueueAdvanceResult(working, working[prevIdx])
    }

    // 紧邻下一首若是「一次性插歌」，在随机模式下也优先按插播顺序先播！
    val immediateNextIdx = when {
        curIdx < 0 -> 0
        current?.oneShot == true -> curIdx.coerceAtMost(working.lastIndex)
        else -> (curIdx + 1) % working.size
    }
    if (curIdx >= 0 && working.getOrNull(immediateNextIdx)?.oneShot == true) {
        return QueueAdvanceResult(working, working[immediateNextIdx])
    }

    if (mode == MusicRepeatMode.SHUFFLE && working.size > 1) {
        val pool = working.filter { it.queueEntryId != currentQueueEntryId }.ifEmpty { working }
        return QueueAdvanceResult(working, pool[randomIndex(pool.size).coerceIn(pool.indices)])
    }

    val nextIdx = when {
        curIdx < 0 -> 0
        current?.oneShot == true -> if (curIdx < working.size) curIdx else 0
        else -> (curIdx + 1) % working.size
    }
    return QueueAdvanceResult(working, working[nextIdx])
}

/** 同目录模糊 LRC 匹配评分（1:1 对齐 Windows 版 lyrics.rs）。 */
fun scoreSiblingLyricName(audioStem: String, lyricStem: String, metadataTitle: String = ""): Int {
    fun norm(value: String): String = buildString {
        value.forEach { ch ->
            if (ch.isLetterOrDigit()) append(ch.lowercaseChar())
        }
    }

    fun pairScore(a: String, b: String): Int {
        if (a.equals(b, ignoreCase = true)) return 100
        val full = norm(a)
        val cand = norm(b)
        if (full.isEmpty() || cand.isEmpty()) return 0
        if (full == cand) return 90
        val aParts = a.split('-', '–', '—').map(::norm)
        val bParts = b.split('-', '–', '—').map(::norm)
        if (aParts.size == 2 && bParts.size == 2) {
            return if (aParts.none(String::isEmpty) && aParts[0] == bParts[1] && aParts[1] == bParts[0]) 88 else 0
        }
        val aTail = norm(a.substringAfterLast('-').substringAfterLast('–').substringAfterLast('—'))
        val bTail = norm(b.substringAfterLast('-').substringAfterLast('–').substringAfterLast('—'))
        val minTailLen = if (aTail.any { it in '\u4E00'..'\u9FFF' }) 2 else 3
        if (aTail.length < minTailLen) return 0
        if (aTail == bTail) return 80
        return 0
    }

    val stemRank = pairScore(audioStem, lyricStem)
    val titleRank = if (metadataTitle.isNotBlank()) {
        val base = pairScore(metadataTitle, lyricStem).coerceAtMost(85)
        val normTitle = norm(metadataTitle)
        val lyricParts = lyricStem.split('-', '–', '—').map(::norm)
        val minTitleLen = if (normTitle.any { it in '\u4E00'..'\u9FFF' }) 2 else 3
        if (normTitle.length >= minTitleLen && lyricParts.size == 2 && lyricParts.any { it == normTitle }) {
            maxOf(base, 80)
        } else {
            base
        }
    } else 0
    return maxOf(stemRank, titleRank)
}

/** M3U / M3U8 导出（对齐 Windows 版 playlists/m3u.rs）。 */
fun renderM3uPlaylist(
    playlist: LocalPlaylist,
    tracksById: Map<String, Entry>,
): String = buildString {
    append("#EXTM3U\n")
    append("#PLAYLIST:${playlist.name.replace("\n", " ").replace("\r", " ")}\n")
    playlist.resolvedEntries().forEach { ref ->
        if (ref.source == MusicTrackSource.LOCAL) {
            val entry = tracksById[ref.id] ?: return@forEach
            val meta = entry.trackMeta()
            val sec = (entry.amount / 1000L).coerceAtLeast(0L)
            val artist = entry.tag.ifBlank { "未知歌手" }
            val location = meta.fileName.ifBlank { "${entry.title}.${meta.format.ifBlank { "flac" }.lowercase(Locale.ROOT)}" }
            append("#EXTINF:$sec,$artist - ${entry.title}\n")
            append("$location\n")
        } else {
            val song = ref.snapshot ?: return@forEach
            val location = when (ref.source) {
                MusicTrackSource.NETEASE -> "https://music.163.com/#/song?id=${song.id}"
                MusicTrackSource.QQMUSIC -> "https://y.qq.com/n/ryqq/songDetail/${song.id}"
                MusicTrackSource.KUGOU -> {
                    if (song.id.startsWith("mix_")) {
                        val parts = song.id.removePrefix("mix_").split('_', limit = 2)
                        if (parts.size == 2) "https://www.kugou.com/song/#hash=${parts[1]}&album_audio_id=${parts[0]}"
                        else "https://www.kugou.com/mixsong/${song.id}.html"
                    } else {
                        "https://www.kugou.com/mixsong/${song.id}.html"
                    }
                }
                MusicTrackSource.LOCAL -> return@forEach
            }
            val sec = (song.durationMs / 1000L).coerceAtLeast(0L)
            append("#EXTINF:$sec,${song.artist} - ${song.title}\n")
            append("#WB-TRACK:${MiniJson.encodeObject(song.toJsonMap())}\n")
            append("$location\n")
        }
    }
}

data class ParsedM3uResult(
    val entries: List<PlaylistEntryRef>,
    val skippedCount: Int,
)

/** M3U / M3U8 导入解析（自动匹配三平台链接、#WB-TRACK 快照及本机曲库文件名/歌名）。 */
fun parseM3uPlaylist(
    text: String,
    localTracks: List<Entry>,
): ParsedM3uResult {
    val clean = text.removePrefix("\uFEFF")
    val byFileName = HashMap<String, Entry>()
    val byTitle = HashMap<String, Entry>()
    localTracks.forEach { entry ->
        val fn = entry.trackMeta().fileName.lowercase(Locale.ROOT)
        if (fn.isNotBlank()) byFileName.putIfAbsent(fn, entry)
        val titleKey = entry.title.trim().lowercase(Locale.ROOT)
        if (titleKey.isNotBlank()) byTitle.putIfAbsent(titleKey, entry)
    }

    val entries = ArrayList<PlaylistEntryRef>()
    val seenKeys = HashSet<String>()
    var skipped = 0
    var pendingSnapshot: OnlineMusicTrack? = null
    var pendingExtInfTitle = ""

    clean.lineSequence().forEach { rawLine ->
        val line = rawLine.trim()
        if (line.isEmpty()) return@forEach
        if (line.startsWith("#WB-TRACK:")) {
            val json = line.removePrefix("#WB-TRACK:").trim()
            pendingSnapshot = runCatching {
                OnlineMusicTrack.fromJsonMap(MiniJson.parseObject(json))
            }.getOrNull()
            return@forEach
        }
        if (line.startsWith("#EXTINF:")) {
            pendingExtInfTitle = line.substringAfter(',', "").trim()
            return@forEach
        }
        if (line.startsWith("#")) return@forEach

        val snap = pendingSnapshot
        val label = pendingExtInfTitle
        pendingSnapshot = null
        pendingExtInfTitle = ""

        val onlineRef = parseOnlineM3uUrl(line)
        if (onlineRef != null) {
            val (src, id) = onlineRef
            val track = snap?.takeIf { it.source == src && it.id == id } ?: OnlineMusicTrack(
                source = src,
                id = id,
                title = label.substringAfter(" - ", label).ifBlank { "在线歌曲" },
                artist = if (" - " in label) label.substringBefore(" - ").trim() else "",
            )
            val ref = PlaylistEntryRef(src, id, track)
            if (seenKeys.add(ref.compositeKey)) entries.add(ref)
            return@forEach
        }

        // 本地匹配：优先匹配完整文件名，再按去后缀名匹配曲库标题
        val fileName = line.substringAfterLast('/').substringAfterLast('\\').trim()
        val matched = byFileName[fileName.lowercase(Locale.ROOT)]
            ?: byTitle[stripAudioExtension(fileName).lowercase(Locale.ROOT)]
            ?: label.substringAfter(" - ", label).takeIf(String::isNotBlank)?.let { byTitle[it.lowercase(Locale.ROOT)] }
        if (matched != null) {
            val ref = PlaylistEntryRef(MusicTrackSource.LOCAL, matched.id)
            if (seenKeys.add(ref.compositeKey)) entries.add(ref)
        } else {
            skipped++
        }
    }
    return ParsedM3uResult(entries = entries, skippedCount = skipped)
}

private fun parseOnlineM3uUrl(line: String): Pair<MusicTrackSource, String>? {
    val trimmed = line.trim()
    Regex("^https?://music\\.163\\.com/(?:#/)?song\\?.*\\bid=(\\d{1,24})").find(trimmed)?.let {
        return MusicTrackSource.NETEASE to it.groupValues[1]
    }
    Regex("^https?://y\\.qq\\.com/n/ryqq/songDetail/([A-Za-z0-9]{1,64})").find(trimmed)?.let {
        return MusicTrackSource.QQMUSIC to it.groupValues[1]
    }
    Regex("^https?://www\\.kugou\\.com/mixsong/([A-Za-z0-9_]{1,96})\\.html").find(trimmed)?.let {
        return MusicTrackSource.KUGOU to it.groupValues[1]
    }
    if (trimmed.startsWith("https://www.kugou.com/song/#") || trimmed.startsWith("http://www.kugou.com/song/#")) {
        val frag = trimmed.substringAfter('#')
        val pairs = frag.split('&').mapNotNull { kv ->
            val p = kv.split('=', limit = 2)
            if (p.size == 2) p[0] to p[1] else null
        }.toMap()
        val hash = pairs["hash"].orEmpty()
        val aid = pairs["album_audio_id"].orEmpty()
        if (hash.length == 32 && aid.isNotEmpty() && aid.all(Char::isDigit)) {
            return MusicTrackSource.KUGOU to "mix_${aid}_${hash.uppercase(Locale.ROOT)}"
        }
    }
    return null
}

data class LyricLine(
    val timeMs: Int?,
    val text: String,
    val primary: String = text,
    val translation: String = "",
)

data class ParsedLyrics(val lines: List<LyricLine>, val synced: Boolean)

private val lrcStampPattern = Regex("\\[(\\d{1,3}):(\\d{2})(?:[.:](\\d{1,3}))?\\]")
private val lrcMetaPattern = Regex("^\\[(ti|ar|al|by|re|ve|length|offset):([^\\]]*)\\]$", RegexOption.IGNORE_CASE)

/** 拆分单行歌词的原文与翻译（支持 `原文 / 译文` 或换行双语）。 */
fun splitLyricTranslation(text: String): Pair<String, String> {
    val clean = text.trim()
    if (clean.contains('\n')) {
        val parts = clean.split('\n', limit = 2)
        val first = parts[0].trim()
        val second = parts.getOrNull(1).orEmpty().trim()
        if (first.isNotEmpty() && second.isNotEmpty()) return first to second
    }
    val slashSep = " / "
    val idx = clean.indexOf(slashSep)
    if (idx > 0 && idx + slashSep.length < clean.length) {
        val left = clean.substring(0, idx).trim()
        val right = clean.substring(idx + slashSep.length).trim()
        if (left.isNotEmpty() && right.isNotEmpty()) return left to right
    }
    return clean to ""
}

/**
 * 解析 LRC 同步歌词（支持单行多时间戳、[offset:ms]、同时间戳双语自动合并及用户手动校准偏移），
 * 无有效时间戳时回退为纯文本歌词。
 */
fun parseLyrics(raw: String, userOffsetMs: Int = 0): ParsedLyrics {
    val cleaned = raw.removePrefix("\uFEFF").trim()
    if (cleaned.isEmpty()) return ParsedLyrics(emptyList(), synced = false)

    var fileOffsetMs = 0
    val timed = ArrayList<Pair<Int, String>>()
    val plain = ArrayList<LyricLine>()

    cleaned.lineSequence().forEach { rawLine ->
        val line = rawLine.trim()
        if (line.isEmpty()) return@forEach

        val metaMatch = lrcMetaPattern.matchEntire(line)
        if (metaMatch != null) {
            if (metaMatch.groupValues[1].equals("offset", ignoreCase = true)) {
                metaMatch.groupValues[2].trim().toIntOrNull()?.let { fileOffsetMs = it }
            }
            return@forEach
        }

        val matches = lrcStampPattern.findAll(line).toList()
        if (matches.isNotEmpty()) {
            val lyricText = lrcStampPattern.replace(line, "").trim()
            if (lyricText.isNotEmpty()) {
                matches.forEach { m ->
                    val min = m.groupValues[1].toIntOrNull() ?: 0
                    val sec = m.groupValues[2].toIntOrNull() ?: 0
                    val frac = m.groupValues[3]
                    val ms = when (frac.length) {
                        0 -> 0
                        1 -> (frac.toIntOrNull() ?: 0) * 100
                        2 -> (frac.toIntOrNull() ?: 0) * 10
                        else -> frac.take(3).toIntOrNull() ?: 0
                    }
                    timed.add((min * 60_000 + sec * 1000 + ms) to lyricText)
                }
                val (p, tr) = splitLyricTranslation(lyricText)
                plain.add(LyricLine(null, lyricText, p, tr))
            }
        } else {
            val (p, tr) = splitLyricTranslation(line)
            plain.add(LyricLine(null, line, p, tr))
        }
    }

    if (timed.isNotEmpty()) {
        val totalOffset = fileOffsetMs + clampLyricOffsetMs(userOffsetMs)
        val sortedPairs = timed
            .map { (base, text) -> (base + totalOffset).coerceAtLeast(0) to text }
            .sortedBy { it.first }

        // 同时间戳（如网易云/QQ 常见的原文行+翻译行）自动聚合为单条双语 LyricLine
        val merged = ArrayList<LyricLine>(sortedPairs.size)
        for ((stamp, text) in sortedPairs) {
            val last = merged.lastOrNull()
            if (last != null && last.timeMs == stamp && last.translation.isEmpty() && last.primary != text) {
                merged[merged.lastIndex] = last.copy(
                    text = "${last.primary}\n$text",
                    translation = text,
                )
            } else {
                val (p, tr) = splitLyricTranslation(text)
                merged.add(LyricLine(stamp, text, p, tr))
            }
        }
        return ParsedLyrics(merged, synced = true)
    }
    return ParsedLyrics(plain, synced = false)
}

/** 定位当前播放时间对应的歌词行索引；非同步歌词或尚未到达首句时返回 -1。 */
fun activeLyricIndex(lyrics: ParsedLyrics, positionMs: Int): Int {
    if (!lyrics.synced || lyrics.lines.isEmpty()) return -1
    var active = -1
    for (i in lyrics.lines.indices) {
        val stamp = lyrics.lines[i].timeMs ?: continue
        if (stamp <= positionMs) active = i else break
    }
    return active
}

enum class MusicFilter(val label: String) {
    ALL("全部"),
    RECENT("最近播放"),
    FAVORITES("收藏"),
}

fun Entry.lastPlayedAt(): Long = reminder.toLongOrNull() ?: 0L

fun filterTracks(tracks: List<Entry>, filter: MusicFilter): List<Entry> = when (filter) {
    MusicFilter.ALL -> tracks.sortedByDescending { it.createdAt }
    MusicFilter.RECENT -> tracks.filter { it.lastPlayedAt() > 0L }.sortedByDescending { it.lastPlayedAt() }
    MusicFilter.FAVORITES -> tracks.filter { it.flag }.sortedByDescending { it.updatedAt }
}

/** 本地曲库多条件筛选、关键词搜索与中英文自然排序（默认手动序下新导入自动置顶且保留已调顺序）。 */
fun filterAndSortTracks(
    tracks: List<Entry>,
    filter: MusicFilter,
    query: String,
    sortMode: MusicSortMode,
    customOrder: List<String> = emptyList(),
    playCounts: Map<String, Int> = emptyMap(),
): List<Entry> {
    val base = filterTracks(tracks, filter)
    val q = query.trim().lowercase(Locale.ROOT)
    val searched = if (q.isEmpty()) base else base.filter { item ->
        val meta = item.trackMeta()
        item.title.lowercase(Locale.ROOT).contains(q) ||
            item.tag.lowercase(Locale.ROOT).contains(q) ||
            meta.album.lowercase(Locale.ROOT).contains(q) ||
            meta.genre.lowercase(Locale.ROOT).contains(q) ||
            meta.folderLabel.lowercase(Locale.ROOT).contains(q)
    }
    val collator = Collator.getInstance(Locale.CHINA).apply { strength = Collator.PRIMARY }
    return when (sortMode) {
        MusicSortMode.ADDED_DESC -> if (filter == MusicFilter.ALL) searched else searched.sortedByDescending { it.createdAt }
        MusicSortMode.ADDED_ASC -> searched.sortedBy { it.createdAt }
        MusicSortMode.CUSTOM -> {
            if (customOrder.isEmpty()) searched
            else {
                val rank = customOrder.withIndex().associate { (i, id) -> id to i }
                // 未记录在 customOrder 中的新导入曲目置顶（按 createdAt 降序），已有手动排序完整保留在下方
                searched.sortedWith(
                    compareBy<Entry> { rank[it.id] ?: Int.MIN_VALUE }
                        .thenByDescending { it.createdAt },
                )
            }
        }
        MusicSortMode.TITLE_ASC -> searched.sortedWith(
            Comparator { a, b ->
                val r = collator.compare(a.title.trim(), b.title.trim())
                if (r != 0) r else collator.compare(a.tag.trim(), b.tag.trim())
            },
        )
        MusicSortMode.TITLE_DESC -> searched.sortedWith(
            Comparator { a, b ->
                val r = collator.compare(b.title.trim(), a.title.trim())
                if (r != 0) r else collator.compare(b.tag.trim(), a.tag.trim())
            },
        )
        MusicSortMode.ARTIST_ASC -> searched.sortedWith(
            Comparator { a, b ->
                val aa = a.tag.trim().ifBlank { "\uFFFF" }
                val ab = b.tag.trim().ifBlank { "\uFFFF" }
                val r = collator.compare(aa, ab)
                if (r != 0) r else collator.compare(a.title.trim(), b.title.trim())
            },
        )
        MusicSortMode.PLAY_COUNT_DESC -> searched.sortedWith(
            compareByDescending<Entry> { playCounts["${MusicTrackSource.LOCAL.code}:${it.id}"] ?: 0 }
                .thenByDescending { it.lastPlayedAt() }
                .thenByDescending { it.createdAt },
        )
        MusicSortMode.PLAY_COUNT_ASC -> searched.sortedWith(
            compareBy<Entry> { playCounts["${MusicTrackSource.LOCAL.code}:${it.id}"] ?: 0 }
                .thenByDescending { it.createdAt },
        )
        MusicSortMode.RECENT_PLAYED -> searched.sortedWith(
            compareByDescending<Entry> { it.lastPlayedAt() }.thenByDescending { it.createdAt },
        )
    }
}

/** 格式化播放时间（小于 1 小时为 m:ss，否则 h:mm:ss）。 */
fun formatPlaytime(milliseconds: Int): String {
    val totalSeconds = milliseconds.coerceAtLeast(0) / 1000
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) {
        "$hours:${minutes.toString().padStart(2, '0')}:${seconds.toString().padStart(2, '0')}"
    } else {
        "$minutes:${seconds.toString().padStart(2, '0')}"
    }
}

private val audioExtensions = setOf("mp3", "wav", "flac", "m4a", "aac", "ogg", "opus", "wma")

fun isSupportedAudioFileName(fileName: String): Boolean {
    val dot = fileName.trim().lastIndexOf('.')
    if (dot <= 0) return false
    return fileName.trim().substring(dot + 1).lowercase(Locale.ROOT) in audioExtensions
}

fun stripAudioExtension(fileName: String): String {
    val trimmed = fileName.trim()
    val dot = trimmed.lastIndexOf('.')
    if (dot <= 0) return trimmed
    val ext = trimmed.substring(dot + 1).lowercase(Locale.ROOT)
    return if (ext in audioExtensions) trimmed.substring(0, dot) else trimmed
}
