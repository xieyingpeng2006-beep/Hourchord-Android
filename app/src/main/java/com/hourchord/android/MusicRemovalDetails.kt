package com.hourchord.android

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal data class MusicRemovalSummary(val total: Int, val lines: List<String>, val remainingLabel: String?)

internal fun musicRemovalSummary(items: List<PlayQueueItem>): MusicRemovalSummary =
    MusicRemovalSummary(
        total = items.size,
        lines = items.take(5).map { "${it.title} · ${it.removalArtist()} · ${it.removalSource()}" },
        remainingLabel = if (items.size > 5) "等共 ${items.size} 首" else null,
    )

internal fun affectedMusicPlaylists(playlists: List<LocalPlaylist>, localIds: Set<String>): Int =
    playlists.count { list -> list.resolvedEntries().any { it.source == MusicTrackSource.LOCAL && it.id in localIds } }

private fun PlayQueueItem.removalArtist() = artist.ifBlank { "未知歌手" }
private fun PlayQueueItem.removalSource() = if (isLocal) "本地" else source.label

@Composable
internal fun MusicRemovalDetails(
    items: List<PlayQueueItem>,
    impact: String,
    playlistName: String? = null,
    localTrack: Entry? = null,
    affectedPlaylists: Int = 0,
) {
    val summary = musicRemovalSummary(items)
    Column(
        Modifier.fillMaxWidth().heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (playlistName != null) Muted("所属歌单 · $playlistName", small = true)
        if (items.size == 1) {
            val song = items.single()
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TrackCoverImage(
                    coverFile = song.coverFile, coverUrl = song.coverUrl,
                    fallbackCoverUrls = song.coverFallbackUrls, accentArgb = song.accentArgb,
                    modifier = Modifier.size(52.dp).clip(RoundedCornerShape(10.dp)), decodePx = 160,
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(song.title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    Muted(song.removalArtist(), small = true)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        MusicSourceIcon(song.source, 13.dp)
                        Muted(song.removalSource(), small = true)
                    }
                }
            }
            if (song.album.isNotBlank()) Muted("专辑 · ${song.album}", small = true)
            if (localTrack != null) {
                val meta = localTrack.trackMeta()
                val specs = listOfNotNull(
                    meta.format.takeIf(String::isNotBlank),
                    song.durationMs.takeIf { it > 0 }?.let { formatPlaytime(it.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()) },
                    meta.fileSizeBytes.takeIf { it > 0 }?.let(::formatByteSize),
                ).joinToString(" · ")
                if (specs.isNotBlank()) Muted(specs, small = true)
            }
        } else {
            Text("已选 ${summary.total} 首歌曲", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            summary.lines.forEach { Text(it, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis) }
            summary.remainingLabel?.let { Muted(it, small = true) }
        }
        HorizontalDivider()
        if (affectedPlaylists > 0) Text("涉及 $affectedPlaylists 个歌单。", fontSize = 13.sp)
        Text(impact, fontSize = 13.sp)
    }
}
