package com.hourchord.android

/**
 * Phase 3A `:infer` 同 UID AIDL 契约骨架与生命周期/四维硬件门控控制器（纯 Kotlin）。
 * 严禁启动 loopback HTTP 或 TCP 端口；无 libhourchord_llama.so 时显式降级本机规则、绝不投云端。
 */
internal fun verifySameUidCaller(callingUid: Int, ownUid: Int): Boolean =
    ownUid > 0 && callingUid == ownUid

private val sha256HexPattern = Regex("^[0-9a-f]{64}$")

internal fun evaluateInferHardwareGate(
    snapshot: InferDeviceGateSnapshot,
    foregroundUserInitiated: Boolean,
): PolicyReason? = when {
    snapshot.thermalLevel.severity >= ThermalLevel.MODERATE.severity -> PolicyReason.THERMAL_MODERATE_OR_HIGHER
    snapshot.thermalLevel == ThermalLevel.UNKNOWN && !foregroundUserInitiated -> PolicyReason.THERMAL_UNKNOWN_UNATTENDED_BLOCKED
    snapshot.powerSaverEnabled -> PolicyReason.POWER_SAVER_ENABLED
    snapshot.batteryPercent == null || snapshot.batteryPercent !in 0..100 -> PolicyReason.BATTERY_UNKNOWN
    snapshot.batteryPercent < BATTERY_HARD_FLOOR_PCT -> PolicyReason.BATTERY_TOO_LOW_EVEN_CHARGING
    !snapshot.charging && snapshot.batteryPercent <= BATTERY_PAUSE_UNCHARGED_PCT -> PolicyReason.BATTERY_LOW_UNCHARGED
    snapshot.voiceOrRecordingActive -> PolicyReason.VOICE_OR_RECORDING_ACTIVE
    !foregroundUserInitiated && snapshot.musicPlaying -> PolicyReason.MUSIC_PLAYBACK_ACTIVE
    else -> null
}

internal val ALLOWED_DIAGNOSTIC_CPU_VARIANTS = setOf(
    "android_armv9.2_2",
    "android_armv8.6_1",
    "android_armv8.0_1",
)

// 主工程 6 库精简集随包打包的 arm64-v8a 后端（首选 v8.6，老机兜底 v8.0，不含 v9.2）。
internal val MAIN_APP_PACKAGED_CPU_VARIANTS = listOf(
    "android_armv8.6_1",
    "android_armv8.0_1",
)

// 保守合并客户端与服务端实时硬件快照：任一侧更严即按更严拦截，避免过时/宽松快照绕过门控。
internal fun mergeGateSnapshots(
    client: InferDeviceGateSnapshot,
    server: InferDeviceGateSnapshot,
): InferDeviceGateSnapshot {
    val thermal = when {
        client.thermalLevel == ThermalLevel.UNKNOWN && server.thermalLevel != ThermalLevel.UNKNOWN -> server.thermalLevel
        server.thermalLevel == ThermalLevel.UNKNOWN && client.thermalLevel != ThermalLevel.UNKNOWN -> client.thermalLevel
        server.thermalLevel.severity >= client.thermalLevel.severity -> server.thermalLevel
        else -> client.thermalLevel
    }
    val cb = client.batteryPercent?.takeIf { it in 0..100 }
    val sb = server.batteryPercent?.takeIf { it in 0..100 }
    val battery = if (cb == null || sb == null) null else minOf(cb, sb)
    return InferDeviceGateSnapshot(
        thermalLevel = thermal,
        powerSaverEnabled = client.powerSaverEnabled || server.powerSaverEnabled,
        charging = client.charging && server.charging,
        batteryPercent = battery,
        voiceOrRecordingActive = client.voiceOrRecordingActive || server.voiceOrRecordingActive,
        musicPlaying = client.musicPlaying || server.musicPlaying,
    )
}

internal enum class LocalInferTaskType {
    MEMORY_EXTRACTION,
    FIXED_INTENT,
}

// 用冻结 GBNF 内容摘要标识语法。IPC 不接受任意语法或模型路径。
internal enum class InferGrammar(val digest: String) {
    FACT_A("6bfb11a9eaefe57906f6547956b46dd1742f203ba54273fca670fce3b725a5e8"),
    FACT_B("8d089b3e7cc54d425d01647552a66b5123d8e7b844b4b8d8ea2f439b8f6b538d"),
    FACT_C("d384b7a24f9dcfc6fb89dae443222228f23d889df8c4b02a022d15b730c07153"),
}

internal data class LocalInferRequest(
    val requestId: String,
    val taskType: LocalInferTaskType,
    val prompt: String,
    val grammar: InferGrammar,
    val ctxSize: Int = 2048,
    val threads: Int = 2,
    val maxTokens: Int = 180,
    val cachePrompt: Boolean = true,
    val enableThinking: Boolean = false,
    val smeMode: SmeMode = SmeMode.DISABLED,
    val prefixCacheBlockTokens: Int = 768,
    val modelSha256: String = PINNED_PHASE0_LOCAL_CANDIDATES.first().sha256,
    val foregroundUserInitiated: Boolean = false,
    val diagnosticBackendVariant: String = "",
) {
    init {
        require(requestId.isNotBlank() && requestId.length <= 128)
        require(prompt.isNotBlank() && prompt.length <= 32768 && '\u0000' !in prompt)
        require(prompt.toByteArray().toString(Charsets.UTF_8) == prompt)
        require(ctxSize == 2048 || ctxSize == 4096)
        require(threads in 1..4)
        require(maxTokens in 1..1024)
        require(cachePrompt) { "首期推理必须启用提示缓存" }
        require(!enableThinking) { "首期 `:infer` 硬约束必须关闭思考链（enableThinking=false）" }
        require(prefixCacheBlockTokens in 256..ctxSize && prefixCacheBlockTokens % 256 == 0) {
            "前缀缓存块须为 256 词元整批倍数"
        }
        require(sha256HexPattern.matches(modelSha256) && PINNED_PHASE0_LOCAL_CANDIDATES.any { it.sha256 == modelSha256 }) {
            "modelSha256 未匹配冻结模型"
        }
        require(diagnosticBackendVariant.isEmpty() || diagnosticBackendVariant in ALLOWED_DIAGNOSTIC_CPU_VARIANTS) {
            "diagnosticBackendVariant 不在允许列表"
        }
    }
}

internal enum class LocalInferErrorCode {
    UNAVAILABLE_NO_NATIVE_LIB,
    POLICY_BLOCKED,
    UNAUTHORIZED_CALLER,
    TIMEOUT,
    CANCELLED,
    CONTEXT_LIMIT,
    PROCESS_CRASHED,
    INVALID_REQUEST,
    BUSY,
    INVALID_RESPONSE,
}

internal data class LocalInferResponse(
    val requestId: String,
    val ok: Boolean,
    val rawOutput: String = "",
    val errorCode: LocalInferErrorCode? = null,
    val policyReason: PolicyReason? = null,
    val latencyMs: Long = 0L,
    val fallbackToRules: Boolean = false,
    val smeModeUsed: SmeMode? = null,
    val servicePid: Int = 0,
    val backendVariantUsed: String = "",
)

internal data class InferHealthSnapshot(
    val servicePid: Int,
    val serviceUid: Int,
    val processName: String,
    val state: InferProcessState,
    val nativeLibLoaded: Boolean,
    val protocolVersion: Int,
    val idleTimeoutMs: Long,
)

internal enum class InferProcessState {
    STOPPED,
    READY,
    BUSY,
    UNLOADING,
}

internal data class InferDeviceGateSnapshot(
    val thermalLevel: ThermalLevel = ThermalLevel.NONE,
    val powerSaverEnabled: Boolean = false,
    val charging: Boolean = false,
    val batteryPercent: Int? = 80,
    val voiceOrRecordingActive: Boolean = false,
    val musicPlaying: Boolean = false,
)

internal fun interface LocalInferBackend {
    fun infer(request: LocalInferRequest): LocalInferResponse
    // cancel must be nonblocking and must never free an in-flight native handle.
    fun cancel() {}
    fun unload() {}
    fun begin() {}
}

internal fun LocalInferRequest.failure(code: LocalInferErrorCode, reason: PolicyReason? = null) =
    LocalInferResponse(requestId, false, errorCode = code, policyReason = reason, fallbackToRules = true)

internal fun LocalInferResponse.checkedFor(req: LocalInferRequest): LocalInferResponse {
    if (requestId != req.requestId || ok == (errorCode != null) ||
        (ok && (rawOutput.isBlank() || rawOutput.length > 32768 || fallbackToRules || policyReason != null))
    ) return req.failure(LocalInferErrorCode.INVALID_RESPONSE)
    if (ok && smeModeUsed != req.smeMode) {
        return req.failure(LocalInferErrorCode.INVALID_RESPONSE).copy(smeModeUsed = smeModeUsed)
    }
    return if (ok) this else copy(rawOutput = "", fallbackToRules = true)
}

internal class LocalInferSessionController(
    val ownUid: Int,
    val idleTimeoutMs: Long = 90_000L,
    private val backend: LocalInferBackend? = null,
) {
    init { require(idleTimeoutMs in 60_000L..120_000L) }

    @Volatile var state = InferProcessState.STOPPED
        private set
    @Volatile var lastUsedAtMs = 0L
        private set
    @Volatile var lastAttemptCount = 0
        private set
    private var activeToken: String? = null
    private val earlyCancellations = linkedSetOf<String>()
    private var cancelled = false
    private var pendingUnload = false
    private var closed = false

    @Synchronized
    fun cancelAll(token: String? = null) {
        if (token != null && token != activeToken) {
            if (earlyCancellations.size >= 32) earlyCancellations.remove(earlyCancellations.first())
            earlyCancellations.add(token)
            return
        }
        if (state != InferProcessState.BUSY) return
        cancelled = true
        backend?.cancel()
    }

    fun dispatch(
        callingUid: Int,
        request: LocalInferRequest,
        deviceSnapshot: InferDeviceGateSnapshot,
        nowMs: Long,
        foregroundUserInitiated: Boolean = false,
        token: String = request.requestId,
        expired: () -> Boolean = { false },
    ): LocalInferResponse {
        if (!verifySameUidCaller(callingUid, ownUid)) return request.failure(LocalInferErrorCode.UNAUTHORIZED_CALLER)
        val effectiveFg = foregroundUserInitiated || request.foregroundUserInitiated
        val effectiveReq = if (request.foregroundUserInitiated == effectiveFg) request else request.copy(foregroundUserInitiated = effectiveFg)
        evaluateInferHardwareGate(deviceSnapshot, effectiveFg)?.let {
            if (it == PolicyReason.THERMAL_MODERATE_OR_HIGHER) unloadNow()
            return effectiveReq.failure(LocalInferErrorCode.POLICY_BLOCKED, it)
        }
        val target = backend ?: return effectiveReq.failure(LocalInferErrorCode.UNAVAILABLE_NO_NATIVE_LIB)
        synchronized(this) {
            if (closed || state == InferProcessState.BUSY || state == InferProcessState.UNLOADING) {
                return effectiveReq.failure(LocalInferErrorCode.BUSY)
            }
            if (expired()) return effectiveReq.failure(LocalInferErrorCode.TIMEOUT)
            if (earlyCancellations.remove(token)) return effectiveReq.failure(LocalInferErrorCode.CANCELLED)
            activeToken = token
            cancelled = false
            pendingUnload = false
            lastAttemptCount = 0
            state = InferProcessState.BUSY
        }
        val start = System.nanoTime()
        var answer = effectiveReq.failure(LocalInferErrorCode.PROCESS_CRASHED)
        var release: Boolean
        try {
            do {
                synchronized(this) {
                    if (!cancelled) {
                        target.begin()
                        lastAttemptCount++
                    }
                }
                if (synchronized(this) { cancelled }) break
                answer = try {
                    target.infer(effectiveReq).checkedFor(effectiveReq)
                } catch (_: Exception) {
                    effectiveReq.failure(LocalInferErrorCode.PROCESS_CRASHED)
                }
            } while (answer.errorCode == LocalInferErrorCode.PROCESS_CRASHED &&
                shouldRetryAfterFailure(lastAttemptCount - 1, FailureKind.PROCESS_CRASH))
        } finally {
            synchronized(this) {
                lastUsedAtMs = nowMs + (System.nanoTime() - start) / 1_000_000L
                if (expired()) answer = effectiveReq.failure(LocalInferErrorCode.TIMEOUT)
                else if (cancelled) answer = effectiveReq.failure(LocalInferErrorCode.CANCELLED)
                activeToken = null
                release = pendingUnload || closed || !answer.ok
                state = if (release) InferProcessState.UNLOADING else InferProcessState.READY
            }
            if (release) releaseBackend()
        }
        return answer.copy(latencyMs = (System.nanoTime() - start) / 1_000_000L)
    }

    private fun releaseBackend() {
        try {
            backend?.unload()
        } finally {
            synchronized(this) { state = InferProcessState.STOPPED }
        }
    }

    fun unloadNow(): Boolean = unload(null, idleTimeoutMs)

    fun checkIdleShutdown(nowMs: Long, timeoutMs: Long = idleTimeoutMs): Boolean = unload(nowMs, timeoutMs)

    private fun unload(nowMs: Long?, timeoutMs: Long): Boolean {
        synchronized(this) {
            if (nowMs != null && (state != InferProcessState.READY || nowMs < lastUsedAtMs ||
                nowMs - lastUsedAtMs < timeoutMs)) return false
            if (state == InferProcessState.BUSY) {
                pendingUnload = true
                cancelAll()
                return false
            }
            if (state != InferProcessState.READY) return false
            state = InferProcessState.UNLOADING
        }
        releaseBackend()
        return true
    }

    fun prepareRecycle(): Boolean {
        val shouldRelease = synchronized(this) {
            if (state == InferProcessState.BUSY || state == InferProcessState.UNLOADING) {
                pendingUnload = true
                return false
            }
            closed = true
            if (state == InferProcessState.READY) {
                state = InferProcessState.UNLOADING
                true
            } else {
                false
            }
        }
        if (shouldRelease) releaseBackend()
        return true
    }

    fun close() {
        synchronized(this) { closed = true }
        unloadNow()
    }
}
