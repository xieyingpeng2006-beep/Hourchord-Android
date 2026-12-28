package com.hourchord.android

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.Process
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.json.JSONArray

internal const val INFER_PREFIX_ASSET = "infer/prefix.txt"
internal const val INFER_PREFIX_SHA256 = "e13d15bfc77af5a98fe6b5e8bd1991e4e8f1021cfc41a431cbf24fe75ccfdb13"
internal const val INFER_NOTICE_ASSET = "infer/NOTICE.txt"
internal const val INFER_MODELS_DIR_NAME = "models"
private const val INFER_CTX_SIZE = 2048
private const val INFER_MAX_OUTPUT_TOKENS = 180
private const val INFER_COLD_PEAK_MIB = 3_150L
private const val INFER_WARM_DELTA_MIB = 320L

internal fun inferGrammarAssetPath(grammar: InferGrammar): String = "infer/${grammar.digest}.gbnf"

private fun ByteArray.inferSha256Hex(): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(this)
    return buildString(digest.size * 2) {
        for (b in digest) {
            val v = b.toInt() and 0xFF
            append("0123456789abcdef"[v ushr 4])
            append("0123456789abcdef"[v and 0x0F])
        }
    }
}

private fun Context.readInferMemoryBudget(): MemoryBudgetResult {
    val am = getSystemService(ActivityManager::class.java) ?: return MemoryBudgetResult(
        availableBudgetBytes = 0L,
        safetyMarginBytes = MIN_MEMORY_SAFETY_MARGIN_BYTES,
        validReadings = false,
        lowMemoryFlag = false,
    )
    val info = ActivityManager.MemoryInfo()
    am.getMemoryInfo(info)
    return computeAvailableMemoryBudget(info.totalMem, info.availMem, info.threshold, info.lowMemory)
}

/**
 * 主工程 `:infer` 独立进程生产版多变体原生推理后端（6 库精简集：v8.6 首选，v8.0 兜底，固定禁用 SME）。
 * 仅从 `filesDir/models/` 单 inode 校验并加载冻结模型；绝不联网下载、绝不输出原文或写入 trace 文件。
 */
internal class NativeLocalInferBackend(private val app: Context) : LocalInferBackend {
    private external fun nativeRun(
        fd: Int,
        mode: Int,
        variant: ByteArray,
        threads: Int,
        maxTokens: Int,
        prefix: ByteArray,
        input: ByteArray,
        grammar: ByteArray,
    ): ByteArray?
    private external fun nativeCounts(): Long
    private external fun nativeMode(): Int
    private external fun nativeVariant(): String
    private external fun nativeBegin()
    private external fun nativeCancel()
    private external fun nativeUnload()

    private val prefixBytes by lazy {
        app.assets.open(INFER_PREFIX_ASSET).use { it.readBytes() }.also {
            check(it.inferSha256Hex() == INFER_PREFIX_SHA256) { "公开推理前缀摘要不匹配" }
        }
    }
    private val grammarCache = ConcurrentHashMap<InferGrammar, ByteArray>()

    @Volatile private var cancelled = false
    @Volatile private var lastCancelReason: PolicyReason? = null
    private var loaded = false

    private fun grammarBytes(grammar: InferGrammar): ByteArray = grammarCache.getOrPut(grammar) {
        app.assets.open(inferGrammarAssetPath(grammar)).use { it.readBytes() }.also {
            check(it.inferSha256Hex() == grammar.digest) { "GBNF 语法摘要不匹配" }
        }
    }

    override fun begin() {
        cancelled = false
        lastCancelReason = null
        nativeBegin()
    }

    override fun cancel() {
        cancelled = true
        nativeCancel()
    }

    override fun unload() {
        nativeUnload()
        loaded = false
    }

    // 同一私有 inode 打开后校验文件类型、字节数、GGUF 头与全量 SHA-256，防 TOCTOU 与符号链接劫持。
    private fun openVerifiedModel(candidate: PinnedLocalCandidateSpec): ParcelFileDescriptor? {
        val dir = File(app.filesDir, INFER_MODELS_DIR_NAME)
        val path = File(dir, candidate.fileName)
        val fd = try {
            Os.open(path.path, OsConstants.O_RDONLY or OsConstants.O_CLOEXEC or OsConstants.O_NOFOLLOW, 0)
        } catch (_: Exception) {
            return null
        }
        try {
            val st = Os.fstat(fd)
            if (!OsConstants.S_ISREG(st.st_mode) || st.st_size != candidate.sizeBytes) return null
            val digest = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(256 * 1024)
            var seen = 0L
            while (true) {
                if (cancelled) return null
                val n = Os.read(fd, buf, 0, buf.size)
                if (n == 0) break
                if (seen == 0L) {
                    if (n < 24) return null
                    try {
                        validateGgufHeaderBytes(buf, st.st_size)
                    } catch (_: Exception) {
                        return null
                    }
                }
                digest.update(buf, 0, n)
                seen += n
            }
            if (seen != st.st_size || digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xFF) } != candidate.sha256) {
                return null
            }
            Os.lseek(fd, 0, OsConstants.SEEK_SET)
            return ParcelFileDescriptor.dup(fd)
        } catch (_: Exception) {
            return null
        } finally {
            runCatching { Os.close(fd) }
        }
    }

    private fun checkLiveRisk(foregroundUserInitiated: Boolean): PolicyReason? {
        evaluateInferHardwareGate(app.readLiveInferGateSnapshot(), foregroundUserInitiated)?.let { return it }
        if (!app.readInferMemoryBudget().canFit(0L)) return PolicyReason.MEMORY_LOW_FLAG
        return null
    }

    override fun infer(request: LocalInferRequest): LocalInferResponse {
        val candidate = PINNED_PHASE0_LOCAL_CANDIDATES.firstOrNull { it.sha256 == request.modelSha256 }
            ?: return request.failure(LocalInferErrorCode.INVALID_REQUEST)
        val inputBytes = request.prompt.toByteArray(Charsets.UTF_8)
        if (request.taskType != LocalInferTaskType.MEMORY_EXTRACTION ||
            request.ctxSize != INFER_CTX_SIZE ||
            request.threads !in 1..4 ||
            request.maxTokens !in 1..INFER_MAX_OUTPUT_TOKENS ||
            request.prefixCacheBlockTokens != 768 ||
            inputBytes.isEmpty() ||
            inputBytes.size > 131_072
        ) {
            return request.failure(LocalInferErrorCode.INVALID_REQUEST)
        }

        // 主工程 6 库精简集固定禁用 SME，且仅允许打包的 v8.6 / v8.0 两个后端。
        if (request.smeMode != SmeMode.DISABLED ||
            (request.diagnosticBackendVariant.isNotEmpty() && request.diagnosticBackendVariant !in MAIN_APP_PACKAGED_CPU_VARIANTS)
        ) {
            return request.failure(LocalInferErrorCode.POLICY_BLOCKED, PolicyReason.PROFILE_UNVERIFIED_OR_STALE)
        }
        val activeMode = nativeMode()
        if (activeMode >= 0 && activeMode != 0) {
            return request.failure(LocalInferErrorCode.POLICY_BLOCKED, PolicyReason.PROFILE_UNVERIFIED_OR_STALE)
        }
        val pinnedVariant = nativeVariant()
        if (pinnedVariant.isNotEmpty() &&
            request.diagnosticBackendVariant.isNotEmpty() &&
            pinnedVariant != request.diagnosticBackendVariant
        ) {
            return request.failure(LocalInferErrorCode.POLICY_BLOCKED, PolicyReason.PROFILE_UNVERIFIED_OR_STALE)
        }

        val requiredMiB = if (loaded) INFER_WARM_DELTA_MIB else INFER_COLD_PEAK_MIB
        checkLiveRisk(request.foregroundUserInitiated)?.let {
            return request.failure(LocalInferErrorCode.POLICY_BLOCKED, it)
        }
        if (!app.readInferMemoryBudget().canFit(requiredMiB * MIB_BYTES)) {
            return request.failure(LocalInferErrorCode.POLICY_BLOCKED, PolicyReason.MEMORY_BUDGET_INSUFFICIENT)
        }

        val prefix = try {
            prefixBytes
        } catch (_: Exception) {
            return request.failure(LocalInferErrorCode.INVALID_RESPONSE)
        }
        val grammar = try {
            grammarBytes(request.grammar)
        } catch (_: Exception) {
            return request.failure(LocalInferErrorCode.INVALID_RESPONSE)
        }

        val watcher = Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "hc-infer-watch").apply { isDaemon = true }
        }
        val previousPriority = Process.getThreadPriority(Process.myTid())
        try {
            val power = app.getSystemService(PowerManager::class.java)
            if (power != null && !power.isInteractive) {
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            }
            watcher.scheduleWithFixedDelay({
                val reason = runCatching { checkLiveRisk(request.foregroundUserInitiated) }
                    .getOrDefault(PolicyReason.THERMAL_UNKNOWN_UNATTENDED_BLOCKED)
                if (reason != null) {
                    lastCancelReason = reason
                    cancel()
                }
            }, 1L, 1L, TimeUnit.SECONDS)

            val packet = if (loaded) {
                if (cancelled) {
                    val reason = lastCancelReason
                    return if (reason != null) request.failure(LocalInferErrorCode.POLICY_BLOCKED, reason)
                    else request.failure(LocalInferErrorCode.CANCELLED)
                }
                if (!app.readInferMemoryBudget().canFit(requiredMiB * MIB_BYTES)) {
                    return request.failure(LocalInferErrorCode.POLICY_BLOCKED, PolicyReason.MEMORY_BUDGET_INSUFFICIENT)
                }
                nativeRun(
                    -1,
                    0,
                    request.diagnosticBackendVariant.toByteArray(Charsets.UTF_8),
                    request.threads,
                    request.maxTokens,
                    prefix,
                    inputBytes,
                    grammar,
                )
            } else {
                val pfd = openVerifiedModel(candidate)
                if (pfd == null) {
                    val reason = lastCancelReason
                    return when {
                        reason != null -> request.failure(LocalInferErrorCode.POLICY_BLOCKED, reason)
                        cancelled -> request.failure(LocalInferErrorCode.CANCELLED)
                        else -> request.failure(
                            LocalInferErrorCode.POLICY_BLOCKED,
                            PolicyReason.MODEL_NOT_INSTALLED_OR_CORRUPTED,
                        )
                    }
                }
                pfd.use { file ->
                    if (cancelled) {
                        val reason = lastCancelReason
                        return if (reason != null) request.failure(LocalInferErrorCode.POLICY_BLOCKED, reason)
                        else request.failure(LocalInferErrorCode.CANCELLED)
                    }
                    if (!app.readInferMemoryBudget().canFit(requiredMiB * MIB_BYTES)) {
                        return request.failure(LocalInferErrorCode.POLICY_BLOCKED, PolicyReason.MEMORY_BUDGET_INSUFFICIENT)
                    }
                    nativeRun(
                        file.fd,
                        0,
                        request.diagnosticBackendVariant.toByteArray(Charsets.UTF_8),
                        request.threads,
                        request.maxTokens,
                        prefix,
                        inputBytes,
                        grammar,
                    )
                }
            } ?: run {
                loaded = false
                val reason = lastCancelReason
                return if (reason != null) request.failure(LocalInferErrorCode.POLICY_BLOCKED, reason)
                else request.failure(if (cancelled) LocalInferErrorCode.CANCELLED else LocalInferErrorCode.INVALID_RESPONSE)
            }

            val counts = nativeCounts()
            val tokens = counts ushr 32
            val steps = counts and 0xFFFF_FFFFL
            val maxInputTokens = (INFER_CTX_SIZE - request.maxTokens).toLong()
            if (packet.size == 1) {
                loaded = false
                val code = if (packet[0].toInt() == 2 && tokens > maxInputTokens && steps == 0L) {
                    LocalInferErrorCode.CONTEXT_LIMIT
                } else {
                    LocalInferErrorCode.INVALID_RESPONSE
                }
                return request.failure(code)
            }
            if (packet.size <= 2 ||
                packet[0].toInt() != 0 ||
                packet[1].toInt() !in 0..1 ||
                tokens !in 1L..maxInputTokens ||
                steps !in 1L..request.maxTokens.toLong()
            ) {
                loaded = false
                return request.failure(LocalInferErrorCode.INVALID_RESPONSE)
            }
            loaded = true
            val raw = packet.copyOfRange(2, packet.size).decodeToString(throwOnInvalidSequence = true)
            val array = JSONArray(raw)
            if (array.length() > 6 || (0 until array.length()).any { array.getJSONObject(it).length() != 8 }) {
                return request.failure(LocalInferErrorCode.INVALID_RESPONSE)
            }
            return if (cancelled) {
                val reason = lastCancelReason
                if (reason != null) request.failure(LocalInferErrorCode.POLICY_BLOCKED, reason)
                else request.failure(LocalInferErrorCode.CANCELLED)
            } else {
                LocalInferResponse(
                    requestId = request.requestId,
                    ok = true,
                    rawOutput = raw,
                    smeModeUsed = SmeMode.DISABLED,
                    backendVariantUsed = nativeVariant(),
                )
            }
        } catch (_: Exception) {
            loaded = false
            val reason = lastCancelReason
            return if (reason != null) request.failure(LocalInferErrorCode.POLICY_BLOCKED, reason)
            else request.failure(if (cancelled) LocalInferErrorCode.CANCELLED else LocalInferErrorCode.INVALID_REQUEST)
        } finally {
            watcher.shutdownNow()
            watcher.awaitTermination(2, TimeUnit.SECONDS)
            runCatching { Process.setThreadPriority(previousPriority) }
        }
    }
}
