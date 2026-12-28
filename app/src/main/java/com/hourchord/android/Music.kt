package com.hourchord.android

import android.animation.ValueAnimator
import android.content.ClipData
import android.content.ClipboardManager
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun MusicScreen(snapshot: Snapshot, model: WorkbenchModel, nav: NavController, initialPanel: String = "") {
    val context = LocalContext.current
    val resolver = context.contentResolver
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    val dark = LocalDark.current
    val bottomSafe = WindowInsets.navigationBars.only(WindowInsetsSides.Bottom)
        .union(WindowInsets.mandatorySystemGestures.only(WindowInsetsSides.Bottom))
        .asPaddingValues()
        .calculateBottomPadding()

    val tracks = snapshot[Kind.TRACK]
    val tracksById = remember(tracks) { tracks.associateBy { it.id } }
    val playlists = remember(snapshot.options) { snapshot.localPlaylists() }
    val combinedFavorites = remember(snapshot.options, tracks) { snapshot.combinedFavorites() }
    val folderRoots = remember(snapshot.options) { snapshot.musicFolderRoots() }
    val customOrder = remember(snapshot.options) { snapshot.musicTrackOrder() }
    val sortMode = remember(snapshot.options) { snapshot.musicLibrarySortMode() }
    val playCounts = remember(snapshot.options) { snapshot.musicPlayCounts() }
    val rhythmMode = remember(snapshot.options) { snapshot.musicRhythmMode() }
    val onlineFavorites = remember(snapshot.options) { snapshot.onlineFavoriteKeys() }
    val musicAccounts = remember(snapshot.options) { snapshot.allMusicAccounts() }
    val hasPairedDesktop = remember(snapshot.syncDevices) { snapshot.syncDevices.any { it.isActive } }
    val busyPlatform by model.musicBusyPlatform.collectAsStateWithLifecycle()
    val playbackState = MusicPlayerController.state.collectAsStateWithLifecycle()
    val playback by playbackState

    var sourceTabName by rememberSaveable { mutableStateOf(MusicSourceTab.LOCAL.name) }
    val sourceTab = MusicSourceTab.entries.firstOrNull { it.name == sourceTabName } ?: MusicSourceTab.LOCAL
    var playlistScopeName by rememberSaveable { mutableStateOf(MusicPlaylistScope.LOCAL.name) }
    val playlistScope = MusicPlaylistScope.entries.firstOrNull { it.name == playlistScopeName } ?: MusicPlaylistScope.LOCAL
    var onlinePlatformCode by rememberSaveable { mutableStateOf(MusicPlatform.NETEASE.code) }
    val onlinePlatform = MusicPlatform.fromCode(onlinePlatformCode) ?: MusicPlatform.NETEASE

    var filter by rememberSaveable { mutableStateOf(MusicFilter.ALL) }
    var query by rememberSaveable { mutableStateOf("") }
    var foldersExpanded by rememberSaveable { mutableStateOf(false) }

    var batchMode by rememberSaveable { mutableStateOf(false) }
    var selectedTrackIds by remember { mutableStateOf(setOf<String>()) }
    var confirmingBatchDelete by remember { mutableStateOf(false) }

    var openPlaylistId by rememberSaveable { mutableStateOf<String?>(null) }
    var editingPlaylistKey by rememberSaveable { mutableStateOf<String?>(null) }
    val accountSessions = musicAccounts.mapValues { it.value.revision to it.value.needsLogin }
    var openOnlinePlaylist by remember(accountSessions) { mutableStateOf<OnlinePlaylist?>(null) }
    var openOnlinePlaylistDetail by remember(accountSessions) { mutableStateOf<OnlinePlaylistDetail?>(null) }
    var openOnlinePlaylistLoading by remember(accountSessions) { mutableStateOf(false) }
    var openOnlinePlaylistError by remember(accountSessions) { mutableStateOf<String?>(null) }
    var renderedLocalPlaylist by remember { mutableStateOf<LocalPlaylist?>(null) }
    var renderedOnlinePlaylist by remember(accountSessions) { mutableStateOf<OnlinePlaylist?>(null) }

    // 三平台个人歌单缓存
    val userPlaylistsCache = remember(accountSessions) { mutableStateMapOf<MusicPlatform, List<OnlinePlaylist>>() }
    val userPlaylistsLoading = remember(accountSessions) { mutableStateMapOf<MusicPlatform, Boolean>() }
    val userPlaylistsError = remember(accountSessions) { mutableStateMapOf<MusicPlatform, String>() }

    var fullPlayerOpen by rememberSaveable { mutableStateOf(initialPanel == "player") }
    var queueSheetOpen by rememberSaveable { mutableStateOf(false) }
    var importMenuOpen by remember { mutableStateOf(false) }

    // 在线账号与三合一登录弹窗状态
    var accountSheetPlatform by remember { mutableStateOf<MusicPlatform?>(null) }
    var webLoginPlatform by remember { mutableStateOf<MusicPlatform?>(null) }
    var webLoginAttempt by remember { mutableIntStateOf(0) }
    var neteaseQrLoginOpen by remember { mutableStateOf(false) }
    var desktopQrScannerOpen by remember { mutableStateOf(false) }

    var importingStatus by remember { mutableStateOf<String?>(null) }
    var deletingTrack by remember { mutableStateOf<Entry?>(null) }
    var editingMetaTrack by remember { mutableStateOf<Entry?>(null) }
    var coverTargetTrackId by rememberSaveable { mutableStateOf<String?>(null) }
    var replacingTrackId by rememberSaveable { mutableStateOf<String?>(null) }
    var lyricsTargetTrackId by rememberSaveable { mutableStateOf<String?>(null) }
    var editingLyricsTrackId by rememberSaveable { mutableStateOf<String?>(null) }
    var onlineLyricsTrackId by rememberSaveable { mutableStateOf<String?>(null) }
    var refreshingTrackId by remember { mutableStateOf<String?>(null) }
    val attemptedTagReads = remember { mutableSetOf<Pair<String, String>>() }
    var addToPlaylistEntries by remember { mutableStateOf<List<PlaylistEntryRef>?>(null) }
    var creatingPlaylistCombined by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var renamingPlaylist by remember { mutableStateOf<LocalPlaylist?>(null) }
    var deletingPlaylist by remember { mutableStateOf<LocalPlaylist?>(null) }
    var pickingTracksForPlaylist by remember { mutableStateOf<LocalPlaylist?>(null) }
    var exportingM3uPlaylist by remember { mutableStateOf<LocalPlaylist?>(null) }

    LaunchedEffect(tracks, onlineFavorites) {
        MusicPlayerController.syncQueue(context, tracks, onlineFavorites)
        val validIds = tracks.mapTo(hashSetOf()) { it.id }
        selectedTrackIds = selectedTrackIds.filterTo(linkedSetOf()) { it in validIds }
        if (playback.trackId.isEmpty()) fullPlayerOpen = false
    }

    val visibleTracks = remember(tracks, filter, query, sortMode, customOrder, playCounts) {
        filterAndSortTracks(tracks, filter, query, sortMode, customOrder, playCounts)
    }
    val manualLibraryOrderIds = remember(tracks, customOrder) {
        filterAndSortTracks(tracks, MusicFilter.ALL, "", MusicSortMode.CUSTOM, customOrder).map { it.id }
    }
    val activeTrack = remember(tracksById, playback.trackId, playback.source) {
        if (playback.source == MusicTrackSource.LOCAL) tracksById[playback.trackId] else null
    }
    LaunchedEffect(fullPlayerOpen, activeTrack?.id, activeTrack?.body) {
        val track = activeTrack ?: return@LaunchedEffect
        if (!fullPlayerOpen || !attemptedTagReads.add(track.id to track.body)) return@LaunchedEffect
        val meta = track.trackMeta()
        if (snapshot.option("lyrics.${track.id}").isNotBlank() && meta.sampleRateHz > 0 &&
            meta.fileName.isNotBlank() && meta.album.isNotBlank() && track.tag.isNotBlank()
        ) {
            return@LaunchedEffect
        }
        refreshingTrackId = track.id
        model.rescanTracksMetadata(listOf(track.id), fillMissingOnly = true, onDone = { _, _ ->
            if (refreshingTrackId == track.id) refreshingTrackId = null
        }).join()
    }
    val currentPlaylist = remember(playlists, combinedFavorites, openPlaylistId) {
        if (openPlaylistId == COMBINED_FAVORITES_ID) combinedFavorites
        else playlists.firstOrNull { it.id == openPlaylistId }
    }
    if (currentPlaylist != null) renderedLocalPlaylist = currentPlaylist
    if (openOnlinePlaylist != null) renderedOnlinePlaylist = openOnlinePlaylist

    val loadUserPlaylists: (MusicPlatform) -> Unit = { pf ->
        scope.launch {
            userPlaylistsLoading[pf] = true
            userPlaylistsError.remove(pf)
            val res = model.loadOnlineUserPlaylists(pf)
            userPlaylistsLoading[pf] = false
            res.onSuccess { list -> userPlaylistsCache[pf] = list }
                .onFailure { err -> userPlaylistsError[pf] = err.message ?: "无法加载${pf.label}歌单" }
        }
    }

    val openUserOnlinePlaylist: (OnlinePlaylist) -> Unit = { pl ->
        openOnlinePlaylist = pl
        openOnlinePlaylistDetail = null
        openOnlinePlaylistError = null
        openOnlinePlaylistLoading = true
        scope.launch {
            val res = model.loadOnlinePlaylistDetail(pl)
            if (openOnlinePlaylist != pl) return@launch
            openOnlinePlaylistLoading = false
            res.onSuccess { detail -> openOnlinePlaylistDetail = detail }
                .onFailure { err -> openOnlinePlaylistError = err.message ?: "无法加载在线歌单详情" }
        }
    }

    // 切到五源个人歌单里的在线平台时自动拉取一次
    LaunchedEffect(sourceTab, playlistScope, musicAccounts) {
        if (sourceTab == MusicSourceTab.PLAYLISTS) {
            val pf = when (playlistScope) {
                MusicPlaylistScope.NETEASE -> MusicPlatform.NETEASE
                MusicPlaylistScope.KUGOU -> MusicPlatform.KUGOU
                MusicPlaylistScope.QQMUSIC -> MusicPlatform.QQMUSIC
                else -> null
            }
            val acc = pf?.let { musicAccounts[it] }
            if (pf != null && acc?.needsLogin == false) {
                if (pf == MusicPlatform.QQMUSIC && acc.state == MusicAccountState.VERIFIED &&
                    acc.nickname.isBlank() && acc.accountHint.isBlank()
                ) {
                    model.verifyMusicAccount(pf, silent = true)
                }
                if (userPlaylistsCache[pf] == null && userPlaylistsLoading[pf] != true) {
                    loadUserPlaylists(pf)
                }
            }
        }
    }

    if ((openPlaylistId != null || openOnlinePlaylist != null) && !fullPlayerOpen) {
        BackHandler {
            if (openOnlinePlaylist != null) openOnlinePlaylist = null
            else openPlaylistId = null
        }
    }

    // 单曲重选替换器
    val singleRelinkLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val targetId = replacingTrackId
        replacingTrackId = null
        if (uri != null && targetId != null) scope.launch {
            importingStatus = "正在读取音频文件…"
            val extracted = withContext(Dispatchers.IO) { extractAudioMeta(context, uri) }
            importingStatus = null
            extracted.onSuccess { meta ->
                model.importTrack(
                    uri = meta.uri,
                    title = meta.title,
                    artist = meta.artist,
                    durationMs = meta.durationMs,
                    replaceTrackId = targetId,
                    album = meta.album,
                    albumArtist = meta.albumArtist,
                    year = meta.year,
                    genre = meta.genre,
                    format = meta.format,
                    bitrateKbps = meta.bitrateKbps,
                    sampleRateHz = meta.sampleRateHz,
                    fileName = meta.fileName,
                    fileSizeBytes = meta.fileSizeBytes,
                    coverFile = meta.coverFile,
                    accentArgb = meta.accentArgb,
                    secondaryAccentArgb = meta.secondaryAccentArgb,
                    autoLyrics = meta.autoLyrics,
                ) { saved ->
                    if (saved != null) {
                        val queue = (listOf(saved.id) + tracks.map { it.id }).distinct()
                        MusicPlayerController.playTrack(context, saved.id, queue, tracksById + (saved.id to saved))
                    }
                }
            }.onFailure { err ->
                model.notify(err.message ?: "无法读取该音频文件，请尝试其他文件。")
            }
        }
    }

    // 手动更换专辑封面选择器
    val pickCoverLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val targetId = coverTargetTrackId
        coverTargetTrackId = null
        if (uri != null && targetId != null) {
            model.updateTrackCover(targetId, uri)
        }
    }

    // 多选音频导入器（双引擎标签 + 内嵌歌词）
    val multiAudioLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            importingStatus = "正在深度解析 ${uris.size} 首音频…"
            var failed = 0
            val extracted = withContext(Dispatchers.IO) {
                uris.mapIndexedNotNull { idx, uri ->
                    importingStatus = "正在解析标签与内嵌歌词（${idx + 1}/${uris.size}）…"
                    extractAudioMeta(context, uri).getOrElse {
                        failed++
                        null
                    }
                }
            }
            importingStatus = null
            if (extracted.isEmpty()) {
                model.notify("所选音频文件均无法读取，请检查文件格式。")
                return@launch
            }
            val embeddedLrcCount = extracted.count { it.autoLyrics.isNotBlank() }
            model.importTracksBatch(extracted) { summary ->
                val summaryText = buildString {
                    append("导入完成：新增 ${summary.added} 首")
                    if (summary.updated > 0) append("，更新 ${summary.updated} 首")
                    if (summary.duplicates > 0) append("，重复 ${summary.duplicates} 首")
                    if (embeddedLrcCount > 0) append("，提取 $embeddedLrcCount 份内嵌歌词")
                    if (failed > 0) append("，无法读取 $failed 个")
                }
                model.notify(summaryText)
                if (playback.trackId.isEmpty() && summary.firstTrack != null) {
                    val queue = (listOf(summary.firstTrack.id) + tracks.map { it.id }).distinct()
                    MusicPlayerController.playTrack(context, summary.firstTrack.id, queue, tracksById + (summary.firstTrack.id to summary.firstTrack))
                }
            }
        }
    }

    // 文件夹递归扫描与导入（双引擎标签 + 内嵌/模糊 .lrc + 伴生封面）
    val runFolderScan: (Uri) -> Unit = { treeUri ->
        scope.launch {
            importingStatus = "正在扫描音乐文件夹…"
            val scan = withContext(Dispatchers.IO) {
                scanAudioFolderTree(context, treeUri, recursive = true) { count ->
                    importingStatus = "正在扫描并解析标签：已发现 $count 首…"
                }
            }
            importingStatus = null
            scan.onSuccess { res ->
                if (res.items.isEmpty()) {
                    model.notify("文件夹「${res.folderLabel}」内未发现支持的音频文件。")
                    return@onSuccess
                }
                model.importTracksBatch(
                    items = res.items,
                    folderTreeUri = res.treeUri,
                    folderLabel = res.folderLabel,
                ) { summary ->
                    val lrcMatched = res.items.count { it.autoLyrics.isNotBlank() }
                    val msg = buildString {
                        append("「${res.folderLabel}」导入完成：新增 ${summary.added} 首")
                        if (summary.updated > 0) append("，更新 ${summary.updated} 首")
                        if (summary.duplicates > 0) append("，重复 ${summary.duplicates} 首")
                        if (lrcMatched > 0) append("，匹配/提取 $lrcMatched 份歌词")
                        if (res.skippedCount > 0) append("，跳过 ${res.skippedCount} 个非音频文件")
                    }
                    model.notify(msg)
                }
            }.onFailure { err ->
                model.notify("无法扫描该文件夹：${err.message ?: "请检查读取权限"}")
            }
        }
    }

    val folderLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { treeUri ->
        if (treeUri != null) runFolderScan(treeUri)
    }

    val lrcImporter = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val targetId = lyricsTargetTrackId ?: playback.trackId
        lyricsTargetTrackId = null
        if (uri != null && targetId.isNotEmpty()) scope.launch {
            val loaded = withContext(Dispatchers.IO) { readLyricsFromUri(resolver, uri) }
            loaded.onSuccess { text -> model.saveTrackLyrics(targetId, text) }
                .onFailure { err -> model.notify(err.message ?: "未能读取歌词文件") }
        }
    }

    val m3uImporter = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) model.importM3uPlaylist(uri)
    }

    val m3uExporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("audio/x-mpegurl")) { uri ->
        val pl = exportingM3uPlaylist
        exportingM3uPlaylist = null
        if (uri != null && pl != null) model.exportPlaylistM3u(pl, uri)
    }

    val runRescanMetadata: (List<String>) -> Unit = { ids ->
        importingStatus = "正在重新解析音频标签与内嵌歌词…"
        model.rescanTracksMetadata(
            trackIds = ids,
            onProgress = { msg -> importingStatus = msg },
            onDone = { updated, lrcCount ->
                importingStatus = null
                val suffix = if (lrcCount > 0) "，关联 $lrcCount 份歌词" else ""
                model.notify(if (updated > 0) "已重新读取 $updated 首歌曲信息$suffix" else "未能读取到可更新的音频文件")
            },
        )
    }

    val hasMiniBar = playback.trackId.isNotEmpty() && LocalAppearance.current.keepMiniPlayer
    val miniBarBottomMargin = 10.dp
    var miniBarHeightPx by remember { mutableIntStateOf(0) }
    val miniBarHeight = with(LocalDensity.current) { miniBarHeightPx.toDp() }
    val miniBarSpace = if (hasMiniBar) maxOf(miniBarHeight, 88.dp) + miniBarBottomMargin else 0.dp
    val listBottomPadding = bottomSafe + miniBarSpace + MusicListEndGap
    val playlistBottomFadeHeight = bottomSafe + (if (hasMiniBar) 56.dp else MusicListEndGap)
    val localPlaylistDetailOpen = currentPlaylist != null && openOnlinePlaylist == null
    val onlinePlaylistDetailOpen = openOnlinePlaylist != null
    val playlistDetailOpen = localPlaylistDetailOpen || onlinePlaylistDetailOpen
    val libraryEditing = sourceTab == MusicSourceTab.LOCAL && batchMode && !playlistDetailOpen
    val activePlaylistKey = when {
        onlinePlaylistDetailOpen -> openOnlinePlaylist?.let { "online:${it.source.code}:${it.id}" }
        localPlaylistDetailOpen -> currentPlaylist?.let { "local:${it.id}" }
        else -> null
    }
    val playlistEditing = activePlaylistKey != null && editingPlaylistKey == activePlaylistKey
    LaunchedEffect(activePlaylistKey) {
        if (editingPlaylistKey != activePlaylistKey) editingPlaylistKey = null
    }
    val animateTransitions = ValueAnimator.areAnimatorsEnabled()
    val verifiedPlatforms = remember(musicAccounts) {
        MusicPlatform.entries.filter { musicAccounts[it]?.state == MusicAccountState.VERIFIED }
    }

    Box(Modifier.fillMaxSize()) {
        if (!playlistDetailOpen && !fullPlayerOpen) WallpaperLayer(WallpaperTarget.MUSIC, Modifier.matchParentSize())
        val librarySemantics = if (fullPlayerOpen || playlistDetailOpen) Modifier.clearAndSetSemantics {} else Modifier
        Column(Modifier.fillMaxSize().then(librarySemantics)) {
            if (libraryEditing) {
                DetailBar(title = "本地曲库", back = {
                    batchMode = false
                    selectedTrackIds = emptySet()
                })
            } else {
                DetailBar(
                    title = "音乐",
                    back = { nav.popBackStack() },
                    trailing = {
                        // 音乐账号快捷状态入口（带已连接平台品牌小圆点）
                        Surface(
                            onClick = { accountSheetPlatform = onlinePlatform },
                            shape = RoundedCornerShape(999.dp),
                            color = if (verifiedPlatforms.isNotEmpty()) colors.primaryContainer.copy(alpha = 0.65f) else colors.surfaceVariant.copy(alpha = 0.7f),
                            border = BorderStroke(1.dp, colors.outlineVariant),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                if (verifiedPlatforms.isNotEmpty()) {
                                    verifiedPlatforms.forEach { pf ->
                                        Box(
                                            Modifier
                                                .size(7.dp)
                                                .clip(CircleShape)
                                                .background(MusicBrandPalette.forPlatform(pf).primary),
                                        )
                                    }
                                } else {
                                    Icon(AppIcons.PersonOutline, null, Modifier.size(14.dp), tint = colors.onSurfaceVariant)
                                }
                                Text(
                                    text = if (verifiedPlatforms.isNotEmpty()) "账号(${verifiedPlatforms.size})" else "账号",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.onSurface,
                                )
                            }
                        }
                        if (!hasMiniBar && playback.trackId.isNotEmpty()) {
                            ActionIcon(onClick = { fullPlayerOpen = true }, modifier = Modifier.size(40.dp)) {
                                Icon(AppIcons.MusicNote, "打开播放页")
                            }
                        }
                        if (playback.trackId.isNotEmpty() || playback.queueItems.isNotEmpty()) {
                            ActionIcon(onClick = { queueSheetOpen = true }) {
                                Icon(AppIcons.Checklist, "播放队列")
                            }
                        }
                        Box {
                            ActionIcon(onClick = { importMenuOpen = true }, enabled = importingStatus == null) {
                                Icon(AppIcons.Add, "更多音乐工具")
                            }
                            DropdownMenu(expanded = importMenuOpen, onDismissRequest = { importMenuOpen = false }) {
                                DropdownMenuItem(
                                    text = { Text("导入歌曲（支持多选）") },
                                    leadingIcon = { Icon(AppIcons.AudioFile, null, Modifier.size(18.dp)) },
                                    onClick = {
                                        importMenuOpen = false
                                        multiAudioLauncher.launch(arrayOf("audio/*"))
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("导入音乐文件夹（含子目录）") },
                                    leadingIcon = { Icon(AppIcons.FolderOpen, null, Modifier.size(18.dp)) },
                                    onClick = {
                                        importMenuOpen = false
                                        folderLauncher.launch(null)
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("导入 M3U 歌单文件") },
                                    leadingIcon = { Icon(AppIcons.FileUpload, null, Modifier.size(18.dp)) },
                                    onClick = {
                                        importMenuOpen = false
                                        m3uImporter.launch(arrayOf("audio/x-mpegurl", "application/vnd.apple.mpegurl", "text/*", "application/octet-stream"))
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("新建本地歌单") },
                                    leadingIcon = { Icon(AppIcons.MusicNote, null, Modifier.size(18.dp)) },
                                    onClick = {
                                        importMenuOpen = false
                                        creatingPlaylistCombined = false
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("新建综合歌单（跨平台+本地）") },
                                    leadingIcon = { Icon(AppIcons.AutoAwesome, null, Modifier.size(18.dp)) },
                                    onClick = {
                                        importMenuOpen = false
                                        creatingPlaylistCombined = true
                                    },
                                )
                                if (tracks.isNotEmpty()) {
                                    HorizontalDivider(color = colors.outlineVariant)
                                    DropdownMenuItem(
                                        text = { Text("全部重新读取标签与内嵌歌词") },
                                        leadingIcon = { Icon(AppIcons.Refresh, null, Modifier.size(18.dp)) },
                                        onClick = {
                                            importMenuOpen = false
                                            runRescanMetadata(emptyList())
                                        },
                                    )
                                }
                                HorizontalDivider(color = colors.outlineVariant)
                                MusicRhythmMenuItems(rhythmMode) { selected ->
                                    importMenuOpen = false
                                    model.saveMusicRhythmMode(selected)
                                }
                            }
                        }
                    },
                )

                // 顶部音源/空间分段栏（本地曲库 / 我的歌单 / 在线音源）
                HcSegmentedControl(
                    labels = MusicSourceTab.entries.map { it.label },
                    selected = sourceTab.label,
                    onSelect = { chosen ->
                        val tab = MusicSourceTab.entries.first { it.label == chosen }
                        sourceTabName = tab.name
                        if (tab != MusicSourceTab.LOCAL) {
                            batchMode = false
                            selectedTrackIds = emptySet()
                        }
                        if (tab != MusicSourceTab.PLAYLISTS) {
                            openPlaylistId = null
                            openOnlinePlaylist = null
                        }
                    },
                    modifier = Modifier.padding(horizontal = PageGutter, vertical = 8.dp),
                )

                // 导入 / 解析进度提示条
                importingStatus?.let { status ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp)
                            .clip(ContinuousRoundedShape(12.dp))
                            .background(colors.primaryContainer.copy(alpha = 0.65f))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Text(status, fontSize = 12.sp, color = colors.onPrimaryContainer, fontWeight = FontWeight.Medium)
                    }
                }

            }

            when (sourceTab) {
                MusicSourceTab.LOCAL -> {
                    val canDragInBatch = filter == MusicFilter.ALL && query.isBlank() && sortMode == MusicSortMode.CUSTOM && batchMode
                    LocalLibraryTabContent(
                        tracks = tracks,
                        visibleTracks = visibleTracks,
                        folderRoots = folderRoots,
                        playback = playback,
                        snapshot = snapshot,
                        filter = filter,
                        sortMode = sortMode,
                        canDragInBatch = canDragInBatch,
                        query = query,
                        foldersExpanded = foldersExpanded,
                        batchMode = batchMode,
                        selectedTrackIds = selectedTrackIds,
                        busy = importingStatus != null,
                        bottomPadding = listBottomPadding,
                        bottomSafe = bottomSafe,
                        onChangeFilter = { filter = it },
                        onSelectSortMode = { next ->
                            model.saveMusicLibrarySortMode(next)
                        },
                        onEnterManualEdit = {
                            if (sortMode != MusicSortMode.CUSTOM) {
                                model.saveMusicLibrarySortMode(MusicSortMode.CUSTOM)
                            }
                            if (customOrder.isEmpty() && manualLibraryOrderIds.isNotEmpty()) {
                                model.saveTrackOrder(manualLibraryOrderIds)
                            }
                            batchMode = true
                            selectedTrackIds = emptySet()
                        },
                        onSaveCustomOrder = { orderedIds -> model.saveTrackOrder(orderedIds) },
                        onMoveSingleTrack = { trackId, dir ->
                            val switchNotice = sortMode != MusicSortMode.CUSTOM
                            val baseIds = if (switchNotice) manualLibraryOrderIds else visibleTracks.map { it.id }
                            if (switchNotice) {
                                model.saveMusicLibrarySortMode(MusicSortMode.CUSTOM)
                            }
                            model.moveTracksOrder(baseIds, setOf(trackId), dir)
                            if (switchNotice) {
                                model.notify("已切回默认手动排序并置顶")
                            }
                        },
                        onChangeQuery = { query = it.take(80) },
                        onToggleFoldersExpanded = { foldersExpanded = !foldersExpanded },
                        onImportFiles = { multiAudioLauncher.launch(arrayOf("audio/*")) },
                        onImportFolder = { folderLauncher.launch(null) },
                        onRescanFolder = { root -> runFolderScan(root.treeUri.toUri()) },
                        onRemoveFolderRoot = { root -> model.removeMusicFolderRoot(root.id) },
                        onToggleBatch = {
                            batchMode = !batchMode
                            selectedTrackIds = emptySet()
                        },
                        onToggleSelectTrack = { id ->
                            selectedTrackIds = if (id in selectedTrackIds) selectedTrackIds - id else selectedTrackIds + id
                        },
                        onToggleSelectAllVisible = {
                            val visIds = visibleTracks.map { it.id }
                            selectedTrackIds = if (visIds.isNotEmpty() && visIds.all { it in selectedTrackIds }) {
                                selectedTrackIds - visIds.toSet()
                            } else {
                                selectedTrackIds + visIds
                            }
                        },
                        onBatchMove = { dir ->
                            val currentIds = visibleTracks.map { it.id }
                            if (sortMode != MusicSortMode.CUSTOM) {
                                model.saveMusicLibrarySortMode(MusicSortMode.CUSTOM)
                            }
                            model.moveTracksOrder(currentIds, selectedTrackIds, dir)
                        },
                        onBatchPlay = {
                            val picked = visibleTracks.filter { it.id in selectedTrackIds }
                            if (picked.isNotEmpty()) {
                                val items = picked.map { PlayQueueItem.fromLocalEntry(it) }
                                MusicPlayerController.playQueue(context, items, items.first().queueEntryId)
                                batchMode = false
                                selectedTrackIds = emptySet()
                            }
                        },
                        onBatchInsertOneShot = {
                            val picked = visibleTracks.filter { it.id in selectedTrackIds }
                            if (picked.isNotEmpty()) {
                                MusicPlayerController.insertOneShotNext(
                                    context,
                                    picked.map { PlayQueueItem.fromLocalEntry(it, oneShot = true) },
                                )
                                model.notify("已一次性插播 ${picked.size} 首歌曲（播完自动出队）")
                                batchMode = false
                                selectedTrackIds = emptySet()
                            }
                        },
                        onBatchAddToPlaylist = {
                            val picked = visibleTracks.filter { it.id in selectedTrackIds }
                            if (picked.isNotEmpty()) {
                                addToPlaylistEntries = picked.map { PlaylistEntryRef(MusicTrackSource.LOCAL, it.id) }
                            }
                        },
                        onBatchAppendQueue = {
                            val picked = visibleTracks.filter { it.id in selectedTrackIds }
                            if (picked.isNotEmpty()) {
                                MusicPlayerController.appendItemsToQueue(
                                    context,
                                    picked.map { PlayQueueItem.fromLocalEntry(it) },
                                )
                                model.notify("已将 ${picked.size} 首加入播放队列")
                                batchMode = false
                                selectedTrackIds = emptySet()
                            }
                        },
                        onBatchRescan = {
                            val pickedIds = selectedTrackIds.toList()
                            batchMode = false
                            selectedTrackIds = emptySet()
                            runRescanMetadata(pickedIds)
                        },
                        onBatchDelete = { confirmingBatchDelete = true },
                        onPlayTrack = { track ->
                            val items = visibleTracks.map { PlayQueueItem.fromLocalEntry(it) }
                            MusicPlayerController.playQueue(context, items, track.id)
                        },
                        onToggleFavorite = { model.toggleFavoriteTrack(it.id) },
                        onInsertOneShot = { track ->
                            MusicPlayerController.insertOneShotNext(
                                context,
                                listOf(PlayQueueItem.fromLocalEntry(track, oneShot = true)),
                            )
                            model.notify("已一次性插播：${track.title}（播完自动出队）")
                        },
                        onPlayNext = { track ->
                            MusicPlayerController.insertNextItem(context, PlayQueueItem.fromLocalEntry(track))
                            model.notify("已设为下一首播放：${track.title}")
                        },
                        onAppendOneToQueue = { track ->
                            MusicPlayerController.appendItemsToQueue(context, listOf(PlayQueueItem.fromLocalEntry(track)))
                            model.notify("已加入播放队列：${track.title}")
                        },
                        onAddOneToPlaylist = { track ->
                            addToPlaylistEntries = listOf(PlaylistEntryRef(MusicTrackSource.LOCAL, track.id))
                        },
                        onRescanOne = { track -> runRescanMetadata(listOf(track.id)) },
                        onEditMeta = { editingMetaTrack = it },
                        onImportLrc = { track ->
                            lyricsTargetTrackId = track.id
                            lrcImporter.launch(arrayOf("text/*", "application/octet-stream"))
                        },
                        onEditLyrics = { editingLyricsTrackId = it.id },
                        onRelink = { track ->
                            replacingTrackId = track.id
                            singleRelinkLauncher.launch(arrayOf("audio/*"))
                        },
                        onDeleteTrack = { deletingTrack = it },
                    )
                }

                MusicSourceTab.PLAYLISTS -> {
                    FiveSourcePlaylistsOverviewContent(
                        scope = playlistScope,
                        onSelectScope = { playlistScopeName = it.name },
                        playlists = playlists,
                        combinedFavorites = combinedFavorites,
                        tracksById = tracksById,
                        playCounts = playCounts,
                        accounts = musicAccounts,
                        userPlaylistsCache = userPlaylistsCache,
                        userPlaylistsLoading = userPlaylistsLoading,
                        userPlaylistsError = userPlaylistsError,
                        bottomPadding = listBottomPadding,
                        onCreateLocal = { creatingPlaylistCombined = false },
                        onCreateCombined = { creatingPlaylistCombined = true },
                        onImportM3u = {
                            m3uImporter.launch(arrayOf("audio/x-mpegurl", "application/vnd.apple.mpegurl", "text/*", "application/octet-stream"))
                        },
                        onOpenLocalPlaylist = { openPlaylistId = it.id },
                        onPlayLocalPlaylist = { pl ->
                            val items = resolveOrderedPlaylistPairs(pl, tracksById, playCounts).map { it.second }
                            if (items.isNotEmpty()) {
                                MusicPlayerController.playQueue(context, items, items.first().queueEntryId)
                            } else {
                                model.notify("歌单暂无可播放曲目")
                            }
                        },
                        onExportM3u = { pl ->
                            exportingM3uPlaylist = pl
                            m3uExporter.launch("${pl.name}.m3u8")
                        },
                        onRenameLocalPlaylist = { renamingPlaylist = it },
                        onDeleteLocalPlaylist = { deletingPlaylist = it },
                        onOpenAccounts = { pf -> accountSheetPlatform = pf },
                        onRefreshOnlinePlaylists = loadUserPlaylists,
                        loadPlaylistCoverFallbacks = model::loadOnlinePlaylistCoverFallbacks,
                        onOpenOnlinePlaylist = openUserOnlinePlaylist,
                        qqDiagnostic = model.lastQqPlaylistDiagnostic(),
                        onResolveQqPlaylist = model::resolveQqPlaylistInput,
                        onNotify = { model.notify(it) },
                    )
                }

                MusicSourceTab.ONLINE -> {
                    OnlineMusicTabContent(
                        selectedPlatform = onlinePlatform,
                        onSelectPlatform = { onlinePlatformCode = it.code },
                        accounts = musicAccounts,
                        playback = playback,
                        onlineFavorites = onlineFavorites,
                        rhythmMode = rhythmMode,
                        bottomPadding = listBottomPadding,
                        onOpenAccounts = { pf -> accountSheetPlatform = pf },
                        onSearch = { pf, kw -> model.searchOnlineMusic(pf, kw) },
                        onLoadArtist = { artist -> model.loadOnlineArtist(artist) },
                        onPlayTracks = { list, chosen ->
                            val q = list.map { it.toQueueItem() }
                            MusicPlayerController.playQueue(context, q, chosen.compositeKey)
                        },
                        onInsertOneShot = { track ->
                            MusicPlayerController.insertOneShotNext(context, listOf(track.toQueueItem(oneShot = true)))
                            model.notify("已一次性插播：${track.title}")
                        },
                        onAppendToQueue = { track ->
                            MusicPlayerController.appendItemsToQueue(context, listOf(track.toQueueItem()))
                            model.notify("已加入播放队列：${track.title}")
                        },
                        onAddToPlaylist = { track ->
                            addToPlaylistEntries = listOf(PlaylistEntryRef(track.source, track.id, track))
                        },
                        onOpenPlaylist = openUserOnlinePlaylist,
                        onToggleOnlineFavorite = { model.toggleOnlineFavorite(it) },
                    )
                }
            }
        }

        // 全屏沉浸歌单详情覆层（对齐助手页：全屏穿透状态栏、轻快渐入渐出、左上角悬浮圆形返回键跟随）
        AnimatedVisibility(
            visible = localPlaylistDetailOpen,
            enter = fadeIn(tween(if (animateTransitions) 170 else 0)),
            exit = fadeOut(tween(if (animateTransitions) 140 else 0)),
            modifier = Modifier.fillMaxSize(),
        ) {
            val targetPlaylist = currentPlaylist ?: renderedLocalPlaylist
            if (targetPlaylist != null) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .then(if (fullPlayerOpen) Modifier.clearAndSetSemantics {} else Modifier)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {},
                        ),
                ) {
                    LocalPlaylistDetailContent(
                        playlist = targetPlaylist,
                        tracksById = tracksById,
                        playback = playback,
                        onlineFavorites = onlineFavorites,
                        playCounts = playCounts,
                        rhythmMode = rhythmMode,
                        bottomPadding = listBottomPadding,
                        bottomFadeHeight = playlistBottomFadeHeight,
                        bottomSafe = bottomSafe,
                        batchMode = editingPlaylistKey == "local:${targetPlaylist.id}",
                        onEditModeChange = { editing -> editingPlaylistKey = "local:${targetPlaylist.id}".takeIf { editing } },
                        onBack = { openPlaylistId = null },
                        onPlayAll = { items ->
                            if (items.isNotEmpty()) {
                                MusicPlayerController.playQueue(context, items, items.first().queueEntryId)
                            }
                        },
                        onPlayItem = { target, items ->
                            MusicPlayerController.playQueue(context, items, target.queueEntryId)
                        },
                        onInsertOneShot = { item ->
                            MusicPlayerController.insertOneShotNext(
                                context,
                                listOf(item.copy(oneShot = true, queueEntryId = "oneshot-${java.util.UUID.randomUUID().toString().take(8)}")),
                            )
                            model.notify("已一次性插播：${item.title}")
                        },
                        onAppendToQueue = { items ->
                            if (items.isNotEmpty()) {
                                MusicPlayerController.appendItemsToQueue(context, items)
                                model.notify(if (items.size == 1) "已加入播放队列：${items.first().title}" else "已将 ${items.size} 首加入播放队列")
                            }
                        },
                        onReorderEntries = { nextEntries ->
                            model.reorderPlaylistEntries(targetPlaylist.id, nextEntries)
                        },
                        onChangeSortMode = { nextMode ->
                            model.savePlaylistSortMode(targetPlaylist.id, nextMode)
                        },
                        onNotify = { msg -> model.notify(msg) },
                        onRemoveEntries = { keys ->
                            if (targetPlaylist.id == COMBINED_FAVORITES_ID) model.removeFromCombinedFavorites(keys)
                            else model.removePlaylistEntries(targetPlaylist.id, keys)
                        },
                        onAddSongs = { pickingTracksForPlaylist = targetPlaylist },
                        onAddSelectedToPlaylist = { refs -> addToPlaylistEntries = refs },
                        onExportM3u = {
                            exportingM3uPlaylist = targetPlaylist
                            m3uExporter.launch("${targetPlaylist.name}.m3u8")
                        },
                        onRename = { renamingPlaylist = targetPlaylist },
                        onToggleLocalFavorite = { model.toggleFavoriteTrack(it.id) },
                        onToggleOnlineFavorite = { model.toggleOnlineFavorite(it) },
                        onEditLocalMeta = { editingMetaTrack = it },
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = onlinePlaylistDetailOpen,
            enter = fadeIn(tween(if (animateTransitions) 170 else 0)),
            exit = fadeOut(tween(if (animateTransitions) 140 else 0)),
            modifier = Modifier.fillMaxSize(),
        ) {
            val pl = openOnlinePlaylist ?: renderedOnlinePlaylist
            if (pl != null) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .then(if (fullPlayerOpen) Modifier.clearAndSetSemantics {} else Modifier)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {},
                        ),
                ) {
                    OnlinePlaylistDetailScreen(
                        playlist = openOnlinePlaylistDetail?.playlist ?: pl,
                        detail = openOnlinePlaylistDetail,
                        loading = openOnlinePlaylistLoading,
                        error = openOnlinePlaylistError,
                        playback = playback,
                        onlineFavorites = onlineFavorites,
                        playCounts = playCounts,
                        rhythmMode = rhythmMode,
                        bottomPadding = listBottomPadding,
                        bottomFadeHeight = playlistBottomFadeHeight,
                        bottomSafe = bottomSafe,
                        batchMode = editingPlaylistKey == "online:${pl.source.code}:${pl.id}",
                        onEditModeChange = { editing -> editingPlaylistKey = "online:${pl.source.code}:${pl.id}".takeIf { editing } },
                        onBack = { openOnlinePlaylist = null },
                        onRetry = { openUserOnlinePlaylist(pl) },
                        onPlayTracks = { songs, track ->
                            MusicPlayerController.playQueue(context, songs.map { it.toQueueItem() }, track.compositeKey)
                        },
                        onAddAllToCombined = { detail ->
                            addToPlaylistEntries = detail.songs.map { PlaylistEntryRef(it.source, it.id, it) }
                        },
                        onSaveCombined = { detail ->
                            model.createLocalPlaylist(
                                name = detail.playlist.name,
                                combined = true,
                                initialEntries = detail.songs.map { PlaylistEntryRef(it.source, it.id, it) },
                            )
                        },
                        onInsertOneShot = { track ->
                            MusicPlayerController.insertOneShotNext(context, listOf(track.toQueueItem(oneShot = true)))
                            model.notify("已一次性插播：${track.title}")
                        },
                        onAppendToQueue = { tracks ->
                            MusicPlayerController.appendItemsToQueue(context, tracks.map { it.toQueueItem() })
                            model.notify(if (tracks.size == 1) "已加入播放队列：${tracks.first().title}" else "已将 ${tracks.size} 首加入播放队列")
                        },
                        onAddToPlaylist = { tracks ->
                            addToPlaylistEntries = tracks.map { PlaylistEntryRef(it.source, it.id, it) }
                        },
                        onToggleFavorite = { model.toggleOnlineFavorite(it) },
                    )
                }
            }
        }

        // 底部常驻迷你播放条（补齐上一首 + 双色流光微光）
        if (hasMiniBar && !fullPlayerOpen && !libraryEditing && !playlistEditing) {
            val queueEntryId = playback.currentQueueEntryId
            MusicMiniPlayerBar(
                playback = playback,
                rhythmMode = rhythmMode,
                onOpenFull = { fullPlayerOpen = true },
                onPrev = { MusicPlayerController.prev(context) },
                onTogglePlay = { MusicPlayerController.togglePlayPause(context) },
                onNext = { MusicPlayerController.next(context) },
                onOpenQueue = { queueSheetOpen = true },
                onSeek = { MusicPlayerController.seekTo(context, it, queueEntryId) },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(start = 12.dp, end = 12.dp, bottom = miniBarBottomMargin + bottomSafe)
                    .onSizeChanged { miniBarHeightPx = it.height },
            )
        }

        // 全屏沉浸播放页覆层（底部平滑滑入/滑出，遵循系统减少动画设置）
        val playerAnimEnabled = ValueAnimator.areAnimatorsEnabled()
        AnimatedVisibility(
            visible = fullPlayerOpen && playback.trackId.isNotEmpty(),
            enter = if (playerAnimEnabled) {
                slideInVertically(tween(240, easing = FastOutSlowInEasing)) { it } + fadeIn(tween(150))
            } else EnterTransition.None,
            exit = if (playerAnimEnabled) {
                slideOutVertically(tween(200, easing = FastOutSlowInEasing)) { it } + fadeOut(tween(130))
            } else ExitTransition.None,
        ) {
            val rawLyrics = if (playback.source == MusicTrackSource.LOCAL) snapshot.option("lyrics.${playback.trackId}") else ""
            val lyricOffsetMs = snapshot.trackLyricOffsetMs(playback.trackId)
            MaterialWallpaperHost(WallpaperTarget.FULL_PLAYER) {
                ImmersiveMusicPlayerOverlay(
                    playback = playback,
                    activeTrack = activeTrack,
                    rawLyrics = rawLyrics,
                    lyricOffsetMs = lyricOffsetMs,
                    rhythmMode = rhythmMode,
                    onChangeRhythmMode = { model.saveMusicRhythmMode(it) },
                    onClose = {
                        if (initialPanel == "player") nav.popBackStack() else fullPlayerOpen = false
                    },
                    onToggleFavorite = { model.toggleCurrentPlaybackFavorite() },
                    onCycleRepeat = {
                        val next = MusicPlayerController.cycleRepeatMode(context)
                        model.notify("播放模式：${next.label}")
                    },
                    onOpenQueue = { queueSheetOpen = true },
                    onAddToPlaylist = {
                        val ref = if (playback.source == MusicTrackSource.LOCAL) {
                            PlaylistEntryRef(MusicTrackSource.LOCAL, playback.trackId)
                        } else {
                            PlaylistEntryRef(
                                source = playback.source,
                                id = playback.trackId,
                                snapshot = OnlineMusicTrack(
                                    source = playback.source,
                                    id = playback.trackId,
                                    title = playback.title,
                                    artist = playback.artist,
                                    album = playback.album,
                                    durationMs = playback.durationMs.toLong(),
                                    coverUrl = playback.coverUrl,
                                    coverFallbackUrls = playback.coverFallbackUrls,
                                ),
                            )
                        }
                        addToPlaylistEntries = listOf(ref)
                    },
                    onEditMetadata = { activeTrack?.let { editingMetaTrack = it } },
                    onImportLrc = {
                        lyricsTargetTrackId = playback.trackId
                        lrcImporter.launch(arrayOf("text/*", "application/octet-stream"))
                    },
                    onEditLyrics = { editingLyricsTrackId = playback.trackId },
                    onSearchLyrics = { onlineLyricsTrackId = activeTrack?.id },
                    refreshingLocalInfo = refreshingTrackId == playback.trackId,
                    onChangeLyricOffset = { nextMs -> model.saveLyricOffset(playback.trackId, nextMs) },
                    onRelink = {
                        replacingTrackId = playback.trackId
                        singleRelinkLauncher.launch(arrayOf("audio/*"))
                    },
                    onRemoveBroken = {
                        MusicPlayerController.stop(context)
                        activeTrack?.let { model.delete(it) }
                        fullPlayerOpen = false
                    },
                    onOpenAccounts = { pf ->
                        fullPlayerOpen = false
                        accountSheetPlatform = pf
                    },
                )
            }
        }
    }

    MusicQueuePanel(
        playbackState = playbackState,
        model = model,
        open = queueSheetOpen,
        onCleared = { fullPlayerOpen = false },
        onDismiss = { queueSheetOpen = false },
    )

    // 「连接你的音乐世界」三平台账号管理面板
    accountSheetPlatform?.let { initialPf ->
        MusicAccountSheetDialog(
            initialPlatform = initialPf,
            accounts = musicAccounts,
            busyPlatform = busyPlatform,
            hasPairedDesktop = hasPairedDesktop,
            onStartWebLogin = { pf ->
                accountSheetPlatform = null
                webLoginPlatform = pf
            },
            onStartNeteaseQrLogin = {
                accountSheetPlatform = null
                neteaseQrLoginOpen = true
            },
            onStartDesktopQrImport = {
                accountSheetPlatform = null
                desktopQrScannerOpen = true
            },
            onSaveManualCookie = { pf, cookie ->
                model.saveMusicAccountCookie(pf, cookie, MusicCredentialOrigin.MANUAL)
            },
            onVerifyPlatform = { pf -> model.verifyMusicAccount(pf, silent = false) },
            onLogoutPlatform = { pf, clearCache ->
                userPlaylistsCache.remove(pf)
                model.logoutMusicAccount(pf, clearStreamCache = clearCache)
            },
            onDismiss = { accountSheetPlatform = null },
        )
    }

    // 通道 1：无痕官方 WebView 登录弹窗
    webLoginPlatform?.let { pf ->
        key(pf, webLoginAttempt) {
            MusicWebLoginDialog(
                platform = pf,
                account = musicAccounts[pf],
                onCapturedCookie = { rawCookie, onVerified ->
                    model.saveMusicAccountCookie(pf, rawCookie, MusicCredentialOrigin.WEBVIEW, onVerified)
                },
                onRetry = { webLoginAttempt++ },
                onDismiss = { webLoginPlatform = null },
            )
        }
    }

    // 通道 2：网易云免网页原生二维码登录弹窗
    if (neteaseQrLoginOpen) {
        NeteaseQrLoginDialog(
            account = musicAccounts[MusicPlatform.NETEASE],
            onAuthorizedCookie = { rawCookie, onVerified ->
                model.saveMusicAccountCookie(MusicPlatform.NETEASE, rawCookie, MusicCredentialOrigin.QR_LOGIN, onVerified)
            },
            onFallbackWebView = {
                neteaseQrLoginOpen = false
                webLoginPlatform = MusicPlatform.NETEASE
            },
            onDismiss = { neteaseQrLoginOpen = false },
        )
    }

    // 通道 3：CameraX + ZXing 离线加密二维码扫码（含相册/粘贴无缝降级）
    if (desktopQrScannerOpen) {
        MusicQrScannerDialog(
            onImportedBundle = { bundle ->
                desktopQrScannerOpen = false
                model.importMusicTransferBundle(bundle)
            },
            onDismiss = { desktopQrScannerOpen = false },
            cameraLocallyDisabled = snapshot.isAppPermissionLocallyDisabled(PERM_KEY_CAMERA),
            onReEnableCameraPermission = { model.setAppPermissionEnabled(PERM_KEY_CAMERA, true) },
        )
    }

    // 移除单曲确认弹窗
    deletingTrack?.let { item ->
        AlertDialog(
            onDismissRequest = { deletingTrack = null },
            title = { Text("从曲库移除？") },
            text = {
                MusicRemovalDetails(
                    items = listOf(PlayQueueItem.fromLocalEntry(item)),
                    localTrack = item,
                    affectedPlaylists = affectedMusicPlaylists(playlists, setOf(item.id)),
                    impact = "从时弦曲库和相关歌单移除，手机中的原音频文件会保留。",
                )
            },
            confirmButton = {
                LinkButton(onClick = {
                    if (playback.source == MusicTrackSource.LOCAL && playback.trackId == item.id) {
                        MusicPlayerController.stop(context)
                    }
                    model.delete(item)
                    deletingTrack = null
                }) { Text("移除", color = colors.error) }
            },
            dismissButton = { LinkButton(onClick = { deletingTrack = null }) { Text("取消") } },
        )
    }

    // 批量移除确认弹窗
    if (confirmingBatchDelete) {
        val count = selectedTrackIds.size
        AlertDialog(
            onDismissRequest = { confirmingBatchDelete = false },
            title = { Text("批量移除 $count 首歌曲？") },
            text = {
                MusicRemovalDetails(
                    items = tracks.filter { it.id in selectedTrackIds }.map { PlayQueueItem.fromLocalEntry(it) },
                    affectedPlaylists = affectedMusicPlaylists(playlists, selectedTrackIds),
                    impact = "从时弦曲库和相关歌单移除，手机中的原音频文件会保留。",
                )
            },
            confirmButton = {
                LinkButton(onClick = {
                    if (playback.source == MusicTrackSource.LOCAL && playback.trackId in selectedTrackIds) {
                        MusicPlayerController.stop(context)
                    }
                    model.deleteTracksBatch(selectedTrackIds)
                    selectedTrackIds = emptySet()
                    batchMode = false
                    confirmingBatchDelete = false
                }) { Text("确认移除", color = colors.error) }
            },
            dismissButton = { LinkButton(onClick = { confirmingBatchDelete = false }) { Text("取消") } },
        )
    }

    // 歌曲详情与元数据编辑弹窗（完整技术参数 + 手动换封面 + 年份/流派 + 重读标签）
    onlineLyricsTrackId?.let { id ->
        tracksById[id]?.let { track ->
            LocalTrackLyricsSearchDialog(track, model, onDismiss = { onlineLyricsTrackId = null })
        }
    }
    editingMetaTrack?.let { track ->
        val latest = tracksById[track.id] ?: track
        TrackMetadataEditorDialog(
            track = latest,
            hasLyrics = snapshot.option("lyrics.${latest.id}").isNotBlank(),
            onSave = { title, artist, album, year, genre ->
                model.updateTrackMetadata(latest.id, title, artist, album, year, genre)
                editingMetaTrack = null
            },
            onPickCover = {
                coverTargetTrackId = latest.id
                pickCoverLauncher.launch(arrayOf("image/*"))
            },
            onResetCover = { model.resetTrackCover(latest.id) },
            onRescanTag = {
                editingMetaTrack = null
                runRescanMetadata(listOf(latest.id))
            },
            onImportLrc = {
                editingMetaTrack = null
                lyricsTargetTrackId = latest.id
                lrcImporter.launch(arrayOf("text/*", "application/octet-stream"))
            },
            onEditLyrics = {
                editingMetaTrack = null
                editingLyricsTrackId = latest.id
            },
            onRelink = {
                editingMetaTrack = null
                replacingTrackId = latest.id
                singleRelinkLauncher.launch(arrayOf("audio/*"))
            },
            onDismiss = { editingMetaTrack = null },
        )
    }

    // 编辑歌词弹窗
    editingLyricsTrackId?.let { targetId ->
        val track = tracksById[targetId]
        LyricsEditorDialog(
            trackTitle = track?.title ?: playback.title.ifBlank { "当前曲目" },
            initialText = snapshot.option("lyrics.$targetId"),
            dismiss = { editingLyricsTrackId = null },
            save = { text ->
                model.saveTrackLyrics(targetId, text)
                editingLyricsTrackId = null
            },
        )
    }

    // 加入本地/综合歌单弹窗
    addToPlaylistEntries?.let { pendingEntries ->
        AddToPlaylistDialog(
            playlists = listOf(combinedFavorites) + playlists,
            trackCount = pendingEntries.size,
            hasOnlineItems = pendingEntries.any { it.source != MusicTrackSource.LOCAL },
            onPickPlaylist = { pl ->
                if (pl.id == COMBINED_FAVORITES_ID) model.addToCombinedFavorites(pendingEntries)
                else model.addEntriesToPlaylist(pl.id, pendingEntries)
                addToPlaylistEntries = null
                batchMode = false
                selectedTrackIds = emptySet()
            },
            onCreateAndAdd = { name ->
                model.createLocalPlaylist(
                    name = name,
                    combined = pendingEntries.any { it.source != MusicTrackSource.LOCAL },
                    initialEntries = pendingEntries,
                )
                addToPlaylistEntries = null
                batchMode = false
                selectedTrackIds = emptySet()
            },
            onDismiss = { addToPlaylistEntries = null },
        )
    }

    // 新建歌单弹窗（本地或综合）
    creatingPlaylistCombined?.let { isCombined ->
        PlaylistNameDialog(
            title = if (isCombined) "新建综合歌单" else "新建本地歌单",
            initialName = "",
            confirmLabel = "创建",
            onConfirm = { name ->
                model.createLocalPlaylist(name, combined = isCombined)
                creatingPlaylistCombined = null
            },
            onDismiss = { creatingPlaylistCombined = null },
        )
    }

    // 重命名歌单弹窗
    renamingPlaylist?.let { pl ->
        PlaylistNameDialog(
            title = "重命名歌单",
            initialName = pl.name,
            confirmLabel = "保存",
            onConfirm = { name ->
                model.renameLocalPlaylist(pl.id, name)
                renamingPlaylist = null
            },
            onDismiss = { renamingPlaylist = null },
        )
    }

    // 删除歌单确认弹窗
    deletingPlaylist?.let { pl ->
        AlertDialog(
            onDismissRequest = { deletingPlaylist = null },
            title = { Text("删除歌单「${pl.name}」？") },
            text = { Text("仅删除该歌单分组，本地曲库与原音频文件保持不变。") },
            confirmButton = {
                LinkButton(onClick = {
                    if (openPlaylistId == pl.id) openPlaylistId = null
                    model.deleteLocalPlaylist(pl.id)
                    deletingPlaylist = null
                }) { Text("删除", color = colors.error) }
            },
            dismissButton = { LinkButton(onClick = { deletingPlaylist = null }) { Text("取消") } },
        )
    }

    pickingTracksForPlaylist?.let { pl ->
        PlaylistTrackPickerDialog(
            playlist = playlists.firstOrNull { it.id == pl.id } ?: pl,
            allTracks = tracks,
            accounts = musicAccounts,
            loadPlaylists = model::loadOnlineUserPlaylists,
            loadDetails = model::loadOnlinePlaylistDetail,
            onConfirm = { picked ->
                model.addEntriesToPlaylist(pl.id, picked, reverseBatchOrder = true)
                pickingTracksForPlaylist = null
            },
            onDismiss = { pickingTracksForPlaylist = null },
        )
    }
}

@Composable
private fun LocalLibraryTabContent(
    tracks: List<Entry>,
    visibleTracks: List<Entry>,
    folderRoots: List<MusicFolderRoot>,
    playback: PlaybackStateSnapshot,
    snapshot: Snapshot,
    filter: MusicFilter,
    sortMode: MusicSortMode,
    canDragInBatch: Boolean,
    query: String,
    foldersExpanded: Boolean,
    batchMode: Boolean,
    selectedTrackIds: Set<String>,
    busy: Boolean,
    bottomPadding: Dp,
    bottomSafe: Dp,
    onChangeFilter: (MusicFilter) -> Unit,
    onSelectSortMode: (MusicSortMode) -> Unit,
    onEnterManualEdit: () -> Unit,
    onSaveCustomOrder: (List<String>) -> Unit,
    onMoveSingleTrack: (String, BatchMoveDirection) -> Unit,
    onChangeQuery: (String) -> Unit,
    onToggleFoldersExpanded: () -> Unit,
    onImportFiles: () -> Unit,
    onImportFolder: () -> Unit,
    onRescanFolder: (MusicFolderRoot) -> Unit,
    onRemoveFolderRoot: (MusicFolderRoot) -> Unit,
    onToggleBatch: () -> Unit,
    onToggleSelectTrack: (String) -> Unit,
    onToggleSelectAllVisible: () -> Unit,
    onBatchMove: (BatchMoveDirection) -> Unit,
    onBatchPlay: () -> Unit,
    onBatchInsertOneShot: () -> Unit,
    onBatchAddToPlaylist: () -> Unit,
    onBatchAppendQueue: () -> Unit,
    onBatchRescan: () -> Unit,
    onBatchDelete: () -> Unit,
    onPlayTrack: (Entry) -> Unit,
    onToggleFavorite: (Entry) -> Unit,
    onInsertOneShot: (Entry) -> Unit,
    onPlayNext: (Entry) -> Unit,
    onAppendOneToQueue: (Entry) -> Unit,
    onAddOneToPlaylist: (Entry) -> Unit,
    onRescanOne: (Entry) -> Unit,
    onEditMeta: (Entry) -> Unit,
    onImportLrc: (Entry) -> Unit,
    onEditLyrics: (Entry) -> Unit,
    onRelink: (Entry) -> Unit,
    onDeleteTrack: (Entry) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var draggedList by remember { mutableStateOf(visibleTracks) }
    val trackKeys = remember(draggedList) { draggedList.map { it.id } }
    val listState = rememberMusicEditingListState(batchMode, trackKeys)
    var sortSheetOpen by remember { mutableStateOf(false) }
    val canManualReorder = filter == MusicFilter.ALL && query.isBlank()
    val playlistSortMode = sortMode.toPlaylistSortMode()

    if (batchMode) {
        BackHandler { onToggleBatch() }
    }

    val reorderState = rememberLazyDragReorderState(
        listState = listState,
        keys = trackKeys,
        onMove = { from, to -> draggedList = reorderListItem(draggedList, from, to) },
        onDragFinished = { onSaveCustomOrder(draggedList.map { it.id }) },
    )

    LaunchedEffect(visibleTracks) {
        if (reorderState.draggingKey == null) draggedList = visibleTracks
    }

    Column(Modifier.fillMaxSize()) {
        if (batchMode) {
            MusicBatchSelection(
                selectedCount = visibleTracks.count { it.id in selectedTrackIds },
                total = visibleTracks.size,
                onToggleAll = onToggleSelectAllVisible,
                onDone = onToggleBatch,
                onManualSort = if (canManualReorder && sortMode != MusicSortMode.CUSTOM && draggedList.size > 1) {
                    { onSelectSortMode(MusicSortMode.CUSTOM) }
                } else null,
            )
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(
                start = 16.dp, end = 16.dp, top = if (batchMode) 8.dp else 4.dp,
                bottom = if (batchMode) MusicListEndGap else bottomPadding,
            ),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (!batchMode) {
                // 快捷操作条（紧凑排版确保 360dp 窄屏零截断）
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TonalButton(
                            onClick = onImportFiles,
                            enabled = !busy,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(AppIcons.AudioFile, null, Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("导入歌曲", fontSize = 12.sp, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                        }
                        TonalButton(
                            onClick = onImportFolder,
                            enabled = !busy,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                            modifier = Modifier.weight(1.1f),
                        ) {
                            Icon(AppIcons.FolderOpen, null, Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("导入文件夹", fontSize = 12.sp, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                        }

                    }
                }

                // 已导入文件夹折叠栏
                if (folderRoots.isNotEmpty()) {
                    item {
                        Panel {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable(onClick = onToggleFoldersExpanded)
                                    .padding(vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(AppIcons.FolderOpen, null, Modifier.size(17.dp), tint = colors.primary)
                                Text(
                                    "已导入 ${folderRoots.size} 个音乐文件夹",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.weight(1f),
                                )
                                Icon(
                                    if (foldersExpanded) AppIcons.ArrowUpward else AppIcons.ArrowDropDown,
                                    if (foldersExpanded) "收起文件夹" else "展开文件夹",
                                    Modifier.size(16.dp),
                                    tint = colors.onSurfaceVariant,
                                )
                            }
                            if (foldersExpanded) {
                                HorizontalDivider(color = colors.outlineVariant)
                                folderRoots.forEach { root ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Column(Modifier.weight(1f)) {
                                            Text(root.label, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Muted("上次扫描 ${root.trackCount} 首", small = true)
                                        }
                                        LinkButton(onClick = { onRescanFolder(root) }, enabled = !busy, contentPadding = PaddingValues(horizontal = 6.dp)) {
                                            Text("重扫", fontSize = 12.sp)
                                        }
                                        LinkButton(onClick = { onRemoveFolderRoot(root) }, enabled = !busy, contentPadding = PaddingValues(horizontal = 6.dp)) {
                                            Text("移除", fontSize = 12.sp, color = colors.error)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // 搜索栏 + 筛选与排序（支持切到「自定义排序」开启拖动排序）
                if (tracks.isNotEmpty()) {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = query,
                                onValueChange = onChangeQuery,
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                                placeholder = { Text("搜索歌名、歌手、专辑或目录…", fontSize = 14.sp) },
                                leadingIcon = { Icon(AppIcons.Search, null, Modifier.size(18.dp)) },
                                trailingIcon = {
                                    if (query.isNotEmpty()) {
                                        ActionIcon(onClick = { onChangeQuery("") }) {
                                            Icon(AppIcons.Close, "清空搜索", Modifier.size(16.dp))
                                        }
                                    }
                                },
                                shape = RoundedCornerShape(14.dp),
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Box(Modifier.weight(1f)) {
                                    ScrollChips(MusicFilter.entries.map { it.label }, filter.label) { label ->
                                        onChangeFilter(MusicFilter.entries.first { it.label == label })
                                    }
                                }

                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Muted(
                                    if (query.isNotBlank()) "匹配 ${visibleTracks.size} 首 / 共 ${tracks.size} 首"
                                    else "本地曲库 · 共 ${visibleTracks.size} 首",
                                    small = true,
                                    modifier = Modifier.weight(1f),
                                )
                                ActionIcon(
                                    onClick = { sortSheetOpen = true },
                                    modifier = Modifier
                                        .size(38.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (playlistSortMode != PlaylistSortMode.MANUAL) {
                                                colors.primaryContainer.copy(alpha = 0.72f)
                                            } else {
                                                Color.Transparent
                                            },
                                        ),
                                ) {
                                    Icon(
                                        AppIcons.ArrowUpDown,
                                        "排序方式",
                                        Modifier.size(19.dp),
                                        tint = if (playlistSortMode != PlaylistSortMode.MANUAL) colors.primary else colors.onSurfaceVariant,
                                    )
                                }
                                ActionIcon(
                                    onClick = onToggleBatch,
                                    modifier = Modifier.size(38.dp),
                                    enabled = !busy && visibleTracks.isNotEmpty(),
                                ) {
                                    Icon(AppIcons.Checklist, "批量与拖动排序", Modifier.size(19.dp), tint = colors.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }

            }

            // 空状态
            if (draggedList.isEmpty()) {
                item {
                    when {
                        tracks.isEmpty() -> Empty(
                            AppIcons.Headphones,
                            "还没有本地音乐",
                            "支持多选导入 MP3 / FLAC / WAV / M4A / OGG，自动深度识别容器标签、内嵌封面与内嵌/同目录 .lrc 歌词。",
                            "导入歌曲",
                            onImportFiles,
                        )
                        query.isNotBlank() -> Empty(
                            AppIcons.Search,
                            "没有找到匹配的歌曲",
                            action = "清空搜索",
                        ) { onChangeQuery("") }
                        filter == MusicFilter.RECENT -> Empty(
                            AppIcons.History,
                            "暂无最近播放",
                        )
                        else -> Empty(
                            AppIcons.FavoriteBorder,
                            "还没有收藏曲目",
                        )
                    }
                }
            }

            // 曲目列表
            itemsIndexed(draggedList, key = { _, it -> it.id }) { idx, item ->
                val current = playback.source == MusicTrackSource.LOCAL && item.id == playback.trackId
                val hasLyrics = snapshot.option("lyrics.${item.id}").isNotBlank()
                val showRowReorderMenu = canManualReorder && draggedList.size > 1
                val isManualSort = sortMode == MusicSortMode.CUSTOM
                TrackListRowCard(
                    track = item,
                    isCurrent = current,
                    isPlaying = current && playback.isPlaying,
                    hasError = current && playback.error != null,
                    hasLyrics = hasLyrics,
                    batchMode = batchMode,
                    checked = item.id in selectedTrackIds,
                    dragEnabled = canDragInBatch && draggedList.size > 1,
                    reorderState = reorderState,
                    canPinTop = showRowReorderMenu && (!isManualSort || idx > 0),
                    pinTopSwitchesToManual = showRowReorderMenu && !isManualSort,
                    canMoveUp = showRowReorderMenu && isManualSort && idx > 0,
                    canMoveDown = showRowReorderMenu && isManualSort && idx < draggedList.lastIndex,
                    onClick = {
                        if (batchMode) onToggleSelectTrack(item.id) else onPlayTrack(item)
                    },
                    onLongClick = if (!batchMode && !busy) onToggleBatch else null,
                    onToggleFavorite = { onToggleFavorite(item) },
                    onInsertOneShot = { onInsertOneShot(item) },
                    onPlayNext = { onPlayNext(item) },
                    onAppendToQueue = { onAppendOneToQueue(item) },
                    onAddToPlaylist = { onAddOneToPlaylist(item) },
                    onMoveDirection = { dir ->
                        if (isManualSort) {
                            val nextIds = moveSelectedIdsInOrder(draggedList.map { it.id }, setOf(item.id), dir)
                            val byId = draggedList.associateBy { it.id }
                            draggedList = nextIds.mapNotNull { byId[it] }
                        }
                        onMoveSingleTrack(item.id, dir)
                    },
                    onRescanTag = { onRescanOne(item) },
                    onEditMeta = { onEditMeta(item) },
                    onImportLrc = { onImportLrc(item) },
                    onEditLyrics = { onEditLyrics(item) },
                    onRelink = { onRelink(item) },
                    onDelete = { onDeleteTrack(item) },
                )
            }
        }
        if (batchMode) {
            MusicBatchDock(
                bottomSafe = bottomSafe,
                hasSelection = selectedTrackIds.isNotEmpty(),
                actions = listOf(
                    MusicBatchAction("加入队列", AppIcons.Checklist, onClick = onBatchAppendQueue),
                    MusicBatchAction("加歌单", AppIcons.Add, onClick = onBatchAddToPlaylist),
                    MusicBatchAction("移除", AppIcons.DeleteOutline, destructive = true, onClick = onBatchDelete),
                ),
                moreActions = buildList {
                    if (canDragInBatch && draggedList.size > 1) addAll(musicBatchMoveActions(onBatchMove))
                    add(MusicBatchAction("播放", AppIcons.PlayArrow, onClick = onBatchPlay))
                    add(MusicBatchAction("插播", AppIcons.SkipNext, onClick = onBatchInsertOneShot))
                    add(MusicBatchAction("重读标签", AppIcons.Refresh, enabled = !busy, onClick = onBatchRescan))
                },
            )
        }
    }

    if (sortSheetOpen) {
        PlaylistSortBottomSheet(
            currentMode = playlistSortMode,
            readOnlyOnline = false,
            showEditManualButton = canManualReorder && tracks.isNotEmpty(),
            onSelect = { selected ->
                onSelectSortMode(selected.toMusicSortMode())
                sortSheetOpen = false
            },
            onEditManual = {
                sortSheetOpen = false
                onEnterManualEdit()
            },
            onDismiss = { sortSheetOpen = false },
        )
    }
}

@Composable
private fun TrackListRowCard(
    track: Entry,
    isCurrent: Boolean,
    isPlaying: Boolean,
    hasError: Boolean,
    hasLyrics: Boolean,
    batchMode: Boolean,
    checked: Boolean,
    dragEnabled: Boolean,
    reorderState: LazyDragReorderState,
    canPinTop: Boolean,
    pinTopSwitchesToManual: Boolean,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)?,
    onToggleFavorite: () -> Unit,
    onInsertOneShot: () -> Unit,
    onPlayNext: () -> Unit,
    onAppendToQueue: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onMoveDirection: (BatchMoveDirection) -> Unit,
    onRescanTag: () -> Unit,
    onEditMeta: () -> Unit,
    onImportLrc: () -> Unit,
    onEditLyrics: () -> Unit,
    onRelink: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val dark = LocalDark.current
    val localPalette = MusicBrandPalette.local
    val haptic = LocalHapticFeedback.current
    var menuOpen by remember { mutableStateOf(false) }
    val meta = remember(track.parent) { track.trackMeta() }
    val subtitle = listOfNotNull(
        track.tag.ifBlank { "本地音频" },
        meta.album.ifBlank { null },
        meta.format.takeIf(String::isNotBlank),
        track.amount.takeIf { it > 0L }?.let { formatPlaytime(it.toInt()) },
        when {
            hasError -> "读取失败"
            isPlaying -> "正在播放"
            isCurrent -> "已暂停"
            else -> null
        },
    ).joinToString(" · ")
    val rowBgColor = rememberAnimatedBrandColor(
        target = when {
            reorderState.isDragging(track.id) -> colors.surfaceVariant
            isCurrent -> localPalette.selectedBg(dark, colors.surface)
            batchMode && checked -> localPalette.checkedBg(dark, colors.surface)
            else -> colors.surface
        },
        label = "本地曲库行底色",
    )
    val rowBorderColor = rememberAnimatedBrandColor(
        target = when {
            isCurrent -> localPalette.selectedBorder(dark)
            batchMode && checked -> localPalette.border(dark)
            else -> colors.outlineVariant
        },
        label = "本地曲库行边框",
    )

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = rowBgColor,
        border = BorderStroke(
            width = if (isCurrent || (batchMode && checked)) 1.3.dp else 1.dp,
            color = rowBorderColor,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .dragReorderItem(reorderState, track.id),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .actionFeedback(
                    label = if (batchMode) "选择 ${track.title}" else "播放 ${track.title}",
                    longLabel = "批量与拖动排序",
                    longClick = onLongClick?.let { enter ->
                        { haptic.performHapticFeedback(HapticFeedbackType.LongPress); enter() }
                    },
                    action = onClick,
                )
                .musicCurrentStripe(active = !batchMode && isCurrent, color = localPalette.primary)
                .padding(start = if (batchMode) 4.dp else 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            if (batchMode) {
                Checkbox(
                    checked = checked,
                    onCheckedChange = { onClick() },
                    colors = CheckboxDefaults.colors(checkedColor = localPalette.primary),
                )
            }
            TrackCoverImage(
                coverFile = meta.coverFile,
                accentArgb = meta.accentArgb,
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
                        Icon(AppIcons.AudioLines, null, Modifier.size(14.dp), tint = localPalette.text(dark))
                    }
                    Text(
                        text = track.title,
                        fontSize = 14.sp,
                        fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.SemiBold,
                        color = if (isCurrent) localPalette.text(dark) else colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (hasLyrics) {
                        Text(
                            text = "LRC",
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            color = localPalette.text(dark),
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .background(localPalette.softBg(dark))
                                .padding(horizontal = 4.dp, vertical = 1.dp),
                        )
                    }
                }
                Text(
                    text = subtitle,
                    fontSize = 11.sp,
                    color = if (hasError) colors.error else colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (batchMode) {
                if (dragEnabled) {
                    Box(
                        modifier = Modifier
                            .size(width = 44.dp, height = 42.dp)
                            .dragReorderHandle(reorderState, track.id),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(AppIcons.Menu, "按住拖动排序", Modifier.size(19.dp), tint = colors.onSurfaceVariant)
                    }
                }
            } else {
                ActionIcon(onClick = onToggleFavorite, modifier = Modifier.size(34.dp)) {
                    Icon(
                        if (track.flag) AppIcons.Favorite else AppIcons.FavoriteBorder,
                        if (track.flag) "取消收藏" else "收藏",
                        Modifier.size(18.dp),
                        tint = if (track.flag) favoriteHeartColor(MusicTrackSource.LOCAL, LocalDark.current) else colors.onSurfaceVariant,
                    )
                }
                Box {
                    ActionIcon(onClick = { menuOpen = true }, modifier = Modifier.size(34.dp)) {
                        Icon(AppIcons.MoreVert, "更多操作", Modifier.size(18.dp), tint = colors.onSurfaceVariant)
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text("插歌播放（一次性）") },
                            leadingIcon = { Icon(AppIcons.PlayArrow, null, Modifier.size(17.dp)) },
                            onClick = { menuOpen = false; onInsertOneShot() },
                        )
                        DropdownMenuItem(
                            text = { Text("下一首播放") },
                            leadingIcon = { Icon(AppIcons.SkipNext, null, Modifier.size(17.dp)) },
                            onClick = { menuOpen = false; onPlayNext() },
                        )
                        DropdownMenuItem(
                            text = { Text("加入播放队列") },
                            leadingIcon = { Icon(AppIcons.Checklist, null, Modifier.size(17.dp)) },
                            onClick = { menuOpen = false; onAppendToQueue() },
                        )
                        DropdownMenuItem(
                            text = { Text("添加到歌单") },
                            leadingIcon = { Icon(AppIcons.Add, null, Modifier.size(17.dp)) },
                            onClick = { menuOpen = false; onAddToPlaylist() },
                        )
                        if (canPinTop || canMoveUp || canMoveDown) {
                            HorizontalDivider(color = colors.outlineVariant)
                            if (canPinTop) {
                                DropdownMenuItem(
                                    text = { Text(if (pinTopSwitchesToManual) "置顶（切为手动序）" else "置顶") },
                                    leadingIcon = { Icon(AppIcons.ArrowUpToLine, null, Modifier.size(17.dp)) },
                                    onClick = { menuOpen = false; onMoveDirection(BatchMoveDirection.TOP) },
                                )
                            }
                            if (canMoveUp) {
                                DropdownMenuItem(
                                    text = { Text("上移") },
                                    leadingIcon = { Icon(AppIcons.ArrowUpward, null, Modifier.size(17.dp)) },
                                    onClick = { menuOpen = false; onMoveDirection(BatchMoveDirection.UP) },
                                )
                            }
                            if (canMoveDown) {
                                DropdownMenuItem(
                                    text = { Text("下移") },
                                    leadingIcon = { Icon(AppIcons.ArrowDownward, null, Modifier.size(17.dp)) },
                                    onClick = { menuOpen = false; onMoveDirection(BatchMoveDirection.DOWN) },
                                )
                            }
                            HorizontalDivider(color = colors.outlineVariant)
                        }
                        DropdownMenuItem(
                            text = { Text("详情与编辑信息") },
                            leadingIcon = { Icon(AppIcons.Edit, null, Modifier.size(17.dp)) },
                            onClick = { menuOpen = false; onEditMeta() },
                        )
                        DropdownMenuItem(
                            text = { Text("重新读取标签与内嵌歌词") },
                            leadingIcon = { Icon(AppIcons.Refresh, null, Modifier.size(17.dp)) },
                            onClick = { menuOpen = false; onRescanTag() },
                        )
                        DropdownMenuItem(
                            text = { Text("导入 .lrc 歌词") },
                            leadingIcon = { Icon(AppIcons.FileUpload, null, Modifier.size(17.dp)) },
                            onClick = { menuOpen = false; onImportLrc() },
                        )
                        DropdownMenuItem(
                            text = { Text("编辑歌词") },
                            leadingIcon = { Icon(AppIcons.EditNote, null, Modifier.size(17.dp)) },
                            onClick = { menuOpen = false; onEditLyrics() },
                        )
                        DropdownMenuItem(
                            text = { Text("重新选取文件") },
                            leadingIcon = { Icon(AppIcons.AudioFile, null, Modifier.size(17.dp)) },
                            onClick = { menuOpen = false; onRelink() },
                        )
                        HorizontalDivider(color = colors.outlineVariant)
                        DropdownMenuItem(
                            text = { Text("从曲库移除", color = colors.error) },
                            leadingIcon = { Icon(AppIcons.DeleteOutline, null, Modifier.size(17.dp), tint = colors.error) },
                            onClick = { menuOpen = false; onDelete() },
                        )
                    }
                }
            }
        }
    }
}

/**
 * 五源「我的歌单」总览（综合 / 网易云 / 酷狗 / QQ 音乐 / 本地，对齐第 7.7.4 节与 Windows PlatformPlaylists）。
 */
@Composable
private fun FiveSourcePlaylistsOverviewContent(
    scope: MusicPlaylistScope,
    onSelectScope: (MusicPlaylistScope) -> Unit,
    playlists: List<LocalPlaylist>,
    combinedFavorites: LocalPlaylist,
    tracksById: Map<String, Entry>,
    playCounts: Map<String, Int>,
    accounts: Map<MusicPlatform, MusicAccountRecord>,
    userPlaylistsCache: Map<MusicPlatform, List<OnlinePlaylist>>,
    userPlaylistsLoading: Map<MusicPlatform, Boolean>,
    userPlaylistsError: Map<MusicPlatform, String>,
    bottomPadding: Dp,
    onCreateLocal: () -> Unit,
    onCreateCombined: () -> Unit,
    onImportM3u: () -> Unit,
    onOpenLocalPlaylist: (LocalPlaylist) -> Unit,
    onPlayLocalPlaylist: (LocalPlaylist) -> Unit,
    onExportM3u: (LocalPlaylist) -> Unit,
    onRenameLocalPlaylist: (LocalPlaylist) -> Unit,
    onDeleteLocalPlaylist: (LocalPlaylist) -> Unit,
    onOpenAccounts: (MusicPlatform) -> Unit,
    onRefreshOnlinePlaylists: (MusicPlatform) -> Unit,
    loadPlaylistCoverFallbacks: suspend (OnlinePlaylist) -> List<String>,
    onOpenOnlinePlaylist: (OnlinePlaylist) -> Unit,
    qqDiagnostic: QqPlaylistSyncDiagnostic?,
    onResolveQqPlaylist: suspend (String) -> Result<OnlinePlaylist>,
    onNotify: (String) -> Unit,
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    var qqLinkDialogOpen by remember { mutableStateOf(false) }
    var qqLinkInput by remember { mutableStateOf("") }
    var qqLinkBusy by remember { mutableStateOf(false) }
    var qqLinkError by remember { mutableStateOf<String?>(null) }
    var qqDiagExpanded by rememberSaveable { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val dark = LocalDark.current
    val filteredSelfPlaylists = remember(playlists, combinedFavorites, scope) {
        when (scope) {
            MusicPlaylistScope.COMBINED -> listOf(combinedFavorites) + playlists.filter { it.combined }
            MusicPlaylistScope.LOCAL -> playlists.filterNot { it.combined }
            else -> emptyList()
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = bottomPadding),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // 五源彩色胶囊切换条
        item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(MusicPlaylistScope.entries) { itemScope ->
                    val active = itemScope == scope
                    val palette = MusicBrandPalette.forPlaylistScope(itemScope)
                    val pf = when (itemScope) {
                        MusicPlaylistScope.NETEASE -> MusicPlatform.NETEASE
                        MusicPlaylistScope.KUGOU -> MusicPlatform.KUGOU
                        MusicPlaylistScope.QQMUSIC -> MusicPlatform.QQMUSIC
                        else -> null
                    }
                    val pillBg = rememberAnimatedBrandColor(
                        target = if (active) palette.softBg(dark) else colors.surface,
                        label = "歌单来源背景",
                    )
                    val pillBorder = rememberAnimatedBrandColor(
                        target = if (active) palette.primary else colors.outlineVariant,
                        label = "歌单来源边框",
                    )
                    val pillTextColor = rememberAnimatedBrandColor(
                        target = if (active) palette.text(dark) else colors.onSurface,
                        label = "歌单来源文字",
                    )
                    Surface(
                        onClick = { onSelectScope(itemScope) },
                        shape = RoundedCornerShape(999.dp),
                        color = pillBg,
                        border = BorderStroke(
                            width = if (active) 1.4.dp else 1.dp,
                            color = pillBorder,
                        ),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            if (pf != null) {
                                MusicPlatformIcon(pf, size = 15.dp)
                            } else if (itemScope == MusicPlaylistScope.LOCAL) {
                                MusicSourceIcon(MusicTrackSource.LOCAL)
                            }
                            Text(
                                text = itemScope.label,
                                fontSize = 12.sp,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                color = pillTextColor,
                            )
                        }
                    }
                }
            }
        }

        when (scope) {
            MusicPlaylistScope.LOCAL, MusicPlaylistScope.COMBINED -> {
                val isCombined = scope == MusicPlaylistScope.COMBINED
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(if (isCombined) "综合混编歌单" else "本地歌单", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                            Muted(
                                if (isCombined) "可混编本地音频与网易云 / 酷狗 / QQ 音乐单曲 · ${filteredSelfPlaylists.size} 个"
                                else "共 ${filteredSelfPlaylists.size} 个本地歌单",
                                small = true,
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (!isCombined) {
                                OutlineButton(
                                    onClick = onImportM3u,
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                ) { Text("导入M3U", fontSize = 12.sp) }
                            }
                            TonalButton(
                                onClick = if (isCombined) onCreateCombined else onCreateLocal,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            ) {
                                Icon(AppIcons.Add, null, Modifier.size(15.dp))
                                Spacer(Modifier.width(3.dp))
                                Text("新建", fontSize = 12.sp)
                            }
                        }
                    }
                }
                if (filteredSelfPlaylists.isEmpty()) {
                    item {
                        Empty(
                            AppIcons.MusicNote,
                            if (isCombined) "还没有综合歌单" else "还没有本地歌单",
                            action = if (isCombined) "新建综合歌单" else "新建本地歌单",
                            onClick = if (isCombined) onCreateCombined else onCreateLocal,
                        )
                    }
                }
                items(filteredSelfPlaylists, key = { it.id }) { pl ->
                    val items = remember(pl, tracksById, playCounts) {
                        resolveOrderedPlaylistPairs(pl, tracksById, playCounts).map { it.second }
                    }
                    val first = items.firstOrNull()
                    var menuOpen by remember { mutableStateOf(false) }

                    Panel {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .actionFeedback(label = "打开歌单 ${pl.name}") { onOpenLocalPlaylist(pl) },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            TrackCoverImage(
                                coverFile = first?.coverFile.orEmpty(),
                                coverUrl = first?.coverUrl.orEmpty(),
                                fallbackCoverUrls = first?.coverFallbackUrls.orEmpty(),
                                accentArgb = first?.accentArgb ?: 0L,
                                iconSize = 22.dp,
                                decodePx = 160,
                                modifier = Modifier
                                    .size(54.dp)
                                    .clip(RoundedCornerShape(12.dp)),
                            )
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(pl.name, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                val sourceKinds = items.map { it.source }.distinct()
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    Muted("${items.size} 首", small = true)
                                    if (pl.combined) {
                                        sourceKinds.forEach { MusicSourceIcon(it, size = 14.dp) }
                                    }
                                }
                            }
                            ActionIcon(onClick = { onPlayLocalPlaylist(pl) }, enabled = items.isNotEmpty()) {
                                Icon(AppIcons.PlayArrow, "播放歌单", tint = if (items.isNotEmpty()) colors.primary else colors.onSurfaceVariant)
                            }
                            if (pl.id != COMBINED_FAVORITES_ID) Box {
                                ActionIcon(onClick = { menuOpen = true }) {
                                    Icon(AppIcons.MoreVert, "歌单操作")
                                }
                                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                    DropdownMenuItem(
                                        text = { Text("导出为 M3U 歌单") },
                                        leadingIcon = { Icon(AppIcons.FileDownload, null, Modifier.size(17.dp)) },
                                        onClick = { menuOpen = false; onExportM3u(pl) },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("重命名") },
                                        leadingIcon = { Icon(AppIcons.Edit, null, Modifier.size(17.dp)) },
                                        onClick = { menuOpen = false; onRenameLocalPlaylist(pl) },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("删除歌单", color = colors.error) },
                                        leadingIcon = { Icon(AppIcons.DeleteOutline, null, Modifier.size(17.dp), tint = colors.error) },
                                        onClick = { menuOpen = false; onDeleteLocalPlaylist(pl) },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            MusicPlaylistScope.NETEASE, MusicPlaylistScope.KUGOU, MusicPlaylistScope.QQMUSIC -> {
                val pf = when (scope) {
                    MusicPlaylistScope.NETEASE -> MusicPlatform.NETEASE
                    MusicPlaylistScope.KUGOU -> MusicPlatform.KUGOU
                    else -> MusicPlatform.QQMUSIC
                }
                val palette = MusicBrandPalette.forPlatform(pf)
                val acc = accounts[pf] ?: MusicAccountRecord(pf)
                val list = userPlaylistsCache[pf]
                val isLoading = userPlaylistsLoading[pf] == true
                val err = userPlaylistsError[pf]

                if (!acc.configured || acc.state == MusicAccountState.EXPIRED) {
                    item {
                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = palette.softBg(dark),
                            border = BorderStroke(1.dp, palette.border(dark)),
                        ) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(18.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                MusicPlatformIcon(pf, size = 40.dp)
                                Text(
                                    if (acc.state == MusicAccountState.EXPIRED) "${pf.label}会话已过期" else "连接${pf.label}查看个人歌单",
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = palette.text(dark),
                                )
                                Muted("登录后即可同步你在${pf.label}创建与收藏的歌单，支持直接在线连播或存为综合歌单。", small = true)
                                PrimaryButton(onClick = { onOpenAccounts(pf) }) {
                                    Text(if (acc.state == MusicAccountState.EXPIRED) "重新登录" else "立即连接")
                                }
                            }
                        }
                    }
                } else {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Row(
                                    modifier = Modifier.weight(1f),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    MusicPlatformIcon(pf, size = 20.dp)
                                    Text(
                                        text = "${pf.label}歌单",
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    MusicMembershipBadge(acc.membership)
                                }
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (pf == MusicPlatform.QQMUSIC) {
                                        OutlineButton(
                                            onClick = {
                                                qqLinkError = null
                                                qqLinkDialogOpen = true
                                            },
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp),
                                        ) {
                                            Icon(AppIcons.Link, null, Modifier.size(14.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text("链接", fontSize = 12.sp)
                                        }
                                    }
                                    OutlineButton(
                                        onClick = { onRefreshOnlinePlaylists(pf) },
                                        enabled = !isLoading,
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp),
                                    ) { Text(if (isLoading) "同步中…" else "刷新", fontSize = 12.sp) }
                                }
                            }
                            val accountLine = listOfNotNull(
                                acc.nickname.takeIf(String::isNotBlank),
                                acc.accountHint.takeIf(String::isNotBlank),
                            ).joinToString(" · ")
                            if (accountLine.isNotEmpty()) {
                                Muted("当前账号：$accountLine", small = true)
                            } else if (pf == MusicPlatform.QQMUSIC && acc.state == MusicAccountState.VERIFIED) {
                                Muted("点「刷新」或打开账号管理「立即验活续期」可同步昵称与登录方式", small = true)
                            }
                        }
                    }
                    if (isLoading && list.isNullOrEmpty()) {
                        item {
                            Box(Modifier.fillMaxWidth().padding(vertical = 32.dp), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(color = palette.primary)
                            }
                        }
                    } else if (err != null) {
                        item {
                            Panel {
                                Text(err, color = colors.error, fontSize = 13.sp)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    TonalButton(onClick = { onRefreshOnlinePlaylists(pf) }) { Text("重试") }
                                    OutlineButton(onClick = { onOpenAccounts(pf) }) { Text("管理账号") }
                                }
                            }
                        }
                    } else if (list.isNullOrEmpty()) {
                        item { Empty(AppIcons.MusicNote, "暂无${pf.shortLabel}个人歌单") }
                    } else {
                        items(list, key = { "${it.source.code}:${it.id}" }) { pl ->
                            Panel {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .actionFeedback(label = "打开歌单 ${pl.name}") { onOpenOnlinePlaylist(pl) },
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    TrackCoverImage(
                                        coverUrl = pl.coverUrl,
                                        loadFallbackUrls = if (pl.source == MusicPlatform.NETEASE) {
                                            { loadPlaylistCoverFallbacks(pl) }
                                        } else null,
                                        accentArgb = palette.primary.value.toLong(),
                                        iconSize = 22.dp,
                                        decodePx = 160,
                                        modifier = Modifier.size(54.dp).clip(RoundedCornerShape(12.dp)),
                                    )
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        Text(pl.name, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        val meta = listOfNotNull(
                                            "${pl.trackCount} 首",
                                            pl.creator.ifBlank { null },
                                            pl.playCount?.takeIf { it > 0L }?.let { "${formatCountCompact(it)} 播放" },
                                        ).joinToString(" · ")
                                        Muted(meta, small = true)
                                    }
                                    Icon(AppIcons.KeyboardArrowRight, null, Modifier.size(20.dp), tint = colors.onSurfaceVariant)
                                }
                            }
                        }
                        if (pf == MusicPlatform.QQMUSIC && MusicOnlineProtocol.isQqEmptyDefaultOnly(list)) {
                            item(key = "qq-empty-hint") {
                                Panel {
                                    Muted(
                                        "当前仅检测到默认空歌单。若手机 QQ 音乐中已有自建/收藏歌单，可按以下排查：",
                                        small = true,
                                    )
                                    Muted(
                                        "• 核对登录方式：QQ 账号与微信登录在 QQ 音乐内是两套独立歌单资产\n" +
                                            "• 若刚新建或调整歌单隐私，点「刷新同步」或到账号管理执行「立即验活续期」\n" +
                                            "• 暂未显示列表时，可点「链接/ID 打开」粘贴歌单链接或纯数字 ID 直开",
                                        small = true,
                                    )
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        TonalButton(onClick = { onRefreshOnlinePlaylists(pf) }, enabled = !isLoading) {
                                            Text("刷新同步")
                                        }
                                        OutlineButton(onClick = {
                                            qqLinkError = null
                                            qqLinkDialogOpen = true
                                        }) {
                                            Icon(AppIcons.Link, null, Modifier.size(15.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text("链接/ID 打开")
                                        }
                                        OutlineButton(onClick = { onOpenAccounts(pf) }) {
                                            Text("检查/切换账号")
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (pf == MusicPlatform.QQMUSIC && qqDiagnostic != null) {
                        item(key = "qq-sync-diagnostic") {
                            Panel {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .actionFeedback(label = if (qqDiagExpanded) "收起同步诊断" else "展开同步诊断") {
                                            qqDiagExpanded = !qqDiagExpanded
                                        }
                                        .padding(vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Row(
                                        modifier = Modifier.weight(1f),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Icon(AppIcons.Info, null, Modifier.size(16.dp), tint = colors.onSurfaceVariant)
                                        Text(
                                            text = "同步诊断（已脱敏）",
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = colors.onSurface,
                                        )
                                    }
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        Muted(if (qqDiagExpanded) "收起" else "展开", small = true)
                                        Icon(
                                            AppIcons.ChevronRight,
                                            null,
                                            Modifier.size(18.dp).rotate(if (qqDiagExpanded) 90f else 0f),
                                            tint = colors.onSurfaceVariant,
                                        )
                                    }
                                }
                                if (qqDiagExpanded) {
                                    Text(
                                        text = qqDiagnostic.formatSummary(),
                                        fontSize = 11.5.sp,
                                        lineHeight = 16.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = colors.onSurfaceVariant,
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        OutlineButton(
                                            onClick = {
                                                val cm = context.getSystemService(ClipboardManager::class.java)
                                                cm?.setPrimaryClip(
                                                    ClipData.newPlainText(
                                                        "QQ 音乐同步诊断",
                                                        qqDiagnostic.formatSummary(),
                                                    ),
                                                )
                                                onNotify("已复制脱敏诊断信息")
                                            },
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                        ) {
                                            Text("复制诊断", fontSize = 12.sp)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    if (qqLinkDialogOpen) {
        AlertDialog(
            onDismissRequest = { if (!qqLinkBusy) qqLinkDialogOpen = false },
            containerColor = colors.surface,
            title = { Text("打开 QQ 音乐歌单") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Muted(
                        "支持粘贴 y.qq.com 歌单链接、分享文案或纯数字歌单 ID（解析时不发送登录 Cookie）。",
                        small = true,
                    )
                    OutlinedTextField(
                        value = qqLinkInput,
                        onValueChange = {
                            qqLinkInput = it
                            qqLinkError = null
                        },
                        label = { Text("歌单链接或 ID") },
                        placeholder = { Text("https://y.qq.com/n/ryqq/playlist/... 或纯数字 ID") },
                        maxLines = 3,
                        shape = HcShapes.small,
                        enabled = !qqLinkBusy,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    qqLinkError?.let { msg ->
                        Text(msg, color = colors.error, fontSize = 12.sp)
                    }
                }
            },
            confirmButton = {
                TonalButton(
                    enabled = !qqLinkBusy && qqLinkInput.isNotBlank(),
                    onClick = {
                        coroutineScope.launch {
                            qqLinkBusy = true
                            qqLinkError = null
                            val res = onResolveQqPlaylist(qqLinkInput)
                            qqLinkBusy = false
                            res.onSuccess { pl ->
                                qqLinkDialogOpen = false
                                qqLinkInput = ""
                                onOpenOnlinePlaylist(pl)
                            }.onFailure { ex ->
                                if (ex is CancellationException) throw ex
                                qqLinkError = ex.message ?: "未识别到有效的歌单链接或 ID"
                            }
                        }
                    },
                ) {
                    Text(if (qqLinkBusy) "解析中…" else "打开")
                }
            },
            dismissButton = {
                OutlineButton(
                    enabled = !qqLinkBusy,
                    onClick = { qqLinkDialogOpen = false },
                ) {
                    Text("取消")
                }
            },
        )
    }
}

/**
 * 歌单全屏列表上下边缘透明渐入渐出遮罩（参考助手页处理）：
 * 仅在对应方向存在可滚动内容时平滑启用离屏 alpha 遮罩，让歌曲卡片真正透明融入彩色流光背景，
 * 顶部穿过状态栏与悬浮圆键背后柔和渐隐，底部严格收敛于迷你播放条/手势区，正文清晰零白雾。
 */
@Composable
internal fun Modifier.playlistScrollEdgeFade(
    showTop: Boolean,
    showBottom: Boolean,
    topFadeHeight: Dp,
    bottomFadeHeight: Dp,
): Modifier {
    val animate = ValueAnimator.areAnimatorsEnabled()
    val topAlpha by animateFloatAsState(
        targetValue = if (showTop) 1f else 0f,
        animationSpec = tween(if (animate) 180 else 0),
        label = "歌单顶部渐隐",
    )
    val bottomAlpha by animateFloatAsState(
        targetValue = if (showBottom) 1f else 0f,
        animationSpec = tween(if (animate) 180 else 0),
        label = "歌单底部渐隐",
    )
    val active = (topAlpha > 0.01f && topFadeHeight > 0.dp) || (bottomAlpha > 0.01f && bottomFadeHeight > 0.dp)
    if (!active) return this
    return this
        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            val topPx = topFadeHeight.toPx().coerceAtMost(size.height * 0.45f)
            if (topAlpha > 0.01f && topPx > 0f) {
                drawRect(
                    brush = Brush.verticalGradient(
                        0.0f to Color.Black.copy(alpha = 1f - topAlpha),
                        0.46f to Color.Black.copy(alpha = 1f - 0.94f * topAlpha),
                        0.72f to Color.Black.copy(alpha = 1f - 0.68f * topAlpha),
                        0.90f to Color.Black.copy(alpha = 1f - 0.24f * topAlpha),
                        1.0f to Color.Black,
                        startY = 0f,
                        endY = topPx,
                    ),
                    topLeft = Offset.Zero,
                    size = Size(size.width, topPx),
                    blendMode = BlendMode.DstIn,
                )
            }
            val bottomPx = bottomFadeHeight.toPx().coerceAtMost(size.height * 0.35f)
            if (bottomAlpha > 0.01f && bottomPx > 0f) {
                val startY = (size.height - bottomPx).coerceAtLeast(0f)
                drawRect(
                    brush = Brush.verticalGradient(
                        0.0f to Color.Black,
                        0.22f to Color.Black.copy(alpha = 1f - 0.16f * bottomAlpha),
                        0.56f to Color.Black.copy(alpha = 1f - 0.68f * bottomAlpha),
                        0.84f to Color.Black.copy(alpha = 1f - 0.94f * bottomAlpha),
                        1.0f to Color.Black.copy(alpha = 1f - bottomAlpha),
                        startY = startY,
                        endY = size.height,
                    ),
                    topLeft = Offset(0f, startY),
                    size = Size(size.width, size.height - startY),
                    blendMode = BlendMode.DstIn,
                )
            }
        }
}

/** 歌单详情页左上角悬浮圆形返回按键（随普通列表滚动常驻）。 */
@Composable
internal fun BoxScope.PlaylistFloatingOverlayHeader(
    onBack: () -> Unit,
    backDescription: String = "返回歌单列表",
) {
    val colors = MaterialTheme.colorScheme
    val dark = LocalDark.current
    val backInteraction = remember { MutableInteractionSource() }
    val pillBg = appearanceSurface(colors.surface, if (dark) 0.78f else 0.88f)
    val liquid = LocalAppearance.current.effectiveMaterial == SurfaceMaterial.LIQUID
    val pillBorder = colors.outlineVariant.copy(alpha = if (dark) 0.72f else 0.82f)

    Row(
        modifier = Modifier
            .align(Alignment.TopStart)
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(start = 12.dp, end = 16.dp, top = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .pressMotion(backInteraction, pressedScale = 0.92f)
                .semantics {
                    role = Role.Button
                    contentDescription = backDescription
                }
                .clickable(
                    interactionSource = backInteraction,
                    indication = null,
                    onClick = onBack,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                shape = CircleShape,
                color = if (liquid) Color.Transparent else pillBg,
                border = BorderStroke(1.dp, pillBorder),
                shadowElevation = 5.dp,
                modifier = Modifier.size(40.dp),
            ) {
                val material = if (liquid) Modifier.systemMaterial(colors.surface, 0.88f, 20.dp) else Modifier
                Box(modifier = Modifier.fillMaxSize().then(material), contentAlignment = Alignment.Center) {
                    Icon(AppIcons.ArrowBack, null, Modifier.size(20.dp), tint = colors.onSurface)
                }
            }
        }

    }
}

/** 酷狗风格歌曲列表上方快捷操作栏：左侧曲数与非默认排序微标，右侧 + / ↑↓ / 批量管理图标键。 */
@Composable
internal fun PlaylistQuickActionToolbar(
    songCount: Int,
    sortMode: PlaylistSortMode,
    readOnlyOnline: Boolean,
    showAddButton: Boolean,
    showBatchButton: Boolean,
    onAdd: () -> Unit,
    onOpenSort: () -> Unit,
    onEnterBatch: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val nonDefaultSort = sortMode != PlaylistSortMode.MANUAL
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = "${songCount}首歌曲",
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            color = colors.onSurface,
            maxLines = 1,
            softWrap = false,
        )
        if (nonDefaultSort) {
            Surface(
                onClick = onOpenSort,
                shape = RoundedCornerShape(999.dp),
                color = colors.primaryContainer.copy(alpha = 0.78f),
                modifier = Modifier.padding(start = 2.dp),
            ) {
                Text(
                    text = sortMode.shortLabelFor(readOnlyOnline),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onPrimaryContainer,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                )
            }
        }
        Spacer(Modifier.weight(1f))
        if (showAddButton) {
            ActionIcon(onClick = onAdd, modifier = Modifier.size(40.dp)) {
                Icon(AppIcons.Add, "添加歌曲", Modifier.size(20.dp), tint = colors.onSurface)
            }
        }
        ActionIcon(
            onClick = onOpenSort,
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(if (nonDefaultSort) colors.primaryContainer.copy(alpha = 0.72f) else Color.Transparent),
        ) {
            Icon(
                AppIcons.ArrowUpDown,
                "排序方式",
                Modifier.size(19.dp),
                tint = if (nonDefaultSort) colors.primary else colors.onSurface,
            )
        }
        if (showBatchButton) {
            ActionIcon(onClick = onEnterBatch, modifier = Modifier.size(40.dp)) {
                Icon(AppIcons.Checklist, "批量与拖动排序", Modifier.size(20.dp), tint = colors.onSurface)
            }
        }
    }
}

private fun PlaylistSortMode.iconVector(): ImageVector = when (this) {
    PlaylistSortMode.MANUAL -> AppIcons.ListOrdered
    PlaylistSortMode.ADDED_DESC -> AppIcons.ClockArrowDown
    PlaylistSortMode.ADDED_ASC -> AppIcons.ClockArrowUp
    PlaylistSortMode.TITLE_ASC -> AppIcons.ArrowDownAZ
    PlaylistSortMode.ARTIST_ASC -> AppIcons.PersonOutline
    PlaylistSortMode.PLAY_COUNT_DESC -> AppIcons.ArrowDownWideNarrow
    PlaylistSortMode.PLAY_COUNT_ASC -> AppIcons.ArrowUpNarrowWide
}

/** 酷狗风格「排序方式」底部弹窗（本地歌单、综合歌单、综合收藏、在线歌单与本地曲库共用）。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlaylistSortBottomSheet(
    currentMode: PlaylistSortMode,
    readOnlyOnline: Boolean,
    showEditManualButton: Boolean,
    onSelect: (PlaylistSortMode) -> Unit,
    onEditManual: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val options = if (readOnlyOnline) PlaylistSortMode.onlineEntries else PlaylistSortMode.entries
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        dragHandle = null,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        containerColor = colors.surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding(),
        ) {
            Text(
                text = "排序方式",
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                color = colors.onSurface,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 20.dp, bottom = 10.dp),
            )
            options.forEachIndexed { idx, mode ->
                val selected = mode == currentMode
                val isDefault = mode == PlaylistSortMode.MANUAL
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 54.dp)
                        .clickable(role = Role.RadioButton) { onSelect(mode) }
                        .padding(horizontal = 20.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(
                        imageVector = mode.iconVector(),
                        contentDescription = null,
                        modifier = Modifier.size(21.dp),
                        tint = if (selected) colors.primary else colors.onSurface,
                    )
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        Text(
                            text = mode.labelFor(readOnlyOnline),
                            fontSize = 15.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (selected) colors.primary else colors.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (isDefault) {
                            Text(
                                text = "默认",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Medium,
                                color = if (selected) colors.primary else colors.onSurfaceVariant,
                                modifier = Modifier
                                    .border(
                                        width = 0.8.dp,
                                        color = if (selected) colors.primary.copy(alpha = 0.7f) else colors.outlineVariant,
                                        shape = RoundedCornerShape(4.dp),
                                    )
                                    .padding(horizontal = 4.dp, vertical = 1.dp),
                            )
                        }
                        if (selected) {
                            Icon(
                                imageVector = AppIcons.Check,
                                contentDescription = "当前选中",
                                modifier = Modifier.size(18.dp),
                                tint = colors.primary,
                            )
                        }
                    }
                    if (isDefault && showEditManualButton && onEditManual != null) {
                        Surface(
                            onClick = onEditManual,
                            shape = RoundedCornerShape(8.dp),
                            color = colors.surfaceVariant,
                        ) {
                            Text(
                                text = "编辑",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                color = colors.onSurface,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                            )
                        }
                    }
                }
                if (idx < options.lastIndex) {
                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 20.dp),
                        color = colors.outlineVariant.copy(alpha = 0.48f),
                    )
                }
            }
            HorizontalDivider(
                thickness = 6.dp,
                color = colors.surfaceVariant.copy(alpha = 0.55f),
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 54.dp)
                    .clickable(role = Role.Button, onClick = onDismiss),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "取消",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                    color = colors.onSurface,
                )
            }
        }
    }
}

/**
 * 本地 / 综合歌单与综合收藏详情页：
 * - 全屏沉浸穿透状态栏与底部手势区，顶部/底部柔和透明渐隐，左上角悬浮圆形返回键跟随；
 * - 默认按「先添加在后添加的下面」的手动序排列，手动拖动/单曲调序独立保存且不影响后续新歌置顶；
 * - 列表上方提供酷狗式 + / ↑↓ / 批量 快捷图标键，同时在每首歌 ⋮ 菜单提供置顶/上移/下移快捷键。
 */
@Composable
private fun LocalPlaylistDetailContent(
    playlist: LocalPlaylist,
    tracksById: Map<String, Entry>,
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
    onPlayAll: (List<PlayQueueItem>) -> Unit,
    onPlayItem: (PlayQueueItem, List<PlayQueueItem>) -> Unit,
    onInsertOneShot: (PlayQueueItem) -> Unit,
    onAppendToQueue: (List<PlayQueueItem>) -> Unit,
    onReorderEntries: (List<PlaylistEntryRef>) -> Unit,
    onChangeSortMode: (PlaylistSortMode) -> Unit,
    onNotify: (String) -> Unit,
    onRemoveEntries: (Set<String>) -> Unit,
    onAddSongs: () -> Unit,
    onAddSelectedToPlaylist: (List<PlaylistEntryRef>) -> Unit,
    onExportM3u: () -> Unit,
    onRename: () -> Unit,
    onToggleLocalFavorite: (Entry) -> Unit,
    onToggleOnlineFavorite: (OnlineMusicTrack) -> Unit,
    onEditLocalMeta: (Entry) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    val dark = LocalDark.current
    val favorites = playlist.id == COMBINED_FAVORITES_ID
    val sortMode = playlist.sortMode
    var sortSheetOpen by remember(playlist.id) { mutableStateOf(false) }
    var selectedKeys by remember(playlist.id) { mutableStateOf(setOf<String>()) }
    var pendingRemoval by remember(playlist.id) { mutableStateOf<Set<String>?>(null) }

    val manualPairs = remember(playlist, tracksById) {
        resolveOrderedPlaylistPairs(playlist, tracksById, sortMode = PlaylistSortMode.MANUAL)
    }
    val orderedPairs = remember(playlist, tracksById, playCounts, sortMode) {
        resolveOrderedPlaylistPairs(playlist, tracksById, playCounts, sortMode = sortMode)
    }
    var localPairs by remember(playlist.id) { mutableStateOf(orderedPairs) }
    val trackKeys = remember(localPairs) { localPairs.map { it.first.compositeKey } }
    val listState = rememberMusicEditingListState(batchMode, trackKeys)
    val showTopFade by remember(listState) { derivedStateOf { listState.canScrollBackward } }
    val showBottomFade by remember(listState) { derivedStateOf { listState.canScrollForward } }
    val statusTopDp = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val topHeaderHeight = statusTopDp + 58.dp
    val isManualSort = sortMode == PlaylistSortMode.MANUAL
    val canDragInBatch = batchMode && isManualSort && localPairs.size > 1

    val finishEditing = {
        onEditModeChange(false)
        selectedKeys = emptySet()
    }
    BackHandler(enabled = batchMode, onBack = finishEditing)

    val reorderState = rememberLazyDragReorderState(
        listState = listState,
        keys = trackKeys,
        onMove = { from, to -> localPairs = reorderListItem(localPairs, from, to) },
        onDragFinished = { onReorderEntries(localPairs.map { it.first }) },
    )

    LaunchedEffect(orderedPairs) {
        if (reorderState.draggingKey == null) {
            localPairs = orderedPairs
            val validKeys = orderedPairs.mapTo(hashSetOf()) { it.first.compositeKey }
            selectedKeys = selectedKeys.filterTo(linkedSetOf()) { it in validKeys }
        }
    }

    val applyMoveKeys: (Set<String>, BatchMoveDirection, Boolean) -> Unit = { targets, dir, switchToManual ->
        val base = if (switchToManual) manualPairs else localPairs
        val keys = base.map { it.first.compositeKey }
        val nextKeys = moveSelectedIdsInOrder(keys, targets, dir)
        val byKey = base.associateBy { it.first.compositeKey }
        val nextPairs = nextKeys.mapNotNull { byKey[it] }
        localPairs = nextPairs
        if (switchToManual && !isManualSort) {
            onChangeSortMode(PlaylistSortMode.MANUAL)
        }
        onReorderEntries(nextPairs.map { it.first })
        if (switchToManual && !isManualSort) {
            onNotify("已切回默认手动排序并置顶")
        }
    }

    val firstItem = localPairs.firstOrNull()?.second
    val queueItems = remember(localPairs) { localPairs.map { it.second } }

    Box(Modifier.fillMaxSize().clipToBounds()) {
        // 歌单详情页双色呼吸流光光效（全屏穿透状态栏与底部手势区）
        MusicRhythmBackdrop(
            mode = rhythmMode,
            playing = playback.isPlaying && playback.error == null,
            accentArgb = if (playback.trackId.isNotEmpty() && playback.accentArgb != 0L) playback.accentArgb else firstItem?.accentArgb ?: 0L,
            secondaryAccentArgb = if (playback.trackId.isNotEmpty() && playback.secondaryAccentArgb != 0L) playback.secondaryAccentArgb else firstItem?.secondaryAccentArgb ?: 0L,
            coverUrl = if (playback.trackId.isNotEmpty()) playback.coverUrl else firstItem?.coverUrl.orEmpty(),
            coverFile = if (playback.trackId.isNotEmpty()) playback.coverFile else firstItem?.coverFile.orEmpty(),
            modifier = Modifier.fillMaxSize(),
        )

        Column(Modifier.fillMaxSize()) {
            if (batchMode) {
                Surface(color = colors.surface) { Column { DetailBar(title = playlist.name, back = finishEditing) } }
                MusicBatchSelection(
                    selectedCount = selectedKeys.size,
                    total = localPairs.size,
                    onToggleAll = {
                        selectedKeys = if (selectedKeys.size == trackKeys.size) emptySet() else trackKeys.toSet()
                    },
                    onDone = finishEditing,
                    onManualSort = if (!isManualSort && localPairs.size > 1) {
                        { onChangeSortMode(PlaylistSortMode.MANUAL) }
                    } else null,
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
                    item(key = "local-playlist-header") {
                        Surface(
                            shape = RoundedCornerShape(22.dp),
                            color = appearanceSurface(colors.surface, if (dark) 0.86f else 0.92f),
                            border = BorderStroke(1.dp, colors.outlineVariant),
                        ) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                                ) {
                                    TrackCoverImage(
                                        coverFile = firstItem?.coverFile.orEmpty(),
                                        coverUrl = firstItem?.coverUrl.orEmpty(),
                                        fallbackCoverUrls = firstItem?.coverFallbackUrls.orEmpty(),
                                        accentArgb = firstItem?.accentArgb ?: 0L,
                                        iconSize = 28.dp,
                                        decodePx = 256,
                                        modifier = Modifier
                                            .size(72.dp)
                                            .clip(RoundedCornerShape(14.dp)),
                                    )
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(playlist.name, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        Muted(
                                            if (favorites) "${localPairs.size} 首" else
                                                (if (playlist.combined) "综合歌单" else "本地歌单") + " · ${localPairs.size} 首",
                                            small = true,
                                        )
                                    }
                                    var playlistMenuOpen by remember { mutableStateOf(false) }
                                    Box {
                                        ActionIcon(onClick = { playlistMenuOpen = true }) { Icon(AppIcons.MoreVert, "歌单操作") }
                                        DropdownMenu(expanded = playlistMenuOpen, onDismissRequest = { playlistMenuOpen = false }) {
                                            DropdownMenuItem(
                                                text = { Text("排序方式") },
                                                leadingIcon = { Icon(AppIcons.ArrowUpDown, null, Modifier.size(17.dp)) },
                                                onClick = {
                                                    playlistMenuOpen = false
                                                    sortSheetOpen = true
                                                },
                                            )
                                            if (localPairs.isNotEmpty()) {
                                                DropdownMenuItem(
                                                    text = { Text("编辑排序与批量管理") },
                                                    leadingIcon = { Icon(AppIcons.Checklist, null, Modifier.size(17.dp)) },
                                                    onClick = {
                                                        playlistMenuOpen = false
                                                        if (!isManualSort) onChangeSortMode(PlaylistSortMode.MANUAL)
                                                        onEditModeChange(true)
                                                        selectedKeys = emptySet()
                                                    },
                                                )
                                            }
                                            if (!favorites) {
                                                HorizontalDivider(color = colors.outlineVariant)
                                                DropdownMenuItem(
                                                    text = { Text("导出 M3U") },
                                                    leadingIcon = { Icon(AppIcons.FileDownload, null, Modifier.size(17.dp)) },
                                                    onClick = {
                                                        playlistMenuOpen = false
                                                        onExportM3u()
                                                    },
                                                )
                                                DropdownMenuItem(
                                                    text = { Text("重命名歌单") },
                                                    leadingIcon = { Icon(AppIcons.Edit, null, Modifier.size(17.dp)) },
                                                    onClick = {
                                                        playlistMenuOpen = false
                                                        onRename()
                                                    },
                                                )
                                            }
                                        }
                                    }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    PrimaryButton(
                                        onClick = { onPlayAll(queueItems) },
                                        enabled = queueItems.isNotEmpty(),
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                                        modifier = Modifier.weight(1.15f),
                                    ) {
                                        Icon(AppIcons.PlayArrow, null, Modifier.size(17.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("播放全部", fontSize = 13.sp, maxLines = 1)
                                    }
                                    if (!favorites) {
                                        TonalButton(
                                            onClick = onAddSongs,
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                                            modifier = Modifier.weight(1f),
                                        ) {
                                            Icon(AppIcons.Add, null, Modifier.size(16.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text("加歌曲", fontSize = 13.sp, maxLines = 1)
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (localPairs.isNotEmpty() || !favorites) {
                        item(key = "local-playlist-toolbar") {
                            PlaylistQuickActionToolbar(
                                songCount = localPairs.size,
                                sortMode = sortMode,
                                readOnlyOnline = false,
                                showAddButton = !favorites,
                                showBatchButton = localPairs.isNotEmpty(),
                                onAdd = onAddSongs,
                                onOpenSort = { sortSheetOpen = true },
                                onEnterBatch = {
                                    onEditModeChange(true)
                                    selectedKeys = emptySet()
                                },
                            )
                        }
                    }

                }

                if (localPairs.isEmpty()) {
                    item(key = "local-playlist-empty") {
                        Empty(
                            AppIcons.MusicNote,
                            if (favorites) "还没有收藏歌曲" else "歌单还是空的",
                            action = if (favorites) null else "添加歌曲",
                            onClick = onAddSongs,
                        )
                    }
                }

                itemsIndexed(localPairs, key = { _, pair -> pair.first.compositeKey }) { idx, (ref, item) ->
                    val current = playback.source == item.source && playback.trackId == item.trackId
                    val isPlaybackError = current && playback.error != null
                    val localEntry = if (item.isLocal) tracksById[item.trackId] else null
                    val isFav = if (localEntry != null) localEntry.flag else item.compositeKey in onlineFavorites
                    val checked = ref.compositeKey in selectedKeys
                    var menuOpen by remember { mutableStateOf(false) }
                    val itemPalette = MusicBrandPalette.forSource(item.source)
                    val baseSurface = colors.surface.copy(alpha = if (dark) 0.88f else 0.94f)
                    val rowBg = rememberAnimatedBrandColor(
                        target = when {
                            reorderState.isDragging(ref.compositeKey) -> colors.surfaceVariant
                            current -> itemPalette.selectedBg(dark, colors.surface)
                            batchMode && checked -> itemPalette.checkedBg(dark, colors.surface)
                            else -> baseSurface
                        },
                        label = "歌单歌曲背景",
                    )
                    val rowBorder = rememberAnimatedBrandColor(
                        target = when {
                            current -> itemPalette.selectedBorder(dark)
                            batchMode && checked -> itemPalette.border(dark)
                            else -> colors.outlineVariant
                        },
                        label = "歌单歌曲边框",
                    )

                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = rowBg,
                        border = BorderStroke(if (current || (batchMode && checked)) 1.3.dp else 1.dp, rowBorder),
                        modifier = Modifier
                            .fillMaxWidth()
                            .dragReorderItem(reorderState, ref.compositeKey),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .actionFeedback(
                                    label = if (batchMode) "选择 ${item.title}" else "播放 ${item.title}",
                                    longLabel = "批量与拖动排序",
                                    longClick = if (batchMode) null else ({
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        onEditModeChange(true)
                                        selectedKeys = emptySet()
                                    }),
                                ) {
                                    if (batchMode) {
                                        selectedKeys = if (checked) selectedKeys - ref.compositeKey else selectedKeys + ref.compositeKey
                                    } else {
                                        onPlayItem(item, queueItems)
                                    }
                                }
                                .musicCurrentStripe(active = !batchMode && current, color = itemPalette.primary)
                                .padding(start = if (batchMode) 4.dp else 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (batchMode) {
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = {
                                        selectedKeys = if (checked) selectedKeys - ref.compositeKey else selectedKeys + ref.compositeKey
                                    },
                                    colors = CheckboxDefaults.colors(checkedColor = itemPalette.primary),
                                )
                            }
                            TrackCoverImage(
                                coverFile = item.coverFile,
                                coverUrl = item.coverUrl,
                                fallbackCoverUrls = item.coverFallbackUrls,
                                accentArgb = item.accentArgb,
                                iconSize = 17.dp,
                                decodePx = 128,
                                modifier = Modifier.size(42.dp).clip(RoundedCornerShape(10.dp)),
                            )
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    if (current) {
                                        Icon(
                                            AppIcons.AudioLines,
                                            contentDescription = null,
                                            modifier = Modifier.size(14.dp),
                                            tint = itemPalette.text(dark),
                                        )
                                    }
                                    Text(
                                        item.title,
                                        fontSize = 14.sp,
                                        fontWeight = if (current) FontWeight.Bold else FontWeight.SemiBold,
                                        color = if (current) itemPalette.text(dark) else colors.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                }
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        text = if (isPlaybackError) playback.error.orEmpty() else (localEntry?.trackArtistDisplay() ?: item.artist.ifBlank { "未知歌手" }),
                                        fontSize = 12.sp,
                                        color = if (isPlaybackError) colors.error else colors.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                    if (playlist.combined && !isPlaybackError) MusicSourceIcon(item.source, size = 12.dp)
                                }
                            }
                            if (batchMode) {
                                if (canDragInBatch) {
                                    Box(
                                        modifier = Modifier
                                            .size(width = 44.dp, height = 42.dp)
                                            .dragReorderHandle(reorderState, ref.compositeKey),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(AppIcons.Menu, "按住拖动排序", Modifier.size(19.dp), tint = colors.onSurfaceVariant)
                                    }
                                }
                            } else {
                                ActionIcon(onClick = { onPlayItem(item, queueItems) }, modifier = Modifier.size(40.dp)) {
                                    Icon(
                                        AppIcons.PlayArrow,
                                        "播放歌曲",
                                        Modifier.size(19.dp),
                                        tint = if (current) itemPalette.text(dark) else colors.onSurfaceVariant,
                                    )
                                }
                                ActionIcon(
                                    onClick = {
                                        if (localEntry != null) onToggleLocalFavorite(localEntry)
                                        else ref.snapshot?.let(onToggleOnlineFavorite)
                                    },
                                    modifier = Modifier.size(40.dp),
                                ) {
                                    Icon(
                                        if (isFav) AppIcons.Favorite else AppIcons.FavoriteBorder,
                                        if (isFav) "取消收藏" else "收藏",
                                        Modifier.size(16.dp),
                                        tint = if (isFav) favoriteHeartColor(ref.source, LocalDark.current) else colors.onSurfaceVariant,
                                    )
                                }
                                Box {
                                    ActionIcon(onClick = { menuOpen = true }, modifier = Modifier.size(40.dp)) {
                                        Icon(AppIcons.MoreVert, "更多歌曲操作", Modifier.size(19.dp), tint = colors.onSurfaceVariant)
                                    }
                                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                        DropdownMenuItem(
                                            text = { Text("下一首插播") },
                                            leadingIcon = { Icon(AppIcons.SkipNext, null, Modifier.size(17.dp)) },
                                            onClick = { menuOpen = false; onInsertOneShot(item) },
                                        )
                                        DropdownMenuItem(
                                            text = { Text("加入播放队列") },
                                            leadingIcon = { Icon(AppIcons.Checklist, null, Modifier.size(17.dp)) },
                                            onClick = { menuOpen = false; onAppendToQueue(listOf(item)) },
                                        )
                                        if (localPairs.size > 1) {
                                            val showPinTop = !isManualSort || idx > 0
                                            val showMoveUp = isManualSort && idx > 0
                                            val showMoveDown = isManualSort && idx < localPairs.lastIndex
                                            if (showPinTop || showMoveUp || showMoveDown) {
                                                HorizontalDivider(color = colors.outlineVariant)
                                                if (showPinTop) {
                                                    DropdownMenuItem(
                                                        text = { Text(if (!isManualSort) "置顶（切为手动序）" else "置顶") },
                                                        leadingIcon = { Icon(AppIcons.ArrowUpToLine, null, Modifier.size(17.dp)) },
                                                        onClick = {
                                                            menuOpen = false
                                                            applyMoveKeys(setOf(ref.compositeKey), BatchMoveDirection.TOP, !isManualSort)
                                                        },
                                                    )
                                                }
                                                if (showMoveUp) {
                                                    DropdownMenuItem(
                                                        text = { Text("上移") },
                                                        leadingIcon = { Icon(AppIcons.ArrowUpward, null, Modifier.size(17.dp)) },
                                                        onClick = {
                                                            menuOpen = false
                                                            applyMoveKeys(setOf(ref.compositeKey), BatchMoveDirection.UP, false)
                                                        },
                                                    )
                                                }
                                                if (showMoveDown) {
                                                    DropdownMenuItem(
                                                        text = { Text("下移") },
                                                        leadingIcon = { Icon(AppIcons.ArrowDownward, null, Modifier.size(17.dp)) },
                                                        onClick = {
                                                            menuOpen = false
                                                            applyMoveKeys(setOf(ref.compositeKey), BatchMoveDirection.DOWN, false)
                                                        },
                                                    )
                                                }
                                            }
                                        }
                                        if (localEntry != null) {
                                            HorizontalDivider(color = colors.outlineVariant)
                                            DropdownMenuItem(
                                                text = { Text("编辑歌曲信息") },
                                                leadingIcon = { Icon(AppIcons.Edit, null, Modifier.size(17.dp)) },
                                                onClick = { menuOpen = false; onEditLocalMeta(localEntry) },
                                            )
                                        }
                                        HorizontalDivider(color = colors.outlineVariant)
                                        DropdownMenuItem(
                                            text = { Text(if (favorites) "取消收藏" else "从歌单移除", color = colors.error) },
                                            leadingIcon = { Icon(AppIcons.DeleteOutline, null, Modifier.size(17.dp), tint = colors.error) },
                                            onClick = { menuOpen = false; pendingRemoval = setOf(ref.compositeKey) },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (batchMode) {
                val selectedPairs = localPairs.filter { it.first.compositeKey in selectedKeys }
                MusicBatchDock(
                    bottomSafe = bottomSafe,
                    hasSelection = selectedPairs.isNotEmpty(),
                    actions = listOf(
                        MusicBatchAction("加入队列", AppIcons.Checklist) {
                            onAppendToQueue(selectedPairs.map { it.second })
                            finishEditing()
                        },
                        MusicBatchAction("加歌单", AppIcons.Add) {
                            onAddSelectedToPlaylist(selectedPairs.map { it.first })
                        },
                        MusicBatchAction(
                            if (favorites) "取消收藏" else "移除", AppIcons.DeleteOutline, destructive = true,
                        ) { pendingRemoval = selectedKeys },
                    ),
                    moreActions = if (canDragInBatch) musicBatchMoveActions { applyMoveKeys(selectedKeys, it, false) }
                    else emptyList(),
                )
            }
        }
        if (!batchMode) PlaylistFloatingOverlayHeader(onBack = onBack)
    }

    if (sortSheetOpen) {
        PlaylistSortBottomSheet(
            currentMode = sortMode,
            readOnlyOnline = false,
            showEditManualButton = localPairs.isNotEmpty(),
            onSelect = { next ->
                onChangeSortMode(next)
                sortSheetOpen = false
            },
            onEditManual = {
                sortSheetOpen = false
                if (!isManualSort) onChangeSortMode(PlaylistSortMode.MANUAL)
                onEditModeChange(true)
                selectedKeys = emptySet()
            },
            onDismiss = { sortSheetOpen = false },
        )
    }

    pendingRemoval?.let { keys ->
        val action = if (favorites) "取消收藏" else "从歌单移除"
        val songs = localPairs.mapNotNull { (ref, item) -> item.takeIf { ref.compositeKey in keys } }
        AlertDialog(
            onDismissRequest = { pendingRemoval = null },
            title = { Text(if (keys.size == 1) "$action？" else "$action ${keys.size} 首歌曲？") },
            text = {
                MusicRemovalDetails(
                    items = songs,
                    playlistName = playlist.name,
                    impact = if (favorites) "仅取消收藏，原歌曲和其他歌单会保留。"
                    else "仅从「${playlist.name}」移除，曲库和手机中的原音频文件会保留。",
                )
            },
            confirmButton = {
                LinkButton(onClick = {
                    pendingRemoval = null
                    onRemoveEntries(keys)
                    finishEditing()
                }) { Text(if (favorites) "取消收藏" else "移除", color = colors.error) }
            },
            dismissButton = { LinkButton(onClick = { pendingRemoval = null }) { Text("取消") } },
        )
    }
}

@Composable
private fun LocalTrackLyricsSearchDialog(track: Entry, model: WorkbenchModel, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var keyword by rememberSaveable(track.id) {
        mutableStateOf(listOf(track.title, track.tag).filter(String::isNotBlank).joinToString(" ").take(120))
    }
    var platform by remember(track.id) { mutableStateOf(MusicPlatform.NETEASE) }
    var results by remember(track.id) { mutableStateOf<List<OnlineMusicTrack>>(emptyList()) }
    var selected by remember(track.id) { mutableStateOf<OnlineMusicTrack?>(null) }
    var searching by remember { mutableStateOf(false) }
    var applying by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    val busy = searching || applying
    fun clearResults() {
        results = emptyList()
        selected = null
        status = ""
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("搜索在线歌词") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("点搜索后，关键词会发送给所选音源。请选择与本地录音相同的版本。", style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    MusicPlatform.entries.forEach { item ->
                        ChoiceChip(
                            selected = platform == item,
                            onClick = { if (platform != item) { platform = item; clearResults() } },
                            label = { Text(item.shortLabel) },
                            enabled = !busy,
                        )
                    }
                }
                OutlinedTextField(
                    value = keyword,
                    onValueChange = { keyword = it.take(120); clearResults() },
                    label = { Text("歌名和歌手") },
                    singleLine = true,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (results.isNotEmpty()) {
                    LazyColumn(Modifier.heightIn(max = 232.dp)) {
                        items(results, key = { it.compositeKey }) { song ->
                            val isSelected = selected == song
                            ListItem(
                                headlineContent = { Text(song.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                supportingContent = {
                                    Text(
                                        listOfNotNull(song.artist, song.album,
                                            song.durationMs.takeIf { it > 0 }?.let { formatPlaytime(it.toInt()) })
                                            .filter(String::isNotBlank).joinToString(" · "),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                leadingContent = { RadioButton(selected = isSelected, onClick = null) },
                                modifier = Modifier.clickable(enabled = !busy, role = Role.RadioButton) {
                                    selected = song
                                    status = ""
                                },
                            )
                        }
                    }
                }
                if (status.isNotBlank()) Text(status, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            if (selected != null) {
                TextButton(enabled = !busy, onClick = {
                    val match = selected ?: return@TextButton
                    applying = true
                    status = "正在读取歌词…"
                    scope.launch {
                        try {
                            val error = model.applyOnlineLyricsToLocal(track, match)
                            if (error == null) onDismiss() else status = error
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            status = "无法保存歌词，请重试"
                        } finally {
                            applying = false
                        }
                    }
                }) { Text("使用此版本") }
            }
            TextButton(enabled = !busy && keyword.isNotBlank(), onClick = {
                searching = true
                clearResults()
                status = "正在搜索…"
                scope.launch {
                    val result = model.searchOnlineMusic(platform, keyword.trim())
                    result.exceptionOrNull()?.let { if (it is CancellationException) throw it }
                    results = result.getOrNull()?.songs.orEmpty().distinctBy { it.compositeKey }.take(10)
                    status = when {
                        result.isFailure -> "无法连接${platform.label}。可重试或切换音源。"
                        results.isEmpty() -> "没有找到歌曲，可调整关键词或切换音源。"
                        else -> ""
                    }
                    searching = false
                }
            }) { Text("搜索") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
    )
}

@Composable
private fun TrackMetadataEditorDialog(
    track: Entry,
    hasLyrics: Boolean,
    onSave: (title: String, artist: String, album: String, year: String, genre: String) -> Unit,
    onPickCover: () -> Unit,
    onResetCover: () -> Unit,
    onRescanTag: () -> Unit,
    onImportLrc: () -> Unit,
    onEditLyrics: () -> Unit,
    onRelink: () -> Unit,
    onDismiss: () -> Unit,
) {
    val meta = remember(track.parent) { track.trackMeta() }
    var title by rememberSaveable(track.id) { mutableStateOf(track.title) }
    var artist by rememberSaveable(track.id) { mutableStateOf(track.tag) }
    var album by rememberSaveable(track.id) { mutableStateOf(meta.album) }
    var year by rememberSaveable(track.id) { mutableStateOf(meta.year) }
    var genre by rememberSaveable(track.id) { mutableStateOf(meta.genre) }
    val techSummary = remember(meta) { meta.techBadgeSummary() }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("歌曲详情与编辑") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    TrackCoverImage(
                        coverFile = meta.coverFile,
                        accentArgb = meta.accentArgb,
                        iconSize = 22.dp,
                        decodePx = 180,
                        modifier = Modifier
                            .size(56.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(onClick = onPickCover),
                    )
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Muted("时长：${if (track.amount > 0L) formatPlaytime(track.amount.toInt()) else "未知"}", small = true)
                        if (techSummary.isNotBlank()) Muted("参数：$techSummary", small = true)
                        if (meta.albumArtist.isNotBlank()) Muted("专辑艺人：${meta.albumArtist}", small = true)
                        if (meta.fileName.isNotBlank()) Muted("文件：${meta.fileName}", small = true)
                        if (meta.folderLabel.isNotBlank()) Muted("目录：${meta.folderLabel}", small = true)
                        Muted(if (hasLyrics) "歌词：已关联" else "歌词：暂无", small = true)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TonalButton(
                        onClick = onPickCover,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    ) { Text("更换封面", fontSize = 12.sp) }
                    if (meta.coverEdited) {
                        OutlineButton(
                            onClick = onResetCover,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        ) { Text("恢复原封面", fontSize = 12.sp) }
                    }
                    OutlineButton(
                        onClick = onRescanTag,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    ) { Text("重读标签", fontSize = 12.sp) }
                }
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it.take(120) },
                    label = { Text("歌名") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = artist,
                    onValueChange = { artist = it.take(120) },
                    label = { Text("歌手") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = album,
                    onValueChange = { album = it.take(120) },
                    label = { Text("专辑（可选）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = year,
                        onValueChange = { year = it.take(16) },
                        label = { Text("年份") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = genre,
                        onValueChange = { genre = it.take(48) },
                        label = { Text("流派") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    LinkButton(onClick = onImportLrc, contentPadding = PaddingValues(horizontal = 6.dp)) { Text("导入LRC", fontSize = 12.sp) }
                    LinkButton(onClick = onEditLyrics, contentPadding = PaddingValues(horizontal = 6.dp)) { Text("编辑歌词", fontSize = 12.sp) }
                    LinkButton(onClick = onRelink, contentPadding = PaddingValues(horizontal = 6.dp)) { Text("重选文件", fontSize = 12.sp) }
                }
            }
        },
        confirmButton = {
            LinkButton(
                enabled = title.isNotBlank(),
                onClick = { onSave(title, artist, album, year, genre) },
            ) { Text("保存") }
        },
        dismissButton = {
            LinkButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

@Composable
private fun LyricsEditorDialog(
    trackTitle: String,
    initialText: String,
    dismiss: () -> Unit,
    save: (String) -> Unit,
) {
    var content by rememberSaveable(trackTitle, initialText) { mutableStateOf(initialText) }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("编辑歌词 · $trackTitle", maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            OutlinedTextField(
                value = content,
                onValueChange = { content = it.take(32_000) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("LRC 或纯文本歌词") },
                minLines = 6,
                maxLines = 10,
            )
        },
        confirmButton = { LinkButton(onClick = { save(content) }) { Text("保存") } },
        dismissButton = {
            Row {
                if (initialText.isNotEmpty()) {
                    LinkButton(onClick = { save("") }) { Text("清空", color = MaterialTheme.colorScheme.error) }
                }
                LinkButton(onClick = dismiss) { Text("取消") }
            }
        },
    )
}

@Composable
private fun AddToPlaylistDialog(
    playlists: List<LocalPlaylist>,
    trackCount: Int,
    hasOnlineItems: Boolean,
    onPickPlaylist: (LocalPlaylist) -> Unit,
    onCreateAndAdd: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var newName by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("添加 $trackCount 首到歌单") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (hasOnlineItems) {
                    Muted("包含在线曲目时，目标歌单将自动升级为支持跨平台混编的综合歌单。", small = true)
                }
                if (playlists.isNotEmpty()) {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 200.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(playlists, key = { it.id }) { pl ->
                            OutlineButton(
                                onClick = { onPickPlaylist(pl) },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    "${pl.name}（${pl.totalCount} 首" + (if (pl.combined) " · 综合" else "") + "）",
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it.take(60) },
                    label = { Text(if (hasOnlineItems) "或新建综合歌单并加入" else "或新建本地歌单并加入") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            if (newName.isNotBlank()) {
                LinkButton(onClick = { onCreateAndAdd(newName) }) { Text("新建并加入") }
            }
        },
        dismissButton = { LinkButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
internal fun PlaylistNameDialog(
    title: String,
    initialName: String,
    confirmLabel: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by rememberSaveable(title, initialName) { mutableStateOf(initialName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(60) },
                label = { Text("歌单名称") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            LinkButton(enabled = name.isNotBlank(), onClick = { onConfirm(name) }) { Text(confirmLabel) }
        },
        dismissButton = { LinkButton(onClick = onDismiss) { Text("取消") } },
    )
}
