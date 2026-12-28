package com.hourchord.android

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.time.LocalDate
import java.util.Locale

const val CHAT_TEXT_MAX_BYTES = 256 * 1024
const val CHAT_TEXT_MAX_CHARS = 6000
const val CHAT_MULTI_TEXT_MAX_CHARS = 12_000
const val CHAT_REPLY_MAX_CHARS = 24_000
const val CHAT_IMAGE_MAX_BYTES = 8 * 1024 * 1024
const val CHAT_REMOTE_IMAGE_MAX_DIM = 1024
const val CHAT_REMOTE_IMAGE_MAX_BYTES = 800 * 1024
const val CHAT_MAX_ATTACHMENTS_PER_MESSAGE = 10
const val CHAT_MAX_REMOTE_IMAGES = 6
const val CHAT_REMOTE_IMAGES_TOTAL_BYTES = 3_600_000
const val CHAT_VIDEO_MAX_BYTES = 50L * 1024 * 1024
const val CHAT_FILE_MAX_BYTES = 10L * 1024 * 1024

internal val CHAT_MEDIA_MESSAGE_TAGS = setOf("image", "video", "file")

enum class ChatAttachmentKind(val tag: String, val label: String) {
    IMAGE("image", "图片"),
    VIDEO("video", "视频"),
    FILE("file", "文件"),
}

data class DraftImage(
    val uri: String,
    val name: String,
    val sizeBytes: Long,
)

data class DraftAttachment(
    val uri: String,
    val name: String,
    val mimeType: String,
    val sizeBytes: Long,
    val kind: ChatAttachmentKind,
    val textContent: String = "",
    val textTruncated: Boolean = false,
    val durationMs: Long = 0L,
) {
    val isReadableTextFile: Boolean get() = kind == ChatAttachmentKind.FILE && textContent.isNotEmpty()
}

data class AttachmentMergeResult(
    val items: List<DraftAttachment>,
    val addedCount: Int,
    val skippedDuplicateCount: Int,
    val droppedOverflowCount: Int,
)

data class ChatMediaMeta(
    val mimeType: String = "",
    val sizeBytes: Long = 0L,
    val durationMs: Long = 0L,
)

private val chatTextExtensions = setOf(
    "txt", "md", "markdown", "json", "csv", "tsv", "xml", "log",
    "yaml", "yml", "ini", "conf", "cfg", "html", "htm", "css",
    "js", "ts", "tsx", "jsx", "kt", "kts", "java", "py", "sql", "sh", "toml",
)

fun isChatTextFileCandidate(mimeType: String, name: String): Boolean {
    val lowerMime = mimeType.trim().lowercase(Locale.ROOT)
    if (lowerMime.startsWith("text/")) return true
    if (lowerMime in setOf(
            "application/json",
            "application/xml",
            "application/csv",
            "application/javascript",
            "application/x-yaml",
            "application/yaml",
            "text/csv",
        )
    ) return true
    val ext = name.substringAfterLast('.', "").trim().lowercase(Locale.ROOT)
    return ext in chatTextExtensions
}

fun classifyChatAttachment(mimeType: String, name: String): ChatAttachmentKind {
    val lowerMime = mimeType.trim().lowercase(Locale.ROOT)
    val ext = name.substringAfterLast('.', "").trim().lowercase(Locale.ROOT)
    return when {
        lowerMime.startsWith("image/") || ext in setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif") ->
            ChatAttachmentKind.IMAGE
        lowerMime.startsWith("video/") || ext in setOf("mp4", "mov", "mkv", "webm", "avi", "3gp", "m4v") ->
            ChatAttachmentKind.VIDEO
        else -> ChatAttachmentKind.FILE
    }
}

fun appendDraftAttachments(
    existing: List<DraftAttachment>,
    incoming: List<DraftAttachment>,
    maxCount: Int = CHAT_MAX_ATTACHMENTS_PER_MESSAGE,
): AttachmentMergeResult {
    val result = existing.toMutableList()
    val seen = existing.mapTo(hashSetOf()) { it.uri }
    var added = 0
    var duplicates = 0
    var overflow = 0
    for (item in incoming) {
        if (item.uri.isBlank()) continue
        if (item.uri in seen) {
            duplicates++
            continue
        }
        if (result.size >= maxCount) {
            overflow++
            continue
        }
        seen.add(item.uri)
        result.add(item)
        added++
    }
    return AttachmentMergeResult(result, added, duplicates, overflow)
}

internal fun String.chatPrefix(limit: Int): String {
    if (length <= limit) return this
    val end = if (limit > 0 && this[limit - 1].isHighSurrogate()) limit - 1 else limit
    return substring(0, end)
}

internal data class OutgoingText(
    val text: String,
    val fileNames: String,
    val omittedChars: Int,
    val extractionLimited: Boolean,
) {
    val warning: String? get() = when {
        omittedChars > 0 -> "本次只能发送前 ${text.length} 字，另有 $omittedChars 字未包含。" +
            if (extractionLimited) "部分文件也只提取了节选。" else ""
        extractionLimited -> "部分文件只提取了节选，无法发送完整原文。"
        else -> null
    }
}

// 展示、确认和发送共用同一次组装结果，文件头、空行也占预算。避免只发文件名。
internal fun prepareOutgoingText(
    draft: String,
    textFiles: List<DraftAttachment>,
    legacyFileName: String = "",
    legacyFileContent: String = "",
): OutgoingText {
    val clean = draft.trim()
    val files = textFiles.filter { it.isReadableTextFile }
    if (files.isEmpty()) {
        val full = listOf(clean, legacyFileContent.trim()).filter(String::isNotEmpty).joinToString("\n\n")
        val text = full.chatPrefix(CHAT_TEXT_MAX_CHARS).trimEnd()
        val name = if (legacyFileContent.isNotEmpty() && text.length <= clean.length) "" else legacyFileName
        return OutgoingText(text, name, full.length - text.length, false)
    }
    val legacy = legacyFileContent.takeIf(String::isNotBlank)?.let { legacyDraftAttachment(legacyFileName, it) }
    val sent = StringBuilder(clean.chatPrefix(CHAT_MULTI_TEXT_MAX_CHARS))
    val names = mutableListOf<String>()
    var length = clean.length
    for (file in files + listOfNotNull(legacy)) {
        val header = (if (length == 0) "" else "\n\n") + "【文件：${file.name}】\n"
        val content = file.textContent.trim()
        val remaining = CHAT_MULTI_TEXT_MAX_CHARS - length - header.length
        length += header.length + content.length
        if (remaining <= 0) continue
        val excerpt = content.chatPrefix(remaining)
        if (excerpt.isEmpty()) continue
        sent.append(header).append(excerpt)
        names += file.name
    }
    val text = sent.toString().trimEnd()
    return OutgoingText(text, names.joinToString("、").chatPrefix(160), length - text.length, files.any { it.textTruncated })
}

fun composeChatTextWithFiles(draft: String, textFiles: List<DraftAttachment>): String =
    prepareOutgoingText(draft, textFiles).text

private fun legacyDraftAttachment(name: String, content: String): DraftAttachment = DraftAttachment(
    uri = "legacy-draft:$name",
    name = name.ifBlank { "旧文本附件" },
    mimeType = "text/plain",
    sizeBytes = 0L,
    kind = ChatAttachmentKind.FILE,
    textContent = content,
)

fun composeOutgoingChatText(
    draft: String,
    textFiles: List<DraftAttachment>,
    legacyFileName: String = "",
    legacyFileContent: String = "",
): String = prepareOutgoingText(draft, textFiles, legacyFileName, legacyFileContent).text

fun outgoingChatFileNames(
    draft: String,
    textFiles: List<DraftAttachment>,
    legacyFileName: String = "",
    legacyFileContent: String = "",
): String = prepareOutgoingText(draft, textFiles, legacyFileName, legacyFileContent).fileNames

fun remoteImageByteBudget(uploadCount: Int): Int {
    val count = uploadCount.coerceIn(1, CHAT_MAX_REMOTE_IMAGES)
    return minOf(CHAT_REMOTE_IMAGE_MAX_BYTES, CHAT_REMOTE_IMAGES_TOTAL_BYTES / count)
}

fun formatMediaDuration(durationMs: Long): String {
    if (durationMs <= 0L) return ""
    val totalSec = (durationMs / 1000L).coerceAtLeast(1L)
    val min = totalSec / 60L
    val sec = totalSec % 60L
    return String.format(Locale.ROOT, "%02d:%02d", min, sec)
}

private const val CHAT_MEDIA_META_PREFIX = "media.v1:"

fun encodeChatMediaMeta(mimeType: String, sizeBytes: Long, durationMs: Long = 0L): String {
    val map = linkedMapOf<String, Any>(
        "mime" to mimeType.take(80),
        "size" to sizeBytes.coerceAtLeast(0L),
    )
    if (durationMs > 0L) map["dur"] = durationMs
    return CHAT_MEDIA_META_PREFIX + MiniJson.encodeObject(map)
}

fun decodeChatMediaMeta(raw: String): ChatMediaMeta? {
    if (!raw.startsWith(CHAT_MEDIA_META_PREFIX)) return null
    val data = runCatching { MiniJson.parseObject(raw.removePrefix(CHAT_MEDIA_META_PREFIX)) }.getOrNull() ?: return null
    return ChatMediaMeta(
        mimeType = data["mime"] as? String ?: "",
        sizeBytes = (data["size"] as? Number)?.toLong() ?: 0L,
        durationMs = (data["dur"] as? Number)?.toLong() ?: 0L,
    )
}

fun encodeDraftAttachments(items: List<DraftAttachment>): String {
    if (items.isEmpty()) return ""
    return MiniJson.encodeObject(
        mapOf(
            "items" to items.map { item ->
                buildMap<String, Any> {
                    put("uri", item.uri)
                    put("name", item.name)
                    put("mime", item.mimeType)
                    put("size", item.sizeBytes)
                    put("kind", item.kind.name)
                    if (item.textContent.isNotEmpty()) put("text", item.textContent)
                    if (item.textTruncated) put("trunc", true)
                    if (item.durationMs > 0L) put("dur", item.durationMs)
                }
            },
        ),
    )
}

fun decodeDraftAttachments(raw: String): List<DraftAttachment> {
    if (raw.isBlank()) return emptyList()
    return runCatching {
        val root = MiniJson.parseObject(raw)
        (root["items"] as? List<*>).orEmpty().mapNotNull { entry ->
            val obj = entry as? Map<*, *> ?: return@mapNotNull null
            val uri = obj["uri"] as? String ?: return@mapNotNull null
            val name = obj["name"] as? String ?: "附件"
            val mime = obj["mime"] as? String ?: ""
            val size = (obj["size"] as? Number)?.toLong() ?: 0L
            val kind = ChatAttachmentKind.entries.firstOrNull { it.name == obj["kind"] } ?: ChatAttachmentKind.FILE
            val text = obj["text"] as? String ?: ""
            val trunc = obj["trunc"] == true
            val dur = (obj["dur"] as? Number)?.toLong() ?: 0L
            DraftAttachment(uri, name, mime, size, kind, text, trunc, dur)
        }
    }.getOrDefault(emptyList())
}

fun composeChatText(draft: String, fileContent: String): String =
    prepareOutgoingText(draft, emptyList(), legacyFileContent = fileContent).text

fun effectiveChatFileName(draft: String, fileName: String, fileContent: String): String =
    if (fileContent.isNotEmpty() && draft.trim().length >= CHAT_TEXT_MAX_CHARS - 2) "" else fileName

fun readBoundedChatImage(stream: InputStream): ByteArray {
    val buffer = ByteArray(8192)
    val output = ByteArrayOutputStream()
    while (true) {
        val count = stream.read(buffer)
        if (count < 0) break
        check(output.size() + count <= CHAT_IMAGE_MAX_BYTES) { "图片超过 8 MB 上限，请换用更小的文件。" }
        output.write(buffer, 0, count)
    }
    return output.toByteArray()
}

fun decodeChatImage(resolver: ContentResolver, uri: Uri, maxDimension: Int, software: Boolean = false): Bitmap {
    val bytes = resolver.openInputStream(uri)?.use(::readBoundedChatImage)
        ?: error("无法读取所选图片，请检查文件权限。")
    return ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
        if (software) decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.setTargetSampleSize(computeDownsampleSize(info.size.width, info.size.height, maxDimension))
    }
}

fun Entry.chatPhotoScope(): String = when {
    flag -> "远程发送结果未确认"
    reminder.isNotBlank() -> "已获「$reminder」回复"
    else -> "仅本机"
}

enum class DataScopeKind {
    LOCAL_ONLY,
    REMOTE_MODEL,
    OFFLINE_BLOCKED,
}

data class DataScopeNotice(
    val kind: DataScopeKind,
    val badge: String,
    val detail: String,
)

/** 格式化文件字节大小，便于在附件栏与超限提示中展示。 */
fun formatByteSize(bytes: Long): String {
    if (bytes <= 0L) return "未知大小"
    return when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0)
        else -> String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0))
    }
}

/** 校验附件体积是否超过上限；合规返回 null，超限返回可读中文说明。 */
fun validateAttachmentSize(sizeBytes: Long, maxBytes: Long, label: String): String? {
    if (sizeBytes <= maxBytes) return null
    return "${label}体积（${formatByteSize(sizeBytes)}）超过 ${formatByteSize(maxBytes)} 上限，请换用更小的文件。"
}

/** 在发送前判定本次消息与附件的数据范围（仅本机、发往远程模型或离线拦截）。 */
fun evaluateSendDataScope(
    draftText: String,
    hasTextFile: Boolean,
    hasImage: Boolean,
    uploadImageToRemote: Boolean,
    pinnedBrief: Boolean,
    activeModelName: String?,
    isOnline: Boolean,
    willUseLocalReply: Boolean = false,
): DataScopeNotice {
    if (pinnedBrief) {
        return DataScopeNotice(
            kind = DataScopeKind.LOCAL_ONLY,
            badge = "简报追问 · 仅本机",
            detail = "当前处于简报追问，文字与附件仅在本机处理，不会上传外部模型。",
        )
    }
    if (activeModelName.isNullOrBlank()) {
        return DataScopeNotice(
            kind = DataScopeKind.LOCAL_ONLY,
            badge = "本机模式 · 不上传",
            detail = "当前未启用外部模型，文字与附件仅保存在本机会话。",
        )
    }
    if (willUseLocalReply && !(hasImage && uploadImageToRemote)) {
        return DataScopeNotice(
            kind = DataScopeKind.LOCAL_ONLY,
            badge = "本机指令 · 不上传",
            detail = "该指令将由本机助手直接处理，不会上传至「$activeModelName」。",
        )
    }
    if (hasImage && !uploadImageToRemote && draftText.isBlank()) {
        return DataScopeNotice(
            kind = DataScopeKind.LOCAL_ONLY,
            badge = "图片仅保存本机",
            detail = "本次仅将图片保存在本机会话，不发送给「$activeModelName」。如需识图，请开启上方上传开关。",
        )
    }
    if (!isOnline) {
        return DataScopeNotice(
            kind = DataScopeKind.OFFLINE_BLOCKED,
            badge = "当前离线 · 无法发往远程",
            detail = "设备当前无可用网络，无法连接远程模型「$activeModelName」。可保留草稿、仅保存本机图片，或切回本机模式。",
        )
    }
    return when {
        hasImage && uploadImageToRemote -> DataScopeNotice(
            kind = DataScopeKind.REMOTE_MODEL,
            badge = "图文发往「$activeModelName」",
            detail = "本次文字与压缩后的图片（JPEG ≤ ${formatByteSize(CHAT_REMOTE_IMAGE_MAX_BYTES.toLong())}）将发送至「$activeModelName」，同时保存在本机会话。",
        )
        hasImage && hasTextFile -> DataScopeNotice(
            kind = DataScopeKind.REMOTE_MODEL,
            badge = "文本发往模型 · 图片仅本机",
            detail = "已导入的文本与草稿将发送至「$activeModelName」；图片仅保存在本机会话，不会上传。",
        )
        hasImage -> DataScopeNotice(
            kind = DataScopeKind.REMOTE_MODEL,
            badge = "文字发往模型 · 图片仅本机",
            detail = "文字将发送至「$activeModelName」；图片仅保存在本机会话，不会上传（开启上方开关可启用识图）。",
        )
        hasTextFile -> DataScopeNotice(
            kind = DataScopeKind.REMOTE_MODEL,
            badge = "文本附件将发往「$activeModelName」",
            detail = "导入的文本将随消息提交给「$activeModelName」。移除附件可只保留你输入的文字。",
        )
        else -> DataScopeNotice(
            kind = DataScopeKind.REMOTE_MODEL,
            badge = "发往「$activeModelName」",
            detail = "本次消息将发送至当前启用的远程模型「$activeModelName」。",
        )
    }
}

data class MultimodalContentPart(
    val type: String,
    val text: String? = null,
    val imageUrl: String? = null,
)

/** 在发送前判定本次消息与多类型附件的数据范围（仅本机、发往远程模型或离线拦截）。 */
fun evaluateMultiAttachmentScope(
    draftText: String,
    textFileCount: Int,
    imageCount: Int,
    videoCount: Int,
    binaryFileCount: Int,
    uploadImagesToRemote: Boolean,
    pinnedBrief: Boolean,
    activeModelName: String?,
    isOnline: Boolean,
    willUseLocalReply: Boolean = false,
): DataScopeNotice {
    val hasLocalMedia = imageCount > 0 || videoCount > 0 || binaryFileCount > 0
    if (pinnedBrief) {
        return DataScopeNotice(
            kind = DataScopeKind.LOCAL_ONLY,
            badge = "简报追问 · 仅本机",
            detail = "当前处于简报追问，文字与全部附件仅在本机处理，不会上传外部模型。",
        )
    }
    if (activeModelName.isNullOrBlank()) {
        return DataScopeNotice(
            kind = DataScopeKind.LOCAL_ONLY,
            badge = "本机模式 · 不上传",
            detail = "当前未启用外部模型，文字与全部附件仅保存在本机会话。",
        )
    }
    val willUploadImages = imageCount > 0 && uploadImagesToRemote
    if (willUseLocalReply && !willUploadImages) {
        return DataScopeNotice(
            kind = DataScopeKind.LOCAL_ONLY,
            badge = "本机指令 · 不上传",
            detail = "该指令将由本机助手直接处理，不会上传至「$activeModelName」。",
        )
    }
    if (hasLocalMedia && !willUploadImages && draftText.isBlank()) {
        return DataScopeNotice(
            kind = DataScopeKind.LOCAL_ONLY,
            badge = "附件仅保存本机",
            detail = buildString {
                append("本次仅将所选附件保存在本机会话，不发送给「")
                append(activeModelName)
                append("」。")
                if (imageCount > 0) append("如需识图，请开启上方图片上传开关。")
            },
        )
    }
    if (!isOnline) {
        return DataScopeNotice(
            kind = DataScopeKind.OFFLINE_BLOCKED,
            badge = "当前离线 · 无法发往远程",
            detail = "设备当前无可用网络，无法连接远程模型「$activeModelName」。可保留草稿、仅保存本机附件，或切回本机模式。",
        )
    }
    val localOnlyExtras = buildList {
        if (videoCount > 0) add("$videoCount 个视频")
        if (binaryFileCount > 0) add("$binaryFileCount 个通用文件")
        if (willUploadImages && imageCount > CHAT_MAX_REMOTE_IMAGES) {
            add("其余 ${imageCount - CHAT_MAX_REMOTE_IMAGES} 张图片")
        } else if (!willUploadImages && imageCount > 0) {
            add("$imageCount 张图片")
        }
    }
    val localHint = if (localOnlyExtras.isEmpty()) "" else "；${localOnlyExtras.joinToString("、")}仅保存本机"
    return when {
        willUploadImages -> {
            val uploadCount = imageCount.coerceAtMost(CHAT_MAX_REMOTE_IMAGES)
            DataScopeNotice(
                kind = DataScopeKind.REMOTE_MODEL,
                badge = "图文（$uploadCount 图）发往「$activeModelName」",
                detail = "文字与压缩后的前 $uploadCount 张图片将发送至「$activeModelName」$localHint。",
            )
        }
        hasLocalMedia && textFileCount > 0 -> DataScopeNotice(
            kind = DataScopeKind.REMOTE_MODEL,
            badge = "文本发往模型 · 媒体仅本机",
            detail = "文本内容将发送至「$activeModelName」$localHint。",
        )
        hasLocalMedia -> DataScopeNotice(
            kind = DataScopeKind.REMOTE_MODEL,
            badge = "文字发往模型 · 媒体仅本机",
            detail = "文字将发送至「$activeModelName」$localHint。",
        )
        textFileCount > 0 -> DataScopeNotice(
            kind = DataScopeKind.REMOTE_MODEL,
            badge = "文本附件将发往「$activeModelName」",
            detail = "已读取的 ${textFileCount} 份文本将随消息提交给「$activeModelName」。",
        )
        else -> DataScopeNotice(
            kind = DataScopeKind.REMOTE_MODEL,
            badge = "发往「$activeModelName」",
            detail = "本次消息将发送至当前启用的远程模型「$activeModelName」。",
        )
    }
}

/** 组装单轮用户消息内容部件：仅附带图片 Data URL 时启用多模态数组，纯文本保持单文本块。 */
fun buildMultimodalUserParts(text: String, imageDataUrl: String?): List<MultimodalContentPart> =
    buildMultimodalUserParts(text, listOfNotNull(imageDataUrl?.takeIf { it.isNotBlank() }))

/** 组装单轮用户消息多图内容部件。 */
fun buildMultimodalUserParts(text: String, imageDataUrls: List<String>): List<MultimodalContentPart> {
    val cleanText = text.trim()
    val validImages = imageDataUrls.filter { it.isNotBlank() }
    if (validImages.isEmpty()) {
        return listOf(MultimodalContentPart(type = "text", text = cleanText))
    }
    val fallbackPrompt = if (validImages.size > 1) "请帮我看看这些图片。" else "请帮我看看这张图片。"
    return buildList {
        add(MultimodalContentPart(type = "text", text = cleanText.ifEmpty { fallbackPrompt }))
        validImages.forEach { url ->
            add(MultimodalContentPart(type = "image_url", imageUrl = url))
        }
    }
}

/** 根据原图尺寸与最长边上限计算适合 `ImageDecoder` 的整数采样倍率。 */
fun computeDownsampleSize(width: Int, height: Int, maxDim: Int = CHAT_REMOTE_IMAGE_MAX_DIM): Int {
    val largest = maxOf(width, height)
    if (largest <= maxDim || maxDim <= 0) return 1
    return ((largest + maxDim - 1) / maxDim).coerceAtLeast(1)
}

data class ChatArtifact(
    val title: String,
    val sourceLabel: String,
    val createdLabel: String,
    val body: String,
    val markdownFileName: String,
    val textFileName: String,
)

enum class ArtifactExportFormat(val mimeType: String, val label: String) {
    MARKDOWN("text/markdown", "Markdown 产物"),
    TEXT("text/plain", "纯文本产物");

    fun fileName(artifact: ChatArtifact): String = when (this) {
        MARKDOWN -> artifact.markdownFileName
        TEXT -> artifact.textFileName
    }

    fun content(artifact: ChatArtifact): String = when (this) {
        MARKDOWN -> formatArtifactMarkdown(artifact)
        TEXT -> artifact.body
    }
}

fun Entry.canPreviewChatArtifact(): Boolean = kind == Kind.MESSAGE && body.isNotBlank() &&
    (tag == "agent" || tag == "remote" || (tag == "user" || tag == "user_remote") && day.isNotBlank())

fun Snapshot.chatArtifact(messageId: String): ChatArtifact? {
    val message = find(messageId)?.takeIf { it.canPreviewChatArtifact() } ?: return null
    val session = find(message.parent)?.takeIf { it.kind == Kind.SESSION } ?: return null
    return buildChatArtifact(message, session.title, formatTime(message.createdAt))
}

fun ChatArtifact.toJournal(day: LocalDate, now: Long): Entry = Entry(
    kind = Kind.JOURNAL,
    title = title.take(120),
    body = body,
    day = day.toString(),
    createdAt = now,
)

fun journalBodyLimit(existingBody: String?): Int = maxOf(CHAT_REPLY_MAX_CHARS, existingBody.orEmpty().length)

private val invalidFileChars = Regex("[\\\\/:*?\"<>|\\r\\n\\t]+")

fun sanitizeExportFileName(raw: String, extension: String): String {
    val cleaned = raw.trim()
        .replace(invalidFileChars, "_")
        .trim('_', '.', ' ')
        .take(40)
        .ifEmpty { "时弦产物" }
    val ext = extension.trim().trimStart('.').ifEmpty { "md" }
    return "$cleaned.$ext"
}

/** 将会话中的助手回复或长文本整理为可预览、可导出的标准产物结构。 */
fun buildChatArtifact(message: Entry, sessionTitle: String, createdLabel: String): ChatArtifact {
    val firstLine = message.body.lineSequence()
        .map { it.trim().trimStart('#', '-', '*', '>', ' ') }
        .firstOrNull { it.isNotEmpty() }
        .orEmpty()
    val rawTitle = when {
        message.day.isNotBlank() -> message.day
        firstLine.isNotEmpty() -> firstLine.take(32)
        sessionTitle.isNotBlank() -> sessionTitle.take(32)
        else -> "助手工作结果"
    }
    val sourceLabel = when (message.tag) {
        "remote" -> {
            val modelTag = message.title.lineSequence().lastOrNull()?.takeIf { it.isNotBlank() }
            if (modelTag != null) "远程模型 · $modelTag" else "远程模型回复"
        }
        "agent" -> "本机助手回复"
        "user", "user_remote" -> if (message.day.isNotBlank()) "导入文本 · ${message.day}" else "会话文本"
        else -> "会话记录"
    }
    return ChatArtifact(
        title = rawTitle,
        sourceLabel = sourceLabel,
        createdLabel = createdLabel,
        body = message.body,
        markdownFileName = sanitizeExportFileName(rawTitle, "md"),
        textFileName = sanitizeExportFileName(rawTitle, "txt"),
    )
}

/** 生成带标题与来源元数据的 Markdown 导出正文。 */
fun formatArtifactMarkdown(artifact: ChatArtifact): String = buildString {
    appendLine("# ${artifact.title}")
    appendLine()
    appendLine("> 来源：${artifact.sourceLabel}")
    appendLine("> 时间：${artifact.createdLabel}")
    appendLine()
    append(artifact.body)
    if (!artifact.body.endsWith('\n')) appendLine()
}

private const val CHAT_REPLACED_OPTION_PREFIX = "chat_replaced."
private const val CHAT_REPLACED_MAX_TURNS = 20

/** 编辑已发送消息后留存的原轮次单条消息快照（对齐桌面端 ReplacedTurns）。 */
data class ReplacedChatMessage(
    val role: String,
    val body: String,
    val attachment: String = "",
)

/** 编辑已发送消息前留存的整段被替换对话记录。 */
data class ReplacedChatTurn(
    val at: Long,
    val messages: List<ReplacedChatMessage>,
)

internal fun chatReplacedOptionKey(sessionId: String): String = CHAT_REPLACED_OPTION_PREFIX + sessionId

internal fun chatDraftKeys(id: String) = listOf(
    "draft.$id", "draft_file.$id", "draft_file_content.$id", "draft_file_bytes.$id", "draft_attachments.$id",
)

internal fun chatSessionKeys(id: String) = chatDraftKeys(id) + listOf(
    chatReplacedOptionKey(id), CHAT_WEBMODE_OPTION_PREFIX + id, "chat.web.$id",
)

internal fun encodeReplacedChatTurns(turns: List<ReplacedChatTurn>): String {
    val capped = turns.takeLast(CHAT_REPLACED_MAX_TURNS)
    if (capped.isEmpty()) return ""
    return MiniJson.encodeObject(
        mapOf(
            "turns" to capped.map { turn ->
                mapOf(
                    "at" to turn.at,
                    "messages" to turn.messages.map { msg ->
                        buildMap<String, Any> {
                            put("role", msg.role)
                            put("body", msg.body)
                            if (msg.attachment.isNotEmpty()) put("attachment", msg.attachment)
                        }
                    },
                )
            },
        ),
    )
}

internal fun decodeReplacedChatTurns(raw: String): List<ReplacedChatTurn> {
    if (raw.isBlank()) return emptyList()
    return runCatching {
        val root = MiniJson.parseObject(raw)
        val turnsList = (root["turns"] as? List<*>).orEmpty()
        turnsList.mapNotNull { item ->
            val obj = item as? Map<*, *> ?: return@mapNotNull null
            val at = (obj["at"] as? Number)?.toLong() ?: 0L
            val messages = (obj["messages"] as? List<*>).orEmpty().mapNotNull { entry ->
                val msg = entry as? Map<*, *> ?: return@mapNotNull null
                val role = msg["role"] as? String ?: return@mapNotNull null
                val body = msg["body"] as? String ?: ""
                val attachment = msg["attachment"] as? String ?: ""
                ReplacedChatMessage(role = role, body = body, attachment = attachment)
            }
            if (messages.isEmpty()) null else ReplacedChatTurn(at = at, messages = messages)
        }
    }.getOrDefault(emptyList())
}

fun Snapshot.replacedChatTurns(sessionId: String): List<ReplacedChatTurn> =
    if (sessionId.isBlank()) emptyList() else decodeReplacedChatTurns(option(chatReplacedOptionKey(sessionId)))

internal fun Entry.toReplacedChatMessage(): ReplacedChatMessage = ReplacedChatMessage(
    role = when (tag) {
        "user", "user_remote" -> "user"
        "image" -> "image"
        "video" -> "video"
        "file" -> "file"
        "error" -> "error"
        else -> "assistant"
    },
    body = when (tag) {
        "image" -> "[图片] ${title.ifBlank { "会话图片" }}"
        "video" -> "[视频] ${title.ifBlank { "会话视频" }}"
        "file" -> "[文件] ${title.ifBlank { "会话文件" }}"
        else -> body
    },
    attachment = if (tag in CHAT_MEDIA_MESSAGE_TAGS) "" else day,
)
