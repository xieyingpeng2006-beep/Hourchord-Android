package com.hourchord.android

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 在线音源主页（第 7.7.4 & 7.7.5 节）：
 * - 网易云 / 酷狗 / QQ 音乐原色品牌彩色胶囊切换，按平台独立缓存搜索词与结果；
 * - 350ms 防抖检索 + 风控冷却友好提示；
 * - 支持歌手预览卡 -> 歌手主页、酷狗公开歌单 -> 歌单详情、单曲点播/一次性插播/加歌单/收藏。
 */
@Composable
internal fun OnlineMusicTabContent(
    selectedPlatform: MusicPlatform,
    onSelectPlatform: (MusicPlatform) -> Unit,
    accounts: Map<MusicPlatform, MusicAccountRecord>,
    playback: PlaybackStateSnapshot,
    onlineFavorites: Set<String>,
    rhythmMode: MusicRhythmMode,
    bottomPadding: Dp,
    onOpenAccounts: (MusicPlatform) -> Unit,
    onSearch: suspend (MusicPlatform, String) -> Result<OnlineSearchBundle>,
    onLoadArtist: suspend (OnlineArtist) -> Result<Pair<OnlineArtist, List<OnlineMusicTrack>>>,
    onPlayTracks: (List<OnlineMusicTrack>, OnlineMusicTrack) -> Unit,
    onInsertOneShot: (OnlineMusicTrack) -> Unit,
    onAppendToQueue: (OnlineMusicTrack) -> Unit,
    onAddToPlaylist: (OnlineMusicTrack) -> Unit,
    onOpenPlaylist: (OnlinePlaylist) -> Unit,
    onToggleOnlineFavorite: (OnlineMusicTrack) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val dark = LocalDark.current
    val scope = rememberCoroutineScope()

    val queries = remember { mutableStateMapOf<MusicPlatform, String>() }
    val results = remember { mutableStateMapOf<MusicPlatform, OnlineSearchBundle>() }
    val errors = remember { mutableStateMapOf<MusicPlatform, String>() }
    val loadingMap = remember { mutableStateMapOf<MusicPlatform, Boolean>() }
    var searchNonce by remember { mutableIntStateOf(0) }

    var activeArtist by remember { mutableStateOf<OnlineArtist?>(null) }
    var artistTracks by remember { mutableStateOf<List<OnlineMusicTrack>>(emptyList()) }
    var artistLoading by remember { mutableStateOf(false) }
    var artistError by remember { mutableStateOf<String?>(null) }

    val openArtist: (OnlineArtist) -> Unit = { artist ->
        activeArtist = artist
        artistTracks = emptyList()
        artistError = null
        artistLoading = true
        scope.launch {
            val res = onLoadArtist(artist)
            if (activeArtist !== artist) return@launch
            artistLoading = false
            res.onSuccess { (detail, songs) ->
                activeArtist = detail
                artistTracks = songs
            }.onFailure { err ->
                artistError = err.message ?: "无法加载歌手热门歌曲"
            }
        }
    }

    // 子页：歌手主页
    activeArtist?.let { artist ->
        BackHandler { activeArtist = null }
        OnlineArtistDetailScreen(
            artist = artist,
            tracks = artistTracks,
            loading = artistLoading,
            error = artistError,
            playback = playback,
            onlineFavorites = onlineFavorites,
            rhythmMode = rhythmMode,
            bottomPadding = bottomPadding,
            onBack = { activeArtist = null },
            onRetry = { openArtist(artist) },
            onPlayAll = { if (artistTracks.isNotEmpty()) onPlayTracks(artistTracks, artistTracks.first()) },
            onPlayTrack = { track -> onPlayTracks(artistTracks, track) },
            onInsertOneShot = onInsertOneShot,
            onAppendToQueue = onAppendToQueue,
            onAddToPlaylist = onAddToPlaylist,
            onToggleFavorite = onToggleOnlineFavorite,
        )
        return
    }

    val currentQuery = queries[selectedPlatform].orEmpty()
    val currentBundle = results[selectedPlatform]
    val currentError = errors[selectedPlatform]
    val isLoading = loadingMap[selectedPlatform] == true
    val account = accounts[selectedPlatform] ?: MusicAccountRecord(selectedPlatform)
    val palette = MusicBrandPalette.forPlatform(selectedPlatform)

    // 350ms 防抖搜索（支持显式重试与切换平台保持独立缓存）
    LaunchedEffect(selectedPlatform, currentQuery, searchNonce) {
        val kw = currentQuery.trim()
        if (kw.isEmpty()) {
            loadingMap[selectedPlatform] = false
            errors.remove(selectedPlatform)
            return@LaunchedEffect
        }
        delay(350L)
        loadingMap[selectedPlatform] = true
        errors.remove(selectedPlatform)
        try {
            val res = onSearch(selectedPlatform, kw)
            res.onSuccess { bundle ->
                results[selectedPlatform] = bundle
                errors.remove(selectedPlatform)
            }.onFailure { err ->
                if (err is CancellationException) throw err
                errors[selectedPlatform] = err.message ?: "搜索失败，请稍后重试"
            }
        } finally {
            loadingMap[selectedPlatform] = false
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = bottomPadding),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // 1) 三平台原色品牌彩色胶囊切换条
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                MusicPlatform.entries.forEach { pf ->
                    val pfPalette = MusicBrandPalette.forPlatform(pf)
                    val active = pf == selectedPlatform
                    val pfAcc = accounts[pf]
                    val pillBg = rememberAnimatedBrandColor(
                        target = if (active) pfPalette.softBg(dark) else colors.surface,
                        label = "平台胶囊背景",
                    )
                    val pillBorder = rememberAnimatedBrandColor(
                        target = if (active) pfPalette.primary else colors.outlineVariant,
                        label = "平台胶囊边框",
                    )
                    val pillTextColor = rememberAnimatedBrandColor(
                        target = if (active) pfPalette.text(dark) else colors.onSurface,
                        label = "平台胶囊文字",
                    )
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(14.dp))
                            .clickable(role = Role.Tab) { onSelectPlatform(pf) },
                        shape = RoundedCornerShape(14.dp),
                        color = pillBg,
                        border = BorderStroke(
                            width = if (active) 1.5.dp else 1.dp,
                            color = pillBorder,
                        ),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            MusicPlatformIcon(platform = pf, size = 18.dp)
                            Spacer(Modifier.width(5.dp))
                            Text(
                                text = pf.shortLabel,
                                fontSize = 12.sp,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                color = pillTextColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (pfAcc?.state == MusicAccountState.VERIFIED) {
                                Spacer(Modifier.width(4.dp))
                                Box(
                                    Modifier
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(Color(0xFF28C76F)),
                                )
                            }
                        }
                    }
                }
            }
        }

        // 2) 当前平台账号状态条（一键打开「连接你的音乐世界」）
        item {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = palette.softBg(dark),
                border = BorderStroke(1.dp, palette.border(dark)),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .clickable { onOpenAccounts(selectedPlatform) },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    MusicPlatformIcon(selectedPlatform, size = 24.dp)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = when {
                                    account.state == MusicAccountState.VERIFIED -> "${selectedPlatform.shortLabel}已连接"
                                    account.state == MusicAccountState.EXPIRED -> "${selectedPlatform.shortLabel}会话已过期"
                                    account.configured -> "${selectedPlatform.shortLabel} · ${account.state.label}"
                                    else -> "连接${selectedPlatform.label}账号"
                                },
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.text(dark),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (account.configured) {
                                MusicMembershipBadge(if (account.state == MusicAccountState.VERIFIED) account.membership else MusicMembership.UNKNOWN)
                            }
                        }
                        Text(
                            text = when {
                                account.state == MusicAccountState.VERIFIED -> "可查看个人歌单，播放范围以平台账号权限为准"
                                account.state == MusicAccountState.EXPIRED -> "点击重新登录或扫描桌面端二维码续期"
                                else -> "可搜索公开曲目，连接账号后可查看个人歌单"
                            },
                            fontSize = 11.sp,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        text = if (account.state == MusicAccountState.VERIFIED) "管理" else "去登录",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.text(dark),
                    )
                }
            }
        }

        // 3) 350ms 防抖搜索栏
        item {
            OutlinedTextField(
                value = currentQuery,
                onValueChange = { value ->
                    val next = value.take(80)
                    if (next.trim() != currentQuery.trim()) {
                        results.remove(selectedPlatform)
                        errors.remove(selectedPlatform)
                    }
                    queries[selectedPlatform] = next
                },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = {
                    Text(
                        "搜索${selectedPlatform.shortLabel}歌曲、歌手或歌单…",
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                leadingIcon = { Icon(AppIcons.Search, null, Modifier.size(18.dp), tint = palette.text(dark)) },
                trailingIcon = {
                    if (isLoading) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = palette.primary)
                    } else if (currentQuery.isNotEmpty()) {
                        ActionIcon(onClick = {
                            queries[selectedPlatform] = ""
                            results.remove(selectedPlatform)
                            errors.remove(selectedPlatform)
                        }) {
                            Icon(AppIcons.Close, "清空搜索", Modifier.size(16.dp))
                        }
                    }
                },
                shape = RoundedCornerShape(14.dp),
            )
        }

        // 4) 错误或风控提示
        if (currentError != null) {
            item {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = colors.errorContainer.copy(alpha = 0.6f),
                    border = BorderStroke(1.dp, colors.error.copy(alpha = 0.35f)),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(currentError, fontSize = 12.sp, color = colors.onErrorContainer, lineHeight = 18.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TonalButton(onClick = { searchNonce++ }) { Text("重新搜索", fontSize = 12.sp) }
                            OutlineButton(onClick = { onOpenAccounts(selectedPlatform) }) { Text("账号与登录", fontSize = 12.sp) }
                        }
                    }
                }
            }
        }

        // 5) 空搜索引导态
        if (currentQuery.isBlank()) {
            item {
                val quickKeywords = listOf("周杰伦", "陈奕迅", "林俊杰", "纯音乐", "轻音乐", "钢琴")
                Panel {
                    Text("在${selectedPlatform.label}探索音乐", fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    Muted("支持单曲在线播、一次性插歌、加入跨平台综合歌单，以及浏览歌手主页与在线歌单。", small = true)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(quickKeywords) { kw ->
                            PromptChip(
                                onClick = { queries[selectedPlatform] = kw },
                                label = { Text(kw, fontSize = 12.sp) },
                            )
                        }
                    }
                }
            }
        } else if (currentBundle != null) {
            // 平台公告/降级提示
            if (currentBundle.notice.isNotBlank()) {
                item {
                    Surface(
                        shape = ContinuousRoundedShape(12.dp),
                        color = colors.surfaceVariant.copy(alpha = 0.7f),
                    ) {
                        Text(
                            text = currentBundle.notice,
                            fontSize = 11.sp,
                            color = colors.onSurfaceVariant,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                        )
                    }
                }
            }

            // 歌手预览卡
            if (currentBundle.artists.isNotEmpty()) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("歌手", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = colors.onSurfaceVariant)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            items(currentBundle.artists.take(8), key = { "${it.source.code}:${it.id}" }) { artist ->
                                OnlineArtistPreviewCard(
                                    artist = artist,
                                    onClick = { openArtist(artist) },
                                )
                            }
                        }
                    }
                }
            }

            // 酷狗公开歌单
            if (currentBundle.playlists.isNotEmpty()) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("公开歌单", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = colors.onSurfaceVariant)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            items(currentBundle.playlists.take(10), key = { "${it.source.code}:${it.id}" }) { pl ->
                                OnlinePlaylistPreviewCard(
                                    playlist = pl,
                                    onClick = { onOpenPlaylist(pl) },
                                )
                            }
                        }
                    }
                }
            }

            // 单曲列表
            if (currentBundle.songs.isEmpty() && !isLoading) {
                item {
                    Empty(
                        AppIcons.Search,
                        "未找到匹配曲目",
                        "换个关键词，或切换上方其他平台再搜一次。",
                    )
                }
            } else if (currentBundle.songs.isNotEmpty()) {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            "单曲（${currentBundle.songs.size}）",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = colors.onSurfaceVariant,
                        )
                        LinkButton(
                            onClick = { onPlayTracks(currentBundle.songs, currentBundle.songs.first()) },
                            contentPadding = PaddingValues(horizontal = 6.dp),
                        ) {
                            Icon(AppIcons.PlayArrow, null, Modifier.size(15.dp), tint = palette.text(dark))
                            Spacer(Modifier.width(3.dp))
                            Text("播放全部", fontSize = 12.sp, color = palette.text(dark))
                        }
                    }
                }
                items(currentBundle.songs, key = { it.compositeKey }) { track ->
                    val current = playback.source == track.source && playback.trackId == track.id
                    OnlineTrackRowCard(
                        track = track,
                        isCurrent = current,
                        isPlaying = current && playback.isPlaying,
                        isFavorite = track.compositeKey in onlineFavorites,
                        onPlay = { onPlayTracks(currentBundle.songs, track) },
                        onInsertOneShot = { onInsertOneShot(track) },
                        onAppendToQueue = { onAppendToQueue(track) },
                        onAddToPlaylist = { onAddToPlaylist(track) },
                        onToggleFavorite = { onToggleOnlineFavorite(track) },
                    )
                }
            }
        }
    }
}

@Composable
private fun OnlineArtistPreviewCard(
    artist: OnlineArtist,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val dark = LocalDark.current
    val palette = MusicBrandPalette.forPlatform(artist.source)
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = colors.surface,
        border = BorderStroke(1.dp, palette.border(dark)),
        modifier = Modifier.width(180.dp),
    ) {
        Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            TrackCoverImage(
                coverUrl = artist.avatarUrl,
                accentArgb = palette.primary.value.toLong(),
                iconSize = 20.dp,
                decodePx = 160,
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .border(1.5.dp, palette.border(dark), CircleShape),
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = artist.name,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val meta = buildList {
                    artist.songCount?.takeIf { it > 0L }?.let { add("${it}首") }
                    artist.fansCount?.takeIf { it > 0L }?.let { add("${formatCountCompact(it)}粉") }
                }.joinToString(" · ").ifBlank { "查看歌手主页" }
                Text(meta, fontSize = 11.sp, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun OnlinePlaylistPreviewCard(
    playlist: OnlinePlaylist,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val dark = LocalDark.current
    val palette = MusicBrandPalette.forPlatform(playlist.source)
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.outlineVariant),
        modifier = Modifier.width(142.dp),
    ) {
        Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            TrackCoverImage(
                coverUrl = playlist.coverUrl,
                accentArgb = palette.primary.value.toLong(),
                iconSize = 26.dp,
                decodePx = 220,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(110.dp)
                    .clip(RoundedCornerShape(11.dp)),
            )
            Text(
                text = playlist.name,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.onSurface,
                maxLines = 2,
                lineHeight = 16.sp,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "${playlist.trackCount} 首" + (playlist.creator.takeIf(String::isNotBlank)?.let { " · $it" } ?: ""),
                fontSize = 10.sp,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** 单曲在线列表项：44dp 圆角在线封面 + VIP 描边小标 + 在播品牌左竖条 + 收藏与快捷菜单。 */
@Composable
internal fun OnlineTrackRowCard(
    track: OnlineMusicTrack,
    isCurrent: Boolean,
    isPlaying: Boolean,
    isFavorite: Boolean,
    onPlay: () -> Unit,
    onInsertOneShot: () -> Unit,
    onAppendToQueue: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onToggleFavorite: () -> Unit,
    showSourceTag: Boolean = false,
    playlistRow: Boolean = false,
    selected: Boolean? = null,
    onLongClick: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val dark = LocalDark.current
    val palette = MusicBrandPalette.forSource(track.source)
    var menuOpen by remember { mutableStateOf(false) }

    val subtitle = listOfNotNull(
        track.artist.ifBlank { track.source.label },
        track.album.ifBlank { null },
        track.durationMs.takeIf { it > 0L }?.let { formatPlaytime(it.toInt()) },
    ).joinToString(" · ")

    val rowBg = rememberAnimatedBrandColor(
        target = when {
            isCurrent -> palette.selectedBg(dark, colors.surface)
            selected == true -> palette.checkedBg(dark, colors.surface)
            else -> colors.surface
        },
        label = "在线曲目背景",
    )
    val rowBorder = rememberAnimatedBrandColor(
        target = when {
            isCurrent -> palette.selectedBorder(dark)
            selected == true -> palette.border(dark)
            else -> colors.outlineVariant
        },
        label = "在线曲目边框",
    )

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = rowBg,
        border = BorderStroke(
            width = if (isCurrent || selected == true) 1.3.dp else 1.dp,
            color = rowBorder,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .actionFeedback(
                    label = if (selected == null) "播放 ${track.title}" else "选择 ${track.title}",
                    longLabel = if (onLongClick != null) "进入批量编辑" else null,
                    longClick = onLongClick,
                    action = onPlay,
                )
                .musicCurrentStripe(
                    active = selected == null && isCurrent,
                    color = palette.primary,
                    barHeight = if (playlistRow) 32.dp else 34.dp,
                )
                .padding(start = if (selected != null) 4.dp else 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (playlistRow) 6.dp else 10.dp),
        ) {
            if (selected != null) {
                Checkbox(
                    checked = selected,
                    onCheckedChange = { onPlay() },
                    colors = CheckboxDefaults.colors(checkedColor = palette.primary),
                )
            }
            TrackCoverImage(
                coverUrl = track.coverUrl,
                fallbackCoverUrls = track.coverFallbackUrls,
                accentArgb = palette.primary.value.toLong(),
                iconSize = 18.dp,
                decodePx = 128,
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(10.dp)),
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    if (isCurrent) {
                        Icon(AppIcons.AudioLines, null, Modifier.size(14.dp), tint = palette.text(dark))
                    }
                    Text(
                        text = track.title,
                        fontSize = 14.sp,
                        fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.SemiBold,
                        color = if (isCurrent) palette.text(dark) else colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (!playlistRow && (track.fee == 1 || track.fee == 4)) {
                        MusicVipTrackPill()
                    }
                    if (showSourceTag) {
                        MusicSourceTag(track.source)
                    }
                }
                if (playlistRow) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            track.artist.ifBlank { "未知歌手" },
                            fontSize = 12.sp,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (track.fee == 1 || track.fee == 4) MusicVipTrackPill()
                    }
                } else {
                    Text(
                        text = if (isCurrent && isPlaying) "正在播放 · $subtitle" else subtitle,
                        fontSize = 11.sp,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (selected == null) {
                if (playlistRow) {
                    ActionIcon(onClick = onPlay, modifier = Modifier.size(40.dp)) {
                        Icon(
                            AppIcons.PlayArrow,
                            "播放歌曲",
                            Modifier.size(19.dp),
                            tint = if (isCurrent) palette.text(dark) else colors.onSurfaceVariant,
                        )
                    }
                }
                ActionIcon(onClick = onToggleFavorite, modifier = Modifier.size(if (playlistRow) 40.dp else 34.dp)) {
                    Icon(
                        if (isFavorite) AppIcons.Favorite else AppIcons.FavoriteBorder,
                        if (isFavorite) "取消收藏" else "收藏",
                        Modifier.size(17.dp),
                        tint = if (isFavorite) favoriteHeartColor(track.source, dark) else colors.onSurfaceVariant,
                    )
                }
                Box {
                    ActionIcon(onClick = { menuOpen = true }, modifier = Modifier.size(if (playlistRow) 40.dp else 34.dp)) {
                        Icon(AppIcons.MoreVert, "更多歌曲操作", Modifier.size(18.dp), tint = colors.onSurfaceVariant)
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text("下一首插播") },
                            leadingIcon = { Icon(AppIcons.SkipNext, null, Modifier.size(17.dp)) },
                            onClick = { menuOpen = false; onInsertOneShot() },
                        )
                        DropdownMenuItem(
                            text = { Text("加入播放队列") },
                            leadingIcon = { Icon(AppIcons.Checklist, null, Modifier.size(17.dp)) },
                            onClick = { menuOpen = false; onAppendToQueue() },
                        )
                        DropdownMenuItem(
                            text = { Text("添加到自建/综合歌单") },
                            leadingIcon = { Icon(AppIcons.Add, null, Modifier.size(17.dp)) },
                            onClick = { menuOpen = false; onAddToPlaylist() },
                        )
                    }
                }
            }
        }
    }
}

/** 歌手主页（品牌柔光 Hero + 圆形头像 + 统计 + 可展开简介 + 热门歌曲）。 */
@Composable
internal fun OnlineArtistDetailScreen(
    artist: OnlineArtist,
    tracks: List<OnlineMusicTrack>,
    loading: Boolean,
    error: String?,
    playback: PlaybackStateSnapshot,
    onlineFavorites: Set<String>,
    rhythmMode: MusicRhythmMode,
    bottomPadding: Dp,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onPlayAll: () -> Unit,
    onPlayTrack: (OnlineMusicTrack) -> Unit,
    onInsertOneShot: (OnlineMusicTrack) -> Unit,
    onAppendToQueue: (OnlineMusicTrack) -> Unit,
    onAddToPlaylist: (OnlineMusicTrack) -> Unit,
    onToggleFavorite: (OnlineMusicTrack) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val dark = LocalDark.current
    val palette = MusicBrandPalette.forPlatform(artist.source)
    var briefExpanded by rememberSaveable(artist.id) { mutableStateOf(false) }

    Box(Modifier.fillMaxSize()) {
        MusicRhythmBackdrop(
            mode = rhythmMode,
            playing = playback.isPlaying && playback.error == null,
            accentArgb = palette.primary.value.toLong(),
            secondaryAccentArgb = palette.loginGradEnd.value.toLong(),
            coverUrl = artist.avatarUrl,
            modifier = Modifier.fillMaxSize(),
        )
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = bottomPadding),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlineButton(onClick = onBack, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
                        Icon(AppIcons.ArrowBack, null, Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("返回搜索", fontSize = 12.sp)
                    }
                    Spacer(Modifier.weight(1f))
                    MusicPlatformBadge(artist.source)
                }
            }
            item {
                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = appearanceSurface(colors.surface, if (dark) 0.86f else 0.92f),
                    border = BorderStroke(1.dp, palette.border(dark)),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            TrackCoverImage(
                                coverUrl = artist.avatarUrl,
                                accentArgb = palette.primary.value.toLong(),
                                iconSize = 28.dp,
                                decodePx = 256,
                                modifier = Modifier
                                    .size(72.dp)
                                    .clip(CircleShape)
                                    .border(2.dp, palette.primary.copy(alpha = 0.65f), CircleShape),
                            )
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(artist.name, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = colors.onSurface)
                                val stats = buildList {
                                    artist.fansCount?.takeIf { it > 0L }?.let { add("${formatCountCompact(it)} 粉丝") }
                                    artist.songCount?.takeIf { it > 0L }?.let { add("$it 首单曲") }
                                    artist.albumCount?.takeIf { it > 0L }?.let { add("$it 张专辑") }
                                }.joinToString(" · ")
                                if (stats.isNotBlank()) {
                                    Text(stats, fontSize = 12.sp, color = palette.text(dark), fontWeight = FontWeight.Medium)
                                }
                            }
                        }
                        if (artist.brief.isNotBlank()) {
                            Text(
                                text = artist.brief,
                                fontSize = 12.sp,
                                lineHeight = 18.sp,
                                color = colors.onSurfaceVariant,
                                maxLines = if (briefExpanded) Int.MAX_VALUE else 3,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.clickable { briefExpanded = !briefExpanded },
                            )
                        }
                        if (tracks.isNotEmpty()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(palette.loginBrush())
                                    .clickable(onClick = onPlayAll)
                                    .padding(vertical = 10.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Icon(AppIcons.PlayArrow, null, Modifier.size(18.dp), tint = Color.White)
                                    Text("播放热门歌曲（${tracks.size} 首）", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Color.White)
                                }
                            }
                        }
                    }
                }
            }

            if (loading) {
                item {
                    Box(Modifier.fillMaxWidth().padding(vertical = 28.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = palette.primary)
                    }
                }
            } else if (error != null) {
                item {
                    Panel {
                        Text(error, color = colors.error, fontSize = 13.sp)
                        TonalButton(onClick = onRetry) { Text("重试加载") }
                    }
                }
            } else {
                items(tracks, key = { it.compositeKey }) { track ->
                    val current = playback.source == track.source && playback.trackId == track.id
                    OnlineTrackRowCard(
                        track = track,
                        isCurrent = current,
                        isPlaying = current && playback.isPlaying,
                        isFavorite = track.compositeKey in onlineFavorites,
                        onPlay = { onPlayTrack(track) },
                        onInsertOneShot = { onInsertOneShot(track) },
                        onAppendToQueue = { onAppendToQueue(track) },
                        onAddToPlaylist = { onAddToPlaylist(track) },
                        onToggleFavorite = { onToggleFavorite(track) },
                    )
                }
            }
        }
    }
}

/** 在线歌单详情页（全屏沉浸 + 顶部/底部柔和渐隐 + 左上角悬浮圆形返回键 + 酷狗式排序弹窗）。 */
@Composable
internal fun OnlinePlaylistDetailScreen(
    playlist: OnlinePlaylist,
    detail: OnlinePlaylistDetail?,
    loading: Boolean,
    error: String?,
    playback: PlaybackStateSnapshot,
    onlineFavorites: Set<String>,
    playCounts: Map<String, Int>,
    rhythmMode: MusicRhythmMode,
    bottomPadding: Dp,
    bottomFadeHeight: Dp,
    bottomSafe: Dp,
    batchMode: Boolean,
    onEditModeChange: (Boolean) -> Unit,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onPlayTracks: (List<OnlineMusicTrack>, OnlineMusicTrack) -> Unit,
    onAddAllToCombined: (OnlinePlaylistDetail) -> Unit,
    onSaveCombined: (OnlinePlaylistDetail) -> Unit,
    onInsertOneShot: (OnlineMusicTrack) -> Unit,
    onAppendToQueue: (List<OnlineMusicTrack>) -> Unit,
    onAddToPlaylist: (List<OnlineMusicTrack>) -> Unit,
    onToggleFavorite: (OnlineMusicTrack) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val dark = LocalDark.current
    val palette = MusicBrandPalette.forPlatform(playlist.source)
    val statusTopDp = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val topHeaderHeight = statusTopDp + 58.dp

    var sortModeCode by rememberSaveable(playlist.source.code, playlist.id) { mutableStateOf(PlaylistSortMode.MANUAL.code) }
    val sortMode = PlaylistSortMode.fromCode(sortModeCode)
    var sortSheetOpen by remember { mutableStateOf(false) }

    val songs = remember(detail?.songs, sortMode, playCounts) {
        sortPlaylistItems(
            items = detail?.songs.orEmpty(),
            sortMode = sortMode,
            readOnlyOnline = true,
            keyOf = { it.compositeKey },
            titleOf = { it.title },
            artistOf = { it.artist },
            addedAtOf = { 0L },
            playCounts = playCounts,
        )
    }

    val trackKeys = remember(songs) { songs.map { it.compositeKey } }
    val listState = rememberMusicEditingListState(batchMode, trackKeys)
    val showTopFade by remember(listState) { derivedStateOf { listState.canScrollBackward } }
    val showBottomFade by remember(listState) { derivedStateOf { listState.canScrollForward } }
    var selectedKeys by remember(playlist.source, playlist.id) { mutableStateOf(setOf<String>()) }
    val finishEditing = {
        selectedKeys = emptySet()
        onEditModeChange(false)
    }
    BackHandler(enabled = batchMode, onBack = finishEditing)

    Box(Modifier.fillMaxSize().clipToBounds()) {
        MusicRhythmBackdrop(
            mode = rhythmMode,
            playing = playback.isPlaying && playback.error == null,
            accentArgb = palette.primary.value.toLong(),
            secondaryAccentArgb = palette.loginGradEnd.value.toLong(),
            coverUrl = playlist.coverUrl,
            modifier = Modifier.fillMaxSize(),
        )
        Column(Modifier.fillMaxSize()) {
            if (batchMode) {
                Surface(color = colors.surface) { Column { DetailBar(title = playlist.name, back = finishEditing) } }
                MusicBatchSelection(
                    selectedCount = trackKeys.count { it in selectedKeys },
                    total = songs.size,
                    onToggleAll = {
                        selectedKeys = if (trackKeys.all { it in selectedKeys }) emptySet() else trackKeys.toSet()
                    },
                    onDone = finishEditing,
                )
            }
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxWidth().weight(1f)
                    .playlistScrollEdgeFade(
                        showTop = !batchMode && showTopFade,
                        showBottom = !batchMode && showBottomFade,
                        topFadeHeight = topHeaderHeight + 18.dp,
                        bottomFadeHeight = bottomFadeHeight,
                    ),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = if (batchMode) 8.dp else topHeaderHeight + 4.dp,
                    bottom = if (batchMode) MusicListEndGap else bottomPadding,
                ),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (!batchMode) {
                    item(key = "online-playlist-header") {
                        Surface(
                            shape = RoundedCornerShape(22.dp),
                            color = appearanceSurface(colors.surface, if (dark) 0.86f else 0.92f),
                            border = BorderStroke(1.dp, palette.border(dark)),
                        ) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                                ) {
                                    TrackCoverImage(
                                        coverUrl = playlist.coverUrl,
                                        fallbackCoverUrls = remember(detail) {
                                            detail?.songs.orEmpty().asSequence().map { it.coverUrl }
                                                .filter(String::isNotBlank).distinct().take(3).toList()
                                        },
                                        accentArgb = palette.primary.value.toLong(),
                                        iconSize = 28.dp,
                                        decodePx = 256,
                                        modifier = Modifier
                                            .size(76.dp)
                                            .clip(RoundedCornerShape(14.dp)),
                                    )
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(
                                            playlist.name,
                                            fontSize = 18.sp,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        val sub = buildList {
                                            if (playlist.creator.isNotBlank()) add(playlist.creator)
                                            val cnt = if (playlist.trackCount > 0L) playlist.trackCount else songs.size.toLong()
                                            add("$cnt 首")
                                            playlist.playCount?.takeIf { it > 0L }?.let { add("${formatCountCompact(it)} 播放") }
                                        }.joinToString(" · ")
                                        Muted(sub, small = true)
                                        MusicPlatformBadge(playlist.source)
                                    }
                                    var playlistMenuOpen by remember { mutableStateOf(false) }
                                    Box {
                                        ActionIcon(onClick = { playlistMenuOpen = true }, enabled = songs.isNotEmpty()) {
                                            Icon(AppIcons.MoreVert, "歌单操作")
                                        }
                                        DropdownMenu(expanded = playlistMenuOpen, onDismissRequest = { playlistMenuOpen = false }) {
                                            DropdownMenuItem(
                                                text = { Text("排序方式") },
                                                leadingIcon = { Icon(AppIcons.ArrowUpDown, null, Modifier.size(17.dp)) },
                                                onClick = {
                                                    playlistMenuOpen = false
                                                    sortSheetOpen = true
                                                },
                                            )
                                            DropdownMenuItem(
                                                text = { Text("存为新综合歌单") },
                                                leadingIcon = { Icon(AppIcons.Add, null, Modifier.size(17.dp)) },
                                                onClick = {
                                                    playlistMenuOpen = false
                                                    detail?.let { onSaveCombined(it.copy(songs = songs)) }
                                                },
                                            )
                                        }
                                    }
                                }
                                if (detail != null && detail.notice.isNotBlank()) {
                                    Text(detail.notice, fontSize = 11.sp, color = palette.text(dark))
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(RoundedCornerShape(14.dp))
                                            .background(if (songs.isNotEmpty()) palette.loginBrush() else Brush.horizontalGradient(listOf(colors.surfaceVariant, colors.surfaceVariant)))
                                            .clickable(enabled = songs.isNotEmpty()) { songs.firstOrNull()?.let { onPlayTracks(songs, it) } }
                                            .padding(vertical = 10.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Icon(AppIcons.PlayArrow, null, Modifier.size(16.dp), tint = if (songs.isNotEmpty()) Color.White else colors.onSurfaceVariant)
                                            Text("播放全部", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = if (songs.isNotEmpty()) Color.White else colors.onSurfaceVariant)
                                        }
                                    }
                                    OutlineButton(
                                        onClick = { detail?.let { onAddAllToCombined(it.copy(songs = songs)) } },
                                        enabled = songs.isNotEmpty(),
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Icon(AppIcons.Add, null, Modifier.size(15.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("加入现有歌单", fontSize = 12.sp, maxLines = 1)
                                    }
                                }
                            }
                        }
                    }

                    if (songs.isNotEmpty()) {
                        item(key = "online-playlist-toolbar") {
                            PlaylistQuickActionToolbar(
                                songCount = songs.size,
                                sortMode = sortMode,
                                readOnlyOnline = true,
                                showAddButton = false,
                                showBatchButton = true,
                                onAdd = {},
                                onOpenSort = { sortSheetOpen = true },
                                onEnterBatch = { onEditModeChange(true) },
                            )
                        }
                    }

                }

                if (loading) {
                    item {
                        Box(Modifier.fillMaxWidth().padding(vertical = 28.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(color = palette.primary)
                        }
                    }
                } else if (error != null) {
                    item {
                        Panel {
                            Text(error, color = colors.error, fontSize = 13.sp)
                            TonalButton(onClick = onRetry) { Text("重试加载") }
                        }
                    }
                } else if (songs.isEmpty()) {
                    item { Empty(AppIcons.MusicNote, "歌单暂无可显示的曲目", "该在线歌单目前为空或需登录后查看完整内容。") }
                } else {
                    items(songs, key = { it.compositeKey }) { track ->
                        val current = playback.source == track.source && playback.trackId == track.id
                        OnlineTrackRowCard(
                            track = track,
                            isCurrent = current,
                            isPlaying = current && playback.isPlaying,
                            isFavorite = track.compositeKey in onlineFavorites,
                            onPlay = {
                                if (!batchMode) onPlayTracks(songs, track)
                                else selectedKeys = if (track.compositeKey in selectedKeys) selectedKeys - track.compositeKey else selectedKeys + track.compositeKey
                            },
                            onInsertOneShot = { onInsertOneShot(track) },
                            onAppendToQueue = { onAppendToQueue(listOf(track)) },
                            onAddToPlaylist = { onAddToPlaylist(listOf(track)) },
                            onToggleFavorite = { onToggleFavorite(track) },
                            playlistRow = true,
                            selected = if (batchMode) track.compositeKey in selectedKeys else null,
                            onLongClick = if (!batchMode) ({ onEditModeChange(true) }) else null,
                        )
                    }
                }
            }

            if (batchMode) {
                val picked = songs.filter { it.compositeKey in selectedKeys }
                MusicBatchDock(
                    bottomSafe = bottomSafe,
                    hasSelection = picked.isNotEmpty(),
                    actions = listOf(
                        MusicBatchAction("加入队列", AppIcons.Checklist) {
                            onAppendToQueue(picked)
                            finishEditing()
                        },
                        MusicBatchAction("加歌单", AppIcons.Add) { onAddToPlaylist(picked) },
                        MusicBatchAction("播放", AppIcons.PlayArrow) {
                            picked.firstOrNull()?.let { onPlayTracks(picked, it) }
                            finishEditing()
                        },
                    ),
                    moreActions = emptyList(),
                )
            }
        }
        if (!batchMode) PlaylistFloatingOverlayHeader(onBack = onBack)
    }

    if (sortSheetOpen) {
        PlaylistSortBottomSheet(
            currentMode = sortMode,
            readOnlyOnline = true,
            showEditManualButton = false,
            onSelect = { mode ->
                sortModeCode = mode.code
                sortSheetOpen = false
            },
            onEditManual = null,
            onDismiss = { sortSheetOpen = false },
        )
    }
}

internal fun formatCountCompact(n: Long): String = when {
    n >= 100_000_000L -> String.format(java.util.Locale.ROOT, "%.1f亿", n / 100_000_000.0)
    n >= 10_000L -> String.format(java.util.Locale.ROOT, "%.1f万", n / 10_000.0)
    else -> n.toString()
}
