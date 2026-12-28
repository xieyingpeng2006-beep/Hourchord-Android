package com.hourchord.android

import android.content.ContentResolver
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun ConfirmChatExcerpt(prepared: OutgoingText, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("只发送节选？") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(prepared.warning.orEmpty() + "可返回调整附件，或核对下方文字后发送。")
                SelectionContainer(Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState())) {
                    Text(prepared.text, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text("发送节选") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("返回调整") } },
    )
}

@Composable
fun DraftAttachmentPanel(
    draftAttachments: List<DraftAttachment>,
    legacyDraftFile: String,
    legacyDraftFileBytes: Long,
    legacyDraftFileContent: String,
    excerptWarning: String?,
    uploadImageToRemote: Boolean,
    activeModelName: String?,
    pinnedBrief: Boolean,
    scopeNotice: DataScopeNotice,
    onRemoveAttachment: (String) -> Unit,
    onClearAllAttachments: () -> Unit,
    onClearLegacyFile: () -> Unit,
    onToggleUploadImage: (Boolean) -> Unit,
    onSwitchLocalMode: () -> Unit,
) {
    val imageCount = draftAttachments.count { it.kind == ChatAttachmentKind.IMAGE }
    val showScopeStrip = draftAttachments.isNotEmpty() ||
        legacyDraftFile.isNotEmpty() ||
        scopeNotice.kind == DataScopeKind.OFFLINE_BLOCKED
    if (!showScopeStrip) return

    val colors = MaterialTheme.colorScheme
    val resolver = LocalContext.current.contentResolver
    Column(
        Modifier.fillMaxWidth()
            .background(colors.surface)
            .padding(horizontal = PageGutter, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (excerptWarning != null) Muted(excerptWarning, small = true)
        if (legacyDraftFile.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth()
                    .clip(MaterialTheme.shapes.small)
                    .background(colors.surfaceVariant)
                    .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(AppIcons.Description, null, Modifier.size(18.dp), tint = colors.primary)
                Column(Modifier.weight(1f)) {
                    Text(legacyDraftFile, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (legacyDraftFileBytes > 0L) Muted("文本附件 · ${formatByteSize(legacyDraftFileBytes)}", small = true)
                    if (legacyDraftFileContent.isNotEmpty()) Text(legacyDraftFileContent, style = MaterialTheme.typography.bodySmall,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                ActionIcon(onClick = onClearLegacyFile) {
                    Icon(AppIcons.Close, if (legacyDraftFileContent.isEmpty()) "移除旧附件标记" else "移除文本附件")
                }
            }
        }

        if (draftAttachments.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Muted("已选 ${draftAttachments.size}/$CHAT_MAX_ATTACHMENTS_PER_MESSAGE 个附件", small = true)
                LinkButton(onClick = onClearAllAttachments, contentPadding = PaddingValues(horizontal = 6.dp)) {
                    Text("清空")
                }
            }
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                draftAttachments.forEach { item ->
                    when (item.kind) {
                        ChatAttachmentKind.IMAGE -> DraftMediaThumbTile(
                            item = item,
                            isVideo = false,
                            resolver = resolver,
                            onRemove = { onRemoveAttachment(item.uri) },
                        )
                        ChatAttachmentKind.VIDEO -> DraftMediaThumbTile(
                            item = item,
                            isVideo = true,
                            resolver = resolver,
                            onRemove = { onRemoveAttachment(item.uri) },
                        )
                        ChatAttachmentKind.FILE -> DraftFileTile(
                            item = item,
                            onRemove = { onRemoveAttachment(item.uri) },
                        )
                    }
                }
            }
            if (imageCount > 0 && !activeModelName.isNullOrBlank() && !pinnedBrief) {
                var confirmUpload by remember { mutableStateOf(false) }
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        val capText = if (imageCount > CHAT_MAX_REMOTE_IMAGES) "（最多上传前 $CHAT_MAX_REMOTE_IMAGES 张）" else ""
                        Text("随本次消息上传图片给模型", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        Muted("默认仅保存本机；开启后将压缩为 JPEG 发给「$activeModelName」$capText。", small = true)
                    }
                    HcSwitch(
                        checked = uploadImageToRemote,
                        onCheckedChange = { next ->
                            if (next) confirmUpload = true else onToggleUploadImage(false)
                        },
                    )
                }
                if (confirmUpload) {
                    PermissionModalDialog(
                        spec = AppPermissionModals.chatImageUpload(activeModelName, imageCount),
                        onConfirm = {
                            confirmUpload = false
                            onToggleUploadImage(true)
                        },
                        onDismiss = { confirmUpload = false },
                    )
                }
            }
        }

        if (showScopeStrip) {
            val isOffline = scopeNotice.kind == DataScopeKind.OFFLINE_BLOCKED
            val isRemote = scopeNotice.kind == DataScopeKind.REMOTE_MODEL
            val toneColor = when (scopeNotice.kind) {
                DataScopeKind.OFFLINE_BLOCKED -> colors.error
                DataScopeKind.REMOTE_MODEL -> colors.primary
                DataScopeKind.LOCAL_ONLY -> colors.onSurfaceVariant
            }
            val bgColor = when (scopeNotice.kind) {
                DataScopeKind.OFFLINE_BLOCKED -> colors.error.copy(alpha = 0.08f)
                DataScopeKind.REMOTE_MODEL -> colors.primaryContainer.copy(alpha = 0.45f)
                DataScopeKind.LOCAL_ONLY -> colors.surfaceVariant.copy(alpha = 0.65f)
            }
            Row(
                Modifier.fillMaxWidth()
                    .clip(MaterialTheme.shapes.small)
                    .background(bgColor)
                    .border(1.dp, toneColor.copy(alpha = 0.25f), MaterialTheme.shapes.small)
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    when (scopeNotice.kind) {
                        DataScopeKind.OFFLINE_BLOCKED -> AppIcons.WifiOff
                        DataScopeKind.REMOTE_MODEL -> AppIcons.CloudUpload
                        DataScopeKind.LOCAL_ONLY -> AppIcons.Lock
                    },
                    null,
                    Modifier.size(16.dp),
                    tint = toneColor,
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(scopeNotice.badge, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = toneColor)
                    Text(
                        scopeNotice.detail,
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        color = if (isRemote || isOffline) colors.onSurface else colors.onSurfaceVariant,
                    )
                }
                if (isOffline) {
                    LinkButton(onClick = onSwitchLocalMode, contentPadding = PaddingValues(horizontal = 6.dp)) { Text("切回本机") }
                }
            }
        }
    }
}

@Composable
private fun DraftMediaThumbTile(
    item: DraftAttachment,
    isVideo: Boolean,
    resolver: ContentResolver,
    onRemove: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val thumb by produceState<Bitmap?>(null, item.uri, isVideo) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                if (isVideo) decodeVideoThumbnail(resolver, item.uri.toUri())
                else decodeChatImage(resolver, item.uri.toUri(), 240)
            }.getOrNull()
        }
    }
    Box(
        Modifier.size(68.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(colors.surfaceVariant),
    ) {
        val bmp = thumb
        if (bmp != null) {
            Image(
                remember(bmp) { bmp.asImageBitmap() },
                item.name,
                Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        } else {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(if (isVideo) AppIcons.PlayArrow else AppIcons.Image, null, tint = colors.onSurfaceVariant)
            }
        }
        if (isVideo) {
            Box(
                Modifier.align(Alignment.Center)
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.55f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(AppIcons.PlayArrow, null, Modifier.size(15.dp), tint = Color.White)
            }
        }
        val tag = if (isVideo && item.durationMs > 0L) formatMediaDuration(item.durationMs) else formatByteSize(item.sizeBytes)
        if (tag.isNotEmpty()) {
            Text(
                text = tag,
                fontSize = 9.sp,
                color = Color.White,
                maxLines = 1,
                modifier = Modifier.align(Alignment.BottomStart)
                    .background(Color.Black.copy(alpha = 0.58f), RoundedCornerShape(topEnd = 6.dp))
                    .padding(horizontal = 4.dp, vertical = 1.dp),
            )
        }
        Box(
            Modifier.align(Alignment.TopEnd)
                .padding(2.dp)
                .size(22.dp)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.65f))
                .actionFeedback(label = "移除${item.kind.label}", action = onRemove),
            contentAlignment = Alignment.Center,
        ) {
            Icon(AppIcons.Close, null, Modifier.size(13.dp), tint = Color.White)
        }
    }
}

@Composable
private fun DraftFileTile(
    item: DraftAttachment,
    onRemove: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.widthIn(min = 136.dp, max = 190.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(colors.surfaceVariant)
            .padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            if (item.isReadableTextFile) AppIcons.Description else AppIcons.AttachFile,
            null,
            Modifier.size(18.dp),
            tint = colors.primary,
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(item.name, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val sub = buildString {
                append(formatByteSize(item.sizeBytes))
                append(
                    when {
                        item.isReadableTextFile && item.textTruncated -> " · 正文已读（截断）"
                        item.isReadableTextFile -> " · 正文已读"
                        legacyDocumentNotice(item.name) != null -> " · 仅本机（需转换格式）"
                        else -> " · 仅本机"
                    },
                )
            }
            Muted(sub, small = true)
        }
        ActionIcon(onClick = onRemove) { Icon(AppIcons.Close, "移除文件") }
    }
}

internal fun decodeVideoThumbnail(resolver: ContentResolver, uri: Uri): Bitmap? {
    val retriever = MediaMetadataRetriever()
    return try {
        val pfd = resolver.openFileDescriptor(uri, "r") ?: return null
        pfd.use {
            retriever.setDataSource(it.fileDescriptor)
            retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        }
    } catch (_: Throwable) {
        null
    } finally {
        runCatching { retriever.release() }
    }
}

@Composable
fun ChatPhotoViewerDialog(item: Entry, onDismiss: () -> Unit) {
    val resolver = LocalContext.current.contentResolver
    var failed by remember(item.id) { mutableStateOf(false) }
    val preview by produceState<Bitmap?>(null, item.id) {
        val decoded = withContext(Dispatchers.IO) {
            runCatching {
                decodeChatImage(resolver, item.body.toUri(), 1600)
            }.getOrNull()
        }
        failed = decoded == null
        value = decoded
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(item.title.ifBlank { "会话图片" }, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val bmp = preview
                when {
                    bmp != null -> Image(
                        remember(bmp) { bmp.asImageBitmap() },
                        item.title,
                        Modifier.fillMaxWidth().heightIn(max = 380.dp).clip(MaterialTheme.shapes.small),
                        contentScale = ContentScale.Fit,
                    )
                    failed -> Text(
                        "无法读取原图：图片文件可能已被移动或系统读取权限已撤销。",
                        color = MaterialTheme.colorScheme.error,
                        fontSize = 13.sp,
                    )
                    else -> Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                }
                Muted("${item.chatPhotoScope()} · ${formatTime(item.createdAt)}", small = true)
            }
        },
        confirmButton = { LinkButton(onClick = onDismiss) { Text("关闭") } },
    )
}

@Composable
fun ChatArtifactDialog(
    artifact: ChatArtifact,
    savingJournal: Boolean,
    onCopy: () -> Unit,
    onExportMarkdown: () -> Unit,
    onExportText: () -> Unit,
    onSaveJournal: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(artifact.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Muted("${artifact.sourceLabel} · ${artifact.createdLabel}", small = true)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(
                    Modifier.fillMaxWidth()
                        .weight(1f, fill = false)
                        .heightIn(min = 120.dp, max = 340.dp)
                        .clip(MaterialTheme.shapes.small)
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
                        .padding(12.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    SelectionContainer {
                        Text(artifact.body, fontSize = 14.sp, lineHeight = 21.sp)
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlineButton(onClick = onCopy, modifier = Modifier.weight(1f)) { Text("复制全文") }
                    OutlineButton(onClick = onSaveJournal, modifier = Modifier.weight(1f), enabled = !savingJournal) {
                        Text(if (savingJournal) "保存中…" else "存为日记")
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PrimaryButton(onClick = onExportMarkdown, modifier = Modifier.weight(1f)) { Text("导出 .md") }
                    OutlineButton(onClick = onExportText, modifier = Modifier.weight(1f)) { Text("导出 .txt") }
                }
            }
        },
        confirmButton = { LinkButton(onClick = onDismiss) { Text("关闭") } },
    )
}
