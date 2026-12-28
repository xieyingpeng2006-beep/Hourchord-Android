package com.hourchord.android

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import androidx.core.graphics.createBitmap
import androidx.core.net.toUri
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.UUID

private const val DOCUMENT_PAGE_IMAGE_MAX_BYTES = 600_000

private val documentMimeExtensions = mapOf(
    "application/pdf" to "pdf",
    "application/vnd.openxmlformats-officedocument.wordprocessingml.document" to "docx",
    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" to "xlsx",
    "application/vnd.openxmlformats-officedocument.presentationml.presentation" to "pptx",
    "application/msword" to "doc",
    "application/vnd.ms-excel" to "xls",
    "application/vnd.ms-powerpoint" to "ppt",
)

internal data class DocumentAttachmentImport(
    val primary: DraftAttachment,
    val visualPages: List<DraftAttachment> = emptyList(),
    val notices: List<String> = emptyList(),
)

internal fun isChatDocumentCandidate(mime: String, name: String): Boolean {
    val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
    return extension in setOf("pdf", "docx", "xlsx", "pptx", "doc", "xls", "ppt") ||
        mime.substringBefore(';').trim().lowercase(Locale.ROOT) in documentMimeExtensions
}

internal fun importChatDocumentAttachment(
    context: Context,
    uri: Uri,
    mime: String,
    name: String,
    reportedSize: Long,
): Result<DocumentAttachmentImport> = runCatching {
    val normalizedMime = mime.substringBefore(';').trim().lowercase(Locale.ROOT)
    val normalizedName = if (name.contains('.')) name else {
        documentMimeExtensions[normalizedMime]?.let { "$name.$it" } ?: name
    }
    validateAttachmentSize(reportedSize, DOCUMENT_MAX_BYTES.toLong(), "文档")?.let { error(it) }
    val primaryBase = DraftAttachment(
        uri = uri.toString(),
        name = normalizedName,
        mimeType = normalizedMime.ifBlank { "application/octet-stream" },
        sizeBytes = reportedSize,
        kind = ChatAttachmentKind.FILE,
    )
    legacyDocumentNotice(normalizedName)?.let { notice ->
        return@runCatching DocumentAttachmentImport(primaryBase, notices = listOf(notice))
    }
    val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
        readBoundedDocumentInput(input)
    } ?: error("无法打开所选文档")
    val notices = mutableListOf<String>()
    val extracted = runCatching { extractDocumentText(normalizedName, bytes) }.getOrElse { failure ->
        val reason = failure.message?.take(120) ?: "格式暂不支持"
        return@runCatching DocumentAttachmentImport(
            primaryBase,
            notices = listOf("$normalizedName 未读取正文：$reason；文件仅保存本机"),
        )
    }
    if (extracted.truncated) notices += "正文超过 60,000 字，已保留前 60,000 字；发送时仍会按会话上限合并"
    if (extracted.pageLimited) notices += "PDF 超过 80 页，仅解析前 80 页；未解析页面不会提供给模型"
    val visualPages = if (normalizedName.endsWith(".pdf", true) && extracted.visualPageNumbers.isNotEmpty()) {
        renderPdfPageAttachments(context, uri, normalizedName, extracted.visualPageNumbers, notices)
    } else emptyList()
    if (extracted.text.isBlank() && visualPages.isEmpty()) notices += "未提取到正文，可先将扫描件转换为可复制文本的 PDF"
    DocumentAttachmentImport(
        primary = primaryBase.copy(
            textContent = extracted.text,
            textTruncated = extracted.truncated || extracted.pageLimited,
        ),
        visualPages = visualPages,
        notices = notices,
    )
}

private fun readBoundedDocumentInput(input: java.io.InputStream): ByteArray {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    var total = 0
    while (true) {
        val count = input.read(buffer)
        if (count < 0) break
        if (count == 0) continue
        total += count
        if (total > DOCUMENT_MAX_BYTES) error("文档超过 10 MB 上限")
        output.write(buffer, 0, count)
    }
    return output.toByteArray()
}

private fun renderPdfPageAttachments(
    context: Context,
    uri: Uri,
    sourceName: String,
    requestedPages: List<Int>,
    notices: MutableList<String>,
): List<DraftAttachment> {
    val result = mutableListOf<DraftAttachment>()
    var renderedCount = 0
    try {
        context.contentResolver.openFileDescriptor(uri, "r")?.use { descriptor ->
            PdfRenderer(descriptor).use { renderer ->
                val directory = File(context.filesDir, "chat_pdf_pages")
                if (!directory.exists()) directory.mkdirs()
                requestedPages.map { it - 1 }.filter { it in 0 until renderer.pageCount }
                    .take(DOCUMENT_PDF_MAX_VISUAL_PAGES).forEach { pageIndex ->
                        val pageNumber = pageIndex + 1
                        try {
                            renderer.openPage(pageIndex).use { page ->
                                val scale = minOf(1024f / page.width.coerceAtLeast(1), 1024f / page.height.coerceAtLeast(1), 1f)
                                val width = (page.width * scale).toInt().coerceAtLeast(1)
                                val height = (page.height * scale).toInt().coerceAtLeast(1)
                                val bitmap = createBitmap(width, height)
                                try {
                                    Canvas(bitmap).drawColor(Color.WHITE)
                                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                    val jpeg = compressPdfPage(bitmap, DOCUMENT_PAGE_IMAGE_MAX_BYTES)
                                    // 每次导入独立生成；发送后不会被后续草稿清理或同名文件覆盖。
                                    val file = File(directory, "page-${UUID.randomUUID()}.jpg")
                                    FileOutputStream(file).use { it.write(jpeg) }
                                    val baseName = sourceName.substringBeforeLast('.').take(64)
                                    result += DraftAttachment(
                                        uri = file.toUri().toString(),
                                        name = "$baseName · 第 $pageNumber 页.jpg",
                                        mimeType = "image/jpeg",
                                        sizeBytes = file.length(),
                                        kind = ChatAttachmentKind.IMAGE,
                                    )
                                    renderedCount += 1
                                } finally {
                                    bitmap.recycle()
                                }
                            }
                        } catch (_: Exception) {
                            // 单页打开或渲染失败不影响其他页和已提取正文。
                        }
                    }
            }
        }
    } catch (_: Exception) {
        // 仅将页图降级为不可用，不回滚正文或原附件。
    }
    if (requestedPages.isNotEmpty()) {
        if (renderedCount > 0) notices += "$renderedCount 个低文本页已生成本机页图；默认不上传，需单独开启图片发送"
        if (renderedCount < minOf(requestedPages.size, DOCUMENT_PDF_MAX_VISUAL_PAGES)) {
            notices += "部分 PDF 页图未能生成，已保留原文件和可提取正文"
        }
    }
    return result
}

internal fun deleteDocumentPageAttachment(context: Context, uriString: String) {
    runCatching {
        val uri = uriString.toUri()
        if (uri.scheme != "file") return
        val directory = File(context.filesDir, "chat_pdf_pages").canonicalFile
        val file = File(requireNotNull(uri.path)).canonicalFile
        if (file.parentFile == directory && file.name.startsWith("page-") && file.extension == "jpg") {
            file.delete()
        }
    }
}

private fun compressPdfPage(bitmap: Bitmap, maxBytes: Int): ByteArray {
    for (quality in listOf(82, 68, 54, 42)) {
        val output = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, quality, output)
        if (output.size() <= maxBytes) return output.toByteArray()
    }
    error("PDF 页图压缩后仍超过体积预算")
}
