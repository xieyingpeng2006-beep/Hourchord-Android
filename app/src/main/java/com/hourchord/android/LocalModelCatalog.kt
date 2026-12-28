package com.hourchord.android

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID

/**
 * Phase 3A 本机模型组件管理器（与桌面 local_agent.rs 100% 同源注册表、三路断点续传与 GGUF 校验）。
 * 仅提供纯模型目录/存储/传输抽象，不自动触发联网下载，不打入 APK assets。
 */
internal data class LocalModelSpec(
    val id: String,
    val name: String,
    val tier: LocalModelTier,
    val sizeBytes: Long,
    val fileName: String,
    val sha256: String,
    val domesticUrl: String,
    val internationalUrl: String,
) {
    init {
        require(id.isNotBlank() && name.isNotBlank() && fileName.isNotBlank())
        require(sizeBytes == tier.expectedBytes && sizeBytes > 24L)
        require(Regex("^[0-9a-f]{64}$").matches(sha256))
        require(domesticUrl.startsWith("https://") && internationalUrl.startsWith("https://"))
    }
}

internal val REGISTERED_LOCAL_MODELS: List<LocalModelSpec> = listOf(
    LocalModelSpec(
        id = "qwen3.5-0.8b-local",
        name = "Qwen3.5-0.8B",
        tier = LocalModelTier.QWEN_0_8B,
        sizeBytes = 532_517_120L,
        fileName = "Qwen3.5-0.8B-Q4_K_M.gguf",
        sha256 = "bd258782e35f7f458f8aced1adc053e6e92e89bc735ba3be89d38a06121dc517",
        domesticUrl = "https://modelscope.cn/models/unsloth/Qwen3.5-0.8B-GGUF/resolve/88467eb7c8e3b6e7894c794f373050d4dbc6ae8a/Qwen3.5-0.8B-Q4_K_M.gguf",
        internationalUrl = "https://huggingface.co/unsloth/Qwen3.5-0.8B-GGUF/resolve/6ab461498e2023f6e3c1baea90a8f0fe38ab64d0/Qwen3.5-0.8B-Q4_K_M.gguf?download=true",
    ),
    LocalModelSpec(
        id = "qwen3.5-2b-local",
        name = "Qwen3.5-2B",
        tier = LocalModelTier.QWEN_2B,
        sizeBytes = 1_280_835_840L,
        fileName = "Qwen3.5-2B-Q4_K_M.gguf",
        sha256 = "aaf42c8b7c3cab2bf3d69c355048d4a0ee9973d48f16c731c0520ee914699223",
        domesticUrl = "https://modelscope.cn/models/unsloth/Qwen3.5-2B-GGUF/resolve/90057e31161eb95cc0bc1413c4f53b44de9b49c8/Qwen3.5-2B-Q4_K_M.gguf",
        internationalUrl = "https://huggingface.co/unsloth/Qwen3.5-2B-GGUF/resolve/802854bfd388ed92748de119df31327962811548/Qwen3.5-2B-Q4_K_M.gguf?download=true",
    ),
    LocalModelSpec(
        id = "qwen3.5-4b-local",
        name = "Qwen3.5-4B",
        tier = LocalModelTier.QWEN_4B,
        sizeBytes = 2_740_937_888L,
        fileName = "Qwen3.5-4B-Q4_K_M.gguf",
        sha256 = "00fe7986ff5f6b463e62455821146049db6f9313603938a70800d1fb69ef11a4",
        domesticUrl = "https://modelscope.cn/models/unsloth/Qwen3.5-4B-GGUF/resolve/167b4afc359863325cb4164418c715421b4e9118/Qwen3.5-4B-Q4_K_M.gguf",
        internationalUrl = "https://huggingface.co/unsloth/Qwen3.5-4B-GGUF/resolve/e87f176479d0855a907a41277aca2f8ee7a09523/Qwen3.5-4B-Q4_K_M.gguf?download=true",
    ),
    LocalModelSpec(
        id = "qwen3.5-9b-local",
        name = "Qwen3.5-9B",
        tier = LocalModelTier.QWEN_9B,
        sizeBytes = 5_680_522_464L,
        fileName = "Qwen3.5-9B-Q4_K_M.gguf",
        sha256 = "03b74727a860a56338e042c4420bb3f04b2fec5734175f4cb9fa853daf52b7e8",
        domesticUrl = "https://modelscope.cn/models/unsloth/Qwen3.5-9B-GGUF/resolve/ae90f0d1c1be2b9250b0ef68265615f6fe3c777b/Qwen3.5-9B-Q4_K_M.gguf",
        internationalUrl = "https://huggingface.co/unsloth/Qwen3.5-9B-GGUF/resolve/3885219b6810b007914f3a7950a8d1b469d598a5/Qwen3.5-9B-Q4_K_M.gguf?download=true",
    ),
)

/**
 * 冻结的 Phase 0 端侧候选模型规范（仅本机导入/核验，不发起联网下载、不打入 APK assets）。
 */
internal data class PinnedLocalCandidateSpec(
    val tag: String,
    val displayName: String,
    val tier: LocalModelTier,
    val quant: String,
    val fileName: String,
    val sizeBytes: Long,
    val sha256: String,
    val alignedPrefixBlockTokens: Int = 768,
    val batchSize: Int = 256,
    val defaultSmeMode: SmeMode = SmeMode.DISABLED,
    val lowMemoryFallbackSmeMode: SmeMode = SmeMode.DISABLED,
) {
    init {
        require(tag.isNotBlank() && displayName.isNotBlank() && quant.isNotBlank() && fileName.isNotBlank())
        require(sizeBytes > GGUF_HEADER_BYTES)
        require(Regex("^[0-9a-f]{64}$").matches(sha256))
        require(batchSize > 0 && alignedPrefixBlockTokens >= batchSize && alignedPrefixBlockTokens % batchSize == 0)
    }
}

internal val PINNED_PHASE0_LOCAL_CANDIDATES: List<PinnedLocalCandidateSpec> = listOf(
    PinnedLocalCandidateSpec(
        tag = "v6_2-2b-q5",
        displayName = "Qwen3.5-2B v6.2 Q5_K_M",
        tier = LocalModelTier.QWEN_2B,
        quant = "Q5_K_M",
        fileName = "Qwen3.5-2B-v6_2-lora-Q5_K_M.gguf",
        sizeBytes = 1_416_689_280L,
        sha256 = "4e4f5d28d07a5207dfb4b664f4532b109399a1058578cf3709c765e168fd592f",
    ),
    PinnedLocalCandidateSpec(
        tag = "v6_2-2b-im-q4",
        displayName = "Qwen3.5-2B v6.2 imatrix Q4_K_M",
        tier = LocalModelTier.QWEN_2B,
        quant = "Q4_K_M",
        fileName = "Qwen3.5-2B-v6_2-lora-imatrix-Q4_K_M.gguf",
        sizeBytes = 1_285_207_904L,
        sha256 = "12a548b56ad92264881c277382e7a1b5b3877ac179ec9111c668e29e73b196d4",
    ),
)

internal enum class ModelDownloadProxyMode {
    DIRECT_NO_PROXY,
    SYSTEM_PROXY,
}

internal data class ModelDownloadRoute(
    val label: String,
    val url: String,
    val proxyMode: ModelDownloadProxyMode,
)

internal fun buildModelDownloadRoutes(spec: LocalModelSpec): List<ModelDownloadRoute> {
    val routes = listOf(
        ModelDownloadRoute("魔搭直连", spec.domesticUrl, ModelDownloadProxyMode.DIRECT_NO_PROXY),
        ModelDownloadRoute("Hugging Face", spec.internationalUrl, ModelDownloadProxyMode.SYSTEM_PROXY),
        ModelDownloadRoute("魔搭", spec.domesticUrl, ModelDownloadProxyMode.SYSTEM_PROXY),
    )
    require(routes.all { it.url.startsWith("https://") })
    return routes
}

/**
 * 校验 HTTP 200 / 206 续传响应头与长度，返回本次应写入的文件起始偏移量。
 */
internal fun validateResumeHttpResponse(
    offset: Long,
    totalSize: Long,
    httpCode: Int,
    contentRange: String?,
    contentLength: Long?,
): Long {
    require(offset >= 0L && totalSize > 0L && offset <= totalSize)
    val startOffset = when (httpCode) {
        200 -> 0L
        206 -> {
            if (offset <= 0L || offset >= totalSize) {
                throw IllegalStateException("非法的 HTTP 206 续传状态（offset=$offset）")
            }
            val expectedRange = "bytes $offset-${totalSize - 1}/$totalSize"
            if (contentRange != expectedRange) {
                throw IllegalStateException("下载返回的续传位置不匹配：$contentRange")
            }
            offset
        }
        else -> throw IllegalStateException("模型下载失败（HTTP $httpCode）")
    }
    if (contentLength != null && contentLength != totalSize - startOffset) {
        throw IllegalStateException("下载源返回的文件长度不匹配")
    }
    return startOffset
}

internal data class ModelHttpDownloadResponse(
    val httpCode: Int,
    val contentRange: String? = null,
    val contentLength: Long? = null,
    val body: InputStream,
)

internal interface ModelDownloadTransport {
    fun fetch(route: ModelDownloadRoute, rangeStart: Long): ModelHttpDownloadResponse
}

internal enum class ModelDownloadStatus {
    COMPLETED,
    ALREADY_VERIFIED,
    PAUSED,
}

internal data class ModelDownloadResult(
    val status: ModelDownloadStatus,
    val file: File,
    val routeUsed: String? = null,
    val receivedBytes: Long = 0L,
)

internal data class CustomGgufModel(
    val id: String,
    val name: String,
    val fileName: String,
    val sizeBytes: Long,
)

private const val GGUF_HEADER_BYTES = 24
private val uuidPattern = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

internal fun validateGgufHeaderBytes(header: ByteArray, totalSize: Long) {
    if (header.size < GGUF_HEADER_BYTES || totalSize <= GGUF_HEADER_BYTES) {
        throw IllegalArgumentException("GGUF 模型文件不完整")
    }
    val magic = String(header, 0, 4, Charsets.US_ASCII)
    if (magic != "GGUF") {
        throw IllegalArgumentException("请选择完整的 GGUF v2 或 v3 模型文件")
    }
    val version = (header[4].toInt() and 0xFF) or
        ((header[5].toInt() and 0xFF) shl 8) or
        ((header[6].toInt() and 0xFF) shl 16) or
        ((header[7].toInt() and 0xFF) shl 24)
    if (version != 2 && version != 3) {
        throw IllegalArgumentException("仅支持 GGUF v2 或 v3 版本")
    }
    var tensors = 0L
    for (i in 0 until 8) {
        tensors = tensors or ((header[8 + i].toLong() and 0xFFL) shl (i * 8))
    }
    if (tensors == 0L) {
        throw IllegalArgumentException("GGUF 模型张量数量为 0")
    }
}

internal fun validateGgufFile(file: File) {
    if (!file.isFile) throw IllegalArgumentException("模型文件不存在")
    val size = file.length()
    val header = ByteArray(GGUF_HEADER_BYTES)
    FileInputStream(file).use { input ->
        var read = 0
        while (read < GGUF_HEADER_BYTES) {
            val n = input.read(header, read, GGUF_HEADER_BYTES - read)
            if (n < 0) break
            read += n
        }
        if (read < GGUF_HEADER_BYTES) throw IllegalArgumentException("GGUF 模型文件头不完整")
    }
    validateGgufHeaderBytes(header, size)
}

internal fun computeFileSha256(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val buf = ByteArray(64 * 1024)
    FileInputStream(file).use { input ->
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            digest.update(buf, 0, n)
        }
    }
    return buildString(64) {
        for (b in digest.digest()) {
            val v = b.toInt() and 0xFF
            append("0123456789abcdef"[v ushr 4])
            append("0123456789abcdef"[v and 0x0F])
        }
    }
}

private fun sanitizeCustomModelName(raw: String): String {
    val noParent = raw.replace("..", "_")
    val cleaned = buildString {
        for (ch in noParent) {
            if (length >= 64) break
            append(
                if (ch.isISOControl() || ch in "<>:\"/\\|?*") '_' else ch,
            )
        }
    }.trim(' ', '.')
    return cleaned.ifEmpty { "GGUF" }
}

internal class LocalModelStore(val modelsDir: File) {
    private companion object {
        val writers = Array(32) { Any() }
    }

    // 同进程先串行，避免重叠文件锁。独立进程也必须持有同一路径的文件锁。
    private fun <T> withModelLock(fileName: String, action: () -> T): T {
        require(fileName.endsWith(".gguf") && '/' !in fileName && '\\' !in fileName && ':' !in fileName)
        val root = modelsDir.canonicalFile
        check(root.isDirectory || root.mkdirs() || root.isDirectory) { "无法创建模型目录" }
        val lock = File(root, ".$fileName.lock")
        return synchronized(writers[Math.floorMod(lock.path.hashCode(), writers.size)]) {
            check(listOf(fileName, "$fileName.part", lock.name).none {
                java.nio.file.Files.isSymbolicLink(File(root, it).toPath())
            }) { "模型路径不能是符号链接" }
            java.io.RandomAccessFile(lock, "rw").use { file ->
                file.channel.lock().use { action() }
            }
        }
    }

    fun finalFile(spec: LocalModelSpec): File = File(modelsDir, spec.fileName)
    fun partFile(spec: LocalModelSpec): File = File(modelsDir, "${spec.fileName}.part")

    fun isVerified(spec: LocalModelSpec): Boolean =
        isFileVerified(finalFile(spec), spec.sizeBytes, spec.sha256)

    /** 仅校验本机目录内已存在的冻结候选模型（拒绝符号链接，验证长度、GGUF v2/v3 头与 SHA-256，绝不联网）。 */
    fun findVerifiedPinnedCandidate(spec: PinnedLocalCandidateSpec): File? {
        if (File(spec.fileName).name != spec.fileName || '/' in spec.fileName || '\\' in spec.fileName ||
            ':' in spec.fileName || !spec.fileName.endsWith(".gguf")) return null
        val target = File(modelsDir, spec.fileName)
        if (java.nio.file.Files.isSymbolicLink(target.toPath())) return null
        if (!target.isFile || target.length() != spec.sizeBytes) return null
        return try {
            validateGgufFile(target)
            if (computeFileSha256(target) == spec.sha256) target else null
        } catch (_: Exception) {
            null
        }
    }

    private fun isFileVerified(target: File, expectedBytes: Long, expectedSha256: String): Boolean =
        target.isFile && target.length() == expectedBytes && computeFileSha256(target) == expectedSha256

    /**
     * 三路断点下载状态机：
     * - 校验剩余空间 >= 剩余字节 + 300 MiB；
     * - 按 魔搭直连 -> Hugging Face -> 魔搭（系统代理）依次回退；
     * - 暂停时保留 .part；完成后流式校验 SHA-256，不符删 .part 抛错绝不激活；
     * - 校验通过后原子 rename 激活。
     */
    fun downloadRegistered(
        spec: LocalModelSpec,
        transport: ModelDownloadTransport,
        freeDiskBytes: Long?,
        isPaused: () -> Boolean = { false },
    ): ModelDownloadResult = downloadVerified(
        fileName = spec.fileName,
        expectedBytes = spec.sizeBytes,
        expectedSha256 = spec.sha256,
        routes = buildModelDownloadRoutes(spec),
        transport = transport,
        freeDiskBytes = freeDiskBytes,
        isPaused = isPaused,
    )

    internal fun downloadVerified(
        fileName: String,
        expectedBytes: Long,
        expectedSha256: String,
        routes: List<ModelDownloadRoute>,
        transport: ModelDownloadTransport,
        freeDiskBytes: Long?,
        isPaused: () -> Boolean = { false },
    ): ModelDownloadResult = withModelLock(fileName) {
        downloadLocked(fileName, expectedBytes, expectedSha256, routes, transport, freeDiskBytes, isPaused)
    }

    private fun downloadLocked(
        fileName: String, expectedBytes: Long, expectedSha256: String, routes: List<ModelDownloadRoute>,
        transport: ModelDownloadTransport, freeDiskBytes: Long?, isPaused: () -> Boolean,
    ): ModelDownloadResult {
        require(fileName.isNotBlank() && expectedBytes > 0L && routes.isNotEmpty())
        require(routes.all { it.url.startsWith("https://") })
        val target = File(modelsDir, fileName)
        if (isFileVerified(target, expectedBytes, expectedSha256)) {
            return ModelDownloadResult(ModelDownloadStatus.ALREADY_VERIFIED, target, receivedBytes = expectedBytes)
        }
        val part = File(modelsDir, "$fileName.part")
        val existingOffset = if (part.isFile) part.length().coerceAtMost(expectedBytes + 1) else 0L
        if (existingOffset == expectedBytes) {
            if (!activateVerified(part, target, expectedBytes, expectedSha256, isPaused)) {
                return ModelDownloadResult(ModelDownloadStatus.PAUSED, part, receivedBytes = expectedBytes)
            }
            return ModelDownloadResult(ModelDownloadStatus.COMPLETED, target, receivedBytes = expectedBytes)
        }
        if (existingOffset > expectedBytes) {
            part.delete()
        }
        val startOffset = if (part.isFile) part.length() else 0L
        val remaining = expectedBytes - startOffset
        if (!checkModelDownloadSpace(freeDiskBytes, remaining)) {
            throw IllegalStateException("可用磁盘空间不足（需含 300 MiB 缓冲）")
        }
        if (!modelsDir.exists() && !modelsDir.mkdirs()) {
            throw IllegalStateException("无法创建模型目录")
        }

        val failures = ArrayList<String>()
        for (route in routes) {
            if (isPaused()) {
                return ModelDownloadResult(
                    ModelDownloadStatus.PAUSED,
                    part,
                    routeUsed = route.label,
                    receivedBytes = if (part.isFile) part.length() else 0L,
                )
            }
            val currentOffset = if (part.isFile) part.length() else 0L
            try {
                val response = transport.fetch(route, currentOffset)
                val writeOffset = response.body.use { body ->
                    val resolvedStart = validateResumeHttpResponse(
                        offset = currentOffset,
                        totalSize = expectedBytes,
                        httpCode = response.httpCode,
                        contentRange = response.contentRange,
                        contentLength = response.contentLength,
                    )
                    if (isPaused()) {
                        return ModelDownloadResult(
                            ModelDownloadStatus.PAUSED,
                            part,
                            routeUsed = route.label,
                            receivedBytes = resolvedStart,
                        )
                    }
                    var written = resolvedStart
                    val append = resolvedStart > 0L
                    FileOutputStream(part, append).use { out ->
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            if (isPaused()) {
                                out.flush()
                                return ModelDownloadResult(
                                    ModelDownloadStatus.PAUSED,
                                    part,
                                    routeUsed = route.label,
                                    receivedBytes = written,
                                )
                            }
                            val n = body.read(buffer)
                            if (n < 0) break
                            written += n
                            if (written > expectedBytes) {
                                throw IllegalStateException("下载文件超过指定模型的大小")
                            }
                            out.write(buffer, 0, n)
                        }
                        out.flush()
                        out.fd.sync()
                    }
                    written
                }
                if (writeOffset != expectedBytes) {
                    throw IllegalStateException("下载未完成（$writeOffset/$expectedBytes）")
                }
                if (!activateVerified(part, target, expectedBytes, expectedSha256, isPaused)) {
                    return ModelDownloadResult(ModelDownloadStatus.PAUSED, part, receivedBytes = expectedBytes)
                }
                return ModelDownloadResult(
                    ModelDownloadStatus.COMPLETED,
                    target,
                    routeUsed = route.label,
                    receivedBytes = expectedBytes,
                )
            } catch (e: java.util.concurrent.CancellationException) {
                throw e
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw e
            } catch (e: java.nio.file.FileSystemException) {
                throw e
            } catch (e: Exception) {
                failures.add("${route.label}：${e.message.orEmpty()}")
            }
        }
        throw IllegalStateException(failures.joinToString("；"))
    }

    private fun activateVerified(
        part: File, target: File, expectedBytes: Long, expectedSha256: String, isPaused: () -> Boolean,
    ): Boolean {
        if (isPaused()) return false
        if (!part.isFile || part.length() != expectedBytes) {
            part.delete()
            throw IllegalStateException("模型文件字节数不匹配")
        }
        val actualSha = computeFileSha256(part)
        if (actualSha != expectedSha256) {
            part.delete()
            throw IllegalStateException("模型 SHA-256 校验失败，已删除临时文件")
        }
        if (isPaused()) return false
        // 不支持原子移动时保留原文件和已校验的分片，禁止向正式路径直接复制。
        java.nio.file.Files.move(part.toPath(), target.toPath(),
            java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        return true
    }

    fun importCustomGguf(
        source: File,
        displayName: String?,
        freeDiskBytes: Long?,
    ): CustomGgufModel {
        if (!source.isFile || !source.name.endsWith(".gguf", ignoreCase = true)) {
            throw IllegalArgumentException("请选择 .gguf 模型文件")
        }
        validateGgufFile(source)
        val size = source.length()
        if (!checkModelDownloadSpace(freeDiskBytes, size)) {
            throw IllegalStateException("可用磁盘空间不足（需含 300 MiB 缓冲）")
        }
        if (!modelsDir.exists() && !modelsDir.mkdirs()) {
            throw IllegalStateException("无法创建模型目录")
        }
        val baseName = displayName?.trim()?.takeIf { it.isNotEmpty() } ?: source.nameWithoutExtension
        val safeName = sanitizeCustomModelName(baseName)
        val staging = File(modelsDir, ".hourchord-model-${UUID.randomUUID()}.tmp")
        try {
            source.inputStream().use { input ->
                staging.outputStream().use { output -> input.copyTo(output) }
            }
            if (staging.length() != size || source.length() != size) {
                throw IllegalStateException("导入期间源模型文件发生变化，请重试")
            }
            validateGgufFile(staging)
            val id = "custom-${UUID.randomUUID()}"
            val fileName = "${id}_$safeName.gguf"
            val target = File(modelsDir, fileName)
            if (!staging.renameTo(target)) {
                throw IllegalStateException("无法启用自定义模型")
            }
            return CustomGgufModel(id = id, name = safeName, fileName = fileName, sizeBytes = size)
        } finally {
            if (staging.exists()) staging.delete()
        }
    }

    fun listCustomModels(): List<CustomGgufModel> {
        val files = modelsDir.listFiles() ?: return emptyList()
        return files.mapNotNull { file ->
            if (!file.isFile || file.length() <= GGUF_HEADER_BYTES) return@mapNotNull null
            val name = file.name
            if (!name.startsWith("custom-") || !name.endsWith(".gguf")) return@mapNotNull null
            val stem = name.removePrefix("custom-").removeSuffix(".gguf")
            val sep = stem.indexOf('_')
            if (sep <= 0 || sep == stem.lastIndex) return@mapNotNull null
            val uuid = stem.substring(0, sep)
            val display = stem.substring(sep + 1)
            if (!uuidPattern.matches(uuid) || display.isEmpty()) return@mapNotNull null
            CustomGgufModel("custom-$uuid", display, name, file.length())
        }.sortedWith(compareBy<CustomGgufModel> { it.name }.thenBy { it.id })
    }

    fun removeModel(id: String): Boolean {
        val registered = REGISTERED_LOCAL_MODELS.firstOrNull { it.id == id }
        if (registered != null) return withModelLock(registered.fileName) {
            val partRemoved = partFile(registered).let { it.exists() && it.delete() }
            val fileRemoved = finalFile(registered).let { it.exists() && it.delete() }
            partRemoved || fileRemoved
        }
        val custom = listCustomModels().firstOrNull { it.id == id } ?: return false
        return File(modelsDir, custom.fileName).delete()
    }
}
