package com.hourchord.android

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun PlaylistTrackPickerDialog(
    playlist: LocalPlaylist,
    allTracks: List<Entry>,
    accounts: Map<MusicPlatform, MusicAccountRecord>,
    loadPlaylists: suspend (MusicPlatform) -> Result<List<OnlinePlaylist>>,
    loadDetails: suspend (OnlinePlaylist) -> Result<OnlinePlaylistDetail>,
    onConfirm: (List<PlaylistEntryRef>) -> Unit,
    onDismiss: () -> Unit,
) {
    val existing = remember(playlist) { playlist.resolvedEntries().mapTo(hashSetOf()) { it.compositeKey } }
    var sourceCode by rememberSaveable(playlist.id) { mutableStateOf(MusicTrackSource.LOCAL.code) }
    val platform = MusicPlatform.fromCode(sourceCode)
    val account = platform?.let(accounts::get)
    val picked = remember(playlist.id) { mutableStateMapOf<String, PlaylistEntryRef>() }
    val selectionOrder = remember(playlist.id) { mutableStateListOf<String>() }
    var active by remember(platform, account?.revision) { mutableStateOf<OnlinePlaylist?>(null) }
    var retry by remember(platform, active) { mutableIntStateOf(0) }
    var onlineLists by remember(platform, account?.revision) { mutableStateOf<Result<List<OnlinePlaylist>>?>(null) }
    var details by remember(active, account?.revision) { mutableStateOf<Result<OnlinePlaylistDetail>?>(null) }

    LaunchedEffect(platform, account?.revision, account?.needsLogin, active, retry) {
        val currentPlatform = platform ?: return@LaunchedEffect
        if (account?.needsLogin != false) return@LaunchedEffect
        val list = active
        if (list == null) {
            if (onlineLists == null || retry > 0) onlineLists = loadPlaylists(currentPlatform)
        } else {
            details = loadDetails(list)
        }
    }

    val localRows = remember(allTracks, existing) {
        allTracks.mapNotNull { track ->
            val ref = PlaylistEntryRef(MusicTrackSource.LOCAL, track.id)
            if (ref.compositeKey in existing) null else PlaylistPickerRow(ref, track.title, track.trackArtistDisplay())
        }
    }
    val onlineRows = remember(details, existing) {
        details?.getOrNull()?.songs.orEmpty().distinctBy { it.compositeKey }.mapNotNull { track ->
            if (track.compositeKey in existing) null
            else PlaylistPickerRow(PlaylistEntryRef(track.source, track.id, track), track.title, track.artist)
        }
    }
    val rows = if (platform == null) localRows else onlineRows
    val selected = selectionOrder.mapNotNull { picked[it] }.filterNot { it.compositeKey in existing }
    val toggle: (PlaylistEntryRef) -> Unit = { entry ->
        val key = entry.compositeKey
        if (picked.remove(key) != null) selectionOrder.remove(key)
        else {
            picked[key] = entry
            selectionOrder.add(key)
        }
    }
    val backOrDismiss = { if (active != null) active = null else onDismiss() }
    val dark = LocalDark.current
    val colors = MaterialTheme.colorScheme

    AlertDialog(
        onDismissRequest = backOrDismiss,
        title = { Text("向「${playlist.name}」添加歌曲", maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            BackHandler(enabled = active != null) { active = null }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (playlist.combined) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        item {
                            val localPalette = MusicBrandPalette.local
                            val activeLocal = platform == null
                            val chipBg = rememberAnimatedBrandColor(if (activeLocal) localPalette.softBg(dark) else colors.surface, "本地选曲来源背景")
                            val chipBorder = rememberAnimatedBrandColor(if (activeLocal) localPalette.primary else colors.outlineVariant, "本地选曲来源边框")
                            val chipText = rememberAnimatedBrandColor(if (activeLocal) localPalette.text(dark) else colors.onSurface, "本地选曲来源文字")
                            Surface(
                                onClick = { sourceCode = MusicTrackSource.LOCAL.code },
                                shape = RoundedCornerShape(999.dp),
                                color = chipBg,
                                border = BorderStroke(if (activeLocal) 1.3.dp else 1.dp, chipBorder),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    MusicSourceIcon(MusicTrackSource.LOCAL)
                                    Text(
                                        "本地曲库",
                                        fontSize = 12.sp,
                                        fontWeight = if (activeLocal) FontWeight.Bold else FontWeight.Medium,
                                        color = chipText,
                                    )
                                }
                            }
                        }
                        items(MusicPlatform.entries, key = { it.code }) { provider ->
                            val pfPalette = MusicBrandPalette.forPlatform(provider)
                            val activePf = platform == provider
                            val chipBg = rememberAnimatedBrandColor(if (activePf) pfPalette.softBg(dark) else colors.surface, "平台选曲来源背景")
                            val chipBorder = rememberAnimatedBrandColor(if (activePf) pfPalette.primary else colors.outlineVariant, "平台选曲来源边框")
                            val chipText = rememberAnimatedBrandColor(if (activePf) pfPalette.text(dark) else colors.onSurface, "平台选曲来源文字")
                            Surface(
                                onClick = { sourceCode = provider.code },
                                shape = RoundedCornerShape(999.dp),
                                color = chipBg,
                                border = BorderStroke(if (activePf) 1.3.dp else 1.dp, chipBorder),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    MusicPlatformIcon(provider, size = 15.dp)
                                    Text(
                                        provider.shortLabel,
                                        fontSize = 12.sp,
                                        fontWeight = if (activePf) FontWeight.Bold else FontWeight.Medium,
                                        color = chipText,
                                    )
                                }
                            }
                        }
                    }
                }

                active?.let { list ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ActionIcon(onClick = { active = null }, modifier = Modifier.size(36.dp)) {
                            Icon(AppIcons.ArrowBack, "返回在线歌单")
                        }
                        Text(
                            list.name,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        val unpicked = rows.filter { it.entry.compositeKey !in picked }
                        if (unpicked.isNotEmpty()) LinkButton(onClick = { unpicked.asReversed().forEach { toggle(it.entry) } }) {
                            Text("全选")
                        }
                    }
                    if (details?.getOrNull()?.complete == false) {
                        Text(details?.getOrNull()?.notice.orEmpty(), fontSize = 12.sp)
                    }
                }

                val result = if (active == null) onlineLists else details
                when {
                    platform != null && account?.needsLogin != false ->
                        Text("请先在音乐账号中连接${platform.shortLabel}。")
                    platform != null && result == null ->
                        Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                        }
                    platform != null && result?.isFailure == true -> {
                        Text(result.exceptionOrNull()?.message ?: "暂时无法读取在线歌单")
                        LinkButton(onClick = {
                            if (active == null) onlineLists = null else details = null
                            retry++
                        }) { Text("重试") }
                    }
                    platform != null && active == null -> {
                        val lists = onlineLists?.getOrNull().orEmpty()
                        if (lists.isEmpty()) Text("这个账号暂无歌单") else LazyColumn(Modifier.heightIn(max = 290.dp)) {
                            items(lists, key = { it.id }) { list ->
                                Row(
                                    Modifier.fillMaxWidth().clickable { active = list }.padding(vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    TrackCoverImage(coverUrl = list.coverUrl, modifier = Modifier.size(32.dp))
                                    Text(list.name, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("${list.trackCount} 首", fontSize = 12.sp)
                                    Icon(AppIcons.KeyboardArrowRight, null, Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                    rows.isEmpty() -> Text("暂无可添加的歌曲")
                    else -> LazyColumn(Modifier.heightIn(max = 290.dp)) {
                        items(rows, key = { it.entry.compositeKey }) { row ->
                            val rowPalette = MusicBrandPalette.forSource(row.entry.source)
                            val isPicked = row.entry.compositeKey in picked
                            val rowBg = rememberAnimatedBrandColor(
                                target = if (isPicked) rowPalette.checkedBg(dark, colors.surface) else Color.Transparent,
                                label = "选曲行背景",
                            )
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(rowBg)
                                    .clickable { toggle(row.entry) },
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(
                                    checked = isPicked,
                                    onCheckedChange = { toggle(row.entry) },
                                    colors = CheckboxDefaults.colors(checkedColor = rowPalette.primary),
                                )
                                Column(Modifier.weight(1f).padding(vertical = 5.dp, horizontal = 2.dp)) {
                                    Text(
                                        text = row.title,
                                        fontSize = 14.sp,
                                        fontWeight = if (isPicked) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (isPicked) rowPalette.text(dark) else colors.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        row.artist.ifBlank { "未知歌手" },
                                        fontSize = 12.sp,
                                        color = colors.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            LinkButton(enabled = selected.isNotEmpty(), onClick = { onConfirm(selected) }) {
                Text("加入（${selected.size}）")
            }
        },
        dismissButton = { LinkButton(onClick = onDismiss) { Text("取消") } },
    )
}

private data class PlaylistPickerRow(val entry: PlaylistEntryRef, val title: String, val artist: String)
