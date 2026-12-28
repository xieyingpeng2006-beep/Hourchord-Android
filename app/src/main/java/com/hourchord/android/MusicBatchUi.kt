package com.hourchord.android

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal val MusicListEndGap = 20.dp

@Composable
internal fun rememberMusicEditingListState(editing: Boolean, trackKeys: List<String>): LazyListState {
    val browsing = rememberLazyListState()
    val editor = rememberLazyListState()
    LaunchedEffect(editing) {
        if (editing) {
            val anchoredIndex = browsing.layoutInfo.visibleItemsInfo.firstNotNullOfOrNull { item ->
                (item.key as? String)?.let(trackKeys::indexOf)?.takeIf { it >= 0 }
            }
            editor.requestScrollToItem(anchoredIndex ?: 0)
        }
    }
    return if (editing) editor else browsing
}

@Composable
internal fun MusicBatchSelection(
    selectedCount: Int,
    total: Int,
    onToggleAll: () -> Unit,
    onDone: () -> Unit,
    onManualSort: (() -> Unit)? = null,
) {
    val checked = total > 0 && selectedCount == total
    Surface(color = MaterialTheme.colorScheme.surface) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier.weight(1f).heightIn(min = 48.dp)
                    .toggleable(checked, enabled = total > 0, role = Role.Checkbox) { onToggleAll() },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked, onCheckedChange = null, enabled = total > 0, modifier = Modifier.padding(8.dp))
                Text("全选 $selectedCount/$total", fontSize = 13.sp, fontWeight = FontWeight.Medium)
            }
            if (onManualSort != null) {
                TextButton(onClick = onManualSort, contentPadding = PaddingValues(horizontal = 8.dp)) {
                    Text("切为手动序", maxLines = 1)
                }
            }
            TextButton(onClick = onDone, contentPadding = PaddingValues(horizontal = 10.dp)) {
                Text("完成", fontWeight = FontWeight.SemiBold, maxLines = 1)
            }
        }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

internal data class MusicBatchAction(
    val label: String,
    val icon: ImageVector,
    val enabled: Boolean = true,
    val destructive: Boolean = false,
    val onClick: () -> Unit,
)

internal fun musicBatchMoveActions(onMove: (BatchMoveDirection) -> Unit) = listOf(
    MusicBatchAction("置顶", AppIcons.ArrowUpToLine) { onMove(BatchMoveDirection.TOP) },
    MusicBatchAction("上移", AppIcons.ArrowUpward) { onMove(BatchMoveDirection.UP) },
    MusicBatchAction("下移", AppIcons.ArrowDownward) { onMove(BatchMoveDirection.DOWN) },
    MusicBatchAction("置底", AppIcons.ArrowDownToLine) { onMove(BatchMoveDirection.BOTTOM) },
)

@Composable
internal fun MusicBatchDock(
    bottomSafe: Dp,
    hasSelection: Boolean,
    actions: List<MusicBatchAction>,
    moreActions: List<MusicBatchAction>,
) {
    val colors = MaterialTheme.colorScheme
    var moreOpen by remember { mutableStateOf(false) }
    val liquid = LocalAppearance.current.effectiveMaterial == SurfaceMaterial.LIQUID
    val dockMaterial = if (liquid) Modifier.systemMaterial(colors.surface, 0.92f, 20.dp) else Modifier
    Surface(
        modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 10.dp + bottomSafe),
        shape = RoundedCornerShape(20.dp),
        color = if (liquid) androidx.compose.ui.graphics.Color.Transparent else colors.surface,
        border = BorderStroke(1.dp, colors.outlineVariant),
        shadowElevation = 6.dp,
    ) {
        Row(
            Modifier.fillMaxWidth().then(dockMaterial).padding(horizontal = 4.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            actions.forEach { action ->
                MusicBatchDockButton(action, hasSelection, Modifier.weight(1f))
            }
            if (moreActions.isNotEmpty()) {
                Box(Modifier.weight(1f)) {
                    MusicBatchDockButton(MusicBatchAction("更多", AppIcons.MoreHoriz) { moreOpen = true }, hasSelection, Modifier.fillMaxWidth())
                    DropdownMenu(expanded = moreOpen && hasSelection, onDismissRequest = { moreOpen = false }) {
                        moreActions.forEach { action ->
                            DropdownMenuItem(
                                text = { Text(action.label) },
                                leadingIcon = { Icon(action.icon, null, Modifier.size(18.dp)) },
                                enabled = action.enabled,
                                onClick = {
                                    moreOpen = false
                                    action.onClick()
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MusicBatchDockButton(action: MusicBatchAction, hasSelection: Boolean, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val tint = if (action.destructive) colors.error else colors.onSurface
    TextButton(
        onClick = action.onClick,
        enabled = hasSelection && action.enabled,
        modifier = modifier.heightIn(min = 54.dp),
        contentPadding = PaddingValues(horizontal = 2.dp, vertical = 4.dp),
        colors = ButtonDefaults.textButtonColors(contentColor = tint),
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Icon(action.icon, null, Modifier.size(19.dp))
            Text(action.label, fontSize = 11.sp, maxLines = 1)
        }
    }
}
